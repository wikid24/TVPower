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
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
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

data class PickerTab(
    val id: String,
    val label: String,
    val items: List<Triple<String, String, Boolean>>,
)

fun Activity.showTabbedPickerSheet(
    title: String,
    tabs: List<PickerTab>,
    initialTabId: String,
    onSelect: (tabId: String, itemId: String) -> Unit,
) {
    if (!isAlive() || tabs.isEmpty()) return
    val dialog = Dialog(this)
    dialog.setContentView(R.layout.dialog_input_picker)
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val onAccent = ColorUtil.contrastText(accent)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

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

    var activeTabId = tabs.firstOrNull { it.id == initialTabId }?.id ?: tabs.first().id

    val tabBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * d
            setColor(theme.surfaceBg)
        }
        setPadding(dp(3), dp(3), dp(3), dp(3))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(10) }
    }

    val container = dialog.findViewById<LinearLayout>(R.id.inputs_container)
    // Lock minimum height to the tallest tab (capped at half-screen) so switching tabs never
    // shifts the segmented bar under the user's thumb.
    val maxRows = tabs.maxOf { it.items.size }
    val cappedMinHeight = minOf(
        maxRows * dp(52) + (maxRows - 1).coerceAtLeast(0),
        (resources.displayMetrics.heightPixels * 0.50f).toInt(),
    )
    container.minimumHeight = cappedMinHeight

    val picked = java.util.concurrent.atomic.AtomicBoolean(false)
    val tabViews = LinkedHashMap<String, TextView>(tabs.size)

    fun renderItems() {
        container.removeAllViews()
        val tab = tabs.firstOrNull { it.id == activeTabId } ?: return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(theme.surfaceBg)
                cornerRadius = 14 * d
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        tab.items.forEachIndexed { i, (id, label, isActive) ->
            if (i > 0) {
                card.addView(android.view.View(this).apply {
                    setBackgroundColor(theme.divider)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                        .also { it.marginStart = dp(16) }
                })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true; isFocusable = true
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(ColorUtil.withAlpha(theme.primaryText, 0x2A)),
                    null, android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE)
                )
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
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
                    setTextColor(accent)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
            }
            row.setOnClickListener {
                if (!picked.compareAndSet(false, true)) return@setOnClickListener
                it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                val chosenTab = activeTabId
                row.postDelayed({
                    if (isAlive() && dialog.isShowing) {
                        dialog.dismiss()
                        onSelect(chosenTab, id)
                    }
                }, 110)
            }
            card.addView(row)
        }
        container.addView(card)
    }

    fun styleTabs() {
        tabViews.forEach { (id, tv) ->
            val selected = id == activeTabId
            tv.setTextColor(if (selected) onAccent else theme.secondaryText)
            tv.background = if (selected) {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 9f * d
                    setColor(accent)
                }
            } else {
                null
            }
        }
    }

    tabs.forEach { tab ->
        val tv = TextView(this).apply {
            text = tab.label
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            isClickable = true; isFocusable = true
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            setOnClickListener {
                if (activeTabId == tab.id) return@setOnClickListener
                it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                activeTabId = tab.id
                styleTabs()
                renderItems()
            }
        }
        tabViews[tab.id] = tv
        tabBar.addView(tv)
    }

    val titleIndex = root.indexOfChild(titleView)
    root.addView(tabBar, (titleIndex + 1).coerceAtMost(root.childCount))
    styleTabs()
    renderItems()

    UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
}
