package com.nic.lgpower.core

import android.content.SharedPreferences

/**
 * Single source of truth for per-device preference key naming, device-deletion cleanup,
 * and per-phone `.tvpower` backup exclusions.
 *
 * Register any new per-device preference prefix or per-phone ephemeral key here so
 * [TvStore.remove] and [SettingsBackup] stay automatically in sync.
 */
object DevicePrefKeys {

    /** Flat per-device keys stored as `"<prefix>_<deviceId>"`. */
    val PER_DEVICE_KEY_PREFIXES: List<String> = listOf(
        "app_shortcuts",
        "shortcuts",
        "shortcuts_cleared",
        "wake_action",
        "right_pill",
        RemotePrefs.PREF_PAD_INSTEAD_OF_DPAD,
        RemotePrefs.PREF_DEFAULT_NAV_PAD,
        RemotePrefs.PREF_FULLSCREEN_TOUCHPAD,
        RemotePrefs.PREF_TOUCHPAD_HAPTIC,
        RemotePrefs.PREF_SWIPE_PAD_HAPTIC,
        RemotePrefs.PREF_SHOW_VOLUME_BUTTONS,
        RemotePrefs.PREF_VOLUME_SWIPE,
        RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS,
        RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER,
        RemotePrefs.PREF_BRIGHTNESS_SWIPE,
        "samsung_frame",
        "inputs_cache",
        "lg_sound_tab",
        "lg_pic_range",
        "air_mouse_enabled",
        "air_mouse_sensitivity",
        "air_mouse_scroll_side",
        "air_mouse_click_size",
        "appletv_creds",
        "kbd_refused",
        "tv_sw",
    )

    /** Scoped multi-key prefixes stored as `"<prefix>_<deviceId>_<subKey>"`. */
    val PER_DEVICE_SCOPED_PREFIXES: List<String> = listOf(
        "lg_pic_range",
    )

    /** Device-local ephemeral or per-phone identity keys that must not migrate across phones. */
    val EXCLUDED_BACKUP_KEYS: Set<String> = setOf(
        "update_last_check_ms",
        "update_skipped_version",
        "update_pending_install_version",
        "update_pending_install_at_ms",
        "tour_pending",
        "tour_settings_pending",
        "skipped_first_run_setup",
        "last_seen_version",
        "mini_remote_lockscreen",
        "mini_remote_persistent",
        "plex_client_identifier",
        "vizio_pair_device_id",
        "shield_client_priv_b64",
        "shield_client_cert_b64",
        "shield_client_install_id",
        "jellyfin_client_device_id",
        "samsung_client_install_id",
    )

    /** Launcher-assigned widget IDs, retired QS tile prefs, per-phone keys, and derived caches. */
    val EXCLUDED_BACKUP_PREFIXES: List<String> = listOf(
        "widget_cfg_v2_",
        "shortcut_widget_",
        "qs_tile",
        "dev_demo_",
        "appletv_creds_",
        "shield_mouse_key_",
        "shield_mouse_cert_",
        "shield_mouse_fp_",
        "color_",
        "wifi_pc_v2_pin_",
        "samsung_client_name_",
    )

    /** True when [key] is phone-specific or ephemeral and should be skipped by `.tvpower` backups. */
    fun isExcludedFromBackup(key: String): Boolean =
        key in EXCLUDED_BACKUP_KEYS ||
            EXCLUDED_BACKUP_PREFIXES.any { key.startsWith(it) } ||
            key.contains("_demo_") ||
            key.endsWith("_demo")

    /**
     * Removes all flat and scoped per-device preference keys owned by [deviceId]
     * (including `last_muted_<id>`, `inputs_cache_<id>`, `lg_sound_tab_<id>`, and
     * `lg_pic_range_<id>_*`).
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
