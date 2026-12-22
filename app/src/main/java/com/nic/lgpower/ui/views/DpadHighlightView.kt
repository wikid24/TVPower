package com.nic.lgpower.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * Circular sector press-highlight overlay rendered behind the D-pad directional buttons.
 */
internal class DpadHighlightView @JvmOverloads constructor(
    ctx: Context,
    color: Int = 0,
) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()
    private val sectorPath = Path()
    private val clipPath = Path()
    private val startAngles = floatArrayOf(225f, 315f, 45f, 135f) // up, right, down, left
    var sector = -1

    init {
        isClickable = false
        isFocusable = false
        paint.color = color
    }

    override fun onDraw(canvas: Canvas) {
        if (sector < 0) return
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        clipPath.reset()
        clipPath.addOval(oval, Path.Direction.CW)
        canvas.clipPath(clipPath)
        sectorPath.reset()
        sectorPath.moveTo(cx, cy)
        sectorPath.arcTo(oval, startAngles[sector], 90f)
        sectorPath.close()
        canvas.drawPath(sectorPath, paint)
    }
}
