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

    data class Endpoint(val host: String, val port: Int = DEFAULT_PORT) {
        fun formatted(): String = if (port == DEFAULT_PORT) host else "$host:$port"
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
    ) {
        val isPlaying: Boolean get() = state.equals("playing", ignoreCase = true)
    }

    /**
     * Parses `"192.168.1.40"`, `"192.168.1.40:32500"`, or `"http://192.168.1.40:32500"`
     * and validates that the host is a private LAN IPv4 address.
     */
    fun parseEndpoint(raw: String?): Endpoint? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val noScheme = trimmed
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
        val colon = noScheme.lastIndexOf(':')
        val host: String
        val port: Int
        if (colon > 0) {
            host = noScheme.substring(0, colon).trim()
            port = noScheme.substring(colon + 1).trim().toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        } else {
            host = noScheme.trim()
            port = DEFAULT_PORT
        }
        if (!LanHostValidator.isPrivateLanHost(host)) return null
        return Endpoint(host, port)
    }

    fun navigationUrl(ep: Endpoint, action: String, commandId: Int = nextCommandId()): String =
        "http://${ep.host}:${ep.port}/player/navigation/$action?commandID=$commandId"

    fun playbackUrl(
        ep: Endpoint,
        action: String,
        extraQuery: String = "",
        commandId: Int = nextCommandId(),
    ): String {
        val suffix = if (extraQuery.isNotBlank()) "&$extraQuery" else ""
        return "http://${ep.host}:${ep.port}/player/playback/$action?commandID=$commandId$suffix"
    }

    fun setVolumeUrl(ep: Endpoint, level: Int, commandId: Int = nextCommandId()): String {
        val clamped = level.coerceIn(0, 100)
        return playbackUrl(ep, "setParameters", "volume=$clamped&type=video", commandId)
    }

    fun timelinePollUrl(ep: Endpoint, commandId: Int = nextCommandId()): String =
        "http://${ep.host}:${ep.port}/player/timeline/poll?wait=0&commandID=$commandId"

    fun resourcesUrl(ep: Endpoint): String =
        "http://${ep.host}:${ep.port}/resources"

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
            TimelineState(
                state = attrs["state"].orEmpty().ifBlank { "stopped" },
                volume = attrs["volume"]?.toIntOrNull()?.coerceIn(0, 100),
                muted = attrs["mute"]?.let { it == "1" || it.equals("true", ignoreCase = true) },
                mediaType = attrs["type"],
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
}
