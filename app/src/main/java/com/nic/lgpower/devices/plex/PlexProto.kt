package com.nic.lgpower.devices.plex

import com.nic.lgpower.core.network.LanHostValidator
import java.util.concurrent.atomic.AtomicInteger
import java.util.Locale

/**
 * Pure-Kotlin Plex Companion HTTP & GDM (Good Day Mate) discovery protocol helpers.
 *
 * Plex players that enable "Advertise as player" listen on port 32500 (or a GDM-reported port)
 * and respond to UDP GDM `M-SEARCH` queries on `239.0.0.250:32412` / LAN broadcast port 32412.
 */
object PlexProto {

    const val DEFAULT_PORT = 32500
    const val GDM_PLAYER_PORT = 32412
    const val GDM_MULTICAST_ADDR = "239.0.0.250"
    const val GDM_QUERY = "M-SEARCH * HTTP/1.0\r\n\r\n"

    const val CLIENT_IDENTIFIER = "tvpower-android-remote"
    const val CLIENT_NAME = "TV Power"
    const val CLIENT_PRODUCT = "TV Power"
    const val CLIENT_VERSION = "1.0"

    private val commandIdCounter = AtomicInteger(1)

    fun nextCommandId(): Int = commandIdCounter.getAndIncrement()

    private fun formatAuthorityHost(host: String): String =
        if (':' in host && !host.startsWith("[")) "[$host]" else host

    data class Endpoint(
        val host: String,
        val port: Int = DEFAULT_PORT,
        val scheme: String = "http",
    ) {
        fun origin(): String = "$scheme://${formatAuthorityHost(host)}:$port"
        fun formatted(): String {
            val base = if (port == DEFAULT_PORT) host else "${formatAuthorityHost(host)}:$port"
            return if (scheme.equals("https", ignoreCase = true)) "https://$base" else base
        }
    }

    data class GdmPlayer(
        val ip: String,
        val port: Int,
        val name: String,
        val resourceIdentifier: String,
        val product: String,
    ) {
        val address: String get() = Endpoint(ip, port).formatted()
    }

    data class TimelineState(
        val state: String,       // "playing", "paused", "stopped"
        val volume: Int?,        // 0..100
        val muted: Boolean?,
        val mediaType: String?,  // "video", "music", "photo"
        val timeMs: Long? = null,
        val durationMs: Long? = null,
        val key: String? = null,
        val ratingKey: String? = null,
        val title: String? = null,
        val serverAddress: String? = null,
        val serverPort: Int? = null,
        val subtitleStreamId: String? = null,
        val audioStreamId: String? = null,
    ) {
        val isPlaying: Boolean get() = state.equals("playing", ignoreCase = true)
        val isActivePlayback: Boolean get() =
            state.equals("playing", ignoreCase = true) || state.equals("paused", ignoreCase = true)
    }

    private fun parseHostPort(raw: String?, defaultPort: Int): Endpoint? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val scheme = if (trimmed.startsWith("https://", ignoreCase = true)) "https" else "http"
        val noScheme = trimmed
            .replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .trim()
        if (noScheme.isEmpty()) return null
        val host: String
        val port: Int
        if (noScheme.startsWith("[")) {
            val close = noScheme.indexOf(']')
            if (close <= 1) return null
            host = noScheme.substring(1, close).trim()
            val rest = noScheme.substring(close + 1).trim()
            port = when {
                rest.isEmpty() -> defaultPort
                rest.startsWith(":") -> rest.substring(1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                else -> return null
            }
        } else {
            val colon = noScheme.lastIndexOf(':')
            if (colon > 0 && noScheme.indexOf(':') == colon) {
                host = noScheme.substring(0, colon).trim()
                port = noScheme.substring(colon + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            } else {
                host = noScheme
                port = defaultPort
            }
        }
        if (!LanHostValidator.isPrivateLanHost(host)) return null
        return Endpoint(host, port, scheme)
    }

    /**
     * Parses a user-entered Plex player address (`"192.168.1.50"`, `"192.168.1.50:32500"`, `"[fd00::1]:32500"`, etc.)
     * and validates that the host is a private LAN address.
     */
    fun parseEndpoint(raw: String?): Endpoint? = parseHostPort(raw, DEFAULT_PORT)

    fun navigationUrl(ep: Endpoint, action: String, commandId: Int = nextCommandId()): String =
        "${ep.origin()}/player/navigation/$action?commandID=$commandId"

    fun playbackUrl(
        ep: Endpoint,
        action: String,
        extraQuery: String = "",
        commandId: Int = nextCommandId(),
    ): String {
        val suffix = if (extraQuery.isNotBlank()) "&$extraQuery" else ""
        return "${ep.origin()}/player/playback/$action?commandID=$commandId$suffix"
    }

    fun setVolumeUrl(ep: Endpoint, level: Int, commandId: Int = nextCommandId()): String {
        val clamped = level.coerceIn(0, 100)
        return playbackUrl(ep, "setParameters", "volume=$clamped&type=video", commandId)
    }

    fun seekToUrl(
        ep: Endpoint,
        positionMs: Long,
        mediaType: String = "video",
        commandId: Int = nextCommandId(),
    ): String {
        val clamped = positionMs.coerceAtLeast(0L)
        val safeType = if (mediaType.equals("music", ignoreCase = true)) "music" else "video"
        return playbackUrl(ep, "seekTo", "offset=$clamped&type=$safeType", commandId)
    }

    fun setPlaybackParameterUrl(
        ep: Endpoint,
        paramName: String,
        value: Int,
        mediaType: String = "video",
        commandId: Int = nextCommandId(),
    ): String {
        val safeType = if (mediaType.equals("music", ignoreCase = true)) "music" else "video"
        return playbackUrl(ep, "setParameters", "$paramName=$value&type=$safeType", commandId)
    }

    fun setStreamsUrl(
        ep: Endpoint,
        subtitleStreamId: String? = null,
        audioStreamId: String? = null,
        mediaType: String = "video",
        commandId: Int = nextCommandId(),
    ): String {
        val safeType = if (mediaType.equals("music", ignoreCase = true)) "music" else "video"
        val parts = ArrayList<String>(3)
        subtitleStreamId?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }?.let {
            parts.add("subtitleStreamID=$it")
        }
        audioStreamId?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }?.let {
            parts.add("audioStreamID=$it")
        }
        parts.add("type=$safeType")
        return playbackUrl(ep, "setStreams", parts.joinToString("&"), commandId)
    }

    fun serverPartStreamsUrl(
        serverEp: Endpoint,
        partId: String,
        subtitleStreamId: String? = null,
        audioStreamId: String? = null,
    ): String {
        val safePart = partId.filter { it.isDigit() }
        val parts = ArrayList<String>(3)
        subtitleStreamId?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }?.let {
            parts.add("subtitleStreamID=$it")
        }
        audioStreamId?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }?.let {
            parts.add("audioStreamID=$it")
        }
        parts.add("allParts=1")
        return "${serverEp.origin()}/library/parts/$safePart?${parts.joinToString("&")}"
    }

    fun timelinePollUrl(ep: Endpoint, commandId: Int = nextCommandId()): String =
        "${ep.origin()}/player/timeline/poll?wait=0&commandID=$commandId"

    fun resourcesUrl(ep: Endpoint): String =
        "${ep.origin()}/resources"

    /**
     * Parses a Plex GDM UDP player response packet:
     * ```
     * HTTP/1.0 200 OK
     * Name: Living Room Shield
     * Port: 32500
     * Product: Plex for Android (TV)
     * Protocol: plex
     * Resource-Identifier: abc123...
     * ```
     */
    fun parseGdmResponse(packetText: String, senderIp: String): GdmPlayer? {
        if (!LanHostValidator.isPrivateLanHost(senderIp)) return null
        if (!packetText.startsWith("HTTP/1.", ignoreCase = true)) return null
        val headers = LinkedHashMap<String, String>()
        packetText.lineSequence().drop(1).forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim().lowercase(Locale.ROOT)
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty()) headers[k] = v
            }
        }
        val protocol = headers["protocol"].orEmpty()
        val product = headers["product"].orEmpty()
        val hasPlexMarker = protocol.equals("plex", ignoreCase = true) ||
            product.contains("plex", ignoreCase = true) ||
            headers.containsKey("resource-identifier")
        if (!hasPlexMarker) return null

        val port = headers["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
        val name = headers["name"]?.takeIf { it.isNotBlank() } ?: "Plex Player"
        val resId = headers["resource-identifier"].orEmpty()
        return GdmPlayer(
            ip = senderIp,
            port = port,
            name = name,
            resourceIdentifier = resId,
            product = product,
        )
    }

    private val TIMELINE_TAG_RE = Regex("<Timeline\\b([^>]*)/?>", RegexOption.IGNORE_CASE)
    private val ATTR_RE = Regex("""(\w+)\s*=\s*"([^"]*)"""")
    private val PLAYER_TAG_RE = Regex("<Player\\b([^>]*)/?>", RegexOption.IGNORE_CASE)

    /**
     * Parses Plex `/player/timeline/poll` XML response, preferring an active (`playing`/`paused`)
     * timeline entry (or `video` if all are stopped).
     */
    fun parseTimeline(xml: String): TimelineState? {
        if (!xml.contains("<Timeline", ignoreCase = true) && !xml.contains("<MediaContainer", ignoreCase = true)) {
            return null
        }
        val entries = TIMELINE_TAG_RE.findAll(xml).map { m ->
            val attrs = ATTR_RE.findAll(m.groupValues[1]).associate { it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2] }
            val keyVal = attrs["key"]?.takeIf { it.isNotBlank() }
            val ratingKeyVal = attrs["ratingkey"]?.takeIf { it.isNotBlank() }
                ?: keyVal?.substringAfterLast("/")?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
            TimelineState(
                state = attrs["state"].orEmpty().ifBlank { "stopped" },
                volume = attrs["volume"]?.toIntOrNull()?.coerceIn(0, 100),
                muted = attrs["mute"]?.let { it == "1" || it.equals("true", ignoreCase = true) },
                mediaType = attrs["type"],
                timeMs = attrs["time"]?.toLongOrNull()?.coerceAtLeast(0L),
                durationMs = attrs["duration"]?.toLongOrNull()?.coerceAtLeast(0L),
                key = keyVal,
                ratingKey = ratingKeyVal,
                title = attrs["title"]?.takeIf { it.isNotBlank() },
                serverAddress = attrs["address"]?.takeIf { it.isNotBlank() },
                serverPort = attrs["port"]?.toIntOrNull()?.takeIf { it in 1..65535 },
                subtitleStreamId = attrs["subtitlestreamid"]?.takeIf { it.isNotBlank() },
                audioStreamId = attrs["audiostreamid"]?.takeIf { it.isNotBlank() },
            )
        }.toList()
        if (entries.isEmpty()) {
            return TimelineState(state = "stopped", volume = null, muted = null, mediaType = null)
        }
        return entries.firstOrNull { !it.state.equals("stopped", ignoreCase = true) }
            ?: entries.firstOrNull { it.mediaType.equals("video", ignoreCase = true) }
            ?: entries.first()
    }

    /** Parses `<Player title="..." machineIdentifier="..." product="..."/>` from `/resources`. */
    fun parseResourcesNameAndId(xml: String): Pair<String, String>? {
        val m = PLAYER_TAG_RE.find(xml) ?: return null
        val attrs = ATTR_RE.findAll(m.groupValues[1]).associate { it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2] }
        val title = attrs["title"]?.takeIf { it.isNotBlank() } ?: attrs["name"]?.takeIf { it.isNotBlank() } ?: "Plex Player"
        val id = attrs["machineidentifier"].orEmpty()
        return title to id
    }

    // ─── Plex Media Server (PMS, default port 32400) Library Browsing & Casting ───

    const val DEFAULT_SERVER_PORT = 32400
    const val GDM_SERVER_PORT = 32414

    data class GdmServer(
        val ip: String,
        val port: Int,
        val name: String,
        val machineIdentifier: String,
    ) {
        val address: String get() = if (port == DEFAULT_SERVER_PORT) "$ip:$DEFAULT_SERVER_PORT" else "$ip:$port"
    }

    /** Parses a Plex Media Server address (defaults to port 32400) and validates private LAN host. */
    fun parseServerEndpoint(raw: String?): Endpoint? = parseHostPort(raw, DEFAULT_SERVER_PORT)

    fun parseGdmServerResponse(packetText: String, senderIp: String): GdmServer? {
        if (!LanHostValidator.isPrivateLanHost(senderIp)) return null
        if (!packetText.startsWith("HTTP/1.", ignoreCase = true)) return null
        val headers = LinkedHashMap<String, String>()
        packetText.lineSequence().drop(1).forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim().lowercase(Locale.ROOT)
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty()) headers[k] = v
            }
        }
        val contentType = headers["content-type"].orEmpty()
        val resId = headers["resource-identifier"].orEmpty()
        if (!contentType.contains("plex", ignoreCase = true) && resId.isBlank()) return null
        val port = headers["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_SERVER_PORT
        val name = headers["name"]?.takeIf { it.isNotBlank() } ?: "Plex Media Server"
        return GdmServer(ip = senderIp, port = port, name = name, machineIdentifier = resId)
    }

    fun serverIdentityUrl(ep: Endpoint): String = "${ep.origin()}/identity"
    fun serverSectionsUrl(ep: Endpoint): String = "${ep.origin()}/library/sections"
    fun serverRecentlyAddedUrl(ep: Endpoint, limit: Int = 40): String =
        "${ep.origin()}/library/recentlyAdded?X-Plex-Container-Start=0&X-Plex-Container-Size=$limit"
    fun serverSectionItemsUrl(ep: Endpoint, sectionKey: String, limit: Int = 80): String =
        "${ep.origin()}/library/sections/${sectionKey.filter { it.isDigit() }}/all?X-Plex-Container-Start=0&X-Plex-Container-Size=$limit"
    fun serverChildrenUrl(ep: Endpoint, ratingKey: String): String =
        "${ep.origin()}/library/metadata/${ratingKey.filter { it.isDigit() }}/children"
    fun serverMetadataUrl(ep: Endpoint, ratingKey: String): String =
        "${ep.origin()}/library/metadata/${ratingKey.filter { it.isDigit() }}"
    fun serverSearchUrl(ep: Endpoint, query: String, limit: Int = 30): String =
        "${ep.origin()}/hubs/search?query=${java.net.URLEncoder.encode(query.trim(), "UTF-8")}&limit=$limit"

    fun serverThumbUrl(ep: Endpoint, thumbPath: String): String? {
        val p = thumbPath.trim()
        if (p.isEmpty() || !p.startsWith("/")) return null
        val enc = java.net.URLEncoder.encode(p, "UTF-8")
        return "${ep.origin()}/photo/:/transcode?width=300&height=450&minSize=1&upscale=1&url=$enc"
    }

    fun serverDelegationTokenUrl(ep: Endpoint): String =
        "${ep.origin()}/security/token?type=delegation&scope=all"

    fun parseDelegationToken(body: String): String? = runCatching {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) {
            org.json.JSONObject(trimmed)
                .optJSONObject("MediaContainer")
                ?.optString("token", "")
                ?.takeIf { it.isNotBlank() }
        } else {
            val m = Regex("""token\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(trimmed)
            m?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    fun playMediaUrl(
        playerEp: Endpoint,
        serverEp: Endpoint,
        serverMachineId: String,
        ratingKey: String,
        mediaType: String = "video",
        token: String = "",
        commandId: Int = nextCommandId(),
    ): String {
        val safeKey = ratingKey.filter { it.isDigit() }
        val keyPath = java.net.URLEncoder.encode("/library/metadata/$safeKey", "UTF-8")
        val safeMachine = java.net.URLEncoder.encode(serverMachineId.trim(), "UTF-8")
        val safeHost = java.net.URLEncoder.encode(serverEp.host.trim(), "UTF-8")
        val safeToken = token.trim().filter { it.code in 0x21..0x7E }
        // Callers pass a short-lived PMS delegation token (from /security/token?type=delegation)
        // because the Plex player requires `&token=` to fetch media metadata from authenticated PMS.
        val tokenParam = if (safeToken.isNotEmpty()) {
            "&token=${java.net.URLEncoder.encode(safeToken, "UTF-8")}"
        } else {
            ""
        }
        return "${playerEp.origin()}/player/playback/playMedia" +
            "?key=$keyPath" +
            "&containerKey=$keyPath" +
            "&machineIdentifier=$safeMachine" +
            "&address=$safeHost" +
            "&port=${serverEp.port}" +
            "&protocol=${serverEp.scheme}" +
            "&offset=0" +
            "&type=$mediaType" +
            tokenParam +
            "&commandID=$commandId"
    }

    fun parseServerMachineId(body: String): String? = runCatching {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) {
            org.json.JSONObject(trimmed)
                .optJSONObject("MediaContainer")
                ?.optString("machineIdentifier", "")
                ?.takeIf { it.isNotBlank() }
        } else {
            val m = Regex("""machineIdentifier\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(trimmed)
            m?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    fun parseLibrarySections(json: String): List<com.nic.lgpower.devices.media.MediaLibrarySection> = runCatching {
        val mc = org.json.JSONObject(json).optJSONObject("MediaContainer") ?: return emptyList()
        val dirs = mc.optJSONArray("Directory") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibrarySection>(dirs.length() + 1)
        out.add(
            com.nic.lgpower.devices.media.MediaLibrarySection(
                id = "recent",
                title = "Recent",
                kind = com.nic.lgpower.devices.media.MediaSectionKind.RECENT,
            ),
        )
        for (i in 0 until dirs.length()) {
            val d = dirs.optJSONObject(i) ?: continue
            val key = d.optString("key", "").trim()
            val title = d.optString("title", "").trim()
            if (key.isEmpty() || title.isEmpty()) continue
            val type = d.optString("type", "").lowercase(Locale.ROOT)
            val kind = when (type) {
                "movie" -> com.nic.lgpower.devices.media.MediaSectionKind.MOVIES
                "show" -> com.nic.lgpower.devices.media.MediaSectionKind.SHOWS
                "artist" -> com.nic.lgpower.devices.media.MediaSectionKind.MUSIC
                else -> com.nic.lgpower.devices.media.MediaSectionKind.OTHER
            }
            out.add(com.nic.lgpower.devices.media.MediaLibrarySection(id = key, title = title, kind = kind))
        }
        out
    }.getOrDefault(emptyList())

    private fun parseMetadataObject(
        o: org.json.JSONObject,
        serverEp: Endpoint?,
        token: String,
    ): com.nic.lgpower.devices.media.MediaLibraryItem? {
        val ratingKey = o.optString("ratingKey", "").trim()
        val title = o.optString("title", "").trim()
        if (ratingKey.isEmpty() || title.isEmpty()) return null
        val rawType = o.optString("type", "").lowercase(Locale.ROOT)
        val kind = when (rawType) {
            "movie" -> com.nic.lgpower.devices.media.MediaItemKind.MOVIE
            "show" -> com.nic.lgpower.devices.media.MediaItemKind.SHOW
            "season" -> com.nic.lgpower.devices.media.MediaItemKind.SEASON
            "episode" -> com.nic.lgpower.devices.media.MediaItemKind.EPISODE
            "album" -> com.nic.lgpower.devices.media.MediaItemKind.ALBUM
            "track" -> com.nic.lgpower.devices.media.MediaItemKind.TRACK
            else -> return null
        }
        val year = o.optInt("year", 0).takeIf { it > 1800 }
        val durationMs = o.optLong("duration", 0L)
        val runtimeMin = if (durationMs > 0L) ((durationMs / 60_000L).toInt()).coerceAtLeast(1) else null
        val rating = o.optDouble("audienceRating", o.optDouble("rating", 0.0))
            .takeIf { it > 0.0 }
            ?.let { String.format(Locale.US, "%.1f", it) }
        val grandparent = o.optString("grandparentTitle", "").trim()
        val parentTitle = o.optString("parentTitle", "").trim()
        val childCount = o.optInt("childCount", 0)
        val leafCount = o.optInt("leafCount", 0)
        val subtitle = when (kind) {
            com.nic.lgpower.devices.media.MediaItemKind.EPISODE -> grandparent.ifEmpty { parentTitle }
            com.nic.lgpower.devices.media.MediaItemKind.SEASON -> buildString {
                if (parentTitle.isNotEmpty()) append(parentTitle)
                if (leafCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("$leafCount ${if (leafCount == 1) "ep" else "eps"}")
                }
            }
            com.nic.lgpower.devices.media.MediaItemKind.SHOW ->
                if (childCount > 0) "$childCount ${if (childCount == 1) "Season" else "Seasons"}" else ""
            com.nic.lgpower.devices.media.MediaItemKind.ALBUM -> parentTitle
            com.nic.lgpower.devices.media.MediaItemKind.TRACK -> grandparent.ifEmpty { parentTitle }
            else -> ""
        }
        val thumbPath = listOf(
            o.optString("thumb", ""),
            o.optString("parentThumb", ""),
            o.optString("grandparentThumb", ""),
        ).firstOrNull { it.startsWith("/") }.orEmpty()
        val posterUrl = if (serverEp != null && thumbPath.isNotEmpty()) serverThumbUrl(serverEp, thumbPath) else null
        val seasonNum = when (kind) {
            com.nic.lgpower.devices.media.MediaItemKind.SEASON -> o.optInt("index", -1).takeIf { it >= 0 }
            com.nic.lgpower.devices.media.MediaItemKind.EPISODE -> o.optInt("parentIndex", -1).takeIf { it >= 0 }
            else -> null
        }
        val epNum = if (kind == com.nic.lgpower.devices.media.MediaItemKind.EPISODE) {
            o.optInt("index", -1).takeIf { it >= 0 }
        } else null
        return com.nic.lgpower.devices.media.MediaLibraryItem(
            id = ratingKey,
            title = title,
            subtitle = subtitle,
            year = year,
            runtimeMinutes = runtimeMin,
            rating = rating,
            overview = o.optString("summary", "").trim(),
            kind = kind,
            posterUrl = posterUrl,
            playKey = ratingKey,
            parentId = o.optString("parentRatingKey", "").takeIf { it.isNotBlank() },
            seasonNumber = seasonNum,
            episodeNumber = epNum,
            plexToken = token.takeIf { it.isNotBlank() },
        )
    }

    fun parseMetadataItems(
        json: String,
        serverEp: Endpoint?,
        token: String = "",
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val mc = org.json.JSONObject(json).optJSONObject("MediaContainer") ?: return emptyList()
        val arr = mc.optJSONArray("Metadata") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseMetadataObject(o, serverEp, token)?.let { out.add(it) }
        }
        out
    }.getOrDefault(emptyList())

    fun parseSearchHubItems(
        json: String,
        serverEp: Endpoint?,
        token: String = "",
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val mc = org.json.JSONObject(json).optJSONObject("MediaContainer") ?: return emptyList()
        val hubs = mc.optJSONArray("Hub") ?: return parseMetadataItems(json, serverEp, token)
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>()
        for (i in 0 until hubs.length()) {
            val hub = hubs.optJSONObject(i) ?: continue
            val arr = hub.optJSONArray("Metadata") ?: continue
            for (j in 0 until arr.length()) {
                val o = arr.optJSONObject(j) ?: continue
                parseMetadataObject(o, serverEp, token)?.let { out.add(it) }
            }
        }
        out
    }.getOrDefault(emptyList())

    /**
     * Parses subtitle (`streamType == 3`) and audio (`streamType == 2`) streams from a PMS
     * `GET /library/metadata/{ratingKey}` JSON response, merging active stream IDs reported on the
     * player's `/player/timeline/poll` when available.
     */
    fun parseMediaTracks(
        json: String,
        timeline: TimelineState? = null,
        serverAddress: String? = null,
    ): com.nic.lgpower.devices.media.MediaTracksResult? = runCatching {
        val mc = org.json.JSONObject(json).optJSONObject("MediaContainer") ?: return null
        val meta = mc.optJSONArray("Metadata")?.optJSONObject(0) ?: return null
        val title = meta.optString("title", "").trim().ifBlank { timeline?.title.orEmpty() }
        val part = meta.optJSONArray("Media")?.optJSONObject(0)?.optJSONArray("Part")?.optJSONObject(0)
        val partId = part?.optString("id", "")?.takeIf { it.isNotBlank() }
        val streams = part?.optJSONArray("Stream")

        val timelineSubId = timeline?.subtitleStreamId?.trim()?.takeIf { it.isNotEmpty() }
        val timelineAudioId = timeline?.audioStreamId?.trim()?.takeIf { it.isNotEmpty() }

        var resolvedSubId: String? = when {
            timelineSubId == "0" -> null
            timelineSubId != null -> timelineSubId
            else -> null
        }
        var resolvedAudioId: String? = timelineAudioId

        val subtitles = ArrayList<com.nic.lgpower.devices.media.MediaTrack>()
        val audioTracks = ArrayList<com.nic.lgpower.devices.media.MediaTrack>()

        if (streams != null) {
            // If timeline didn't include stream IDs, fall back to PMS `selected: true` markers
            if (timelineSubId == null) {
                for (i in 0 until streams.length()) {
                    val st = streams.optJSONObject(i) ?: continue
                    if (st.optInt("streamType", 0) == 3 && st.optBoolean("selected", false)) {
                        resolvedSubId = st.optString("id", "").takeIf { it.isNotBlank() }
                        break
                    }
                }
            }
            if (timelineAudioId == null) {
                for (i in 0 until streams.length()) {
                    val st = streams.optJSONObject(i) ?: continue
                    if (st.optInt("streamType", 0) == 2 && st.optBoolean("selected", false)) {
                        resolvedAudioId = st.optString("id", "").takeIf { it.isNotBlank() }
                        break
                    }
                }
            }

            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i) ?: continue
                val streamType = st.optInt("streamType", 0)
                val id = st.optString("id", "").trim()
                if (id.isEmpty()) continue
                val langRaw = st.optString("language", "").trim()
                    .ifEmpty { st.optString("languageCode", "").trim() }
                val lang = com.nic.lgpower.devices.media.MediaTrackFormat.languageName(langRaw)
                val displayTitle = st.optString("extendedDisplayTitle", "").trim()
                    .ifEmpty { st.optString("displayTitle", "").trim() }
                val rawTitle = st.optString("title", "").trim()
                val codec = st.optString("codec", "").trim().uppercase(Locale.ROOT)
                val isDefault = st.optBoolean("default", false)
                val isForced = st.optBoolean("forced", false)
                val isImpaired = st.optBoolean("hearingImpaired", false)

                when (streamType) {
                    3 -> {
                        val label = when {
                            lang.isNotEmpty() -> lang
                            displayTitle.isNotEmpty() -> displayTitle
                            rawTitle.isNotEmpty() -> rawTitle
                            else -> "Track ${subtitles.size + 1}"
                        }
                        val detailParts = ArrayList<String>(3)
                        if (rawTitle.isNotEmpty() && !rawTitle.equals(label, ignoreCase = true)) {
                            detailParts.add(rawTitle)
                        } else if (displayTitle.isNotEmpty() && !displayTitle.equals(label, ignoreCase = true)) {
                            detailParts.add(displayTitle)
                        }
                        if (codec.isNotEmpty() && detailParts.none { it.contains(codec, ignoreCase = true) }) {
                            detailParts.add(codec)
                        }
                        subtitles.add(
                            com.nic.lgpower.devices.media.MediaTrack(
                                id = id,
                                kind = com.nic.lgpower.devices.media.MediaTrackKind.SUBTITLE,
                                title = label,
                                detail = detailParts.joinToString(" · "),
                                language = lang.ifEmpty { langRaw },
                                isDefault = isDefault,
                                isForced = isForced,
                                isHearingImpaired = isImpaired,
                                isActive = resolvedSubId == id,
                            ),
                        )
                    }
                    2 -> {
                        val ch = st.optString("audioChannelLayout", "").trim().substringBefore("(").ifEmpty {
                            com.nic.lgpower.devices.media.MediaTrackFormat.channelLayout(st.optInt("channels", 0))
                        }
                        val label = when {
                            lang.isNotEmpty() -> lang
                            displayTitle.isNotEmpty() -> displayTitle
                            rawTitle.isNotEmpty() -> rawTitle
                            else -> "Audio ${audioTracks.size + 1}"
                        }
                        val detailParts = ArrayList<String>(3)
                        if (displayTitle.isNotEmpty() && !displayTitle.equals(label, ignoreCase = true)) {
                            detailParts.add(displayTitle)
                        } else {
                            if (rawTitle.isNotEmpty() && !rawTitle.equals(label, ignoreCase = true)) detailParts.add(rawTitle)
                            if (codec.isNotEmpty()) detailParts.add(codec)
                            if (ch.isNotEmpty()) detailParts.add(ch)
                        }
                        audioTracks.add(
                            com.nic.lgpower.devices.media.MediaTrack(
                                id = id,
                                kind = com.nic.lgpower.devices.media.MediaTrackKind.AUDIO,
                                title = label,
                                detail = detailParts.joinToString(" · "),
                                language = lang.ifEmpty { langRaw },
                                isDefault = isDefault,
                                isHearingImpaired = isImpaired,
                                isActive = resolvedAudioId == id,
                            ),
                        )
                    }
                }
            }
        }

        com.nic.lgpower.devices.media.MediaTracksResult(
            mediaTitle = title,
            subtitles = subtitles,
            audioTracks = audioTracks,
            subtitlesEnabled = resolvedSubId != null,
            activeSubtitleId = resolvedSubId,
            activeAudioId = resolvedAudioId,
            mediaType = timeline?.mediaType ?: "video",
            plexPartId = partId,
            plexServerAddress = serverAddress,
        )
    }.getOrNull()
}
