package com.nic.lgpower.devices.jellyfin

import android.content.Context
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap

/**
 * Local-LAN Jellyfin Sessions Remote-Control REST client (default port 8096).
 *
 * Authenticates once via `/Users/AuthenticateByName` (or accepts an API key), discovers active
 * remote-controllable Jellyfin players via `/Sessions`, and dispatches navigation, playback,
 * volume, and text commands directly over your LAN.
 */
class JellyfinClient(
    context: Context,
    private val pinnedTarget: TvStore.Tv? = null,
) {

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)

    val deviceAddress: String get() = pinnedTarget?.ip ?: (prefs.getString(AppPrefs.KEY_TV_IP, "") ?: "")
    val rawAuth: String get() = pinnedTarget?.clientKey ?: (prefs.getString(AppPrefs.KEY_CLIENT_KEY, "") ?: "")

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)
        private const val MAX_BODY_BYTES = 1024 * 1024
        private const val SESSION_CACHE_MS = 12_000L

        private data class CachedSession(val sessionId: String, val cachedAtMs: Long)
        private val resolvedSessionCache = ConcurrentHashMap<String, CachedSession>()
        private val resolvedUserIdCache = ConcurrentHashMap<String, String>()

        fun clearSessionCache(address: String? = null) {
            if (address == null) {
                resolvedSessionCache.clear()
                resolvedUserIdCache.clear()
            } else {
                resolvedSessionCache.keys.removeIf { it.startsWith("$address|") }
                resolvedUserIdCache.keys.removeIf { it.startsWith("$address|") }
            }
        }
    }

    private fun lanClientFor(ep: JellyfinProto.Endpoint, timeoutMs: Long = 2_500L): OkHttpClient =
        AppHttp.lanClientFor(
            context = appContext,
            targetIp = ep.host,
            trustAll = ep.scheme == "https",
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs + 1_000L,
        )

    private fun clientDeviceId(): String {
        val existing = prefs.getString("jellyfin_client_device_id", null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val created = "tvpower-android-${java.util.UUID.randomUUID().toString().take(8)}"
        prefs.edit().putString("jellyfin_client_device_id", created).apply()
        return created
    }

    private fun clientDeviceName(): String =
        android.os.Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: JellyfinProto.DEVICE_NAME

    private fun buildAuthHeader(token: String): String =
        JellyfinProto.authHeader(token = token, deviceId = clientDeviceId(), deviceName = clientDeviceName())

    private fun request(
        method: String,
        path: String,
        bodyJson: String? = null,
        address: String = deviceAddress,
        token: String = JellyfinProto.decodeAuth(rawAuth).token,
        timeoutMs: Long = 2_500L,
    ): Pair<Int, String?> {
        val ep = JellyfinProto.parseEndpoint(address) ?: return -1 to null
        return runCatching {
            val rb = Request.Builder()
                .url("${ep.baseUrl()}$path")
                .header("Authorization", buildAuthHeader(token))
                .header("Accept", "application/json")
            if (method == "POST") {
                val reqBody = bodyJson?.toRequestBody(JSON_MEDIA) ?: EMPTY_BODY
                rb.post(reqBody)
            } else {
                rb.get()
            }
            lanClientFor(ep, timeoutMs).newCall(rb.build()).execute().use { resp ->
                resp.code to AppHttp.readBoundedUtf8(resp.body, MAX_BODY_BYTES)
            }
        }.getOrDefault(-1 to null)
    }

    /** Public unauthenticated check (`GET /System/Info/Public`) used during discovery & status probe. */
    fun probePublicInfo(address: String = deviceAddress): Pair<String, String>? {
        val (code, body) = request("GET", "/System/Info/Public", address = address, token = "", timeoutMs = 1_800L)
        if (code !in 200..299 || body == null) return null
        return JellyfinProto.parsePublicInfo(body)
    }

    /** Signs in with Jellyfin username + password and returns an AccessToken on success. */
    fun authenticate(
        address: String,
        username: String,
        password: String,
    ): Pair<String?, CommandResult> {
        val (code, body) = request(
            method = "POST",
            path = "/Users/AuthenticateByName",
            bodyJson = JellyfinProto.authenticateBody(username, password),
            address = address,
            token = "",
            timeoutMs = 3_500L,
        )
        return when {
            code in 200..299 && body != null -> {
                val tok = JellyfinProto.parseAccessToken(body)
                if (tok != null) tok to CommandResult.Success
                else null to CommandResult.Error("Jellyfin login response missing AccessToken")
            }
            code == 401 || code == 403 -> null to CommandResult.NeedsPairing
            code < 0 -> null to CommandResult.Error("Could not reach Jellyfin server at $address")
            else -> null to CommandResult.Error("Jellyfin returned HTTP $code")
        }
    }

    /** Verifies an API key or AccessToken by listing controllable sessions. */
    fun listControllableSessions(
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): Pair<List<JellyfinProto.RemoteSession>, CommandResult> {
        val cfg = JellyfinProto.decodeAuth(authRaw)
        if (cfg.token.isBlank()) return emptyList<JellyfinProto.RemoteSession>() to CommandResult.NeedsPairing
        val (code, body) = request("GET", "/Sessions", address = address, token = cfg.token, timeoutMs = 2_200L)
        val ep = JellyfinProto.parseEndpoint(address)
        val auth = buildAuthHeader(cfg.token)
        return when {
            code in 200..299 && body != null -> JellyfinProto.parseSessions(body, ep, auth) to CommandResult.Success
            code == 401 || code == 403 -> emptyList<JellyfinProto.RemoteSession>() to CommandResult.NeedsPairing
            code < 0 -> emptyList<JellyfinProto.RemoteSession>() to CommandResult.Error("Could not reach Jellyfin server")
            else -> emptyList<JellyfinProto.RemoteSession>() to CommandResult.Error("Jellyfin returned HTTP $code")
        }
    }

    /** Returns the active target session's audio state if available. */
    fun getActiveSessionState(
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): JellyfinProto.RemoteSession? {
        val (sessions, res) = listControllableSessions(address, authRaw)
        if (res !is CommandResult.Success || sessions.isEmpty()) return null
        val cfg = JellyfinProto.decodeAuth(authRaw)
        return pickBestSession(sessions, cfg)
    }

    /** Picks the active target session from an already-fetched [sessions] list (avoids duplicate `/Sessions` HTTP calls). */
    fun pickActiveSession(
        sessions: List<JellyfinProto.RemoteSession>,
        authRaw: String = rawAuth,
    ): JellyfinProto.RemoteSession? = pickBestSession(sessions, JellyfinProto.decodeAuth(authRaw))

    private fun pickBestSession(
        sessions: List<JellyfinProto.RemoteSession>,
        cfg: JellyfinProto.AuthConfig,
    ): JellyfinProto.RemoteSession? {
        if (sessions.isEmpty()) return null
        if (cfg.sessionId.isNotBlank()) {
            sessions.firstOrNull { it.id == cfg.sessionId }?.let { return it }
        }
        if (cfg.clientLabel.isNotBlank()) {
            sessions.firstOrNull { it.displayLabel.equals(cfg.clientLabel, ignoreCase = true) }?.let { return it }
            sessions.firstOrNull { it.deviceName.equals(cfg.clientLabel, ignoreCase = true) }?.let { return it }
        }
        return sessions.first()
    }

    private fun resolveSessionId(
        address: String,
        authRaw: String,
        forceRefresh: Boolean = false,
    ): Pair<String?, CommandResult> {
        val cfg = JellyfinProto.decodeAuth(authRaw)
        if (cfg.token.isBlank()) return null to CommandResult.NeedsPairing
        val cacheKey = "$address|${cfg.sessionId}|${cfg.clientLabel}"
        if (!forceRefresh) {
            val cached = resolvedSessionCache[cacheKey]
            if (cached != null && System.currentTimeMillis() - cached.cachedAtMs < SESSION_CACHE_MS) {
                return cached.sessionId to CommandResult.Success
            }
        }
        val (sessions, res) = listControllableSessions(address, authRaw)
        if (res !is CommandResult.Success) return null to res
        val best = pickBestSession(sessions, cfg)
            ?: return null to CommandResult.Error("No active Jellyfin player open — open Jellyfin on your TV/PC first")
        resolvedSessionCache[cacheKey] = CachedSession(best.id, System.currentTimeMillis())
        return best.id to CommandResult.Success
    }

    fun sendGeneralCommand(
        name: String,
        arguments: Map<String, String> = emptyMap(),
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): CommandResult {
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (sid, sidRes) = resolveSessionId(address, authRaw, forceRefresh = false)
        if (sid == null || !JellyfinProto.isValidSessionId(sid)) return sidRes
        val body = JellyfinProto.commandBody(name, arguments)
        var (code, _) = request("POST", "/Sessions/$sid/Command", bodyJson = body, address = address, token = cfg.token)
        if (code == 404 || code == 400) {
            // Session ID may have rotated after player restart — refresh once and retry
            val (freshSid, freshRes) = resolveSessionId(address, authRaw, forceRefresh = true)
            if (freshSid == null || !JellyfinProto.isValidSessionId(freshSid)) return freshRes
            code = request("POST", "/Sessions/$freshSid/Command", bodyJson = body, address = address, token = cfg.token).first
        }
        return mapHttpResult(code)
    }

    fun sendPlaystate(
        command: String,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): CommandResult {
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (sid, sidRes) = resolveSessionId(address, authRaw, forceRefresh = false)
        if (sid == null || !JellyfinProto.isValidSessionId(sid)) return sidRes
        var (code, _) = request("POST", "/Sessions/$sid/Playing/$command", address = address, token = cfg.token)
        if (code == 404 || code == 400) {
            val (freshSid, freshRes) = resolveSessionId(address, authRaw, forceRefresh = true)
            if (freshSid == null || !JellyfinProto.isValidSessionId(freshSid)) return freshRes
            code = request("POST", "/Sessions/$freshSid/Playing/$command", address = address, token = cfg.token).first
        }
        return mapHttpResult(code)
    }

    fun setVolume(level: Int, address: String = deviceAddress, authRaw: String = rawAuth): CommandResult =
        sendGeneralCommand("SetVolume", mapOf("Volume" to level.coerceIn(0, 100).toString()), address, authRaw)

    fun seekTo(positionMs: Long, address: String = deviceAddress, authRaw: String = rawAuth): CommandResult {
        val ticks = positionMs.coerceAtLeast(0L) * 10_000L
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (sid, sidRes) = resolveSessionId(address, authRaw, forceRefresh = false)
        if (sid == null || !JellyfinProto.isValidSessionId(sid)) return sidRes
        val query = "?seekPositionTicks=$ticks"
        var (code, _) = request("POST", "/Sessions/$sid/Playing/Seek$query", address = address, token = cfg.token)
        if (code == 404 || code == 400) {
            val (freshSid, freshRes) = resolveSessionId(address, authRaw, forceRefresh = true)
            if (freshSid == null || !JellyfinProto.isValidSessionId(freshSid)) return freshRes
            code = request("POST", "/Sessions/$freshSid/Playing/Seek$query", address = address, token = cfg.token).first
        }
        return mapHttpResult(code)
    }

    fun sendText(text: String, address: String = deviceAddress, authRaw: String = rawAuth): CommandResult {
        if (text.isEmpty()) return CommandResult.Success
        return sendGeneralCommand("SendString", mapOf("String" to text), address, authRaw)
    }

    fun getTracks(
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): com.nic.lgpower.devices.media.MediaTracksResult {
        val (sessions, res) = listControllableSessions(address, authRaw)
        if (res !is CommandResult.Success) {
            val msg = when (res) {
                is CommandResult.NeedsPairing -> "Check Jellyfin login or API key"
                is CommandResult.Error -> res.message
                else -> "Could not reach Jellyfin server"
            }
            return com.nic.lgpower.devices.media.MediaTracksResult(error = msg)
        }
        val active = pickActiveSession(sessions, authRaw)
            ?: return com.nic.lgpower.devices.media.MediaTracksResult(nothingPlaying = true)
        return active.tracks ?: com.nic.lgpower.devices.media.MediaTracksResult(nothingPlaying = true)
    }

    fun setSubtitleTrack(
        streamIndex: Int?,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): CommandResult = sendGeneralCommand(
        "SetSubtitleStreamIndex",
        mapOf("Index" to (streamIndex ?: -1).toString()),
        address,
        authRaw,
    )

    fun setAudioTrack(
        streamIndex: Int,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): CommandResult = sendGeneralCommand(
        "SetAudioStreamIndex",
        mapOf("Index" to streamIndex.toString()),
        address,
        authRaw,
    )

    // ─── In-App Media Library Browsing & Playback ────────────────────────────────

    private fun resolveUserId(address: String, token: String): Pair<String?, String?> {
        if (token.isBlank()) return null to "Check Jellyfin login or API key"
        val cacheKey = "$address|${token.hashCode()}"
        resolvedUserIdCache[cacheKey]?.let { return it to null }
        val (meCode, meBody) = request("GET", "/Users/Me", address = address, token = token, timeoutMs = 3_500L)
        if (meCode in 200..299 && meBody != null) {
            JellyfinProto.parseUserId(meBody)?.let { uid ->
                resolvedUserIdCache[cacheKey] = uid
                return uid to null
            }
        }
        if (meCode == 401 || meCode == 403) return null to "Check Jellyfin login or API key"
        val (uCode, uBody) = request("GET", "/Users", address = address, token = token, timeoutMs = 3_500L)
        if (uCode in 200..299 && uBody != null) {
            JellyfinProto.parseUserId(uBody)?.let { uid ->
                resolvedUserIdCache[cacheKey] = uid
                return uid to null
            }
        }
        return when {
            uCode == 401 || uCode == 403 -> null to "Check Jellyfin login or API key"
            meCode < 0 && uCode < 0 -> null to "Could not reach Jellyfin server"
            else -> null to "Could not resolve Jellyfin user profile"
        }
    }

    fun listLibrarySections(
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibrarySection> {
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (uid, err) = resolveUserId(address, cfg.token)
        if (uid == null) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), err)
        val (code, body) = request("GET", "/Users/$uid/Views", address = address, token = cfg.token, timeoutMs = 4_000L)
        return when {
            code in 200..299 && body != null ->
                com.nic.lgpower.devices.media.MediaLibraryResult(JellyfinProto.parseLibraryViews(body))
            code == 401 || code == 403 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Check Jellyfin login or API key")
            code < 0 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Jellyfin server")
            else ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Jellyfin returned HTTP $code")
        }
    }

    fun browseLibrarySection(
        sectionId: String,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val ep = JellyfinProto.parseEndpoint(address)
            ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Invalid Jellyfin address")
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (uid, err) = resolveUserId(address, cfg.token)
        if (uid == null) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), err)
        val auth = buildAuthHeader(cfg.token)
        val path = if (sectionId == "recent") {
            "/Users/$uid/Items/Latest?Limit=40&Fields=Overview,ProductionYear,RunTimeTicks,CommunityRating&ImageTypeLimit=1"
        } else {
            if (!JellyfinProto.isValidSessionId(sectionId)) {
                return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Invalid library section")
            }
            "/Users/$uid/Items?ParentId=$sectionId&SortBy=SortName&SortOrder=Ascending&Recursive=false&Fields=Overview,ProductionYear,RunTimeTicks,CommunityRating,ChildCount&Limit=80"
        }
        val (code, body) = request("GET", path, address = address, token = cfg.token, timeoutMs = 5_000L)
        return when {
            code in 200..299 && body != null ->
                com.nic.lgpower.devices.media.MediaLibraryResult(JellyfinProto.parseLibraryItems(body, ep, auth))
            code == 401 || code == 403 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Check Jellyfin login or API key")
            code < 0 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Jellyfin server")
            else ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Jellyfin returned HTTP $code")
        }
    }

    fun listLibraryChildren(
        item: com.nic.lgpower.devices.media.MediaLibraryItem,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val ep = JellyfinProto.parseEndpoint(address)
            ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Invalid Jellyfin address")
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (uid, err) = resolveUserId(address, cfg.token)
        if (uid == null) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), err)
        if (!JellyfinProto.isValidSessionId(item.id)) {
            return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
        }
        val auth = buildAuthHeader(cfg.token)
        val path = when (item.kind) {
            com.nic.lgpower.devices.media.MediaItemKind.SHOW ->
                "/Shows/${item.id}/Seasons?UserId=$uid&Fields=ChildCount"
            com.nic.lgpower.devices.media.MediaItemKind.SEASON -> {
                val seriesId = item.parentId?.takeIf { JellyfinProto.isValidSessionId(it) }
                if (seriesId != null) {
                    "/Shows/$seriesId/Episodes?UserId=$uid&SeasonId=${item.id}&Fields=Overview,RunTimeTicks,CommunityRating"
                } else {
                    "/Users/$uid/Items?ParentId=${item.id}&SortBy=IndexNumber&Fields=Overview,RunTimeTicks,CommunityRating"
                }
            }
            else -> return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
        }
        val (code, body) = request("GET", path, address = address, token = cfg.token, timeoutMs = 4_500L)
        return when {
            code in 200..299 && body != null ->
                com.nic.lgpower.devices.media.MediaLibraryResult(JellyfinProto.parseLibraryItems(body, ep, auth))
            code == 401 || code == 403 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Check Jellyfin login or API key")
            code < 0 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Jellyfin server")
            else ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Jellyfin returned HTTP $code")
        }
    }

    fun searchLibrary(
        query: String,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): com.nic.lgpower.devices.media.MediaLibraryResult<com.nic.lgpower.devices.media.MediaLibraryItem> {
        val q = query.trim()
        if (q.isEmpty()) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList())
        val ep = JellyfinProto.parseEndpoint(address)
            ?: return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Invalid Jellyfin address")
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (uid, err) = resolveUserId(address, cfg.token)
        if (uid == null) return com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), err)
        val auth = buildAuthHeader(cfg.token)
        val encoded = java.net.URLEncoder.encode(q, "UTF-8")
        val path = "/Users/$uid/Items?SearchTerm=$encoded&Recursive=true&IncludeItemTypes=Movie,Series,Episode,MusicAlbum&Fields=Overview,ProductionYear,RunTimeTicks,CommunityRating,ChildCount&Limit=40"
        val (code, body) = request("GET", path, address = address, token = cfg.token, timeoutMs = 4_500L)
        return when {
            code in 200..299 && body != null ->
                com.nic.lgpower.devices.media.MediaLibraryResult(JellyfinProto.parseLibraryItems(body, ep, auth))
            code == 401 || code == 403 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Check Jellyfin login or API key")
            code < 0 ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Could not reach Jellyfin server")
            else ->
                com.nic.lgpower.devices.media.MediaLibraryResult(emptyList(), "Jellyfin returned HTTP $code")
        }
    }

    fun playLibraryItem(
        item: com.nic.lgpower.devices.media.MediaLibraryItem,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): CommandResult {
        if (!JellyfinProto.isValidSessionId(item.playKey)) return CommandResult.Error("Invalid Jellyfin item ID")
        val cfg = JellyfinProto.decodeAuth(authRaw)
        val (sid, sidRes) = resolveSessionId(address, authRaw, forceRefresh = false)
        if (sid == null || !JellyfinProto.isValidSessionId(sid)) return sidRes
        val query = "?PlayCommand=PlayNow&ItemIds=${item.playKey}"
        var (code, _) = request("POST", "/Sessions/$sid/Playing$query", address = address, token = cfg.token)
        if (code == 404 || code == 400) {
            val (freshSid, freshRes) = resolveSessionId(address, authRaw, forceRefresh = true)
            if (freshSid == null || !JellyfinProto.isValidSessionId(freshSid)) return freshRes
            code = request("POST", "/Sessions/$freshSid/Playing$query", address = address, token = cfg.token).first
        }
        return mapHttpResult(code)
    }

    /** Sets Jellyfin repeat mode: `"RepeatNone"`, `"RepeatAll"`, or `"RepeatOne"`. */
    fun setRepeatMode(
        mode: String,
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): CommandResult = sendGeneralCommand("SetRepeatMode", mapOf("RepeatMode" to mode), address, authRaw)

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

    fun listShortcutOptions(
        address: String = deviceAddress,
        authRaw: String = rawAuth,
    ): Pair<List<com.nic.lgpower.core.DeviceApp>, String?> {
        val secRes = listLibrarySections(address, authRaw)
        if (secRes.items.isNotEmpty()) {
            return com.nic.lgpower.devices.media.MediaLibraryShortcuts.fromSections(secRes.items) to null
        }
        return com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts() to null
    }

    private fun mapHttpResult(code: Int): CommandResult = when {
        code in 200..299 -> CommandResult.Success
        code == 401 || code == 403 -> CommandResult.NeedsPairing
        code == 404 -> CommandResult.Error("Jellyfin player session ended — open Jellyfin on your TV/PC")
        code < 0 -> CommandResult.Error("Could not reach Jellyfin server")
        else -> CommandResult.Error("Jellyfin returned HTTP $code")
    }
}
