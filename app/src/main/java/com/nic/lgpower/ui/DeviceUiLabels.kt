package com.nic.lgpower.ui

import android.content.Context
import androidx.annotation.StringRes
import com.nic.lgpower.R
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.devices.pc.GamepadPreset
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.webos.WakeAction

/**
 * UI-layer string resource mappings for UI-agnostic device models in `devices/`.
 * Keeps `devices/` free of `R.string.*` coupling so device protocols can be reused in other UIs.
 */

@StringRes
fun RemoteDriver.ProbeReason?.toStringRes(): Int = when (this) {
    RemoteDriver.ProbeReason.ACCEPT_ADB_PROMPT -> R.string.quickpad_accept_adb_fire_tv
    RemoteDriver.ProbeReason.REPAIR_APPLE_TV -> R.string.quickpad_repair_apple_tv
    RemoteDriver.ProbeReason.CHECK_JELLYFIN_LOGIN -> R.string.quickpad_check_jellyfin_login
    RemoteDriver.ProbeReason.NO_JELLYFIN_PLAYER -> R.string.quickpad_no_jellyfin_player
    RemoteDriver.ProbeReason.CHECK_KODI_LOGIN -> R.string.quickpad_check_kodi_login
    RemoteDriver.ProbeReason.OPEN_PLEX_PLAYER -> R.string.quickpad_open_plex_player
    null -> R.string.quickpad_not_connected_retry
}

@StringRes
fun GamepadPreset.labelRes(): Int = when (this) {
    GamepadPreset.FPS -> R.string.pc_gamepad_preset_fps
    GamepadPreset.PLATFORMER -> R.string.pc_gamepad_preset_platformer
    GamepadPreset.RETRO -> R.string.pc_gamepad_preset_retro
    GamepadPreset.CUSTOM -> R.string.pc_gamepad_preset_custom
}

@StringRes
fun PcShortcutStore.SystemAction.confirmMessageRes(): Int? = when (this) {
    PcShortcutStore.SystemAction.SLEEP -> R.string.pc_confirm_sleep
    PcShortcutStore.SystemAction.REBOOT -> R.string.pc_confirm_reboot
    PcShortcutStore.SystemAction.SHUTDOWN -> R.string.pc_confirm_shutdown
    else -> null
}

fun PcShortcutStore.SystemAction.confirmMessage(context: Context): String? =
    confirmMessageRes()?.let { context.getString(it) }

@StringRes
fun PcShortcutStore.ButtonSize.labelRes(): Int = when (this) {
    PcShortcutStore.ButtonSize.SMALL -> R.string.pc_size_label_small
    PcShortcutStore.ButtonSize.MEDIUM -> R.string.settings_pc_shortcut_size_medium
    PcShortcutStore.ButtonSize.LARGE -> R.string.pc_size_label_large
}

fun PcShortcutStore.ButtonSize.label(context: Context): String = context.getString(labelRes())

fun PcShortcutStore.CategoryInfo.localizedLabel(context: Context): String {
    if (!isBuiltIn) return label
    val res = when (key) {
        PcShortcutStore.Category.CUSTOM.key -> R.string.pc_cat_top_bar
        PcShortcutStore.PC_APPS_CATEGORY_KEY -> R.string.pc_cat_pc_apps
        PcShortcutStore.Category.MEDIA.key -> R.string.pc_cat_media
        PcShortcutStore.Category.MISC.key -> R.string.pc_cat_misc
        PcShortcutStore.Category.DISPLAY.key -> R.string.pc_cat_display
        PcShortcutStore.Category.POWER.key -> R.string.pc_cat_power
        else -> 0
    }
    return if (res != 0) context.getString(res) else label
}

fun PcShortcutStore.SystemAction.localizedLabel(context: Context): String = when (this) {
    PcShortcutStore.SystemAction.DISPLAY_INTERNAL -> context.getString(R.string.pc_sys_display_internal)
    PcShortcutStore.SystemAction.DISPLAY_CLONE -> context.getString(R.string.pc_sys_display_clone)
    PcShortcutStore.SystemAction.DISPLAY_EXTEND -> context.getString(R.string.pc_sys_display_extend)
    PcShortcutStore.SystemAction.DISPLAY_EXTERNAL -> context.getString(R.string.pc_sys_display_external)
    PcShortcutStore.SystemAction.WAKE_ON_LAN -> context.getString(R.string.pc_sys_wol)
    PcShortcutStore.SystemAction.LOCK -> context.getString(R.string.pc_sys_lock)
    PcShortcutStore.SystemAction.SLEEP -> context.getString(R.string.pc_sys_sleep)
    PcShortcutStore.SystemAction.MONITOR_OFF -> context.getString(R.string.pc_sys_monitor_off)
    PcShortcutStore.SystemAction.REBOOT -> context.getString(R.string.pc_sys_reboot)
    PcShortcutStore.SystemAction.SHUTDOWN -> context.getString(R.string.pc_sys_shutdown)
    PcShortcutStore.SystemAction.SEND_FILES -> context.getString(R.string.pc_action_send_files)
    PcShortcutStore.SystemAction.SHARE -> context.getString(R.string.common_share)
}

fun WakeAction.Action.display(context: Context): String = when (kind) {
    WakeAction.HOME -> context.getString(R.string.settings_wake_action_home)
    WakeAction.STAY -> context.getString(R.string.wake_action_stay)
    else -> label
}
