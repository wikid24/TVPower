package com.nic.lgpower.core

import android.content.SharedPreferences

/**
 * Facade over [PrefSchema] for per-device preference cleanup and `.tvpower` backup exclusions.
 *
 * Register any new per-device preference prefix or phone-local key in [PrefSchema] so
 * [TvStore.remove] and [SettingsBackup] stay automatically in sync.
 */
object DevicePrefKeys {

    /** Flat per-device key prefixes stored as `"<prefix>_<deviceId>"`. */
    val PER_DEVICE_KEY_PREFIXES: List<String> get() = PrefSchema.PER_DEVICE_FLAT_PREFIXES

    /** Scoped multi-key prefixes stored as `"<prefix>_<deviceId>_<subKey>"`. */
    val PER_DEVICE_SCOPED_PREFIXES: List<String> get() = PrefSchema.PER_DEVICE_SCOPED_PREFIXES

    /** Device-local ephemeral or per-phone identity keys that must not migrate across phones. */
    val EXCLUDED_BACKUP_KEYS: Set<String> get() = PrefSchema.EXCLUDED_EXACT_KEYS

    /** Launcher-assigned widget IDs, retired QS tile prefs, per-phone keys, and derived caches. */
    val EXCLUDED_BACKUP_PREFIXES: List<String> get() = PrefSchema.EXCLUDED_PREFIXES

    /** True when [key] is phone-specific or ephemeral and should be skipped by `.tvpower` backups. */
    fun isExcludedFromBackup(key: String): Boolean = PrefSchema.isExcludedFromBackup(key)

    /**
     * Removes all flat and scoped per-device preference keys owned by [deviceId]
     * (including `device_muted_<id>`, `inputs_cache_<id>`, `lg_sound_tab_<id>`,
     * `remote_extras_*_<id>`, and `lg_pic_range_<id>_*`).
     */
    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        if (deviceId.isBlank()) return
        val editor = prefs.edit()
        PER_DEVICE_KEY_PREFIXES.forEach { prefix ->
            editor.remove("${prefix}_$deviceId")
        }
        editor.remove(AppPrefs.muteKeyForDevice(deviceId))
        val scopedHeads = PER_DEVICE_SCOPED_PREFIXES.map { "${it}_${deviceId}_" }
        prefs.all.keys.forEach { key ->
            if (scopedHeads.any { key.startsWith(it) }) {
                editor.remove(key)
            }
        }
        editor.apply()
    }
}
