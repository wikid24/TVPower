package com.nic.lgpower.ui.views

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager

fun Activity.showPickerSheet(
    title: String,
    items: List<Triple<String, String, Boolean>>,
    onLongPress: ((String) -> Unit)? = null,
    onSelect: (String) -> Unit
) {
    if (!isAlive()) return
    val dialog = Dialog(this)
    dialog.setContentView(R.layout.dialog_input_picker)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density

    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        setGravity(Gravity.BOTTOM)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.55f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }

    val root = dialog.findViewById<LinearLayout>(R.id.picker_root)
    root.background = GradientDrawable().apply {
        setColor(theme.windowBg)
        val r = 20 * d
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }
    val handleZone = createSheetHandleZone(
        color = ColorUtil.withAlpha(theme.secondaryText, 0x55),
        bottomMarginDp = 4,
    )
    root.addView(handleZone, 0)
    UiKit.applyBottomSheetInsets(dialog, root)

    val titleView = dialog.findViewById<TextView>(R.id.dialog_picker_title).apply {
        text = title.uppercase()
        setTextColor(theme.sectionLabel)
    }
    attachSheetDragToDismiss(dialog, root, handleZone, titleView)

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 14 * d
        }
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    val picked = java.util.concurrent.atomic.AtomicBoolean(false)
    items.forEachIndexed { i, (id, label, isActive) ->
        if (i > 0) {
            card.addView(android.view.View(this).apply {
                setBackgroundColor(theme.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                    .also { it.marginStart = (16 * d).toInt() }
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            // Pressed feedback; rows had none, so a tap looked like nothing happened
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(ColorUtil.withAlpha(theme.primaryText, 0x2A)),
                null, android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
            setPadding((16*d).toInt(), 0, (16*d).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (52*d).toInt())
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (isActive) {
            row.addView(TextView(this).apply {
                text = "✓"
                textSize = 18f
                setTextColor(theme.btnAccentBg)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
        }
        // Let the ripple show before the sheet goes away (guarded across all rows against double-taps)
        row.setOnClickListener {
            if (!picked.compareAndSet(false, true)) return@setOnClickListener
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            row.postDelayed({
                if (isAlive() && dialog.isShowing) {
                    dialog.dismiss()
                    onSelect(id)
                }
            }, 110)
        }
        if (onLongPress != null) row.setOnLongClickListener {
            if (!picked.compareAndSet(false, true)) return@setOnLongClickListener true
            it.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            if (isAlive() && dialog.isShowing) {
                dialog.dismiss()
                onLongPress(id)
            }
            true
        }
        card.addView(row)
    }

    dialog.findViewById<LinearLayout>(R.id.inputs_container).addView(card)
    UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
}
