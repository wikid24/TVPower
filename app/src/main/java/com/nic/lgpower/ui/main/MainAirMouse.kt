package com.nic.lgpower.ui.main

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.AirMouseEngine
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.AirMouseScrollWheelView
import com.nic.lgpower.ui.views.showPickerSheet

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
            if (shieldMouseClient.isReady()) {
                maybeAutoSwitchLinkedTvOnInput()
                shieldMouseClient.move(dx, dy)
            }
        }
        lgMode -> {
            if (tvConnected) client.pointerMove(dx, dy)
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
            if (shieldMouseClient.isReady()) {
                maybeAutoSwitchLinkedTvOnInput()
                shieldMouseClient.scroll(delta)
            }
        }
        lgMode -> {
            if (tvConnected) client.pointerScroll(0, delta)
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
                lgMode -> client.warmPointerSession()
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
        lgMode -> client.warmPointerSession()
    }

    val sens = AirMouseEngine.getSensitivity(appPrefs, com.nic.lgpower.core.TvStore.activeId(appPrefs))
    if (!airMouseController.start(sens, airMouseBaseGainForActiveDevice())) {
        Toast.makeText(this, getString(R.string.air_mouse_unavailable), Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.airMouseBaseGainForActiveDevice(): Float = when {
    lgMode -> 1050f
    shieldMode -> 920f
    else -> 1750f // Desktop monitors (1080p–4K / multi-monitor) need higher default cursor speed
}

internal fun MainActivity.showAirMouseSensitivityPicker(anchor: View? = null) {
    anchor?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    val devId = com.nic.lgpower.core.TvStore.activeId(appPrefs)
    val cur = AirMouseEngine.getSensitivity(appPrefs, devId)
    val items = AirMouseEngine.SENSITIVITY_PRESETS.map { preset ->
        Triple(preset.multiplier.toString(), getString(preset.labelRes), kotlin.math.abs(preset.multiplier - cur) < 0.05f)
    }
    showPickerSheet(getString(R.string.settings_air_mouse_sensitivity), items) { picked ->
        picked.toFloatOrNull()?.let { v ->
            AirMouseEngine.setSensitivity(appPrefs, devId, v)
            if (airMouseControllerInitialized) {
                airMouseController.setSensitivity(v)
                airMouseController.setBaseGain(airMouseBaseGainForActiveDevice())
            }
        }
    }
}

internal fun MainActivity.syncAirMouseOrientationLock(active: Boolean) {
    val desired = if (active) {
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
    } else {
        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    if (requestedOrientation != desired) {
        runCatching { requestedOrientation = desired }
    }
}

internal fun MainActivity.stopAirMouse() {
    if (isAirMouseActive) {
        airMouseController.stop()
    }
    syncAirMouseOrientationLock(false)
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
            if (active) {
                setColor(accentColor)
            } else {
                setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xCC))
                setStroke((1f * d).toInt().coerceAtLeast(1), theme.btnGhostBorder)
            }
        }
        val fg = if (active) onAccent else theme.primaryText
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
        setTextColor(ColorUtil.withAlpha(theme.primaryText, 0x88))
        val leftPad = if (showInlineLeft) (52f * d).toInt() else (14f * d).toInt()
        val rightPad = if (showInlineRight) (52f * d).toInt() else (14f * d).toInt()
        setPadding(leftPad, paddingTop, rightPad, paddingBottom)
    }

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
            text = if (active) {
                getString(R.string.air_mouse_overlay_hint)
            } else {
                getString(R.string.remote_touchpad_drag_hint)
            }
            if (active) visibility = View.VISIBLE
            val leftPad = if (showOverlayLeft) (68f * d).toInt() else (20f * d).toInt()
            val rightPad = if (showOverlayRight) (68f * d).toInt() else (20f * d).toInt()
            setPadding(leftPad, paddingTop, rightPad, paddingBottom)
        }
    }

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
            text = if (active) getString(R.string.air_mouse_pc_hint) else getString(R.string.pc_trackpad_hint)
            val leftPad = if (showPcLeft) (68f * d).toInt() else (20f * d).toInt()
            val rightPad = if (showPcRight) (68f * d).toInt() else (20f * d).toInt()
            setPadding(leftPad, paddingTop, rightPad, paddingBottom)
        }
    }
}
