package com.nic.lgpower.ui.main.pc

import com.nic.lgpower.ui.main.*

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.ui.pc.GamepadActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.createDraggableBottomSheet

/**
 * PC "Now Playing" strip, PC Audio Output Switcher (+ live master volume/mute sync),
 * and Gamepad Mode launcher for [MainActivity].
 */
internal fun MainActivity.nudgePcNowPlayingRefresh() {
    if (!wifiPcMode) return
    statusHandler.postDelayed({ if (!isFinishing && !isDestroyed && wifiPcMode) wifiPc.requestNowPlaying() }, 250L)
    statusHandler.postDelayed({ if (!isFinishing && !isDestroyed && wifiPcMode) wifiPc.requestNowPlaying() }, 650L)
}

internal fun MainActivity.setupPcMediaAndAudioControls() {
    findViewById<View>(R.id.btn_pc_np_prev)?.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isDemoActive()) {
            renderPcNowPlaying(com.nic.lgpower.core.DemoMode.demoPcMediaPrev())
            return@setOnClickListener
        }
        pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PREV_TRACK))
        nudgePcNowPlayingRefresh()
    }
    findViewById<View>(R.id.btn_pc_np_play_pause)?.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isDemoActive()) {
            renderPcNowPlaying(com.nic.lgpower.core.DemoMode.demoPcMediaTogglePlayPause())
            return@setOnClickListener
        }
        pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PLAY_PAUSE))
        nudgePcNowPlayingRefresh()
    }
    findViewById<View>(R.id.btn_pc_np_next)?.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (isDemoActive()) {
            renderPcNowPlaying(com.nic.lgpower.core.DemoMode.demoPcMediaNext())
            return@setOnClickListener
        }
        pcSink().sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_NEXT_TRACK))
        nudgePcNowPlayingRefresh()
    }
    findViewById<View>(R.id.btn_pc_audio_pill)?.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        showPcAudioOutputSheet()
    }
    findViewById<View>(R.id.btn_pc_gamepad_pill)?.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        openPcGamepadMode()
    }
}

internal fun MainActivity.applyPcMediaAndAudioTheme(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    findViewById<View>(R.id.pc_now_playing_strip)?.background = GradientDrawable().apply {
        cornerRadius = 13f * d
        setColor(theme.surfaceBg)
        setStroke((1f * d).toInt(), theme.btnGhostBorder)
    }
    findViewById<ImageView>(R.id.iv_pc_np_icon)?.imageTintList = ColorStateList.valueOf(accent)
    findViewById<TextView>(R.id.tv_pc_np_title)?.setTextColor(theme.primaryText)
    findViewById<TextView>(R.id.tv_pc_np_subtitle)?.setTextColor(theme.secondaryText)
    val npIconTint = ColorStateList.valueOf(theme.primaryText)
    listOf(R.id.btn_pc_np_prev, R.id.btn_pc_np_play_pause, R.id.btn_pc_np_next).forEach { id ->
        findViewById<ImageButton>(id)?.imageTintList = npIconTint
    }

    fun styleOverlayPill(view: View?) {
        view?.background = GradientDrawable().apply {
            cornerRadius = 99f * d
            setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xCC))
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
    }
    styleOverlayPill(findViewById(R.id.btn_pc_audio_pill))
    styleOverlayPill(findViewById(R.id.btn_pc_gamepad_pill))
    findViewById<ImageView>(R.id.iv_pc_audio_pill)?.imageTintList =
        ColorStateList.valueOf(theme.primaryText)
    findViewById<TextView>(R.id.tv_pc_audio_pill)?.setTextColor(theme.primaryText)
    findViewById<ImageView>(R.id.iv_pc_gamepad_pill)?.imageTintList =
        ColorStateList.valueOf(theme.primaryText)
    applyPcLandscapeTheme(theme)
}

internal fun MainActivity.renderPcNowPlaying(np: WifiPcProto.PcNowPlaying?) {
    val strip = findViewById<View>(R.id.pc_now_playing_strip) ?: return
    val loc = com.nic.lgpower.devices.pc.PcModePrefs.getNowPlayingLocation(appPrefs, TvStore.activeId(appPrefs))
    if (!pcMode || !wifiPcMode || loc != com.nic.lgpower.devices.pc.PcModePrefs.NowPlayingLocation.TRACKPAD || np == null || !np.hasTrack) {
        strip.visibility = View.GONE
        return
    }
    strip.visibility = View.VISIBLE
    findViewById<TextView>(R.id.tv_pc_np_title)?.text =
        np.title.ifBlank { np.artist }
    val subtitle = buildString {
        if (np.artist.isNotBlank() && np.title.isNotBlank()) append(np.artist)
        if (np.source.isNotBlank()) {
            if (isNotEmpty()) append(" · ")
            append(np.source)
        }
    }
    findViewById<TextView>(R.id.tv_pc_np_subtitle)?.apply {
        text = subtitle
        visibility = if (subtitle.isNotBlank()) View.VISIBLE else View.GONE
    }
    findViewById<ImageButton>(R.id.btn_pc_np_play_pause)?.setImageResource(
        if (np.playing) R.drawable.ic_pause else R.drawable.ic_play
    )
    findViewById<ImageButton>(R.id.btn_pc_np_prev)?.apply {
        isEnabled = np.canPrev
        isClickable = np.canPrev
        alpha = if (np.canPrev) 1.0f else 0.28f
    }
    findViewById<ImageButton>(R.id.btn_pc_np_next)?.apply {
        isEnabled = np.canNext
        isClickable = np.canNext
        alpha = if (np.canNext) 1.0f else 0.28f
    }
}

internal fun MainActivity.renderPcAudioPill(audio: WifiPcProto.PcAudioState?) {
    val activeId = TvStore.activeId(appPrefs)
    val showGamepad = com.nic.lgpower.devices.pc.PcModePrefs.isShowGamepadButton(appPrefs, activeId)
    val showAudio = com.nic.lgpower.devices.pc.PcModePrefs.isShowAudioButton(appPrefs, activeId)
    findViewById<View>(R.id.btn_pc_gamepad_pill)?.visibility =
        if (pcMode && wifiPcMode && showGamepad) View.VISIBLE else View.GONE
    val pill = findViewById<View>(R.id.btn_pc_audio_pill) ?: return
    val demo = isDemoActive()
    val effectiveAudio = if (demo && wifiPcMode) (audio ?: com.nic.lgpower.core.DemoMode.demoPcAudioState()) else audio
    if (!pcMode || !wifiPcMode || !showAudio || (!demo && (!wifiPc.isConnected() || (!wifiPc.supportsAudioControl() && effectiveAudio == null)))) {
        pill.visibility = View.GONE
        return
    }
    pill.visibility = View.VISIBLE
    val icon = findViewById<ImageView>(R.id.iv_pc_audio_pill)
    val label = findViewById<TextView>(R.id.tv_pc_audio_pill)
    if (effectiveAudio == null) {
        icon?.setImageResource(R.drawable.ic_volume_up)
        label?.text = ""
        return
    }
    icon?.setImageResource(if (effectiveAudio.muted) R.drawable.ic_android_mute else R.drawable.ic_volume_up)
    label?.text = if (effectiveAudio.muted) {
        getString(R.string.pc_audio_muted_short)
    } else {
        getString(R.string.pc_audio_pct_fmt, effectiveAudio.volume)
    }
}

internal fun MainActivity.openPcGamepadMode() {
    if (!pcMode || !wifiPcMode) return
    val active = TvStore.active(appPrefs)
    handingOffToGamepad = true
    val intent = Intent(this, GamepadActivity::class.java).apply {
        putExtra(GamepadActivity.EXTRA_DEVICE_ID, active?.id.orEmpty())
        putExtra(GamepadActivity.EXTRA_DEVICE_NAME, active?.name ?: getString(R.string.pc_default_name))
        putExtra(GamepadActivity.EXTRA_DEVICE_IP, active?.ip.orEmpty())
        putExtra(GamepadActivity.EXTRA_DEVICE_TOKEN, active?.clientKey.orEmpty())
        putExtra(GamepadActivity.EXTRA_DEMO_MODE, isDemoActive())
    }
    startActivity(intent)
}

/**
 * Interactive bottom sheet to switch the PC's active audio output device and smoothly control
 * master volume & mute in real time over Wi-Fi PC Server.
 */
internal fun MainActivity.showPcAudioOutputSheet() {
    val demo = isDemoActive()
    if (!wifiPcMode) {
        Toast.makeText(this, getString(R.string.pc_audio_wifi_only), Toast.LENGTH_SHORT).show()
        return
    }
    if (!demo && !wifiPc.isConnected()) {
        Toast.makeText(this, getString(R.string.pc_not_connected_wifi), Toast.LENGTH_SHORT).show()
        return
    }
    if (!demo && !wifiPc.supportsAudioControl() && wifiPc.currentAudioState() == null) {
        Toast.makeText(this, getString(R.string.pc_audio_update_server), Toast.LENGTH_LONG).show()
        return
    }

    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 24,
        defaultHeightFraction = 0.52f,
    )
    val dialog = sheet.dialog
    val root = sheet.sheetRoot

    // Header
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(12) }
    }
    header.addView(TextView(this).apply {
        text = getString(R.string.pc_audio_switcher_title)
        textSize = 17.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    })
    lateinit var renderAudioRef: (WifiPcProto.PcAudioState?) -> Unit
    val refreshBtn = ImageButton(this).apply {
        setImageResource(R.drawable.ic_refresh)
        imageTintList = ColorStateList.valueOf(theme.secondaryText)
        background = GradientDrawable().apply {
            cornerRadius = 9f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = getString(R.string.pc_audio_refresh_desc)
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (demo) {
                renderAudioRef(com.nic.lgpower.core.DemoMode.demoPcAudioState())
            } else {
                wifiPc.requestAudioState()
            }
        }
    }
    header.addView(refreshBtn)
    root.addView(header)

    // Master Volume card
    val volCard = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(14), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = 14f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(14) }
    }
    val muteBtn = ImageButton(this).apply {
        setImageResource(R.drawable.ic_volume_up)
        imageTintList = ColorStateList.valueOf(theme.primaryText)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.circleBtnBg)
        }
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = getString(R.string.pc_audio_mute_toggle)
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (demo) {
                val st = com.nic.lgpower.core.DemoMode.setDemoPcAudioVolume(
                    WifiPcProto.AUDIO_VOLUME_KEEP,
                    WifiPcProto.AUDIO_MUTE_TOGGLE,
                )
                renderAudioRef(st)
                renderPcAudioPill(st)
            } else {
                wifiPc.setAudioVolume(WifiPcProto.AUDIO_VOLUME_KEEP, WifiPcProto.AUDIO_MUTE_TOGGLE)
            }
        }
    }
    val volPctText = TextView(this).apply {
        text = getString(R.string.pc_audio_pct_fmt, 0)
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.END
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(dp(42), LinearLayout.LayoutParams.WRAP_CONTENT)
    }
    var userDraggingSlider = false
    var lastSentSliderMs = 0L
    val seekBar = SeekBar(this).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(accent)
        thumbTintList = ColorStateList.valueOf(accent)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .also { it.marginStart = dp(8); it.marginEnd = dp(6) }
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                volPctText.text = getString(R.string.pc_audio_pct_fmt, progress)
                if (!fromUser) return
                if (demo) {
                    val st = com.nic.lgpower.core.DemoMode.setDemoPcAudioVolume(progress, WifiPcProto.AUDIO_MUTE_KEEP)
                    renderPcAudioPill(st)
                    return
                }
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastSentSliderMs >= 45L) {
                    lastSentSliderMs = now
                    wifiPc.setAudioVolume(progress, WifiPcProto.AUDIO_MUTE_KEEP)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                userDraggingSlider = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                userDraggingSlider = false
                val v = sb?.progress ?: return
                if (demo) {
                    val st = com.nic.lgpower.core.DemoMode.setDemoPcAudioVolume(v, WifiPcProto.AUDIO_MUTE_KEEP)
                    renderAudioRef(st)
                    renderPcAudioPill(st)
                    return
                }
                lastSentSliderMs = android.os.SystemClock.uptimeMillis()
                wifiPc.setAudioVolume(v, WifiPcProto.AUDIO_MUTE_KEEP)
            }
        })
    }
    volCard.addView(muteBtn)
    volCard.addView(seekBar)
    volCard.addView(volPctText)
    root.addView(volCard)

    // Outputs section label
    val outputsLabel = TextView(this).apply {
        text = getString(R.string.pc_audio_outputs_section).uppercase()
        textSize = 11.5f
        letterSpacing = 0.06f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(theme.sectionLabel)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(8) }
    }
    root.addView(outputsLabel)

    val devicesContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val scroll = object : android.widget.ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val constrained = if (mode == View.MeasureSpec.EXACTLY) {
                heightMeasureSpec
            } else {
                val limit = if (mode == View.MeasureSpec.AT_MOST) minOf(size, sheet.defaultHeightPx) else sheet.defaultHeightPx
                View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST)
            }
            super.onMeasure(widthMeasureSpec, constrained)
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        addView(devicesContainer)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    root.addView(scroll)

    fun outputIconRes(type: String): Int = when (type) {
        "headphones" -> R.drawable.ic_headphones
        "bt" -> R.drawable.ic_transport_bluetooth
        "hdmi" -> R.drawable.ic_input
        "speakers" -> R.drawable.ic_volume_up
        else -> R.drawable.ic_sound
    }

    fun renderAudio(state: WifiPcProto.PcAudioState?) {
        if (state == null) {
            devicesContainer.removeAllViews()
            devicesContainer.addView(TextView(this).apply {
                text = getString(R.string.pc_audio_loading)
                textSize = 13.5f
                setTextColor(theme.secondaryText)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            })
            return
        }
        muteBtn.setImageResource(if (state.muted) R.drawable.ic_android_mute else R.drawable.ic_volume_up)
        muteBtn.imageTintList = ColorStateList.valueOf(if (state.muted) accent else theme.primaryText)
        if (!userDraggingSlider) {
            seekBar.progress = state.volume
            volPctText.text = getString(R.string.pc_audio_pct_fmt, state.volume)
        }
        devicesContainer.removeAllViews()
        if (state.devices.isEmpty()) {
            devicesContainer.addView(TextView(this).apply {
                text = getString(R.string.pc_audio_none_found)
                textSize = 13.5f
                setTextColor(theme.secondaryText)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            })
            return
        }
        state.devices.forEachIndexed { idx, dev ->
            val isActive = dev.id == state.activeId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(11), dp(14), dp(11))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    cornerRadius = 12f * d
                    setColor(if (isActive) ColorUtil.withAlpha(accent, 0x22) else theme.surfaceBg)
                    setStroke(dp(1), if (isActive) accent else theme.btnGhostBorder)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { if (idx > 0) it.topMargin = dp(8) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (demo) {
                        val st = com.nic.lgpower.core.DemoMode.setDemoPcAudioOutput(dev.id)
                        renderAudioRef(st)
                        renderPcAudioPill(st)
                    } else {
                        wifiPc.setAudioOutput(dev.id)
                    }
                }
            }
            row.addView(ImageView(this).apply {
                setImageResource(outputIconRes(dev.type))
                imageTintList = ColorStateList.valueOf(if (isActive) accent else theme.secondaryText)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).also { it.marginEnd = dp(12) }
            })
            row.addView(TextView(this).apply {
                text = dev.name
                textSize = 14f
                typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                maxLines = 2
                setTextColor(theme.primaryText)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (isActive) {
                row.addView(TextView(this).apply {
                    text = getString(R.string.pc_audio_active_badge)
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(accent)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.marginStart = dp(8) }
                })
            }
            devicesContainer.addView(row)
        }
    }
    renderAudioRef = ::renderAudio

    if (demo) {
        renderAudio(com.nic.lgpower.core.DemoMode.demoPcAudioState())
    } else {
        val listener: (WifiPcProto.PcAudioState?) -> Unit = { st ->
            runOnUiThread {
                if (dialog.isShowing && !isFinishing && !isDestroyed) {
                    renderAudio(st)
                }
            }
        }
        wifiPc.addAudioListener(listener)
        dialog.setOnDismissListener {
            wifiPc.removeAudioListener(listener)
        }
        renderAudio(wifiPc.currentAudioState())
        wifiPc.requestAudioState()
    }
    sheet.bindScrollableContent(scroll, header, outputsLabel)
    sheet.show()
}
