package com.nic.lgpower.devices.plex

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/**
 * Local-LAN Plex Companion HTTP client (default port 32500).
 *
 * Controls any Plex client with "Advertise as player" enabled (Shield/Android TV, Plex HTPC,
 * Plex Desktop, etc.) directly on the LAN with zero cloud dependency.
 */
class PlexClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    val deviceAddress: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")
    val targetClientId: String get() = pinnedTarget?.clientKey ?: (prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "")

    companion object {
        private const val MAX_BODY_BYTES = 256 * 1024
        private val lastKnownVolumeByHost = ConcurrentHashMap<String, Int>()
        private val lastUnmutedVolumeByHost = ConcurrentHashMap<String, Int>()
    }

    private fun lanClientFor(host: String, timeoutMs: Long = 2_200L): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = host,
            trustAll = false,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs + 1_000L,
        )

    private fun get(
        url: String,
        host: String,
        targetId: String = targetClientId,
        timeoutMs: Long = 2_200L,
    ): Pair<Int, String?> = runCatching {
        val rb = Request.Builder()
            .url(url)
            .get()
            .header("X-Plex-Client-Identifier", PlexProto.CLIENT_IDENTIFIER)
            .header("X-Plex-Device-Name", PlexProto.CLIENT_NAME)
            .header("X-Plex-Product", PlexProto.CLIENT_PRODUCT)
            .header("X-Plex-Version", PlexProto.CLIENT_VERSION)
        val safeTargetId = targetId.filter { it.code in 0x21..0x7E }
        if (safeTargetId.isNotBlank()) {
            rb.header("X-Plex-Target-Client-Identifier", safeTargetId)
        }
        lanClientFor(host, timeoutMs).newCall(rb.build()).execute().use { resp ->
            resp.code to AppHttp.readBoundedUtf8(resp.body, MAX_BODY_BYTES)
        }
    }.getOrDefault(-1 to null)

    fun pollTimeline(
        address: String = deviceAddress,
        targetId: String = targetClientId,
        timeoutMs: Long = 1_800L,
    ): PlexProto.TimelineState? {
        val ep = PlexProto.parseEndpoint(address) ?: return null
        val (code, body) = get(PlexProto.timelinePollUrl(ep), ep.host, targetId, timeoutMs)
        if (code !in 200..299 || body == null) return null
        val state = PlexProto.parseTimeline(body)
        state?.volume?.let { vol ->
            lastKnownVolumeByHost[ep.formatted()] = vol
            if (vol > 0) lastUnmutedVolumeByHost[ep.formatted()] = vol
        }
        return state
    }

    fun probePlayer(address: String = deviceAddress, targetId: String = targetClientId): Pair<String, String>? {
        val ep = PlexProto.parseEndpoint(address) ?: return null
        val (resCode, resBody) = get(PlexProto.resourcesUrl(ep), ep.host, targetId, timeoutMs = 1_800L)
        if (resCode in 200..299 && resBody != null) {
            PlexProto.parseResourcesNameAndId(resBody)?.let { return it }
        }
        if (pollTimeline(address, targetId, timeoutMs = 1_800L) != null) {
            return "Plex Player" to targetId
        }
        return null
    }

    fun sendNavigation(action: String, address: String = deviceAddress, targetId: String = targetClientId): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val (code, _) = get(PlexProto.navigationUrl(ep, action), ep.host, targetId)
        return mapHttpResult(code)
    }

    fun sendPlayback(action: String, address: String = deviceAddress, targetId: String = targetClientId): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val (code, _) = get(PlexProto.playbackUrl(ep, action, "type=video"), ep.host, targetId)
        return mapHttpResult(code)
    }

    fun playPause(address: String = deviceAddress, targetId: String = targetClientId): CommandResult {
        val timeline = pollTimeline(address, targetId, timeoutMs = 1_200L)
        val action = if (timeline?.isPlaying == true) "pause" else "play"
        return sendPlayback(action, address, targetId)
    }

    fun setVolume(level: Int, address: String = deviceAddress, targetId: String = targetClientId): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val clamped = level.coerceIn(0, 100)
        val (code, _) = get(PlexProto.setVolumeUrl(ep, clamped), ep.host, targetId)
        val res = mapHttpResult(code)
        if (res is CommandResult.Success) {
            lastKnownVolumeByHost[ep.formatted()] = clamped
            if (clamped > 0) lastUnmutedVolumeByHost[ep.formatted()] = clamped
        }
        return res
    }

    fun stepVolume(up: Boolean, address: String = deviceAddress, targetId: String = targetClientId): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val current = lastKnownVolumeByHost[ep.formatted()]
            ?: pollTimeline(address, targetId, timeoutMs = 1_200L)?.volume
            ?: 50
        val next = (current + if (up) 5 else -5).coerceIn(0, 100)
        return setVolume(next, address, targetId)
    }

    fun toggleMute(address: String = deviceAddress, targetId: String = targetClientId): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val current = pollTimeline(address, targetId, timeoutMs = 1_200L)?.volume
            ?: lastKnownVolumeByHost[ep.formatted()]
            ?: 50
        val target = if (current > 0) {
            lastUnmutedVolumeByHost[ep.formatted()] = current
            0
        } else {
            lastUnmutedVolumeByHost[ep.formatted()] ?: 50
        }
        return setVolume(target, address, targetId)
    }

    private fun mapHttpResult(code: Int): CommandResult = when {
        code in 200..299 -> CommandResult.Success
        code == 401 || code == 403 -> CommandResult.NeedsPairing
        code < 0 -> CommandResult.Error("Could not reach Plex — ensure Plex is open with \"Advertise as player\" enabled")
        else -> CommandResult.Error("Plex returned HTTP $code")
    }
}
