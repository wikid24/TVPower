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

fun WakeAction.Action.display(context: Context): String = when (kind) {
    WakeAction.HOME -> context.getString(R.string.settings_wake_action_home)
    WakeAction.STAY -> context.getString(R.string.wake_action_stay)
    else -> label
}
