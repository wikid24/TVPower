package com.nic.lgpower.core

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.core.network.sameUdn

/**
 * Saved TVs. The flat `tv_ip` / `tv_mac` / `client_key` prefs stay the live
 * connection everything else reads, so switching TVs is a copy in and out of
 * this list: [syncFromLive] captures what pairing and Settings wrote for the
 * active TV, [switchTo] loads another one.
 */
object TvStore {

    const val TYPE_WEBOS = "webos"
    const val TYPE_SAMSUNG = "samsung"
    const val TYPE_SHIELD = "shield"
    const val TYPE_ANDROID_TV = "android_tv"
    const val TYPE_ROKU = "roku"
    const val TYPE_FIRE_TV = "fire_tv"
    const val TYPE_APPLE_TV = "apple_tv"
    const val TYPE_VIZIO = "vizio"
    const val TYPE_SONY = "sony"
    const val TYPE_KODI = "kodi"
    const val TYPE_PLEX = "plex"
    const val TYPE_JELLYFIN = "jellyfin"
    const val TYPE_BT_PC = "bt_pc"
    const val TYPE_WIFI_PC = "wifi_pc"
    const val TYPE_SMART_HOME = "smart_home"

    /** Sentinel value stored in [Tv.accentColor] when the user explicitly turns off the device accent. */
    const val ACCENT_OFF = 0

    /** Curated high-contrast accent swatches shared by per-device appearance and the theme creator. */
    val ACCENT_SWATCHES: List<Pair<String, Int>> = listOf(
        "Crimson"     to 0xFFE63946.toInt(),
        "Shield Green" to 0xFF76B900.toInt(),
        "Cobalt"      to 0xFF2979FF.toInt(),
        "Teal"        to 0xFF00BFA5.toInt(),
        "Violet"      to 0xFF7C4DFF.toInt(),
        "Sky"         to 0xFF38BDF8.toInt(),
        "Amber"       to 0xFFF59E0B.toInt(),
        "Coral"       to 0xFFFF6B35.toInt(),
        "Rose"        to 0xFFEC4899.toInt(),
        "Gold"        to 0xFFEAB308.toInt(),
    )

    /** Suggested brand accent color per device type (single source of truth in [DeviceCapabilities]). */
    fun defaultAccentForType(type: String): Int =
        DeviceCapabilities.forType(type).defaultAccentColor ?: 0xFFE63946.toInt()

    /**
     * Effective accent color for [tv], or null when disabled.
     * Accents are off by default (`accentColor == null` or [ACCENT_OFF]) until the user picks one.
     */
    fun effectiveAccent(tv: Tv?): Int? {
        val c = tv?.accentColor ?: return null
        return if (c == ACCENT_OFF) null else c
    }

    /** Clear human-readable device type & connection label (single source of truth in [DeviceCapabilities]). */
    fun deviceTypeLabel(type: String): String = DeviceCapabilities.forType(type).deviceTypeDescription

    data class Tv(
        val id: String,
        val name: String,
        val ip: String,
        val mac: String,
        val clientKey: String,
        val udn: String = "",
        val type: String = TYPE_WEBOS,
        val accentColor: Int? = null,
        val themeId: String? = null,
        val accentOkButton: Boolean = false,
        val shortcutStyle: String? = null,
        val hiddenFromPills: Boolean = false,
    ) {
        /** Declarative feature capabilities for this device type. */
        val capabilities: DeviceCapabilities get() = DeviceCapabilities.forDevice(this)

        /** LAN host/IP for network-controlled devices (empty for Bluetooth PC / Smart Lights; strips scheme & `:port`). */
        val hostAddress: String get() {
            if (isBtPc(this) || isSmartHome(this)) return ""
            val trimmed = ip.trim()
            if (capabilities.hasHostPortAddress) {
                val noScheme = trimmed.removePrefix("http://").removePrefix("https://").substringBefore('/')
                if (noScheme.startsWith('[')) {
                    val close = noScheme.indexOf(']')
                    if (close > 1) return noScheme.substring(1, close).trim()
                }
                val colon = noScheme.lastIndexOf(':')
                if (colon > 0 && noScheme.indexOf(':') == colon) return noScheme.substring(0, colon).trim()
                return noScheme.trim()
            }
            return trimmed
        }

        /** Bluetooth Classic MAC address for Bluetooth PCs (empty for LAN devices). */
        val bluetoothAddress: String get() = if (isBtPc(this)) ip.trim() else ""
    }

    private const val LIST = "tvs"
    private const val ACTIVE = "active_tv"
    private const val SHORTCUTS = "app_shortcuts"

    // Single immutable Pair guarantees atomic cache reads without torn (rawJson, parsedList) pairs.
    @Volatile private var cachedList: Pair<String, List<Tv>>? = null

    /** Clears the in-memory parsed device cache (call after bulk SharedPreferences restore). */
    fun invalidateCache() {
        cachedList = null
    }

    /** Shortcuts are saved per device; the pre-1.35 single list belongs to whichever TV was migrated. */
    fun shortcutsKey(prefs: SharedPreferences): String =
        prefs.getString(ACTIVE, null)?.let { "${SHORTCUTS}_$it" } ?: SHORTCUTS

    /** Shortcuts key scoped explicitly to [deviceId] (safe for pinned non-active widgets/overlays). */
    fun shortcutsKeyFor(deviceId: String?): String =
        if (deviceId.isNullOrBlank()) SHORTCUTS else "${SHORTCUTS}_$deviceId"

    /** Returns a SharedPreferences key scoped to [deviceId] (or unscoped when blank). */
    fun devKeyFor(deviceId: String?, baseKey: String): String =
        if (deviceId.isNullOrBlank()) baseKey else "${baseKey}_$deviceId"

    /** Returns a SharedPreferences key scoped to the currently active device ID. */
    fun devKey(prefs: SharedPreferences, baseKey: String): String =
        devKeyFor(activeId(prefs), baseKey)

    /** Reads a per-device boolean preference scoped explicitly to [deviceId]. */
    fun devBoolFor(prefs: SharedPreferences, deviceId: String?, baseKey: String, default: Boolean): Boolean =
        prefs.getBoolean(devKeyFor(deviceId, baseKey), default)

    /** Writes a per-device boolean preference scoped explicitly to [deviceId]. */
    fun setDevBoolFor(prefs: SharedPreferences, deviceId: String?, baseKey: String, value: Boolean) {
        prefs.edit().putBoolean(devKeyFor(deviceId, baseKey), value).apply()
    }

    /** Reads a per-device boolean preference for the active device (does not bleed across devices). */
    fun devBool(prefs: SharedPreferences, baseKey: String, default: Boolean): Boolean =
        prefs.getBoolean(devKey(prefs, baseKey), default)

    /** Writes a per-device boolean preference for the active device. */
    fun setDevBool(prefs: SharedPreferences, baseKey: String, value: Boolean) {
        prefs.edit().putBoolean(devKey(prefs, baseKey), value).apply()
    }

    fun list(prefs: SharedPreferences): List<Tv> {
        migrate(prefs)
        return read(prefs)
    }

    fun activeId(prefs: SharedPreferences): String? { migrate(prefs); return prefs.getString(ACTIVE, null) }

    fun active(prefs: SharedPreferences): Tv? {
        val id = activeId(prefs) ?: return null
        return list(prefs).firstOrNull { it.id == id }
    }

    fun isSamsung(tv: Tv?): Boolean = tv?.type == TYPE_SAMSUNG

    fun activeIsSamsung(prefs: SharedPreferences): Boolean = isSamsung(active(prefs))

    fun isLgTv(tv: Tv?): Boolean = tv == null || tv.type == TYPE_WEBOS

    fun activeIsLgTv(prefs: SharedPreferences): Boolean = isLgTv(active(prefs))

    fun isShield(tv: Tv?): Boolean = tv?.type == TYPE_SHIELD

    fun activeIsShield(prefs: SharedPreferences): Boolean = isShield(active(prefs))

    fun isAndroidTv(tv: Tv?): Boolean = tv?.type == TYPE_ANDROID_TV

    fun activeIsAndroidTv(prefs: SharedPreferences): Boolean = isAndroidTv(active(prefs))

    /** True for both NVIDIA Shield and generic Android TV / Google TV devices (Remote Protocol v2). */
    fun isAndroidTvFamily(tv: Tv?): Boolean = isShield(tv) || isAndroidTv(tv)

    fun activeIsAndroidTvFamily(prefs: SharedPreferences): Boolean = isAndroidTvFamily(active(prefs))

    fun isRoku(tv: Tv?): Boolean = tv?.type == TYPE_ROKU

    fun activeIsRoku(prefs: SharedPreferences): Boolean = isRoku(active(prefs))

    fun isFireTv(tv: Tv?): Boolean = tv?.type == TYPE_FIRE_TV

    fun activeIsFireTv(prefs: SharedPreferences): Boolean = isFireTv(active(prefs))

    fun isAppleTv(tv: Tv?): Boolean = tv?.type == TYPE_APPLE_TV

    fun activeIsAppleTv(prefs: SharedPreferences): Boolean = isAppleTv(active(prefs))

    fun isVizio(tv: Tv?): Boolean = tv?.type == TYPE_VIZIO

    fun activeIsVizio(prefs: SharedPreferences): Boolean = isVizio(active(prefs))

    fun isSony(tv: Tv?): Boolean = tv?.type == TYPE_SONY

    fun activeIsSony(prefs: SharedPreferences): Boolean = isSony(active(prefs))

    fun isKodi(tv: Tv?): Boolean = tv?.type == TYPE_KODI

    fun activeIsKodi(prefs: SharedPreferences): Boolean = isKodi(active(prefs))

    fun isPlex(tv: Tv?): Boolean = tv?.type == TYPE_PLEX

    fun activeIsPlex(prefs: SharedPreferences): Boolean = isPlex(active(prefs))

    fun isJellyfin(tv: Tv?): Boolean = tv?.type == TYPE_JELLYFIN

    fun activeIsJellyfin(prefs: SharedPreferences): Boolean = isJellyfin(active(prefs))

    fun isBtPc(tv: Tv?): Boolean = tv?.type == TYPE_BT_PC

    fun activeIsBtPc(prefs: SharedPreferences): Boolean = isBtPc(active(prefs))

    fun isWifiPc(tv: Tv?): Boolean = tv?.type == TYPE_WIFI_PC

    fun activeIsWifiPc(prefs: SharedPreferences): Boolean = isWifiPc(active(prefs))

    fun isPc(tv: Tv?): Boolean = isBtPc(tv) || isWifiPc(tv)

    fun activeIsPc(prefs: SharedPreferences): Boolean = isPc(active(prefs))

    fun isSmartHome(tv: Tv?): Boolean = tv?.type == TYPE_SMART_HOME

    fun activeIsSmartHome(prefs: SharedPreferences): Boolean = isSmartHome(active(prefs))

    /** Devices currently visible on the quick-switch pill bar at the top of the remote. */
    fun visibleInPills(devices: List<Tv>): List<Tv> = devices.filter { !it.hiddenFromPills }

    /** Display name for the remote's title. */
    fun activeName(prefs: SharedPreferences): String = active(prefs)?.name ?: "TV Power"

    fun nextDefaultName(prefs: SharedPreferences, type: String = TYPE_WEBOS): String {
        val all = list(prefs)
        return when (type) {
            TYPE_SAMSUNG -> {
                val n = all.count { it.type == TYPE_SAMSUNG }
                if (n == 0) "Samsung TV" else "Samsung TV ${n + 1}"
            }
            TYPE_ROKU -> {
                val n = all.count { it.type == TYPE_ROKU }
                if (n == 0) "Roku" else "Roku ${n + 1}"
            }
            TYPE_FIRE_TV -> {
                val n = all.count { it.type == TYPE_FIRE_TV }
                if (n == 0) "Fire TV" else "Fire TV ${n + 1}"
            }
            TYPE_APPLE_TV -> {
                val n = all.count { it.type == TYPE_APPLE_TV }
                if (n == 0) "Apple TV" else "Apple TV ${n + 1}"
            }
            TYPE_VIZIO -> {
                val n = all.count { it.type == TYPE_VIZIO }
                if (n == 0) "Vizio TV" else "Vizio TV ${n + 1}"
            }
            TYPE_SONY -> {
                val n = all.count { it.type == TYPE_SONY }
                if (n == 0) "Sony TV" else "Sony TV ${n + 1}"
            }
            TYPE_KODI -> {
                val n = all.count { it.type == TYPE_KODI }
                if (n == 0) "Kodi" else "Kodi ${n + 1}"
            }
            TYPE_PLEX -> {
                val n = all.count { it.type == TYPE_PLEX }
                if (n == 0) "Plex" else "Plex ${n + 1}"
            }
            TYPE_JELLYFIN -> {
                val n = all.count { it.type == TYPE_JELLYFIN }
                if (n == 0) "Jellyfin" else "Jellyfin ${n + 1}"
            }
            TYPE_SHIELD -> {
                val n = all.count { it.type == TYPE_SHIELD }
                if (n == 0) "NVIDIA Shield" else "NVIDIA Shield ${n + 1}"
            }
            TYPE_ANDROID_TV -> {
                val n = all.count { it.type == TYPE_ANDROID_TV }
                if (n == 0) "Android TV" else "Android TV ${n + 1}"
            }
            TYPE_BT_PC, TYPE_WIFI_PC -> {
                val n = all.count { it.type == TYPE_BT_PC || it.type == TYPE_WIFI_PC }
                if (n == 0) "PC" else "PC ${n + 1}"
            }
            TYPE_SMART_HOME -> {
                val n = all.count { it.type == TYPE_SMART_HOME }
                if (n == 0) "Smart Home" else "Smart Home ${n + 1}"
            }
            else -> {
                val n = all.count { it.type == TYPE_WEBOS }
                if (n == 0) "LG TV" else "LG TV ${n + 1}"
            }
        }
    }

    /** Writes live connection credentials atomically using canonical [AppPrefs] keys. */
    fun writeLiveCredentials(
        prefs: SharedPreferences,
        ip: String,
        mac: String = "",
        clientKey: String = "",
        type: String,
    ) {
        prefs.edit()
            .putString(AppPrefs.KEY_TV_IP, ip)
            .putString(AppPrefs.KEY_TV_MAC, mac)
            .putString(AppPrefs.KEY_CLIENT_KEY, clientKey)
            .putString(AppPrefs.KEY_DEVICE_TYPE, type)
            .apply()
    }

    /** Clears live connection credentials (and optionally [ACTIVE]) using canonical [AppPrefs] keys. */
    fun clearLiveCredentials(prefs: SharedPreferences, clearActive: Boolean = false) {
        val ed = prefs.edit()
            .remove(AppPrefs.KEY_TV_IP)
            .remove(AppPrefs.KEY_TV_MAC)
            .remove(AppPrefs.KEY_CLIENT_KEY)
            .remove(AppPrefs.KEY_DEVICE_TYPE)
        if (clearActive) ed.remove(ACTIVE)
        ed.apply()
    }

    /** Writes the live connection prefs into the active entry (no-op when already in sync). */
    @Synchronized fun syncFromLive(prefs: SharedPreferences) {
        val id = prefs.getString(ACTIVE, null) ?: return
        val ip = prefs.getString(AppPrefs.KEY_TV_IP, "") ?: ""
        if (ip.isBlank()) return
        val mac = prefs.getString(AppPrefs.KEY_TV_MAC, "") ?: ""
        val key = prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: ""
        val current = read(prefs)
        val existing = current.firstOrNull { it.id == id } ?: return
        if (existing.ip == ip && existing.mac == mac && existing.clientKey == key) return
        write(prefs, current.map {
            if (it.id == id) it.copy(ip = ip, mac = mac, clientKey = key) else it
        })
    }

    /** Adds the live connection prefs as a new device and makes it the active one. */
    @Synchronized fun addFromLive(
        prefs: SharedPreferences,
        name: String,
        udn: String = "",
        type: String = TYPE_WEBOS,
        id: String = UUID.randomUUID().toString(),
    ): Tv {
        val tv = Tv(
            id,
            name.ifBlank { nextDefaultName(prefs, type) },
            prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "",
            prefs.getString(AppPrefs.KEY_TV_MAC, "") ?: "",
            prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "",
            udn,
            type,
        )
        write(prefs, read(prefs) + tv)
        prefs.edit().putString(ACTIVE, tv.id).putString(AppPrefs.KEY_DEVICE_TYPE, tv.type).apply()
        return tv
    }

    /** Inserts or replaces a device entry by ID without changing the currently active device. */
    @Synchronized internal fun upsertEntry(prefs: SharedPreferences, tv: Tv) {
        val current = read(prefs)
        val updated = if (current.any { it.id == tv.id }) {
            current.map { if (it.id == tv.id) tv else it }
        } else {
            current + tv
        }
        write(prefs, updated)
    }

    @Synchronized fun switchTo(prefs: SharedPreferences, id: String) {
        syncFromLive(prefs)
        val tv = read(prefs).firstOrNull { it.id == id } ?: return
        prefs.edit()
            .putString(ACTIVE, tv.id)
            .putString(AppPrefs.KEY_TV_IP, tv.ip)
            .putString(AppPrefs.KEY_TV_MAC, tv.mac)
            .putString(AppPrefs.KEY_CLIENT_KEY, tv.clientKey)
            .putString(AppPrefs.KEY_DEVICE_TYPE, tv.type)
            .remove(AppPrefs.KEY_LAST_VOLUME).remove(AppPrefs.KEY_LAST_MUTED).remove(AppPrefs.KEY_LAST_BRIGHTNESS)
            .apply()
    }

    /** Clears the live prefs so a new pairing starts clean; the active entry keeps its copy. */
    @Synchronized fun beginAdd(prefs: SharedPreferences) {
        syncFromLive(prefs)
        clearLiveCredentials(prefs)
    }

    /** Undo of [beginAdd] when the user backs out before pairing. */
    @Synchronized fun cancelAdd(prefs: SharedPreferences) {
        val id = prefs.getString(ACTIVE, null) ?: return
        val tv = read(prefs).firstOrNull { it.id == id } ?: return
        writeLiveCredentials(prefs, tv.ip, tv.mac, tv.clientKey, tv.type)
    }

    /** Reorders [current] to match [orderedIds]; any unlisted items remain at the end in original order. */
    fun reorderList(current: List<Tv>, orderedIds: List<String>): List<Tv> {
        if (current.size <= 1 || orderedIds.isEmpty()) return current
        val byId = current.associateBy { it.id }
        val seen = LinkedHashSet<String>(current.size)
        val result = ArrayList<Tv>(current.size)
        for (id in orderedIds) {
            if (seen.add(id)) {
                byId[id]?.let { result.add(it) }
            }
        }
        for (tv in current) {
            if (seen.add(tv.id)) {
                result.add(tv)
            }
        }
        return result
    }

    /** Persists a new user-defined order for saved devices (used left-to-right on the remote). */
    @Synchronized fun reorder(prefs: SharedPreferences, orderedIds: List<String>) {
        val current = read(prefs)
        val updated = reorderList(current, orderedIds)
        if (updated != current) {
            write(prefs, updated)
        }
    }

    /** Edits from the TV detail screen; the live prefs follow when it is the active TV. */
    @Synchronized fun update(prefs: SharedPreferences, id: String, name: String, ip: String, mac: String) {
        write(prefs, read(prefs).map {
            // A typed address may point at another TV; the old fingerprint would let the search walk it
            // back. It refills after the next registered connection.
            if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }, ip = ip.ifBlank { it.ip }, mac = mac,
                udn = if (ip.isBlank() || ip == it.ip) it.udn else "") else it
        })
        if (prefs.getString(ACTIVE, null) == id) {
            val e = prefs.edit().putString(AppPrefs.KEY_TV_MAC, mac)
            if (ip.isNotBlank()) e.putString(AppPrefs.KEY_TV_IP, ip)
            e.apply()
        }
    }

    /** Updates the saved client key/token for a specific device ID without corrupting another active device. */
    @Synchronized fun updateClientKey(prefs: SharedPreferences, id: String, clientKey: String) {
        write(prefs, read(prefs).map { if (it.id == id) it.copy(clientKey = clientKey) else it })
        if (prefs.getString(ACTIVE, null) == id) {
            prefs.edit().putString(AppPrefs.KEY_CLIENT_KEY, clientKey).apply()
        }
    }

    /** Updates the saved `ip` / `host:port` endpoint while preserving the device's Bonjour/UDN fingerprint. */
    @Synchronized fun updateEndpoint(prefs: SharedPreferences, id: String, ip: String) {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return
        write(prefs, read(prefs).map { if (it.id == id) it.copy(ip = trimmed) else it })
        if (prefs.getString(ACTIVE, null) == id) {
            prefs.edit().putString(AppPrefs.KEY_TV_IP, trimmed).apply()
        }
    }

    /** Which saved device a discovered one is, if any: by fingerprint when both sides have one, else by address. */
    fun match(prefs: SharedPreferences, ip: String, udn: String?, type: String = TYPE_WEBOS): Tv? =
        list(prefs).filter { it.type == type }.firstOrNull { tv ->
            if (!udn.isNullOrBlank() && tv.udn.isNotBlank()) tv.udn == udn else tv.ip == ip
        }

    /**
     * Gives a TV its new address after a search found it there. Does nothing unless the TV still has
     * the address the search started from, so a switch or an edit made while it ran wins.
     * The live prefs follow only when this is the active TV.
     */
    @Synchronized fun healIp(prefs: SharedPreferences, id: String, fromIp: String, toIp: String): Boolean {
        if (toIp.isBlank() || toIp == fromIp) return false
        val tv = list(prefs).firstOrNull { it.id == id } ?: return false
        val active = prefs.getString(ACTIVE, null) == id
        val current = if (active) prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "" else tv.ip
        if (current != fromIp) return false
        write(prefs, read(prefs).map { if (it.id == id) it.copy(ip = toIp) else it })
        if (active) prefs.edit().putString(AppPrefs.KEY_TV_IP, toIp).apply()
        return true
    }

    /** Stores the fingerprint of a TV that was saved without one; never replaces an existing one. */
    @Synchronized fun fillUdn(prefs: SharedPreferences, id: String, ip: String, udn: String): Boolean {
        if (udn.isBlank()) return false
        val tv = list(prefs).firstOrNull { it.id == id } ?: return false
        val active = prefs.getString(ACTIVE, null) == id
        val current = if (active) prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "" else tv.ip
        if (tv.udn.isNotBlank() || current != ip || list(prefs).any { sameUdn(it.udn, udn) }) return false
        write(prefs, read(prefs).map { if (it.id == id) it.copy(udn = udn) else it })
        return true
    }

    @Synchronized fun rename(prefs: SharedPreferences, id: String, name: String) {
        if (name.isBlank()) return
        write(prefs, read(prefs).map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    /** Updates per-device visual identity: accent color (null = off, else ARGB) and theme override (null = follow global). */
    @Synchronized fun updateAppearance(prefs: SharedPreferences, id: String, accentColor: Int?, themeId: String?) {
        val cleanTheme = themeId?.trim()?.takeIf { it.isNotEmpty() }
        write(prefs, read(prefs).map {
            if (it.id == id) it.copy(accentColor = accentColor, themeId = cleanTheme) else it
        })
    }

    /** Enables or disables the device accent ring on the D-pad OK button for a single device profile. */
    @Synchronized fun updateAccentOkButton(prefs: SharedPreferences, id: String, enabled: Boolean) {
        write(prefs, read(prefs).map {
            if (it.id == id) it.copy(accentOkButton = enabled) else it
        })
    }

    /** Updates the TV shortcut display style ("icons" vs "buttons") for a single device profile. */
    @Synchronized fun updateShortcutStyle(prefs: SharedPreferences, id: String, style: String) {
        write(prefs, read(prefs).map {
            if (it.id == id) it.copy(shortcutStyle = style) else it
        })
    }

    /** Shows or hides a saved device on the top quick-switch pill bar without removing it. */
    @Synchronized fun setHiddenFromPills(prefs: SharedPreferences, id: String, hidden: Boolean) {
        write(prefs, read(prefs).map {
            if (it.id == id) it.copy(hiddenFromPills = hidden) else it
        })
    }

    /** Clears per-device theme overrides referencing a deleted custom theme. */
    @Synchronized fun clearThemeReference(prefs: SharedPreferences, deletedThemeId: String) {
        val current = read(prefs)
        if (current.none { it.themeId == deletedThemeId }) return
        write(prefs, current.map {
            if (it.themeId == deletedThemeId) it.copy(themeId = null) else it
        })
    }

    /** Removes a TV; if it was active, the first remaining one takes over, or the live prefs are cleared. */
    @Synchronized fun remove(prefs: SharedPreferences, id: String) {
        syncFromLive(prefs)
        val rest = read(prefs).filter { it.id != id }
        write(prefs, rest)
        DevicePrefKeys.removeForDevice(prefs, id)
        PcShortcutStore.removeForDevice(prefs, id)
        PcModePrefs.removeForDevice(prefs, id)
        TvHdmiLink.removeForDevice(prefs, id)
        com.nic.lgpower.devices.common.VolumeTargetLink.removeForDevice(prefs, id)
        com.nic.lgpower.devices.plex.PlexClient.removeForDevice(prefs, id)
        SmartHomeStore.removeForProfile(prefs, id)
        RemoteExtraButton.resetToDefaults(prefs, id)
        AppExecutors.evictDeviceQueue(id)
        if (prefs.getString(ACTIVE, null) == id) {
            val next = rest.firstOrNull()
            if (next != null) switchTo(prefs, next.id)
            else clearLiveCredentials(prefs, clearActive = true)
        }
    }

    // Installs from before saved TVs existed have only the flat prefs
    private fun migrate(prefs: SharedPreferences) {
        if (prefs.contains(LIST)) return
        synchronized(this) {
            if (prefs.contains(LIST)) return
            val ip = prefs.getString(AppPrefs.KEY_TV_IP, "") ?: ""
            if (ip.isBlank()) {
                write(prefs, emptyList())
                return
            }
            val tv = Tv(
                UUID.randomUUID().toString(),
                "LG TV",
                ip,
                prefs.getString(AppPrefs.KEY_TV_MAC, "") ?: "",
                prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "",
            )
            write(prefs, listOf(tv))
            val e = prefs.edit().putString(ACTIVE, tv.id)
            prefs.getString(SHORTCUTS, null)?.let { e.putString("${SHORTCUTS}_${tv.id}", it) }
            e.apply()
        }
    }

    private fun read(prefs: SharedPreferences): List<Tv> {
        val raw = prefs.getString(LIST, "[]") ?: "[]"
        val snap = cachedList
        if (snap != null && snap.first == raw) return snap.second
        val parsed = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val accent = if (o.has("accent") && !o.isNull("accent")) o.getInt("accent") else null
                val themeId = if (o.has("theme") && !o.isNull("theme")) o.optString("theme").ifBlank { null } else null
                val accentOk = o.optBoolean("accent_ok", false)
                val shortcutStyle = if (o.has("shortcut_style") && !o.isNull("shortcut_style"))
                    o.optString("shortcut_style").ifBlank { null } else null
                val hiddenPills = o.optBoolean("hidden_pills", false)
                Tv(
                    o.getString("id"),
                    o.getString("name"),
                    o.optString("ip"),
                    o.optString("mac"),
                    o.optString("key"),
                    o.optString("udn"),
                    o.optString("type").ifBlank { TYPE_WEBOS },
                    accent,
                    themeId,
                    accentOk,
                    shortcutStyle,
                    hiddenPills,
                )
            }
        }.getOrDefault(emptyList())
        cachedList = raw to parsed
        return parsed
    }

    private fun write(prefs: SharedPreferences, tvs: List<Tv>) {
        val arr = JSONArray()
        tvs.forEach {
            val obj = JSONObject()
                .put("id", it.id)
                .put("name", it.name)
                .put("ip", it.ip)
                .put("mac", it.mac)
                .put("key", it.clientKey)
                .put("udn", it.udn)
                .put("type", it.type)
            if (it.accentColor != null) obj.put("accent", it.accentColor)
            if (!it.themeId.isNullOrBlank()) obj.put("theme", it.themeId)
            if (it.accentOkButton) obj.put("accent_ok", true)
            if (!it.shortcutStyle.isNullOrBlank()) obj.put("shortcut_style", it.shortcutStyle)
            if (it.hiddenFromPills) obj.put("hidden_pills", true)
            arr.put(obj)
        }
        val json = arr.toString()
        prefs.edit().putString(LIST, json).apply()
        cachedList = json to tvs
    }
}
