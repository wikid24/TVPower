package com.nic.lgpower.devices.webos

import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceShortcutCodec
import com.nic.lgpower.core.TvStore
import java.io.InputStream
import java.util.Locale

/** LG webOS default shortcuts and thin delegation to device-agnostic [AppIconCache]. */
internal object WebOsIconCache {
    fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? =
        AppIconCache.readBounded(stream, maxBytes)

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
            apps.firstOrNull { a -> a !in picked && (a.id.lowercase(Locale.ROOT).contains(w) || a.title.lowercase(Locale.ROOT) == w || a.title.lowercase().startsWith("$w ")) }
                ?.let { picked.add(it) }
        }
        val system = listOf("com.webos.", "com.palm.", "com.lge.", "com.lgsmartplatform")
        apps.filter { a -> a !in picked && system.none { a.id.startsWith(it) } }
            .takeLast(count - picked.size).forEach { picked.add(it) }
        return picked.take(count)
    }
}

internal fun WebOsClient.saveShortcutsImpl(apps: List<DeviceApp>) {
    val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
    prefs.edit().putString(key, DeviceShortcutCodec.serialize(apps)).apply()
}

internal fun WebOsClient.loadShortcutsImpl(): List<DeviceApp> {
    val key = pinnedTarget?.let { TvStore.shortcutsKeyFor(it.id) } ?: TvStore.shortcutsKey(prefs)
    val json = prefs.getString(key, null) ?: return WebOsIconCache.defaultShortcuts()
    return DeviceShortcutCodec.parse(json).ifEmpty { WebOsIconCache.defaultShortcuts() }
}

internal fun WebOsClient.fetchIconImpl(url: String, authHeader: String? = null): android.graphics.Bitmap? =
    AppIconCache.fetchIcon(
        context = context,
        url = url,
        authHeader = authHeader,
        relativeLanOrigin = tvIp.takeIf { it.isNotBlank() }?.let {
            "http://${com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(it)}:3000"
        },
    )

internal fun WebOsClient.cacheIconImpl(appId: String, url: String, authHeader: String? = null): android.graphics.Bitmap? =
    AppIconCache.cacheIcon(
        context = context,
        appId = appId,
        url = url,
        authHeader = authHeader,
        relativeLanOrigin = tvIp.takeIf { it.isNotBlank() }?.let {
            "http://${com.nic.lgpower.core.network.LanHostValidator.formatUrlHost(it)}:3000"
        },
    )

internal fun WebOsClient.loadCachedIconMemoryOnlyImpl(appId: String): android.graphics.Bitmap? =
    AppIconCache.loadCachedIconMemoryOnly(context, appId)

internal fun WebOsClient.loadCachedIconImpl(appId: String): android.graphics.Bitmap? =
    AppIconCache.loadCachedIcon(context, appId)

internal fun WebOsClient.loadCachedColorImpl(appId: String): Int? =
    AppIconCache.loadCachedColor(context, appId)
