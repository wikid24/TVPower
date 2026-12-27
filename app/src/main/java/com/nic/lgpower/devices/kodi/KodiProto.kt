package com.nic.lgpower.devices.kodi

import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.network.LanHostValidator
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin Kodi JSON-RPC 2.0 protocol helpers (HTTP `/jsonrpc`, default port 8080,
 * optional HTTP Basic Authentication).
 *
 * Zero Android dependencies — 100% JVM unit-testable.
 */
internal object KodiProto {

    const val DEFAULT_PORT = 8080

    data class Endpoint(val host: String, val port: Int)

    /**
     * Parses `"host"`, `"host:port"`, `"[ipv6]"`, `"[ipv6]:port"`, or bare `"ipv6"` into a
     * validated private-LAN [Endpoint], or returns null when invalid or outside private LAN space.
     */
    fun parseEndpoint(raw: String): Endpoint? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val host: String
        val port: Int
        if (trimmed.startsWith("[")) {
            val close = trimmed.indexOf(']')
            if (close <= 1) return null
            host = trimmed.substring(1, close).trim()
            val rest = trimmed.substring(close + 1).trim()
            port = when {
                rest.isEmpty() -> DEFAULT_PORT
                rest.startsWith(":") -> rest.substring(1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                else -> return null
            }
        } else {
            val colon = trimmed.lastIndexOf(':')
            if (colon > 0 && trimmed.indexOf(':') == colon) {
                host = trimmed.substring(0, colon).trim()
                port = trimmed.substring(colon + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            } else {
                host = trimmed
                port = DEFAULT_PORT
            }
        }
        if (!LanHostValidator.isPrivateLanHost(host)) return null
        return Endpoint(host = host, port = port)
    }

    private fun formatAuthorityHost(host: String): String =
        if (':' in host && !host.startsWith("[")) "[$host]" else host

    fun originUrl(endpoint: Endpoint): String = "http://${formatAuthorityHost(endpoint.host)}:${endpoint.port}"

    fun jsonRpcUrl(endpoint: Endpoint): String = "${originUrl(endpoint)}/jsonrpc"

    /** Builds Kodi's `/image/<encoded>` LAN URL for an add-on `thumbnail` (`image://...`) URI. */
    fun imageUrl(endpoint: Endpoint, thumbnail: String): String? {
        val trimmed = thumbnail.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            val host = runCatching { java.net.URI(trimmed).host }.getOrNull() ?: return null
            return if (LanHostValidator.isPrivateLanHost(host)) trimmed else null
        }
        val encoded = java.net.URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "${originUrl(endpoint)}/image/$encoded"
    }

    /** Formats optional `"user:password"` credentials as an HTTP `Basic ...` Authorization header. */
    fun basicAuthHeader(credentials: String): String? {
        if (credentials.isBlank()) return null
        val normalized = if (':' in credentials) credentials else "$credentials:"
        val encoded = Base64.getEncoder().encodeToString(normalized.toByteArray(StandardCharsets.UTF_8))
        return "Basic $encoded"
    }

    private fun rpcObject(id: Int, method: String, params: JSONObject? = null): JSONObject {
        val obj = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
        if (params != null) obj.put("params", params)
        return obj
    }

    private fun rpc(method: String, params: JSONObject? = null): String =
        rpcObject(1, method, params).toString()

    private fun batchRpc(vararg requests: JSONObject): String {
        val arr = JSONArray()
        for (req in requests) arr.put(req)
        return arr.toString()
    }

    /**
     * Parses a JSON-RPC 2.0 batch response array into a map keyed by integer `id`,
     * or returns null if [json] is not a valid JSON array.
     */
    fun parseBatchById(json: String): Map<Int, JSONObject>? = runCatching {
        val trimmed = json.trim()
        if (!trimmed.startsWith("[")) return null
        val arr = JSONArray(trimmed)
        val out = LinkedHashMap<Int, JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optInt("id", -1)
            if (id >= 0) out[id] = obj
        }
        out
    }.getOrNull()

    data class PollStatusBatch(
        val audio: AudioState?,
        val activePlayerId: Int?,
    )

    /**
     * Single JSON-RPC 2.0 batch combining `Application.GetProperties` (volume/muted) and
     * `Player.GetActivePlayers` into one HTTP POST (eliminating separate ping + audio + player polls).
     */
    fun pollStatusBatchJson(): String = batchRpc(
        rpcObject(1, "Application.GetProperties", JSONObject().put("properties", JSONArray().put("volume").put("muted"))),
        rpcObject(2, "Player.GetActivePlayers"),
    )

    fun parsePollStatusBatch(json: String): PollStatusBatch? {
        val byId = parseBatchById(json) ?: return null
        val audioObj = byId[1]
        val playersObj = byId[2]
        val audioOk = audioObj != null && !audioObj.has("error")
        val playersOk = playersObj != null && !playersObj.has("error")
        if (!audioOk && !playersOk) return null
        val audio = if (audioOk) parseAudioState(audioObj.toString()) else null
        val pid = if (playersOk) parseActivePlayerId(playersObj.toString()) else null
        return PollStatusBatch(audio = audio, activePlayerId = pid)
    }

    const val WINDOW_FULLSCREEN_VIDEO = 12005
    const val WINDOW_VISUALISATION = 12006

    fun pingJson(): String = rpc("JSONRPC.Ping")

    fun inputJson(action: String): String = rpc("Input.$action")

    /**
     * Builds a Kodi 19+ `Input.ButtonEvent` request that routes a key press through Kodi's
     * keymap engine (e.g. `button = "return"`, `keymap = "KB"` opens the playback OSD during
     * fullscreen video and performs `Select` in menus/OSD/dialogs — matching Android TV OK).
     */
    fun buttonEventJson(button: String, keymap: String = "KB", holdTimeMs: Int = 0): String {
        val params = JSONObject()
            .put("button", button)
            .put("keymap", keymap)
        if (holdTimeMs > 0) params.put("holdtime", holdTimeMs)
        return rpc("Input.ButtonEvent", params)
    }

    fun getCurrentWindowJson(): String = rpc(
        "GUI.GetProperties",
        JSONObject().put("properties", JSONArray().put("currentwindow").put("currentcontrol")),
    )

    data class CurrentWindowState(val windowId: Int, val controlLabel: String)

    fun parseCurrentWindowState(json: String): CurrentWindowState? = runCatching {
        val obj = JSONObject(json)
        if (obj.has("error")) return null
        val result = obj.optJSONObject("result") ?: return null
        val win = result.optJSONObject("currentwindow") ?: return null
        val id = win.optInt("id", -1)
        if (id < 0) return null
        val controlLabel = result.optJSONObject("currentcontrol")?.optString("label", "")?.trim().orEmpty()
        CurrentWindowState(windowId = id, controlLabel = controlLabel)
    }.getOrNull()

    /**
     * Returns true when Kodi is in fullscreen video/music playback with no OSD or dialog control
     * currently focused — the exact state where legacy `Input.Select` is a no-op and `Input.ShowOSD`
     * should be sent instead.
     */
    fun shouldShowOsdForOk(state: CurrentWindowState?): Boolean =
        state != null &&
            (state.windowId == WINDOW_FULLSCREEN_VIDEO || state.windowId == WINDOW_VISUALISATION) &&
            state.controlLabel.isEmpty()

    fun sendTextJson(text: String, done: Boolean = true): String =
        rpc("Input.SendText", JSONObject().put("text", text).put("done", done))

    fun getVolumeMutedJson(): String =
        rpc("Application.GetProperties", JSONObject().put("properties", JSONArray().put("volume").put("muted")))

    fun setVolumeJson(level: Int): String =
        rpc("Application.SetVolume", JSONObject().put("volume", level.coerceIn(0, 100)))

    fun stepVolumeJson(up: Boolean): String =
        rpc("Application.SetVolume", JSONObject().put("volume", if (up) "increment" else "decrement"))

    fun toggleMuteJson(): String =
        rpc("Application.SetMute", JSONObject().put("mute", "toggle"))

    fun getActivePlayersJson(): String = rpc("Player.GetActivePlayers")

    fun playerPlayPauseJson(playerId: Int): String =
        rpc("Player.PlayPause", JSONObject().put("playerid", playerId))

    fun playerStopJson(playerId: Int): String =
        rpc("Player.Stop", JSONObject().put("playerid", playerId))

    fun executeActionJson(action: String): String =
        rpc("Input.ExecuteAction", JSONObject().put("action", action))

    /**
     * Builds either a single `Input.ExecuteAction` RPC or a JSON-RPC 2.0 batch array repeating
     * [action] [repeatCount] times in one HTTP round-trip (used for ±1 s subtitle/audio sync).
     */
    fun executeActionBatchJson(action: String, repeatCount: Int): String {
        val count = repeatCount.coerceIn(1, 50)
        if (count == 1) return executeActionJson(action)
        val batch = JSONArray()
        for (i in 1..count) {
            batch.put(
                JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", i)
                    .put("method", "Input.ExecuteAction")
                    .put("params", JSONObject().put("action", action)),
            )
        }
        return batch.toString()
    }

    fun playerSeekStepJson(playerId: Int, forward: Boolean): String =
        rpc(
            "Player.Seek",
            JSONObject()
                .put("playerid", playerId)
                .put("value", JSONObject().put("step", if (forward) "smallforward" else "smallbackward")),
        )

    fun playerGoToJson(playerId: Int, next: Boolean): String =
        rpc(
            "Player.GoTo",
            JSONObject()
                .put("playerid", playerId)
                .put("to", if (next) "next" else "previous"),
        )

    fun getAddonsJson(type: String = "xbmc.addon.video"): String =
        rpc(
            "Addons.GetAddons",
            JSONObject()
                .put("type", type)
                .put("enabled", true)
                .put("properties", JSONArray().put("name").put("thumbnail")),
        )

    fun addonsBatchJson(types: List<String>): String {
        val reqs = types.mapIndexed { idx, type ->
            rpcObject(
                idx + 1,
                "Addons.GetAddons",
                JSONObject()
                    .put("type", type)
                    .put("enabled", true)
                    .put("properties", JSONArray().put("name").put("thumbnail")),
            )
        }
        return batchRpc(*reqs.toTypedArray())
    }

    fun executeAddonJson(addonId: String): String =
        rpc("Addons.ExecuteAddon", JSONObject().put("addonid", addonId))

    // ─── In-App Media Library JSON-RPC Helpers ───────────────────────────────────

    fun recentLibraryBatchJson(limit: Int = 20): String = batchRpc(
        rpcObject(
            1,
            "VideoLibrary.GetRecentlyAddedMovies",
            JSONObject()
                .put("properties", JSONArray().put("title").put("year").put("runtime").put("rating").put("plot").put("art").put("thumbnail"))
                .put("limits", JSONObject().put("start", 0).put("end", limit)),
        ),
        rpcObject(
            2,
            "VideoLibrary.GetRecentlyAddedEpisodes",
            JSONObject()
                .put("properties", JSONArray().put("title").put("showtitle").put("season").put("episode").put("runtime").put("rating").put("plot").put("art").put("thumbnail"))
                .put("limits", JSONObject().put("start", 0).put("end", limit)),
        ),
    )

    fun getRecentlyAddedMoviesJson(limit: Int = 30): String = rpc(
        "VideoLibrary.GetRecentlyAddedMovies",
        JSONObject()
            .put("properties", JSONArray().put("title").put("year").put("runtime").put("rating").put("plot").put("art").put("thumbnail"))
            .put("limits", JSONObject().put("start", 0).put("end", limit)),
    )

    fun getRecentlyAddedEpisodesJson(limit: Int = 25): String = rpc(
        "VideoLibrary.GetRecentlyAddedEpisodes",
        JSONObject()
            .put("properties", JSONArray().put("title").put("showtitle").put("season").put("episode").put("runtime").put("rating").put("plot").put("art").put("thumbnail"))
            .put("limits", JSONObject().put("start", 0).put("end", limit)),
    )

    fun getMoviesJson(search: String? = null, limit: Int = 80): String {
        val params = JSONObject()
            .put("properties", JSONArray().put("title").put("year").put("runtime").put("rating").put("plot").put("art").put("thumbnail"))
            .put("sort", JSONObject().put("method", "sorttitle").put("order", "ascending"))
            .put("limits", JSONObject().put("start", 0).put("end", limit))
        if (!search.isNullOrBlank()) {
            params.put("filter", JSONObject().put("operator", "contains").put("field", "title").put("value", search.trim()))
        }
        return rpc("VideoLibrary.GetMovies", params)
    }

    fun getTvShowsJson(search: String? = null, limit: Int = 80): String {
        val params = JSONObject()
            .put("properties", JSONArray().put("title").put("year").put("rating").put("plot").put("season").put("art").put("thumbnail"))
            .put("sort", JSONObject().put("method", "sorttitle").put("order", "ascending"))
            .put("limits", JSONObject().put("start", 0).put("end", limit))
        if (!search.isNullOrBlank()) {
            params.put("filter", JSONObject().put("operator", "contains").put("field", "title").put("value", search.trim()))
        }
        return rpc("VideoLibrary.GetTVShows", params)
    }

    fun getSeasonsJson(tvShowId: Int): String = rpc(
        "VideoLibrary.GetSeasons",
        JSONObject()
            .put("tvshowid", tvShowId)
            .put("properties", JSONArray().put("season").put("showtitle").put("episode").put("art").put("thumbnail"))
            .put("sort", JSONObject().put("method", "season").put("order", "ascending")),
    )

    fun getEpisodesJson(tvShowId: Int, season: Int): String = rpc(
        "VideoLibrary.GetEpisodes",
        JSONObject()
            .put("tvshowid", tvShowId)
            .put("season", season)
            .put("properties", JSONArray().put("title").put("showtitle").put("season").put("episode").put("runtime").put("rating").put("plot").put("art").put("thumbnail"))
            .put("sort", JSONObject().put("method", "episode").put("order", "ascending")),
    )

    fun getAlbumsJson(search: String? = null, limit: Int = 80): String {
        val params = JSONObject()
            .put("properties", JSONArray().put("title").put("displayartist").put("year").put("thumbnail"))
            .put("sort", JSONObject().put("method", "title").put("order", "ascending"))
            .put("limits", JSONObject().put("start", 0).put("end", limit))
        if (!search.isNullOrBlank()) {
            params.put("filter", JSONObject().put("operator", "contains").put("field", "album").put("value", search.trim()))
        }
        return rpc("AudioLibrary.GetAlbums", params)
    }

    fun playerOpenMovieJson(movieId: Int): String =
        rpc("Player.Open", JSONObject().put("item", JSONObject().put("movieid", movieId)))

    fun playerOpenEpisodeJson(episodeId: Int): String =
        rpc("Player.Open", JSONObject().put("item", JSONObject().put("episodeid", episodeId)))

    fun playerOpenAlbumJson(albumId: Int): String =
        rpc("Player.Open", JSONObject().put("item", JSONObject().put("albumid", albumId)))

    // ─── Kodi Now Playing & Exact Time Seeking ───────────────────────────────────

    private fun playerPropertiesParams(playerId: Int): JSONObject =
        JSONObject()
            .put("playerid", playerId)
            .put("properties", JSONArray().put("time").put("totaltime").put("speed").put("canseek"))

    private fun playerItemParams(playerId: Int): JSONObject =
        JSONObject()
            .put("playerid", playerId)
            .put(
                "properties",
                JSONArray()
                    .put("title")
                    .put("showtitle")
                    .put("season")
                    .put("episode")
                    .put("artist")
                    .put("album")
                    .put("plot")
                    .put("year")
                    .put("rating")
                    .put("runtime")
                    .put("genre")
                    .put("art")
                    .put("thumbnail"),
            )

    fun getPlayerPropertiesJson(playerId: Int): String =
        rpc("Player.GetProperties", playerPropertiesParams(playerId))

    fun getPlayerItemJson(playerId: Int): String =
        rpc("Player.GetItem", playerItemParams(playerId))

    /** Single JSON-RPC 2.0 batch fetching both playback timing properties and item metadata. */
    fun nowPlayingBatchJson(playerId: Int): String = batchRpc(
        rpcObject(1, "Player.GetProperties", playerPropertiesParams(playerId)),
        rpcObject(2, "Player.GetItem", playerItemParams(playerId)),
    )

    fun parseNowPlayingBatch(
        json: String,
        playerId: Int,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): com.nic.lgpower.devices.media.MediaNowPlaying? {
        val byId = parseBatchById(json) ?: return null
        val propsObj = byId[1] ?: return null
        val itemObj = byId[2]
        return parseNowPlaying(
            propsJson = propsObj.toString(),
            itemJson = itemObj?.toString(),
            playerId = playerId,
            endpoint = endpoint,
            authHeader = authHeader,
        )
    }

    fun playerSeekTimeJson(playerId: Int, positionMs: Long): String {
        val clamped = positionMs.coerceAtLeast(0L)
        val hours = (clamped / 3_600_000L).toInt()
        val mins = ((clamped % 3_600_000L) / 60_000L).toInt()
        val secs = ((clamped % 60_000L) / 1_000L).toInt()
        val ms = (clamped % 1_000L).toInt()
        return rpc(
            "Player.Seek",
            JSONObject()
                .put("playerid", playerId)
                .put(
                    "value",
                    JSONObject().put(
                        "time",
                        JSONObject()
                            .put("hours", hours)
                            .put("minutes", mins)
                            .put("seconds", secs)
                            .put("milliseconds", ms),
                    ),
                ),
        )
    }

    private fun parseKodiTimeMs(obj: JSONObject?): Long {
        obj ?: return 0L
        val h = obj.optInt("hours", 0).coerceAtLeast(0).toLong()
        val m = obj.optInt("minutes", 0).coerceAtLeast(0).toLong()
        val s = obj.optInt("seconds", 0).coerceAtLeast(0).toLong()
        val ms = obj.optInt("milliseconds", 0).coerceAtLeast(0).toLong()
        return (((h * 60L + m) * 60L + s) * 1000L) + ms
    }

    fun parseNowPlaying(
        propsJson: String,
        itemJson: String?,
        playerId: Int,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): com.nic.lgpower.devices.media.MediaNowPlaying? = runCatching {
        val propsRoot = JSONObject(propsJson)
        if (propsRoot.has("error")) return null
        val props = propsRoot.optJSONObject("result") ?: return null
        val posMs = parseKodiTimeMs(props.optJSONObject("time"))
        val durMs = parseKodiTimeMs(props.optJSONObject("totaltime"))
        val speed = props.optInt("speed", 0)
        val canSeek = props.optBoolean("canseek", true) && durMs > 0L

        val item = itemJson?.let {
            runCatching { JSONObject(it).optJSONObject("result")?.optJSONObject("item") }.getOrNull()
        }
        val title = item?.optString("title")?.takeIf { it.isNotBlank() }
            ?: item?.optString("label")?.takeIf { it.isNotBlank() }
            ?: "Kodi"
        val showTitle = item?.optString("showtitle", "")?.trim().orEmpty()
        val season = item?.optInt("season", -1) ?: -1
        val episode = item?.optInt("episode", -1) ?: -1
        val artistArr = item?.optJSONArray("artist")
        val firstArtist = if (artistArr != null && artistArr.length() > 0) artistArr.optString(0, "").trim() else ""
        val album = item?.optString("album", "")?.trim().orEmpty()
        val subtitle = when {
            showTitle.isNotEmpty() && season >= 0 && episode >= 0 ->
                String.format(java.util.Locale.US, "%s · S%02dE%02d", showTitle, season, episode)
            showTitle.isNotEmpty() -> showTitle
            firstArtist.isNotEmpty() && album.isNotEmpty() -> "$firstArtist · $album"
            firstArtist.isNotEmpty() -> firstArtist
            album.isNotEmpty() -> album
            else -> ""
        }
        val posterUrl = item?.let { extractPosterUrl(it, endpoint) }
        val overview = item?.optString("plot", "")?.trim().orEmpty()
        val year = item?.optInt("year", 0)?.takeIf { it > 1800 }
        val runtimeSec = item?.optInt("runtime", 0) ?: 0
        val runtimeMin = when {
            runtimeSec > 0 -> (runtimeSec / 60).coerceAtLeast(1)
            durMs > 0L -> (durMs / 60_000L).toInt().coerceAtLeast(1)
            else -> null
        }
        val rating = item?.optDouble("rating", 0.0)
            ?.takeIf { it > 0.0 && it <= 10.0 }
            ?.let { String.format(java.util.Locale.US, "%.1f", it) }
        val genres = buildString {
            val gArr = item?.optJSONArray("genre")
            if (gArr != null) {
                for (i in 0 until minOf(gArr.length(), 3)) {
                    val g = gArr.optString(i, "").trim()
                    if (g.isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append(g)
                    }
                }
            }
        }
        com.nic.lgpower.devices.media.MediaNowPlaying(
            title = title,
            subtitle = subtitle,
            playing = speed != 0,
            positionMs = posMs.coerceAtMost(if (durMs > 0L) durMs else posMs),
            durationMs = durMs,
            posterUrl = posterUrl,
            authHeader = authHeader,
            canSeek = canSeek,
            playerId = playerId,
            mediaType = if (playerId == 0) "music" else "video",
            overview = overview,
            year = year,
            runtimeMinutes = runtimeMin,
            rating = rating,
            genres = genres,
        )
    }.getOrNull()

    // ─── Kodi Subtitle & Audio Track Selection ───────────────────────────────────

    private fun playerTracksParams(playerId: Int): JSONObject =
        JSONObject()
            .put("playerid", playerId)
            .put(
                "properties",
                JSONArray()
                    .put("subtitles")
                    .put("currentsubtitle")
                    .put("subtitleenabled")
                    .put("audiostreams")
                    .put("currentaudiostream"),
            )

    fun getPlayerTracksJson(playerId: Int): String =
        rpc("Player.GetProperties", playerTracksParams(playerId))

    /** Single JSON-RPC 2.0 batch fetching subtitle/audio tracks and the active item title. */
    fun tracksBatchJson(playerId: Int): String = batchRpc(
        rpcObject(1, "Player.GetProperties", playerTracksParams(playerId)),
        rpcObject(2, "Player.GetItem", JSONObject().put("playerid", playerId).put("properties", JSONArray().put("title"))),
    )

    fun parseTracksBatch(
        json: String,
        playerId: Int,
    ): com.nic.lgpower.devices.media.MediaTracksResult? {
        val byId = parseBatchById(json) ?: return null
        val propsObj = byId[1] ?: return null
        val itemObj = byId[2]
        val itemTitle = itemObj?.optJSONObject("result")?.optJSONObject("item")?.let { item ->
            item.optString("title").takeIf { it.isNotBlank() }
                ?: item.optString("label").takeIf { it.isNotBlank() }
        }.orEmpty()
        return parsePlayerTracks(propsObj.toString(), playerId, itemTitle)
    }

    fun playerSetSubtitleJson(playerId: Int, subtitleIndex: Int?): String = rpc(
        "Player.SetSubtitle",
        JSONObject()
            .put("playerid", playerId)
            .put("subtitle", subtitleIndex ?: "off")
            .put("enable", subtitleIndex != null),
    )

    fun playerSetAudioStreamJson(playerId: Int, audioIndex: Int): String = rpc(
        "Player.SetAudioStream",
        JSONObject()
            .put("playerid", playerId)
            .put("stream", audioIndex),
    )

    fun playerSetRepeatJson(playerId: Int, repeat: String = "cycle"): String = rpc(
        "Player.SetRepeat",
        JSONObject()
            .put("playerid", playerId)
            .put("repeat", repeat),
    )

    fun playerSetShuffleJson(playerId: Int, shuffle: String = "toggle"): String = rpc(
        "Player.SetShuffle",
        JSONObject()
            .put("playerid", playerId)
            .put("shuffle", shuffle),
    )

    fun playerSetShuffleBoolJson(playerId: Int, enabled: Boolean): String = rpc(
        "Player.SetShuffle",
        JSONObject()
            .put("playerid", playerId)
            .put("shuffle", enabled),
    )

    fun parsePlayerTracks(
        propsJson: String,
        playerId: Int,
        mediaTitle: String = "",
    ): com.nic.lgpower.devices.media.MediaTracksResult? = runCatching {
        val root = JSONObject(propsJson)
        if (root.has("error")) return null
        val res = root.optJSONObject("result") ?: return null

        val subEnabled = res.optBoolean("subtitleenabled", false)
        val curSubIdx = res.optJSONObject("currentsubtitle")
            ?.takeIf { it.has("index") }
            ?.optInt("index", -1)
            ?.takeIf { it >= 0 }
        val activeSubId = if (subEnabled && curSubIdx != null) curSubIdx.toString() else null

        val curAudioIdx = res.optJSONObject("currentaudiostream")
            ?.takeIf { it.has("index") }
            ?.optInt("index", -1)
            ?.takeIf { it >= 0 }
        val activeAudioId = curAudioIdx?.toString()

        val subsArr = res.optJSONArray("subtitles")
        val subtitles = ArrayList<com.nic.lgpower.devices.media.MediaTrack>(subsArr?.length() ?: 0)
        if (subsArr != null) {
            for (i in 0 until subsArr.length()) {
                val s = subsArr.optJSONObject(i) ?: continue
                val idx = s.optInt("index", i)
                val rawLang = s.optString("language", "").trim()
                val lang = com.nic.lgpower.devices.media.MediaTrackFormat.languageName(rawLang)
                val name = s.optString("name", "").trim()
                val isForced = s.optBoolean("isforced", false)
                val isDefault = s.optBoolean("isdefault", false)
                val isImpaired = s.optBoolean("isimpaired", false)
                val title = when {
                    lang.isNotEmpty() -> lang
                    name.isNotEmpty() -> name
                    else -> "Track ${idx + 1}"
                }
                val detail = if (name.isNotEmpty() && !name.equals(title, ignoreCase = true)) name else ""
                val idStr = idx.toString()
                subtitles.add(
                    com.nic.lgpower.devices.media.MediaTrack(
                        id = idStr,
                        kind = com.nic.lgpower.devices.media.MediaTrackKind.SUBTITLE,
                        title = title,
                        detail = detail,
                        language = lang.ifEmpty { rawLang },
                        isDefault = isDefault,
                        isForced = isForced,
                        isHearingImpaired = isImpaired,
                        isActive = activeSubId == idStr,
                    ),
                )
            }
        }

        val audioArr = res.optJSONArray("audiostreams")
        val audioTracks = ArrayList<com.nic.lgpower.devices.media.MediaTrack>(audioArr?.length() ?: 0)
        if (audioArr != null) {
            for (i in 0 until audioArr.length()) {
                val a = audioArr.optJSONObject(i) ?: continue
                val idx = a.optInt("index", i)
                val rawLang = a.optString("language", "").trim()
                val lang = com.nic.lgpower.devices.media.MediaTrackFormat.languageName(rawLang)
                val name = a.optString("name", "").trim()
                val codec = a.optString("codec", "").trim().uppercase(java.util.Locale.ROOT)
                val ch = com.nic.lgpower.devices.media.MediaTrackFormat.channelLayout(a.optInt("channels", 0))
                val isDefault = a.optBoolean("isdefault", false)
                val isImpaired = a.optBoolean("isimpaired", false)
                val title = when {
                    lang.isNotEmpty() -> lang
                    name.isNotEmpty() -> name
                    else -> "Audio ${idx + 1}"
                }
                val detailParts = ArrayList<String>(3)
                if (name.isNotEmpty() && !name.equals(title, ignoreCase = true)) detailParts.add(name)
                if (codec.isNotEmpty() && !name.contains(codec, ignoreCase = true)) detailParts.add(codec)
                if (ch.isNotEmpty() && !name.contains(ch, ignoreCase = true)) detailParts.add(ch)
                val idStr = idx.toString()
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

        com.nic.lgpower.devices.media.MediaTracksResult(
            mediaTitle = mediaTitle,
            subtitles = subtitles,
            audioTracks = audioTracks,
            subtitlesEnabled = subEnabled && activeSubId != null,
            activeSubtitleId = activeSubId,
            activeAudioId = activeAudioId,
            playerId = playerId,
            mediaType = if (playerId == 0) "music" else "video",
        )
    }.getOrNull()

    private fun extractPosterUrl(item: JSONObject, endpoint: Endpoint?): String? {
        endpoint ?: return null
        val art = item.optJSONObject("art")
        val raw = listOfNotNull(
            art?.optString("poster")?.takeIf { it.isNotBlank() },
            art?.optString("season.poster")?.takeIf { it.isNotBlank() },
            art?.optString("tvshow.poster")?.takeIf { it.isNotBlank() },
            art?.optString("thumb")?.takeIf { it.isNotBlank() },
            item.optString("thumbnail").takeIf { it.isNotBlank() },
        ).firstOrNull() ?: return null
        return imageUrl(endpoint, raw)
    }

    private fun formatRating(raw: Double): String? =
        if (raw > 0.0) String.format(java.util.Locale.US, "%.1f", raw) else null

    fun parseMovies(
        json: String,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val arr = root.optJSONObject("result")?.optJSONArray("movies") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("movieid", -1)
            if (id < 0) continue
            val title = o.optString("title").ifBlank { o.optString("label") }.trim()
            if (title.isEmpty()) continue
            val year = o.optInt("year", 0).takeIf { it > 1800 }
            val runtimeMin = o.optInt("runtime", 0).takeIf { it > 0 }?.let { (it + 30) / 60 }
            out.add(
                com.nic.lgpower.devices.media.MediaLibraryItem(
                    id = "movie:$id",
                    title = title,
                    year = year,
                    runtimeMinutes = runtimeMin,
                    rating = formatRating(o.optDouble("rating", 0.0)),
                    overview = o.optString("plot", "").trim(),
                    kind = com.nic.lgpower.devices.media.MediaItemKind.MOVIE,
                    posterUrl = extractPosterUrl(o, endpoint),
                    playKey = id.toString(),
                    authHeader = authHeader,
                ),
            )
        }
        out
    }.getOrDefault(emptyList())

    fun parseTvShows(
        json: String,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val arr = root.optJSONObject("result")?.optJSONArray("tvshows") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("tvshowid", -1)
            if (id < 0) continue
            val title = o.optString("title").ifBlank { o.optString("label") }.trim()
            if (title.isEmpty()) continue
            val year = o.optInt("year", 0).takeIf { it > 1800 }
            val seasons = o.optInt("season", 0)
            val sub = if (seasons > 0) "$seasons ${if (seasons == 1) "Season" else "Seasons"}" else ""
            out.add(
                com.nic.lgpower.devices.media.MediaLibraryItem(
                    id = "show:$id",
                    title = title,
                    subtitle = sub,
                    year = year,
                    rating = formatRating(o.optDouble("rating", 0.0)),
                    overview = o.optString("plot", "").trim(),
                    kind = com.nic.lgpower.devices.media.MediaItemKind.SHOW,
                    posterUrl = extractPosterUrl(o, endpoint),
                    playKey = id.toString(),
                    authHeader = authHeader,
                ),
            )
        }
        out
    }.getOrDefault(emptyList())

    fun parseSeasons(
        json: String,
        tvShowId: Int,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val arr = root.optJSONObject("result")?.optJSONArray("seasons") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val seasonNum = o.optInt("season", -1)
            if (seasonNum < 0) continue
            val showTitle = o.optString("showtitle", "").trim()
            val label = o.optString("label").ifBlank { "Season $seasonNum" }.trim()
            val epCount = o.optInt("episode", 0)
            val sub = buildString {
                if (showTitle.isNotEmpty()) append(showTitle)
                if (epCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("$epCount ${if (epCount == 1) "ep" else "eps"}")
                }
            }
            out.add(
                com.nic.lgpower.devices.media.MediaLibraryItem(
                    id = "season:$tvShowId:$seasonNum",
                    title = label,
                    subtitle = sub,
                    kind = com.nic.lgpower.devices.media.MediaItemKind.SEASON,
                    posterUrl = extractPosterUrl(o, endpoint),
                    playKey = "$tvShowId:$seasonNum",
                    parentId = tvShowId.toString(),
                    seasonNumber = seasonNum,
                    authHeader = authHeader,
                ),
            )
        }
        out
    }.getOrDefault(emptyList())

    fun parseEpisodes(
        json: String,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val arr = root.optJSONObject("result")?.optJSONArray("episodes") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("episodeid", -1)
            if (id < 0) continue
            val title = o.optString("title").ifBlank { o.optString("label") }.trim()
            if (title.isEmpty()) continue
            val showTitle = o.optString("showtitle", "").trim()
            val season = o.optInt("season", -1).takeIf { it >= 0 }
            val ep = o.optInt("episode", -1).takeIf { it >= 0 }
            val runtimeMin = o.optInt("runtime", 0).takeIf { it > 0 }?.let { (it + 30) / 60 }
            out.add(
                com.nic.lgpower.devices.media.MediaLibraryItem(
                    id = "episode:$id",
                    title = title,
                    subtitle = showTitle,
                    runtimeMinutes = runtimeMin,
                    rating = formatRating(o.optDouble("rating", 0.0)),
                    overview = o.optString("plot", "").trim(),
                    kind = com.nic.lgpower.devices.media.MediaItemKind.EPISODE,
                    posterUrl = extractPosterUrl(o, endpoint),
                    playKey = id.toString(),
                    seasonNumber = season,
                    episodeNumber = ep,
                    authHeader = authHeader,
                ),
            )
        }
        out
    }.getOrDefault(emptyList())

    fun parseAlbums(
        json: String,
        endpoint: Endpoint? = null,
        authHeader: String? = null,
    ): List<com.nic.lgpower.devices.media.MediaLibraryItem> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val arr = root.optJSONObject("result")?.optJSONArray("albums") ?: return emptyList()
        val out = ArrayList<com.nic.lgpower.devices.media.MediaLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("albumid", -1)
            if (id < 0) continue
            val title = o.optString("title").ifBlank { o.optString("label") }.trim()
            if (title.isEmpty()) continue
            val artist = o.optString("displayartist", "").trim()
            val year = o.optInt("year", 0).takeIf { it > 1800 }
            out.add(
                com.nic.lgpower.devices.media.MediaLibraryItem(
                    id = "album:$id",
                    title = title,
                    subtitle = artist,
                    year = year,
                    kind = com.nic.lgpower.devices.media.MediaItemKind.ALBUM,
                    posterUrl = extractPosterUrl(o, endpoint),
                    playKey = id.toString(),
                    authHeader = authHeader,
                ),
            )
        }
        out
    }.getOrDefault(emptyList())

    data class AudioState(val volume: Int, val muted: Boolean)

    fun hasRpcError(json: String): Boolean = runCatching {
        JSONObject(json).has("error")
    }.getOrDefault(true)

    fun isPong(json: String): Boolean = runCatching {
        JSONObject(json).optString("result").equals("pong", ignoreCase = true)
    }.getOrDefault(false)

    fun parseAudioState(json: String): AudioState? = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return null
        val res = root.optJSONObject("result") ?: return null
        if (!res.has("volume") || res.isNull("volume")) return null
        AudioState(
            volume = res.optInt("volume", 0).coerceIn(0, 100),
            muted = res.optBoolean("muted", false),
        )
    }.getOrNull()

    fun parseActivePlayerId(json: String): Int? = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return null
        val arr = root.optJSONArray("result") ?: return null
        if (arr.length() == 0) return null
        var videoPid: Int? = null
        var audioPid: Int? = null
        var fallbackPid: Int? = null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val pid = obj.optInt("playerid", -1)
            if (pid < 0) continue
            when (obj.optString("type", "").lowercase(java.util.Locale.ROOT)) {
                "video" -> if (videoPid == null) videoPid = pid
                "audio" -> if (audioPid == null) audioPid = pid
                else -> if (fallbackPid == null) fallbackPid = pid
            }
        }
        videoPid ?: audioPid ?: fallbackPid
    }.getOrNull()

    fun parseAddons(json: String, endpoint: Endpoint? = null): List<DeviceApp> = runCatching {
        val root = JSONObject(json)
        if (root.has("error")) return emptyList()
        val arr = root.optJSONObject("result")?.optJSONArray("addons") ?: return emptyList()
        val out = ArrayList<DeviceApp>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val id = item.optString("addonid").trim()
            val name = item.optString("name").trim().ifBlank { id }
            val thumb = item.optString("thumbnail").trim()
            val iconUrl = if (thumb.isNotEmpty() && endpoint != null) imageUrl(endpoint, thumb) else null
            if (id.isNotEmpty()) out.add(DeviceApp(id = id, title = name, iconUrl = iconUrl))
        }
        out.sortedBy { it.title.lowercase() }
    }.getOrDefault(emptyList())

    /** Formats a host and port into `"host"` (for default 8080) or `"host:port"` (for custom ports). */
    fun formatAddress(host: String, port: Int): String =
        if (port == DEFAULT_PORT) host.trim() else "${host.trim()}:$port"

    /** Extracts the Basic Auth realm string from a `WWW-Authenticate` header, or null if not Basic auth. */
    fun parseBasicAuthRealm(header: String?): String? {
        if (header.isNullOrBlank()) return null
        if (!header.trimStart().startsWith("Basic", ignoreCase = true)) return null
        val match = Regex("""realm\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE).find(header)
        return match?.groupValues?.getOrNull(1)?.trim() ?: ""
    }

    /** Returns the LAN host from an SSDP response if it identifies a Kodi/XBMC instance, else null. */
    fun parseSsdpKodiHost(response: String, fallbackSenderIp: String? = null): String? {
        if (!response.contains("Kodi", ignoreCase = true) && !response.contains("XBMC", ignoreCase = true)) {
            return null
        }
        for (line in response.lineSequence()) {
            if (line.startsWith("LOCATION:", ignoreCase = true)) {
                val url = line.substringAfter(':').trim()
                val afterScheme = url.substringAfter("://", "")
                if (afterScheme.isNotEmpty()) {
                    val authority = afterScheme.substringBefore('/').trim()
                    val host = if (authority.startsWith("[")) {
                        authority.substringAfter('[').substringBefore(']').trim()
                    } else {
                        authority.substringBefore(':').trim()
                    }
                    if (LanHostValidator.isPrivateLanHost(host)) return host
                }
            }
        }
        return fallbackSenderIp?.trim()?.takeIf { LanHostValidator.isPrivateLanHost(it) }
    }
}
