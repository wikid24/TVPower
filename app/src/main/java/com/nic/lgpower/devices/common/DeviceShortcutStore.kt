package com.nic.lgpower.devices.common

import android.content.SharedPreferences
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceShortcutCodec
import com.nic.lgpower.core.TvStore

/**
 * Shared per-device app/channel/add-on shortcut persistence backed by [DeviceShortcutCodec].
 *
 * Eliminates duplicated JSON serialization/deserialization across every remote driver & client
 * (LG webOS, Samsung, Roku, Android TV / Shield, Fire TV, Vizio, Sony, Kodi, Wi-Fi PC).
 */
object DeviceShortcutStore {

    fun loadForKey(prefs: SharedPreferences, key: String): List<DeviceApp> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return DeviceShortcutCodec.parse(raw)
    }

    fun loadForDevice(prefs: SharedPreferences, deviceId: String?): List<DeviceApp> =
        loadForKey(prefs, TvStore.shortcutsKeyFor(deviceId))

    fun loadActive(prefs: SharedPreferences): List<DeviceApp> =
        loadForKey(prefs, TvStore.shortcutsKey(prefs))

    fun saveForKey(prefs: SharedPreferences, key: String, apps: List<DeviceApp>) {
        prefs.edit().putString(key, DeviceShortcutCodec.serialize(apps)).apply()
    }

    fun saveForDevice(prefs: SharedPreferences, deviceId: String?, apps: List<DeviceApp>) =
        saveForKey(prefs, TvStore.shortcutsKeyFor(deviceId), apps)

    fun saveActive(prefs: SharedPreferences, apps: List<DeviceApp>) =
        saveForKey(prefs, TvStore.shortcutsKey(prefs), apps)
}
