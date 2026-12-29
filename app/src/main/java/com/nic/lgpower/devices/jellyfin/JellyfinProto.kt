package com.nic.lgpower.devices.jellyfin

import com.nic.lgpower.core.network.LanHostValidator
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin Jellyfin Sessions Remote-Control REST API & UDP discovery (port 7359) helpers.
 *
 * Controls any active Jellyfin player session (`SupportsRemoteControl == true`) through your
 * local Jellyfin server over HTTP/HTTPS on the LAN.
 */
object JellyfinProto {

    const val DEFAULT_PORT = 8096
    const val DISCOVERY_PORT = 7359
    const val DISCOVERY_QUERY = "who is JellyfinServer?"

    const val CLIENT_NAME = "TV Power"
    const val DEVICE_NAME = "Android"
    const val DEVICE_ID = "tvpower-android-remote"
    const val CLIENT_VERSION = "1.0"

    data class Endpoint(
        val scheme: String = "http",
        val host: String,
        val port: Int = DEFAULT_PORT,
    ) {
        fun baseUrl(): String = "$scheme://${LanHostValidator.formatUrlHost(host)}:$port"
        fun formatted(): String {
            val h = LanHostValidator.formatUrlHost(host)
            return when {
                scheme == "https" -> "https://$h:$port"
                port == DEFAULT_PORT -> host
                else -> "$h:$port"
            }
        }
    }

    data class AuthConfig(
        val token: String = "",
        val sessionId: String = "",
        val clientLabel: String = "",
        val username: String = "",
    )

    data class DiscoveredServer(
        val address: String,
        val name: String,
        val serverId: String,
    )

    data class RemoteSession(
        val id: String,
        val deviceName: String,
        val client: String,
        val userName: String,
        val supportsRemoteControl: Boolean,
        val volumeLevel: Int?,
        val isMuted: Boolean?,
        val isPaused: Boolean?,
        val nowPlayingTitle: String?,
        val nowPlaying: com.nic.lgpower.devices.media.MediaNowPlaying? = null,
        val tracks: com.nic.lgpower.devices.media.MediaTracksResult? = null,
    ) {
        val displayLabel: String
            get() = buildString {
                append(deviceName.ifBlank { client.ifBlank { "Jellyfin Player" } })
                if (client.isNotBlank() && !deviceName.contains(client, ignoreCase = true)) {
                    append(" (").append(client).append(")")
                }
            }
    }

    /**
     * Parses `"192.168.1.50"`, `"192.168.1.50:8096"`, `"http://192.168.1.50:8096"`, or
     * `"https://192.168.1.50:8920"` and validates that the host is a private LAN IPv4 address.
     */
    fun parseEndpoint(raw: String?): Endpoint? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val scheme: String
        val withoutScheme: String
        when {
            trimmed.startsWith("https://", ignoreCase = true) -> {
                scheme = "https"
                withoutScheme = trimmed.substring(8)
            }
            trimmed.startsWith("http://", ignoreCase = true) -> {
                scheme = "http"
                withoutScheme = trimmed.substring(7)
            }
            else -> {
                scheme = "http"
                withoutScheme = trimmed
            }
        }
        val hostPort = withoutScheme.substringBefore('/').trim()
        val host: String
        val port: Int
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close <= 1) return null
            host = hostPort.substring(1, close).trim()
            val after = hostPort.substring(close + 1).trim()
            port = when {
                after.isEmpty() -> if (scheme == "https") 8920 else DEFAULT_PORT
                after.startsWith(":") -> after.substring(1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                else -> return null
            }
        } else {
            val firstColon = hostPort.indexOf(':')
            val lastColon = hostPort.lastIndexOf(':')
            if (firstColon > 0 && firstColon == lastColon) {
                host = hostPort.substring(0, lastColon).trim()
                port = hostPort.substring(lastColon + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            } else {
                // Unbracketed IPv6 literal (multiple colons) or bare host without port
                host = hostPort
                port = if (scheme == "https") 8920 else DEFAULT_PORT
            }
        }
        if (!LanHostValidator.isPrivateLanHost(host)) return null
        return Endpoint(scheme, host, port)
    }

    /** Packs Jellyfin auth token & pinned player session metadata into `TvStore.Tv.clientKey`. */
    fun encodeAuth(config: AuthConfig): String = JSONObject().apply {
        put("token", config.token)
        if (config.sessionId.isNotBlank()) put("sessionId", config.sessionId)
        if (config.clientLabel.isNotBlank()) put("clientLabel", config.clientLabel)
        if (config.username.isNotBlank()) put("username", config.username)
    }.toString()

    /** Decodes `TvStore.Tv.clientKey` (supports both JSON [AuthConfig] and raw API key strings). */
    fun decodeAuth(raw: String?): AuthConfig {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return AuthConfig()
        if (s.startsWith("{")) {
            return runCatching {
                val obj = JSONObject(s)
                AuthConfig(
                    token = obj.optString("token", ""),
                    sessionId = obj.optString("sessionId", ""),
                    clientLabel = obj.optString("clientLabel", ""),
                    username = obj.optString("username", ""),
                )
            }.getOrDefault(AuthConfig())
        }
        return AuthConfig(token = s)
    }

    private val SESSION_ID_RE = Regex("^[a-zA-Z0-9_-]{1,128}$")

    fun isValidSessionId(id: String?): Boolean = id != null && SESSION_ID_RE.matches(id)

    private fun sanitizeHeaderParam(raw: String, fallback: String): String =
        raw.filter { it.code in 0x20..0x7E && it != '"' && it != '\\' }.trim().ifEmpty { fallback }

    /** Standard Jellyfin `Authorization` header (sanitizes parameters to prevent header injection). */
    fun authHeader(
        token: String = "",
        deviceId: String = DEVICE_ID,
        deviceName: String = DEVICE_NAME,
    ): String = buildString {
        append("MediaBrowser Client=\"").append(CLIENT_NAME).append("\", ")
        append("Device=\"").append(sanitizeHeaderParam(deviceName, DEVICE_NAME)).append("\", ")
        append("DeviceId=\"").append(sanitizeHeaderParam(deviceId, DEVICE_ID)).append("\", ")
        append("Version=\"").append(CLIENT_VERSION).append("\"")
        val safeToken = token.filter { it.code in 0x21..0x7E && it != '"' && it != '\\' }
        if (safeToken.isNotBlank()) {
            append(", Token=\"").append(safeToken).append("\"")
        }
    }

    fun authenticateBody(username: String, password: String): String = JSONObject().apply {
        put("Username", username)
        put("Pw", password)
    }.toString()

    fun parseAccessToken(json: String): String? = runCatching {
        JSONObject(json).optString("AccessToken", "").takeIf { it.isNotBlank() }
    }.getOrNull()

    fun commandBody(name: String, arguments: Map<String, String> = emptyMap()): String = JSONObject().apply {
        put("Name", name)
        if (arguments.isNotEmpty()) {
            val args = JSONObject()
            arguments.forEach { (k, v) -> args.put(k, v) }
            put("Arguments", args)
        }
    }.toString()

    /**
     * Parses Jellyfin UDP port-7359 discovery reply JSON.
     *
     * Prefers the UDP packet's [senderIp] when present (keeping the reported scheme and port)
     * so Docker/containerized Jellyfin servers reporting internal `172.x` bridge IPs still
     * resolve to the host's reachable LAN IP.
     */
    fun parseDiscoveryResponse(json: String, senderIp: String? = null): DiscoveredServer? = runCatching {
        val obj = JSONObject(json)
        val rawAddr = obj.optString("Address", "").trim()
        val parsedAddr = parseEndpoint(rawAddr)
        val ep = when {
            senderIp != null && LanHostValidator.isPrivateLanHost(senderIp) -> Endpoint(
                scheme = parsedAddr?.scheme ?: "http",
                host = senderIp,
                port = parsedAddr?.port ?: DEFAULT_PORT,
            )
            parsedAddr != null -> parsedAddr
            else -> return null
        }
        val name = obj.optString("Name", "").ifBlank { "Jellyfin" }
        val id = obj.optString("Id", "")
        DiscoveredServer(address = ep.formatted(), name = name, serverId = id)
    }.getOrNull()

    /** Parses `GET /System/Info/Public` JSON into server name + ID. */
    fun parsePublicInfo(json: String): Pair<String, String>? = runCatching {
        val obj = JSONObject(json)
        val name = obj.optString("ServerName", "").takeIf { it.isNotBlank() } ?: return null
        val id = obj.optString("Id", "")
        name to id
    }.getOrNull()

    /** Parses `GET /Sessions` JSON array into controllable remote player sessions with live Now Playing state. */
    fun parseSessions(
        json: String,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): List<RemoteSession> = runCatching {
        val arr = JSONArray(json)
        val out = ArrayList<RemoteSession>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val id = s.optString("Id", "")
            if (!isValidSessionId(id)) continue
            val supportsRemote = s.optBoolean("SupportsRemoteControl", false)
            val client = s.optString("Client", "")
            // Exclude TV Power's own API client session if listed
            if (client.equals(CLIENT_NAME, ignoreCase = true)) continue
            val playState = s.optJSONObject("PlayState")
            val vol = if (playState != null && playState.has("VolumeLevel") && !playState.isNull("VolumeLevel")) {
                playState.optInt("VolumeLevel", -1).takeIf { it in 0..100 }
            } else null
            val muted = if (playState != null && playState.has("IsMuted") && !playState.isNull("IsMuted")) {
                playState.optBoolean("IsMuted")
            } else null
            val paused = if (playState != null && playState.has("IsPaused") && !playState.isNull("IsPaused")) {
                playState.optBoolean("IsPaused")
            } else null
            val npItem = s.optJSONObject("NowPlayingItem")
            val nowPlayingTitle = npItem?.optString("Name", "")?.takeIf { it.isNotBlank() }
            val nowPlaying = if (npItem != null && nowPlayingTitle != null) {
                val posTicks = playState?.optLong("PositionTicks", 0L)?.coerceAtLeast(0L) ?: 0L
                val durTicks = npItem.optLong("RunTimeTicks", 0L).coerceAtLeast(0L)
                val posMs = posTicks / 10_000L
                val durMs = durTicks / 10_000L
                val canSeek = (playState?.optBoolean("CanSeek", true) ?: true) && durMs > 0L
                val seriesName = npItem.optString("SeriesName", "").trim()
                val seasonNum = npItem.optInt("ParentIndexNumber", -1)
                val epNum = npItem.optInt("IndexNumber", -1)
                val albumArtist = npItem.optString("AlbumArtist", "").trim()
                val album = npItem.optString("Album", "").trim()
                val year = npItem.optInt("ProductionYear", 0).takeIf { it > 1800 }
                val subtitle = when {
                    seriesName.isNotEmpty() && seasonNum >= 0 && epNum >= 0 ->
                        String.format(java.util.Locale.US, "%s · S%02dE%02d", seriesName, seasonNum, epNum)
                    seriesName.isNotEmpty() -> seriesName
                    albumArtist.isNotEmpty() && album.isNotEmpty() -> "$albumArtist · $album"
                    albumArtist.isNotEmpty() -> albumArtist
                    year != null -> year.toString()
                    else -> ""
                }
                val itemId = npItem.optString("Id", "").trim()
                val seriesId = npItem.optString("SeriesId", "").trim()
                val hasPrimary = npItem.optJSONObject("ImageTags")?.optString("Primary", "")?.isNotBlank() == true
                val posterId = when {
                    hasPrimary && isValidSessionId(itemId) -> itemId
                    isValidSessionId(seriesId) -> seriesId
                    isValidSessionId(itemId) -> itemId
                    else -> null
                }
                val posterUrl = if (posterId != null && endpoint != null) posterUrl(endpoint, posterId) else null
                val rawType = npItem.optString("Type", "")
                val overview = npItem.optString("Overview", "").trim()
                val rating = npItem.optDouble("CommunityRating", 0.0)
                    .takeIf { it > 0.0 && it <= 10.0 }
                    ?.let { String.format(java.util.Locale.US, "%.1f", it) }
                val runtimeMin = if (durMs > 0L) (durMs / 60_000L).toInt().coerceAtLeast(1) else null
                val genres = buildString {
                    val gArr = npItem.optJSONArray("Genres")
                    if (gArr != null) {
                        for (gIdx in 0 until minOf(gArr.length(), 3)) {
                            val g = gArr.optString(gIdx, "").trim()
                            if (g.isNotEmpty()) {
                                if (isNotEmpty()) append(" · ")
                                append(g)
                            }
                        }
                    }
                }
                com.nic.lgpower.devices.media.MediaNowPlaying(
                    title = nowPlayingTitle,
                    subtitle = subtitle,
                    playing = paused != true,
                    positionMs = posMs.coerceAtMost(if (durMs > 0L) durMs else posMs),
                    durationMs = durMs,
                    posterUrl = posterUrl,
                    authHeader = authHeader,
                    canSeek = canSeek,
                    mediaType = if (rawType == "Audio") "music" else "video",
                    overview = overview,
                    year = year,
                    runtimeMinutes = runtimeMin,
                    rating = rating,
                    genres = genres,
                )
            } else null
            val tracks = if (npItem != null && nowPlayingTitle != null) {
                parseSessionTracks(npItem, playState, nowPlayingTitle)
            } else null
            out.add(
                RemoteSession(
                    id = id,
                    deviceName = s.optString("DeviceName", ""),
                    client = client,
                    userName = s.optString("UserName", ""),
                    supportsRemoteControl = supportsRemote,
                    volumeLevel = vol,
                    isMuted = muted,
                    isPaused = paused,
                    nowPlayingTitle = nowPlayingTitle,
                    nowPlaying = nowPlaying,
                    tracks = tracks,
                ),
            )
        }
        out.filter { it.supportsRemoteControl }
    }.getOrDefault(emptyList())

    private fun parseSessionTracks(
        npItem: JSONObject,
        playState: JSONObject?,
        mediaTitle: String,
    ): com.nic.lgpower.devices.media.MediaTracksResult {
        val activeSubIdx = if (playState != null && playState.has("SubtitleStreamIndex") && !playState.isNull("SubtitleStreamIndex")) {
            playState.optInt("SubtitleStreamIndex", -1).takeIf { it >= 0 }
        } else null
        val activeAudioIdx = if (playState != null && playState.has("AudioStreamIndex") && !playState.isNull("AudioStreamIndex")) {
            playState.optInt("AudioStreamIndex", -1).takeIf { it >= 0 }
        } else null
        val activeSubId = activeSubIdx?.toString()
        val activeAudioId = activeAudioIdx?.toString()

        val streams = npItem.optJSONArray("MediaStreams")
            ?: npItem.optJSONArray("MediaSources")?.optJSONObject(0)?.optJSONArray("MediaStreams")
        val subtitles = ArrayList<com.nic.lgpower.devices.media.MediaTrack>()
        val audioTracks = ArrayList<com.nic.lgpower.devices.media.MediaTrack>()
        if (streams != null) {
            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i) ?: continue
                val type = st.optString("Type", "").trim()
                val idx = st.optInt("Index", -1)
                if (idx < 0) continue
                val idStr = idx.toString()
                val rawLang = st.optString("Language", "").trim()
                val lang = com.nic.lgpower.devices.media.MediaTrackFormat.languageName(rawLang)
                val displayTitle = st.optString("DisplayTitle", "").trim()
                val rawTitle = st.optString("Title", "").trim()
                val codec = st.optString("Codec", "").trim().uppercase(java.util.Locale.ROOT)
                val isDefault = st.optBoolean("IsDefault", false)
                val isForced = st.optBoolean("IsForced", false)
                val isImpaired = st.optBoolean("IsHearingImpaired", false)
                when {
                    type.equals("Subtitle", ignoreCase = true) -> {
                        val title = when {
                            lang.isNotEmpty() -> lang
                            displayTitle.isNotEmpty() -> displayTitle
                            rawTitle.isNotEmpty() -> rawTitle
                            else -> "Track ${subtitles.size + 1}"
                        }
                        val detailParts = ArrayList<String>(3)
                        if (rawTitle.isNotEmpty() && !rawTitle.equals(title, ignoreCase = true)) {
                            detailParts.add(rawTitle)
                        } else if (displayTitle.isNotEmpty() && !displayTitle.equals(title, ignoreCase = true)) {
                            detailParts.add(displayTitle)
                        }
                        if (codec.isNotEmpty() && detailParts.none { it.contains(codec, ignoreCase = true) }) {
                            detailParts.add(codec)
                        }
                        subtitles.add(
                            com.nic.lgpower.devices.media.MediaTrack(
                                id = idStr,
                                kind = com.nic.lgpower.devices.media.MediaTrackKind.SUBTITLE,
                                title = title,
                                detail = detailParts.joinToString(" · "),
                                language = lang.ifEmpty { rawLang },
                                isDefault = isDefault,
                                isForced = isForced,
                                isHearingImpaired = isImpaired,
                                isActive = activeSubId == idStr,
                            ),
                        )
                    }
                    type.equals("Audio", ignoreCase = true) -> {
                        val chLayout = st.optString("ChannelLayout", "").trim().ifEmpty {
                            com.nic.lgpower.devices.media.MediaTrackFormat.channelLayout(st.optInt("Channels", 0))
                        }
                        val title = when {
                            lang.isNotEmpty() -> lang
                            displayTitle.isNotEmpty() -> displayTitle
                            rawTitle.isNotEmpty() -> rawTitle
                            else -> "Audio ${audioTracks.size + 1}"
                        }
                        val detailParts = ArrayList<String>(3)
                        if (displayTitle.isNotEmpty() && !displayTitle.equals(title, ignoreCase = true)) {
                            detailParts.add(displayTitle)
                        } else {
                            if (rawTitle.isNotEmpty() && !rawTitle.equals(title, ignoreCase = true)) detailParts.add(rawTitle)
                            if (codec.isNotEmpty()) detailParts.add(codec)
                            if (chLayout.isNotEmpty()) detailParts.add(chLayout)
                        }
                        audioTracks.add(
                            com.nic.lgpower.devices.media.MediaTrack(
                                id = idStr,
                                kind = com.nic.lgpower.devices.media.MediaTrackKind.AUDIO,
                                title = title,
                                detail = detailParts.joinToString(" · "),
                                language = lang.ifEmpty { rawLang },
                                isDefault = isDefault,
                                isHearingImpaired = isImpaired,
                                isActive = activeAudioId == idStr,
                            ),
                        )
                    }
                }
            }
        }
        val rawType = npItem.optString("Type", "")
        return com.nic.lgpower.devices.media.MediaTracksResult(
            mediaTitle = mediaTitle,
            subtitles = subtitles,
            audioTracks = audioTracks,
            subtitlesEnabled = activeSubId != null,
            activeSubtitleId = activeSubId,
            activeAudioId = activeAudioId,
            mediaType = if (rawType == "Audio") "music" else "video",
        )
    }

    // ─── In-App Media Library REST Helpers ───────────────────────────────────────

    fun parseUserId(json: String): String? = runCatching {
        val trimmed = json.trim()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("Id", "")?.trim().orEmpty()
                if (isValidSessionId(id)) return id
            }
            null
        } else {
            val obj = JSONObject(trimmed)
            obj.optString("Id", "").trim().takeIf { isValidSessionId(it) }
                ?: obj.optJSONObject("User")?.optString("Id", "")?.trim()?.takeIf { isValidSessionId(it) }
        }
    }.getOrNull()

    fun posterUrl(endpoint: Endpoint, itemId: String, maxWidth: Int = 320): String? {
        if (!isValidSessionId(itemId)) return null
        return "${endpoint.baseUrl()}/Items/$itemId/Images/Primary?maxWidth=$maxWidth&quality=85"
    }

    fun parseLibraryViews(json: String): List<com.nic.lgpower.devices.media.MediaLibrarySection> = runCatching {
        val items = JSONObject(json).optJSONArray("Items") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibrarySection>(items.length() + 1)
        out.add(
            com.nic.lgpower.devices.media.MediaLibrarySection(
                id = "recent",
                title = "Recent",
                kind = com.nic.lgpower.devices.media.MediaSectionKind.RECENT,
            ),
        )
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val id = o.optString("Id", "").trim()
            val name = o.optString("Name", "").trim()
            if (!isValidSessionId(id) || name.isEmpty()) continue
            val collectionType = o.optString("CollectionType", "").lowercase()
            val kind = when (collectionType) {
                "movies" -> com.nic.lgpower.devices.media.MediaSectionKind.MOVIES
                "tvshows" -> com.nic.lgpower.devices.media.MediaSectionKind.SHOWS
                "music" -> com.nic.lgpower.devices.media.MediaSectionKind.MUSIC
                else -> com.nic.lgpower.devices.media.MediaSectionKind.OTHER
            }
            out.add(com.nic.lgpower.devices.media.MediaLibrarySection(id = id, title = name, kind = kind))
        }
        out
    }.getOrDefault(emptyList())

    fun parseLibraryItems(
        json: String,
        endpoint: Endpoint?,
        authHeader: String?,
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val trimmed = json.trim()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray("Items") ?: return emptyList()
        }
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("Id", "").trim()
            val title = o.optString("Name", "").trim()
            if (!isValidSessionId(id) || title.isEmpty()) continue
            val rawType = o.optString("Type", "")
            val kind = when (rawType) {
                "Movie" -> com.nic.lgpower.devices.media.MediaItemKind.MOVIE
                "Series" -> com.nic.lgpower.devices.media.MediaItemKind.SHOW
                "Season" -> com.nic.lgpower.devices.media.MediaItemKind.SEASON
                "Episode" -> com.nic.lgpower.devices.media.MediaItemKind.EPISODE
                "MusicAlbum" -> com.nic.lgpower.devices.media.MediaItemKind.ALBUM
                "Audio" -> com.nic.lgpower.devices.media.MediaItemKind.TRACK
                else -> com.nic.lgpower.devices.media.MediaItemKind.OTHER
            }
            val year = o.optInt("ProductionYear", 0).takeIf { it > 1800 }
            val ticks = o.optLong("RunTimeTicks", 0L)
            val runtimeMin = if (ticks > 0L) ((ticks / 600_000_000L).toInt()).coerceAtLeast(1) else null
            val rating = o.optDouble("CommunityRating", 0.0)
                .takeIf { it > 0.0 }
                ?.let { String.format(java.util.Locale.US, "%.1f", it) }
            val seriesName = o.optString("SeriesName", "").trim()
            val albumArtist = o.optString("AlbumArtist", "").trim()
            val childCount = o.optInt("ChildCount", 0)
            val subtitle = when (kind) {
                com.nic.lgpower.devices.media.MediaItemKind.EPISODE -> seriesName
                com.nic.lgpower.devices.media.MediaItemKind.SEASON -> buildString {
                    if (seriesName.isNotEmpty()) append(seriesName)
                    if (childCount > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("$childCount ${if (childCount == 1) "ep" else "eps"}")
                    }
                }
                com.nic.lgpower.devices.media.MediaItemKind.SHOW ->
                    if (childCount > 0) "$childCount ${if (childCount == 1) "Season" else "Seasons"}" else ""
                com.nic.lgpower.devices.media.MediaItemKind.ALBUM,
                com.nic.lgpower.devices.media.MediaItemKind.TRACK -> albumArtist
                else -> ""
            }
            val hasPrimaryImg = o.optJSONObject("ImageTags")?.optString("Primary", "")?.isNotBlank() == true
            val seriesId = o.optString("SeriesId", "").trim().takeIf { isValidSessionId(it) }
            val posterId = when {
                hasPrimaryImg -> id
                seriesId != null -> seriesId
                else -> null
            }
            val posterUrl = if (posterId != null && endpoint != null) posterUrl(endpoint, posterId) else null
            val seasonNum = when (kind) {
                com.nic.lgpower.devices.media.MediaItemKind.SEASON -> o.optInt("IndexNumber", -1).takeIf { it >= 0 }
                com.nic.lgpower.devices.media.MediaItemKind.EPISODE -> o.optInt("ParentIndexNumber", -1).takeIf { it >= 0 }
                else -> null
            }
            val episodeNum = if (kind == com.nic.lgpower.devices.media.MediaItemKind.EPISODE) {
                o.optInt("IndexNumber", -1).takeIf { it >= 0 }
            } else null
            out.add(
                com.nic.lgpower.devices.media.MediaLibraryItem(
                    id = id,
                    title = title,
                    subtitle = subtitle,
                    year = year,
                    runtimeMinutes = runtimeMin,
                    rating = rating,
                    overview = o.optString("Overview", "").trim(),
                    kind = kind,
                    posterUrl = posterUrl,
                    playKey = id,
                    parentId = seriesId,
                    seasonNumber = seasonNum,
                    episodeNumber = episodeNum,
                    authHeader = authHeader,
                ),
            )
        }
        out
    }.getOrDefault(emptyList())
}
