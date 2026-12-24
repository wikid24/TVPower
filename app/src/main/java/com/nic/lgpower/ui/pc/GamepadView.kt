package com.nic.lgpower.ui.pc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.nic.lgpower.devices.pc.GamepadBinding
import com.nic.lgpower.devices.pc.GamepadButton
import com.nic.lgpower.devices.pc.GamepadControlMode
import com.nic.lgpower.devices.pc.GamepadLiveState
import com.nic.lgpower.devices.pc.GamepadXInput
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Full-screen landscape multi-touch game controller canvas.
 *
 * - Locked to LTR layout coordinates so Left Stick / D-Pad are always on the left and
 *   A / B / X / Y / Right Stick are always on the right regardless of locale.
 * - Supports true simultaneous multi-touch across sticks, triggers, bumpers, D-Pad, and face buttons.
 * - Zero heap allocations in `onDraw` and `onTouchEvent` hot paths.
 */
class GamepadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    val state = GamepadLiveState()
    var onStateChanged: (() -> Unit)? = null

    private var controlMode: GamepadControlMode = GamepadControlMode.XBOX_360
    private var bindings: Map<GamepadButton, GamepadBinding> = emptyMap()

    // Theme colors
    private var surfaceColor = 0xFF1A1D24.toInt()
    private var buttonBgColor = 0xFF262B36.toInt()
    private var borderColor = 0x44FFFFFF
    private var primaryTextColor = Color.WHITE
    private var secondaryTextColor = 0xAAFFFFFF.toInt()
    private var accentColor = 0xFF3B82F6.toInt()

    // Classic Xbox face button accent rings
    private val colorA = 0xFF22C55E.toInt()
    private val colorB = 0xFFEF4444.toInt()
    private val colorX = 0xFF3B82F6.toInt()
    private val colorY = 0xFFEAB308.toInt()

    // Paints (reused, zero GC)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }

    // Geometry computed in onSizeChanged
    private val rectLT = RectF()
    private val rectLB = RectF()
    private val rectRT = RectF()
    private val rectRB = RectF()
    private val rectBack = RectF()
    private val rectGuide = RectF()
    private val rectStart = RectF()
    private val rectL3 = RectF()
    private val rectR3 = RectF()

    private var lsCx = 0f
    private var lsCy = 0f
    private var rsCx = 0f
    private var rsCy = 0f
    private var stickRadius = 0f
    private var knobRadius = 0f

    private var dpadCx = 0f
    private var dpadCy = 0f
    private var dpadRadius = 0f
    private val dpadRectH = RectF()
    private val dpadRectV = RectF()

    private var faceCx = 0f
    private var faceCy = 0f
    private var faceSpread = 0f
    private var faceBtnRadius = 0f
    private var ax = 0f; private var ay = 0f
    private var bx = 0f; private var by = 0f
    private var xx = 0f; private var xy = 0f
    private var yx = 0f; private var yy = 0f

    private enum class ControlTarget {
        LEFT_STICK, RIGHT_STICK, DPAD,
        A, B, X, Y, LB, RB, LT, RT, BACK, GUIDE, START, L3, R3
    }

    // Active pointer tracking (small fixed-capacity map via parallel arrays -> zero boxing)
    private val maxPointers = 10
    private val ptrIds = IntArray(maxPointers) { -1 }
    private val ptrTargets = arrayOfNulls<ControlTarget>(maxPointers)
    private val ptrX = FloatArray(maxPointers)
    private val ptrY = FloatArray(maxPointers)

    private var lsRawX = 0f
    private var lsRawY = 0f
    private var rsRawX = 0f
    private var rsRawY = 0f

    fun applyTheme(theme: ThemeConfig, accent: Int) {
        surfaceColor = theme.surfaceBg
        buttonBgColor = theme.circleBtnBg
        borderColor = theme.btnGhostBorder
        primaryTextColor = theme.primaryText
        secondaryTextColor = theme.secondaryText
        accentColor = accent
        invalidate()
    }

    fun updateConfig(mode: GamepadControlMode, map: Map<GamepadButton, GamepadBinding>) {
        controlMode = mode
        bindings = map
        invalidate()
    }

    fun resetAllInputs() {
        for (i in 0 until maxPointers) {
            ptrIds[i] = -1
            ptrTargets[i] = null
        }
        lsRawX = 0f; lsRawY = 0f
        rsRawX = 0f; rsRawY = 0f
        state.reset()
        invalidate()
        onStateChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        val d = resources.displayMetrics.density
        val padX = (18f * d).coerceAtMost(wf * 0.03f)
        val topY = 8f * d

        // Shoulders & Triggers along the top corners — scale gracefully on narrow/split-screen windows
        val narrow = wf < 520f * d
        val trigW = if (narrow) {
            ((wf - 2f * padX - 28f * d) * 0.25f).coerceIn(52f * d, 96f * d)
        } else {
            (wf * 0.145f).coerceIn(84f * d, 140f * d)
        }
        val trigH = (hf * 0.145f).coerceIn(36f * d, 52f * d)
        val bumpGap = if (narrow) 6f * d else 8f * d
        rectLT.set(padX, topY, padX + trigW, topY + trigH)
        rectLB.set(rectLT.right + bumpGap, topY, rectLT.right + bumpGap + trigW * 0.85f, topY + trigH)

        rectRT.set(wf - padX - trigW, topY, wf - padX, topY + trigH)
        rectRB.set(rectRT.left - bumpGap - trigW * 0.85f, topY, rectRT.left - bumpGap, topY + trigH)

        // Center utility row: Back · Guide · Start (drops cleanly onto a second row on narrow screens)
        val utilW = (wf * 0.082f).coerceIn(48f * d, 84f * d)
        val utilH = (hf * 0.105f).coerceIn(28f * d, 40f * d)
        val centerX = wf * 0.5f
        val utilGap = if (narrow) 8f * d else 10f * d
        val utilSpan = utilW * 2.9f + utilGap * 2f
        val gapBetweenBumpers = rectRB.left - rectLB.right
        val stackUtilRow = gapBetweenBumpers < utilSpan + 12f * d
        val utilY = if (stackUtilRow) topY + trigH + 8f * d else topY + trigH * 0.35f
        rectGuide.set(centerX - utilW * 0.45f, utilY, centerX + utilW * 0.45f, utilY + utilH)
        rectBack.set(rectGuide.left - utilGap - utilW, utilY, rectGuide.left - utilGap, utilY + utilH)
        rectStart.set(rectGuide.right + utilGap, utilY, rectGuide.right + utilGap + utilW, utilY + utilH)

        // Analog stick radius scales with available vertical space
        val playTop = (if (stackUtilRow) utilY + utilH else topY + trigH) + 12f * d
        val playH = (hf - playTop - 12f * d).coerceAtLeast(120f * d)
        stickRadius = min(wf * 0.125f, playH * 0.35f).coerceIn(52f * d, 92f * d)
        knobRadius = stickRadius * 0.44f

        // Left side: Left Stick (upper-outer) + D-Pad (lower-inner) — Xbox asymmetric layout!
        lsCx = padX + stickRadius + wf * 0.025f
        lsCy = playTop + playH * 0.34f

        dpadRadius = (stickRadius * 0.86f).coerceIn(44f * d, 76f * d)
        dpadCx = (lsCx + stickRadius * 1.48f).coerceAtMost(wf * 0.40f)
        dpadCy = playTop + playH * 0.72f
        val armHalf = dpadRadius * 0.34f
        dpadRectH.set(dpadCx - dpadRadius, dpadCy - armHalf, dpadCx + dpadRadius, dpadCy + armHalf)
        dpadRectV.set(dpadCx - armHalf, dpadCy - dpadRadius, dpadCx + armHalf, dpadCy + dpadRadius)

        // Right side: A/B/X/Y diamond (upper-outer) + Right Stick (lower-inner)
        faceBtnRadius = (stickRadius * 0.36f).coerceIn(22f * d, 34f * d)
        faceSpread = faceBtnRadius * 1.62f
        faceCx = wf - padX - faceSpread - faceBtnRadius - wf * 0.02f
        faceCy = playTop + playH * 0.35f
        ax = faceCx; ay = faceCy + faceSpread
        bx = faceCx + faceSpread; by = faceCy
        xx = faceCx - faceSpread; xy = faceCy
        yx = faceCx; yy = faceCy - faceSpread

        rsCx = (faceCx - stickRadius * 1.52f).coerceAtLeast(wf * 0.60f)
        rsCy = playTop + playH * 0.70f

        // L3 / R3 compact thumbstick-click pills nestled near bottom corners
        val thumbW = (wf * 0.068f).coerceIn(44f * d, 64f * d)
        val thumbH = 30f * d
        rectL3.set(padX, hf - 12f * d - thumbH, padX + thumbW, hf - 12f * d)
        rectR3.set(wf - padX - thumbW, hf - 12f * d - thumbH, wf - padX, hf - 12f * d)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val rPill = 12f * d
        val btns = state.buttons

        // 1. Shoulders & Triggers
        drawRectBtn(canvas, rectLT, rPill, "LT", bindingSub(GamepadButton.LT), state.lt > 0, accentColor)
        drawRectBtn(canvas, rectLB, rPill, "LB", bindingSub(GamepadButton.LB), (btns and GamepadXInput.LEFT_SHOULDER) != 0, accentColor)
        drawRectBtn(canvas, rectRB, rPill, "RB", bindingSub(GamepadButton.RB), (btns and GamepadXInput.RIGHT_SHOULDER) != 0, accentColor)
        drawRectBtn(canvas, rectRT, rPill, "RT", bindingSub(GamepadButton.RT), state.rt > 0, accentColor)

        // 2. Center Utility Pills
        drawRectBtn(canvas, rectBack, 99f * d, "BACK", bindingSub(GamepadButton.BACK), (btns and GamepadXInput.BACK) != 0, accentColor, compact = true)
        if (controlMode == GamepadControlMode.XBOX_360) {
            drawRectBtn(canvas, rectGuide, 99f * d, "X", null, (btns and GamepadXInput.GUIDE) != 0, colorA, compact = true)
        }
        drawRectBtn(canvas, rectStart, 99f * d, "START", bindingSub(GamepadButton.START), (btns and GamepadXInput.START) != 0, accentColor, compact = true)

        // 3. L3 / R3 pills
        drawRectBtn(canvas, rectL3, 99f * d, "L3", bindingSub(GamepadButton.L3), (btns and GamepadXInput.LEFT_THUMB) != 0, accentColor, compact = true)
        drawRectBtn(canvas, rectR3, 99f * d, "R3", bindingSub(GamepadButton.R3), (btns and GamepadXInput.RIGHT_THUMB) != 0, accentColor, compact = true)

        // 4. Left & Right Analog Sticks
        val lsLabel = if (controlMode == GamepadControlMode.KEYBOARD_MOUSE) {
            val u = bindings[GamepadButton.LS_UP]?.shortLabel.orEmpty()
            val l = bindings[GamepadButton.LS_LEFT]?.shortLabel.orEmpty()
            val dn = bindings[GamepadButton.LS_DOWN]?.shortLabel.orEmpty()
            val r = bindings[GamepadButton.LS_RIGHT]?.shortLabel.orEmpty()
            if (u == "W" && l == "A" && dn == "S" && r == "D") "WASD" else "MOVE"
        } else "L"
        val rsLabel = if (controlMode == GamepadControlMode.KEYBOARD_MOUSE) "LOOK" else "R"
        drawStick(canvas, lsCx, lsCy, lsRawX, lsRawY, lsLabel)
        drawStick(canvas, rsCx, rsCy, rsRawX, rsRawY, rsLabel)

        // 5. 8-way D-Pad
        drawDpad(canvas, btns)

        // 6. A / B / X / Y diamond
        drawFaceBtn(canvas, ax, ay, "A", bindingSub(GamepadButton.A), colorA, (btns and GamepadXInput.A) != 0)
        drawFaceBtn(canvas, bx, by, "B", bindingSub(GamepadButton.B), colorB, (btns and GamepadXInput.B) != 0)
        drawFaceBtn(canvas, xx, xy, "X", bindingSub(GamepadButton.X), colorX, (btns and GamepadXInput.X) != 0)
        drawFaceBtn(canvas, yx, yy, "Y", bindingSub(GamepadButton.Y), colorY, (btns and GamepadXInput.Y) != 0)
    }

    private fun bindingSub(btn: GamepadButton): String? {
        if (controlMode != GamepadControlMode.KEYBOARD_MOUSE) return null
        val b = bindings[btn] ?: return null
        return if (b is GamepadBinding.None) null else b.shortLabel
    }

    private fun drawRectBtn(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        label: String,
        sub: String?,
        pressed: Boolean,
        activeTint: Int,
        compact: Boolean = false,
    ) {
        val d = resources.displayMetrics.density
        fillPaint.color = if (pressed) ColorUtil.withAlpha(activeTint, 0xCC) else buttonBgColor
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.strokeWidth = (if (pressed) 2f else 1.2f) * d
        strokePaint.color = if (pressed) activeTint else borderColor
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        val fg = if (pressed) ColorUtil.contrastText(activeTint) else primaryTextColor
        labelPaint.color = fg
        labelPaint.textSize = (if (compact) 11f else 13f) * d
        val cy = rect.centerY()
        if (sub != null && !compact) {
            canvas.drawText(label, rect.centerX(), cy - 1f * d, labelPaint)
            subLabelPaint.color = if (pressed) ColorUtil.withAlpha(fg, 0xDD) else secondaryTextColor
            subLabelPaint.textSize = 10f * d
            canvas.drawText(sub, rect.centerX(), cy + 12f * d, subLabelPaint)
        } else {
            val text = sub ?: label
            val offset = -(labelPaint.descent() + labelPaint.ascent()) * 0.5f
            canvas.drawText(text, rect.centerX(), cy + offset, labelPaint)
        }
    }

    private fun drawStick(canvas: Canvas, cx: Float, cy: Float, rawX: Float, rawY: Float, badge: String) {
        val d = resources.displayMetrics.density
        val active = abs(rawX) > 0.01f || abs(rawY) > 0.01f

        // Outer base well
        fillPaint.color = surfaceColor
        canvas.drawCircle(cx, cy, stickRadius, fillPaint)
        strokePaint.strokeWidth = (if (active) 2f else 1.4f) * d
        strokePaint.color = if (active) ColorUtil.withAlpha(accentColor, 0xAA) else borderColor
        canvas.drawCircle(cx, cy, stickRadius, strokePaint)

        // Subtle inner guide ring
        strokePaint.strokeWidth = 1f * d
        strokePaint.color = ColorUtil.withAlpha(borderColor, 0x44)
        canvas.drawCircle(cx, cy, stickRadius * 0.52f, strokePaint)

        // Thumbstick knob
        val travel = stickRadius - knobRadius * 0.72f
        val kx = cx + rawX * travel
        val ky = cy + rawY * travel
        fillPaint.color = if (active) accentColor else buttonBgColor
        canvas.drawCircle(kx, ky, knobRadius, fillPaint)
        strokePaint.strokeWidth = 1.6f * d
        strokePaint.color = if (active) ColorUtil.contrastText(accentColor) else borderColor
        canvas.drawCircle(kx, ky, knobRadius, strokePaint)

        labelPaint.color = if (active) ColorUtil.contrastText(accentColor) else secondaryTextColor
        labelPaint.textSize = 11f * d
        val offset = -(labelPaint.descent() + labelPaint.ascent()) * 0.5f
        canvas.drawText(badge, kx, ky + offset, labelPaint)
    }

    private fun drawDpad(canvas: Canvas, btns: Int) {
        val d = resources.displayMetrics.density
        val r = 7f * d
        fillPaint.color = buttonBgColor
        canvas.drawRoundRect(dpadRectH, r, r, fillPaint)
        canvas.drawRoundRect(dpadRectV, r, r, fillPaint)
        strokePaint.strokeWidth = 1.2f * d
        strokePaint.color = borderColor
        canvas.drawRoundRect(dpadRectH, r, r, strokePaint)
        canvas.drawRoundRect(dpadRectV, r, r, strokePaint)

        // Highlight pressed arms
        val armW = dpadRectV.width()
        val armH = dpadRectH.height()
        fillPaint.color = ColorUtil.withAlpha(accentColor, 0xCC)
        if ((btns and GamepadXInput.DPAD_UP) != 0) {
            canvas.drawRoundRect(dpadRectV.left, dpadRectV.top, dpadRectV.right, dpadCy - armH * 0.35f, r, r, fillPaint)
        }
        if ((btns and GamepadXInput.DPAD_DOWN) != 0) {
            canvas.drawRoundRect(dpadRectV.left, dpadCy + armH * 0.35f, dpadRectV.right, dpadRectV.bottom, r, r, fillPaint)
        }
        if ((btns and GamepadXInput.DPAD_LEFT) != 0) {
            canvas.drawRoundRect(dpadRectH.left, dpadRectH.top, dpadCx - armW * 0.35f, dpadRectH.bottom, r, r, fillPaint)
        }
        if ((btns and GamepadXInput.DPAD_RIGHT) != 0) {
            canvas.drawRoundRect(dpadCx + armW * 0.35f, dpadRectH.top, dpadRectH.right, dpadRectH.bottom, r, r, fillPaint)
        }

        // Direction chevrons
        labelPaint.color = secondaryTextColor
        labelPaint.textSize = 11f * d
        val off = -(labelPaint.descent() + labelPaint.ascent()) * 0.5f
        val dOff = dpadRadius * 0.66f
        canvas.drawText("▲", dpadCx, dpadCy - dOff + off, labelPaint)
        canvas.drawText("▼", dpadCx, dpadCy + dOff + off, labelPaint)
        canvas.drawText("◀", dpadCx - dOff, dpadCy + off, labelPaint)
        canvas.drawText("▶", dpadCx + dOff, dpadCy + off, labelPaint)
    }

    private fun drawFaceBtn(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        letter: String,
        sub: String?,
        ringColor: Int,
        pressed: Boolean,
    ) {
        val d = resources.displayMetrics.density
        fillPaint.color = if (pressed) ringColor else buttonBgColor
        canvas.drawCircle(cx, cy, faceBtnRadius, fillPaint)
        strokePaint.strokeWidth = (if (pressed) 2.5f else 2f) * d
        strokePaint.color = if (pressed) Color.WHITE else ringColor
        canvas.drawCircle(cx, cy, faceBtnRadius, strokePaint)

        val fg = if (pressed) ColorUtil.contrastText(ringColor) else primaryTextColor
        labelPaint.color = fg
        labelPaint.textSize = (if (sub != null) 14f else 16f) * d
        if (sub != null) {
            canvas.drawText(letter, cx, cy - 1f * d, labelPaint)
            subLabelPaint.color = if (pressed) ColorUtil.withAlpha(fg, 0xE0) else secondaryTextColor
            subLabelPaint.textSize = 9.5f * d
            canvas.drawText(sub, cx, cy + 12f * d, subLabelPaint)
        } else {
            val offset = -(labelPaint.descent() + labelPaint.ascent()) * 0.5f
            canvas.drawText(letter, cx, cy + offset, labelPaint)
        }
    }

    // ── Multi-touch handling ─────────────────────────────────────────────────

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val idx = event.actionIndex
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val id = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                val target = hitTest(x, y)
                if (target != null) {
                    assignPointer(id, target, x, y)
                    if (target != ControlTarget.LEFT_STICK && target != ControlTarget.RIGHT_STICK) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    recomputeState()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                var changed = false
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    val slot = findPointerSlot(id)
                    if (slot >= 0) {
                        ptrX[slot] = event.getX(i)
                        ptrY[slot] = event.getY(i)
                        changed = true
                    }
                }
                if (changed) recomputeState()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(idx)
                releasePointer(id)
                recomputeState()
                if (action == MotionEvent.ACTION_UP) performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                resetAllInputs()
            }
        }
        return true
    }

    private fun hitTest(x: Float, y: Float): ControlTarget? {
        val pad = 8f * resources.displayMetrics.density
        fun inRect(r: RectF) = x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad
        fun inCircle(cx: Float, cy: Float, rad: Float) = hypot((x - cx).toDouble(), (y - cy).toDouble()) <= rad

        if (inRect(rectLT)) return ControlTarget.LT
        if (inRect(rectLB)) return ControlTarget.LB
        if (inRect(rectRT)) return ControlTarget.RT
        if (inRect(rectRB)) return ControlTarget.RB
        if (inRect(rectBack)) return ControlTarget.BACK
        if (controlMode == GamepadControlMode.XBOX_360 && inRect(rectGuide)) return ControlTarget.GUIDE
        if (inRect(rectStart)) return ControlTarget.START
        if (inRect(rectL3)) return ControlTarget.L3
        if (inRect(rectR3)) return ControlTarget.R3

        // Face buttons (generous touch radius)
        val faceHit = faceBtnRadius * 1.18f
        if (inCircle(ax, ay, faceHit)) return ControlTarget.A
        if (inCircle(bx, by, faceHit)) return ControlTarget.B
        if (inCircle(xx, xy, faceHit)) return ControlTarget.X
        if (inCircle(yx, yy, faceHit)) return ControlTarget.Y

        // Sticks (generous capture radius)
        if (inCircle(lsCx, lsCy, stickRadius * 1.25f)) return ControlTarget.LEFT_STICK
        if (inCircle(rsCx, rsCy, stickRadius * 1.25f)) return ControlTarget.RIGHT_STICK

        // D-Pad
        if (inCircle(dpadCx, dpadCy, dpadRadius * 1.18f)) return ControlTarget.DPAD
        return null
    }

    private fun findPointerSlot(id: Int): Int {
        for (i in 0 until maxPointers) {
            if (ptrIds[i] == id) return i
        }
        return -1
    }

    private fun assignPointer(id: Int, target: ControlTarget, x: Float, y: Float) {
        val existing = findPointerSlot(id)
        val slot = if (existing >= 0) existing else (0 until maxPointers).firstOrNull { ptrIds[it] == -1 } ?: return
        ptrIds[slot] = id
        ptrTargets[slot] = target
        ptrX[slot] = x
        ptrY[slot] = y
    }

    private fun releasePointer(id: Int) {
        val slot = findPointerSlot(id)
        if (slot >= 0) {
            ptrIds[slot] = -1
            ptrTargets[slot] = null
        }
    }

    private fun recomputeState() {
        var btns = 0
        var lt = 0
        var rt = 0
        var newLsX = 0f; var newLsY = 0f
        var newRsX = 0f; var newRsY = 0f
        val maxTravel = (stickRadius - knobRadius * 0.5f).coerceAtLeast(1f)

        for (i in 0 until maxPointers) {
            val target = ptrTargets[i] ?: continue
            val x = ptrX[i]
            val y = ptrY[i]
            when (target) {
                ControlTarget.A -> btns = btns or GamepadXInput.A
                ControlTarget.B -> btns = btns or GamepadXInput.B
                ControlTarget.X -> btns = btns or GamepadXInput.X
                ControlTarget.Y -> btns = btns or GamepadXInput.Y
                ControlTarget.LB -> btns = btns or GamepadXInput.LEFT_SHOULDER
                ControlTarget.RB -> btns = btns or GamepadXInput.RIGHT_SHOULDER
                ControlTarget.LT -> lt = 255
                ControlTarget.RT -> rt = 255
                ControlTarget.BACK -> btns = btns or GamepadXInput.BACK
                ControlTarget.GUIDE -> btns = btns or GamepadXInput.GUIDE
                ControlTarget.START -> btns = btns or GamepadXInput.START
                ControlTarget.L3 -> btns = btns or GamepadXInput.LEFT_THUMB
                ControlTarget.R3 -> btns = btns or GamepadXInput.RIGHT_THUMB
                ControlTarget.LEFT_STICK -> {
                    val dx = x - lsCx
                    val dy = y - lsCy
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    val clamped = min(dist, maxTravel)
                    if (dist > 0.001f) {
                        newLsX = (dx / dist) * (clamped / maxTravel)
                        newLsY = (dy / dist) * (clamped / maxTravel)
                    }
                }
                ControlTarget.RIGHT_STICK -> {
                    val dx = x - rsCx
                    val dy = y - rsCy
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    val clamped = min(dist, maxTravel)
                    if (dist > 0.001f) {
                        newRsX = (dx / dist) * (clamped / maxTravel)
                        newRsY = (dy / dist) * (clamped / maxTravel)
                    }
                }
                ControlTarget.DPAD -> {
                    val dx = x - dpadCx
                    val dy = y - dpadCy
                    val dead = dpadRadius * 0.22f
                    if (abs(dx) > dead || abs(dy) > dead) {
                        if (dy < -dead) btns = btns or GamepadXInput.DPAD_UP
                        if (dy > dead) btns = btns or GamepadXInput.DPAD_DOWN
                        if (dx < -dead) btns = btns or GamepadXInput.DPAD_LEFT
                        if (dx > dead) btns = btns or GamepadXInput.DPAD_RIGHT
                    }
                }
            }
        }

        lsRawX = newLsX
        lsRawY = newLsY
        rsRawX = newRsX
        rsRawY = newRsY

        // Convert screen-Y (down positive) to XInput Y (up positive) with radial deadzone
        val (clx, cly) = GamepadXInput.applyDeadzone(lsRawX, -lsRawY)
        val (crx, cry) = GamepadXInput.applyDeadzone(rsRawX, -rsRawY)

        state.buttons = btns
        state.lt = lt
        state.rt = rt
        state.lx = clx
        state.ly = cly
        state.rx = crx
        state.ry = cry

        invalidate()
        onStateChanged?.invoke()
    }
}
