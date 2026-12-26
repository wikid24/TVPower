package com.nic.lgpower.ui.main

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DemoMode
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.devices.media.MediaItemKind
import com.nic.lgpower.devices.media.MediaLibraryDemoData
import com.nic.lgpower.devices.media.MediaLibraryItem
import com.nic.lgpower.devices.media.MediaLibraryResult
import com.nic.lgpower.devices.media.MediaLibrarySection
import com.nic.lgpower.devices.plex.PlexClient
import com.nic.lgpower.devices.plex.PlexProto
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import okhttp3.Request
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-App Media Library Browser bottom sheet for Kodi, Plex, and Jellyfin.
 *
 * Lets users browse Movies, TV Shows (Show -> Season -> Episode drill-down), Recent items,
 * and Music with local LAN poster thumbnails, live search, detail preview, and 1-tap playback
 * directly on the active Kodi, Plex, or Jellyfin player.
 */

private const val MAX_POSTER_CACHE_KB = 4 * 1024
private const val MAX_POSTER_BYTES = 2 * 1024 * 1024

private val posterExecutor = java.util.concurrent.Executors.newFixedThreadPool(4) { r ->
    Thread(r, "tvpower-poster").apply { isDaemon = true }
}

private val mediaPosterCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(MAX_POSTER_CACHE_KB) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
}

internal fun MainActivity.loadLanPosterAsync(
    imageView: ImageView,
    url: String?,
    authHeader: String?,
    plexToken: String?,
) {
    imageView.tag = url
    if (url.isNullOrBlank()) return
    mediaPosterCache.get(url)?.let { cached ->
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.imageTintList = null
        imageView.setImageBitmap(cached)
        return
    }
    val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return
    if (!LanHostValidator.isPrivateLanHost(host)) return
    val appCtx = applicationContext
    val actRef = WeakReference(this)
    val ivRef = WeakReference(imageView)
    posterExecutor.execute {
        if (ivRef.get()?.tag != url) return@execute
        val bytes = runCatching {
            val rb = Request.Builder().url(url).get()
            if (!authHeader.isNullOrBlank()) rb.header("Authorization", authHeader)
            if (!plexToken.isNullOrBlank()) rb.header("X-Plex-Token", plexToken)
            val isHttps = url.startsWith("https://", ignoreCase = true)
            AppHttp.lanClientFor(
                context = appCtx,
                targetIp = host,
                trustAll = isHttps,
                connectTimeoutMs = 3_000L,
                readTimeoutMs = 4_000L,
            ).newCall(rb.build()).execute().use { resp ->
                if (!resp.isSuccessful) null
                else AppHttp.readBoundedBytes(resp.body, MAX_POSTER_BYTES)
            }
        }.getOrNull() ?: return@execute
        val bmp = decodeSampledPoster(bytes) ?: return@execute
        mediaPosterCache.put(url, bmp)
        val act = actRef.get() ?: return@execute
        act.runOnUiThread {
            if (act.isFinishing || act.isDestroyed) return@runOnUiThread
            val iv = ivRef.get() ?: return@runOnUiThread
            if (iv.tag == url) {
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                iv.imageTintList = null
                iv.setImageBitmap(bmp)
            }
        }
    }
}

private fun decodeSampledPoster(bytes: ByteArray): Bitmap? = runCatching {
    val reqWidth = 220
    val reqHeight = 330
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
    var inSampleSize = 1
    if (opts.outHeight > reqHeight || opts.outWidth > reqWidth) {
        val halfH = opts.outHeight / 2
        val halfW = opts.outWidth / 2
        while (halfH / inSampleSize >= reqHeight || halfW / inSampleSize >= reqWidth) {
            inSampleSize *= 2
        }
    }
    val decodeOpts = BitmapFactory.Options().apply {
        this.inSampleSize = inSampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
}.getOrNull()

internal fun MainActivity.showMediaLibrarySheet(initialSectionId: String? = null) {
    if (activeMediaLibraryDialog?.isShowing == true) return
    val activeDev = TvStore.active(appPrefs) ?: return
    if (!TvStore.isKodi(activeDev) && !TvStore.isPlex(activeDev) && !TvStore.isJellyfin(activeDev)) return

    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val onAccent = ColorUtil.contrastText(accent)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val isDemo = DemoMode.isDemoDevice(activeDev)
    val isPlex = TvStore.isPlex(activeDev)
    val isKodi = TvStore.isKodi(activeDev)
    val isJellyfin = TvStore.isJellyfin(activeDev)
    val ecosystemLabel = when {
        isKodi -> "Kodi"
        isPlex -> "Plex"
        else -> "Jellyfin"
    }

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 16,
        bottomPaddingDp = 16,
        defaultHeightFraction = 0.36f,
    )
    val root = sheet.sheetRoot

    val loadGen = AtomicInteger(0)
    val searchHandler = Handler(Looper.getMainLooper())
    var pendingSearch: Runnable? = null

    data class NavFrame(
        val title: String,
        val container: MediaLibraryItem?,
        val detailItem: MediaLibraryItem? = null,
        val serverSetup: Boolean = false,
    )

    val navStack = ArrayDeque<NavFrame>()
    var sections: List<MediaLibrarySection> = emptyList()
    var activeSectionId: String? = null
    var activeSearchQuery = ""

    // ─── Header Row ──────────────────────────────────────────────────────────────
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(10) }
    }
    val backBtn = TextView(this).apply {
        text = "←"
        textSize = 18f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        gravity = Gravity.CENTER
        contentDescription = getString(R.string.media_lib_back)
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.surfaceBg)
        }
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(8) }
    }
    val titleView = TextView(this).apply {
        text = getString(R.string.media_lib_title_fmt, ecosystemLabel)
        textSize = 16.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val serverBtn = TextView(this).apply {
        text = getString(R.string.media_lib_server_btn)
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        gravity = Gravity.CENTER
        setPadding(dp(11), dp(6), dp(11), dp(6))
        isClickable = true
        isFocusable = true
        visibility = if (isPlex && !isDemo) View.VISIBLE else View.GONE
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 99f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(8) }
    }
    val closeBtn = TextView(this).apply {
        text = "✕"
        textSize = 15f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.secondaryText)
        gravity = Gravity.CENTER
        contentDescription = getString(R.string.common_close)
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.surfaceBg)
        }
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        setOnClickListener { sheet.dialog.dismiss() }
    }
    headerRow.addView(backBtn)
    headerRow.addView(titleView)
    headerRow.addView(serverBtn)
    headerRow.addView(closeBtn)
    root.addView(headerRow)

    // ─── Search Row ──────────────────────────────────────────────────────────────
    val searchRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(2), dp(8), dp(2))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(42),
        ).apply { bottomMargin = dp(10) }
    }
    val searchInput = EditText(this).apply {
        hint = getString(R.string.media_lib_search_hint)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x99))
        setTextColor(theme.primaryText)
        textSize = 13.5f
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
    }
    val clearSearchBtn = TextView(this).apply {
        text = "✕"
        textSize = 13f
        setTextColor(theme.secondaryText)
        gravity = Gravity.CENTER
        contentDescription = getString(R.string.media_lib_clear_search)
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
    }
    searchRow.addView(searchInput)
    searchRow.addView(clearSearchBtn)
    root.addView(searchRow)

    // ─── Section Tabs ────────────────────────────────────────────────────────────
    val sectionsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val sectionsScroll = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(sectionsRow)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(10) }
    }
    root.addView(sectionsScroll)

    // ─── Scrollable Content Host ─────────────────────────────────────────────────
    val contentContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val bodyHeight = sheet.defaultHeightPx.coerceAtLeast(dp(240))
    val bodyScroll = ScrollView(this).apply {
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = true
        addView(contentContainer)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            bodyHeight,
        )
    }
    root.addView(bodyScroll)

    // ─── Helpers to render states ────────────────────────────────────────────────
    fun syncChromeVisibility() {
        val top = navStack.lastOrNull()
        backBtn.visibility = if (navStack.isNotEmpty()) View.VISIBLE else View.GONE
        titleView.text = top?.title ?: getString(R.string.media_lib_title_fmt, ecosystemLabel)
        val atRoot = navStack.isEmpty()
        searchRow.visibility = if (atRoot) View.VISIBLE else View.GONE
        sectionsScroll.visibility = if (atRoot && activeSearchQuery.isBlank() && sections.isNotEmpty()) View.VISIBLE else View.GONE
    }

    fun showLoading(msg: String = getString(R.string.media_lib_loading)) {
        contentContainer.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(48), dp(16), dp(48))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        box.addView(ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(accent)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { bottomMargin = dp(12) }
        })
        box.addView(TextView(this).apply {
            text = msg
            textSize = 13.5f
            setTextColor(theme.secondaryText)
            gravity = Gravity.CENTER
        })
        contentContainer.addView(box)
    }

    fun showMessage(msg: String, retryAction: (() -> Unit)? = null) {
        contentContainer.removeAllViews()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(44), dp(20), dp(44))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        box.addView(TextView(this).apply {
            text = msg
            textSize = 14f
            setTextColor(theme.secondaryText)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        })
        if (retryAction != null) {
            box.addView(TextView(this).apply {
                text = getString(R.string.media_lib_retry)
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(onAccent)
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(10), dp(20), dp(10))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 99f * d
                    setColor(accent)
                }
                setOnClickListener { retryAction() }
            })
        }
        contentContainer.addView(box)
    }

    fun playItem(item: MediaLibraryItem) {
        if (isDemo) {
            val durMs = (item.runtimeMinutes ?: 90).toLong() * 60_000L
            renderMediaNowPlaying(
                com.nic.lgpower.devices.media.MediaNowPlaying(
                    title = item.title,
                    subtitle = item.subtitle.ifBlank { item.year?.toString().orEmpty() },
                    playing = true,
                    positionMs = 0L,
                    durationMs = durMs,
                    canSeek = true,
                    mediaType = if (item.kind == MediaItemKind.ALBUM || item.kind == MediaItemKind.TRACK) "music" else "video",
                ),
            )
            Toast.makeText(this, getString(R.string.media_lib_playing_fmt, item.title, activeDev.name), Toast.LENGTH_SHORT).show()
            sheet.dialog.dismiss()
            return
        }
        maybeAutoSwitchLinkedTvOnInput()
        Toast.makeText(this, getString(R.string.media_lib_playing_fmt, item.title, activeDev.name), Toast.LENGTH_SHORT).show()
        AppExecutors.io {
            val res: CommandResult = when {
                isKodi -> kodiClient.playLibraryItem(item, activeDev.ip, activeDev.clientKey)
                isPlex -> plexClient.playLibraryItem(activeDev.id, item, activeDev.ip, activeDev.clientKey)
                isJellyfin -> jellyfinClient.playLibraryItem(item, activeDev.ip, activeDev.clientKey)
                else -> CommandResult.Error("Unsupported")
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (res) {
                    is CommandResult.Success -> if (sheet.dialog.isShowing) sheet.dialog.dismiss()
                    is CommandResult.NeedsPairing ->
                        Toast.makeText(this, getString(R.string.status_pairing_retry), Toast.LENGTH_SHORT).show()
                    is CommandResult.Error ->
                        Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun buildMetaLine(item: MediaLibraryItem): String = buildList {
        if (item.seasonNumber != null && item.episodeNumber != null) {
            add(getString(R.string.media_lib_episode_code_fmt, item.seasonNumber, item.episodeNumber))
        }
        if (item.subtitle.isNotBlank()) add(item.subtitle)
        item.year?.let { add(it.toString()) }
        item.runtimeMinutes?.let { add(getString(R.string.media_lib_runtime_fmt, it)) }
        item.rating?.let { add("★ $it") }
    }.joinToString(" · ")

    fun placeholderIconFor(kind: MediaItemKind): Int = when (kind) {
        MediaItemKind.ALBUM, MediaItemKind.TRACK -> R.drawable.ic_media
        else -> R.drawable.ic_library
    }

    lateinit var loadCurrentView: () -> Unit
    lateinit var renderPlexServerSetup: (String?) -> Unit

    fun showItemDetail(item: MediaLibraryItem) {
        navStack.addLast(NavFrame(title = item.title, container = null, detailItem = item))
        syncChromeVisibility()
        contentContainer.removeAllViews()
        bodyScroll.scrollTo(0, 0)

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(4), dp(4), dp(4), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val posterFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor(theme.surfaceBg)
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(106), dp(156)).apply { marginEnd = dp(14) }
        }
        val posterIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(placeholderIconFor(item.kind))
            imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x88))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        posterFrame.addView(posterIv)
        loadLanPosterAsync(posterIv, item.posterUrl, item.authHeader, item.plexToken)
        topRow.addView(posterFrame)

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(TextView(this).apply {
            text = item.title
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
        })
        val meta = buildMetaLine(item)
        if (meta.isNotEmpty()) {
            infoCol.addView(TextView(this).apply {
                text = meta
                textSize = 13f
                setTextColor(theme.secondaryText)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(12) }
            })
        }
        infoCol.addView(TextView(this).apply {
            text = getString(R.string.media_lib_play_on_fmt, activeDev.name)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onAccent)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(11), dp(16), dp(11))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * d
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                playItem(item)
            }
        })
        topRow.addView(infoCol)
        contentContainer.addView(topRow)

        if (item.overview.isNotBlank()) {
            contentContainer.addView(TextView(this).apply {
                text = item.overview
                textSize = 13.5f
                setLineSpacing(dp(3).toFloat(), 1f)
                setTextColor(ColorUtil.withAlpha(theme.primaryText, 0xCC))
                setPadding(dp(4), dp(4), dp(4), dp(16))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            })
        }
    }

    fun renderItems(items: List<MediaLibraryItem>) {
        contentContainer.removeAllViews()
        bodyScroll.scrollTo(0, 0)
        if (items.isEmpty()) {
            showMessage(getString(R.string.media_lib_empty))
            return
        }
        items.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * d
                    setColor(theme.surfaceBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
            }

            val thumbFrame = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 9f * d
                    setColor(ColorUtil.withAlpha(theme.windowBg, 0xAA))
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(dp(50), dp(72)).apply { marginEnd = dp(12) }
            }
            val thumbIv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER
                setImageResource(placeholderIconFor(item.kind))
                imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x80))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }
            thumbFrame.addView(thumbIv)
            loadLanPosterAsync(thumbIv, item.posterUrl, item.authHeader, item.plexToken)
            card.addView(thumbFrame)

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this).apply {
                text = item.title
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            val meta = buildMetaLine(item)
            if (meta.isNotEmpty()) {
                textCol.addView(TextView(this).apply {
                    text = meta
                    textSize = 12f
                    setTextColor(theme.secondaryText)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(2) }
                })
            }
            if (item.overview.isNotBlank()) {
                textCol.addView(TextView(this).apply {
                    text = item.overview
                    textSize = 11.5f
                    setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xB8))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(3) }
                })
            }
            card.addView(textCol)

            if (item.kind.isContainer) {
                card.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    imageTintList = ColorStateList.valueOf(theme.secondaryText)
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(8) }
                })
                card.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    navStack.addLast(NavFrame(title = item.title, container = item))
                    loadCurrentView()
                }
            } else {
                val quickPlay = TextView(this).apply {
                    text = "▶"
                    textSize = 14f
                    setTextColor(onAccent)
                    gravity = Gravity.CENTER
                    contentDescription = getString(R.string.media_lib_play_on_fmt, activeDev.name)
                    isClickable = true
                    isFocusable = true
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(accent)
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(10) }
                    setOnClickListener { v ->
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        playItem(item)
                    }
                }
                card.addView(quickPlay)
                card.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    showItemDetail(item)
                }
            }
            contentContainer.addView(card)
        }
    }

    fun renderSectionsBar() {
        sectionsRow.removeAllViews()
        sections.forEachIndexed { idx, sec ->
            val selected = sec.id == activeSectionId
            val pill = TextView(this).apply {
                text = sec.title
                textSize = 12.5f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) onAccent else theme.primaryText)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 99f * d
                    if (selected) {
                        setColor(accent)
                    } else {
                        setColor(theme.surfaceBg)
                        setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { if (idx > 0) marginStart = dp(8) }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (activeSectionId != sec.id) {
                        activeSectionId = sec.id
                        renderSectionsBar()
                        loadCurrentView()
                    }
                }
            }
            sectionsRow.addView(pill)
        }
        syncChromeVisibility()
    }

    renderPlexServerSetup = { errorMessage ->
        contentContainer.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * d
                setColor(theme.surfaceBg)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        card.addView(TextView(this).apply {
            text = getString(R.string.media_lib_plex_setup_title)
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
        })
        card.addView(TextView(this).apply {
            text = errorMessage ?: getString(R.string.media_lib_plex_setup_sub, activeDev.name)
            textSize = 12.5f
            setTextColor(theme.secondaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        })

        fun makeField(hintText: String, initialValue: String): EditText = EditText(this).apply {
            hint = hintText
            setText(initialValue)
            setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x99))
            setTextColor(theme.primaryText)
            textSize = 14f
            isSingleLine = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor(theme.windowBg)
                setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }

        val serverField = makeField(
            getString(R.string.media_lib_plex_server_hint),
            PlexClient.getServerAddress(appPrefs, activeDev.id),
        )
        val tokenField = makeField(
            getString(R.string.media_lib_plex_token_hint),
            PlexClient.getServerToken(appPrefs, activeDev.id),
        )
        card.addView(serverField)
        card.addView(tokenField)

        val statusLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(theme.secondaryText)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        card.addView(statusLabel)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val discoverBtn = TextView(this).apply {
            text = getString(R.string.media_lib_plex_discover)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor(theme.windowBg)
                setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                statusLabel.text = getString(R.string.media_lib_plex_discovering)
                statusLabel.visibility = View.VISIBLE
                AppExecutors.io {
                    val servers = plexClient.discoverLanServers(activeDev.ip)
                    runOnUiThread {
                        if (!sheet.dialog.isShowing) return@runOnUiThread
                        val first = servers.firstOrNull()
                        if (first != null) {
                            serverField.setText(first.address)
                            statusLabel.text = "${first.name} (${first.address})"
                        } else {
                            statusLabel.text = getString(R.string.media_lib_plex_not_found)
                        }
                    }
                }
            }
        }
        val connectBtn = TextView(this).apply {
            text = getString(R.string.media_lib_plex_connect)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(onAccent)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val rawAddr = serverField.text?.toString()?.trim().orEmpty()
                val ep = PlexProto.parseServerEndpoint(rawAddr)
                if (ep == null) {
                    statusLabel.text = getString(R.string.media_lib_invalid_server)
                    statusLabel.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                PlexClient.setServerAddress(appPrefs, activeDev.id, "${ep.host}:${ep.port}")
                PlexClient.setServerToken(appPrefs, activeDev.id, tokenField.text?.toString()?.trim())
                if (navStack.lastOrNull()?.serverSetup == true) navStack.removeLast()
                sections = emptyList()
                activeSectionId = null
                loadCurrentView()
            }
        }
        btnRow.addView(discoverBtn)
        btnRow.addView(connectBtn)
        card.addView(btnRow)
        contentContainer.addView(card)
    }

    loadCurrentView = {
        val gen = loadGen.incrementAndGet()
        syncChromeVisibility()
        val top = navStack.lastOrNull()
        when {
            top?.serverSetup == true -> renderPlexServerSetup(null)
            top?.detailItem != null -> {
                navStack.removeLast()
                showItemDetail(top.detailItem)
            }
            isDemo -> {
                if (sections.isEmpty()) {
                    sections = MediaLibraryDemoData.sections
                    activeSectionId = com.nic.lgpower.devices.media.MediaLibraryShortcuts
                        .resolveSectionId(sections, initialSectionId)
                    renderSectionsBar()
                }
                val items = when {
                    top?.container != null -> MediaLibraryDemoData.childrenFor(top.container)
                    activeSearchQuery.isNotBlank() -> MediaLibraryDemoData.search(activeSearchQuery)
                    else -> MediaLibraryDemoData.itemsForSection(activeSectionId ?: "recent")
                }
                renderItems(items)
            }
            else -> {
                showLoading()
                val needSections = sections.isEmpty() && top == null
                val snapshotSearchQuery = activeSearchQuery
                val snapshotSectionId = activeSectionId
                AppExecutors.io {
                    var resolvedSecId = snapshotSectionId
                    // 1. Load library sections if not yet fetched
                    if (needSections) {
                        val secRes: MediaLibraryResult<MediaLibrarySection> = when {
                            isKodi -> MediaLibraryResult(kodiClient.listLibrarySections())
                            isPlex -> plexClient.listLibrarySections(activeDev.id)
                            isJellyfin -> jellyfinClient.listLibrarySections(activeDev.ip, activeDev.clientKey)
                            else -> MediaLibraryResult(emptyList(), "Unsupported")
                        }
                        if (secRes.needsServerSetup && isPlex) {
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && sheet.dialog.isShowing && loadGen.get() == gen) {
                                    renderPlexServerSetup(secRes.error)
                                }
                            }
                            return@io
                        }
                        if (secRes.items.isEmpty() && secRes.error != null) {
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && sheet.dialog.isShowing && loadGen.get() == gen) {
                                    showMessage(secRes.error) { loadCurrentView() }
                                }
                            }
                            return@io
                        }
                        val pickedSecId = resolvedSecId
                            ?: com.nic.lgpower.devices.media.MediaLibraryShortcuts
                                .resolveSectionId(secRes.items, initialSectionId)
                        resolvedSecId = pickedSecId
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && sheet.dialog.isShowing && loadGen.get() == gen) {
                                sections = secRes.items
                                if (activeSectionId == null) activeSectionId = pickedSecId
                                renderSectionsBar()
                            }
                        }
                    }

                    // 2. Load items for current drill-down container, search query, or active section
                    val itemRes: MediaLibraryResult<MediaLibraryItem> = when {
                        top?.container != null -> when {
                            isKodi -> kodiClient.listLibraryChildren(top.container, activeDev.ip, activeDev.clientKey)
                            isPlex -> plexClient.listLibraryChildren(activeDev.id, top.container)
                            isJellyfin -> jellyfinClient.listLibraryChildren(top.container, activeDev.ip, activeDev.clientKey)
                            else -> MediaLibraryResult(emptyList())
                        }
                        snapshotSearchQuery.isNotBlank() -> when {
                            isKodi -> kodiClient.searchLibrary(snapshotSearchQuery, activeDev.ip, activeDev.clientKey)
                            isPlex -> plexClient.searchLibrary(activeDev.id, snapshotSearchQuery)
                            isJellyfin -> jellyfinClient.searchLibrary(snapshotSearchQuery, activeDev.ip, activeDev.clientKey)
                            else -> MediaLibraryResult(emptyList())
                        }
                        else -> {
                            val secId = resolvedSecId ?: "recent"
                            when {
                                isKodi -> kodiClient.browseLibrarySection(secId, activeDev.ip, activeDev.clientKey)
                                isPlex -> plexClient.browseLibrarySection(activeDev.id, secId)
                                isJellyfin -> jellyfinClient.browseLibrarySection(secId, activeDev.ip, activeDev.clientKey)
                                else -> MediaLibraryResult(emptyList())
                            }
                        }
                    }

                    runOnUiThread {
                        if (isFinishing || isDestroyed || !sheet.dialog.isShowing || loadGen.get() != gen) return@runOnUiThread
                        when {
                            itemRes.needsServerSetup && isPlex -> renderPlexServerSetup(itemRes.error)
                            itemRes.error != null && itemRes.items.isEmpty() ->
                                showMessage(itemRes.error) { loadCurrentView() }
                            else -> renderItems(itemRes.items)
                        }
                    }
                }
            }
        }
    }

    backBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (navStack.isNotEmpty()) {
            navStack.removeLast()
            loadCurrentView()
        }
    }

    serverBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (navStack.lastOrNull()?.serverSetup != true) {
            navStack.addLast(NavFrame(title = getString(R.string.media_lib_plex_setup_title), container = null, serverSetup = true))
            loadCurrentView()
        }
    }

    clearSearchBtn.setOnClickListener {
        searchInput.setText("")
    }

    searchInput.doAfterTextChanged { ed ->
        val q = ed?.toString()?.trim().orEmpty()
        clearSearchBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
        pendingSearch?.let { searchHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!sheet.dialog.isShowing || navStack.isNotEmpty()) return@Runnable
            if (activeSearchQuery != q) {
                activeSearchQuery = q
                loadCurrentView()
            }
        }
        pendingSearch = r
        searchHandler.postDelayed(r, 320L)
    }

    activeMediaLibraryDialog = sheet.dialog
    sheet.dialog.setOnDismissListener {
        pendingSearch?.let { searchHandler.removeCallbacks(it) }
        loadGen.incrementAndGet()
        if (activeMediaLibraryDialog === sheet.dialog) activeMediaLibraryDialog = null
    }

    sheet.bindScrollableContent(bodyScroll, titleView)
    sheet.show()
    loadCurrentView()
}
