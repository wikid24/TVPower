package com.nic.lgpower.ui.gestures

import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Device-agnostic gesture Swipe Pad shared across all TVs, streaming boxes, PC Couch Mode, and QuickPad:
 * - One swipe gesture (Up / Down / Left / Right) triggers exactly one D-pad directional action,
 *   firing immediately once movement crosses the swipe threshold (no double-triggers on long swipes).
 * - Single tap sends OK (`DPAD_CENTER` / Enter).
 * - Press & hold (450 ms) sends a held OK (`keyDown` / `keyUp`) for context menus.
 */
class SwipePadGesture(
    density: Float,
    private val hapticEnabled: () -> Boolean = { false },
    private val onDirection: (Direction) -> Unit,
    private val onOkTap: () -> Unit,
    private val onOkHoldStart: () -> Unit = {},
    private val onOkHoldEnd: () -> Unit = {},
    private val postDelayed: ((Runnable, Long) -> Unit)? = null,
    private val removeCallbacks: ((Runnable) -> Unit)? = null,
) {
    enum class Direction { UP, DOWN, LEFT, RIGHT }

    // Lazy single Handler instance so removeCallbacks() always targets the exact same Handler
    // that posted holdRunnable (creating a new Handler per call makes removeCallbacks a no-op).
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private fun scheduleHold(r: Runnable, delayMs: Long) {
        val custom = postDelayed
        if (custom != null) custom(r, delayMs) else mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelHold(r: Runnable) {
        val custom = removeCallbacks
        if (custom != null) custom(r) else mainHandler.removeCallbacks(r)
    }

    private val swipeTriggerPx = 24f * density
    private val flickMinPx = 12f * density
    private val tapSlopPx = 12f * density

    private var downX = 0f
    private var downY = 0f
    private var touchActive = false
    private var swiped = false
    private var holdingOk = false
    private var activeView: View? = null

    private val holdRunnable = Runnable {
        if (touchActive && !swiped && !holdingOk) {
            holdingOk = true
            if (hapticEnabled()) {
                activeView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            onOkHoldStart()
        }
    }

    fun onTouch(v: View, event: MotionEvent): Boolean {
        activeView = v
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.parent?.requestDisallowInterceptTouchEvent(true)
                onDown(event.rawX, event.rawY)
            }
            MotionEvent.ACTION_MOVE -> {
                val fired = onMove(event.rawX, event.rawY)
                if (fired > 0 && hapticEnabled()) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            MotionEvent.ACTION_UP -> {
                val wasHold = holdingOk
                val wasSwiped = swiped
                val tapped = onUp(event.rawX, event.rawY)
                if (!wasHold) {
                    if (tapped && hapticEnabled()) {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    } else if (!wasSwiped && swiped && hapticEnabled()) {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                activeView = null
            }
            MotionEvent.ACTION_CANCEL -> {
                onCancel()
                activeView = null
            }
        }
        return true
    }

    internal fun onDown(x: Float, y: Float) {
        cancelHold(holdRunnable)
        downX = x
        downY = y
        touchActive = true
        swiped = false
        holdingOk = false
        scheduleHold(holdRunnable, LONG_PRESS_MS)
    }

    /** Returns 1 if this move crossed the swipe threshold and fired a single directional step, else 0. */
    internal fun onMove(x: Float, y: Float): Int {
        if (!touchActive || holdingOk || swiped) return 0

        val totalDx = x - downX
        val totalDy = y - downY
        if (hypot(totalDx.toDouble(), totalDy.toDouble()) > tapSlopPx) {
            cancelHold(holdRunnable)
        }

        val absX = abs(totalDx)
        val absY = abs(totalDy)
        if (absX >= swipeTriggerPx || absY >= swipeTriggerPx) {
            swiped = true
            cancelHold(holdRunnable)
            val dir = if (absX >= absY) {
                if (totalDx > 0f) Direction.RIGHT else Direction.LEFT
            } else {
                if (totalDy > 0f) Direction.DOWN else Direction.UP
            }
            onDirection(dir)
            return 1
        }
        return 0
    }

    /** Returns true if a tap (OK) was triggered. */
    internal fun onUp(x: Float, y: Float): Boolean {
        cancelHold(holdRunnable)
        val wasActive = touchActive
        touchActive = false
        if (!wasActive) return false
        if (holdingOk) {
            holdingOk = false
            onOkHoldEnd()
            return false
        }
        if (swiped) return false

        // Short quick flick that didn't quite reach swipeTriggerPx still registers as 1 swipe
        val totalDx = x - downX
        val totalDy = y - downY
        val absX = abs(totalDx)
        val absY = abs(totalDy)
        if (absX >= flickMinPx || absY >= flickMinPx) {
            swiped = true
            val dir = if (absX >= absY) {
                if (totalDx > 0f) Direction.RIGHT else Direction.LEFT
            } else {
                if (totalDy > 0f) Direction.DOWN else Direction.UP
            }
            onDirection(dir)
            return false
        }

        onOkTap()
        return true
    }

    internal fun onCancel() {
        cancelHold(holdRunnable)
        touchActive = false
        if (holdingOk) {
            holdingOk = false
            onOkHoldEnd()
        }
        swiped = false
    }

    companion object {
        private const val LONG_PRESS_MS = 450L
    }
}
