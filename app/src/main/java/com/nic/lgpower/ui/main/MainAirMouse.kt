package com.nic.lgpower.ui.main

import com.nic.lgpower.ui.main.pc.*

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.ui.gestures.AirMouseEngine
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.AirMouseScrollWheelView
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.attachSheetDragToDismiss
import com.nic.lgpower.ui.views.createDraggableBottomSheet

/**
 * Gyroscope-based LG Magic Remote–style Air Mouse UI integration for MainActivity.
 *
 * Works across all 4 pointer-capable devices: LG webOS, NVIDIA Shield, Wi-Fi PC, and Bluetooth PC.
 * Automatically hides itself on phones without a hardware gyroscope and stops immediately on pause,
 * device switch, or exiting touchpad mode for 0% idle battery drain.
 */

internal fun MainActivity.isAirMouseEligibleForCurrentDevice(): Boolean =
    airMouseSupported &&
        activeMode.caps.supportsAirMouse &&
        AirMouseEngine.isEnabled(appPrefs, com.nic.lgpower.core.TvStore.activeId(appPrefs))

internal fun MainActivity.dispatchAirMouseMove(dx: Int, dy: Int) {
    if (isDemoActive()) return
    when {
        pcMode -> {
            if (pcSink().isConnected()) pcSink().move(dx, dy)
        }
        shieldMode -> {
            if (shieldMouseClient.isReadyFor(shieldClient.deviceIp)) {
                maybeAutoSwitchLinkedTvOnInput()
                shieldMouseClient.move(dx, dy)
            }
        }
        lgMode -> {
            if (tvConnected) webOsClient.pointerMove(dx, dy)
        }
    }
}

internal fun MainActivity.dispatchAirMouseScroll(delta: Int) {
    if (delta == 0) return
    if (isDemoActive()) {
        showDemoAction(if (delta > 0) "Scroll Up" else "Scroll Down")
        return
    }
    when {
        pcMode -> {
            if (pcSink().isConnected()) {
                maybeAutoSwitchLinkedTvOnInput()
                pcSink().scroll(wheel = delta, pan = 0)
            }
        }
        shieldMode -> {
            if (shieldMouseClient.isReadyFor(shieldClient.deviceIp)) {
                maybeAutoSwitchLinkedTvOnInput()
                shieldMouseClient.scroll(delta)
            }
        }
        lgMode -> {
            if (tvConnected) webOsClient.pointerScroll(0, delta)
        }
    }
}

internal fun MainActivity.bindAirMouseScrollWheel(wheel: AirMouseScrollWheelView?) {
    wheel ?: return
    wheel.onScroll = { delta -> dispatchAirMouseScroll(delta) }
    wheel.onInteractionChanged = { active ->
        if (active && !isDemoActive()) {
            when {
                pcMode -> pcSink().wakeLink()
                shieldMode -> {
                    val ip = shieldClient.deviceIp
                    if (ip.isNotBlank() && !shieldMouseClient.isPaired(ip)) {
                        promptShieldMousePairing()
                    } else if (ip.isNotBlank()) {
                        shieldMouseClient.connectIfPaired(ip)
                    }
                }
                lgMode -> webOsClient.warmPointerSession()
            }
        }
        if (isAirMouseActive) {
            airMouseController.setPaused(active, "scroll_${wheel.id}")
            if (!active) airMouseController.stabilizeForClick()
        }
    }
}

internal fun MainActivity.cycleAirMouseScrollSide(anchor: View? = null) {
    anchor?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    val next = AirMouseEngine.cycleScrollWheelSide(
        appPrefs,
        com.nic.lgpower.core.TvStore.activeId(appPrefs),
        activeMode.caps.type,
    )
    refreshAirMouseUi()
    if (isDemoActive()) showDemoAction(getString(next.descRes))
}

internal fun MainActivity.toggleAirMouse(anchor: View? = null) {
    anchor?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    if (isAirMouseActive) {
        stopAirMouse()
        if (isDemoActive()) showDemoAction("Air Mouse OFF")
        return
    }
    if (!isAirMouseEligibleForCurrentDevice()) return

    if (isDemoActive()) {
        val sens = AirMouseEngine.getSensitivity(appPrefs, com.nic.lgpower.core.TvStore.activeId(appPrefs))
        if (airMouseController.start(sens, airMouseBaseGainForActiveDevice())) {
            showDemoAction("Air Mouse ON")
        }
        return
    }

    // Ensure the target device's pointer session is ready before aiming
    when {
        pcMode -> {
            if (!pcSink().isConnected()) reconnectActivePc(userTappedBanner = false)
        }
        shieldMode -> {
            val ip = shieldClient.deviceIp
            if (ip.isNotBlank() && !shieldMouseClient.isPaired(ip)) {
                promptShieldMousePairing()
                return
            } else if (ip.isNotBlank()) {
                shieldMouseClient.connectIfPaired(ip)
            }
        }
        lgMode -> webOsClient.warmPointerSession()
    }

    val sens = AirMouseEngine.getSensitivity(appPrefs, com.nic.lgpower.core.TvStore.activeId(appPrefs))
    if (!airMouseController.start(sens, airMouseBaseGainForActiveDevice())) {
        Toast.makeText(this, getString(R.string.air_mouse_unavailable), Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.airMouseBaseGainForActiveDevice(): Float =
    com.nic.lgpower.ui.gestures.PointerSinks.baseGainForType(activeMode.caps.type)

internal fun MainActivity.showAirMouseSensitivityPicker(anchor: View? = null) {
    anchor?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    val devId = com.nic.lgpower.core.TvStore.activeId(appPrefs)
    val showClickSize = pcMode || shieldMode
    showAirMouseOptionsSheet(
        prefs = appPrefs,
        deviceId = devId,
        showClickButtonSize = showClickSize,
        onSensitivitySelected = { v ->
            if (airMouseControllerInitialized) {
                airMouseController.setSensitivity(v)
                airMouseController.setBaseGain(airMouseBaseGainForActiveDevice())
            }
        },
        onClickSizeSelected = {
            refreshAirMouseUi()
        },
    )
}

/**
 * Shared live Air Mouse options sheet (Sensitivity + Click Button Size) triggered by long-pressing
 * the Air pill in MainActivity or QuickPadActivity. Uses a light scrim so users can watch the
 * Left/Right click buttons resize live behind the sheet as they pick a preset.
 */
internal fun Activity.showAirMouseOptionsSheet(
    prefs: SharedPreferences,
    deviceId: String?,
    showClickButtonSize: Boolean,
    onSensitivitySelected: (Float) -> Unit,
    onClickSizeSelected: (AirMouseEngine.ClickButtonSize) -> Unit = {},
) {
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val onAccent = ColorUtil.contrastText(accent)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val sheet = createDraggableBottomSheet(theme, horizontalPaddingDp = 18, bottomPaddingDp = 22)
    sheet.dialog.window?.setDimAmount(0.36f)
    val root = sheet.sheetRoot

    root.addView(TextView(this).apply {
        text = getString(R.string.air_mouse_options_title)
        textSize = 16.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        setPadding(dp(2), dp(2), dp(2), dp(12))
    })

    fun addSectionLabel(textRes: Int, topMarginDp: Int = 0) {
        root.addView(TextView(this).apply {
            text = getString(textRes)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.secondaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(topMarginDp)
                bottomMargin = dp(8)
            }
        })
    }

    fun styleChip(chip: TextView, selected: Boolean) {
        chip.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 99f * d
            if (selected) {
                setColor(accent)
            } else {
                setColor(theme.surfaceBg)
                setStroke(dp(1).coerceAtLeast(1), theme.btnGhostBorder)
            }
        }
        chip.setTextColor(if (selected) onAccent else theme.primaryText)
        chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    // 1. Sensitivity presets
    addSectionLabel(R.string.settings_air_mouse_sensitivity)
    var selectedSens = AirMouseEngine.getSensitivity(prefs, deviceId)
    val sensWrap = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val sensChips = mutableListOf<Pair<Float, TextView>>()
    AirMouseEngine.SENSITIVITY_PRESETS.forEach { preset ->
        val chip = TextView(this).apply {
            text = getString(preset.labelRes)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            isClickable = true
            isFocusable = true
            styleChip(this, kotlin.math.abs(preset.multiplier - selectedSens) < 0.05f)
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                selectedSens = preset.multiplier
                AirMouseEngine.setSensitivity(prefs, deviceId, preset.multiplier)
                sensChips.forEach { (m, tv) -> styleChip(tv, kotlin.math.abs(m - selectedSens) < 0.05f) }
                onSensitivitySelected(preset.multiplier)
            }
        }
        sensChips += preset.multiplier to chip
        sensWrap.addView(chip)
    }
    root.addView(sensWrap)

    // 2. Click Button Size presets (when device has Left/Right click buttons)
    if (showClickButtonSize) {
        addSectionLabel(R.string.settings_air_mouse_click_size, topMarginDp = 16)
        var selectedSize = AirMouseEngine.getClickButtonSize(prefs, deviceId)
        val sizeWrap = WrapLayout(this).apply {
            hGapPx = dp(8)
            vGapPx = dp(8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val sizeChips = mutableListOf<Pair<AirMouseEngine.ClickButtonSize, TextView>>()
        AirMouseEngine.ClickButtonSize.entries.forEach { preset ->
            val chip = TextView(this).apply {
                text = getString(preset.labelRes)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(9), dp(14), dp(9))
                isClickable = true
                isFocusable = true
                styleChip(this, preset == selectedSize)
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    selectedSize = preset
                    AirMouseEngine.setClickButtonSize(prefs, deviceId, preset)
                    sizeChips.forEach { (s, tv) -> styleChip(tv, s == selectedSize) }
                    onClickSizeSelected(preset)
                }
            }
            sizeChips += preset to chip
            sizeWrap.addView(chip)
        }
        root.addView(sizeWrap)
    }

    attachSheetDragToDismiss(sheet.dialog, sheet.sheetRoot, sheet.handleZone)
    sheet.show()
}

internal fun MainActivity.syncAirMouseOrientationLock(active: Boolean) {
    com.nic.lgpower.ui.gestures.PointerSinks.syncOrientationLock(this, active)
    if (active && needsLowLatencyWifi()) {
        com.nic.lgpower.core.network.LowLatencyWifi.acquire(this, com.nic.lgpower.core.network.LowLatencyWifi.HOLDER_AIR_MOUSE)
    } else {
        com.nic.lgpower.core.network.LowLatencyWifi.release(com.nic.lgpower.core.network.LowLatencyWifi.HOLDER_AIR_MOUSE)
    }
}

internal fun MainActivity.stopAirMouse() {
    airMouseTypingPulseRunnable?.let { statusHandler.removeCallbacks(it) }
    airMouseTypingPulseRunnable = null
    airMouseTypingPulseActive = false
    if (isAirMouseActive) {
        airMouseController.stop()
    }
    syncAirMouseOrientationLock(false)
}

internal fun MainActivity.onSoftKeyboardVisibilityChanged(visible: Boolean) {
    if (softKeyboardVisible == visible) return
    softKeyboardVisible = visible
    if (visible) {
        airMouseTypingPulseRunnable?.let { statusHandler.removeCallbacks(it) }
        airMouseTypingPulseRunnable = null
        airMouseTypingPulseActive = false
    }
    if (airMouseControllerInitialized && isAirMouseActive) {
        airMouseController.setKeyboardPaused(visible)
        refreshAirMouseUi()
    }
}

/**
 * Briefly pauses Air Mouse cursor motion when keystrokes arrive (e.g. from a hardware/Bluetooth
 * keyboard or during the IME slide-in transition before WindowInsets report the keyboard visible).
 */
internal fun MainActivity.pauseAirMouseForTypingPulse() {
    if (!isAirMouseActive) return
    if (softKeyboardVisible) {
        airMouseController.setKeyboardPaused(true)
        return
    }
    airMouseTypingPulseRunnable?.let { statusHandler.removeCallbacks(it) }
    val wasActive = airMouseTypingPulseActive
    airMouseTypingPulseActive = true
    airMouseController.setKeyboardPaused(true)
    if (!wasActive) refreshAirMouseUi()
    val resume = Runnable {
        airMouseTypingPulseRunnable = null
        airMouseTypingPulseActive = false
        if (airMouseControllerInitialized && isAirMouseActive) {
            airMouseController.setKeyboardPaused(softKeyboardVisible)
            refreshAirMouseUi()
        }
    }
    airMouseTypingPulseRunnable = resume
    statusHandler.postDelayed(resume, 900L)
}

internal fun MainActivity.cancelAllScrollWheels() {
    listOf(
        R.id.pc_air_mouse_scroll_left,
        R.id.pc_air_mouse_scroll_right,
        R.id.pad_air_mouse_scroll_left,
        R.id.pad_air_mouse_scroll_right,
        R.id.touchpad_air_mouse_scroll_left,
        R.id.touchpad_air_mouse_scroll_right,
    ).forEach { id ->
        vOrNull<AirMouseScrollWheelView>(id)?.cancelInteraction()
    }
}

internal fun MainActivity.refreshAirMouseUi() {
    val eligible = isAirMouseEligibleForCurrentDevice()
    val overlayVisible = vOrNull<View>(R.id.touchpad_overlay)?.visibility == View.VISIBLE
    val pcTrackpadVisible = pcMode && !pcCouchMode
    val inlineTouchpadVisible = !pcTrackpadVisible && navPadMode == MainActivity.NavPadMode.TOUCHPAD

    val canStayActive = eligible && (pcTrackpadVisible || inlineTouchpadVisible || overlayVisible)
    if (!canStayActive && isAirMouseActive) {
        airMouseController.stop()
        syncAirMouseOrientationLock(false)
        return
    }
    updateBackCallback()

    val active = isAirMouseActive
    val pausedForKeyboard = active && (softKeyboardVisible || airMouseTypingPulseActive)
    if (active) {
        airMouseController.setKeyboardPaused(pausedForKeyboard)
    }
    syncAirMouseOrientationLock(active)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val accentColor = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val onAccent = ColorUtil.contrastText(accentColor)

    fun stylePill(pill: View?, icon: ImageView?, label: TextView?, visible: Boolean, radiusDp: Float) {
        if (pill == null) return
        pill.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        pill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * d
            when {
                pausedForKeyboard -> {
                    setColor(ColorUtil.withAlpha(accentColor, 0x38))
                    setStroke((1.5f * d).toInt().coerceAtLeast(1), accentColor)
                }
                active -> setColor(accentColor)
                else -> {
                    setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xCC))
                    setStroke((1f * d).toInt().coerceAtLeast(1), theme.btnGhostBorder)
                }
            }
        }
        val fg = if (active && !pausedForKeyboard) onAccent else theme.primaryText
        icon?.imageTintList = ColorStateList.valueOf(fg)
        label?.setTextColor(fg)
    }

    val scrollSide = AirMouseEngine.getScrollWheelSide(
        appPrefs,
        com.nic.lgpower.core.TvStore.activeId(appPrefs),
        activeMode.caps.type,
    )
    val supportsScrollWheel = activeMode.caps.supportsAirMouse

    fun styleScrollToggle(
        pill: View?,
        icon: ImageView?,
        label: TextView?,
        visible: Boolean,
        radiusDp: Float,
        gapDp: Float,
        gapIsStart: Boolean,
        hasNeighborPill: Boolean,
    ) {
        if (pill == null) return
        pill.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        (pill.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
            val gapPx = if (hasNeighborPill) (gapDp * d).toInt() else 0
            if (gapIsStart) {
                if (lp.marginStart != gapPx) {
                    lp.marginStart = gapPx
                    pill.layoutParams = lp
                }
            } else {
                if (lp.marginEnd != gapPx) {
                    lp.marginEnd = gapPx
                    pill.layoutParams = lp
                }
            }
        }
        val enabled = scrollSide != AirMouseEngine.ScrollWheelSide.OFF
        pill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * d
            setColor(ColorUtil.withAlpha(theme.circleBtnBg, if (enabled) 0xCC else 0xA6))
            setStroke(
                (1f * d).toInt().coerceAtLeast(1),
                if (enabled) ColorUtil.withAlpha(accentColor, 0x88) else theme.btnGhostBorder,
            )
        }
        val fg = if (enabled) theme.primaryText else theme.secondaryText
        icon?.setImageResource(scrollSide.iconRes)
        icon?.imageTintList = ColorStateList.valueOf(fg)
        label?.text = getString(scrollSide.shortLabelRes)
        label?.setTextColor(fg)
        val desc = getString(scrollSide.descRes)
        pill.contentDescription = desc
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            pill.tooltipText = desc
        }
    }

    fun styleScrollWheel(wheel: AirMouseScrollWheelView?, visible: Boolean) {
        if (wheel == null) return
        if (!visible) {
            wheel.cancelInteraction()
            wheel.visibility = View.GONE
            return
        }
        wheel.applyTheme(theme, accentColor)
        wheel.visibility = View.VISIBLE
    }

    // 1. Inline touchpad pill + scroll-side toggle + center hint + left/right scroll wheels
    val showInlineAirPill = eligible && inlineTouchpadVisible
    val showInlineScrollBase = supportsScrollWheel && inlineTouchpadVisible
    val showInlineLeft = showInlineScrollBase && scrollSide.showLeft
    val showInlineRight = showInlineScrollBase && scrollSide.showRight
    stylePill(
        vOrNull(R.id.btn_pad_air_mouse),
        vOrNull(R.id.iv_pad_air_mouse),
        vOrNull(R.id.tv_pad_air_mouse),
        visible = showInlineAirPill,
        radiusDp = 14f,
    )
    styleScrollToggle(
        vOrNull(R.id.btn_pad_scroll_toggle),
        vOrNull(R.id.iv_pad_scroll_toggle),
        label = null,
        visible = showInlineScrollBase,
        radiusDp = 14f,
        gapDp = 5f,
        gapIsStart = false,
        hasNeighborPill = showInlineAirPill,
    )
    styleScrollWheel(vOrNull(R.id.pad_air_mouse_scroll_left), visible = showInlineLeft)
    styleScrollWheel(vOrNull(R.id.pad_air_mouse_scroll_right), visible = showInlineRight)
    vOrNull<View>(R.id.iv_pad_icon)?.visibility =
        if (inlineTouchpadVisible && !active) View.VISIBLE else View.GONE
    vOrNull<TextView>(R.id.tv_pad_air_hint)?.apply {
        visibility = if (inlineTouchpadVisible && active) View.VISIBLE else View.GONE
        text = getString(if (pausedForKeyboard) R.string.air_mouse_typing_paused_hint else R.string.remote_air_mouse_pad_hint)
        setTextColor(ColorUtil.withAlpha(theme.primaryText, 0x88))
        val leftPad = if (showInlineLeft) (52f * d).toInt() else (14f * d).toInt()
        val rightPad = if (showInlineRight) (52f * d).toInt() else (14f * d).toInt()
        setPadding(leftPad, paddingTop, rightPad, paddingBottom)
    }
    refreshInlinePadAirMouseClickButtons(active && !pausedForKeyboard, inlineTouchpadVisible, d)

    // 2. Fullscreen touchpad overlay pill + scroll-side toggle + hint + left/right scroll wheels
    val showOverlayAirPill = eligible && overlayVisible
    val showOverlayScrollBase = supportsScrollWheel && overlayVisible
    stylePill(
        vOrNull(R.id.btn_touchpad_air_mouse),
        vOrNull(R.id.iv_touchpad_air_mouse),
        vOrNull(R.id.tv_touchpad_air_mouse),
        visible = showOverlayAirPill,
        radiusDp = 18f,
    )
    styleScrollToggle(
        vOrNull(R.id.btn_touchpad_scroll_toggle),
        vOrNull(R.id.iv_touchpad_scroll_toggle),
        vOrNull(R.id.tv_touchpad_scroll_toggle),
        visible = showOverlayScrollBase,
        radiusDp = 18f,
        gapDp = 8f,
        gapIsStart = true,
        hasNeighborPill = showOverlayAirPill,
    )
    val showOverlayLeft = showOverlayScrollBase && scrollSide.showLeft
    val showOverlayRight = showOverlayScrollBase && scrollSide.showRight
    styleScrollWheel(vOrNull(R.id.touchpad_air_mouse_scroll_left), visible = showOverlayLeft)
    styleScrollWheel(vOrNull(R.id.touchpad_air_mouse_scroll_right), visible = showOverlayRight)
    vOrNull<TextView>(R.id.touchpad_hint)?.apply {
        if (overlayVisible) {
            text = when {
                pausedForKeyboard -> getString(R.string.air_mouse_typing_paused_hint)
                active -> getString(R.string.air_mouse_overlay_hint)
                else -> getString(R.string.remote_touchpad_drag_hint)
            }
            if (active) visibility = View.VISIBLE
            val leftPad = if (showOverlayLeft) (68f * d).toInt() else (20f * d).toInt()
            val rightPad = if (showOverlayRight) (68f * d).toInt() else (20f * d).toInt()
            setPadding(leftPad, paddingTop, rightPad, paddingBottom)
        }
    }
    refreshOverlayAirMouseClickButtons(active && !pausedForKeyboard, overlayVisible, d)

    // 3. PC Trackpad pill + scroll-side toggle + hint + left/right scroll wheels
    val showPcAirPill = eligible && pcTrackpadVisible
    val showPcScrollBase = supportsScrollWheel && pcTrackpadVisible
    val showPcLeft = showPcScrollBase && scrollSide.showLeft
    val showPcRight = showPcScrollBase && scrollSide.showRight
    stylePill(
        vOrNull(R.id.btn_pc_air_mouse),
        vOrNull(R.id.iv_pc_air_mouse),
        vOrNull(R.id.tv_pc_air_mouse),
        visible = showPcAirPill,
        radiusDp = 99f,
    )
    styleScrollToggle(
        vOrNull(R.id.btn_pc_scroll_toggle),
        vOrNull(R.id.iv_pc_scroll_toggle),
        label = null,
        visible = showPcScrollBase,
        radiusDp = 99f,
        gapDp = 6f,
        gapIsStart = false,
        hasNeighborPill = showPcAirPill,
    )
    styleScrollWheel(vOrNull(R.id.pc_air_mouse_scroll_left), visible = showPcLeft)
    styleScrollWheel(vOrNull(R.id.pc_air_mouse_scroll_right), visible = showPcRight)
    vOrNull<TextView>(R.id.pc_touchpad_hint)?.apply {
        if (pcTrackpadVisible) {
            text = when {
                pausedForKeyboard -> getString(R.string.air_mouse_typing_paused_hint)
                active -> getString(R.string.air_mouse_pc_hint)
                else -> getString(R.string.pc_trackpad_hint)
            }
            val leftPad = if (showPcLeft) (68f * d).toInt() else (20f * d).toInt()
            val rightPad = if (showPcRight) (68f * d).toInt() else (20f * d).toInt()
            setPadding(leftPad, paddingTop, rightPad, paddingBottom)
        }
    }
    if (pcTrackpadVisible) {
        refreshPcMouseButtonsVisibility()
    }
}

private fun MainActivity.refreshInlinePadAirMouseClickButtons(
    active: Boolean,
    inlineTouchpadVisible: Boolean,
    d: Float,
) {
    val row = vOrNull<View>(R.id.pad_mouse_buttons) ?: return
    val basePx = (38f * d).toInt()
    val surfaceH = vOrNull<View>(R.id.pad_surface)?.height ?: 0
    val buttonsShown = inlineTouchpadVisible && row.visibility == View.VISIBLE
    val sizePreset = AirMouseEngine.getClickButtonSize(appPrefs, com.nic.lgpower.core.TvStore.activeId(appPrefs))
    val targetH = if (active && buttonsShown) {
        sizePreset.computeHeightPx(
            baseHeightPx = basePx,
            surfaceHeightPx = surfaceH,
            density = d,
            topReservePx = (86f * d).toInt(),
        )
    } else {
        basePx
    }
    row.layoutParams?.let { lp ->
        if (lp.height != targetH) {
            lp.height = targetH
            row.layoutParams = lp
        }
    }
    val extraBottom = if (buttonsShown) targetH + (12f * d).toInt() else 0
    vOrNull<View>(R.id.tv_pad_air_hint)?.let { hint ->
        (hint.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
            val desiredTop = if (buttonsShown && active) (34f * d).toInt() else 0
            if (lp.topMargin != desiredTop || lp.bottomMargin != extraBottom) {
                lp.topMargin = desiredTop
                lp.bottomMargin = extraBottom
                hint.layoutParams = lp
            }
        }
    }
    val baseWheelH = (108f * d).toInt()
    val wheelTopReserve = (42f * d).toInt()
    val wheelBottomMargin = if (buttonsShown && active && targetH > basePx) {
        targetH + (14f * d).toInt()
    } else {
        (4f * d).toInt()
    }
    val availForWheel = if (surfaceH > 0) (surfaceH - wheelTopReserve - wheelBottomMargin).coerceAtLeast((44f * d).toInt()) else baseWheelH
    val targetWheelH = if (buttonsShown && active && targetH > basePx) {
        minOf(baseWheelH, availForWheel)
    } else {
        baseWheelH
    }
    listOf(R.id.pad_air_mouse_scroll_left, R.id.pad_air_mouse_scroll_right).forEach { id ->
        vOrNull<View>(id)?.let { wheel ->
            (wheel.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
                val desiredTop = if (buttonsShown && active && targetH > basePx) wheelTopReserve else 0
                if (lp.height != targetWheelH || lp.bottomMargin != wheelBottomMargin || lp.topMargin != desiredTop) {
                    lp.height = targetWheelH
                    lp.topMargin = desiredTop
                    lp.bottomMargin = wheelBottomMargin
                    wheel.layoutParams = lp
                }
            }
        }
    }
}

private fun MainActivity.refreshOverlayAirMouseClickButtons(
    active: Boolean,
    overlayVisible: Boolean,
    d: Float,
) {
    val row = vOrNull<View>(R.id.touchpad_overlay_buttons_row) ?: return
    val basePx = (72f * d).toInt()
    val overlayH = vOrNull<View>(R.id.touchpad_overlay)?.height ?: 0
    val sizePreset = AirMouseEngine.getClickButtonSize(appPrefs, com.nic.lgpower.core.TvStore.activeId(appPrefs))
    val targetH = if (active && overlayVisible) {
        sizePreset.computeHeightPx(
            baseHeightPx = basePx,
            surfaceHeightPx = overlayH,
            density = d,
            topReservePx = (260f * d).toInt(),
        )
    } else {
        basePx
    }
    row.layoutParams?.let { lp ->
        if (lp.height != targetH) {
            lp.height = targetH
            row.layoutParams = lp
        }
    }
}
