package com.nic.lgpower.ui.views

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * Bottom sheet for "are you sure" moments: a red chip, a title, a body and one accent
 * button. Cancelling (back / tap outside) runs [onCancel], and closes the screen when
 * [cancelClosesScreen] is set.
 */
fun android.app.Activity.showWarningSheet(
    chipText: String,
    title: String,
    body: String,
    buttonText: String,
    cancelClosesScreen: Boolean,
    onAccept: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null
): Dialog {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val dialog = Dialog(this)
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(4), dp(20), dp(20))
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            val r = 20 * d
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }
    val handleZone = createSheetHandleZone(
        color = com.nic.lgpower.ui.theme.ColorUtil.withAlpha(theme.secondaryText, 0x55),
        pillWidthDp = 38,
        bottomMarginDp = 6,
    )
    content.addView(handleZone)
    val danger = com.nic.lgpower.ui.theme.ColorUtil.dangerText(theme.surfaceBg)
    content.addView(TextView(this).apply {
        text = chipText
        isAllCaps = true
        textSize = 10f
        letterSpacing = 0.09f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setTextColor(danger)
        background = GradientDrawable().apply {
            cornerRadius = 99 * d
            setStroke(dp(1), com.nic.lgpower.ui.theme.ColorUtil.withAlpha(danger, 0x59))
        }
        setPadding(dp(9), dp(2), dp(9), dp(2))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(9) }
    })
    val scrollBody = android.widget.ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        )
    }
    val innerText = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@showWarningSheet).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
        })
        addView(TextView(this@showWarningSheet).apply {
            text = body
            textSize = 13f
            setTextColor(theme.secondaryText)
            setPadding(0, dp(8), 0, dp(16))
        })
    }
    scrollBody.addView(innerText)
    content.addView(scrollBody)
    content.addView(TextView(this).apply {
        text = buttonText
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(theme.btnAccentText)
        background = GradientDrawable().apply { cornerRadius = 11 * d; setColor(theme.btnAccentBg) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
        isClickable = true; isFocusable = true
        setOnClickListener {
            dialog.dismiss()
            onAccept?.invoke()
        }
    })

    dialog.setContentView(content)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        setGravity(Gravity.BOTTOM)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.55f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }
    attachSheetDragToDismiss(dialog, content, handleZone) { dialog.cancel() }
    UiKit.applyBottomSheetInsets(dialog, content)
    dialog.setOnCancelListener { onCancel?.invoke(); if (cancelClosesScreen) finish() }
    if (isAlive()) {
        UiKit.bindDestroyAutoDismiss(dialog)
        dialog.show()
    }
    return dialog
}
