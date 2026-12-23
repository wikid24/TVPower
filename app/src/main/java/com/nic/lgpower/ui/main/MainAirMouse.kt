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

internal fun MainActivity.stopAirMouse() {
    if (isAirMouseActive) {
        airMouseController.stop()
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
        return
    }
    updateBackCallback()

    val active = isAirMouseActive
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
                setColor(ColorUtil.withAlpha(theme.surfaceBg, 0xCC))
                setStroke((1f * d).toInt().coerceAtLeast(1), theme.btnGhostBorder)
            }
        }
        val fg = if (active) onAccent else theme.primaryText
        icon?.imageTintList = ColorStateList.valueOf(fg)
        label?.setTextColor(fg)
    }

    // 1. Inline touchpad pill + center hint
    stylePill(
        vOrNull(R.id.btn_pad_air_mouse),
        vOrNull(R.id.iv_pad_air_mouse),
        vOrNull(R.id.tv_pad_air_mouse),
        visible = eligible && inlineTouchpadVisible,
        radiusDp = 14f,
    )
    vOrNull<View>(R.id.iv_pad_icon)?.visibility =
        if (inlineTouchpadVisible && !active) View.VISIBLE else View.GONE
    vOrNull<TextView>(R.id.tv_pad_air_hint)?.apply {
        visibility = if (inlineTouchpadVisible && active) View.VISIBLE else View.GONE
        setTextColor(ColorUtil.withAlpha(theme.primaryText, 0x88))
    }

    // 2. Fullscreen touchpad overlay pill + hint
    stylePill(
        vOrNull(R.id.btn_touchpad_air_mouse),
        vOrNull(R.id.iv_touchpad_air_mouse),
        vOrNull(R.id.tv_touchpad_air_mouse),
        visible = eligible && overlayVisible,
        radiusDp = 18f,
    )
    vOrNull<TextView>(R.id.touchpad_hint)?.apply {
        if (overlayVisible) {
            text = if (active) {
                getString(R.string.air_mouse_overlay_hint)
            } else {
                getString(R.string.remote_touchpad_drag_hint)
            }
            if (active) visibility = View.VISIBLE
        }
    }

    // 3. PC Trackpad pill + hint
    stylePill(
        vOrNull(R.id.btn_pc_air_mouse),
        vOrNull(R.id.iv_pc_air_mouse),
        vOrNull(R.id.tv_pc_air_mouse),
        visible = eligible && pcTrackpadVisible,
        radiusDp = 15f,
    )
    vOrNull<TextView>(R.id.pc_touchpad_hint)?.apply {
        if (pcTrackpadVisible) {
            text = if (active) getString(R.string.air_mouse_pc_hint) else getString(R.string.pc_trackpad_hint)
        }
    }
}
