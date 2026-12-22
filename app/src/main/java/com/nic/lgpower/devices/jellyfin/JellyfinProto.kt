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
        fun baseUrl(): String = "$scheme://$host:$port"
        fun formatted(): String = when {
            scheme == "https" -> "https://$host:$port"
            port == DEFAULT_PORT -> host
            else -> "$host:$port"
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
        val hostPort = withoutScheme.substringBefore('/')
        val colon = hostPort.lastIndexOf(':')
        val host: String
        val port: Int
        if (colon > 0) {
            host = hostPort.substring(0, colon).trim()
            port = hostPort.substring(colon + 1).trim().toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        } else {
            host = hostPort.trim()
            port = if (scheme == "https") 8920 else DEFAULT_PORT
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

    /** Standard Jellyfin `Authorization` header (sanitizes token to prevent header-parameter injection). */
    fun authHeader(token: String = ""): String = buildString {
        append("MediaBrowser Client=\"").append(CLIENT_NAME).append("\", ")
        append("Device=\"").append(DEVICE_NAME).append("\", ")
        append("DeviceId=\"").append(DEVICE_ID).append("\", ")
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

    /** Parses `GET /Sessions` JSON array into controllable remote player sessions. */
    fun parseSessions(json: String): List<RemoteSession> = runCatching {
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
            val nowPlaying = s.optJSONObject("NowPlayingItem")?.optString("Name", "")?.takeIf { it.isNotBlank() }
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
                    nowPlayingTitle = nowPlaying,
                ),
            )
        }
        out.filter { it.supportsRemoteControl }
    }.getOrDefault(emptyList())
}
