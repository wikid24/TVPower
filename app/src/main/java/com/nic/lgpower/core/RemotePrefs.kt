package com.nic.lgpower.core

import android.content.SharedPreferences

/**
 * Shared per-device remote preference keys & helpers used across `core/`, `ui/main/`,
 * `ui/settings/`, and `ui/quickpad/`.
 */
object RemotePrefs {
    const val PREF_PAD_INSTEAD_OF_DPAD = "touchpad_instead_of_dpad"
    const val PREF_DEFAULT_NAV_PAD = "default_nav_pad"
    const val PREF_FULLSCREEN_TOUCHPAD = "fullscreen_touchpad"
    const val PREF_TOUCHPAD_HAPTIC = "touchpad_haptic"
    const val PREF_SWIPE_PAD_HAPTIC = "swipe_pad_haptic"
    const val PREF_SHOW_VOLUME_BUTTONS = "show_volume_buttons"
    const val PREF_VOLUME_SWIPE = "volume_swipe"
    const val PREF_SHOW_CHANNEL_BUTTONS = "show_channel_buttons"
    const val PREF_SHOW_BRIGHTNESS_SLIDER = "show_brightness_slider"
    const val PREF_BRIGHTNESS_SWIPE = "brightness_swipe"
    const val PREF_SHORTCUT_STYLE = "shortcut_style"
    const val PREF_SWAP_PILLS = "swap_left_right_pills"

    const val STYLE_ICONS = "icons"
    const val STYLE_BUTTONS = "buttons"

    fun isSwapPills(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(PREF_SWAP_PILLS, false)

    fun setSwapPills(prefs: SharedPreferences, swapped: Boolean) =
        prefs.edit().putBoolean(PREF_SWAP_PILLS, swapped).apply()

    fun getShortcutStyle(prefs: SharedPreferences): String =
        TvStore.active(prefs)?.shortcutStyle
            ?: prefs.getString(PREF_SHORTCUT_STYLE, STYLE_ICONS)
            ?: STYLE_ICONS
}

/** What the pill on the right of the d-pad controls (LG webOS). */
enum class RightPill(val key: String, @param:androidx.annotation.StringRes val labelRes: Int) {
    BRIGHTNESS("brightness", com.nic.lgpower.R.string.right_pill_brightness),
    CHANNEL("channel", com.nic.lgpower.R.string.right_pill_channel);

    companion object {
        private const val PREF = "right_pill"

        fun get(prefs: SharedPreferences, deviceId: String? = TvStore.activeId(prefs)): RightPill =
            when (prefs.getString(TvStore.devKeyFor(deviceId, PREF), null)) {
                CHANNEL.key -> CHANNEL
                BRIGHTNESS.key, "brightness_slider", "brightness_buttons" -> BRIGHTNESS
                else -> BRIGHTNESS
            }

        fun set(prefs: SharedPreferences, mode: RightPill, deviceId: String? = TvStore.activeId(prefs)) =
            prefs.edit().putString(TvStore.devKeyFor(deviceId, PREF), mode.key).apply()
    }
}
