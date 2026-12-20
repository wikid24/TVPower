package com.nic.lgpower.core

import android.content.SharedPreferences

/** What the pill on the right of the d-pad does. */
enum class RightPill(val key: String, val label: String) {
    BRIGHTNESS("brightness", "Brightness"),
    CHANNEL("channel", "Channel buttons");

    companion object {
        private const val PREF = "right_pill"

        fun get(prefs: SharedPreferences): RightPill =
            when (prefs.getString(TvStore.devKey(prefs, PREF), null)) {
                CHANNEL.key -> CHANNEL
                BRIGHTNESS.key, "brightness_slider", "brightness_buttons" -> BRIGHTNESS
                else -> BRIGHTNESS
            }

        fun set(prefs: SharedPreferences, mode: RightPill) =
            prefs.edit().putString(TvStore.devKey(prefs, PREF), mode.key).apply()
    }
}
