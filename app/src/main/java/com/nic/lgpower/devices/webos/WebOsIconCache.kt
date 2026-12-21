package com.nic.lgpower.devices.webos

import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.ui.theme.IconRenderer
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** App icon HTTP fetching, disk/memory caching, LG brand colors, and shortcut helpers. */
internal object WebOsIconCache {
    const val MAX_ICON_BYTES = 2 * 1024 * 1024

    fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private val BRAND_COLORS = mapOf(
        "youtube.leanback.v4"           to 0xFFCC0000.toInt(),
        "youtubemusic.leanback.v4"      to 0xFF9C0A28.toInt(),
        "youtube.kids"                  to 0xFFCC0000.toInt(),
        "netflix"                       to 0xFFAA0A12.toInt(),
        "amazon"                        to 0xFF0073AA.toInt(),
        "com.spotify.tvv2"              to 0xFF157A3C.toInt(),
        "com.spotify.tv"                to 0xFF157A3C.toInt(),
        "com.disney.disneyplus-prod"    to 0xFF0D2D9E.toInt(),
        "com.disney.disneyplus"         to 0xFF0D2D9E.toInt(),
        "com.apple.appletv"             to 0xFF2A2A2A.toInt(),
        "com.hbo.hbonow"               to 0xFF3D1580.toInt(),
        "com.wbd.stream"               to 0xFF3D1580.toInt(),
        "com.hulu.livingroomplus"       to 0xFF0D7A3E.toInt(),
        "tv.twitch"                     to 0xFF5B2DAD.toInt(),
        "com.plexapp.plex"              to 0xFF7A5600.toInt(),
        "io.strem.tv"                   to 0xFF7B2FBE.toInt(),
        "crunchyroll.leanback.v4"       to 0xFFA34D16.toInt(),
        "com.crunchyroll.crunchyroid"   to 0xFFA34D16.toInt(),
        "com.tubitv"                    to 0xFFA33200.toInt(),
        "com.peacocktv.peacockandroid"  to 0xFF00407A.toInt(),
        "com.paramount.plus"            to 0xFF003399.toInt(),
        "com.cbs.paramount"             to 0xFF003399.toInt(),
        "com.discoveryplus.tv"          to 0xFF0047B2.toInt(),
        "com.skyshowtime.skyshowtime"   to 0xFF001F6E.toInt(),
        "com.viaplay.tvapp"             to 0xFF7A003C.toInt(),
        "viaplay.tvapp"                 to 0xFF7A003C.toInt(),
        "com.mb.jellyfin"               to 0xFF005580.toInt(),
        "org.jellyfin.androidtv"        to 0xFF005580.toInt(),
        "drtv.webos"                    to 0xFFAA0000.toInt(),
        "com.drtv.smart"                to 0xFFAA0000.toInt(),
        "com.espn.score_center"         to 0xFF8C0000.toInt(),
        "com.limelight"                 to 0xFF1A4D80.toInt(),
        "org.xbmc.kodi"                 to 0xFF1A3A6B.toInt(),
    )

    fun brandColor(appId: String): Int? = BRAND_COLORS[appId]

    fun defaultShortcuts(): List<DeviceApp> = listOf(
        DeviceApp("youtube.leanback.v4", "YouTube"),
        DeviceApp("netflix", "Netflix"),
    )

    fun pickDefaultShortcuts(apps: List<DeviceApp>, count: Int = 4): List<DeviceApp> {
        val wanted = listOf("youtube", "netflix", "amazon", "prime", "disney", "hbo", "max", "viaplay",
            "spotify", "apple", "plex", "twitch", "tv 2", "dr tv", "skyshowtime", "paramount")
        val picked = mutableListOf<DeviceApp>()
        for (w in wanted) {
            if (picked.size >= count) break
            apps.firstOrNull { a -> a !in picked && (a.id.lowercase().contains(w) || a.title.lowercase() == w || a.title.lowercase().startsWith("$w ")) }
                ?.let { picked.add(it) }
        }
        val system = listOf("com.webos.", "com.palm.", "com.lge.", "com.lgsmartplatform")
        apps.filter { a -> a !in picked && system.none { a.id.startsWith(it) } }
            .takeLast(count - picked.size).forEach { picked.add(it) }
        return picked.take(count)
    }
}

internal fun WebOsClient.saveShortcutsImpl(apps: List<DeviceApp>) {
    val arr = JSONArray()
    apps.forEach { app ->
        arr.put(JSONObject().apply {
            put("id", app.id)
            put("title", app.title)
            if (app.iconUrl != null) put("iconUrl", app.iconUrl)
        })
    }
    val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
    prefs.edit().putString(key, arr.toString()).apply()
}

internal fun WebOsClient.loadShortcutsImpl(): List<DeviceApp> {
    val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
    val json = prefs.getString(key, null) ?: return WebOsIconCache.defaultShortcuts()
    return runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).map {
            val obj = arr.getJSONObject(it)
            DeviceApp(obj.getString("id"), obj.getString("title"), obj.optString("iconUrl").takeIf { s -> s.isNotEmpty() })
        }
    }.getOrElse { WebOsIconCache.defaultShortcuts() }
}


private val publicIconHttpShared by lazy {
    AppHttp.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()
}

internal fun WebOsClient.fetchIconImpl(url: String): android.graphics.Bitmap? = runCatching {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return@runCatching null
    // Some webOS TVs return relative /path icon URLs served by the TV over LAN
    val resolved = if (trimmed.startsWith("/") && tvIp.isNotBlank()) {
        "http://$tvIp:3000$trimmed"
    } else {
        trimmed
    }
    val parsed = java.net.URI(resolved)
    val scheme = parsed.scheme?.lowercase() ?: return@runCatching null
    if (scheme != "http" && scheme != "https") return@runCatching null
    val host = parsed.host?.lowercase() ?: return@runCatching null
    val isLan = LanHostValidator.isPrivateLanHost(host)
    // Upgrade public http:// CDN icon URLs (such as LG's ngfts.lge.com) to HTTPS while
    // keeping verified TLS on public hosts and self-signed TLS only on private LAN TV hosts.
    val requestUrl = if (!isLan && scheme == "http") {
        "https://" + resolved.substring(7)
    } else {
        resolved
    }
    val httpClient = if (isLan) buildClient() else publicIconHttpShared
    httpClient.newCall(Request.Builder().url(requestUrl).build()).execute().use { response ->
        if (!response.isSuccessful) return@runCatching null
        val body = response.body ?: return@runCatching null
        if (body.contentLength() > WebOsIconCache.MAX_ICON_BYTES) return@runCatching null
        val bytes = WebOsIconCache.readBounded(body.byteStream(), WebOsIconCache.MAX_ICON_BYTES) ?: return@runCatching null
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}.getOrNull()

private fun WebOsClient.iconFile(appId: String): java.io.File {
    val safe = appId.replace("..", "_").replace(Regex("[^a-zA-Z0-9._-]"), "_")
    return java.io.File(context.filesDir, "icon_$safe.png")
}

internal fun WebOsClient.cacheIconImpl(appId: String, url: String): android.graphics.Bitmap? {
    val bmp = fetchIconImpl(url) ?: return null
    val file = iconFile(appId)
    runCatching {
        file.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        IconRenderer.putCachedFile(file, bmp)
    }
    runCatching {
        val raw = IconRenderer.extractDominantColor(bmp, fallback = 0xFF333355.toInt())
        val color = android.graphics.Color.rgb(
            (android.graphics.Color.red(raw) * 0.6f).toInt(),
            (android.graphics.Color.green(raw) * 0.6f).toInt(),
            (android.graphics.Color.blue(raw) * 0.6f).toInt()
        )
        prefs.edit().putInt("color_$appId", color).apply()
    }
    return bmp
}

internal fun WebOsClient.loadCachedIconMemoryOnlyImpl(appId: String): android.graphics.Bitmap? =
    IconRenderer.loadCachedFileMemoryOnly(iconFile(appId))

internal fun WebOsClient.loadCachedIconImpl(appId: String): android.graphics.Bitmap? =
    IconRenderer.loadCachedFile(iconFile(appId))

internal fun WebOsClient.loadCachedColorImpl(appId: String): Int? =
    WebOsIconCache.brandColor(appId)
        ?: if (prefs.contains("color_$appId")) prefs.getInt("color_$appId", 0) else null
