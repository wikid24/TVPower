package com.nic.lgpower.core

import com.nic.lgpower.quickaccess.QuickAccessPrefs

/**
 * Single declarative schema for TV Power's `SharedPreferences` keys.
 *
 * Centralizes expected value types, `.tvpower` backup inclusion/priority/exclusion rules, and
 * per-device deletion cleanup in one registry so [DevicePrefKeys] and [SettingsBackup] can never
 * drift out of sync.
 *
 * Prefix rules are automatically matched **longest-prefix-first**, structurally eliminating
 * prefix-shadowing bugs (e.g. `shortcuts_cleared_` vs `shortcuts_`, `remote_extras_configured_`
 * vs `remote_extras_hidden_`).
 */
object PrefSchema {

    enum class ValueType { STRING, BOOLEAN, INT, LONG, FLOAT, STRING_SET }

    enum class BackupPolicy {
        /** Included in `.tvpower` backups normally. */
        PORTABLE,
        /** Restored first during `.tvpower` import so truncation caps never drop device profiles/tokens. */
        PRIORITY,
        /** Strictly local/ephemeral to this phone; excluded from export and preserved on local restore. */
        EXCLUDED,
    }

    data class ExactRule(
        val key: String,
        val type: ValueType? = null,
        val backup: BackupPolicy = BackupPolicy.PORTABLE,
    )

    data class PrefixRule(
        val prefix: String,
        val type: ValueType? = null,
        val backup: BackupPolicy = BackupPolicy.PORTABLE,
        /** True when `"<prefix><deviceId>"` should be removed by [DevicePrefKeys.removeForDevice]. */
        val perDeviceCleanup: Boolean = false,
        /** True when `"<prefix><deviceId>_<subKey>"` scoped keys should also be removed on delete. */
        val scopedCleanup: Boolean = false,
    )

    val EXACT_RULES: List<ExactRule> = listOf(
        // Priority active-device & profile keys
        ExactRule("tvs", ValueType.STRING, BackupPolicy.PRIORITY),
        ExactRule("active_tv", ValueType.STRING, BackupPolicy.PRIORITY),
        ExactRule(AppPrefs.KEY_TV_IP, ValueType.STRING, BackupPolicy.PRIORITY),
        ExactRule(AppPrefs.KEY_TV_MAC, ValueType.STRING, BackupPolicy.PRIORITY),
        ExactRule(AppPrefs.KEY_CLIENT_KEY, ValueType.STRING, BackupPolicy.PRIORITY),
        ExactRule(AppPrefs.KEY_DEVICE_TYPE, ValueType.STRING, BackupPolicy.PRIORITY),

        // Portable typed string prefs
        ExactRule(AppLocaleManager.PREF_APP_LANGUAGE, ValueType.STRING),
        ExactRule(com.nic.lgpower.ui.theme.ThemeManager.PREF_KEY, ValueType.STRING),
        ExactRule(RemotePrefs.PREF_SHORTCUT_STYLE, ValueType.STRING),
        ExactRule(QuickAccessPrefs.KEY_MINI_TARGET, ValueType.STRING),
        ExactRule(QuickAccessPrefs.KEY_MINI_BUTTONS, ValueType.STRING),
        ExactRule("pc_gamepad_mode", ValueType.STRING),
        ExactRule("pc_gamepad_preset", ValueType.STRING),
        ExactRule("pc_gamepad_custom_map", ValueType.STRING),
        ExactRule(com.nic.lgpower.devices.smarthome.HomeAssistantDriver.PREF_LAST_URL, ValueType.STRING),

        // Portable typed boolean prefs
        ExactRule("keep_screen_on", ValueType.BOOLEAN),
        ExactRule(RemotePrefs.PREF_SWAP_PILLS, ValueType.BOOLEAN),
        ExactRule("auto_check_updates", ValueType.BOOLEAN),
        ExactRule(AppPrefs.KEY_LAST_MUTED, ValueType.BOOLEAN),
        ExactRule(QuickAccessPrefs.KEY_MINI_ENABLED, ValueType.BOOLEAN),
        ExactRule(QuickAccessPrefs.KEY_MINI_SHOW_DPAD, ValueType.BOOLEAN),
        ExactRule(QuickAccessPrefs.KEY_AUTO_HIDE_AWAY, ValueType.BOOLEAN),
        ExactRule(QuickAccessPrefs.KEY_KEEP_BT_WIDGET_CONNECTED, ValueType.BOOLEAN),

        // Portable typed int prefs
        ExactRule(AppPrefs.KEY_LAST_VOLUME, ValueType.INT),
        ExactRule(AppPrefs.KEY_LAST_BRIGHTNESS, ValueType.INT),
        ExactRule("pc_gamepad_look_sens", ValueType.INT),
        ExactRule("wake_hint_after_s", ValueType.INT),

        // Portable typed string-set prefs
        ExactRule("home_lan_fingerprints", ValueType.STRING_SET),

        // Phone-local / ephemeral excluded keys
        ExactRule("update_last_check_ms", backup = BackupPolicy.EXCLUDED),
        ExactRule("update_skipped_version", backup = BackupPolicy.EXCLUDED),
        ExactRule("update_pending_install_version", backup = BackupPolicy.EXCLUDED),
        ExactRule("update_pending_install_at_ms", backup = BackupPolicy.EXCLUDED),
        ExactRule("tour_pending", backup = BackupPolicy.EXCLUDED),
        ExactRule("tour_settings_pending", backup = BackupPolicy.EXCLUDED),
        ExactRule("skipped_first_run_setup", backup = BackupPolicy.EXCLUDED),
        ExactRule("last_seen_version", backup = BackupPolicy.EXCLUDED),
        ExactRule("mini_remote_lockscreen", backup = BackupPolicy.EXCLUDED),
        ExactRule("mini_remote_persistent", backup = BackupPolicy.EXCLUDED),
        ExactRule("plex_client_identifier", backup = BackupPolicy.EXCLUDED),
        ExactRule("vizio_pair_device_id", backup = BackupPolicy.EXCLUDED),
        ExactRule("shield_client_priv_b64", backup = BackupPolicy.EXCLUDED),
        ExactRule("shield_client_cert_b64", backup = BackupPolicy.EXCLUDED),
        ExactRule("shield_client_install_id", backup = BackupPolicy.EXCLUDED),
        ExactRule("jellyfin_client_device_id", backup = BackupPolicy.EXCLUDED),
        ExactRule("samsung_client_install_id", backup = BackupPolicy.EXCLUDED),
    )

    val PREFIX_RULES: List<PrefixRule> = listOf(
        // Priority portable prefixes
        PrefixRule("smart_devices_", ValueType.STRING, BackupPolicy.PRIORITY),
        PrefixRule("ha_token_", ValueType.STRING, BackupPolicy.PRIORITY),
        PrefixRule(com.nic.lgpower.devices.plex.PlexClient.PREF_PLEX_SERVER_TOKEN, ValueType.STRING, BackupPolicy.PRIORITY),
        PrefixRule(com.nic.lgpower.devices.plex.PlexClient.PREF_PLEX_SERVER_ADDR, ValueType.STRING),

        // Per-device portable prefs (cleaned up on TvStore.remove)
        PrefixRule("app_shortcuts_", ValueType.STRING, perDeviceCleanup = true),
        PrefixRule("shortcuts_", ValueType.STRING, perDeviceCleanup = true),
        PrefixRule("shortcuts_cleared_", ValueType.BOOLEAN, perDeviceCleanup = true),
        PrefixRule("remote_extras_configured_", ValueType.BOOLEAN, perDeviceCleanup = true),
        PrefixRule("remote_extras_hidden_", ValueType.STRING, perDeviceCleanup = true),
        PrefixRule("device_muted_", ValueType.BOOLEAN, perDeviceCleanup = true),
        PrefixRule("wake_action_", perDeviceCleanup = true),
        PrefixRule("right_pill_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_PAD_INSTEAD_OF_DPAD}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_DEFAULT_NAV_PAD}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_FULLSCREEN_TOUCHPAD}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_TOUCHPAD_HAPTIC}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_SWIPE_PAD_HAPTIC}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_SHOW_VOLUME_BUTTONS}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_VOLUME_SWIPE}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER}_", perDeviceCleanup = true),
        PrefixRule("${RemotePrefs.PREF_BRIGHTNESS_SWIPE}_", perDeviceCleanup = true),
        PrefixRule("samsung_frame_", perDeviceCleanup = true),
        PrefixRule("inputs_cache_", perDeviceCleanup = true),
        PrefixRule("lg_sound_tab_", perDeviceCleanup = true),
        PrefixRule("lg_pic_range_", perDeviceCleanup = true, scopedCleanup = true),
        PrefixRule("air_mouse_enabled_", perDeviceCleanup = true),
        PrefixRule("air_mouse_sensitivity_", perDeviceCleanup = true),
        PrefixRule("air_mouse_scroll_side_", perDeviceCleanup = true),
        PrefixRule("air_mouse_click_size_", perDeviceCleanup = true),
        PrefixRule("kbd_refused_", perDeviceCleanup = true),
        PrefixRule("tv_sw_", perDeviceCleanup = true),

        // Excluded phone-local / per-device prefixes
        PrefixRule("appletv_creds_", backup = BackupPolicy.EXCLUDED, perDeviceCleanup = true),
        PrefixRule("widget_cfg_v2_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("shortcut_widget_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("qs_tile", backup = BackupPolicy.EXCLUDED),
        PrefixRule("dev_demo_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("shield_mouse_key_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("shield_mouse_cert_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("shield_mouse_fp_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("color_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("wifi_pc_v2_pin_", backup = BackupPolicy.EXCLUDED),
        PrefixRule("samsung_client_name_", backup = BackupPolicy.EXCLUDED),
    )

    private val exactByKey: Map<String, ExactRule> = EXACT_RULES.associateBy { it.key }
    private val prefixRulesByLength: List<PrefixRule> = PREFIX_RULES.sortedByDescending { it.prefix.length }

    val EXCLUDED_EXACT_KEYS: Set<String> =
        EXACT_RULES.filter { it.backup == BackupPolicy.EXCLUDED }.mapTo(LinkedHashSet()) { it.key }

    val EXCLUDED_PREFIXES: List<String> =
        PREFIX_RULES.filter { it.backup == BackupPolicy.EXCLUDED }.map { it.prefix }

    val PER_DEVICE_FLAT_PREFIXES: List<String> =
        PREFIX_RULES.filter { it.perDeviceCleanup }.map { it.prefix.removeSuffix("_") }

    val PER_DEVICE_SCOPED_PREFIXES: List<String> =
        PREFIX_RULES.filter { it.scopedCleanup }.map { it.prefix.removeSuffix("_") }

    fun criticalKeysOf(type: ValueType): Set<String> =
        EXACT_RULES.filter { it.type == type && it.backup != BackupPolicy.EXCLUDED }
            .mapTo(LinkedHashSet()) { it.key }

    /** Resolves the declared [ValueType] for [key] using exact match first, then longest prefix match. */
    fun expectedTypeFor(key: String): ValueType? {
        exactByKey[key]?.let { return it.type }
        return prefixRulesByLength.firstOrNull { key.startsWith(it.prefix) }?.type
    }

    /** True when [key] should be restored ahead of general preferences during `.tvpower` import. */
    fun isPriorityRestoreKey(key: String): Boolean {
        exactByKey[key]?.let { return it.backup == BackupPolicy.PRIORITY }
        return prefixRulesByLength.firstOrNull { key.startsWith(it.prefix) }?.backup == BackupPolicy.PRIORITY
    }

    /** True when [key] is phone-specific or ephemeral and must be excluded from `.tvpower` backups. */
    fun isExcludedFromBackup(key: String): Boolean {
        if (key in EXCLUDED_EXACT_KEYS) return true
        if (EXCLUDED_PREFIXES.any { key.startsWith(it) }) return true
        return key.contains("_demo_") || key.endsWith("_demo")
    }
}
