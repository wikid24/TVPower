package com.nic.lgpower.devices.pc

import android.content.SharedPreferences
import androidx.core.content.edit
import com.nic.lgpower.core.TvStore

/**
 * Per-PC remote layout preferences (Couch Remote mode, trackpad overlay buttons).
 */
object PcModePrefs {

    private const val PREF_COUCH_MODE = "pc_couch_mode_"
    private const val PREF_SHOW_MOUSE_BUTTONS = "pc_show_mouse_buttons_"
    private const val PREF_SHOW_AUDIO = "pc_show_audio_"
    private const val PREF_SHOW_GAMEPAD = "pc_show_gamepad_"
    private const val PREF_SHOW_NOW_PLAYING = "pc_show_now_playing_"
    private const val PREF_NOW_PLAYING_LOC = "pc_now_playing_loc_"
    private const val PREF_LANDSCAPE_SWAPPED = "pc_landscape_swapped_"
    private const val PREF_LANDSCAPE_TAB = "pc_landscape_tab_"

    enum class NowPlayingLocation(val key: String) {
        TRACKPAD("trackpad"),
        MORE_MENU("more"),
        HIDDEN("hidden");

        companion object {
            fun fromKey(raw: String?): NowPlayingLocation? =
                entries.firstOrNull { it.key == raw }
        }
    }

    fun isCouchMode(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        return prefs.getBoolean("$PREF_COUCH_MODE$id", false)
    }

    fun setCouchMode(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit { putBoolean("$PREF_COUCH_MODE$pcId", enabled) }
    }

    fun isShowMouseButtons(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return true
        return prefs.getBoolean("$PREF_SHOW_MOUSE_BUTTONS$id", true)
    }

    fun setShowMouseButtons(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit { putBoolean("$PREF_SHOW_MOUSE_BUTTONS$pcId", enabled) }
    }

    fun isShowAudioButton(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return true
        return prefs.getBoolean("$PREF_SHOW_AUDIO$id", true)
    }

    fun setShowAudioButton(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit { putBoolean("$PREF_SHOW_AUDIO$pcId", enabled) }
    }

    fun isShowGamepadButton(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return true
        return prefs.getBoolean("$PREF_SHOW_GAMEPAD$id", true)
    }

    fun setShowGamepadButton(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit { putBoolean("$PREF_SHOW_GAMEPAD$pcId", enabled) }
    }

    fun isLandscapeSwapped(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        return prefs.getBoolean("$PREF_LANDSCAPE_SWAPPED$id", false)
    }

    fun setLandscapeSwapped(prefs: SharedPreferences, pcId: String, swapped: Boolean) {
        prefs.edit { putBoolean("$PREF_LANDSCAPE_SWAPPED$pcId", swapped) }
    }

    fun getLandscapeTab(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): String {
        val id = pcId ?: return PcShortcutStore.Category.CUSTOM.key
        return prefs.getString("$PREF_LANDSCAPE_TAB$id", null)
            ?.takeIf { it.isNotBlank() }
            ?: PcShortcutStore.Category.CUSTOM.key
    }

    fun setLandscapeTab(prefs: SharedPreferences, pcId: String, tabKey: String) {
        prefs.edit { putString("$PREF_LANDSCAPE_TAB$pcId", tabKey) }
    }

    fun getNowPlayingLocation(
        prefs: SharedPreferences,
        pcId: String? = TvStore.activeId(prefs),
    ): NowPlayingLocation {
        val id = pcId ?: return NowPlayingLocation.TRACKPAD
        NowPlayingLocation.fromKey(prefs.getString("$PREF_NOW_PLAYING_LOC$id", null))?.let { return it }
        return if (prefs.getBoolean("$PREF_SHOW_NOW_PLAYING$id", true)) {
            NowPlayingLocation.TRACKPAD
        } else {
            NowPlayingLocation.HIDDEN
        }
    }

    fun setNowPlayingLocation(prefs: SharedPreferences, pcId: String, loc: NowPlayingLocation) {
        prefs.edit {
            putString("$PREF_NOW_PLAYING_LOC$pcId", loc.key)
            putBoolean("$PREF_SHOW_NOW_PLAYING$pcId", loc != NowPlayingLocation.HIDDEN)
        }
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        prefs.edit {
            remove("$PREF_COUCH_MODE$deviceId")
            remove("$PREF_SHOW_MOUSE_BUTTONS$deviceId")
            remove("$PREF_SHOW_AUDIO$deviceId")
            remove("$PREF_SHOW_GAMEPAD$deviceId")
            remove("$PREF_SHOW_NOW_PLAYING$deviceId")
            remove("$PREF_NOW_PLAYING_LOC$deviceId")
            remove("$PREF_LANDSCAPE_SWAPPED$deviceId")
            remove("$PREF_LANDSCAPE_TAB$deviceId")
        }
    }
}
