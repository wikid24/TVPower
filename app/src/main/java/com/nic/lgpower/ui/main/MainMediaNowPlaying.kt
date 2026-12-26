package com.nic.lgpower.ui.main

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.RemoteKey
import com.nic.lgpower.devices.media.MediaNowPlaying
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * Live Now Playing + Interactive Scrubbing card for Kodi, Plex, and Jellyfin remotes.
 *
 * Shows cover art, title/episode subtitle, Play/Pause & Stop controls, and an accent-tinted
 * seek bar with smooth 1-second local elapsed time ticking between LAN polls.
 */

internal fun MainActivity.setupMediaNowPlayingControls() {
    findViewById<View>(R.id.media_np_open_area)?.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showExpandedNowPlayingSheet()
    }

    findViewById<View>(R.id.btn_media_np_play_pause)?.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isDemoActive()) {
            val cur = currentMediaNowPlaying ?: return@setOnClickListener
            val est = estimateCurrentMediaPositionMs(cur)
            renderMediaNowPlaying(cur.copy(playing = !cur.playing, positionMs = est))
            return@setOnClickListener
        }
        currentMediaNowPlaying?.let { cur ->
            val est = estimateCurrentMediaPositionMs(cur)
            mediaNpPollHoldoffUntilMs = SystemClock.elapsedRealtime() + 2_000L
            renderMediaNowPlaying(cur.copy(playing = !cur.playing, positionMs = est))
        }
        sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.PLAY_PAUSE) }
    }

    findViewById<View>(R.id.btn_media_np_stop)?.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isDemoActive()) {
            renderMediaNowPlaying(null)
            return@setOnClickListener
        }
        mediaNpPollHoldoffUntilMs = SystemClock.elapsedRealtime() + 2_000L
        renderMediaNowPlaying(null)
        sendKeyCommand { dispatchActiveRemoteKey(RemoteKey.STOP) }
    }

    findViewById<SeekBar>(R.id.seek_media_np)?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onStartTrackingTouch(seekBar: SeekBar?) {
            mediaNpScrubbing = true
            stopMediaNowPlayingTicker()
        }

        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (!fromUser) return
            val np = currentMediaNowPlaying ?: return
            if (np.durationMs <= 0L) return
            val targetMs = (np.durationMs * progress) / 1000L
            vOrNull<TextView>(R.id.tv_media_np_elapsed)?.text = MediaNowPlaying.formatTime(targetMs)
        }

        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            mediaNpScrubbing = false
            val np = currentMediaNowPlaying ?: return
            val sb = seekBar ?: return
            if (np.durationMs <= 0L) return
            val targetMs = ((np.durationMs * sb.progress) / 1000L).coerceIn(0L, np.durationMs)
            sb.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val updated = np.copy(positionMs = targetMs)
            mediaNpPollHoldoffUntilMs = SystemClock.elapsedRealtime() + 2_000L
            renderMediaNowPlaying(updated)
            if (isDemoActive()) return
            val dev = TvStore.active(appPrefs) ?: return
            AppExecutors.io {
                when {
                    TvStore.isKodi(dev) -> kodiClient.seekTo(targetMs, updated.playerId, dev.ip, dev.clientKey)
                    TvStore.isPlex(dev) -> plexClient.seekTo(targetMs, updated.mediaType, dev.ip, dev.clientKey)
                    TvStore.isJellyfin(dev) -> jellyfinClient.seekTo(targetMs, dev.ip, dev.clientKey)
                }
            }
        }
    })
}

internal fun MainActivity.applyMediaNowPlayingTheme(theme: ThemeConfig) {
    val card = vOrNull<View>(R.id.media_now_playing_card) ?: return
    val d = resources.displayMetrics.density
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val onAccent = ColorUtil.contrastText(accent)

    card.background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 16f * d
        setColor(theme.surfaceBg)
        setStroke((1f * d).toInt().coerceAtLeast(1), theme.btnGhostBorder)
    }
    vOrNull<View>(R.id.media_np_poster_frame)?.apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * d
            setColor(ColorUtil.withAlpha(theme.windowBg, 0xCC))
        }
        clipToOutline = true
    }
    vOrNull<TextView>(R.id.tv_media_np_title)?.setTextColor(theme.primaryText)
    vOrNull<TextView>(R.id.tv_media_np_subtitle)?.setTextColor(theme.secondaryText)
    vOrNull<TextView>(R.id.tv_media_np_elapsed)?.setTextColor(theme.secondaryText)
    vOrNull<TextView>(R.id.tv_media_np_duration)?.setTextColor(theme.secondaryText)

    vOrNull<ImageButton>(R.id.btn_media_np_play_pause)?.apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accent)
        }
        imageTintList = ColorStateList.valueOf(onAccent)
    }
    vOrNull<ImageButton>(R.id.btn_media_np_stop)?.apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xCC))
        }
        imageTintList = ColorStateList.valueOf(theme.primaryText)
    }
    vOrNull<SeekBar>(R.id.seek_media_np)?.apply {
        thumbTintList = ColorStateList.valueOf(accent)
        progressTintList = ColorStateList.valueOf(accent)
        progressBackgroundTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x44))
    }
}

internal fun MainActivity.stopMediaNowPlayingTicker() {
    mediaNpTickRunnable?.let { statusHandler.removeCallbacks(it) }
    mediaNpTickRunnable = null
}

internal fun MainActivity.syncPortraitShortcutsForMediaNowPlaying() {
    val shortcuts = vOrNull<View>(R.id.shortcuts_row) ?: return
    val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val topSlot = vOrNull<View>(R.id.portrait_top_slot)
    val supportsMediaCard = kodiMode || plexMode || jellyfinMode
    if (topSlot != null) {
        val targetMinH = if (!isLandscape && supportsMediaCard) {
            val d = resources.displayMetrics.density
            val fontScale = resources.configuration.fontScale.coerceAtLeast(1f)
            val topRowDp = maxOf(34f, 32f * fontScale)
            val scrubRowDp = maxOf(20f, 16f * fontScale)
            ((10f + topRowDp + 2f + scrubRowDp + 4f) * d).toInt()
        } else {
            0
        }
        if (topSlot.minimumHeight != targetMinH) {
            topSlot.minimumHeight = targetMinH
        }
    }
    val cardVisible = vOrNull<View>(R.id.media_now_playing_card)?.visibility == View.VISIBLE
    shortcuts.visibility = if (!isLandscape && cardVisible) View.INVISIBLE else View.VISIBLE
}

internal fun MainActivity.renderMediaNowPlaying(np: MediaNowPlaying?, fromPoll: Boolean = false) {
    val card = vOrNull<View>(R.id.media_now_playing_card) ?: return
    val supportsCard = kodiMode || plexMode || jellyfinMode
    if (fromPoll && SystemClock.elapsedRealtime() < mediaNpPollHoldoffUntilMs) return
    if (!supportsCard || np == null) {
        currentMediaNowPlaying = null
        mediaNpLastAnchorMs = 0L
        mediaNpScrubbing = false
        stopMediaNowPlayingTicker()
        card.visibility = View.GONE
        syncPortraitShortcutsForMediaNowPlaying()
        return
    }
    if (mediaNpScrubbing) return

    currentMediaNowPlaying = np
    mediaNpLastAnchorMs = SystemClock.elapsedRealtime()
    card.visibility = View.VISIBLE
    syncPortraitShortcutsForMediaNowPlaying()

    vOrNull<TextView>(R.id.tv_media_np_title)?.text = np.title
    vOrNull<TextView>(R.id.tv_media_np_subtitle)?.apply {
        if (np.subtitle.isNotBlank()) {
            text = np.subtitle
            visibility = View.VISIBLE
        } else {
            visibility = View.GONE
        }
    }
    vOrNull<ImageButton>(R.id.btn_media_np_play_pause)?.setImageResource(
        if (np.playing) R.drawable.ic_pause else R.drawable.ic_play,
    )

    vOrNull<ImageView>(R.id.iv_media_np_poster)?.let { iv ->
        if (np.posterUrl.isNullOrBlank()) {
            iv.tag = null
            iv.scaleType = ImageView.ScaleType.CENTER
            iv.setImageResource(if (np.mediaType == "music") R.drawable.ic_media else R.drawable.ic_library)
            val theme = ThemeManager.getActiveTheme(this)
            iv.imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x99))
        } else if (iv.tag != np.posterUrl) {
            iv.scaleType = ImageView.ScaleType.CENTER
            iv.setImageResource(if (np.mediaType == "music") R.drawable.ic_media else R.drawable.ic_library)
            val theme = ThemeManager.getActiveTheme(this)
            iv.imageTintList = ColorStateList.valueOf(ColorUtil.withAlpha(theme.secondaryText, 0x99))
            loadLanPosterAsync(iv, np.posterUrl, np.authHeader, np.plexToken)
        }
    }

    val scrubRow = vOrNull<View>(R.id.media_np_scrub_row)
    if (np.hasValidDuration) {
        scrubRow?.visibility = View.VISIBLE
        syncMediaScrubUi(np.positionMs, np.durationMs, np.canSeek)
    } else {
        scrubRow?.visibility = View.GONE
    }

    stopMediaNowPlayingTicker()
    if (np.playing && np.hasValidDuration) {
        val tick = object : Runnable {
            override fun run() {
                val cur = currentMediaNowPlaying
                if (isFinishing || isDestroyed || mediaNpScrubbing || cur == null || !cur.playing || !cur.hasValidDuration) {
                    mediaNpTickRunnable = null
                    return
                }
                val elapsedSinceAnchor = (SystemClock.elapsedRealtime() - mediaNpLastAnchorMs).coerceAtLeast(0L)
                val estPos = (cur.positionMs + elapsedSinceAnchor).coerceAtMost(cur.durationMs)
                syncMediaScrubUi(estPos, cur.durationMs, cur.canSeek)
                if (estPos < cur.durationMs) {
                    statusHandler.postDelayed(this, 1_000L)
                } else {
                    mediaNpTickRunnable = null
                }
            }
        }
        mediaNpTickRunnable = tick
        statusHandler.postDelayed(tick, 1_000L)
    }
}

private fun MainActivity.syncMediaScrubUi(posMs: Long, durMs: Long, canSeek: Boolean) {
    vOrNull<TextView>(R.id.tv_media_np_elapsed)?.text = MediaNowPlaying.formatTime(posMs)
    vOrNull<TextView>(R.id.tv_media_np_duration)?.text = MediaNowPlaying.formatTime(durMs)
    vOrNull<SeekBar>(R.id.seek_media_np)?.apply {
        isEnabled = canSeek
        val pct = if (durMs > 0L) ((posMs * 1000L) / durMs).toInt().coerceIn(0, 1000) else 0
        if (progress != pct) progress = pct
    }
}

internal fun MainActivity.demoMediaNowPlayingForActive(): MediaNowPlaying? = when {
    kodiMode -> MediaNowPlaying(
        title = "Dune: Part Two",
        subtitle = "2024 · 4K HDR",
        playing = true,
        positionMs = 42 * 60_000L + 18_000L,
        durationMs = 166 * 60_000L,
        canSeek = true,
        overview = "Paul Atreides unites with Chani and the Fremen while seeking revenge against the conspirators who destroyed his family.",
        year = 2024,
        runtimeMinutes = 166,
        rating = "8.5",
        genres = "Sci-Fi · Adventure",
    )
    plexMode -> MediaNowPlaying(
        title = "Half Loop",
        subtitle = "Severance · S01E02",
        playing = true,
        positionMs = 17 * 60_000L + 45_000L,
        durationMs = 48 * 60_000L,
        canSeek = true,
        overview = "The team trains new hire Helly on macrodata refinement while Mark takes a day off to meet with a mysterious former colleague.",
        year = 2022,
        runtimeMinutes = 48,
        rating = "8.7",
        genres = "Drama · Sci-Fi · Thriller",
    )
    jellyfinMode -> MediaNowPlaying(
        title = "Interstellar",
        subtitle = "2014 · IMAX",
        playing = true,
        positionMs = 64 * 60_000L + 12_000L,
        durationMs = 169 * 60_000L,
        canSeek = true,
        overview = "A team of explorers travels through a wormhole in space in an attempt to ensure humanity's survival.",
        year = 2014,
        runtimeMinutes = 169,
        rating = "8.7",
        genres = "Sci-Fi · Drama · Adventure",
    )
    else -> null
}
