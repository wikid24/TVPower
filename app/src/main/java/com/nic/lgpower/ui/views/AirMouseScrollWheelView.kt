package com.nic.lgpower.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import kotlin.math.abs

/**
 * Vertical pill-shaped mouse scroll wheel control shown while Air Mouse is active.
 *
 * Mirrors the visual silhouette of the remote's Volume pill while providing:
 * - Smooth continuous wheel scrolling when sliding a thumb up/down along the pill
 *   (with visibly rolling wheel notches and crisp detent haptics).
 * - Tap or press-and-hold on the top (`▲`) / bottom (`▼`) half for stepped wheel clicks.
 * - Zero heap allocations in `onDraw` and `onTouchEvent`, and zero background timers when idle.
 */
class AirMouseScrollWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** Invoked with positive units to scroll UP and negative units to scroll DOWN. */
    var onScroll: ((delta: Int) -> Unit)? = null

    /** Invoked with `true` while a finger is interacting with the wheel and `false` on release. */
    var onInteractionChanged: ((active: Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val tapSlopPx = 6f * density
    private val scrollStepPx = 14f * density
    private val notchSpacingPx = 6.5f * density

    // Theme colors
    private var pillBgColor = 0xFF1C1C1C.toInt()
    private var borderColor = 0x33FFFFFF
    private var iconColor = Color.WHITE
    private var accentColor = 0xFF4FC3F7.toInt()
    private var wheelTrackColor = 0x44000000
    private var wheelNotchColor = 0x77FFFFFF

    // Touch & visual state
    private var isTouching = false
    private var dragged = false
    private var holdFired = false
    private var downY = 0f
    private var lastY = 0f
    private var scrollCarry = 0f
    private var activeDirection = 0 // +1 = up, -1 = down, 0 = idle
    private var wheelPhasePx = 0f

    // Reusable drawing primitives (zero GC in onDraw)
    private val pillRect = RectF()
    private val wheelRect = RectF()
    private val washRect = RectF()
    private val pillClipPath = Path()
    private val wheelClipPath = Path()
    private val chevronPath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val holdRepeatRunnable = object : Runnable {
        override fun run() {
            if (!isTouching || dragged || activeDirection == 0) return
            holdFired = true
            wheelPhasePx -= activeDirection * notchSpacingPx * 0.85f
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onScroll?.invoke(activeDirection)
            invalidate()
            postDelayed(this, HOLD_REPEAT_MS)
        }
    }

    init {
        isClickable = true
        isFocusable = true
    }

    fun applyTheme(theme: ThemeConfig, accent: Int) {
        pillBgColor = ColorUtil.withAlpha(theme.circleBtnBg, 0xE6)
        borderColor = theme.btnGhostBorder
        iconColor = theme.circleBtnIconTint
        accentColor = accent
        wheelTrackColor = ColorUtil.withAlpha(theme.windowBg, 0x66)
        wheelNotchColor = ColorUtil.withAlpha(theme.primaryText, 0x66)
        invalidate()
    }

    fun cancelInteraction() {
        removeCallbacks(holdRepeatRunnable)
        if (isTouching || activeDirection != 0) {
            isTouching = false
            dragged = false
            holdFired = false
            activeDirection = 0
            parent?.requestDisallowInterceptTouchEvent(false)
            onInteractionChanged?.invoke(false)
            invalidate()
        }
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelInteraction()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(holdRepeatRunnable)
        if (isTouching) {
            isTouching = false
            activeDirection = 0
            onInteractionChanged?.invoke(false)
        }
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultW = (48f * density).toInt()
        val preferredH = (156f * density).toInt()
        val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            MeasureSpec.AT_MOST -> minOf(defaultW, MeasureSpec.getSize(widthMeasureSpec))
            else -> defaultW
        }
        val h = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> minOf(preferredH, MeasureSpec.getSize(heightMeasureSpec))
            else -> preferredH
        }
        setMeasuredDimension(w.coerceAtLeast(0), h.coerceAtLeast(0))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = 0.75f * density
        pillRect.set(inset, inset, (w - inset).coerceAtLeast(inset), (h - inset).coerceAtLeast(inset))
        val pillRadius = pillRect.width() * 0.5f
        pillClipPath.reset()
        pillClipPath.addRoundRect(pillRect, pillRadius, pillRadius, Path.Direction.CW)

        val trackW = (w * 0.34f).coerceIn(10f * density, 18f * density)
        val topMargin = (h * 0.22f).coerceIn(8f * density, 22f * density)
        val cx = w * 0.5f
        val wheelTop = topMargin.coerceAtMost(h * 0.36f)
        val wheelBottom = (h - topMargin).coerceAtLeast(h * 0.64f)
        wheelRect.set(cx - trackW * 0.5f, wheelTop, cx + trackW * 0.5f, wheelBottom)
        val wheelRadius = trackW * 0.5f
        wheelClipPath.reset()
        wheelClipPath.addRoundRect(wheelRect, wheelRadius, wheelRadius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pillRadius = pillRect.width() * 0.5f

        // 1. Pill background
        fillPaint.color = pillBgColor
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, fillPaint)

        // 2. Subtle directional accent wash while scrolling/holding
        if (isTouching && activeDirection != 0) {
            canvas.save()
            canvas.clipPath(pillClipPath)
            fillPaint.color = ColorUtil.withAlpha(accentColor, 0x2A)
            if (activeDirection > 0) {
                washRect.set(0f, 0f, w, h * 0.5f)
            } else {
                washRect.set(0f, h * 0.5f, w, h)
            }
            canvas.drawRect(washRect, fillPaint)
            canvas.restore()
        }

        // 3. Recessed central scroll wheel track + rolling grip notches
        if (wheelRect.height() > 8f * density) {
            val wheelRadius = wheelRect.width() * 0.5f
            fillPaint.color = wheelTrackColor
            canvas.drawRoundRect(wheelRect, wheelRadius, wheelRadius, fillPaint)

            canvas.save()
            canvas.clipPath(wheelClipPath)
            val notchBaseColor = if (isTouching) accentColor else wheelNotchColor
            strokePaint.strokeWidth = 1.5f * density
            val spacing = notchSpacingPx
            val phase = ((wheelPhasePx % spacing) + spacing) % spacing
            val halfH = wheelRect.height() * 0.5f
            val midY = wheelRect.centerY()
            val x1 = wheelRect.left + 2.5f * density
            val x2 = wheelRect.right - 2.5f * density
            var y = wheelRect.top - spacing + phase
            while (y <= wheelRect.bottom + spacing) {
                if (y >= wheelRect.top && y <= wheelRect.bottom) {
                    // Cylindrical falloff toward top/bottom edges of the wheel slot
                    val norm = (abs(y - midY) / halfH).coerceIn(0f, 1f)
                    val edgeFade = 1f - norm * norm * 0.72f
                    val baseAlpha = if (isTouching) 215 else Color.alpha(notchBaseColor)
                    strokePaint.color = ColorUtil.withAlpha(
                        notchBaseColor,
                        (baseAlpha * edgeFade).toInt().coerceIn(24, 255),
                    )
                    canvas.drawLine(x1, y, x2, y, strokePaint)
                }
                y += spacing
            }
            canvas.restore()

            strokePaint.strokeWidth = 0.9f * density
            strokePaint.color = ColorUtil.withAlpha(
                if (isTouching) accentColor else borderColor,
                if (isTouching) 0x88 else 0x55,
            )
            canvas.drawRoundRect(wheelRect, wheelRadius, wheelRadius, strokePaint)
        }

        // 4. Top (▲) and bottom (▼) chevrons
        val cx = w * 0.5f
        val chevHalfW = (w * 0.145f).coerceIn(4.5f * density, 7f * density)
        val chevH = chevHalfW * 0.62f
        val topY = (wheelRect.top * 0.52f).coerceAtLeast(10f * density)
        val botY = (h - (h - wheelRect.bottom) * 0.52f).coerceAtMost(h - 10f * density)

        strokePaint.strokeWidth = 1.85f * density

        // Top chevron
        strokePaint.color = if (isTouching && activeDirection > 0) accentColor else ColorUtil.withAlpha(iconColor, 0xCC)
        chevronPath.reset()
        chevronPath.moveTo(cx - chevHalfW, topY + chevH * 0.5f)
        chevronPath.lineTo(cx, topY - chevH * 0.5f)
        chevronPath.lineTo(cx + chevHalfW, topY + chevH * 0.5f)
        canvas.drawPath(chevronPath, strokePaint)

        // Bottom chevron
        strokePaint.color = if (isTouching && activeDirection < 0) accentColor else ColorUtil.withAlpha(iconColor, 0xCC)
        chevronPath.reset()
        chevronPath.moveTo(cx - chevHalfW, botY - chevH * 0.5f)
        chevronPath.lineTo(cx, botY + chevH * 0.5f)
        chevronPath.lineTo(cx + chevHalfW, botY - chevH * 0.5f)
        canvas.drawPath(chevronPath, strokePaint)

        // 5. Crisp outer pill border
        strokePaint.strokeWidth = (if (isTouching) 1.35f else 1.0f) * density
        strokePaint.color = if (isTouching) ColorUtil.withAlpha(accentColor, 0xBB) else borderColor
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, strokePaint)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                requestUnbufferedDispatch(event)
                isTouching = true
                dragged = false
                holdFired = false
                downY = event.y
                lastY = event.y
                scrollCarry = 0f
                activeDirection = if (downY < height * 0.5f) 1 else -1
                onInteractionChanged?.invoke(true)
                removeCallbacks(holdRepeatRunnable)
                postDelayed(holdRepeatRunnable, HOLD_INITIAL_DELAY_MS)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isTouching) return true
                val y = event.y
                val dy = y - lastY
                lastY = y
                if (!dragged && abs(y - downY) >= tapSlopPx) {
                    dragged = true
                    removeCallbacks(holdRepeatRunnable)
                    scrollCarry = 0f
                }
                if (dragged) {
                    wheelPhasePx += dy
                    if (abs(dy) > 0.5f) {
                        activeDirection = if (dy < 0f) 1 else -1
                    }
                    scrollCarry += dy
                    val units = (scrollCarry / scrollStepPx).toInt()
                    if (units != 0) {
                        scrollCarry -= units * scrollStepPx
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        // Drag up (-dy) -> scroll up (+units); drag down (+dy) -> scroll down (-units)
                        onScroll?.invoke(-units)
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(holdRepeatRunnable)
                if (isTouching && !dragged && !holdFired) {
                    val dir = if (downY < height * 0.5f) 1 else -1
                    wheelPhasePx -= dir * notchSpacingPx
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onScroll?.invoke(dir)
                    performClick()
                }
                isTouching = false
                dragged = false
                holdFired = false
                activeDirection = 0
                onInteractionChanged?.invoke(false)
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelInteraction()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    companion object {
        private const val HOLD_INITIAL_DELAY_MS = 280L
        private const val HOLD_REPEAT_MS = 75L
    }
}
