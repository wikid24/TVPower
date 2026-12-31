package com.nic.lgpower.ui.gestures

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldMouseProto

/**
 * Multi-touch trackpad gesture handler for NVIDIA Shield's native cursor protocol (port 8987):
 * - Single-finger drag: move cursor
 * - Single-finger tap: left click
 * - Two-finger tap: right click
 * - Two-finger drag: scroll wheel
 */
internal class ShieldTouchpadGesture(
    private val mouse: ShieldMouseClient,
    density: Float,
    private val hapticMovePx: Float,
    private val hapticEnabled: () -> Boolean = { false },
) {
    private var gestureActive = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var moveAccumulator = 0f
    private var dragging = false
    private var totalDist = 0f
    private var dxCarry = 0f
    private var dyCarry = 0f
    private var multiTouch = false
    private var twoFingerScrolled = false
    private var twoFingerDist = 0f
    private var lastScrollY = 0f
    private var scrollCarry = 0f
    private val tapThresholdPx = 12f * density
    private val scrollSensitivity = 22f * density
    private val cursorGain = 1.45f

    fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.parent?.requestDisallowInterceptTouchEvent(true)
                gestureActive = true
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                moveAccumulator = 0f
                totalDist = 0f
                dragging = false
                dxCarry = 0f
                dyCarry = 0f
                multiTouch = false
                twoFingerScrolled = false
                twoFingerDist = 0f
                scrollCarry = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    gestureActive = true
                    multiTouch = true
                    dragging = false
                    twoFingerScrolled = false
                    twoFingerDist = 0f
                    lastScrollY = (event.getY(0) + event.getY(1)) / 2f
                    scrollCarry = 0f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!gestureActive) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    gestureActive = true
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    moveAccumulator = 0f
                    totalDist = 0f
                    dragging = false
                    dxCarry = 0f
                    dyCarry = 0f
                    multiTouch = event.pointerCount >= 2
                    twoFingerScrolled = false
                    twoFingerDist = 0f
                    lastScrollY = if (event.pointerCount >= 2) (event.getY(0) + event.getY(1)) / 2f else 0f
                    scrollCarry = 0f
                    return true
                }
                if (multiTouch && event.pointerCount >= 2) {
                    val midY = (event.getY(0) + event.getY(1)) / 2f
                    val rawDy = midY - lastScrollY
                    lastScrollY = midY
                    twoFingerDist += kotlin.math.abs(rawDy)
                    if (twoFingerDist >= tapThresholdPx) {
                        twoFingerScrolled = true
                        val total = rawDy + scrollCarry
                        val units = (total / scrollSensitivity).toInt()
                        scrollCarry = total - units * scrollSensitivity
                        if (units != 0) {
                            if (hapticEnabled()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            mouse.scroll(-units)
                        }
                    }
                } else if (!multiTouch) {
                    val dx = event.rawX - lastTouchX
                    val dy = event.rawY - lastTouchY
                    val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    if (!dragging) {
                        totalDist += dist
                        if (totalDist >= tapThresholdPx) {
                            dragging = true
                            dxCarry = 0f
                            dyCarry = 0f
                        }
                    } else {
                        val totalDx = dx * cursorGain + dxCarry
                        val totalDy = dy * cursorGain + dyCarry
                        val sendDx = totalDx.toInt()
                        val sendDy = totalDy.toInt()
                        dxCarry = totalDx - sendDx
                        dyCarry = totalDy - sendDy
                        moveAccumulator += dist
                        if (moveAccumulator >= hapticMovePx) {
                            if (hapticEnabled()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            moveAccumulator = 0f
                        }
                        if (sendDx != 0 || sendDy != 0) mouse.move(sendDx, sendDy)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (multiTouch && !twoFingerScrolled && event.pointerCount == 2) {
                    if (hapticEnabled()) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    mouse.click(ShieldMouseProto.BTN_RIGHT)
                    twoFingerScrolled = true
                }
                dragging = false
                totalDist = 0f
                val remaining = if (event.actionIndex == 0) 1 else 0
                if (event.pointerCount > 1) {
                    lastTouchX = event.getX(remaining) + (event.rawX - event.getX(0))
                    lastTouchY = event.getY(remaining) + (event.rawY - event.getY(0))
                }
            }
            MotionEvent.ACTION_UP -> {
                v.parent?.requestDisallowInterceptTouchEvent(false)
                if (gestureActive && !dragging && !multiTouch) {
                    if (hapticEnabled()) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    mouse.click(ShieldMouseProto.BTN_LEFT)
                }
                gestureActive = false
                multiTouch = false
                twoFingerScrolled = false
            }
            MotionEvent.ACTION_CANCEL -> {
                v.parent?.requestDisallowInterceptTouchEvent(false)
                gestureActive = false
                dragging = false
                multiTouch = false
                twoFingerScrolled = false
            }
        }
        return true
    }
}
