package com.nic.lgpower.ui.main

import com.nic.lgpower.ui.main.media.*

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * App shortcut grid rendering, cached per-device containers, and background icon loader
 * extracted from [MainActivity].
 */
internal fun MainActivity.refreshShortcuts() {
    syncPortraitShortcutsForMediaNowPlaying()
    val outer = findViewById<LinearLayout>(R.id.shortcuts_row)
    val activeId = TvStore.activeId(appPrefs) ?: "_default"
    val baseSig = if (kodiMode || plexMode || jellyfinMode) {
        ThemeManager.getActiveVisualSignature(this)
    } else {
        ThemeManager.getActiveBaseThemeSignature(this)
    }
    val style = RemotePrefs.getShortcutStyle(appPrefs)
    val rawShortcuts = when {
        pcCouchMode -> if (wifiPcMode) appPrefs.getString(TvStore.shortcutsKey(appPrefs), "") else ""
        else -> appPrefs.getString(TvStore.shortcutsKey(appPrefs), null) ?: "_defaults"
    }
    val contentSig = "$baseSig|$style|$pcCouchMode|$shieldMode|$samsungMode|$rokuMode|$fireTvMode|$vizioMode|$sonyMode|$kodiMode|$plexMode|$jellyfinMode|$rawShortcuts"

    // Hide any other device's cached shortcut container without destroying its views
    for (i in 0 until outer.childCount) {
        outer.getChildAt(i).visibility = View.GONE
    }
    cachedShortcutGroups[activeId]?.let { (sig, cachedView) ->
        if (sig == contentSig) {
            cachedView.visibility = View.VISIBLE
            if (!pendingShortcutIcons[activeId].isNullOrEmpty()) {
                val targetPx = ((if (pcCouchMode) 38 else 44) * resources.displayMetrics.density).toInt().coerceAtLeast(84)
                loadMissingShortcutIcons(
                    deviceId = activeId,
                    targetPx = targetPx,
                    isCouch = pcCouchMode,
                    isShield = shieldMode,
                    isSamsung = samsungMode,
                    isRoku = rokuMode,
                    fallbackBg = ThemeManager.getActiveTheme(this).circleBtnBg,
                )
            }
            return
        }
        outer.removeView(cachedView)
        cachedShortcutGroups.remove(activeId)
        pendingShortcutIcons.remove(activeId)
    }

    val activeDev = TvStore.active(appPrefs)
    val shortcuts = when {
        pcCouchMode -> if (wifiPcMode && activeDev != null) {
            com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(activeDev)?.loadShortcuts(this, activeDev).orEmpty()
        } else {
            emptyList()
        }
        activeDev != null -> {
            val loaded = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(activeDev)?.loadShortcuts(this, activeDev).orEmpty()
            if (shieldMode || fireTvMode) ShieldAdbClient.seedAppColors(appPrefs, loaded)
            loaded
        }
        else -> webOsClient.loadShortcuts()
    }
    if (shortcuts.isEmpty()) return

    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    outer.addView(container)
    cachedShortcutGroups[activeId] = contentSig to container

    val density = resources.displayMetrics.density
    val theme = ThemeManager.getActiveTheme(this)
    val useIcons = style == RemotePrefs.STYLE_ICONS
    val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val compactSingleRow = pcCouchMode || isLandscape

    fun launchShortcut(app: DeviceApp) {
        val libSectionId = com.nic.lgpower.devices.media.MediaLibraryShortcuts.parseSectionId(app.id)
        if (libSectionId != null && (plexMode || jellyfinMode || kodiMode)) {
            showMediaLibrarySheet(initialSectionId = libSectionId)
            return
        }
        if (isDemoActive()) {
            showDemoAction("Launch ${app.title}")
            return
        }
        if (pcCouchMode) {
            if (!wifiPc.isConnected()) {
                Toast.makeText(this, getString(R.string.pc_not_connected_wifi), Toast.LENGTH_SHORT).show()
            } else {
                maybeAutoSwitchLinkedTvOnInput()
                wifiPc.launchApp(app.id)
            }
            return
        }
        if (shieldMode) {
            if (!androidTvMode && !app.id.contains("://") && !shieldClient.isServicePaired()) {
                promptShieldMousePairing { sendCommand { shieldClient.launchApp(app.id) } }
            } else {
                sendCommand { shieldClient.launchApp(app.id) }
            }
            return
        }
        if (samsungMode) {
            val gen = switchGeneration
            AppExecutors.io {
                if (!tvConnected) {
                    samsungClient.sendWakeOnLan()
                    runCatching { Thread.sleep(2500) }
                }
                if (switchGeneration != gen) return@io
                val res = samsungClient.launchApp(app.id)
                if (res is com.nic.lgpower.core.CommandResult.Error) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            return
        }
        if (lgMode) {
            val gen = ++wakeHomeGen
            AppExecutors.io {
                if (tvIsOn()) webOsClient.launchApp(app.id) else wakeTv(gen) { webOsClient.launchApp(app.id) }
            }
            return
        }
        val dev = TvStore.active(appPrefs) ?: return
        sendCommand {
            val outcome = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(dev)
                ?.launchApp(this, appPrefs, dev, app.id, app.title)
            if (outcome == null || outcome.ok) com.nic.lgpower.core.CommandResult.Success
            else com.nic.lgpower.core.CommandResult.Error(outcome.message ?: getString(R.string.main_launch_named_failed_fmt, app.title))
        }
    }

    if (useIcons) {
        val iconSize = ((if (compactSingleRow) 38 else 44) * density).toInt()
        val itemWidth = ((if (compactSingleRow) 62 else 68) * density).toInt()
        val gap = (8 * density).toInt()
        val rowGap = (8 * density).toInt()
        // PC Couch Mode and landscape stay strictly one compact horizontal row (scrollable if many apps)
        val perRow = when {
            compactSingleRow -> shortcuts.size.coerceAtLeast(1)
            shortcuts.size <= 4 -> shortcuts.size
            else -> (shortcuts.size + 1) / 2
        }
        val chunks = shortcuts.chunked(perRow.coerceAtLeast(1))
        val missing = ArrayList<Pair<DeviceApp, ImageView>>()

        chunks.forEachIndexed { rowIndex, chunk ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { if (rowIndex > 0) it.topMargin = rowGap }
            }

            chunk.forEachIndexed { colIndex, app ->
                val libSectionId = com.nic.lgpower.devices.media.MediaLibraryShortcuts.parseSectionId(app.id)
                val pillColor = AppIconCache.loadCachedColor(this, app.id) ?: theme.circleBtnBg
                val iv = ImageView(this).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }

                if (libSectionId != null) {
                    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
                    val keyLower = libSectionId.lowercase(java.util.Locale.ROOT)
                    val titleLower = app.title.lowercase(java.util.Locale.ROOT)
                    val iconRes = when {
                        keyLower == "recent" || titleLower.contains("recent") -> R.drawable.ic_replay
                        keyLower == "music" || titleLower.contains("music") || titleLower.contains("audio") || titleLower.contains("album") -> R.drawable.ic_media
                        keyLower in setOf("shows", "tv", "tvshows") || titleLower.contains("show") || titleLower.contains("series") || titleLower.contains("tv") -> R.drawable.ic_apps
                        else -> R.drawable.ic_library
                    }
                    iv.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    val pad = (iconSize * 0.25f).toInt().coerceAtLeast((9 * density).toInt())
                    iv.setPadding(pad, pad, pad, pad)
                    iv.setImageResource(iconRes)
                    iv.imageTintList = android.content.res.ColorStateList.valueOf(accent)
                    iv.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(theme.circleBtnBg)
                    }
                } else {
                    iv.scaleType = ImageView.ScaleType.FIT_CENTER
                    val cached = if (pcCouchMode) wifiPc.loadCachedAppIconMemoryOnly(app.id) else AppIconCache.loadCachedIconMemoryOnly(this, app.id)
                    if (cached != null) {
                        iv.setImageBitmap(
                            if (pcCouchMode) IconRenderer.toPcShortcutCircle(cached, pillColor, iconSize.coerceAtLeast(84), cacheKey = app.id)
                            else IconRenderer.toCircle(cached, cacheKey = app.id),
                        )
                    } else {
                        iv.setImageBitmap(IconRenderer.makeLetterCircle(app.title, pillColor, iconSize.coerceAtLeast(84)))
                        missing.add(app to iv)
                    }
                }

                val label = TextView(this).apply {
                    text = app.title
                    textSize = 10.5f
                    setTextColor(theme.secondaryText)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding((2 * density).toInt(), 0, (2 * density).toInt(), 0)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.topMargin = (3 * density).toInt() }
                }

                val itemCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    contentDescription = app.title
                    isClickable = true
                    isFocusable = true
                    setPadding(0, (2 * density).toInt(), 0, (2 * density).toInt())
                    setRipple(this, rippleColor(theme), 12f)
                    setOnTouchListener { v, event ->
                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(70).start()
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                        }
                        false
                    }
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        launchShortcut(app)
                    }
                    addView(iv, LinearLayout.LayoutParams(iconSize, iconSize))
                    addView(label)
                }

                val params = LinearLayout.LayoutParams(itemWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
                if (colIndex > 0) params.marginStart = gap
                row.addView(itemCol, params)
            }

            if (compactSingleRow) {
                val hScroll = HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = true
                    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                }
                hScroll.addView(
                    row,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
                container.addView(hScroll)
            } else {
                container.addView(row)
            }
        }

        if (missing.isNotEmpty()) {
            pendingShortcutIcons[activeId] = missing
            loadMissingShortcutIcons(
                deviceId = activeId,
                targetPx = iconSize.coerceAtLeast(84),
                isCouch = pcCouchMode,
                isShield = shieldMode,
                isSamsung = samsungMode,
                isRoku = rokuMode,
                fallbackBg = theme.circleBtnBg,
            )
        } else {
            pendingShortcutIcons.remove(activeId)
        }
        return
    }

    val gap = (8 * density).toInt()
    val rowHeight = ((if (compactSingleRow) 40 else 52) * density).toInt()

    // PC Couch Mode and landscape stay strictly one compact horizontal row (scrollable when many apps are pinned)
    val perRow = when {
        compactSingleRow -> shortcuts.size.coerceAtLeast(1)
        shortcuts.size <= 2 -> shortcuts.size
        else -> (shortcuts.size + 1) / 2
    }
    val chunks = shortcuts.chunked(perRow.coerceAtLeast(1))

    chunks.forEachIndexed { rowIndex, chunk ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (compactSingleRow) Gravity.CENTER else Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, rowHeight,
            ).also { if (rowIndex > 0) it.topMargin = gap }
        }

        chunk.forEachIndexed { colIndex, app ->
            val pillColor = AppIconCache.loadCachedColor(this, app.id) ?: theme.circleBtnBg
            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = (if (compactSingleRow) 12 else 16) * density
                setColor(pillColor)
            }

            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = pillBg
                isClickable = true
                isFocusable = true
                if (compactSingleRow) {
                    val padH = (12 * density).toInt()
                    setPadding(padH, 0, padH, 0)
                }
                setRipple(this, rippleColor(theme), if (compactSingleRow) 12f else 16f)
                setOnTouchListener { v, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70).start()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                    }
                    false
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    launchShortcut(app)
                }
            }

            val label = TextView(this).apply {
                text = app.title
                textSize = if (compactSingleRow || perRow >= 3) 12.5f else 14f
                setTextColor(com.nic.lgpower.ui.theme.ColorUtil.contrastText(pillColor))
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            item.addView(label)

            val params = if (compactSingleRow) {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, rowHeight)
            } else {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            }
            if (colIndex > 0) params.marginStart = gap
            row.addView(item, params)
        }

        if (compactSingleRow) {
            val hScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                isFillViewport = true
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    rowHeight,
                )
            }
            hScroll.addView(
                row,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    rowHeight,
                ),
            )
            container.addView(hScroll)
        } else {
            container.addView(row)
        }
    }
}

internal fun MainActivity.loadMissingShortcutIcons(
    deviceId: String,
    targetPx: Int,
    isCouch: Boolean,
    isShield: Boolean,
    isSamsung: Boolean,
    isRoku: Boolean,
    fallbackBg: Int,
) {
    val snapshot = pendingShortcutIcons[deviceId]?.toList() ?: return
    if (snapshot.isEmpty()) return
    if (!shortcutIconLoadInFlight.add(deviceId)) return
    val gen = switchGeneration

    val isKodiSnap = kodiMode
    val isLgSnap = lgMode
    val kodiAuthSnap = if (isKodiSnap) kodiClient.authHeader() else null
    val lanOriginSnap = when {
        isKodiSnap -> kodiClient.endpointOrigin()
        isLgSnap -> webOsClient.tvIp.takeIf { it.isNotBlank() }?.let { "http://$it:3000" }
        else -> null
    }
    val rokuIpSnap = if (isRoku) TvStore.active(appPrefs)?.ip?.takeIf { it.isNotBlank() } else null

    AppExecutors.io {
        try {
            if (isCouch) {
                snapshot.forEach { pair ->
                    val (app, iv) = pair
                    val bmp = wifiPc.loadCachedAppIcon(app.id) ?: wifiPc.fetchAppIcon(app.id) ?: return@forEach
                    val circle = IconRenderer.toPcShortcutCircle(bmp, fallbackBg, targetPx, cacheKey = app.id)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            iv.setImageBitmap(circle)
                            pendingShortcutIcons[deviceId]?.remove(pair)
                        }
                    }
                }
                return@io
            }
            // 1. Decode any disk-cached icons off the UI thread first before hitting the network
            val stillMissing = ArrayList<Pair<DeviceApp, ImageView>>()
            snapshot.forEach { pair ->
                val (app, iv) = pair
                val diskBmp = AppIconCache.loadCachedIcon(this, app.id)
                if (diskBmp != null) {
                    val circle = IconRenderer.toCircle(diskBmp, cacheKey = app.id, maxSizePx = 144)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            iv.setImageBitmap(circle)
                            pendingShortcutIcons[deviceId]?.remove(pair)
                        }
                    }
                } else {
                    stillMissing.add(pair)
                }
            }
            if (stillMissing.isEmpty() || isSamsung) return@io

            // 2. Try saved iconUrl first; if missing or stale (e.g. TV IP changed or backup restored),
            //    refresh launch points from the TV/Kodi once and retry with the fresh URL.
            val lookupLock = Any()
            var freshTvIconUrls: Map<String, String?>? = null
            fun lookupFreshTvUrl(appId: String): String? = synchronized(lookupLock) {
                if (switchGeneration != gen) return@synchronized null
                if (freshTvIconUrls == null) {
                    val (allTvApps, _) = webOsClient.listApps()
                    freshTvIconUrls = allTvApps.associate { it.id to it.iconUrl }
                }
                freshTvIconUrls?.get(appId)
            }
            var freshKodiIconUrls: Map<String, String?>? = null
            fun lookupFreshKodiUrl(appId: String): String? = synchronized(lookupLock) {
                if (switchGeneration != gen) return@synchronized null
                if (freshKodiIconUrls == null) {
                    val (allAddons, _) = kodiClient.listAddons()
                    freshKodiIconUrls = allAddons.associate { it.id to it.iconUrl }
                }
                freshKodiIconUrls?.get(appId)
            }
            var freshShieldIconUrls: Map<String, String?>? = null
            fun lookupFreshShieldUrl(appId: String): String? = synchronized(lookupLock) {
                if (switchGeneration != gen || !shieldMode) return@synchronized null
                if (freshShieldIconUrls == null) {
                    val allShieldApps = if (!androidTvMode && shieldClient.isServicePaired()) {
                        shieldClient.listApps()
                    } else {
                        emptyList()
                    }
                    freshShieldIconUrls = allShieldApps.associate { it.id to it.iconUrl }
                }
                freshShieldIconUrls?.get(appId)
            }

            AppExecutors.runParallel(stillMissing, timeoutMs = 15_000L) { pair ->
                val (app, iv) = pair
                var bmp = app.iconUrl?.takeIf { it.isNotBlank() }?.let { AppIconCache.cacheIcon(this, app.id, it, kodiAuthSnap, lanOriginSnap) }
                if (bmp == null) {
                    val freshUrl = when {
                        isRoku -> rokuIpSnap?.let { RokuProto.iconUrl(it, app.id) }
                        isShield -> lookupFreshShieldUrl(app.id)
                        isKodiSnap -> lookupFreshKodiUrl(app.id)
                        isLgSnap -> lookupFreshTvUrl(app.id)
                        else -> null
                    }
                    if (!freshUrl.isNullOrBlank() && freshUrl != app.iconUrl) {
                        bmp = AppIconCache.cacheIcon(this, app.id, freshUrl, kodiAuthSnap, lanOriginSnap)
                    }
                }
                if (bmp != null) {
                    val circle = IconRenderer.toCircle(bmp, cacheKey = app.id, maxSizePx = 144)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            iv.setImageBitmap(circle)
                            pendingShortcutIcons[deviceId]?.remove(pair)
                        }
                    }
                }
            }
        } finally {
            shortcutIconLoadInFlight.remove(deviceId)
        }
    }
}
