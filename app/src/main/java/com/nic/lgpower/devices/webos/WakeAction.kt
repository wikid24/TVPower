package com.nic.lgpower.devices.webos

import com.nic.lgpower.core.TvStore

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * What the Power tap does once a network-woken TV answers. Wake-on-LAN brings most
 * sets up on an input rather than where they were, so the default lands on Home.
 * Saved per TV because inputs and shortcuts differ between sets.
 */
object WakeAction {

    const val HOME = "home"
    const val STAY = "stay"
    const val INPUT = "input"
    const val APP = "app"

    data class Action(val kind: String, val id: String = "", val label: String = "") {
        fun display(context: android.content.Context): String = when (kind) {
            HOME -> context.getString(com.nic.lgpower.R.string.settings_wake_action_home)
            STAY -> context.getString(com.nic.lgpower.R.string.wake_action_stay)
            else -> label
        }
    }

    private fun key(deviceId: String?) =
        if (deviceId.isNullOrBlank()) "wake_action" else "wake_action_$deviceId"

    fun get(prefs: SharedPreferences, deviceId: String? = TvStore.activeId(prefs)): Action {
        val json = prefs.getString(key(deviceId), null) ?: return Action(HOME)
        return runCatching {
            val o = JSONObject(json)
            Action(o.getString("kind"), o.optString("id"), o.optString("label"))
        }.getOrDefault(Action(HOME))
    }

    fun set(prefs: SharedPreferences, a: Action, deviceId: String? = TvStore.activeId(prefs)) {
        val o = JSONObject().put("kind", a.kind).put("id", a.id).put("label", a.label)
        prefs.edit().putString(key(deviceId), o.toString()).apply()
    }
}
