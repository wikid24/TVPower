package com.nic.lgpower.core

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.widgets.WidgetConnectionStatus
import com.nic.lgpower.ui.widgets.WidgetRenderer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Portable single-file backup & restore (`.tvpower`) for all TV Power settings,
 * devices, pairing credentials, PC shortcuts, smart lights, and custom themes.
 *
 * No account or cloud service required. Supports optional AES-256-GCM encryption
 * derived with PBKDF2-HMAC-SHA256 from a user-supplied passphrase.
 */
object SettingsBackup {

    const val MAGIC = "tvpower-backup"
    const val FORMAT_VERSION = 1
    const val FILE_EXTENSION = "tvpower"
    const val MAX_FILE_BYTES = 4 * 1024 * 1024 // 4 MB safety cap

    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    internal const val DEFAULT_ITERATIONS = 200_000
    private const val MIN_ITERATIONS = 10_000
    private const val MAX_ITERATIONS = 2_000_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    private val SAFE_THEME_ID = Regex("^[a-zA-Z0-9_-]{1,64}$")

    private const val MAX_PREF_KEY_LEN = 128
    private const val MAX_PREF_STRING_LEN = 512 * 1024

    internal fun isExcludedKey(key: String): Boolean = DevicePrefKeys.isExcludedFromBackup(key)

    internal fun isSafePrefKey(key: String): Boolean {
        if (key.isEmpty() || key.length > MAX_PREF_KEY_LEN) return false
        for (c in key) {
            if (c.code < 0x20 || c.code == 0x7F || c == '<' || c == '>' || c == '&') return false
        }
        return true
    }

    sealed class PrefValue {
        data class Str(val value: String) : PrefValue()
        data class Bool(val value: Boolean) : PrefValue()
        data class IntVal(val value: Int) : PrefValue()
        data class LongVal(val value: Long) : PrefValue()
        data class FloatVal(val value: Float) : PrefValue()
        data class StrSet(val value: Set<String>) : PrefValue()
    }

    data class BackupSummary(
        val createdAtMs: Long,
        val appVersion: String,
        val encrypted: Boolean,
        val deviceCount: Int,
        val smartLightCount: Int,
        val customThemeCount: Int,
        val hasBluetoothPc: Boolean,
        val hasMiniRemoteEnabled: Boolean = false,
    )

    data class ParsedBackup(
        val prefs: Map<String, PrefValue>,
        val customThemes: Map<String, JSONObject>,
        val summary: BackupSummary,
    )

    data class EncryptedEnvelope(
        val createdAtMs: Long,
        val appVersion: String,
        val format: Int,
        val kdf: String,
        val iterations: Int,
        val saltB64: String,
        val ivB64: String,
        val ciphertextB64: String,
    )

    sealed class InspectResult {
        data class Ready(val backup: ParsedBackup) : InspectResult()
        data class NeedsPassphrase(val envelope: EncryptedEnvelope) : InspectResult()
        data class UnsupportedVersion(val format: Int) : InspectResult()
        data class Invalid(val message: String) : InspectResult()
    }

    sealed class DecryptResult {
        data class Ready(val backup: ParsedBackup) : DecryptResult()
        object WrongPassphrase : DecryptResult()
        data class Invalid(val message: String) : DecryptResult()
    }

    fun suggestedFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
        return "tvpower-backup-$stamp.$FILE_EXTENSION"
    }

    /** Captures live app state and encodes it into a `.tvpower` file payload. */
    fun createBackupBytes(
        context: Context,
        prefs: SharedPreferences,
        passphrase: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): ByteArray {
        TvStore.syncFromLive(prefs)
        val snapshot = LinkedHashMap<String, Any?>(prefs.all)
        // On Android 13+, LocaleManager is the source of truth for per-app language — mirror it
        // into the backup snapshot so language changes made in Android Settings are also preserved.
        snapshot[AppLocaleManager.PREF_APP_LANGUAGE] = AppLocaleManager.getSelectedTag(context)
        return encodeBackup(
            prefsAll = snapshot,
            customThemes = emptyMap(),
            passphrase = passphrase,
            appVersion = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            createdAtMs = nowMs,
        )
    }

    /** Pure-JVM encoder (unit-testable without Android Context). */
    internal fun encodeBackup(
        prefsAll: Map<String, *>,
        customThemes: Map<String, JSONObject>,
        passphrase: String?,
        appVersion: String,
        appVersionCode: Int,
        createdAtMs: Long = System.currentTimeMillis(),
        iterations: Int = DEFAULT_ITERATIONS,
    ): ByteArray {
        val payload = JSONObject()

        // Strip Developer Preview demo devices (`demo_*`) from `tvs` and repair `active_tv` if
        // the user exported a backup while Developer Preview Mode was active.
        val sanitized = LinkedHashMap<String, Any?>(prefsAll)
        val rawTvs = sanitized["tvs"] as? String
        if (rawTvs != null) {
            runCatching {
                val arr = JSONArray(rawTvs)
                val realArr = JSONArray()
                var firstRealObj: JSONObject? = null
                val realById = LinkedHashMap<String, JSONObject>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "")
                    if (DemoMode.isDemoId(id)) continue
                    if (id.isNotBlank()) {
                        if (firstRealObj == null) firstRealObj = obj
                        realById[id] = obj
                    }
                    realArr.put(obj)
                }
                sanitized["tvs"] = realArr.toString()
                val activeId = sanitized["active_tv"] as? String
                if (DemoMode.isDemoId(activeId)) {
                    val prevRealId = (prefsAll["dev_demo_prev_active_id"] as? String)
                        ?.takeIf { it.isNotBlank() && !DemoMode.isDemoId(it) }
                    val fallbackObj = prevRealId?.let { realById[it] } ?: firstRealObj
                    if (fallbackObj != null) {
                        sanitized["active_tv"] = fallbackObj.optString("id", "")
                        sanitized[AppPrefs.KEY_TV_IP] = fallbackObj.optString("ip", "")
                        sanitized[AppPrefs.KEY_TV_MAC] = fallbackObj.optString("mac", "")
                        sanitized[AppPrefs.KEY_CLIENT_KEY] = fallbackObj.optString("key", "")
                        sanitized[AppPrefs.KEY_DEVICE_TYPE] = fallbackObj.optString("type", TvStore.TYPE_WEBOS)
                    } else {
                        sanitized.remove("active_tv")
                        sanitized.remove(AppPrefs.KEY_TV_IP)
                        sanitized.remove(AppPrefs.KEY_TV_MAC)
                        sanitized.remove(AppPrefs.KEY_CLIENT_KEY)
                        sanitized.remove(AppPrefs.KEY_DEVICE_TYPE)
                    }
                }
            }
        }

        val prefsArray = JSONArray()
        for ((key, rawValue) in sanitized.entries.sortedBy { it.key }) {
            if (isExcludedKey(key) || rawValue == null) continue
            val entry = encodePrefEntry(key, rawValue) ?: continue
            prefsArray.put(entry)
        }
        payload.put("prefs", prefsArray)

        val themesObj = JSONObject()
        for ((id, json) in customThemes.entries.sortedBy { it.key }) {
            if (!SAFE_THEME_ID.matches(id)) continue
            themesObj.put(id, json)
        }
        payload.put("customThemes", themesObj)

        val envelope = JSONObject()
        envelope.put("magic", MAGIC)
        envelope.put("format", FORMAT_VERSION)
        envelope.put("createdAt", createdAtMs)
        envelope.put("appVersion", appVersion)
        envelope.put("appVersionCode", appVersionCode)

        if (passphrase.isNullOrEmpty()) {
            envelope.put("encrypted", false)
            envelope.put("payload", payload)
        } else {
            val rng = SecureRandom()
            val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
            val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
            val saltB64 = Base64.getEncoder().encodeToString(salt)
            val ivB64 = Base64.getEncoder().encodeToString(iv)
            val key = deriveKey(passphrase, salt, iterations)
            val aad = buildAad(FORMAT_VERSION, KDF_ALGORITHM, iterations, saltB64)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            val plaintext = payload.toString().toByteArray(StandardCharsets.UTF_8)
            val ciphertext = try {
                cipher.doFinal(plaintext)
            } finally {
                plaintext.fill(0)
            }

            envelope.put("encrypted", true)
            envelope.put("kdf", KDF_ALGORITHM)
            envelope.put("iterations", iterations)
            envelope.put("salt", saltB64)
            envelope.put("iv", ivB64)
            envelope.put("ciphertext", Base64.getEncoder().encodeToString(ciphertext))
        }

        return envelope.toString(2).toByteArray(StandardCharsets.UTF_8)
    }

    /** Safely reads up to [MAX_FILE_BYTES] from [stream], throwing if the file is too large. */
    fun readBoundedBytes(stream: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_FILE_BYTES) {
                throw IllegalArgumentException("File is too large to be a TV Power backup.")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Parses and validates a `.tvpower` file without mutating app state. */
    fun inspect(bytes: ByteArray): InspectResult {
        if (bytes.isEmpty()) return InspectResult.Invalid("The selected file is empty.")
        if (bytes.size > MAX_FILE_BYTES) {
            return InspectResult.Invalid("File is too large to be a TV Power backup.")
        }
        val root = runCatching {
            JSONObject(String(bytes, StandardCharsets.UTF_8))
        }.getOrElse {
            return InspectResult.Invalid("This file is not a valid TV Power backup.")
        }

        if (root.optString("magic", "") != MAGIC) {
            return InspectResult.Invalid("This file is not a TV Power backup.")
        }
        val format = root.optInt("format", -1)
        if (format < 1) {
            return InspectResult.Invalid("Backup file format is invalid.")
        }
        if (format > FORMAT_VERSION) {
            return InspectResult.UnsupportedVersion(format)
        }

        val createdAt = root.optLong("createdAt", 0L)
        val appVersion = root.optString("appVersion", "")
        val encrypted = root.optBoolean("encrypted", false)

        if (encrypted) {
            val kdf = root.optString("kdf", "")
            val iterations = root.optInt("iterations", 0)
            val salt = root.optString("salt", "")
            val iv = root.optString("iv", "")
            val ciphertext = root.optString("ciphertext", "")
            if (kdf != KDF_ALGORITHM || iterations !in MIN_ITERATIONS..MAX_ITERATIONS ||
                salt.isBlank() || iv.isBlank() || ciphertext.isBlank()
            ) {
                return InspectResult.Invalid("Encrypted backup header is damaged or unsupported.")
            }
            return InspectResult.NeedsPassphrase(
                EncryptedEnvelope(
                    createdAtMs = createdAt,
                    appVersion = appVersion,
                    format = format,
                    kdf = kdf,
                    iterations = iterations,
                    saltB64 = salt,
                    ivB64 = iv,
                    ciphertextB64 = ciphertext,
                )
            )
        }

        val payload = root.optJSONObject("payload")
            ?: return InspectResult.Invalid("Backup payload is missing.")
        return parsePayload(payload, createdAt, appVersion, encrypted = false)
            ?.let { InspectResult.Ready(it) }
            ?: InspectResult.Invalid("Backup data could not be read.")
    }

    /** Decrypts an encrypted `.tvpower` envelope using [passphrase]. */
    fun decrypt(envelope: EncryptedEnvelope, passphrase: String): DecryptResult {
        if (passphrase.isEmpty()) return DecryptResult.WrongPassphrase
        val salt = runCatching { Base64.getDecoder().decode(envelope.saltB64) }.getOrNull()
            ?: return DecryptResult.Invalid("Encrypted backup salt is corrupted.")
        val iv = runCatching { Base64.getDecoder().decode(envelope.ivB64) }.getOrNull()
            ?: return DecryptResult.Invalid("Encrypted backup IV is corrupted.")
        val ciphertext = runCatching { Base64.getDecoder().decode(envelope.ciphertextB64) }.getOrNull()
            ?: return DecryptResult.Invalid("Encrypted backup ciphertext is corrupted.")
        if (salt.size < 8 || iv.size != IV_BYTES || ciphertext.size < 16) {
            return DecryptResult.Invalid("Encrypted backup parameters are invalid.")
        }

        val plaintext = try {
            val key = deriveKey(passphrase, salt, envelope.iterations)
            val aad = buildAad(envelope.format, envelope.kdf, envelope.iterations, envelope.saltB64)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (_: AEADBadTagException) {
            return DecryptResult.WrongPassphrase
        } catch (_: Exception) {
            return DecryptResult.Invalid("Could not decrypt backup file.")
        }

        val payload = try {
            runCatching {
                JSONObject(String(plaintext, StandardCharsets.UTF_8))
            }.getOrElse {
                return DecryptResult.Invalid("Decrypted backup data is corrupted.")
            }
        } finally {
            plaintext.fill(0)
        }

        return parsePayload(payload, envelope.createdAtMs, envelope.appVersion, encrypted = true)
            ?.let { DecryptResult.Ready(it) }
            ?: DecryptResult.Invalid("Decrypted backup payload is invalid.")
    }

    /** Atomically replaces local settings and custom themes with [backup]. */
    fun applyBackup(
        context: Context,
        prefs: SharedPreferences,
        backup: ParsedBackup,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
    ): Boolean {
        val appCtx = context.applicationContext
        // Disconnect & tear down all live sessions/services so restored credentials take effect cleanly
        runCatching { RemoteDriverRegistry.disconnectAll(appCtx) }
        if (BluetoothHidClient.isSupported()) {
            runCatching { BluetoothHidClient.peekInstance()?.stopAndUnregister() }
        }
        runCatching { BluetoothWidgetService.stopIfRunning(appCtx) }
        runCatching { com.nic.lgpower.devices.jellyfin.JellyfinClient.clearSessionCache() }
        runCatching { SmartDriverRegistry.closeAll() }

        val ok = synchronized(TvStore) {
            val applied = applyPrefs(prefs, backup.prefs, currentVersionCode)
            if (applied) {
                TvStore.invalidateCache()
                // Repair active_tv <-> live prefs consistency strictly from sanitized `tvs`
                // (never calling syncFromLive, which would push live keys back into `tvs`).
                val active = TvStore.active(prefs) ?: TvStore.list(prefs).firstOrNull()
                if (active != null) {
                    TvStore.loadActiveToLive(prefs, active)
                } else {
                    TvStore.clearLiveCredentials(prefs, clearActive = true)
                }
            }
            applied
        }
        if (ok) {
            val restoredLang = prefs.getString(AppLocaleManager.PREF_APP_LANGUAGE, AppLocaleManager.TAG_SYSTEM)
            runCatching { AppLocaleManager.applyRestoredTag(appCtx, restoredLang) }
            val localizedCtx = AppLocaleManager.localizedAppContext(appCtx, explicitTag = restoredLang)
            runCatching { WidgetConnectionStatus.clearCache() }
            runCatching { HomeNetworkDetector.clearProbeCache() }
            runCatching { HomeNetworkDetector.syncNetworkMonitor(localizedCtx, prefs) }
            runCatching { NotificationMiniRemote.syncLockScreenMonitor(localizedCtx, prefs) }
            runCatching { NotificationMiniRemote.sync(localizedCtx, prefs) }
            runCatching { WidgetRenderer.refreshAll(localizedCtx) }
        }
        return ok
    }

    private const val MAX_RESTORE_PREF_ENTRIES = 2_000
    private const val MAX_PARSE_SCAN_ENTRIES = 20_000

    private fun isCredentialTokenKey(key: String): Boolean =
        key.startsWith("ha_token_") ||
            key.startsWith(com.nic.lgpower.devices.plex.PlexClient.PREF_PLEX_SERVER_TOKEN)

    private fun isPriorityRestoreKey(key: String): Boolean =
        key == "tvs" || key == "active_tv" || key == AppPrefs.KEY_TV_IP ||
            key == AppPrefs.KEY_TV_MAC || key == AppPrefs.KEY_CLIENT_KEY ||
            key == AppPrefs.KEY_DEVICE_TYPE || key.startsWith("smart_devices_") ||
            isCredentialTokenKey(key)

    internal val CRITICAL_STRING_KEYS = setOf(
        "tvs", "active_tv", AppPrefs.KEY_TV_IP, AppPrefs.KEY_TV_MAC,
        AppPrefs.KEY_CLIENT_KEY, AppPrefs.KEY_DEVICE_TYPE,
        AppLocaleManager.PREF_APP_LANGUAGE,
        com.nic.lgpower.ui.theme.ThemeManager.PREF_KEY,
        RemotePrefs.PREF_SHORTCUT_STYLE,
        QuickAccessPrefs.KEY_MINI_TARGET,
        QuickAccessPrefs.KEY_MINI_BUTTONS,
        "pc_gamepad_mode", "pc_gamepad_preset", "pc_gamepad_custom_map",
        com.nic.lgpower.devices.smarthome.HomeAssistantDriver.PREF_LAST_URL,
    )
    internal val CRITICAL_BOOL_KEYS = setOf(
        "keep_screen_on",
        RemotePrefs.PREF_SWAP_PILLS,
        "auto_check_updates",
        AppPrefs.KEY_LAST_MUTED,
        QuickAccessPrefs.KEY_MINI_ENABLED,
        QuickAccessPrefs.KEY_MINI_SHOW_DPAD,
        QuickAccessPrefs.KEY_AUTO_HIDE_AWAY,
        QuickAccessPrefs.KEY_KEEP_BT_WIDGET_CONNECTED,
    )
    internal val CRITICAL_INT_KEYS = setOf(
        AppPrefs.KEY_LAST_VOLUME, AppPrefs.KEY_LAST_BRIGHTNESS,
        "pc_gamepad_look_sens", "wake_hint_after_s",
    )
    internal val CRITICAL_STRING_SET_KEYS = setOf(
        "home_lan_fingerprints",
    )

    private val BT_MAC_RE = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
    private val SMART_HOME_IP_RE = Regex("^smart:[a-zA-Z0-9_-]{1,64}$")

    private fun isValidRestoredDeviceIp(type: String, rawIp: String): Boolean {
        val ip = rawIp.trim()
        if (ip.isEmpty()) return true
        return when (type) {
            TvStore.TYPE_BT_PC -> BT_MAC_RE.matches(ip)
            TvStore.TYPE_SMART_HOME -> ip.equals("lan", ignoreCase = true) || SMART_HOME_IP_RE.matches(ip)
            TvStore.TYPE_KODI -> com.nic.lgpower.devices.kodi.KodiProto.parseEndpoint(ip) != null
            TvStore.TYPE_PLEX -> com.nic.lgpower.devices.plex.PlexProto.parseEndpoint(ip) != null
            TvStore.TYPE_JELLYFIN -> com.nic.lgpower.devices.jellyfin.JellyfinProto.parseEndpoint(ip) != null
            TvStore.TYPE_APPLE_TV -> {
                val (h, p) = com.nic.lgpower.devices.appletv.AppleTvCredentialsStore.parseHostPort(ip)
                com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(h) && (p == 0 || p in 1..65535)
            }
            else -> com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)
        }
    }

    /**
     * Validates restored preference types on critical keys (preventing ClassCastException crashes)
     * and strips any non-private-LAN endpoints from `tvs`, `tv_ip`, `smart_devices_*`,
     * `ha_last_server_url`, and `plex_server_addr_*` to prevent `.tvpower` files from inducing
     * outbound SSRF to public hosts.
     */
    private fun sanitizeRestoredPref(
        key: String,
        value: PrefValue,
        restoredDeviceType: String? = null,
    ): PrefValue? {
        // Check Boolean prefixes BEFORE String prefixes so `shortcuts_cleared_*` and
        // `remote_extras_configured_*` are never shadowed.
        if (key in CRITICAL_BOOL_KEYS ||
            key.startsWith("shortcuts_cleared_") ||
            key.startsWith("remote_extras_configured_") ||
            key.startsWith("device_muted_")
        ) {
            if (value !is PrefValue.Bool) return null
        } else if (key in CRITICAL_STRING_KEYS ||
            key.startsWith("smart_devices_") ||
            key.startsWith("app_shortcuts_") ||
            key.startsWith("shortcuts_") ||
            key.startsWith("remote_extras_hidden_") ||
            key.startsWith(com.nic.lgpower.devices.plex.PlexClient.PREF_PLEX_SERVER_ADDR) ||
            isCredentialTokenKey(key)
        ) {
            if (value !is PrefValue.Str) return null
        } else if (key in CRITICAL_INT_KEYS) {
            if (value !is PrefValue.IntVal) return null
        } else if (key in CRITICAL_STRING_SET_KEYS) {
            if (value !is PrefValue.StrSet) return null
        }

        if (key == AppPrefs.KEY_TV_IP && value is PrefValue.Str) {
            val ip = value.value.trim()
            if (ip.isNotEmpty()) {
                val valid = if (restoredDeviceType != null) {
                    isValidRestoredDeviceIp(restoredDeviceType, ip)
                } else {
                    com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip) ||
                        com.nic.lgpower.devices.kodi.KodiProto.parseEndpoint(ip) != null ||
                        com.nic.lgpower.devices.plex.PlexProto.parseEndpoint(ip) != null ||
                        com.nic.lgpower.devices.jellyfin.JellyfinProto.parseEndpoint(ip) != null ||
                        isValidRestoredDeviceIp(TvStore.TYPE_APPLE_TV, ip)
                }
                if (!valid) return null
            }
        }
        if (key == com.nic.lgpower.devices.smarthome.HomeAssistantDriver.PREF_LAST_URL && value is PrefValue.Str) {
            val url = value.value.trim()
            if (url.isNotEmpty() && com.nic.lgpower.devices.smarthome.HomeAssistantProto.parseEndpoint(url) == null) {
                return null
            }
        }
        if (key.startsWith(com.nic.lgpower.devices.plex.PlexClient.PREF_PLEX_SERVER_ADDR) && value is PrefValue.Str) {
            val addr = value.value.trim()
            if (addr.isNotEmpty() && com.nic.lgpower.devices.plex.PlexProto.parseEndpoint(addr) == null) {
                return null
            }
        }
        if (isCredentialTokenKey(key) && value is PrefValue.Str) {
            val clean = value.value.trim().takeIf { it.isNotEmpty() } ?: return null
            return PrefValue.Str(clean)
        }
        if (key == "tvs" && value is PrefValue.Str) {
            val arr = runCatching { JSONArray(value.value) }.getOrNull() ?: return null
            val filtered = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                val type = o.optString("type", TvStore.TYPE_WEBOS)
                val ip = o.optString("ip", "")
                if (id.isEmpty() || !isValidRestoredDeviceIp(type, ip)) continue
                filtered.put(o)
            }
            return PrefValue.Str(filtered.toString())
        }
        if (key.startsWith("smart_devices_") && value is PrefValue.Str) {
            val arr = runCatching { JSONArray(value.value) }.getOrNull() ?: return null
            val filtered = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val host = o.optString("host", "").trim()
                val port = o.optInt("port", 0)
                if (host.isNotEmpty() && !com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(host)) {
                    continue
                }
                if (port < 0 || port > 65535) continue
                filtered.put(o)
            }
            return PrefValue.Str(filtered.toString())
        }
        return value
    }

    /** Pure-JVM preference replacement helper (unit-testable with any SharedPreferences impl). */
    internal fun applyPrefs(
        prefs: SharedPreferences,
        entries: Map<String, PrefValue>,
        currentVersionCode: Int,
    ): Boolean {
        // Preserve this phone's local excluded prefs (widgets, update cooldowns) on same-device restore
        val preservedLocal = prefs.all.filterKeys { key -> isExcludedKey(key) }
        val ed = prefs.edit().clear()
        for ((key, rawVal) in preservedLocal) {
            when (rawVal) {
                is String -> ed.putString(key, rawVal)
                is Boolean -> ed.putBoolean(key, rawVal)
                is Int -> ed.putInt(key, rawVal)
                is Long -> ed.putLong(key, rawVal)
                is Float -> ed.putFloat(key, rawVal)
                is Set<*> -> {
                    val strSet = rawVal.filterIsInstance<String>().toSet()
                    ed.putStringSet(key, strSet)
                }
            }
        }
        // Apply critical device/profile keys first so MAX_RESTORE_PREF_ENTRIES can never truncate `tvs`
        val orderedEntries = entries.entries.sortedBy { (k, _) ->
            when {
                k == "tvs" || k == "active_tv" || k == AppPrefs.KEY_TV_IP ||
                    k == AppPrefs.KEY_TV_MAC || k == AppPrefs.KEY_CLIENT_KEY ||
                    k == AppPrefs.KEY_DEVICE_TYPE -> 0
                k.startsWith("smart_devices_") || isCredentialTokenKey(k) -> 1
                else -> 2
            }
        }
        val restoredDeviceType = (entries[AppPrefs.KEY_DEVICE_TYPE] as? PrefValue.Str)?.value
        var appliedCount = 0
        for ((key, rawValue) in orderedEntries) {
            if (appliedCount >= MAX_RESTORE_PREF_ENTRIES) break
            if (isExcludedKey(key) || !isSafePrefKey(key)) continue
            val value = sanitizeRestoredPref(key, rawValue, restoredDeviceType) ?: continue
            appliedCount++
            when (value) {
                is PrefValue.Str -> if (value.value.length <= MAX_PREF_STRING_LEN) {
                    ed.putString(key, value.value)
                }
                is PrefValue.Bool -> ed.putBoolean(key, value.value)
                is PrefValue.IntVal -> ed.putInt(key, value.value)
                is PrefValue.LongVal -> ed.putLong(key, value.value)
                is PrefValue.FloatVal -> ed.putFloat(key, value.value)
                is PrefValue.StrSet -> {
                    val safeSet = LinkedHashSet<String>()
                    for (item in value.value) {
                        if (safeSet.size >= 256) break
                        if (item.length <= 2048) safeSet.add(item)
                    }
                    ed.putStringSet(key, safeSet)
                }
            }
        }
        // Prevent fresh-install tour or stale release-notes popup immediately after restoring
        ed.putInt("last_seen_version", currentVersionCode)
        ed.putBoolean("tour_pending", false)
        ed.putBoolean("tour_settings_pending", false)
        val committed = ed.commit()
        if (committed) TvStore.invalidateCache()
        return committed
    }

    /** Deletes any leftover temporary `.tvpower` share files in `cacheDir/backups`. */
    fun purgeShareTempFiles(context: Context) {
        val dir = File(context.cacheDir, "backups")
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    /** Writes a temporary `.tvpower` file inside `cacheDir/backups` for Android's Share Sheet. */
    fun writeShareTempFile(context: Context, bytes: ByteArray, fileName: String = suggestedFileName()): File {
        val dir = File(context.cacheDir, "backups").apply { mkdirs() }
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val out = File(dir, safeName)
        out.writeBytes(bytes)
        return out
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private fun encodePrefEntry(key: String, value: Any): JSONObject? {
        val obj = JSONObject().put("k", key)
        when (value) {
            is String -> obj.put("t", "s").put("v", value)
            is Boolean -> obj.put("t", "b").put("v", value)
            is Int -> obj.put("t", "i").put("v", value)
            is Long -> obj.put("t", "l").put("v", value)
            is Float -> {
                if (value.isNaN() || value.isInfinite()) return null
                obj.put("t", "f").put("v", value.toDouble())
            }
            is Set<*> -> {
                val arr = JSONArray()
                value.filterIsInstance<String>().forEach { arr.put(it) }
                obj.put("t", "ss").put("v", arr)
            }
            else -> return null
        }
        return obj
    }

    private fun parsePayload(
        payload: JSONObject,
        createdAtMs: Long,
        appVersion: String,
        encrypted: Boolean,
    ): ParsedBackup? {
        val prefsArr = payload.optJSONArray("prefs") ?: return null
        val prefsMap = LinkedHashMap<String, PrefValue>()
        val maxParseEntries = MAX_RESTORE_PREF_ENTRIES * 2
        val maxScan = minOf(prefsArr.length(), MAX_PARSE_SCAN_ENTRIES)
        for (i in 0 until maxScan) {
            val item = prefsArr.optJSONObject(i) ?: continue
            val key = item.optString("k", "")
            val type = item.optString("t", "")
            if (key.isBlank() || isExcludedKey(key)) continue
            if (prefsMap.size >= maxParseEntries && !isPriorityRestoreKey(key)) continue
            val parsed: PrefValue? = when (type) {
                "s" -> if (item.isNull("v")) null else PrefValue.Str(item.optString("v", ""))
                "b" -> PrefValue.Bool(item.optBoolean("v", false))
                "i" -> PrefValue.IntVal(item.optInt("v", 0))
                "l" -> PrefValue.LongVal(item.optLong("v", 0L))
                "f" -> PrefValue.FloatVal(item.optDouble("v", 0.0).toFloat())
                "ss" -> {
                    val arr = item.optJSONArray("v")
                    if (arr == null) null else {
                        val set = LinkedHashSet<String>()
                        for (j in 0 until arr.length()) {
                            if (!arr.isNull(j)) set.add(arr.optString(j, ""))
                        }
                        PrefValue.StrSet(set)
                    }
                }
                else -> null
            }
            if (parsed != null) prefsMap[key] = parsed
        }

        val themesMap = LinkedHashMap<String, JSONObject>()
        val themesObj = payload.optJSONObject("customThemes")
        if (themesObj != null) {
            val keys = themesObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                if (!SAFE_THEME_ID.matches(id)) continue
                val themeJson = themesObj.optJSONObject(id) ?: continue
                themesMap[id] = themeJson
            }
        }

        val summary = buildSummary(prefsMap, themesMap, createdAtMs, appVersion, encrypted)
        return ParsedBackup(prefs = prefsMap, customThemes = themesMap, summary = summary)
    }

    private fun buildSummary(
        prefs: Map<String, PrefValue>,
        customThemes: Map<String, JSONObject>,
        createdAtMs: Long,
        appVersion: String,
        encrypted: Boolean,
    ): BackupSummary {
        var deviceCount = 0
        var hasBluetoothPc = false
        val tvsJson = (prefs["tvs"] as? PrefValue.Str)?.value
        if (!tvsJson.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(tvsJson)
                deviceCount = arr.length()
                for (i in 0 until arr.length()) {
                    if (arr.optJSONObject(i)?.optString("type") == TvStore.TYPE_BT_PC) {
                        hasBluetoothPc = true
                    }
                }
            }
        } else if (!(prefs[AppPrefs.KEY_TV_IP] as? PrefValue.Str)?.value.isNullOrBlank()) {
            deviceCount = 1
        }

        var smartLightCount = 0
        for ((key, value) in prefs) {
            if (!key.startsWith("smart_devices_")) continue
            val raw = (value as? PrefValue.Str)?.value ?: continue
            runCatching { smartLightCount += JSONArray(raw).length() }
        }

        val hasMiniRemoteEnabled = (prefs[QuickAccessPrefs.KEY_MINI_ENABLED] as? PrefValue.Bool)?.value == true

        return BackupSummary(
            createdAtMs = createdAtMs,
            appVersion = appVersion,
            encrypted = encrypted,
            deviceCount = deviceCount,
            smartLightCount = smartLightCount,
            customThemeCount = customThemes.size,
            hasBluetoothPc = hasBluetoothPc,
            hasMiniRemoteEnabled = hasMiniRemoteEnabled,
        )
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        val raw = try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            SecretKeySpec(raw, "AES")
        } finally {
            raw.fill(0)
        }
    }

    private fun buildAad(format: Int, kdf: String, iterations: Int, saltB64: String): ByteArray =
        "$MAGIC|$format|$kdf|$iterations|$saltB64".toByteArray(StandardCharsets.UTF_8)
}
