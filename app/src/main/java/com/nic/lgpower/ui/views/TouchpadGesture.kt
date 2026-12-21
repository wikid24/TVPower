package com.nic.lgpower.ui.views

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldMouseProto
import com.nic.lgpower.devices.webos.WebOsClient

/**
 * Turns touches on a surface into pointer moves, taps and two-finger scrolls. The full-screen
 * overlay and the pad that replaces the d-pad share this, so both feel the same.
 */
internal class TouchpadGesture(
    private val client: WebOsClient,
    density: Float,
    private val hapticMovePx: Float,
    private val hapticEnabled: () -> Boolean = { false },
) {
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var moveAccumulator = 0f
    private var dragging = false
    private var totalDist = 0f
    private var dxCarry = 0f
    private var dyCarry = 0f
    private var scrolling = false
    // Stays set until every finger is up: the fingers of a scroll leave one at a time, and the
    // last one up must not read as a tap
    private var hadSecondFinger = false
    private var lastScrollY = 0f
    private var scrollCarry = 0f
    private val tapThresholdPx = 12 * density
    private val scrollSensitivity = 18f  // px per scroll unit

    fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                moveAccumulator = 0f
                totalDist = 0f
                dragging = false
                dxCarry = 0f
                dyCarry = 0f
                scrolling = false
                hadSecondFinger = false
                scrollCarry = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Second finger down: switch to scroll mode
                if (event.pointerCount == 2) {
                    scrolling = true
                    hadSecondFinger = true
                    dragging = false
                    lastScrollY = (event.getY(0) + event.getY(1)) / 2f
                    scrollCarry = 0f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrolling && event.pointerCount == 2) {
                    val midY = (event.getY(0) + event.getY(1)) / 2f
                    val rawDy = midY - lastScrollY
                    lastScrollY = midY
                    val total = rawDy + scrollCarry
                    val units = (total / scrollSensitivity).toInt()
                    scrollCarry = total - units * scrollSensitivity
                    if (units != 0) client.pointerScroll(0, -units)
                } else if (!scrolling) {
                    val dx = event.rawX - lastTouchX
                    val dy = event.rawY - lastTouchY
                    val dist = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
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
                        val totalDx = dx + dxCarry
                        val totalDy = dy + dyCarry
                        val sendDx = totalDx.toInt()
                        val sendDy = totalDy.toInt()
                        dxCarry = totalDx - sendDx
                        dyCarry = totalDy - sendDy
                        moveAccumulator += dist
                        if (moveAccumulator >= hapticMovePx) {
                            if (hapticEnabled()) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            moveAccumulator = 0f
                        }
                        if (sendDx != 0 || sendDy != 0) client.pointerMove(sendDx, sendDy)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Back to single finger: stop scrolling
                scrolling = false
                dragging = false
                totalDist = 0f
                val remaining = if (event.actionIndex == 0) 1 else 0
                // rawX/rawY follow pointer 0, so its offset to view coordinates places the other
                // finger in the same space even when the surface is not at the screen origin
                lastTouchX = event.getX(remaining) + (event.rawX - event.getX(0))
                lastTouchY = event.getY(remaining) + (event.rawY - event.getY(0))
            }
            MotionEvent.ACTION_UP -> {
                v.parent?.requestDisallowInterceptTouchEvent(false)
                if (!dragging && !hadSecondFinger) {
                    if (hapticEnabled()) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    client.pointerClick()
                }
                scrolling = false
            }
            MotionEvent.ACTION_CANCEL -> {
                v.parent?.requestDisallowInterceptTouchEvent(false)
                scrolling = false
                dragging = false
                hadSecondFinger = false
            }
        }
        return true
    }
}

/**
 * Multi-touch trackpad gesture handler for NVIDIA Shield's native cursor protocol (port 8987):
 * - Single-finger drag: move cursor
 * - Single-finger tap: left click
 * - Two-finger tap: right click
 * - Two-finger drag: scroll wheel
 */
internal class ShieldTouchpadGesture(
    private val mouse: ShieldMouseClient,
    private val density: Float,
    private val hapticMovePx: Float,
    private val hapticEnabled: () -> Boolean = { false },
) {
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
                    multiTouch = true
                    dragging = false
                    twoFingerScrolled = false
                    twoFingerDist = 0f
                    lastScrollY = (event.getY(0) + event.getY(1)) / 2f
                    scrollCarry = 0f
                }
            }
            MotionEvent.ACTION_MOVE -> {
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
                if (!dragging && !multiTouch) {
                    if (hapticEnabled()) v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    mouse.click(ShieldMouseProto.BTN_LEFT)
                }
                multiTouch = false
                twoFingerScrolled = false
            }
            MotionEvent.ACTION_CANCEL -> {
                v.parent?.requestDisallowInterceptTouchEvent(false)
                dragging = false
                multiTouch = false
                twoFingerScrolled = false
            }
        }
        return true
    }
}
