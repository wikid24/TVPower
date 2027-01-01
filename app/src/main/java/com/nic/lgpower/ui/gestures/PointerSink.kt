package com.nic.lgpower.ui.gestures

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import com.nic.lgpower.core.TvStore

/**
 * Unified pointer destination for Touchpad, Air Mouse, and Scroll Wheel input across
 * LG webOS, NVIDIA Shield, Wi-Fi PC, and Bluetooth PC.
 */
interface PointerSink {
    val baseGain: Float
    fun move(dx: Int, dy: Int)
    fun scroll(delta: Int)
}

object PointerSinks {
    const val GAIN_LG_WEBOS = 1050f
    const val GAIN_SHIELD = 920f
    const val GAIN_PC = 1750f

    /** Canonical Air Mouse cursor gain per device type (shared by MainActivity & QuickPadActivity). */
    fun baseGainForType(deviceType: String?): Float = when (deviceType) {
        TvStore.TYPE_WEBOS -> GAIN_LG_WEBOS
        TvStore.TYPE_SHIELD -> GAIN_SHIELD
        else -> GAIN_PC // Desktop monitors (1080p–4K / multi-monitor) need higher default cursor speed
    }

    /**
     * Locks or releases Activity screen orientation while Air Mouse is active.
     * Skips Android 8.0 (API 26) where setting orientation on a translucent Activity throws.
     */
    fun syncOrientationLock(activity: Activity, active: Boolean, isTranslucent: Boolean = false) {
        if (isTranslucent && Build.VERSION.SDK_INT == Build.VERSION_CODES.O) return
        val desired = if (active) {
            ActivityInfo.SCREEN_ORIENTATION_LOCKED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (activity.requestedOrientation != desired) {
            runCatching { activity.requestedOrientation = desired }
        }
    }
}

/**
 * Shared Air Mouse session coordinator used by [com.nic.lgpower.ui.quickpad.QuickPadActivity]
 * and other pointer hosts: lazily allocates [AirMouseController], synchronizes orientation lock,
 * and safely ignores pause/stop calls when never started.
 */
class AirMouseSessionHost(
    private val activity: Activity,
    private val isTranslucent: Boolean = false,
    private val onMove: (dx: Int, dy: Int) -> Unit,
    private val onStateChanged: (active: Boolean) -> Unit,
) {
    private var controller: AirMouseController? = null

    val isSupported: Boolean by lazy { AirMouseController.isSupported(activity) }
    val isActive: Boolean get() = controller?.isActive == true
    val isInitialized: Boolean get() = controller != null

    private fun ensureController(): AirMouseController {
        controller?.let { return it }
        return AirMouseController(activity, onMove).also { ctrl ->
            ctrl.setOnStateChanged { active ->
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        PointerSinks.syncOrientationLock(activity, active, isTranslucent)
                        onStateChanged(active)
                    }
                }
            }
            controller = ctrl
        }
    }

    fun start(sensitivity: Float, baseGain: Float): Boolean =
        ensureController().start(sensitivity, baseGain)

    fun stop() {
        controller?.stop()
        PointerSinks.syncOrientationLock(activity, active = false, isTranslucent = isTranslucent)
    }

    fun setSensitivity(value: Float) {
        controller?.setSensitivity(value)
    }

    fun setBaseGain(gain: Float) {
        controller?.setBaseGain(gain)
    }

    fun setFocusPaused(paused: Boolean) {
        controller?.setFocusPaused(paused)
    }

    fun setKeyboardPaused(paused: Boolean) {
        controller?.setKeyboardPaused(paused)
    }

    fun setPaused(paused: Boolean, source: String) {
        controller?.setPaused(paused, source)
    }

    fun clearClutch() {
        controller?.clearClutch()
    }

    fun stabilizeForClick() {
        controller?.stabilizeForClick()
    }
}
