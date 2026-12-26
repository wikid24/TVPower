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

    private fun activePlayerIdOrNull(address: String, creds: String): Int? {
        val (code, text) = postRpc(KodiProto.getActivePlayersJson(), address, creds, timeoutMs = 1_500L)
        if (code in 200..299 && text != null) {
            return KodiProto.parseActivePlayerId(text)
        }
        return null
    }

    private fun activePlayerId(address: String, creds: String): Int =
        activePlayerIdOrNull(address, creds) ?: 1

    fun getNowPlaying(
        address: String = deviceAddress,
        creds: String = credentials,
    ): com.nic.lgpower.devices.media.MediaNowPlaying? {
        val pid = activePlayerIdOrNull(address, creds) ?: return null
        val (pCode, pText) = postRpc(KodiProto.getPlayerPropertiesJson(pid), address, creds, timeoutMs = 2_000L)
        if (pCode !in 200..299 || pText == null) return null
        val (iCode, iText) = postRpc(KodiProto.getPlayerItemJson(pid), address, creds, timeoutMs = 2_000L)
        val ep = KodiProto.parseEndpoint(address)
        val auth = KodiProto.basicAuthHeader(creds)
        return KodiProto.parseNowPlaying(
            propsJson = pText,
            itemJson = if (iCode in 200..299) iText else null,
            playerId = pid,
            endpoint = ep,
            authHeader = auth,
        )
    }

    fun seekTo(
        positionMs: Long,
        playerId: Int = -1,
        address: String = deviceAddress,
        creds: String = credentials,
    ): CommandResult {
        val pid = if (playerId >= 0) playerId else activePlayerId(address, creds)
        val (code, text) = postRpc(KodiProto.playerSeekTimeJson(pid, positionMs), address, creds)
        return mapRpcResult(code, text)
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

    fun getTracks(
        address: String = deviceAddress,
        creds: String = credentials,
    ): com.nic.lgpower.devices.media.MediaTracksResult {
        val pid = activePlayerIdOrNull(address, creds)
            ?: return com.nic.lgpower.devices.media.MediaTracksResult(nothingPlaying = true)
        val (pCode, pText) = postRpc(KodiProto.getPlayerTracksJson(pid), address, creds, timeoutMs = 2_500L)
        if (pCode == 401 || pCode == 403) {
            return com.nic.lgpower.devices.media.MediaTracksResult(error = "Check Kodi web server username & password")
        }
        if (pCode !in 200..299 || pText == null) {
            return com.nic.lgpower.devices.media.MediaTracksResult(error = "Could not reach Kodi")
        }
        val (iCode, iText) = postRpc(KodiProto.getPlayerItemJson(pid), address, creds, timeoutMs = 2_000L)
        val itemTitle = if (iCode in 200..299 && iText != null) {
            runCatching {
                val item = org.json.JSONObject(iText).optJSONObject("result")?.optJSONObject("item")
                item?.optString("title")?.takeIf { it.isNotBlank() }
                    ?: item?.optString("label")?.takeIf { it.isNotBlank() }
                    ?: ""
            }.getOrDefault("")
        } else ""
        return KodiProto.parsePlayerTracks(pText, pid, itemTitle)
            ?: com.nic.lgpower.devices.media.MediaTracksResult(error = "Could not read tracks from Kodi")
    }

    fun setSubtitleTrack(
        subtitleIndex: Int?,
        playerId: Int = -1,
        address: String = deviceAddress,
        creds: String = credentials,
    ): CommandResult {
        val pid = if (playerId >= 0) playerId else activePlayerId(address, creds)
        val (code, text) = postRpc(KodiProto.playerSetSubtitleJson(pid, subtitleIndex), address, creds)
        return mapRpcResult(code, text)
    }

    fun setAudioTrack(
        audioIndex: Int,
        playerId: Int = -1,
        address: String = deviceAddress,
        creds: String = credentials,
    ): CommandResult {
        val pid = if (playerId >= 0) playerId else activePlayerId(address, creds)
        val (code, text) = postRpc(KodiProto.playerSetAudioStreamJson(pid, audioIndex), address, creds)
        return mapRpcResult(code, text)
    }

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

    fun endpointOrigin(address: String = deviceAddress): String? =
        KodiProto.parseEndpoint(address)?.let { KodiProto.originUrl(it) }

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

    fun listLibrarySections(): List<com.nic.lgpower.devices.media.MediaLibrarySection> = listOf(
        com.nic.lgpower.devices.media.MediaLibrarySection("recent", "Recent", com.nic.lgpower.devices.media.MediaSectionKind.RECENT),
        com.nic.lgpower.devices.media.MediaLibrarySection("movies", "Movies", com.nic.lgpower.devices.media.MediaSectionKind.MOVIES),
        com.nic.lgpower.devices.media.MediaLibrarySection("shows", "TV Shows", com.nic.lgpower.devices.media.MediaSectionKind.SHOWS),
        com.nic.lgpower.devices.media.MediaLibrarySection("music", "Music", com.nic.lgpower.devices.media.MediaSectionKind.MUSIC),
    )

    fun browseLibrarySection(
        sectionId: String,
        address: String = deviceAddress,
        creds: String = credentials,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val ep = KodiProto.parseEndpoint(address)
            ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Invalid Kodi address")
        val auth = KodiProto.basicAuthHeader(creds)
        return when (sectionId) {
            "recent" -> {
                val (mCode, mBody) = postRpc(KodiProto.getRecentlyAddedMoviesJson(20), address, creds, timeoutMs = 4_000L)
                if (mCode == 401 || mCode == 403) {
                    return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Check Kodi web server username & password")
                }
                val (eCode, eBody) = postRpc(KodiProto.getRecentlyAddedEpisodesJson(20), address, creds, timeoutMs = 4_000L)
                if (mCode !in 200..299 && eCode !in 200..299) {
                    return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Kodi")
                }
                val movies = mBody?.let { KodiProto.parseMovies(it, ep, auth) }.orEmpty()
                val episodes = eBody?.let { KodiProto.parseEpisodes(it, ep, auth) }.orEmpty()
                com.nic.lgpower.devices.media.MediaLibraryResult(movies + episodes)
            }
            "movies" -> {
                val (code, body) = postRpc(KodiProto.getMoviesJson(limit = 80), address, creds, timeoutMs = 4_500L)
                mapLibraryItems(code, body) { KodiProto.parseMovies(it, ep, auth) }
            }
            "shows" -> {
                val (code, body) = postRpc(KodiProto.getTvShowsJson(limit = 80), address, creds, timeoutMs = 4_500L)
                mapLibraryItems(code, body) { KodiProto.parseTvShows(it, ep, auth) }
            }
            "music" -> {
                val (code, body) = postRpc(KodiProto.getAlbumsJson(limit = 80), address, creds, timeoutMs = 4_500L)
                mapLibraryItems(code, body) { KodiProto.parseAlbums(it, ep, auth) }
            }
            else -> com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
        }
    }

    fun listLibraryChildren(
        item: com.nic.lgpower.devices.media.MediaLibraryItem,
        address: String = deviceAddress,
        creds: String = credentials,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val ep = KodiProto.parseEndpoint(address)
            ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Invalid Kodi address")
        val auth = KodiProto.basicAuthHeader(creds)
        return when (item.kind) {
            com.nic.lgpower.devices.media.MediaItemKind.SHOW -> {
                val showId = item.playKey.toIntOrNull()
                    ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
                val (code, body) = postRpc(KodiProto.getSeasonsJson(showId), address, creds, timeoutMs = 4_000L)
                mapLibraryItems(code, body) { KodiProto.parseSeasons(it, showId, ep, auth) }
            }
            com.nic.lgpower.devices.media.MediaItemKind.SEASON -> {
                val showId = item.parentId?.toIntOrNull() ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
                val season = item.seasonNumber ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
                val (code, body) = postRpc(KodiProto.getEpisodesJson(showId, season), address, creds, timeoutMs = 4_000L)
                mapLibraryItems(code, body) { KodiProto.parseEpisodes(it, ep, auth) }
            }
            else -> com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
        }
    }

    fun searchLibrary(
        query: String,
        address: String = deviceAddress,
        creds: String = credentials,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val q = query.trim()
        if (q.isEmpty()) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
        val ep = KodiProto.parseEndpoint(address)
            ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Invalid Kodi address")
        val auth = KodiProto.basicAuthHeader(creds)
        val (mCode, mBody) = postRpc(KodiProto.getMoviesJson(search = q, limit = 30), address, creds, timeoutMs = 4_000L)
        if (mCode == 401 || mCode == 403) {
            return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Check Kodi web server username & password")
        }
        val (sCode, sBody) = postRpc(KodiProto.getTvShowsJson(search = q, limit = 30), address, creds, timeoutMs = 4_000L)
        val (aCode, aBody) = postRpc(KodiProto.getAlbumsJson(search = q, limit = 20), address, creds, timeoutMs = 4_000L)
        if (mCode !in 200..299 && sCode !in 200..299 && aCode !in 200..299) {
            return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Kodi")
        }
        val combined = mBody?.let { KodiProto.parseMovies(it, ep, auth) }.orEmpty() +
            sBody?.let { KodiProto.parseTvShows(it, ep, auth) }.orEmpty() +
            aBody?.let { KodiProto.parseAlbums(it, ep, auth) }.orEmpty()
        return com.nic.lgpower.devices.media.MediaLibraryResult(combined)
    }

    fun playLibraryItem(
        item: com.nic.lgpower.devices.media.MediaLibraryItem,
        address: String = deviceAddress,
        creds: String = credentials,
    ): CommandResult {
        val id = item.playKey.toIntOrNull() ?: return CommandResult.Error("Invalid Kodi media ID")
        val payload = when (item.kind) {
            com.nic.lgpower.devices.media.MediaItemKind.MOVIE -> KodiProto.playerOpenMovieJson(id)
            com.nic.lgpower.devices.media.MediaItemKind.EPISODE -> KodiProto.playerOpenEpisodeJson(id)
            com.nic.lgpower.devices.media.MediaItemKind.ALBUM -> KodiProto.playerOpenAlbumJson(id)
            else -> return CommandResult.Error("Item cannot be played directly")
        }
        val (code, text) = postRpc(payload, address, creds)
        return mapRpcResult(code, text)
    }

    private fun mapLibraryItems(
        code: Int,
        body: String?,
        parser: (String) -> List<com.nic.lgpower.devices.media.MediaLibraryItem>,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> = when {
        code == 401 || code == 403 ->
            com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Check Kodi web server username & password")
        code in 200..299 && body != null && !KodiProto.hasRpcError(body) ->
            com.nic.lgpower.devices.media.MediaLibraryResult(parser(body))
        code < 0 ->
            com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Kodi")
        else ->
            com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Kodi returned HTTP $code")
    }

    fun loadShortcuts(deviceId: String? = pinnedTarget?.id): List<DeviceApp> {
        val key = if (deviceId != null) TvStore.shortcutsKeyFor(deviceId) else TvStore.shortcutsKey(prefs)
        return com.nic.lgpower.devices.common.DeviceShortcutStore.loadForKey(prefs, key)
    }

    fun saveShortcuts(apps: List<DeviceApp>) {
        val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
        com.nic.lgpower.devices.common.DeviceShortcutStore.saveForKey(prefs, key, apps)
    }

    private fun mapRpcResult(code: Int, text: String?): CommandResult = when {
        code in 200..299 && text != null && !KodiProto.hasRpcError(text) -> CommandResult.Success
        code == 401 || code == 403 -> CommandResult.NeedsPairing
        code < 0 -> CommandResult.Error("Could not reach Kodi")
        else -> CommandResult.Error("Kodi rejected command (HTTP $code)")
    }
}
