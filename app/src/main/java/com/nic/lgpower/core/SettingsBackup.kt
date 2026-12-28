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

    /** Device-local ephemeral keys that should not be copied across installs or phones. */
    private val EXCLUDED_PREF_KEYS = setOf(
        "update_last_check_ms",
        "update_skipped_version",
        "tour_pending",
        "tour_settings_pending",
        "skipped_first_run_setup",
        "last_seen_version",
        "mini_remote_lockscreen",
        "mini_remote_persistent",
        "plex_client_identifier",
        "vizio_pair_device_id",
    )

    /** Launcher-assigned per-phone widget IDs, retired QS tile prefs, and developer demo flags must not migrate. */
    private val EXCLUDED_PREF_PREFIXES = listOf(
        "widget_cfg_v2_",
        "shortcut_widget_",
        "qs_tile",
        "dev_demo_",
    )

    private const val MAX_PREF_KEY_LEN = 128
    private const val MAX_PREF_STRING_LEN = 512 * 1024

    internal fun isExcludedKey(key: String): Boolean =
        key in EXCLUDED_PREF_KEYS ||
            EXCLUDED_PREF_PREFIXES.any { key.startsWith(it) } ||
            key.contains("_demo_") ||
            key.endsWith("_demo")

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
                var firstRealId: String? = null
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "")
                    if (DemoMode.isDemoId(id)) continue
                    if (firstRealId == null && id.isNotBlank()) firstRealId = id
                    realArr.put(obj)
                }
                sanitized["tvs"] = realArr.toString()
                val activeId = sanitized["active_tv"] as? String
                if (DemoMode.isDemoId(activeId)) {
                    val prevReal = (prefsAll["dev_demo_prev_active_id"] as? String)
                        ?.takeIf { it.isNotBlank() && !DemoMode.isDemoId(it) }
                    val fallback = prevReal ?: firstRealId
                    if (fallback != null) sanitized["active_tv"] = fallback
                    else sanitized.remove("active_tv")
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

        val ok = applyPrefs(prefs, backup.prefs, currentVersionCode)
        if (ok) {
            TvStore.invalidateCache()
            // Repair active_tv <-> live prefs consistency immediately after bulk restore
            val active = TvStore.active(prefs) ?: TvStore.list(prefs).firstOrNull()
            if (active != null) {
                TvStore.switchTo(prefs, active.id)
            }
            val restoredLang = prefs.getString(AppLocaleManager.PREF_APP_LANGUAGE, AppLocaleManager.TAG_SYSTEM)
            runCatching { AppLocaleManager.applyRestoredTag(appCtx, restoredLang) }
            runCatching { WidgetConnectionStatus.clearCache() }
            runCatching { HomeNetworkDetector.clearProbeCache() }
            runCatching { HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs) }
            runCatching { NotificationMiniRemote.syncLockScreenMonitor(appCtx, prefs) }
            runCatching { NotificationMiniRemote.sync(appCtx, prefs) }
            runCatching { WidgetRenderer.refreshAll(appCtx) }
        }
        return ok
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
        for ((key, value) in entries) {
            if (isExcludedKey(key) || !isSafePrefKey(key)) continue
            when (value) {
                is PrefValue.Str -> if (value.value.length <= MAX_PREF_STRING_LEN) ed.putString(key, value.value)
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
        for (i in 0 until prefsArr.length()) {
            val item = prefsArr.optJSONObject(i) ?: continue
            val key = item.optString("k", "")
            val type = item.optString("t", "")
            if (key.isBlank() || isExcludedKey(key)) continue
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
        } else if (!(prefs["tv_ip"] as? PrefValue.Str)?.value.isNullOrBlank()) {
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
