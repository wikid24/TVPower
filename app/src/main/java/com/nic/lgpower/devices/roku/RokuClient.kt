package com.nic.lgpower.devices.roku

import android.content.Context
import android.net.Network
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import com.nic.lgpower.core.AppHttp
import com.nic.lgpower.core.LanNetwork
import com.nic.lgpower.core.NoDelaySocketFactory
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.WakeOnLan
import com.nic.lgpower.devices.webos.WebOsClient

/**
 * Local LAN Roku External Control Protocol (ECP, HTTP port 8060) client.
 * Requires zero pairing PIN and supports Roku TVs and Roku streaming devices.
 */
class RokuClient(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("webos", Context.MODE_PRIVATE)

    val deviceIp: String get() = prefs.getString("tv_ip", "") ?: ""
    val deviceMac: String get() = prefs.getString("tv_mac", "") ?: ""

    @Volatile var isRokuTv: Boolean = false

    companion object {
        private const val MAX_ECP_XML_BYTES = 256 * 1024
        private val EMPTY_BODY = ByteArray(0).toRequestBody("text/plain".toMediaType())

        private val baseHttp: OkHttpClient by lazy {
            AppHttp.newBuilder()
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(3000, TimeUnit.MILLISECONDS)
                .build()
        }

        // Cache the Wi-Fi-bound OkHttpClient keyed by Network so rapid keypresses & text typing
        // don't allocate a new OkHttpClient + NoDelaySocketFactory wrapper on every keystroke.
        private val lanClientLock = Any()
        @Volatile private var cachedLanNet: Network? = null
        @Volatile private var cachedLanHttp: OkHttpClient? = null

        private val DEFAULT_SHORTCUTS = listOf(
            WebOsClient.TvApp("12", "Netflix"),
            WebOsClient.TvApp("837", "YouTube"),
            WebOsClient.TvApp("13", "Prime Video"),
            WebOsClient.TvApp("291097", "Disney+"),
        )
    }

    private fun lanClientFor(ip: String): OkHttpClient {
        val net = if (LanNetwork.isTethered(appContext, ip)) null else LanNetwork.get(appContext)
        if (net == null) return baseHttp
        val cached = cachedLanHttp
        if (cached != null && cachedLanNet == net) return cached
        return synchronized(lanClientLock) {
            val again = cachedLanHttp
            if (again != null && cachedLanNet == net) {
                again
            } else {
                val built = baseHttp.newBuilder().socketFactory(NoDelaySocketFactory(net.socketFactory)).build()
                cachedLanNet = net
                cachedLanHttp = built
                built
            }
        }
    }

    fun probeInfo(ip: String = deviceIp): RokuProto.DeviceInfo? {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) return null
        return runCatching {
            val req = Request.Builder().url(RokuProto.deviceInfoUrl(ip)).get().build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val xml = AppHttp.readBoundedUtf8(resp.body, MAX_ECP_XML_BYTES) ?: return null
                val info = RokuProto.parseDeviceInfo(xml) ?: return null
                if (ip == deviceIp) isRokuTv = info.isTv
                info
            }
        }.getOrNull()
    }

    fun pressKey(key: String, ip: String = deviceIp): WebOsClient.Result {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) {
            return WebOsClient.Result.Error("No Roku IP configured")
        }
        return pressKeyWithClient(lanClientFor(ip), ip, key)
    }

    private fun pressKeyWithClient(client: OkHttpClient, ip: String, key: String): WebOsClient.Result {
        val url = RokuProto.keypressUrl(ip, key)
            ?: return WebOsClient.Result.Error("Invalid Roku key")
        return runCatching {
            val req = Request.Builder().url(url).post(EMPTY_BODY).build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) WebOsClient.Result.Success
                else WebOsClient.Result.Error("Roku rejected key ($key): HTTP ${resp.code}")
            }
        }.getOrElse { e ->
            WebOsClient.Result.Error(e.message ?: "Could not reach Roku")
        }
    }

    fun sendText(text: String, ip: String = deviceIp): WebOsClient.Result {
        if (text.isEmpty()) return WebOsClient.Result.Success
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) {
            return WebOsClient.Result.Error("No Roku IP configured")
        }
        val client = lanClientFor(ip)
        for (ch in text) {
            val res = pressKeyWithClient(client, ip, RokuProto.encodeLiteralKey(ch))
            if (res !is WebOsClient.Result.Success) return res
        }
        return WebOsClient.Result.Success
    }

    fun togglePower(ip: String = deviceIp, mac: String = deviceMac): WebOsClient.Result {
        val info = probeInfo(ip)
        if (info == null) {
            // Device is in deep standby — send Wake-on-LAN (and try PowerOn as a bonus)
            val wolOk = mac.isNotBlank() && sendWakeOnLan(mac, ip)
            val keyRes = pressKey(RokuProto.KEY_POWER_ON, ip)
            return if (keyRes is WebOsClient.Result.Success || wolOk) WebOsClient.Result.Success else keyRes
        }
        return if (info.isPoweredOn) {
            pressKey(RokuProto.KEY_POWER_OFF, ip)
        } else {
            val wolOk = mac.isNotBlank() && sendWakeOnLan(mac, ip)
            val keyRes = pressKey(RokuProto.KEY_POWER_ON, ip)
            if (keyRes is WebOsClient.Result.Success || wolOk) WebOsClient.Result.Success else keyRes
        }
    }

    fun sendWakeOnLan(macStr: String = deviceMac, ip: String = deviceIp): Boolean =
        WakeOnLan.send(appContext, ip, macStr)

    fun listApps(ip: String = deviceIp): Pair<List<WebOsClient.TvApp>, String?> {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) {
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
                    .map { WebOsClient.TvApp(it.id, it.title, RokuProto.iconUrl(ip, it.id)) }
                    .sortedBy { it.title.lowercase() }
                Pair(parsed, null)
            }
        }.getOrElse { e ->
            Pair(emptyList(), e.message ?: "Could not load apps from Roku")
        }
    }

    fun listInputs(ip: String = deviceIp): List<WebOsClient.InputSource> {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) return emptyList()
        return runCatching {
            val req = Request.Builder().url(RokuProto.appsUrl(ip)).get().build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val xml = AppHttp.readBoundedUtf8(resp.body, MAX_ECP_XML_BYTES) ?: return emptyList()
                RokuProto.parseApps(xml)
                    .filter { it.type == "tvin" || it.id.startsWith("tvinput.") }
                    .map { WebOsClient.InputSource(it.id, it.title) }
            }
        }.getOrDefault(emptyList())
    }

    fun launchApp(appId: String, ip: String = deviceIp): WebOsClient.Result {
        if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) {
            return WebOsClient.Result.Error("No Roku IP configured")
        }
        val url = RokuProto.launchUrl(ip, appId)
            ?: return WebOsClient.Result.Error("Invalid Roku app ID")
        return runCatching {
            val req = Request.Builder().url(url).post(EMPTY_BODY).build()
            lanClientFor(ip).newCall(req).execute().use { resp ->
                if (resp.isSuccessful) WebOsClient.Result.Success
                else WebOsClient.Result.Error("Could not launch app (HTTP ${resp.code})")
            }
        }.getOrElse { e ->
            WebOsClient.Result.Error(e.message ?: "Could not reach Roku")
        }
    }

    /** Standalone HDMI switch for a linked Roku TV: checks active app first and skips if already there. */
    fun switchInputForLinkedTv(targetIp: String, hdmiId: String): Pair<WebOsClient.Result, Boolean> {
        if (targetIp.isBlank() || !WebOsClient.isPrivateLanHost(targetIp)) {
            return WebOsClient.Result.Error("Invalid Roku TV IP") to false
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
            return WebOsClient.Result.Success to true
        }
        val launched = launchApp(expectedAppId, targetIp)
        if (launched is WebOsClient.Result.Success) return launched to false
        return pressKey(RokuProto.hdmiKeyFor(hdmiId), targetIp) to false
    }

    fun loadShortcuts(): List<WebOsClient.TvApp> {
        val ip = deviceIp
        val json = prefs.getString(TvStore.shortcutsKey(prefs), null)
            ?: return DEFAULT_SHORTCUTS.map {
                if (ip.isNotBlank()) it.copy(iconUrl = RokuProto.iconUrl(ip, it.id)) else it
            }
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val savedUrl = obj.optString("iconUrl").takeIf { it.isNotEmpty() }
                WebOsClient.TvApp(id, obj.getString("title"), savedUrl ?: ip.takeIf { it.isNotBlank() }?.let { RokuProto.iconUrl(it, id) })
            }
        }.getOrElse { DEFAULT_SHORTCUTS }
    }

    fun saveShortcuts(apps: List<WebOsClient.TvApp>) {
        val arr = JSONArray()
        apps.forEach { app ->
            arr.put(JSONObject().apply {
                put("id", app.id)
                put("title", app.title)
                if (!app.iconUrl.isNullOrEmpty()) put("iconUrl", app.iconUrl)
            })
        }
        prefs.edit().putString(TvStore.shortcutsKey(prefs), arr.toString()).apply()
    }
}
