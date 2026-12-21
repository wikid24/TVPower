package com.nic.lgpower.core

import android.content.Context
import android.content.SharedPreferences

/**
 * Centralized SharedPreferences accessor and canonical key registry.
 * Keeps the legacy `"webos"` filename intact for 100% upgrade & `.tvpower` backup compatibility.
 */
object AppPrefs {

    const val PREFS_NAME = "webos"

    // Live active-device connection mirror keys (kept in sync with TvStore)
    const val KEY_TV_IP = "tv_ip"
    const val KEY_TV_MAC = "tv_mac"
    const val KEY_CLIENT_KEY = "client_key"
    const val KEY_DEVICE_TYPE = "device_type"
    const val KEY_LAST_VOLUME = "last_volume"
    const val KEY_LAST_MUTED = "last_muted"
    const val KEY_LAST_BRIGHTNESS = "last_brightness"

    fun get(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Stable device-ID-keyed mute preference (immune to DHCP IP changes). */
    fun muteKeyForDevice(deviceId: String): String = "device_muted_$deviceId"

    /** Reads mute state keyed by stable [deviceId], falling back to legacy IP-keyed pref if present. */
    fun getMuted(prefs: SharedPreferences, deviceId: String, legacyIp: String = ""): Boolean {
        val idKey = muteKeyForDevice(deviceId)
        if (prefs.contains(idKey)) return prefs.getBoolean(idKey, false)
        if (legacyIp.isNotBlank()) {
            val legacyKey = "muted_$legacyIp"
            if (prefs.contains(legacyKey)) return prefs.getBoolean(legacyKey, false)
        }
        return false
    }

    /** Device-agnostic mute reader with seamless fallback to legacy per-brand/IP keys. */
    fun getMuted(prefs: SharedPreferences, device: TvStore.Tv?): Boolean {
        if (device == null) return prefs.getBoolean(KEY_LAST_MUTED, false)
        val idKey = muteKeyForDevice(device.id)
        if (prefs.contains(idKey)) return prefs.getBoolean(idKey, false)
        val legacyKey = when {
            TvStore.isAndroidTvFamily(device) -> "shield_last_muted_${device.ip}"
            TvStore.isSamsung(device) -> "samsung_last_muted_${device.ip}"
            TvStore.isRoku(device) -> "roku_last_muted_${device.ip}"
            else -> KEY_LAST_MUTED
        }
        return prefs.getBoolean(legacyKey, false)
    }

    /** Persists mute state under stable [deviceId]. */
    fun setMuted(prefs: SharedPreferences, deviceId: String, muted: Boolean) {
        prefs.edit().putBoolean(muteKeyForDevice(deviceId), muted).apply()
    }

    /** Device-agnostic mute writer keyed by stable device ID (plus `last_muted` mirror for LG). */
    fun setMuted(prefs: SharedPreferences, device: TvStore.Tv?, muted: Boolean) {
        val ed = prefs.edit()
        if (device != null) {
            ed.putBoolean(muteKeyForDevice(device.id), muted)
            if (TvStore.isLgTv(device)) ed.putBoolean(KEY_LAST_MUTED, muted)
        } else {
            ed.putBoolean(KEY_LAST_MUTED, muted)
        }
        ed.apply()
    }
}
