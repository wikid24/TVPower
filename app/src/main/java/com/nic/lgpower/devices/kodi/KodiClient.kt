package com.nic.lgpower.devices.kodi

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local-LAN Kodi Media Center JSON-RPC 2.0 HTTP client (default port 8080, optional Basic Auth).
 *
 * Accepts an optional [pinnedTarget] for headless widget & overlay calls without mutating
 * active device prefs.
 */
class KodiClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    val deviceAddress: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")
    val credentials: String get() = pinnedTarget?.clientKey ?: (prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "")

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val MAX_BODY_BYTES = 512 * 1024
    }

    private fun lanClientFor(host: String, timeoutMs: Long = 2_500L): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = host,
            trustAll = false,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs + 1_000L,
        )

    private fun postRpc(
        body: String,
        address: String = deviceAddress,
        creds: String = credentials,
        timeoutMs: Long = 2_500L,
    ): Pair<Int, String?> {
        val ep = KodiProto.parseEndpoint(address) ?: return -1 to null
        return runCatching {
            val rb = Request.Builder()
                .url(KodiProto.jsonRpcUrl(ep))
                .post(body.toRequestBody(JSON_MEDIA))
            KodiProto.basicAuthHeader(creds)?.let { rb.header("Authorization", it) }
            lanClientFor(ep.host, timeoutMs).newCall(rb.build()).execute().use { resp ->
                resp.code to AppHttp.readBoundedUtf8(resp.body, MAX_BODY_BYTES)
            }
        }.getOrDefault(-1 to null)
    }

    fun ping(address: String = deviceAddress, creds: String = credentials): CommandResult {
        val (code, text) = postRpc(KodiProto.pingJson(), address, creds, timeoutMs = 1_800L)
        return when {
            code in 200..299 && text != null && KodiProto.isPong(text) -> CommandResult.Success
            code == 401 || code == 403 -> CommandResult.NeedsPairing
            code < 0 -> CommandResult.Error("Could not reach Kodi — check Settings › Services › Control › Allow remote control via HTTP")
            else -> CommandResult.Error("Kodi returned HTTP $code")
        }
    }

    fun sendInput(action: String, address: String = deviceAddress, creds: String = credentials): CommandResult {
        val (code, text) = postRpc(KodiProto.inputJson(action), address, creds)
        return mapRpcResult(code, text)
    }

    fun sendText(text: String, address: String = deviceAddress, creds: String = credentials): CommandResult {
        if (text.isEmpty()) return CommandResult.Success
        val (code, body) = postRpc(KodiProto.sendTextJson(text), address, creds)
        return mapRpcResult(code, body)
    }

    internal fun getAudioState(address: String = deviceAddress, creds: String = credentials): KodiProto.AudioState? {
        val (code, text) = postRpc(KodiProto.getVolumeMutedJson(), address, creds, timeoutMs = 1_800L)
        if (code !in 200..299 || text == null) return null
        return KodiProto.parseAudioState(text)
    }

    fun setVolume(level: Int, address: String = deviceAddress, creds: String = credentials): CommandResult {
        val (code, text) = postRpc(KodiProto.setVolumeJson(level), address, creds)
        return mapRpcResult(code, text)
    }

    fun stepVolume(up: Boolean, address: String = deviceAddress, creds: String = credentials): CommandResult {
        val (code, text) = postRpc(KodiProto.stepVolumeJson(up), address, creds)
        return mapRpcResult(code, text)
    }

    fun toggleMute(address: String = deviceAddress, creds: String = credentials): CommandResult {
        val (code, text) = postRpc(KodiProto.toggleMuteJson(), address, creds)
        return mapRpcResult(code, text)
    }

    private fun activePlayerId(address: String, creds: String): Int {
        val (code, text) = postRpc(KodiProto.getActivePlayersJson(), address, creds, timeoutMs = 1_500L)
        if (code in 200..299 && text != null) {
            KodiProto.parseActivePlayerId(text)?.let { return it }
        }
        return 1
    }

    fun playPause(address: String = deviceAddress, creds: String = credentials): CommandResult {
        val pid = activePlayerId(address, creds)
        val (code, text) = postRpc(KodiProto.playerPlayPauseJson(pid), address, creds)
        return mapRpcResult(code, text)
    }

    fun stop(address: String = deviceAddress, creds: String = credentials): CommandResult {
        val pid = activePlayerId(address, creds)
        val (code, text) = postRpc(KodiProto.playerStopJson(pid), address, creds)
        return mapRpcResult(code, text)
    }

    fun executeAction(action: String, address: String = deviceAddress, creds: String = credentials): CommandResult {
        val (code, text) = postRpc(KodiProto.executeActionJson(action), address, creds)
        return mapRpcResult(code, text)
    }

    fun cycleSubtitles(address: String = deviceAddress, creds: String = credentials): CommandResult =
        executeAction("nextsubtitle", address, creds)

    fun cycleAudioTrack(address: String = deviceAddress, creds: String = credentials): CommandResult =
        executeAction("audionextlanguage", address, creds)

    fun seekStep(forward: Boolean, address: String = deviceAddress, creds: String = credentials): CommandResult {
        val pid = activePlayerId(address, creds)
        val (code, text) = postRpc(KodiProto.playerSeekStepJson(pid, forward), address, creds)
        return mapRpcResult(code, text)
    }

    fun skipTrack(next: Boolean, address: String = deviceAddress, creds: String = credentials): CommandResult {
        val pid = activePlayerId(address, creds)
        val (code, text) = postRpc(KodiProto.playerGoToJson(pid, next), address, creds)
        return mapRpcResult(code, text)
    }

    fun authHeader(creds: String = credentials): String? = KodiProto.basicAuthHeader(creds)

    fun listAddons(address: String = deviceAddress, creds: String = credentials): Pair<List<DeviceApp>, String?> {
        val ep = KodiProto.parseEndpoint(address)
        val combined = LinkedHashMap<String, DeviceApp>()
        var authError = false
        var anySuccess = false
        for (type in listOf("xbmc.addon.video", "xbmc.addon.audio", "xbmc.addon.executable")) {
            val (code, text) = postRpc(KodiProto.getAddonsJson(type), address, creds, timeoutMs = 3_500L)
            if (code == 401 || code == 403) {
                authError = true
                break
            }
            if (code in 200..299 && text != null && !KodiProto.hasRpcError(text)) {
                anySuccess = true
                KodiProto.parseAddons(text, ep).forEach { combined.putIfAbsent(it.id, it) }
            }
        }
        return when {
            authError -> emptyList<DeviceApp>() to "Check Kodi web server username & password"
            anySuccess -> combined.values.sortedBy { it.title.lowercase() } to null
            else -> emptyList<DeviceApp>() to "Could not load add-ons from Kodi"
        }
    }

    fun launchAddon(addonId: String, address: String = deviceAddress, creds: String = credentials): CommandResult {
        val (code, text) = postRpc(KodiProto.executeAddonJson(addonId), address, creds)
        return mapRpcResult(code, text)
    }

    fun loadShortcuts(deviceId: String? = pinnedTarget?.id): List<DeviceApp> {
        val key = if (deviceId != null) TvStore.shortcutsKeyFor(deviceId) else TvStore.shortcutsKey(prefs)
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val icon = o.optString("icon").ifBlank { null }
                DeviceApp(o.getString("id"), o.getString("title"), icon)
            }
        }.getOrDefault(emptyList())
    }

    fun saveShortcuts(apps: List<DeviceApp>) {
        val arr = JSONArray()
        apps.forEach {
            val o = JSONObject().put("id", it.id).put("title", it.title)
            if (!it.iconUrl.isNullOrBlank()) o.put("icon", it.iconUrl)
            arr.put(o)
        }
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        prefs.edit().putString(key, arr.toString()).apply()
    }

    private fun mapRpcResult(code: Int, text: String?): CommandResult = when {
        code in 200..299 && text != null && !KodiProto.hasRpcError(text) -> CommandResult.Success
        code == 401 || code == 403 -> CommandResult.NeedsPairing
        code < 0 -> CommandResult.Error("Could not reach Kodi")
        else -> CommandResult.Error("Kodi rejected command (HTTP $code)")
    }
}
