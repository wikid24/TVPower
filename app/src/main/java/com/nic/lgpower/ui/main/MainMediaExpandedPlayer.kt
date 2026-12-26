package com.nic.lgpower.ui.main

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.media.MediaNowPlaying
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.createDraggableBottomSheet

/**
 * Draggable Expanded Now Playing sheet opened by tapping the cover art or title on the compact
 * Now Playing bar (Kodi, Plex, and Jellyfin).
 *
 * Provides larger artwork, precision scrubbing, instant −10s / +30s jumps, Previous / Next track
 * or episode controls, Repeat / Shuffle toggles, Stop, and 1-tap access to the Tracks picker.
 */
internal fun MainActivity.showExpandedNowPlayingSheet() {
    if (activeExpandedPlayerDialog?.isShowing == true) return
    val activeDev = TvStore.active(appPrefs) ?: return
    val isKodi = TvStore.isKodi(activeDev)
    val isPlex = TvStore.isPlex(activeDev)
    val isJellyfin = TvStore.isJellyfin(activeDev)
    if (!isKodi && !isPlex && !isJellyfin) return
    val initialNp = currentMediaNowPlaying ?: return

    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val onAccent = ColorUtil.contrastText(accent)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val isDemo = isDemoActive()
    val ecosystemLabel = when {
        isKodi -> "Kodi"
        isPlex -> "Plex"
        else -> "Jellyfin"
    }

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 18,
        defaultHeightFraction = 0.44f,
    )
    val root = sheet.sheetRoot

    var scrubbing = false
    var repeatState = 0 // 0 = Off, 1 = All, 2 = One
    var shuffleOn = false
    var detailsExpanded = false

    // ─── Header Row ──────────────────────────────────────────────────────────────
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(12) }
    }
    val headerTitle = TextView(this).apply {
        text = getString(R.string.media_np_expanded_title_fmt, ecosystemLabel)
        textSize = 15.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
    headerRow.addView(headerTitle)
    headerRow.addView(closeBtn)
    root.addView(headerRow)

    // ─── Scrollable Body (supports small screens & landscape smoothly) ───────────
    val bodyCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(bodyCol)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    root.addView(scroll)

    // ─── Hero Art + Metadata Row ─────────────────────────────────────────────────
    val heroRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(14) }
    }
    val posterFrame = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * d
            setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
        }
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply { marginEnd = dp(14) }
    }
    val posterIv = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER
        setImageResource(if (initialNp.mediaType == "music") R.drawable.ic_media else R.drawable.ic_library)
        imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x99))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }
    posterFrame.addView(posterIv)

    val metaCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val titleTv = TextView(this).apply {
        textSize = 16.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    val subtitleTv = TextView(this).apply {
        textSize = 13f
        setTextColor(theme.secondaryText)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(3) }
    }
    val badgeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) }
    }
    val statusBadge = TextView(this).apply {
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        setPadding(dp(8), dp(2), dp(8), dp(2))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val detailsToggleBtn = TextView(this).apply {
        text = getString(R.string.media_np_details_show)
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        setPadding(dp(9), dp(2), dp(9), dp(2))
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f * d
            setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(8) }
    }
    badgeRow.addView(statusBadge)
    badgeRow.addView(detailsToggleBtn)
    metaCol.addView(titleTv)
    metaCol.addView(subtitleTv)
    metaCol.addView(badgeRow)
    heroRow.addView(posterFrame)
    heroRow.addView(metaCol)
    bodyCol.addView(heroRow)

    // ─── Collapsible Episode / Movie Details Card ────────────────────────────────
    val detailsCard = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
        }
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(14) }
    }
    val detailsFactsTv = TextView(this).apply {
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accent)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val detailsOverviewTv = TextView(this).apply {
        textSize = 13f
        setTextColor(theme.secondaryText)
        setLineSpacing(2.5f * d, 1f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) }
    }
    detailsCard.addView(detailsFactsTv)
    detailsCard.addView(detailsOverviewTv)
    bodyCol.addView(detailsCard)

    // ─── Precision Scrubbing Section ─────────────────────────────────────────────
    val scrubCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(14) }
    }
    val seekBar = SeekBar(this).apply {
        max = 1000
        splitTrack = false
        thumbTintList = ColorStateList.valueOf(accent)
        progressTintList = ColorStateList.valueOf(accent)
        progressBackgroundTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x44))
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(28),
        )
    }
    val timesRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(2) }
    }
    val elapsedTv = TextView(this).apply {
        textSize = 11.5f
        setTextColor(theme.secondaryText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val durationTv = TextView(this).apply {
        textSize = 11.5f
        setTextColor(theme.secondaryText)
        gravity = Gravity.END
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    timesRow.addView(elapsedTv)
    timesRow.addView(durationTv)
    scrubCol.addView(seekBar)
    scrubCol.addView(timesRow)
    bodyCol.addView(scrubCol)

    // ─── Transport Controls: Prev | −10s | Play/Pause | +30s | Next ─────────────
    val transportRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(16) }
    }

    fun makeCircleIconBtn(iconRes: Int, desc: String, sizeDp: Int, isPrimary: Boolean = false): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(if (isPrimary) 13 else 11)
            setPadding(pad, pad, pad, pad)
            contentDescription = desc
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isPrimary) accent else theme.circleBtnBg)
            }
            imageTintList = ColorStateList.valueOf(if (isPrimary) onAccent else theme.circleBtnIconTint)
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }

    fun makeJumpBtn(label: String, desc: String): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        gravity = Gravity.CENTER
        contentDescription = desc
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.circleBtnBg)
        }
        layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
    }

    fun transportSpacer() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }

    val btnPrev = makeCircleIconBtn(R.drawable.ic_skip_previous, getString(R.string.action_prev_track), 44)
    val btnBack10 = makeJumpBtn(getString(R.string.media_np_skip_back_10), getString(R.string.media_np_skip_back_10_desc))
    val btnPlayPause = makeCircleIconBtn(
        if (initialNp.playing) R.drawable.ic_pause else R.drawable.ic_play,
        getString(R.string.remote_play_pause),
        56,
        isPrimary = true,
    )
    val btnFwd30 = makeJumpBtn(getString(R.string.media_np_skip_fwd_30), getString(R.string.media_np_skip_fwd_30_desc))
    val btnNext = makeCircleIconBtn(R.drawable.ic_skip_next, getString(R.string.action_next_track), 44)

    transportRow.addView(btnPrev)
    transportRow.addView(transportSpacer())
    transportRow.addView(btnBack10)
    transportRow.addView(transportSpacer())
    transportRow.addView(btnPlayPause)
    transportRow.addView(transportSpacer())
    transportRow.addView(btnFwd30)
    transportRow.addView(transportSpacer())
    transportRow.addView(btnNext)
    bodyCol.addView(transportRow)

    // ─── Bottom Action Pills: Tracks | Repeat | Shuffle | Stop ───────────────────
    val actionsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    fun makeActionPill(label: String, iconRes: Int? = null): LinearLayout {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(9), dp(10), dp(9))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        if (iconRes != null) {
            pill.addView(ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(theme.primaryText)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(5) }
            })
        }
        pill.addView(TextView(this).apply {
            text = label
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        return pill
    }

    fun pillGap() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(8), 1)
    }

    fun styleTogglePill(pill: LinearLayout, label: String, active: Boolean) {
        pill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * d
            setColor(if (active) ColorUtil.withAlpha(accent, 0x26) else theme.surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), if (active) accent else theme.btnGhostBorder)
        }
        for (i in 0 until pill.childCount) {
            val c = pill.getChildAt(i)
            if (c is TextView) {
                c.text = label
                c.setTextColor(if (active) accent else theme.primaryText)
            } else if (c is ImageView) {
                c.imageTintList = ColorStateList.valueOf(if (active) accent else theme.primaryText)
            }
        }
    }

    val pillTracks = makeActionPill(getString(R.string.media_tracks_short), R.drawable.ic_media_tracks)
    val pillRepeat = makeActionPill(getString(R.string.media_np_repeat))
    val pillShuffle = if (isKodi || isPlex) makeActionPill(getString(R.string.media_np_shuffle)) else null
    val pillStop = makeActionPill(getString(R.string.action_stop), R.drawable.ic_media_stop)

    actionsRow.addView(pillTracks)
    actionsRow.addView(pillGap())
    actionsRow.addView(pillRepeat)
    if (pillShuffle != null) {
        actionsRow.addView(pillGap())
        actionsRow.addView(pillShuffle)
    }
    actionsRow.addView(pillGap())
    actionsRow.addView(pillStop)
    bodyCol.addView(actionsRow)

    // ─── Sync & Seek Helpers ─────────────────────────────────────────────────────
    fun syncSheetUi() {
        val np = currentMediaNowPlaying
        if (np == null) {
            if (sheet.dialog.isShowing) sheet.dialog.dismiss()
            return
        }
        titleTv.text = np.title
        if (np.subtitle.isNotBlank()) {
            subtitleTv.text = np.subtitle
            subtitleTv.visibility = View.VISIBLE
        } else {
            subtitleTv.visibility = View.GONE
        }
        statusBadge.text = getString(if (np.playing) R.string.media_np_status_playing else R.string.media_np_status_paused)
        statusBadge.setTextColor(if (np.playing) onAccent else theme.secondaryText)
        statusBadge.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f * d
            setColor(if (np.playing) accent else ColorUtil.withAlpha(theme.windowBg, 0xCC))
        }
        if (np.hasDetails) {
            detailsToggleBtn.visibility = View.VISIBLE
            detailsToggleBtn.text = getString(
                if (detailsExpanded) R.string.media_np_details_hide else R.string.media_np_details_show,
            )
            detailsCard.visibility = if (detailsExpanded) View.VISIBLE else View.GONE
            val facts = buildList {
                np.year?.let { add(it.toString()) }
                np.runtimeMinutes?.let { add(getString(R.string.media_lib_runtime_fmt, it)) }
                np.rating?.takeIf { it.isNotBlank() }?.let { add("★ $it") }
                if (np.genres.isNotBlank()) add(np.genres)
            }.joinToString("  ·  ")
            if (facts.isNotBlank()) {
                detailsFactsTv.text = facts
                detailsFactsTv.visibility = View.VISIBLE
            } else {
                detailsFactsTv.visibility = View.GONE
            }
            if (np.overview.isNotBlank()) {
                detailsOverviewTv.text = np.overview
                detailsOverviewTv.visibility = View.VISIBLE
                (detailsOverviewTv.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
                    if (facts.isNotBlank()) dp(6) else 0
            } else {
                detailsOverviewTv.visibility = View.GONE
            }
        } else {
            detailsToggleBtn.visibility = View.GONE
            detailsCard.visibility = View.GONE
        }
        btnPlayPause.setImageResource(if (np.playing) R.drawable.ic_pause else R.drawable.ic_play)

        if (np.posterUrl.isNullOrBlank()) {
            posterIv.tag = null
            posterIv.scaleType = ImageView.ScaleType.CENTER
            posterIv.setImageResource(if (np.mediaType == "music") R.drawable.ic_media else R.drawable.ic_library)
            posterIv.imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x99))
        } else if (posterIv.tag != np.posterUrl) {
            posterIv.scaleType = ImageView.ScaleType.CENTER
            posterIv.setImageResource(if (np.mediaType == "music") R.drawable.ic_media else R.drawable.ic_library)
            posterIv.imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x99))
            loadLanPosterAsync(posterIv, np.posterUrl, np.authHeader, np.plexToken)
        }

        if (np.hasValidDuration) {
            scrubCol.visibility = View.VISIBLE
            if (!scrubbing) {
                val estPos = estimateCurrentMediaPositionMs(np)
                elapsedTv.text = MediaNowPlaying.formatTime(estPos)
                durationTv.text = MediaNowPlaying.formatTime(np.durationMs)
                seekBar.isEnabled = np.canSeek
                val pct = ((estPos * 1000L) / np.durationMs).toInt().coerceIn(0, 1000)
                if (seekBar.progress != pct) seekBar.progress = pct
            }
        } else {
            scrubCol.visibility = View.GONE
        }
        btnBack10.alpha = if (np.canSeek) 1f else 0.45f
        btnFwd30.alpha = if (np.canSeek) 1f else 0.45f
    }

    fun commitSeekTo(targetMs: Long) {
        val np = currentMediaNowPlaying ?: return
        val clamped = if (np.durationMs > 0L) targetMs.coerceIn(0L, np.durationMs) else targetMs.coerceAtLeast(0L)
        val updated = np.copy(positionMs = clamped)
        mediaNpPollHoldoffUntilMs = SystemClock.elapsedRealtime() + 2_000L
        renderMediaNowPlaying(updated)
        syncSheetUi()
        if (isDemo) return
        AppExecutors.io {
            when {
                isKodi -> kodiClient.seekTo(clamped, updated.playerId, activeDev.ip, activeDev.clientKey)
                isPlex -> plexClient.seekTo(clamped, updated.mediaType, activeDev.ip, activeDev.clientKey)
                isJellyfin -> jellyfinClient.seekTo(clamped, activeDev.ip, activeDev.clientKey)
            }
        }
    }

    fun jumpBy(deltaMs: Long) {
        val np = currentMediaNowPlaying ?: return
        if (!np.canSeek) return
        val cur = estimateCurrentMediaPositionMs(np)
        commitSeekTo(cur + deltaMs)
    }

    // ─── Listeners ───────────────────────────────────────────────────────────────
    seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onStartTrackingTouch(sb: SeekBar?) {
            scrubbing = true
            mediaNpScrubbing = true
        }

        override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
            if (!fromUser) return
            val np = currentMediaNowPlaying ?: return
            if (np.durationMs <= 0L) return
            val targetMs = (np.durationMs * progress) / 1000L
            elapsedTv.text = MediaNowPlaying.formatTime(targetMs)
        }

        override fun onStopTrackingTouch(sb: SeekBar?) {
            scrubbing = false
            mediaNpScrubbing = false
            val np = currentMediaNowPlaying ?: return
            if (np.durationMs <= 0L) return
            sb?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val targetMs = (np.durationMs * (sb?.progress ?: 0)) / 1000L
            commitSeekTo(targetMs)
        }
    })

    detailsToggleBtn.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        detailsExpanded = !detailsExpanded
        syncSheetUi()
    }

    btnPlayPause.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val cur = currentMediaNowPlaying ?: return@setOnClickListener
        val est = estimateCurrentMediaPositionMs(cur)
        mediaNpPollHoldoffUntilMs = SystemClock.elapsedRealtime() + 2_000L
        renderMediaNowPlaying(cur.copy(playing = !cur.playing, positionMs = est))
        syncSheetUi()
        if (!isDemo) sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.PLAY_PAUSE) }
    }

    btnBack10.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        jumpBy(-10_000L)
    }

    btnFwd30.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        jumpBy(30_000L)
    }

    btnPrev.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isDemo) {
            commitSeekTo(0L)
            return@setOnClickListener
        }
        val mediaType = currentMediaNowPlaying?.mediaType ?: "video"
        AppExecutors.io {
            when {
                isKodi -> kodiClient.skipTrack(next = false, address = activeDev.ip, creds = activeDev.clientKey)
                isPlex -> plexClient.sendPlayback("skipPrevious", activeDev.ip, activeDev.clientKey, mediaType)
                isJellyfin -> jellyfinClient.sendPlaystate("PreviousTrack", activeDev.ip, activeDev.clientKey)
            }
        }
    }

    btnNext.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isDemo) {
            val cur = currentMediaNowPlaying ?: return@setOnClickListener
            renderMediaNowPlaying(cur.copy(positionMs = 0L))
            syncSheetUi()
            return@setOnClickListener
        }
        val mediaType = currentMediaNowPlaying?.mediaType ?: "video"
        AppExecutors.io {
            when {
                isKodi -> kodiClient.skipTrack(next = true, address = activeDev.ip, creds = activeDev.clientKey)
                isPlex -> plexClient.sendPlayback("skipNext", activeDev.ip, activeDev.clientKey, mediaType)
                isJellyfin -> jellyfinClient.sendPlaystate("NextTrack", activeDev.ip, activeDev.clientKey)
            }
        }
    }

    pillTracks.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showMediaTracksSheet()
    }

    pillRepeat.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        repeatState = (repeatState + 1) % 3
        val targetRepeat = repeatState
        val label = when (targetRepeat) {
            1 -> getString(R.string.media_np_repeat_all)
            2 -> getString(R.string.media_np_repeat_one)
            else -> getString(R.string.media_np_repeat)
        }
        styleTogglePill(pillRepeat, label, targetRepeat != 0)
        if (isDemo) return@setOnClickListener
        val np = currentMediaNowPlaying
        AppExecutors.io {
            when {
                isKodi -> {
                    val kodiMode = when (targetRepeat) {
                        1 -> "all"
                        2 -> "one"
                        else -> "off"
                    }
                    kodiClient.setRepeat(kodiMode, np?.playerId ?: -1, activeDev.ip, activeDev.clientKey)
                }
                isPlex -> {
                    val plexModeVal = when (targetRepeat) {
                        1 -> 2 // repeat all
                        2 -> 1 // repeat one
                        else -> 0
                    }
                    plexClient.setRepeat(plexModeVal, np?.mediaType ?: "video", activeDev.ip, activeDev.clientKey)
                }
                isJellyfin -> {
                    val jfMode = when (targetRepeat) {
                        1 -> "RepeatAll"
                        2 -> "RepeatOne"
                        else -> "RepeatNone"
                    }
                    jellyfinClient.setRepeatMode(jfMode, activeDev.ip, activeDev.clientKey)
                }
            }
        }
    }

    pillShuffle?.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        shuffleOn = !shuffleOn
        val targetShuffle = shuffleOn
        styleTogglePill(pillShuffle, getString(R.string.media_np_shuffle), targetShuffle)
        if (isDemo) return@setOnClickListener
        val np = currentMediaNowPlaying
        AppExecutors.io {
            when {
                isKodi -> kodiClient.setShuffle(targetShuffle, np?.playerId ?: -1, activeDev.ip, activeDev.clientKey)
                isPlex -> plexClient.setShuffle(targetShuffle, np?.mediaType ?: "video", activeDev.ip, activeDev.clientKey)
            }
        }
    }

    pillStop.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        mediaNpPollHoldoffUntilMs = SystemClock.elapsedRealtime() + 2_000L
        renderMediaNowPlaying(null)
        sheet.dialog.dismiss()
        if (!isDemo) sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.STOP) }
    }

    val tickRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || !sheet.dialog.isShowing) return
            syncSheetUi()
            statusHandler.postDelayed(this, 1_000L)
        }
    }
    val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
        when (event) {
            androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> {
                scrubbing = false
                mediaNpScrubbing = false
                statusHandler.removeCallbacks(tickRunnable)
            }
            androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                if (sheet.dialog.isShowing && !isFinishing && !isDestroyed) {
                    statusHandler.removeCallbacks(tickRunnable)
                    syncSheetUi()
                    statusHandler.postDelayed(tickRunnable, 1_000L)
                }
            }
            else -> Unit
        }
    }
    lifecycle.addObserver(lifecycleObserver)
    activeExpandedPlayerDialog = sheet.dialog
    sheet.dialog.setOnDismissListener {
        lifecycle.removeObserver(lifecycleObserver)
        statusHandler.removeCallbacks(tickRunnable)
        scrubbing = false
        mediaNpScrubbing = false
        if (activeExpandedPlayerDialog === sheet.dialog) activeExpandedPlayerDialog = null
    }

    syncSheetUi()
    sheet.bindScrollableContent(scroll, headerRow)
    sheet.show()
    statusHandler.postDelayed(tickRunnable, 1_000L)
}

internal fun MainActivity.estimateCurrentMediaPositionMs(np: MediaNowPlaying): Long {
    if (!np.playing || mediaNpLastAnchorMs <= 0L) return np.positionMs
    val elapsed = (SystemClock.elapsedRealtime() - mediaNpLastAnchorMs).coerceAtLeast(0L)
    val est = np.positionMs + elapsed
    return if (np.durationMs > 0L) est.coerceAtMost(np.durationMs) else est
}
