package com.nic.lgpower.ui.gestures

import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcInputSink

import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Low-latency multi-touch trackpad gesture processor for Bluetooth HID PC control:
 * - 1-finger drag: density-normalized smooth cursor movement (zero jump on initial touch)
 * - 1-finger tap: left click (or release drag-lock if dragging)
 * - Long press (350ms): latch left mouse button for move-and-drag; tap once to release
 * - 2-finger tap: right click
 * - 2-finger drag: vertical scroll + horizontal pan
 * - 2-finger pinch: zoom in/out via Left Ctrl + scroll wheel
 */
internal class PcTouchpadGesture(
    private val hid: PcInputSink,
    private val density: Float,
    private val onDragLockChanged: (Boolean) -> Unit,
    private val onMouseClick: () -> Unit = {},
) {
    private enum class TwoFingerMode { NONE, SCROLL, PINCH }

    private val handler = Handler(Looper.getMainLooper())
    private var activeView: View? = null

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastEventTime = 0L
    private var moved = false
    private var maxDistFromDown = 0f
    private var driftedPastLongPress = false
    private var dxCarry = 0f
    private var dyCarry = 0f
    private var smoothedSpeed = 0f

    // Drag-lock state (long press to hold left button, tap once to release)
    var dragLocked: Boolean = false
        private set
    private var longPressedThisTouch = false
    private var startedWithExternalButton = false
    var isExternalButtonHeld: () -> Boolean = { false }

    // Two-finger state (right-click, scroll, pinch zoom)
    private var hadMultiTouch = false
    private var twoFingerActive = false
    private var twoFingerMode = TwoFingerMode.NONE
    private var twoFingerStartMidX = 0f
    private var twoFingerStartMidY = 0f
    private var twoFingerLastMidX = 0f
    private var twoFingerLastMidY = 0f
    private var twoFingerStartSpan = 0f
    private var twoFingerLastSpan = 0f
    private var scrollCarryY = 0f
    private var scrollCarryX = 0f
    private var pinchCarry = 0f
    private var pinchCtrlHeld = false

    private val tapThresholdPx = 2.2f * density
    // Allow natural finger-pad flattening / slight drift while holding for long-press
    private val longPressDriftPx = 10f * density
    private val tapReleaseSlopPx = 8f * density
    private val tapReleaseMaxMs = 260L
    private val scrollStartPx = 9f * density
    private val pinchStartPx = 15f * density
    private val scrollStepPx = 16f * density
    private val panStepPx = 22f * density
    private val pinchStepPx = 20f * density
    private val longPressTimeoutMs = 350L

    private val longPressRunnable = Runnable {
        if (!driftedPastLongPress && !hadMultiTouch && !dragLocked && !isExternalButtonHeld()) {
            dragLocked = true
            longPressedThisTouch = true
            moved = true
            dxCarry = 0f
            dyCarry = 0f
            smoothedSpeed = 0f
            hid.setMouseButton(HidProtocol.MOUSE_LEFT, true)
            onMouseClick()
            activeView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onDragLockChanged(true)
        }
    }

    fun cancelActiveState() {
        handler.removeCallbacks(longPressRunnable)
        if (pinchCtrlHeld) {
            pinchCtrlHeld = false
            hid.setModifier(HidProtocol.MOD_LEFT_CTRL, false)
        }
        if (dragLocked) {
            dragLocked = false
            hid.setMouseButton(HidProtocol.MOUSE_LEFT, false)
            onDragLockChanged(false)
        }
        activePointerId = MotionEvent.INVALID_POINTER_ID
        twoFingerActive = false
        twoFingerMode = TwoFingerMode.NONE
        hadMultiTouch = false
    }

    fun onTouch(v: View, event: MotionEvent): Boolean {
        activeView = v
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.parent?.requestDisallowInterceptTouchEvent(true)
                // Bypass Android VSYNC touch buffering so movement reaches Bluetooth immediately
                v.requestUnbufferedDispatch(event)
                activePointerId = event.getPointerId(0)
                val x = event.getX(0)
                val y = event.getY(0)
                downX = x
                downY = y
                downTime = event.eventTime
                lastX = x
                lastY = y
                lastEventTime = event.eventTime
                moved = false
                maxDistFromDown = 0f
                driftedPastLongPress = false
                dxCarry = 0f
                dyCarry = 0f
                smoothedSpeed = 0f
                longPressedThisTouch = false
                startedWithExternalButton = isExternalButtonHeld()
                hadMultiTouch = false
                twoFingerActive = false
                twoFingerMode = TwoFingerMode.NONE
                handler.removeCallbacks(longPressRunnable)
                hid.wakeLink()
                if (!dragLocked && !startedWithExternalButton) {
                    handler.postDelayed(longPressRunnable, longPressTimeoutMs)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                handler.removeCallbacks(longPressRunnable)
                hadMultiTouch = true
                if (event.pointerCount == 2) {
                    twoFingerActive = true
                    twoFingerMode = TwoFingerMode.NONE
                    val midX = (event.getX(0) + event.getX(1)) * 0.5f
                    val midY = (event.getY(0) + event.getY(1)) * 0.5f
                    val span = span(event)
                    twoFingerStartMidX = midX
                    twoFingerStartMidY = midY
                    twoFingerLastMidX = midX
                    twoFingerLastMidY = midY
                    twoFingerStartSpan = span
                    twoFingerLastSpan = span
                    scrollCarryY = 0f
                    scrollCarryX = 0f
                    pinchCarry = 0f
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (twoFingerActive && event.pointerCount >= 2) {
                    handleTwoFingerMove(v, event)
                } else if (!hadMultiTouch || (dragLocked && event.pointerCount == 1)) {
                    handleSingleFingerMove(event)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (twoFingerActive && event.pointerCount == 2) {
                    // Only fire two-finger right-click if finger 1 wasn't already dragging the cursor
                    if (twoFingerMode == TwoFingerMode.NONE && !moved && !dragLocked) {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        hid.click(HidProtocol.MOUSE_RIGHT)
                        onMouseClick()
                        twoFingerMode = TwoFingerMode.SCROLL // prevent double trigger
                    }
                    endPinchIfActive()
                    twoFingerActive = false
                }
                if (event.pointerCount > 1) {
                    val liftedIdx = event.actionIndex
                    val remIdx = if (liftedIdx == 0) 1 else 0
                    activePointerId = event.getPointerId(remIdx)
                    lastX = event.getX(remIdx)
                    lastY = event.getY(remIdx)
                    downX = lastX
                    downY = lastY
                    lastEventTime = event.eventTime
                    dxCarry = 0f
                    dyCarry = 0f
                    smoothedSpeed = 0f
                }
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                endPinchIfActive()
                if (!hadMultiTouch && !longPressedThisTouch) {
                    val isQuickReleaseTap =
                        (event.eventTime - downTime) <= tapReleaseMaxMs && maxDistFromDown < tapReleaseSlopPx
                    if (dragLocked && (!moved || isQuickReleaseTap)) {
                        dragLocked = false
                        hid.setMouseButton(HidProtocol.MOUSE_LEFT, false)
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onDragLockChanged(false)
                    } else if (!dragLocked && !moved && !startedWithExternalButton && !isExternalButtonHeld()) {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        hid.click(HidProtocol.MOUSE_LEFT)
                        onMouseClick()
                    }
                }
                activePointerId = MotionEvent.INVALID_POINTER_ID
                twoFingerActive = false
                twoFingerMode = TwoFingerMode.NONE
                hadMultiTouch = false
                longPressedThisTouch = false
                startedWithExternalButton = false
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                endPinchIfActive()
                activePointerId = MotionEvent.INVALID_POINTER_ID
                twoFingerActive = false
                twoFingerMode = TwoFingerMode.NONE
                hadMultiTouch = false
                longPressedThisTouch = false
            }
        }
        return true
    }

    private fun handleSingleFingerMove(event: MotionEvent) {
        val idx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
            event.findPointerIndex(activePointerId)
        } else {
            0
        }
        if (idx < 0 || idx >= event.pointerCount) return

        val x = event.getX(idx)
        val y = event.getY(idx)

        val totalDx = x - downX
        val totalDy = y - downY
        val fromDown = hypot(totalDx.toDouble(), totalDy.toDouble()).toFloat()
        if (fromDown > maxDistFromDown) maxDistFromDown = fromDown
        if (!driftedPastLongPress && maxDistFromDown >= longPressDriftPx) {
            driftedPastLongPress = true
            handler.removeCallbacks(longPressRunnable)
        }

        var rawDx: Float
        var rawDy: Float
        if (!moved) {
            if (fromDown < tapThresholdPx) return
            // Engage drag immediately on this exact frame using only the excess beyond tap slop
            // (zero dropped frame AND zero initial jump), while still allowing slight finger
            // settling (< longPressDriftPx) to complete a long-press.
            moved = true
            val excess = (fromDown - tapThresholdPx) / fromDown
            rawDx = totalDx * excess
            rawDy = totalDy * excess
            lastX = x
            lastY = y
            dxCarry = 0f
            dyCarry = 0f
            smoothedSpeed = 0f
        } else {
            rawDx = x - lastX
            rawDy = y - lastY
            lastX = x
            lastY = y
        }

        val dtMs = (event.eventTime - lastEventTime).coerceIn(4L, 40L)
        lastEventTime = event.eventTime

        // Density-independent dp deltas so high-DPI phones have smooth, precise pixel control.
        val dxDp = rawDx / density
        val dyDp = rawDy / density
        val distDp = hypot(dxDp.toDouble(), dyDp.toDouble()).toFloat()
        if (distDp == 0f || distDp > 120f) return

        // Exponentially smoothed speed prevents single-frame timestamp jitter from spiking gain.
        val instSpeed = distDp / dtMs
        smoothedSpeed = if (smoothedSpeed == 0f) instSpeed else smoothedSpeed * 0.65f + instSpeed * 0.35f
        val gain = when {
            smoothedSpeed <= 0.15f -> 1.25f
            else -> (1.25f + (smoothedSpeed - 0.15f) * 1.15f).coerceIn(1.25f, 3.2f)
        }

        val scaledDx = dxDp * gain + dxCarry
        val scaledDy = dyDp * gain + dyCarry
        val sendDx = scaledDx.toInt()
        val sendDy = scaledDy.toInt()
        dxCarry = scaledDx - sendDx
        dyCarry = scaledDy - sendDy
        if (sendDx != 0 || sendDy != 0) {
            hid.move(sendDx, sendDy)
        }
    }

    private fun handleTwoFingerMove(v: View, event: MotionEvent) {
        val midX = (event.getX(0) + event.getX(1)) * 0.5f
        val midY = (event.getY(0) + event.getY(1)) * 0.5f
        val span = span(event)

        if (twoFingerMode == TwoFingerMode.NONE) {
            val totalSpanDelta = span - twoFingerStartSpan
            val totalMidDist = hypot(
                (midX - twoFingerStartMidX).toDouble(),
                (midY - twoFingerStartMidY).toDouble(),
            ).toFloat()

            if (abs(totalSpanDelta) >= pinchStartPx && abs(totalSpanDelta) > totalMidDist * 0.85f) {
                twoFingerMode = TwoFingerMode.PINCH
                pinchCtrlHeld = true
                hid.setModifier(HidProtocol.MOD_LEFT_CTRL, true)
                twoFingerLastSpan = span
                pinchCarry = 0f
            } else if (totalMidDist >= scrollStartPx) {
                twoFingerMode = TwoFingerMode.SCROLL
                twoFingerLastMidX = midX
                twoFingerLastMidY = midY
                scrollCarryX = 0f
                scrollCarryY = 0f
            }
            return
        }

        when (twoFingerMode) {
            TwoFingerMode.SCROLL -> {
                val dy = midY - twoFingerLastMidY
                val dx = midX - twoFingerLastMidX
                twoFingerLastMidY = midY
                twoFingerLastMidX = midX

                val totalY = dy + scrollCarryY
                val wheelUnits = (totalY / scrollStepPx).toInt()
                scrollCarryY = totalY - wheelUnits * scrollStepPx

                val totalX = dx + scrollCarryX
                val panUnits = (totalX / panStepPx).toInt()
                scrollCarryX = totalX - panUnits * panStepPx

                if (wheelUnits != 0 || panUnits != 0) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    // Drag fingers down (+dy) -> scroll down (-wheel); drag up (-dy) -> scroll up (+wheel)
                    hid.scroll(wheel = -wheelUnits, pan = -panUnits)
                }
            }
            TwoFingerMode.PINCH -> {
                val dSpan = span - twoFingerLastSpan
                twoFingerLastSpan = span
                val total = dSpan + pinchCarry
                val steps = (total / pinchStepPx).toInt()
                pinchCarry = total - steps * pinchStepPx
                if (steps != 0) {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    // Spread (+steps) -> Ctrl + Wheel Up (zoom in); Pinch (-steps) -> Ctrl + Wheel Down (zoom out)
                    hid.scroll(wheel = steps, pan = 0)
                }
            }
            TwoFingerMode.NONE -> Unit
        }
    }

    var isCtrlLocked: () -> Boolean = { false }

    private fun endPinchIfActive() {
        if (pinchCtrlHeld) {
            pinchCtrlHeld = false
            if (!isCtrlLocked()) {
                hid.setModifier(HidProtocol.MOD_LEFT_CTRL, false)
            }
        }
    }

    private fun span(event: MotionEvent): Float =
        hypot(
            (event.getX(1) - event.getX(0)).toDouble(),
            (event.getY(1) - event.getY(0)).toDouble(),
        ).toFloat()
}
