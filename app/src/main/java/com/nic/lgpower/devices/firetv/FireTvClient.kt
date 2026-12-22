package com.nic.lgpower.devices.firetv

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local-LAN Amazon Fire TV / Fire TV Stick client backed by TVPower's pure-Kotlin RSA-2048
 * ADB-over-TCP engine ([ShieldAdbClient], port 5555).
 *
 * Accepts an optional [pinnedTarget] for headless widget & overlay calls without mutating
 * active device prefs.
 */
class FireTvClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)
    private val adb = ShieldAdbClient(appContext)

    val deviceIp: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")

    companion object {
        fun isConnectedTo(ip: String): Boolean = ShieldAdbClient.isConnectedTo(ip)
        fun resetConnection() = ShieldAdbClient.closeSession()
    }

    fun sendKey(keyCode: Int, ip: String = deviceIp): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Fire TV IP configured")
        }
        return adb.sendKeyEvent(ip, keyCode)
    }

    fun pressPower(ip: String = deviceIp): CommandResult =
        sendKey(FireTvProto.KEYCODE_POWER, ip)

    fun openSettings(ip: String = deviceIp): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Fire TV IP configured")
        }
        return adb.openSettings(ip)
    }

    fun sendText(text: String, ip: String = deviceIp): CommandResult {
        if (text.isEmpty()) return CommandResult.Success
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Fire TV IP configured")
        }
        val escaped = FireTvProto.escapeAdbInputText(text)
        if (escaped.isEmpty()) return CommandResult.Success
        return adb.sendText(ip, escaped)
    }

    internal fun probe(
        ip: String = deviceIp,
        onAwaitingApproval: (() -> Unit)? = null,
    ): ShieldAdbClient.ProbeResult = adb.probeDevice(ip, onAwaitingApproval)

    fun listApps(
        ip: String = deviceIp,
        onAwaitingApproval: (() -> Unit)? = null,
    ): Pair<List<DeviceApp>, String?> {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return Pair(FireTvProto.POPULAR_APPS, "No Fire TV IP configured")
        }
        return when (val res = adb.listInstalledApps(ip, onAwaitingApproval)) {
            is ShieldAdbClient.AppsResult.Success -> {
                val merged = res.apps.ifEmpty { FireTvProto.POPULAR_APPS }
                ShieldAdbClient.seedAppColors(prefs, merged)
                Pair(merged, null)
            }
            is ShieldAdbClient.AppsResult.PortClosed ->
                Pair(FireTvProto.POPULAR_APPS, "Enable ADB Debugging on Fire TV to list installed apps")
            is ShieldAdbClient.AppsResult.AuthRejected ->
                Pair(FireTvProto.POPULAR_APPS, "Accept the USB/ADB debugging prompt on your Fire TV")
            is ShieldAdbClient.AppsResult.Error ->
                Pair(FireTvProto.POPULAR_APPS, res.message)
        }
    }

    fun launchApp(appId: String, ip: String = deviceIp): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Fire TV IP configured")
        }
        return adb.launchPackage(ip, appId)
    }

    fun loadShortcuts(deviceId: String? = pinnedTarget?.id): List<DeviceApp> {
        val key = if (deviceId != null) TvStore.shortcutsKeyFor(deviceId) else TvStore.shortcutsKey(prefs)
        val raw = prefs.getString(key, null) ?: return FireTvProto.DEFAULT_SHORTCUTS
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                DeviceApp(o.getString("id"), o.getString("title"))
            }
        }.getOrDefault(FireTvProto.DEFAULT_SHORTCUTS)
    }

    fun saveShortcuts(apps: List<DeviceApp>) {
        val arr = JSONArray()
        apps.forEach {
            arr.put(JSONObject().put("id", it.id).put("title", it.title))
        }
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        prefs.edit().putString(key, arr.toString()).apply()
        ShieldAdbClient.seedAppColors(prefs, apps)
    }
}
