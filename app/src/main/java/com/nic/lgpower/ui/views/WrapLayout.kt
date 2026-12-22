package com.nic.lgpower.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup

/**
 * Lightweight flow/wrap container for compact PC shortcut chips. Avoids adding a Flexbox dependency.
 */
class WrapLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    var hGapPx: Int = (6 * resources.displayMetrics.density).toInt()
    var vGapPx: Int = (6 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val childWSpec = MeasureSpec.makeMeasureSpec(maxWidth.coerceAtLeast(0), MeasureSpec.AT_MOST)
        val childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var x = 0
        var y = 0
        var rowHeight = 0
        var usedWidth = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            child.measure(childWSpec, childHSpec)
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > 0 && x + hGapPx + cw > maxWidth) {
                y += rowHeight + vGapPx
                x = 0
                rowHeight = 0
            }
            if (x > 0) x += hGapPx
            x += cw
            if (ch > rowHeight) rowHeight = ch
            if (x > usedWidth) usedWidth = x
        }
        val totalHeight = y + rowHeight + paddingTop + paddingBottom
        val totalWidth = usedWidth + paddingLeft + paddingRight
        setMeasuredDimension(
            resolveSize(totalWidth, widthMeasureSpec),
            resolveSize(totalHeight, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val maxWidth = width - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowHeight = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > 0 && x + hGapPx + cw > maxWidth) {
                y += rowHeight + vGapPx
                x = 0
                rowHeight = 0
            }
            if (x > 0) x += hGapPx
            val left = if (isRtl) width - paddingRight - x - cw else paddingLeft + x
            val top = paddingTop + y
            child.layout(left, top, left + cw, top + ch)
            x += cw
            if (ch > rowHeight) rowHeight = ch
        }
    }
}
