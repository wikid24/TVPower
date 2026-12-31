package com.nic.lgpower.ui.main

import com.nic.lgpower.ui.main.pc.*

import com.nic.lgpower.ui.main.media.*

import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.devices.RemoteKey

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.RemotePrefs
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.DpadHighlightView
import com.nic.lgpower.ui.views.vibrateTick
import com.nic.lgpower.ui.widgets.WidgetRenderer
import kotlin.math.abs


@Suppress("DEPRECATION")
internal fun MainActivity.animPress(v: View) =
    v.animate().scaleX(0.82f).scaleY(0.82f).setDuration(70).start()

internal fun MainActivity.animRelease(v: View) =
    v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()

internal fun MainActivity.highlightColor(): Int {
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this)
    if (accent != null) {
        return ColorUtil.withAlpha(accent, if (theme.statusBarLightIcons) 0x38 else 0x48)
    }
    return if (!theme.statusBarLightIcons) 0x33FFFFFF.toInt() else 0x20000000.toInt()
}

internal fun MainActivity.setupDpadHighlight(): DpadHighlightView {
    val container = findViewById<View>(R.id.btn_up).parent as android.widget.FrameLayout
    val hl = DpadHighlightView(this, highlightColor())
    container.addView(hl, 1, android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT
    ))
    return hl
}

internal fun MainActivity.setDpadRepeatListener(
    view: View,
    sector: Int,
    hl: DpadHighlightView,
    shieldKeyCode: Int,
    commandBlock: () -> CommandResult,
) {
    val repeatHandler = Handler(Looper.getMainLooper())
    var hold = 0L
    var shieldHeld = false
    val longPressHaptic = Runnable {
        if (shieldHeld) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    val releaseShieldHold = {
        hl.sector = -1; hl.invalidate()
        view.isPressed = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
        repeatHandler.removeCallbacks(longPressHaptic)
        activeHoldReleases.remove(view)
        if (shieldHeld) {
            shieldHeld = false
            sendShieldKeyRelease(shieldKeyCode)
        }
    }
    val repeatRunnable = object : Runnable {
        override fun run() {
            vibrateTick()
            // While the TV is slow to answer, ticks would otherwise stack up and replay
            // for seconds after the finger lifts; a tick that has been overtaken or whose
            // hold has ended is dropped when its turn comes
            val id = hold
            val tick = if (keyBacklog.get() < MainActivity.MAX_KEY_BACKLOG) holds.tick(id) else null
            if (tick != null) {
                keyBacklog.incrementAndGet()
                val queuedAt = keyGate.now()
                keyExecutor.execute {
                    try { if (holds.shouldRun(id, tick)) runKey(queuedAt, commandBlock) }
                    finally { keyBacklog.decrementAndGet() }
                }
            }
            repeatHandler.postDelayed(this, 120L)
        }
    }
    // Enables TalkBack, Switch Access, and keyboard activation without double-firing on touch
    view.setOnClickListener {
        if (shieldMode) {
            sendKeyCommand { shieldClient.sendKey(shieldKeyCode, ShieldProto.DIR_SHORT) }
        } else {
            sendKeyCommand(commandBlock)
        }
    }
    view.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (shieldMode) releaseAllActiveHolds()
                hl.sector = sector; hl.invalidate()
                v.isPressed = true
                if (shieldMode) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    shieldHeld = true
                    activeHoldReleases[v] = releaseShieldHold
                    sendKeyCommand { shieldClient.sendKey(shieldKeyCode, ShieldProto.DIR_START_LONG) }
                    repeatHandler.postDelayed(
                        longPressHaptic,
                        android.view.ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                    true
                } else {
                    hold = holds.begin()
                    activeHoldReleases[v] = {
                        hl.sector = -1; hl.invalidate()
                        v.isPressed = false
                        holds.end(hold)
                        repeatHandler.removeCallbacks(repeatRunnable)
                    }
                    sendKeyCommand(commandBlock)
                    repeatHandler.postDelayed(repeatRunnable, 400L)
                    true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (shieldHeld || shieldMode) {
                    releaseShieldHold()
                } else {
                    activeHoldReleases.remove(v)
                    hl.sector = -1; hl.invalidate()
                    v.isPressed = false
                    holds.end(hold)
                    repeatHandler.removeCallbacks(repeatRunnable)
                }
                true
            }
            else -> false
        }
    }
}

internal fun MainActivity.applyPressAnimations(root: View) {
    // btn_dpad is a FrameLayout (icon over a circle view), so the type check alone skips it
    if (root is android.widget.ImageButton || root is android.widget.Button || root.id == R.id.btn_dpad) {
        root.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> animPress(v)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animRelease(v)
            }
            false
        }
    }
    if (root is android.view.ViewGroup) repeat(root.childCount) { applyPressAnimations(root.getChildAt(it)) }
}

internal fun MainActivity.rippleColor(theme: ThemeConfig): Int =
    if (androidx.core.graphics.ColorUtils.calculateLuminance(theme.windowBg) < 0.5) 0x33FFFFFF else 0x1F000000

// A foreground ripple rather than a background one: backgrounds on these views are replaced
// by theme tags and per-state tinting, so a ripple wrapped around them would be lost
internal fun MainActivity.setRipple(view: View?, color: Int, radiusDp: Float? = null) {
    view ?: return
    val mask = GradientDrawable().apply {
        if (radiusDp == null) shape = GradientDrawable.OVAL
        else cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(Color.BLACK)
    }
    view.foreground = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(color), null, mask)
}

// The d-pad arrows are left out: the sector highlight is their press visual, a ripple on top doubled it
internal fun MainActivity.applyRipples(theme: ThemeConfig) {
    val color = rippleColor(theme)
    listOf(R.id.btn_power, R.id.btn_dpad, R.id.btn_touchpad, R.id.btn_keyboard, R.id.btn_home, R.id.btn_mute, R.id.btn_input,
           R.id.btn_back, R.id.btn_media, R.id.btn_settings,
           R.id.btn_media_rew, R.id.btn_media_play, R.id.btn_media_pause, R.id.btn_media_play_pause, R.id.btn_media_ff,
           R.id.btn_color_red, R.id.btn_color_green, R.id.btn_color_yellow, R.id.btn_color_blue,
           R.id.btn_app_settings, R.id.btn_ok)
        .forEach { setRipple(findViewById(it), color) }
}

internal fun MainActivity.applyTheme() {
    val theme = ThemeManager.getActiveTheme(this)
    applyRipples(theme)
    ThemeManager.applyToRoot(findViewById(R.id.main_root), theme)
    val iconTint = ColorStateList.valueOf(theme.circleBtnIconTint)
    listOf(R.id.btn_keyboard, R.id.btn_home, R.id.btn_input,
           R.id.btn_back, R.id.btn_settings,
           R.id.btn_up, R.id.btn_down, R.id.btn_left, R.id.btn_right,
           R.id.btn_mute,
           R.id.btn_volume_up, R.id.btn_volume_down,
           R.id.btn_brightness_up, R.id.btn_brightness_down,
           R.id.btn_media_rew, R.id.btn_media_play, R.id.btn_media_pause, R.id.btn_media_play_pause, R.id.btn_media_ff, R.id.btn_media)
        .forEach { id -> findViewById<android.widget.ImageButton>(id)?.imageTintList = iconTint }
    renderRemoteExtrasBar(force = true)
    // Touchpad icon is an ImageView (no button wrapper has the icon directly)
    findViewById<android.widget.ImageView>(R.id.iv_touchpad_icon)?.imageTintList = iconTint
    findViewById<android.widget.ImageView>(R.id.iv_dpad_icon)?.imageTintList = iconTint
    // App settings gear: tint with primaryText so it's visible in both modes
    findViewById<android.widget.ImageButton>(R.id.btn_app_settings)?.imageTintList =
        ColorStateList.valueOf(theme.primaryText)
    // Refresh title dropdown chevron & press ripple on in-place Dark <-> Light switches
    findViewById<TextView>(R.id.tv_main_title)?.apply {
        val d = resources.displayMetrics.density
        compoundDrawableTintList = ColorStateList.valueOf(theme.secondaryText)
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(ColorUtil.withAlpha(theme.primaryText, 0x22)),
            null,
            GradientDrawable().apply { cornerRadius = 12 * d; setColor(android.graphics.Color.WHITE) },
        )
    }
    refreshDevToolsButton(theme)
    applyDeviceAccentViews(theme)
    val padCueTint = ColorStateList.valueOf(theme.secondaryText)
    listOf(
        R.id.iv_pad_icon,
        R.id.iv_swipe_up,
        R.id.iv_swipe_down,
        R.id.iv_swipe_left,
        R.id.iv_swipe_right,
        R.id.iv_swipe_center,
    ).forEach { id ->
        findViewById<android.widget.ImageView>(id)?.imageTintList = padCueTint
    }
    findViewById<TextView>(R.id.tv_swipe_hint)?.setTextColor(theme.secondaryText)
    listOf(R.id.btn_pad_left_click, R.id.btn_pad_right_click).forEach { id ->
        findViewById<Button>(id)?.apply {
            setTextColor(theme.primaryText)
            backgroundTintList = ColorStateList.valueOf(theme.circleBtnBg)
        }
    }
    applyPcBodyTheme(theme)
    applyMediaNowPlayingTheme(theme)
    renderPcTransferBanner(com.nic.lgpower.devices.pc.PcFileTransferManager.currentState(), forceRestyle = true)
    if (noDeviceMode) renderEmptyDeviceBody(theme)
    applyMuteUi(currentMuted, force = true)
    // MainActivity's root paints theme.windowBg; clear default window drawable to avoid full-screen overdraw.
    window.setBackgroundDrawable(null)
    SystemBars.styleWindow(this, theme)
}

internal fun MainActivity.applyPcBodyTheme(theme: ThemeConfig) {
    val pcBody = vOrNull<View>(R.id.pc_remote_body) ?: return
    ThemeManager.applyToRoot(pcBody, theme)
    val pcD = resources.displayMetrics.density
    // PC touchpad & bottom keyboard pill
    findViewById<TextView>(R.id.pc_touchpad_hint)?.setTextColor(
        ColorUtil.withAlpha(theme.secondaryText, 0x8C)
    )
    findViewById<TextView>(R.id.pc_drag_badge)?.apply {
        background = GradientDrawable().apply {
            cornerRadius = 99f * pcD
            setColor(theme.btnAccentBg)
        }
        setTextColor(theme.btnAccentText)
    }
    findViewById<TextView>(R.id.pc_status_banner)?.apply {
        background = GradientDrawable().apply {
            cornerRadius = 99f * pcD
            setColor(theme.circleBtnBg)
            setStroke((1f * pcD).toInt(), theme.btnGhostBorder)
        }
        setTextColor(theme.primaryText)
    }
    findViewById<View>(R.id.pc_keyboard_input_row)?.background = GradientDrawable().apply {
        cornerRadius = 14f * pcD
        setColor(theme.surfaceBg)
        setStroke((1f * pcD).toInt(), theme.btnGhostBorder)
    }
    findViewById<EditText>(R.id.pc_keyboard_input)?.setTextColor(theme.primaryText)
    findViewById<TextView>(R.id.pc_keyboard_placeholder)?.setTextColor(
        ColorUtil.withAlpha(theme.secondaryText, 0x99)
    )
    listOf(
        R.id.btn_pc_key_left, R.id.btn_pc_key_up, R.id.btn_pc_key_down, R.id.btn_pc_key_right,
        R.id.btn_pc_key_tab, R.id.btn_pc_key_esc, R.id.btn_pc_key_bksp, R.id.btn_pc_key_del,
        R.id.btn_pc_key_enter, R.id.btn_pc_keyboard_close,
    )
        .forEach { id ->
            findViewById<TextView>(id)?.apply {
                setTextColor(theme.primaryText)
                background = GradientDrawable().apply {
                    cornerRadius = 8f * pcD
                    setColor(theme.circleBtnBg)
                    setStroke((1f * pcD).toInt(), theme.btnGhostBorder)
                }
            }
        }
    val seamColor = theme.btnGhostBorder
    findViewById<View>(R.id.pc_mouse_buttons_hdiv)?.setBackgroundColor(seamColor)
    findViewById<View>(R.id.pc_mouse_buttons_vdiv)?.setBackgroundColor(seamColor)
    stylePcClickZoneButton(findViewById(R.id.btn_pc_left_click), isLeft = true, pressed = false)
    stylePcClickZoneButton(findViewById(R.id.btn_pc_right_click), isLeft = false, pressed = false)
    refreshPcMouseButtonsVisibility()
    refreshPcModifierUi()
    refreshPcFnDrawerUi()
    applyPcMediaAndAudioTheme(theme)
}

/**
 * Lightweight accent-only refresh (4 views) used when switching between remotes that share
 * the same base theme so we never re-walk the entire hierarchy or rebuild all ripples.
 */
internal fun MainActivity.applyDeviceAccentViews(theme: ThemeConfig) {
    val deviceAccent = ThemeManager.getActiveAccentColor(this)
    val pcD = resources.displayMetrics.density
    vOrNull<View>(R.id.device_accent_glow)?.apply {
        if (deviceAccent != null) {
            val topAlpha = if (theme.statusBarLightIcons) 0x26 else 0x38
            val midAlpha = if (theme.statusBarLightIcons) 0x0C else 0x14
            visibility = View.VISIBLE
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    ColorUtil.withAlpha(deviceAccent, topAlpha),
                    ColorUtil.withAlpha(deviceAccent, midAlpha),
                    Color.TRANSPARENT,
                )
            )
        } else {
            visibility = View.GONE
        }
    }
    val okBtn = vOrNull<Button>(R.id.btn_ok)
    okBtn?.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        if (deviceAccent != null && ThemeManager.isAccentOkButtonEnabled(this@applyDeviceAccentViews)) {
            setColor(ColorUtil.mix(theme.dpadOkBg, deviceAccent, if (theme.statusBarLightIcons) 0.10f else 0.14f))
            setStroke((2.5f * pcD).toInt().coerceAtLeast(2), ColorUtil.withAlpha(deviceAccent, 0xCC))
        } else {
            setColor(theme.dpadOkBg)
        }
    }
    okBtn?.setTextColor(theme.primaryText)
    vOrNull<View>(R.id.pad_surface)?.background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 28f * pcD
        setColor(theme.dpadRingBg)
        if (deviceAccent != null) {
            setStroke((1.5f * pcD).toInt().coerceAtLeast(1), ColorUtil.withAlpha(deviceAccent, 0x70))
        }
    }
    vOrNull<View>(R.id.pc_touchpad_surface)?.background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 22f * pcD
        setColor(theme.surfaceBg)
        setStroke(
            ((if (deviceAccent != null) 1.5f else 1f) * pcD).toInt().coerceAtLeast(1),
            if (deviceAccent != null) ColorUtil.withAlpha(deviceAccent, 0x70) else theme.btnGhostBorder,
        )
    }
    applyMediaNowPlayingTheme(theme)
    renderPcTransferBanner(com.nic.lgpower.devices.pc.PcFileTransferManager.currentState(), forceRestyle = true)
    refreshAirMouseUi()
}

internal fun MainActivity.cycleNavPadMode() {
    navPadMode = if (hasPointerTouchpad()) {
        when (navPadMode) {
            MainActivity.NavPadMode.DPAD -> MainActivity.NavPadMode.TOUCHPAD
            MainActivity.NavPadMode.TOUCHPAD -> MainActivity.NavPadMode.SWIPE_PAD
            MainActivity.NavPadMode.SWIPE_PAD -> MainActivity.NavPadMode.DPAD
        }
    } else {
        if (navPadMode == MainActivity.NavPadMode.DPAD) MainActivity.NavPadMode.SWIPE_PAD else MainActivity.NavPadMode.DPAD
    }
    // Persist the user's chosen in-app pad per device so widgets and Lock Screen Remote stay in sync
    TvStore.activeId(appPrefs)?.let { activeId ->
        val persisted = when (navPadMode) {
            MainActivity.NavPadMode.TOUCHPAD -> QuickAccessPrefs.PadStartMode.TOUCHPAD
            MainActivity.NavPadMode.SWIPE_PAD -> QuickAccessPrefs.PadStartMode.SWIPE
            MainActivity.NavPadMode.DPAD -> QuickAccessPrefs.PadStartMode.DPAD
        }
        QuickAccessPrefs.setInAppPreferredPadMode(appPrefs, activeId, persisted)
        lastPadDefaultMode = navPadMode
        WidgetRenderer.refreshAllAsync(this)
        NotificationMiniRemote.sync(this, appPrefs)
    }
    if (navPadMode == MainActivity.NavPadMode.TOUCHPAD) {
        when {
            pcCouchMode -> {}
            shieldMode -> shieldMouseClient.connectIfPaired(shieldClient.deviceIp)
            else -> webOsClient.warmPointerSession()
        }
    }
    applyPadMode()
}

internal fun MainActivity.applyPadMode() {
    val padDefault = defaultNavPadMode()
    if (lastPadDefaultMode == null || lastPadDefaultMode != padDefault) {
        lastPadDefaultMode = padDefault
        navPadMode = padDefault
    }
    val useFullscreen = hasPointerTouchpad() &&
        TvStore.devBool(appPrefs, RemotePrefs.PREF_FULLSCREEN_TOUCHPAD, false) &&
        padDefault == MainActivity.NavPadMode.DPAD
    if (useFullscreen || (!hasPointerTouchpad() && navPadMode == MainActivity.NavPadMode.TOUCHPAD)) {
        navPadMode = MainActivity.NavPadMode.DPAD
    }

    val showPadSurface = navPadMode != MainActivity.NavPadMode.DPAD
    val isSwipe = navPadMode == MainActivity.NavPadMode.SWIPE_PAD
    val showMouseButtons = navPadMode == MainActivity.NavPadMode.TOUCHPAD && (pcCouchMode || (shieldMode && !androidTvMode))
    if (navPadMode == MainActivity.NavPadMode.TOUCHPAD && shieldMode && !androidTvMode && !isDemoActive()) {
        val ip = shieldClient.deviceIp
        if (ip.isNotBlank() && shieldMouseClient.isPaired(ip) && !shieldMouseClient.isReadyFor(ip)) {
            shieldMouseClient.connectIfPaired(ip)
        }
    }

    v<View>(R.id.dpad_group).visibility = if (showPadSurface) View.GONE else View.VISIBLE
    v<View>(R.id.pad_surface).visibility = if (showPadSurface) View.VISIBLE else View.GONE
    v<View>(R.id.iv_pad_icon).visibility = if (isSwipe) View.GONE else View.VISIBLE
    v<View>(R.id.swipe_pad_cues).visibility = if (isSwipe) View.VISIBLE else View.GONE
    v<View>(R.id.pad_mouse_buttons).visibility = if (showMouseButtons) View.VISIBLE else View.GONE

    // Keep the single top cycling button visible and label/icon it for the next mode in the cycle
    v<View>(R.id.touchpad_col).visibility = View.VISIBLE
    v<View>(R.id.dpad_btn_col).visibility = View.GONE

    val nextMode = when {
        useFullscreen -> MainActivity.NavPadMode.TOUCHPAD
        hasPointerTouchpad() -> when (navPadMode) {
            MainActivity.NavPadMode.DPAD -> MainActivity.NavPadMode.TOUCHPAD
            MainActivity.NavPadMode.TOUCHPAD -> MainActivity.NavPadMode.SWIPE_PAD
            MainActivity.NavPadMode.SWIPE_PAD -> MainActivity.NavPadMode.DPAD
        }
        else -> if (navPadMode == MainActivity.NavPadMode.DPAD) MainActivity.NavPadMode.SWIPE_PAD else MainActivity.NavPadMode.DPAD
    }
    val topIcon = v<android.widget.ImageView>(R.id.iv_touchpad_icon)
    val topLabel = v<TextView>(R.id.tv_touchpad_label)
    when (nextMode) {
        MainActivity.NavPadMode.TOUCHPAD -> {
            setImgRes(topIcon, R.drawable.ic_touchpad)
            topIcon.contentDescription = getString(R.string.remote_touchpad)
            topLabel.text = getString(R.string.remote_touchpad)
        }
        MainActivity.NavPadMode.SWIPE_PAD -> {
            setImgRes(topIcon, R.drawable.ic_swipe_pad)
            topIcon.contentDescription = getString(R.string.remote_swipe_pad)
            topLabel.text = getString(R.string.remote_swipe_pad)
        }
        MainActivity.NavPadMode.DPAD -> {
            setImgRes(topIcon, R.drawable.ic_dpad)
            topIcon.contentDescription = getString(R.string.remote_dpad_title)
            topLabel.text = getString(R.string.remote_dpad_title)
        }
    }
    refreshAirMouseUi()
}

internal fun MainActivity.applyVolumeVisibility() {
    val vis = if (TvStore.devBool(appPrefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true)) View.VISIBLE else View.INVISIBLE
    v<View>(R.id.volume_col).visibility = vis
    v<View>(R.id.volume_pill).visibility = vis
    applyBrightnessVisibility()
    applyPillOrder()
}

internal fun MainActivity.applyPillOrder() {
    val row = vOrNull<android.widget.LinearLayout>(R.id.pills_dpad_row) ?: return
    val vol = vOrNull<View>(R.id.volume_col) ?: return
    val right = vOrNull<View>(R.id.brightness_col) ?: return
    if (row.childCount < 3) return
    val swapped = RemotePrefs.isSwapPills(appPrefs)
    val isCurrentlySwapped = row.getChildAt(0) === right && row.getChildAt(row.childCount - 1) === vol
    if (swapped == isCurrentlySwapped) return
    val volLp = vol.layoutParams
    val rightLp = right.layoutParams
    row.removeView(vol)
    row.removeView(right)
    if (swapped) {
        row.addView(right, 0, rightLp)
        row.addView(vol, row.childCount, volLp)
    } else {
        row.addView(vol, 0, volLp)
        row.addView(right, row.childCount, rightLp)
    }
}

internal fun MainActivity.applyBrightnessVisibility() {
    val caps = activeMode.caps
    val show = when {
        pcMode -> false
        caps.supportsBrightnessPill && RightPill.get(appPrefs) != RightPill.CHANNEL ->
            TvStore.devBool(appPrefs, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, true)
        caps.supportsChannelPill ->
            TvStore.devBool(appPrefs, RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, caps.channelButtonsDefaultShown)
        else -> false
    }
    val vis = if (show) View.VISIBLE else View.INVISIBLE
    v<View>(R.id.brightness_col).visibility = vis
    v<View>(R.id.brightness_pill).visibility = vis
}

internal fun MainActivity.configureRightPill() {
    val caps = activeMode.caps
    val isChannel = !caps.supportsBrightnessPill || RightPill.get(appPrefs) == RightPill.CHANNEL
    val sig = "${if (isChannel) "ch" else "br"}|${highlightColor()}"
    if (lastRightPillSig == sig) return
    lastRightPillSig = sig
    if (isChannel) setupChannelPill() else setupBrightnessPill()
}

internal fun MainActivity.setupBrightnessPill() {
    v<View>(R.id.brightness_bar).visibility = View.VISIBLE
    v<android.widget.ImageButton>(R.id.btn_brightness_up).apply {
        setImgRes(this, R.drawable.ic_brightness_up)
        contentDescription = getString(R.string.remote_brightness_up)
    }
    v<android.widget.ImageButton>(R.id.btn_brightness_down).apply {
        setImgRes(this, R.drawable.ic_brightness_down)
        contentDescription = getString(R.string.remote_brightness_down)
    }
    fun stepBrightness(delta: Int) {
        val gen = switchGeneration
        if (brightnessAwaitingModeRead) {
            // Right after switching Picture Mode, read the new mode's backlight first so we step
            // from the TV's real level instead of the previous mode's stale cached value.
            AppExecutors.io {
                val fresh = webOsClient.getBrightness()
                runOnUiThread {
                    if (isFinishing || isDestroyed || switchGeneration != gen || !lgMode) return@runOnUiThread
                    brightnessAwaitingModeRead = false
                    val base = fresh ?: currentBrightness ?: 50
                    val lvl = (base + delta).coerceIn(0, 100)
                    setBrightnessBar(lvl)
                    brightnessWriteQueue.submit(lvl, gen) { webOsClient.setBrightness(it) }
                }
            }
            return
        }
        val lvl = ((currentBrightness ?: 50) + delta).coerceIn(0, 100)
        setBrightnessBar(lvl)
        brightnessWriteQueue.submit(lvl, gen) { webOsClient.setBrightness(it) }
    }
    setupPillDrag(
        pillId = R.id.brightness_pill,
        barId  = R.id.brightness_bar,
        getLevel = { currentBrightness },
        onTapUp   = { stepBrightness(+5) },
        onTapDown = { stepBrightness(-5) },
        onDragEnd = { level ->
            brightnessDragging = false
            brightnessAwaitingModeRead = false
            setBrightnessBar(level)
            val gen = switchGeneration
            brightnessWriteQueue.submit(level, gen) { lvl ->
                webOsClient.setBrightness(lvl)
                runOnUiThread {
                    if (switchGeneration == gen && lgMode && !isFinishing && !isDestroyed) {
                        scheduleBrightnessRefresh()
                    }
                }
            }
        },
        onDragMove = { level ->
            brightnessDragging = true
            brightnessAwaitingModeRead = false
            brightnessWriteQueue.submit(level, switchGeneration) { webOsClient.setBrightness(it) }
        },
        onDragCancel = {
            brightnessDragging = false
            brightnessWriteQueue.dropPending()
            // Restore displayed slider back to the TV's actual level instead of sending a cancelled drag
            currentBrightness?.let { setBrightnessBar(it, persist = false) }
            scheduleBrightnessRefresh(delayMs = 0L)
        },
        sliderEnabled = { true },
        swipeEnabled = { TvStore.devBool(appPrefs, RemotePrefs.PREF_BRIGHTNESS_SWIPE, true) },
        onActionUp = { scheduleBrightnessRefresh() }
    )
}

internal fun MainActivity.setupChannelPill() {
    val bar   = v<View>(R.id.brightness_bar)
    val label = v<TextView>(R.id.brightness_label)
    val pill  = v<View>(R.id.brightness_pill)
    bar.visibility = View.INVISIBLE
    label.text = ""
    v<android.widget.ImageButton>(R.id.btn_brightness_up).apply {
        setImgRes(this, R.drawable.ic_channel_up)
        contentDescription = getString(R.string.remote_channel_up)
    }
    v<android.widget.ImageButton>(R.id.btn_brightness_down).apply {
        setImgRes(this, R.drawable.ic_channel_down)
        contentDescription = getString(R.string.remote_channel_down)
    }
    val pillFrame = pill as? android.widget.FrameLayout
    val hlColor = highlightColor()
    val halfH = pill.layoutParams?.height?.div(2) ?: (115 * resources.displayMetrics.density).toInt()
    pill.findViewWithTag<View?>("pill_hl_top")?.let { pillFrame?.removeView(it) }
    pill.findViewWithTag<View?>("pill_hl_bot")?.let { pillFrame?.removeView(it) }
    val topHl = View(this).apply {
        tag = "pill_hl_top"; isClickable = false; isFocusable = false
        visibility = View.INVISIBLE; setBackgroundColor(hlColor)
    }
    val botHl = View(this).apply {
        tag = "pill_hl_bot"; isClickable = false; isFocusable = false
        visibility = View.INVISIBLE; setBackgroundColor(hlColor)
    }
    pillFrame?.addView(topHl, android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
    ).apply { gravity = android.view.Gravity.TOP })
    pillFrame?.addView(botHl, android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
    ).apply { gravity = android.view.Gravity.BOTTOM })
    val chHandler = Handler(Looper.getMainLooper())
    var chIsUp = true
    var chRepeating = false
    val chRepeatRunnable = object : Runnable {
        override fun run() {
            chRepeating = true
            pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            sendKeyCommand {
                dispatchActiveRemoteKey(if (chIsUp) RemoteKey.CH_UP else RemoteKey.CH_DOWN)
            }
            chHandler.postDelayed(this, 140L)
        }
    }
    val cancelChHold = {
        topHl.visibility = View.INVISIBLE; botHl.visibility = View.INVISIBLE
        chHandler.removeCallbacks(chRepeatRunnable)
        pill.parent?.requestDisallowInterceptTouchEvent(false)
        activeHoldReleases.remove(pill)
        chRepeating = false
    }
    pill.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                chIsUp = event.y < v.height / 2f
                chRepeating = false
                v.parent?.requestDisallowInterceptTouchEvent(true)
                if (chIsUp) { topHl.visibility = View.VISIBLE; botHl.visibility = View.INVISIBLE }
                else { topHl.visibility = View.INVISIBLE; botHl.visibility = View.VISIBLE }
                activeHoldReleases[v] = cancelChHold
                chHandler.postDelayed(chRepeatRunnable, 400L)
            }
            MotionEvent.ACTION_UP -> {
                val didRepeat = chRepeating
                cancelChHold()
                if (!didRepeat) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    sendKeyCommand {
                        dispatchActiveRemoteKey(if (chIsUp) RemoteKey.CH_UP else RemoteKey.CH_DOWN)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> cancelChHold()
        }
        true
    }
}

internal fun MainActivity.setupPillDrag(
    pillId: Int,
    barId: Int,
    getLevel: () -> Int?,
    onTapUp: () -> Unit,
    onTapDown: () -> Unit,
    onDragEnd: (Int) -> Unit,
    onDragMove: ((Int) -> Unit)? = null,
    onDragCancel: (() -> Unit)? = null,
    sliderEnabled: () -> Boolean = { true },
    swipeEnabled: () -> Boolean = { true },
    onActionUp: (() -> Unit)? = null
) {
    val pill = findViewById<View>(pillId)
    val bar  = findViewById<View>(barId)
    val pillHeightPx = resources.getDimensionPixelSize(R.dimen.dpad_size)
    val dragThreshold = 10 * resources.displayMetrics.density
    if (BuildConfig.DEBUG) demoDrags[pillId] = { from, to, ms ->
        val label = (pill.parent as? android.view.ViewGroup)?.getChildAt(0) as? TextView
        ValueAnimator.ofInt(from, to).apply {
            duration = ms
            interpolator = android.view.animation.DecelerateInterpolator(1.8f)
            addUpdateListener { a ->
                val level = a.animatedValue as Int
                setPillBarLevel(bar, level)
                label?.text = level.toString()
                onDragMove?.invoke(level)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { onDragEnd(to); onActionUp?.invoke() }
            })
            start()
        }
    }
    var startY = 0f
    var isDragging = false
    // A swipe with swiping off is neither a drag nor a tap, so lifting the finger must not
    // fall through to the half-pill tap.
    var swipeIgnored = false
    var lastHapticLevel = -1

    val repeatHandler = Handler(Looper.getMainLooper())
    var repeatIsUp = true
    var holdRepeating = false
    val repeatRunnable = object : Runnable {
        override fun run() {
            if (!isDragging && !swipeIgnored) {
                holdRepeating = true
                if (repeatIsUp) onTapUp() else onTapDown()
                pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                repeatHandler.postDelayed(this, 140L)
            }
        }
    }

    // Half-height highlight overlays — clipped to pill shape via clipToOutline on the FrameLayout
    val hlColor = highlightColor()
    val halfH = pillHeightPx / 2
    val pillFrame = pill as? android.widget.FrameLayout
    pill.findViewWithTag<View?>("pill_hl_top")?.let { pillFrame?.removeView(it) }
    pill.findViewWithTag<View?>("pill_hl_bot")?.let { pillFrame?.removeView(it) }
    val topHl = View(this).apply {
        tag = "pill_hl_top"; isClickable = false; isFocusable = false
        visibility = View.INVISIBLE; setBackgroundColor(hlColor)
    }
    val botHl = View(this).apply {
        tag = "pill_hl_bot"; isClickable = false; isFocusable = false
        visibility = View.INVISIBLE; setBackgroundColor(hlColor)
    }
    pillFrame?.addView(topHl, android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
    ).apply { gravity = android.view.Gravity.TOP })
    pillFrame?.addView(botHl, android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT, halfH
    ).apply { gravity = android.view.Gravity.BOTTOM })

    val cancelPillHold = {
        topHl.visibility = View.INVISIBLE; botHl.visibility = View.INVISIBLE
        pill.parent?.requestDisallowInterceptTouchEvent(false)
        repeatHandler.removeCallbacks(repeatRunnable)
        activeHoldReleases.remove(pill)
        holdRepeating = false
    }

    // Expose increment/decrement actions to TalkBack & Switch Access
    androidx.core.view.ViewCompat.setAccessibilityDelegate(
        pill,
        object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD)
                info.addAction(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean =
                when (action) {
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> {
                        onTapUp()
                        true
                    }
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> {
                        onTapDown()
                        true
                    }
                    else -> super.performAccessibilityAction(host, action, args)
                }
        },
    )

    pill.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = event.y
                isDragging = false
                swipeIgnored = false
                holdRepeating = false
                lastHapticLevel = -1
                repeatIsUp = event.y < pillHeightPx / 2f
                v.parent?.requestDisallowInterceptTouchEvent(true)
                if (repeatIsUp) { topHl.visibility = View.VISIBLE; botHl.visibility = View.INVISIBLE }
                else { topHl.visibility = View.INVISIBLE; botHl.visibility = View.VISIBLE }
                activeHoldReleases[v] = cancelPillHold
                if (!sliderEnabled()) {
                    if (repeatIsUp) onTapUp() else onTapDown()
                }
                repeatHandler.postDelayed(repeatRunnable, 400L)
                true
            }
            MotionEvent.ACTION_MOVE -> {
                if (sliderEnabled()) {
                    if (!isDragging && !swipeIgnored && abs(event.y - startY) > dragThreshold) {
                        topHl.visibility = View.INVISIBLE; botHl.visibility = View.INVISIBLE
                        repeatHandler.removeCallbacks(repeatRunnable)
                        holdRepeating = false
                        if (swipeEnabled()) isDragging = true else swipeIgnored = true
                    }
                    if (isDragging) {
                        val level = ((1f - event.y / pillHeightPx) * 100).toInt().coerceIn(0, 100)
                        setPillBarLevel(bar, level)
                        onDragMove?.invoke(level)
                        val parent = pill.parent as? android.view.ViewGroup
                        (parent?.getChildAt(0) as? TextView)?.text = level.toString()
                        if (lastHapticLevel == -1 || abs(level - lastHapticLevel) >= 3) {
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            lastHapticLevel = level
                        }
                    }
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                val didHoldRepeat = holdRepeating
                cancelPillHold()
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (sliderEnabled()) {
                    if (isDragging) {
                        val level = ((1f - event.y / pillHeightPx) * 100).toInt().coerceIn(0, 100)
                        onDragEnd(level)
                        // Clear temporary swipe gauge on stepping-only volume devices so a fake % never freezes on screen
                        if (pillId == R.id.volume_pill && !activeVolumeSupportsExactSlider()) {
                            setPillBarLevel(bar, 0)
                            ((pill.parent as? android.view.ViewGroup)?.getChildAt(0) as? TextView)?.text =
                                if (isVolumeRedirected()) (activeVolumeTarget()?.name?.take(8) ?: "") else ""
                        }
                    } else if (!swipeIgnored && !didHoldRepeat) {
                        if (event.y < pillHeightPx / 2f) onTapUp() else onTapDown()
                    }
                }
                onActionUp?.invoke()
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                val wasDragging = isDragging
                isDragging = false
                cancelPillHold()
                if (wasDragging && sliderEnabled()) {
                    // A system-cancelled drag (e.g. Back gesture) must never commit a stray level.
                    onDragCancel?.invoke()
                    if (pillId == R.id.volume_pill && !activeVolumeSupportsExactSlider()) {
                        setPillBarLevel(bar, 0)
                        ((pill.parent as? android.view.ViewGroup)?.getChildAt(0) as? TextView)?.text =
                            if (isVolumeRedirected()) (activeVolumeTarget()?.name?.take(8) ?: "") else ""
                    }
                }
                true
            }
            else -> false
        }
    }
}

/** GPU-only pill bar fill via bottom-anchored `scaleY` (zero `requestLayout` passes during drag). */
internal fun MainActivity.setPillBarLevel(bar: View, level: Int) {
    val pillH = if (bar.height > 0) bar.height.toFloat() else resources.getDimensionPixelSize(R.dimen.dpad_size).toFloat()
    bar.pivotY = pillH
    val targetScale = level.coerceIn(0, 100) / 100f
    if (bar.scaleY != targetScale) bar.scaleY = targetScale
}

internal fun MainActivity.scheduleVolumeRefresh() {
    statusHandler.removeCallbacks(volumeRefreshRunnable)
    statusHandler.postDelayed(volumeRefreshRunnable, 200)
}

internal fun MainActivity.applyMuteUi(muted: Boolean, force: Boolean = false) {
    currentMuted = muted
    val themeSig = lastAppliedVisualSig
    if (!force && lastAppliedMuted == muted && lastAppliedMuteThemeSig == themeSig) return
    lastAppliedMuted = muted
    lastAppliedMuteThemeSig = themeSig
    AppPrefs.setMuted(appPrefs, TvStore.active(appPrefs), muted)
    vOrNull<View>(R.id.volume_bar)?.backgroundTintList = ColorStateList.valueOf(
        if (muted) 0x66888888.toInt() else 0x664FC3F7.toInt()
    )
    val muteBtn = vOrNull<android.widget.ImageButton>(R.id.btn_mute) ?: return
    val theme = ThemeManager.getActiveTheme(this)
    val gd = (muteBtn.background as? GradientDrawable)?.mutate() as? GradientDrawable
        ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }.also { muteBtn.background = it }
    gd.shape = GradientDrawable.OVAL
    if (muted) {
        gd.setColor(theme.btnAccentBg)
        muteBtn.imageTintList = ColorStateList.valueOf(theme.btnAccentText)
    } else {
        gd.setColor(theme.circleBtnBg)
        muteBtn.imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
    }
}

internal fun MainActivity.setVolumeState(level: Int, muted: Boolean, persist: Boolean = true) {
    currentVolume = level
    if (persist) appPrefs.edit().putInt("last_volume", level).apply()
    vOrNull<TextView>(R.id.volume_label)?.text = level.toString()
    vOrNull<View>(R.id.volume_bar)?.let { setPillBarLevel(it, level) }
    applyMuteUi(muted)
}

internal fun MainActivity.scheduleBrightnessRefresh(delayMs: Long = 200L) {
    statusHandler.removeCallbacks(brightnessRefreshRunnable)
    statusHandler.postDelayed(brightnessRefreshRunnable, delayMs)
}

internal fun MainActivity.setBrightnessBar(level: Int, persist: Boolean = true) {
    currentBrightness = level
    if (persist) appPrefs.edit().putInt("last_brightness", level).apply()
    if (RightPill.get(appPrefs) == RightPill.CHANNEL) return
    vOrNull<TextView>(R.id.brightness_label)?.text = level.toString()
    vOrNull<View>(R.id.brightness_bar)?.let { setPillBarLevel(it, level) }
}

internal fun MainActivity.setScreenOffButton(isOff: Boolean) {
    currentScreenOff = isOff
    val btn = findViewById<android.widget.ImageButton>(R.id.btn_screen_off) ?: return
    val theme = ThemeManager.getActiveTheme(this)
    if (isOff) {
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(theme.btnAccentBg)
        }
        btn.imageTintList = ColorStateList.valueOf(theme.btnAccentText)
    } else {
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(theme.circleBtnBg)
        }
        btn.imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
    }
}
