package com.nic.lgpower.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.ui.theme.IconRenderer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.Request
import java.util.Locale

/**
 * Device-agnostic app & add-on icon HTTP fetcher, disk/memory cache, and dominant/brand color
 * store shared across all remote ecosystems (LG webOS, Samsung, Roku, Android TV, Shield,
 * Fire TV, Vizio, Sony Bravia, Kodi, and Wi-Fi PC).
 */
object AppIconCache {

    const val MAX_ICON_BYTES = 2 * 1024 * 1024

    private val publicIconHttpShared by lazy {
        AppHttp.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                if (LanHostValidator.isPrivateLanHost(req.url.host)) {
                    throw java.io.IOException("Blocked redirect from public icon URL to private LAN host")
                }
                chain.proceed(req)
            }
            .build()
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
        "com.hbo.hbonow"                to 0xFF3D1580.toInt(),
        "com.wbd.stream"                to 0xFF3D1580.toInt(),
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

    fun iconFile(context: Context, appId: String): File {
        val safe = appId.replace("..", "_").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(context.applicationContext.filesDir, "icon_$safe.png")
    }

    /**
     * Fetches an app/add-on icon bitmap from a public HTTPS CDN or private LAN host.
     * Optional [authHeader] (e.g. Kodi HTTP Basic Auth) is attached strictly on verified private LAN hosts.
     */
    fun fetchIcon(
        context: Context,
        url: String,
        authHeader: String? = null,
        relativeLanOrigin: String? = null,
    ): Bitmap? = runCatching {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return@runCatching null
        val resolved = if (trimmed.startsWith("/") && !relativeLanOrigin.isNullOrBlank()) {
            "${relativeLanOrigin.trimEnd('/')}$trimmed"
        } else {
            trimmed
        }
        val parsed = URI(resolved)
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return@runCatching null
        if (scheme != "http" && scheme != "https") return@runCatching null
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return@runCatching null
        val isLan = LanHostValidator.isPrivateLanHost(host)
        val requestUrl = if (!isLan && scheme == "http") {
            "https://" + resolved.substring(7)
        } else {
            resolved
        }
        val httpClient = if (isLan) {
            AppHttp.lanClientFor(
                context = context.applicationContext,
                targetIp = host,
                trustAll = true,
                connectTimeoutMs = 6_000L,
                readTimeoutMs = 10_000L,
            ).newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        } else {
            publicIconHttpShared
        }
        val reqBuilder = Request.Builder().url(requestUrl)
        if (isLan && !authHeader.isNullOrBlank()) {
            // Attach Basic Auth only when the target URL matches the authenticated device's own origin
            val originUri = relativeLanOrigin?.let { runCatching { URI(it) }.getOrNull() }
            val sameOrigin = originUri == null || (
                originUri.host.equals(host, ignoreCase = true) &&
                    originUri.scheme.equals(scheme, ignoreCase = true) &&
                    originUri.port == parsed.port
                )
            if (sameOrigin) {
                reqBuilder.header("Authorization", authHeader)
            }
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) return@runCatching null
            val body = response.body ?: return@runCatching null
            if (body.contentLength() > MAX_ICON_BYTES) return@runCatching null
            val bytes = readBounded(body.byteStream(), MAX_ICON_BYTES) ?: return@runCatching null
            decodeBoundedBitmap(bytes, maxDimPx = 512)
        }
    }.getOrNull()

    private fun decodeBoundedBitmap(bytes: ByteArray, maxDimPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w > 8192 || h > 8192) return null
        var sample = 1
        while (w / sample > maxDimPx || h / sample > maxDimPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    fun cacheIcon(
        context: Context,
        appId: String,
        url: String,
        authHeader: String? = null,
        relativeLanOrigin: String? = null,
    ): Bitmap? {
        val appCtx = context.applicationContext
        val bmp = fetchIcon(appCtx, url, authHeader, relativeLanOrigin) ?: return null
        val file = iconFile(appCtx, appId)
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.${Thread.currentThread().id}.tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            IconRenderer.putCachedFile(file, bmp)
        }
        runCatching {
            val raw = IconRenderer.extractDominantColor(bmp, fallback = 0xFF333355.toInt())
            val color = Color.rgb(
                (Color.red(raw) * 0.6f).toInt(),
                (Color.green(raw) * 0.6f).toInt(),
                (Color.blue(raw) * 0.6f).toInt(),
            )
            AppPrefs.get(appCtx).edit().putInt("color_$appId", color).apply()
        }
        return bmp
    }

    fun loadCachedIconMemoryOnly(context: Context, appId: String): Bitmap? =
        IconRenderer.loadCachedFileMemoryOnly(iconFile(context, appId))

    fun loadCachedIcon(context: Context, appId: String): Bitmap? =
        IconRenderer.loadCachedFile(iconFile(context, appId))

    fun loadCachedColor(context: Context, appId: String): Int? {
        brandColor(appId)?.let { return it }
        val prefs = AppPrefs.get(context)
        return if (prefs.contains("color_$appId")) prefs.getInt("color_$appId", 0) else null
    }
}
