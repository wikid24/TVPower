package com.nic.lgpower.devices.pc

import android.content.SharedPreferences
import com.nic.lgpower.core.TvStore

/**
 * Per-PC remote layout preferences (e.g. Couch Remote mode vs. standard Trackpad & Keyboard).
 */
object PcModePrefs {

    private const val PREF_COUCH_MODE = "pc_couch_mode_"

    fun isCouchMode(prefs: SharedPreferences, pcId: String? = TvStore.activeId(prefs)): Boolean {
        val id = pcId ?: return false
        return prefs.getBoolean("$PREF_COUCH_MODE$id", false)
    }

    fun setCouchMode(prefs: SharedPreferences, pcId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREF_COUCH_MODE$pcId", enabled).apply()
    }

    fun removeForDevice(prefs: SharedPreferences, deviceId: String) {
        prefs.edit()
            .remove("$PREF_COUCH_MODE$deviceId")
            .apply()
    }
}
