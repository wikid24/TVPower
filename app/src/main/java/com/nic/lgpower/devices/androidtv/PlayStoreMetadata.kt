package com.nic.lgpower.devices.androidtv

import com.nic.lgpower.core.network.AppHttp

import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Fetches real app display names and icon URLs from public Google Play Store metadata
 * for Android TV / NVIDIA Shield package names.
 */
internal object PlayStoreMetadata {

    data class Meta(val title: String?, val iconUrl: String?)

    private val cache = ConcurrentHashMap<String, Meta>()

    private val http by lazy {
        AppHttp.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }

    fun fetch(packageName: String): Meta? {
        if (packageName.isBlank() || packageName.contains("://")) return null
        cache[packageName]?.let { return it }

        return runCatching {
            val encoded = URLEncoder.encode(packageName, "UTF-8")
            val req = Request.Builder()
                .url("https://play.google.com/store/apps/details?id=$encoded&hl=en")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val html = com.nic.lgpower.core.network.AppHttp.readBoundedUtf8(resp.body, 512 * 1024) ?: return null
                val meta = parseHtml(html) ?: return null
                cache[packageName] = meta
                meta
            }
        }.getOrNull()
    }

    internal fun parseHtml(html: String): Meta? {
        val rawTitle = extractMeta(html, "og:title")
            ?: extractMeta(html, "twitter:title")
            ?: Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.get(1)
        val cleanTitle = rawTitle
            ?.let(::unescapeHtml)
            ?.replace(Regex("\\s*[-–—]\\s*Apps on Google Play$", RegexOption.IGNORE_CASE), "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Google Play", ignoreCase = true) }

        val rawImage = extractMeta(html, "og:image")
            ?: extractMeta(html, "twitter:image")
        val iconUrl = rawImage?.let(::normalizeIconUrl)

        if (cleanTitle == null && iconUrl == null) return null
        return Meta(cleanTitle, iconUrl)
    }

    private fun extractMeta(html: String, key: String): String? {
        val q = Regex.escape(key)
        val p1 = Regex("""<meta[^>]+(?:property|name)=["']$q["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val p2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$q["']""", RegexOption.IGNORE_CASE)
        return (p1.find(html) ?: p2.find(html))?.groupValues?.get(1)?.trim()
    }

    internal fun normalizeIconUrl(url: String): String {
        val unescaped = unescapeHtml(url)
        return if (unescaped.contains("play-lh.googleusercontent.com")) {
            val base = unescaped.substringBefore("=")
            "$base=s256"
        } else {
            unescaped
        }
    }

    private fun unescapeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}
