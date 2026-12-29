package com.nic.lgpower.devices.plex

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
        private const val MAX_BODY_BYTES = 1024 * 1024
        internal const val PREF_PLEX_SERVER_ADDR = "plex_server_addr_"
        internal const val PREF_PLEX_SERVER_TOKEN = "plex_server_token_"
        private val lastKnownVolumeByHost = ConcurrentHashMap<String, Int>()
        private val lastUnmutedVolumeByHost = ConcurrentHashMap<String, Int>()
        private val serverMachineIdCache = ConcurrentHashMap<String, String>()
        private data class CachedMeta(
            val title: String,
            val subtitle: String,
            val posterUrl: String?,
            val plexToken: String?,
            val overview: String = "",
            val year: Int? = null,
            val runtimeMinutes: Int? = null,
            val rating: String? = null,
        )
        private val nowPlayingMetaCache = ConcurrentHashMap<String, CachedMeta>()

        fun clearServerCache() {
            serverMachineIdCache.clear()
            nowPlayingMetaCache.clear()
        }

        fun getServerAddress(prefs: android.content.SharedPreferences, deviceId: String?): String =
            if (deviceId.isNullOrBlank()) "" else prefs.getString("$PREF_PLEX_SERVER_ADDR$deviceId", "") ?: ""

        fun setServerAddress(prefs: android.content.SharedPreferences, deviceId: String, address: String?) {
            if (deviceId.isBlank()) return
            val ed = prefs.edit()
            val trimmed = address?.trim().orEmpty()
            if (trimmed.isEmpty()) ed.remove("$PREF_PLEX_SERVER_ADDR$deviceId")
            else ed.putString("$PREF_PLEX_SERVER_ADDR$deviceId", trimmed)
            ed.apply()
            clearServerCache()
        }

        fun getServerToken(prefs: android.content.SharedPreferences, deviceId: String?): String =
            if (deviceId.isNullOrBlank()) "" else prefs.getString("$PREF_PLEX_SERVER_TOKEN$deviceId", "") ?: ""

        fun setServerToken(prefs: android.content.SharedPreferences, deviceId: String, token: String?) {
            if (deviceId.isBlank()) return
            val ed = prefs.edit()
            val trimmed = token?.trim().orEmpty()
            if (trimmed.isEmpty()) ed.remove("$PREF_PLEX_SERVER_TOKEN$deviceId")
            else ed.putString("$PREF_PLEX_SERVER_TOKEN$deviceId", trimmed)
            ed.apply()
            clearServerCache()
        }

        fun removeForDevice(prefs: android.content.SharedPreferences, deviceId: String) {
            if (deviceId.isBlank()) return
            prefs.edit()
                .remove("$PREF_PLEX_SERVER_ADDR$deviceId")
                .remove("$PREF_PLEX_SERVER_TOKEN$deviceId")
                .apply()
            clearServerCache()
        }
    }

    private fun lanClientFor(host: String, timeoutMs: Long = 2_200L, trustAll: Boolean = false): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = host,
            trustAll = trustAll,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs + 1_000L,
        )

    private fun clientIdentifier(): String {
        val existing = prefs.getString("plex_client_identifier", null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val created = "tvpower-android-${java.util.UUID.randomUUID().toString().take(8)}"
        prefs.edit().putString("plex_client_identifier", created).apply()
        return created
    }

    private fun clientDeviceName(): String {
        val suffix = clientIdentifier().takeLast(4)
        val model = android.os.Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }
        return if (model != null) "${PlexProto.CLIENT_NAME} ($model $suffix)" else "${PlexProto.CLIENT_NAME} ($suffix)"
    }

    private fun get(
        url: String,
        host: String,
        targetId: String = targetClientId,
        timeoutMs: Long = 2_200L,
        token: String = "",
    ): Pair<Int, String?> = runCatching {
        val rb = Request.Builder()
            .url(url)
            .get()
            .header("X-Plex-Client-Identifier", clientIdentifier())
            .header("X-Plex-Device-Name", clientDeviceName())
            .header("X-Plex-Product", PlexProto.CLIENT_PRODUCT)
            .header("X-Plex-Version", PlexProto.CLIENT_VERSION)
        val safeTargetId = targetId.filter { it.code in 0x21..0x7E }
        if (safeTargetId.isNotBlank()) {
            rb.header("X-Plex-Target-Client-Identifier", safeTargetId)
        }
        val safeToken = token.filter { it.code in 0x21..0x7E }
        if (safeToken.isNotBlank()) {
            rb.header("X-Plex-Token", safeToken)
        }
        lanClientFor(host, timeoutMs, trustAll = url.startsWith("https://", ignoreCase = true))
            .newCall(rb.build()).execute().use { resp ->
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

    fun sendPlayback(
        action: String,
        address: String = deviceAddress,
        targetId: String = targetClientId,
        mediaType: String = "video",
    ): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val safeType = if (mediaType.equals("music", ignoreCase = true)) "music" else "video"
        val (code, _) = get(PlexProto.playbackUrl(ep, action, "type=$safeType"), ep.host, targetId)
        return mapHttpResult(code)
    }

    fun playPause(address: String = deviceAddress, targetId: String = targetClientId): CommandResult {
        val timeline = pollTimeline(address, targetId, timeoutMs = 1_200L)
        val action = if (timeline?.isPlaying == true) "pause" else "play"
        return sendPlayback(action, address, targetId, timeline?.mediaType ?: "video")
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

    fun seekTo(
        positionMs: Long,
        mediaType: String = "video",
        address: String = deviceAddress,
        targetId: String = targetClientId,
    ): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val (code, _) = get(PlexProto.seekToUrl(ep, positionMs, mediaType), ep.host, targetId)
        return mapHttpResult(code)
    }

    /** Sets Plex repeat mode: `0` = off, `1` = repeat one, `2` = repeat all. */
    fun setRepeat(
        mode: Int,
        mediaType: String = "video",
        address: String = deviceAddress,
        targetId: String = targetClientId,
    ): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val (code, _) = get(PlexProto.setPlaybackParameterUrl(ep, "repeat", mode.coerceIn(0, 2), mediaType), ep.host, targetId)
        return mapHttpResult(code)
    }

    /** Sets Plex shuffle mode: `0` = off, `1` = on. */
    fun setShuffle(
        enabled: Boolean,
        mediaType: String = "video",
        address: String = deviceAddress,
        targetId: String = targetClientId,
    ): CommandResult {
        val ep = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val (code, _) = get(PlexProto.setPlaybackParameterUrl(ep, "shuffle", if (enabled) 1 else 0, mediaType), ep.host, targetId)
        return mapHttpResult(code)
    }

    /**
     * Converts a polled [PlexProto.TimelineState] into a rich [com.nic.lgpower.devices.media.MediaNowPlaying],
     * enriching title, subtitle, and LAN poster once per `ratingKey` from the local Plex Media Server
     * when available.
     */
    fun buildNowPlaying(
        deviceId: String?,
        state: PlexProto.TimelineState?,
    ): com.nic.lgpower.devices.media.MediaNowPlaying? {
        if (state == null || !state.isActivePlayback) return null
        val rKey = state.ratingKey.orEmpty()
        var title = state.title.orEmpty()
        var subtitle = ""
        var posterUrl: String? = null
        var token: String? = null
        var overview = ""
        var year: Int? = null
        var runtimeMinutes: Int? = null
        var rating: String? = null

        if (rKey.isNotEmpty()) {
            val savedToken = getServerToken(prefs, deviceId)
            val serverEp = resolveTimelineServerEndpoint(state, deviceId)
                ?: PlexProto.parseServerEndpoint(getServerAddress(prefs, deviceId))
            val cacheKey = "${deviceId.orEmpty()}|${serverEp?.formatted().orEmpty()}|$rKey"
            val cached = nowPlayingMetaCache[cacheKey]
            if (cached != null) {
                title = cached.title
                subtitle = cached.subtitle
                posterUrl = cached.posterUrl
                token = cached.plexToken
                overview = cached.overview
                year = cached.year
                runtimeMinutes = cached.runtimeMinutes
                rating = cached.rating
            } else if (serverEp != null) {
                val (code, body) = getFromServer(
                    PlexProto.serverMetadataUrl(serverEp, rKey),
                    serverEp.host,
                    savedToken,
                    timeoutMs = 2_000L,
                )
                if (code in 200..299 && body != null) {
                    PlexProto.parseMetadataItems(body, serverEp, savedToken).firstOrNull()?.let { meta ->
                        val epSub = buildString {
                            if (meta.subtitle.isNotBlank()) append(meta.subtitle)
                            if (meta.seasonNumber != null && meta.episodeNumber != null) {
                                if (isNotEmpty()) append(" · ")
                                append(String.format(java.util.Locale.US, "S%02dE%02d", meta.seasonNumber, meta.episodeNumber))
                            } else if (meta.year != null && isEmpty()) {
                                append(meta.year)
                            }
                        }
                        val entry = CachedMeta(
                            title = meta.title,
                            subtitle = epSub,
                            posterUrl = meta.posterUrl,
                            plexToken = meta.plexToken,
                            overview = meta.overview,
                            year = meta.year,
                            runtimeMinutes = meta.runtimeMinutes,
                            rating = meta.rating,
                        )
                        if (nowPlayingMetaCache.size > 48) nowPlayingMetaCache.clear()
                        nowPlayingMetaCache[cacheKey] = entry
                        title = entry.title
                        subtitle = entry.subtitle
                        posterUrl = entry.posterUrl
                        token = entry.plexToken
                        overview = entry.overview
                        year = entry.year
                        runtimeMinutes = entry.runtimeMinutes
                        rating = entry.rating
                    }
                }
            }
        }
        val durMs = state.durationMs ?: 0L
        val posMs = (state.timeMs ?: 0L).coerceAtMost(if (durMs > 0L) durMs else Long.MAX_VALUE)
        return com.nic.lgpower.devices.media.MediaNowPlaying(
            title = title.ifBlank { "Plex" },
            subtitle = subtitle,
            playing = state.isPlaying,
            positionMs = posMs,
            durationMs = durMs,
            posterUrl = posterUrl,
            plexToken = token,
            canSeek = durMs > 0L,
            mediaType = state.mediaType ?: "video",
            overview = overview,
            year = year,
            runtimeMinutes = runtimeMinutes ?: if (durMs > 0L) (durMs / 60_000L).toInt().coerceAtLeast(1) else null,
            rating = rating,
        )
    }

    // ─── Plex Media Server (PMS) Auto-Discovery, Library Browsing & Casting ─────

    private fun getFromServer(
        url: String,
        host: String,
        token: String,
        timeoutMs: Long = 4_500L,
    ): Pair<Int, String?> = runCatching {
        val rb = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("X-Plex-Client-Identifier", clientIdentifier())
            .header("X-Plex-Device-Name", clientDeviceName())
            .header("X-Plex-Product", PlexProto.CLIENT_PRODUCT)
            .header("X-Plex-Version", PlexProto.CLIENT_VERSION)
        val safeToken = token.filter { it.code in 0x21..0x7E }
        if (safeToken.isNotBlank()) rb.header("X-Plex-Token", safeToken)
        lanClientFor(host, timeoutMs, trustAll = url.startsWith("https://", ignoreCase = true))
            .newCall(rb.build()).execute().use { resp ->
                resp.code to AppHttp.readBoundedUtf8(resp.body, MAX_BODY_BYTES)
            }
    }.getOrDefault(-1 to null)

    private fun putToServer(
        url: String,
        host: String,
        token: String,
        timeoutMs: Long = 3_000L,
    ): Int = runCatching {
        val rb = Request.Builder()
            .url(url)
            .put(ByteArray(0).toRequestBody(null))
            .header("Accept", "application/json")
            .header("X-Plex-Client-Identifier", clientIdentifier())
            .header("X-Plex-Device-Name", clientDeviceName())
            .header("X-Plex-Product", PlexProto.CLIENT_PRODUCT)
            .header("X-Plex-Version", PlexProto.CLIENT_VERSION)
        val safeToken = token.filter { it.code in 0x21..0x7E }
        if (safeToken.isNotBlank()) rb.header("X-Plex-Token", safeToken)
        lanClientFor(host, timeoutMs, trustAll = url.startsWith("https://", ignoreCase = true))
            .newCall(rb.build()).execute().use { resp -> resp.code }
    }.getOrDefault(-1)

    fun getTracks(
        deviceId: String?,
        address: String = deviceAddress,
        targetId: String = targetClientId,
    ): com.nic.lgpower.devices.media.MediaTracksResult {
        val timeline = pollTimeline(address, targetId, timeoutMs = 2_000L)
            ?: return com.nic.lgpower.devices.media.MediaTracksResult(
                error = "Could not reach Plex — ensure Plex is open with \"Advertise as player\" enabled",
            )
        if (!timeline.isActivePlayback) {
            return com.nic.lgpower.devices.media.MediaTracksResult(nothingPlaying = true)
        }
        val rKey = timeline.ratingKey.orEmpty()
        if (rKey.isEmpty()) {
            return com.nic.lgpower.devices.media.MediaTracksResult(
                error = "Plex did not report a media ID for the current stream",
            )
        }
        val timelineServerEp = resolveTimelineServerEndpoint(timeline, deviceId)
        val (serverEp, token) = if (timelineServerEp != null) {
            timelineServerEp to getServerToken(prefs, deviceId)
        } else {
            val resolvedPair = resolveServerEndpoint(deviceId)
            val ep = resolvedPair.first
                ?: return com.nic.lgpower.devices.media.MediaTracksResult(
                    error = "Configure your LAN Plex Media Server to list subtitle & audio tracks",
                    needsServerSetup = true,
                )
            ep to resolvedPair.second.ifBlank { getServerToken(prefs, deviceId) }
        }
        val (code, body) = getFromServer(
            PlexProto.serverMetadataUrl(serverEp, rKey),
            serverEp.host,
            token,
            timeoutMs = 3_500L,
        )
        return when {
            code in 200..299 && body != null ->
                PlexProto.parseMediaTracks(body, timeline, serverEp.formatted())
                    ?: com.nic.lgpower.devices.media.MediaTracksResult(error = "Could not parse Plex track list")
            code == 401 || code == 403 ->
                com.nic.lgpower.devices.media.MediaTracksResult(
                    error = "Plex Media Server requires an X-Plex-Token",
                    needsServerSetup = true,
                )
            code < 0 ->
                com.nic.lgpower.devices.media.MediaTracksResult(
                    error = "Could not reach Plex Media Server at ${serverEp.host}:${serverEp.port}",
                )
            else ->
                com.nic.lgpower.devices.media.MediaTracksResult(error = "Plex Server returned HTTP $code")
        }
    }

    fun setSubtitleTrack(
        deviceId: String?,
        streamId: String?,
        partId: String? = null,
        serverAddress: String? = null,
        mediaType: String = "video",
        address: String = deviceAddress,
        targetId: String = targetClientId,
    ): CommandResult = applyPlexStreams(
        deviceId = deviceId,
        subtitleStreamId = streamId ?: "0",
        audioStreamId = null,
        partId = partId,
        serverAddress = serverAddress,
        mediaType = mediaType,
        address = address,
        targetId = targetId,
    )

    fun setAudioTrack(
        deviceId: String?,
        streamId: String,
        partId: String? = null,
        serverAddress: String? = null,
        mediaType: String = "video",
        address: String = deviceAddress,
        targetId: String = targetClientId,
    ): CommandResult = applyPlexStreams(
        deviceId = deviceId,
        subtitleStreamId = null,
        audioStreamId = streamId,
        partId = partId,
        serverAddress = serverAddress,
        mediaType = mediaType,
        address = address,
        targetId = targetId,
    )

    private fun applyPlexStreams(
        deviceId: String?,
        subtitleStreamId: String?,
        audioStreamId: String?,
        partId: String?,
        serverAddress: String?,
        mediaType: String,
        address: String,
        targetId: String,
    ): CommandResult {
        val playerEp = PlexProto.parseEndpoint(address) ?: return CommandResult.Error("No Plex address configured")
        val playerUrl = PlexProto.setStreamsUrl(
            ep = playerEp,
            subtitleStreamId = subtitleStreamId,
            audioStreamId = audioStreamId,
            mediaType = mediaType,
        )
        val (playerCode, _) = get(playerUrl, playerEp.host, targetId, timeoutMs = 2_500L)

        // Also persist selection on Plex Media Server's media part when available so both live
        // playback and server-managed clients stay in sync.
        var serverCode = -1
        if (!partId.isNullOrBlank()) {
            val serverEp = PlexProto.parseServerEndpoint(serverAddress)
                ?: PlexProto.parseServerEndpoint(getServerAddress(prefs, deviceId))
            if (serverEp != null) {
                val token = getServerToken(prefs, deviceId)
                val partUrl = PlexProto.serverPartStreamsUrl(
                    serverEp = serverEp,
                    partId = partId,
                    subtitleStreamId = subtitleStreamId,
                    audioStreamId = audioStreamId,
                )
                serverCode = putToServer(partUrl, serverEp.host, token, timeoutMs = 2_500L)
            }
        }
        return when {
            playerCode in 200..299 || serverCode in 200..299 -> CommandResult.Success
            else -> mapHttpResult(playerCode)
        }
    }

    /** Discovers local Plex Media Servers via UDP GDM (port 32414) + probing the player host on port 32400. */
    fun discoverLanServers(
        playerAddress: String = deviceAddress,
        timeoutMs: Long = 1_400L,
    ): List<PlexProto.GdmServer> {
        val found = LinkedHashMap<String, PlexProto.GdmServer>()
        val wifi = runCatching {
            appContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        }.getOrNull()
        val multicastLock = runCatching {
            wifi?.createMulticastLock("tvp_plex_gdm")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        try {
            runCatching {
                java.net.DatagramSocket().use { sock ->
                    com.nic.lgpower.core.network.LanNetwork.get(appContext)?.let { net ->
                        runCatching { net.bindSocket(sock) }
                    }
                    sock.broadcast = true
                    sock.soTimeout = 350
                    val bytes = PlexProto.GDM_QUERY.toByteArray(Charsets.UTF_8)
                    listOf(PlexProto.GDM_MULTICAST_ADDR, "255.255.255.255").forEach { addr ->
                        runCatching {
                            val dp = java.net.DatagramPacket(
                                bytes,
                                bytes.size,
                                java.net.InetAddress.getByName(addr),
                                PlexProto.GDM_SERVER_PORT,
                            )
                            sock.send(dp)
                        }
                    }
                    val buf = ByteArray(2048)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        val pkt = java.net.DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(pkt)
                            val sender = pkt.address?.hostAddress ?: continue
                            val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                            PlexProto.parseGdmServerResponse(text, sender)?.let { srv ->
                                found.putIfAbsent(srv.address, srv)
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                            continue
                        }
                    }
                }
            }
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
        }
        // Also probe player host on port 32400 (common on Shield / HTPC running both server & player)
        PlexProto.parseEndpoint(playerAddress)?.let { playerEp ->
            val candidate = PlexProto.Endpoint(playerEp.host, PlexProto.DEFAULT_SERVER_PORT)
            val key = "${candidate.host}:${candidate.port}"
            if (!found.containsKey(key)) {
                val (code, body) = getFromServer(PlexProto.serverIdentityUrl(candidate), candidate.host, "", timeoutMs = 1_200L)
                if (code in 200..299 && body != null) {
                    val mid = PlexProto.parseServerMachineId(body).orEmpty()
                    found[key] = PlexProto.GdmServer(candidate.host, candidate.port, "Plex Media Server", mid)
                }
            }
        }
        return found.values.toList()
    }

    private fun resolveServerEndpoint(deviceId: String?): Pair<PlexProto.Endpoint?, String> {
        val savedAddr = getServerAddress(prefs, deviceId)
        val token = getServerToken(prefs, deviceId)
        val parsed = PlexProto.parseServerEndpoint(savedAddr)
        if (parsed != null) return parsed to token
        // Attempt silent auto-discovery once if user hasn't configured a server yet
        val discovered = discoverLanServers(deviceAddress, timeoutMs = 1_000L).firstOrNull()
        if (discovered != null && !deviceId.isNullOrBlank()) {
            setServerAddress(prefs, deviceId, discovered.address)
            if (discovered.machineIdentifier.isNotBlank()) {
                serverMachineIdCache[discovered.address] = discovered.machineIdentifier
            }
            return PlexProto.Endpoint(discovered.ip, discovered.port) to token
        }
        return null to token
    }

    fun listLibrarySections(
        deviceId: String?,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibrarySection> {
        val (ep, token) = resolveServerEndpoint(deviceId)
        if (ep == null) {
            return com.nic.lgpower.devices.media.MediaLibraryResult(
                items = emptyList(),
                error = "Connect your Plex Media Server to browse libraries",
                needsServerSetup = true,
            )
        }
        val (code, body) = getFromServer(PlexProto.serverSectionsUrl(ep), ep.host, token)
        return when {
            code in 200..299 && body != null ->
                com.nic.lgpower.devices.media.MediaLibraryResult(PlexProto.parseLibrarySections(body))
            code == 401 || code == 403 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(
                    emptyList(),
                    "Plex Media Server requires an X-Plex-Token",
                    needsServerSetup = true,
                )
            code < 0 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(
                    emptyList(),
                    "Could not reach Plex Media Server at ${ep.host}:${ep.port}",
                    needsServerSetup = true,
                )
            else ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Plex Server returned HTTP $code")
        }
    }

    fun browseLibrarySection(
        deviceId: String?,
        sectionId: String,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val (ep, token) = resolveServerEndpoint(deviceId)
        if (ep == null) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), needsServerSetup = true)
        val url = if (sectionId == "recent") {
            PlexProto.serverRecentlyAddedUrl(ep, 40)
        } else {
            PlexProto.serverSectionItemsUrl(ep, sectionId, 80)
        }
        val (code, body) = getFromServer(url, ep.host, token)
        return mapServerItems(code, body, ep, token)
    }

    fun listLibraryChildren(
        deviceId: String?,
        item: com.nic.lgpower.devices.media.MediaLibraryItem,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val (ep, token) = resolveServerEndpoint(deviceId)
        if (ep == null) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), needsServerSetup = true)
        val (code, body) = getFromServer(PlexProto.serverChildrenUrl(ep, item.playKey), ep.host, token)
        return mapServerItems(code, body, ep, token)
    }

    fun searchLibrary(
        deviceId: String?,
        query: String,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val q = query.trim()
        if (q.isEmpty()) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
        val (ep, token) = resolveServerEndpoint(deviceId)
        if (ep == null) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), needsServerSetup = true)
        val (code, body) = getFromServer(PlexProto.serverSearchUrl(ep, q, 30), ep.host, token)
        return when {
            code in 200..299 && body != null ->
                com.nic.lgpower.devices.media.MediaLibraryResult(PlexProto.parseSearchHubItems(body, ep, token))
            code == 401 || code == 403 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Plex Media Server requires an X-Plex-Token", needsServerSetup = true)
            code < 0 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Plex Media Server")
            else ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Plex Server returned HTTP $code")
        }
    }

    fun playLibraryItem(
        deviceId: String?,
        item: com.nic.lgpower.devices.media.MediaLibraryItem,
        playerAddress: String = deviceAddress,
        targetId: String = targetClientId,
    ): CommandResult {
        val playerEp = PlexProto.parseEndpoint(playerAddress)
            ?: return CommandResult.Error("No Plex player address configured")
        val (serverEp, token) = resolveServerEndpoint(deviceId)
        if (serverEp == null) return CommandResult.Error("Configure Plex Media Server first")
        val cacheKey = "${serverEp.host}:${serverEp.port}"
        var machineId = serverMachineIdCache[cacheKey].orEmpty()
        if (machineId.isBlank()) {
            val (idCode, idBody) = getFromServer(PlexProto.serverIdentityUrl(serverEp), serverEp.host, token, timeoutMs = 2_000L)
            if (idCode in 200..299 && idBody != null) {
                machineId = PlexProto.parseServerMachineId(idBody).orEmpty()
                if (machineId.isNotBlank()) serverMachineIdCache[cacheKey] = machineId
            }
        }
        val mediaType = when (item.kind) {
            com.nic.lgpower.devices.media.MediaItemKind.ALBUM,
            com.nic.lgpower.devices.media.MediaItemKind.TRACK -> "music"
            else -> "video"
        }
        val playToken = fetchDelegationToken(serverEp, token)
        val url = PlexProto.playMediaUrl(
            playerEp = playerEp,
            serverEp = serverEp,
            serverMachineId = machineId,
            ratingKey = item.playKey,
            mediaType = mediaType,
            token = playToken,
        )
        val (code, _) = get(url, playerEp.host, targetId, timeoutMs = 3_000L, token = playToken)
        return mapHttpResult(code)
    }

    /**
     * Resolves a server endpoint from a polled [PlexProto.TimelineState], preserving the saved
     * `https://` scheme when the timeline reports the same server host without a scheme.
     */
    private fun resolveTimelineServerEndpoint(
        timeline: PlexProto.TimelineState,
        deviceId: String?,
    ): PlexProto.Endpoint? {
        val addr = timeline.serverAddress?.trim().orEmpty()
        if (addr.isEmpty()) return null
        val fmtHost = if (':' in addr && !addr.startsWith("[")) "[$addr]" else addr
        val parsed = PlexProto.parseServerEndpoint(
            if (timeline.serverPort != null) "$fmtHost:${timeline.serverPort}" else fmtHost,
        ) ?: return null
        val savedEp = PlexProto.parseServerEndpoint(getServerAddress(prefs, deviceId))
        return if (savedEp != null &&
            savedEp.scheme.equals("https", ignoreCase = true) &&
            savedEp.host.equals(parsed.host, ignoreCase = true)
        ) {
            parsed.copy(scheme = "https")
        } else {
            parsed
        }
    }

    /**
     * Requests a short-lived transient delegation token from PMS so `playMedia` doesn't expose
     * the user's long-lived `X-Plex-Token` in player query URLs when PMS supports delegation.
     */
    private fun fetchDelegationToken(serverEp: PlexProto.Endpoint, longLivedToken: String): String {
        if (longLivedToken.isBlank()) return ""
        val (code, body) = getFromServer(
            PlexProto.serverDelegationTokenUrl(serverEp),
            serverEp.host,
            longLivedToken,
            timeoutMs = 1_500L,
        )
        if (code in 200..299 && body != null) {
            PlexProto.parseDelegationToken(body)?.let { return it }
        }
        return longLivedToken
    }

    fun loadShortcuts(deviceId: String? = pinnedTarget?.id): List<com.nic.lgpower.core.DeviceApp> {
        val id = deviceId ?: TvStore.activeId(prefs)
        val key = if (id != null) TvStore.shortcutsKeyFor(id) else TvStore.shortcutsKey(prefs)
        val saved = com.nic.lgpower.devices.common.DeviceShortcutStore.loadForKey(prefs, key)
        if (saved.isNotEmpty()) return saved
        val explicitlyCleared = id != null && prefs.getBoolean("shortcuts_cleared_$id", false)
        return if (explicitlyCleared) emptyList() else com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts()
    }

    fun saveShortcuts(apps: List<com.nic.lgpower.core.DeviceApp>) {
        val id = pinnedTarget?.id ?: TvStore.activeId(prefs)
        val key = if (id != null) TvStore.shortcutsKeyFor(id) else TvStore.shortcutsKey(prefs)
        com.nic.lgpower.devices.common.DeviceShortcutStore.saveForKey(prefs, key, apps)
        if (id != null) prefs.edit().putBoolean("shortcuts_cleared_$id", apps.isEmpty()).apply()
    }

    fun listShortcutOptions(deviceId: String? = pinnedTarget?.id): Pair<List<com.nic.lgpower.core.DeviceApp>, String?> {
        val secRes = listLibrarySections(deviceId)
        if (secRes.items.isNotEmpty()) {
            return com.nic.lgpower.devices.media.MediaLibraryShortcuts.fromSections(secRes.items) to null
        }
        return com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts() to null
    }

    private fun mapServerItems(
        code: Int,
        body: String?,
        ep: PlexProto.Endpoint,
        token: String,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> = when {
        code in 200..299 && body != null ->
            com.nic.lgpower.devices.media.MediaLibraryResult(PlexProto.parseMetadataItems(body, ep, token))
        code == 401 || code == 403 ->
            com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Plex Media Server requires an X-Plex-Token", needsServerSetup = true)
        code < 0 ->
            com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Plex Media Server at ${ep.host}:${ep.port}")
        else ->
            com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Plex Server returned HTTP $code")
    }

    private fun mapHttpResult(code: Int): CommandResult = when {
        code in 200..299 -> CommandResult.Success
        code == 401 || code == 403 -> CommandResult.NeedsPairing
        code < 0 -> CommandResult.Error("Could not reach Plex — ensure Plex is open with \"Advertise as player\" enabled")
        else -> CommandResult.Error("Plex returned HTTP $code")
    }
}
