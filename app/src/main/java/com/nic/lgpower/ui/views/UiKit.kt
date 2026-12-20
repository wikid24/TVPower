package com.nic.lgpower.ui.views

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import com.nic.lgpower.R

/**
 * Shared programmatic drawable & bottom-sheet helpers used across dialogs and settings screens
 * to avoid duplicating GradientDrawable and Dialog window boilerplate.
 */
internal object UiKit {

    fun roundedBg(
        fillColor: Int,
        radiusPx: Float,
        strokeWidthPx: Int = 0,
        strokeColor: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    fun sheetSurfaceBg(fillColor: Int, radiusPx: Float): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadii = floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f)
    }

    fun sheetHandle(activity: Activity, color: Int, bottomMarginDp: Int = 14): View {
        val d = activity.resources.displayMetrics.density
        return View(activity).apply {
            background = roundedBg(color, 2f * d)
            layoutParams = LinearLayout.LayoutParams((36f * d).toInt(), (4f * d).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (bottomMarginDp * d).toInt()
            }
        }
    }

    fun showBottomSheetDialog(
        dialog: Dialog,
        content: View,
        heightPx: Int = WindowManager.LayoutParams.WRAP_CONTENT,
        softInputAdjust: Boolean = false,
    ) {
        dialog.setContentView(content)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, heightPx)
            setGravity(Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.55f)
            if (softInputAdjust) {
                @Suppress("DEPRECATION")
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
        }
        dialog.show()
    }
}
