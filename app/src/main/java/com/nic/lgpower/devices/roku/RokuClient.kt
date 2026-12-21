package com.nic.lgpower.devices.roku

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.WakeOnLan
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local LAN Roku External Control Protocol (ECP, HTTP port 8060) client.
 * Requires zero pairing PIN and supports Roku TVs and Roku streaming devices.
 *
 * Mirrors [com.nic.lgpower.devices.webos.WebOsClient], [com.nic.lgpower.devices.samsung.SamsungTvClient],
 * and [com.nic.lgpower.devices.androidtv.ShieldClient] by accepting an optional [pinnedTarget]
 * for headless widget and overlay calls without mutating active device prefs.
 */
class RokuClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    val deviceIp: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")
    val deviceMac: String get() = pinnedTarget?.mac ?: (prefs.getString(AppPrefs.KEY_TV_MAC, "") ?: "")

    @Volatile var isRokuTv: Boolean = false

    companion object {
        private const val MAX_ECP_XML_BYTES = 256 * 1024
        private val EMPTY_BODY = ByteArray(0).toRequestBody("text/plain".toMediaType())

        private val DEFAULT_SHORTCUTS = listOf(
            DeviceApp("12", "Netflix"),
            DeviceApp("837", "YouTube"),
            DeviceApp("13", "Prime Video"),
            DeviceApp("291097", "Disney+"),
        )
    }

    private fun lanClientFor(ip: String): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = ip,
            trustAll = false,
            connectTimeoutMs = 2_500L,
            readTimeoutMs = 3_000L,
        )

    fun probeInfo(ip: String = deviceIp): RokuProto.DeviceInfo? {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return null
        return runCatching {
            val req = Request.Builder().url(RokuProto.deviceInfoUrl(ip)).get().build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val xml = AppHttp.readBoundedUtf8(resp.body, MAX_ECP_XML_BYTES) ?: return null
                val info = RokuProto.parseDeviceInfo(xml) ?: return null
                if (pinnedTarget == null && ip == deviceIp) isRokuTv = info.isTv
                info
            }
        }.getOrNull()
    }

    fun pressKey(key: String, ip: String = deviceIp): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Roku IP configured")
        }
        return pressKeyWithClient(lanClientFor(ip), ip, key)
    }

    private fun pressKeyWithClient(client: OkHttpClient, ip: String, key: String): CommandResult {
        val url = RokuProto.keypressUrl(ip, key)
            ?: return CommandResult.Error("Invalid Roku key")
        return runCatching {
            val req = Request.Builder().url(url).post(EMPTY_BODY).build()
            client.newCall(req).execute().use { resp ->
                when {
                    resp.isSuccessful -> CommandResult.Success
                    resp.code == 403 -> CommandResult.NeedsPairing
                    else -> CommandResult.Error("Roku rejected key ($key): HTTP ${resp.code}")
                }
            }
        }.getOrElse { e ->
            CommandResult.Error(e.message ?: "Could not reach Roku")
        }
    }

    fun sendText(text: String, ip: String = deviceIp): CommandResult {
        if (text.isEmpty()) return CommandResult.Success
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Roku IP configured")
        }
        val client = lanClientFor(ip)
        for (ch in text) {
            val res = pressKeyWithClient(client, ip, RokuProto.encodeLiteralKey(ch))
            if (res !is CommandResult.Success) return res
        }
        return CommandResult.Success
    }

    fun togglePower(ip: String = deviceIp, mac: String = deviceMac): CommandResult {
        val info = probeInfo(ip)
        if (info == null) {
            // Device is in deep standby — send Wake-on-LAN (and try PowerOn as a bonus)
            val wolOk = mac.isNotBlank() && sendWakeOnLan(mac, ip)
            val keyRes = pressKey(RokuProto.KEY_POWER_ON, ip)
            return if (keyRes is CommandResult.Success || wolOk) CommandResult.Success else keyRes
        }
        return if (info.isPoweredOn) {
            pressKey(RokuProto.KEY_POWER_OFF, ip)
        } else {
            val wolOk = mac.isNotBlank() && sendWakeOnLan(mac, ip)
            val keyRes = pressKey(RokuProto.KEY_POWER_ON, ip)
            if (keyRes is CommandResult.Success || wolOk) CommandResult.Success else keyRes
        }
    }

    fun sendWakeOnLan(macStr: String = deviceMac, ip: String = deviceIp): Boolean =
        WakeOnLan.send(appContext, ip, macStr)

    fun listApps(ip: String = deviceIp): Pair<List<DeviceApp>, String?> {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return Pair(emptyList(), "No Roku IP configured")
        }
        return runCatching {
            val req = Request.Builder().url(RokuProto.appsUrl(ip)).get().build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Pair(emptyList(), "HTTP ${resp.code}")
                val xml = AppHttp.readBoundedUtf8(resp.body, MAX_ECP_XML_BYTES)
                    ?: return Pair(emptyList(), "Empty or oversized response")
                val parsed = RokuProto.parseApps(xml)
                    .filter { it.type != "tvin" } // Keep TV inputs in the Input picker, apps in Shortcuts
                    .map { DeviceApp(it.id, it.title, RokuProto.iconUrl(ip, it.id)) }
                    .sortedBy { it.title.lowercase() }
                Pair(parsed, null)
            }
        }.getOrElse { e ->
            Pair(emptyList(), e.message ?: "Could not load apps from Roku")
        }
    }

    fun listInputs(ip: String = deviceIp): List<DeviceInputSource> {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) return emptyList()
        return runCatching {
            val req = Request.Builder().url(RokuProto.appsUrl(ip)).get().build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val xml = AppHttp.readBoundedUtf8(resp.body, MAX_ECP_XML_BYTES) ?: return emptyList()
                RokuProto.parseApps(xml)
                    .filter { it.type == "tvin" || it.id.startsWith("tvinput.") }
                    .map { DeviceInputSource(it.id, it.title) }
            }
        }.getOrDefault(emptyList())
    }

    fun launchApp(appId: String, ip: String = deviceIp): CommandResult {
        if (ip.isBlank() || !LanHostValidator.isPrivateLanHost(ip)) {
            return CommandResult.Error("No Roku IP configured")
        }
        val url = RokuProto.launchUrl(ip, appId)
            ?: return CommandResult.Error("Invalid Roku app ID")
        return runCatching {
            val req = Request.Builder().url(url).post(EMPTY_BODY).build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                when {
                    resp.isSuccessful -> CommandResult.Success
                    resp.code == 403 -> CommandResult.NeedsPairing
                    else -> CommandResult.Error("Could not launch app (HTTP ${resp.code})")
                }
            }
        }.getOrElse { e ->
            CommandResult.Error(e.message ?: "Could not reach Roku")
        }
    }

    /** Standalone HDMI switch for a linked Roku TV: checks active app first and skips if already there. */
    fun switchInputForLinkedTv(targetIp: String, hdmiId: String): Pair<CommandResult, Boolean> {
        if (targetIp.isBlank() || !LanHostValidator.isPrivateLanHost(targetIp)) {
            return CommandResult.Error("Invalid Roku TV IP") to false
        }
        val expectedAppId = RokuProto.hdmiAppIdFor(hdmiId)
        val activeApp = runCatching {
            val req = Request.Builder().url(RokuProto.activeAppUrl(targetIp)).get().build()
            lanClientFor(targetIp).newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    AppHttp.readBoundedUtf8(resp.body, MAX_ECP_XML_BYTES)?.let { RokuProto.parseActiveAppId(it) }
                } else null
            }
        }.getOrNull()
        if (activeApp != null && activeApp.equals(expectedAppId, ignoreCase = true)) {
            return CommandResult.Success to true
        }
        val launched = launchApp(expectedAppId, targetIp)
        if (launched is CommandResult.Success) return launched to false
        return pressKey(RokuProto.hdmiKeyFor(hdmiId), targetIp) to false
    }

    fun loadShortcuts(deviceId: String? = pinnedTarget?.id): List<DeviceApp> {
        val ip = deviceIp
        val key = if (deviceId != null) TvStore.shortcutsKeyFor(deviceId) else TvStore.shortcutsKey(prefs)
        val defaultList = DEFAULT_SHORTCUTS.map {
            if (ip.isNotBlank()) it.copy(iconUrl = RokuProto.iconUrl(ip, it.id)) else it
        }
        val json = prefs.getString(key, null) ?: return defaultList
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val savedUrl = obj.optString("iconUrl").takeIf { it.isNotEmpty() }
                DeviceApp(id, obj.getString("title"), savedUrl ?: ip.takeIf { it.isNotBlank() }?.let { RokuProto.iconUrl(it, id) })
            }
        }.getOrElse { defaultList }
    }

    fun saveShortcuts(apps: List<DeviceApp>) {
        val arr = JSONArray()
        apps.forEach { app ->
            arr.put(JSONObject().apply {
                put("id", app.id)
                put("title", app.title)
                if (!app.iconUrl.isNullOrEmpty()) put("iconUrl", app.iconUrl)
            })
        }
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        prefs.edit().putString(key, arr.toString()).apply()
    }
}
