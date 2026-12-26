package com.nic.lgpower.ui.views

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig

/**
 * Lightweight, zero-dependency bottom sheet container with a free-dragging top grab handle:
 * drag up or down to resize smoothly to any height (stays where released without snapping to
 * half-screen or full-screen), or pull down past minimum height to swipe-dismiss.
 */
class DraggableBottomSheet(
    val dialog: Dialog,
    val sheetRoot: LinearLayout,
    val handleZone: FrameLayout,
    private val compactHeightPx: Int,
    val defaultHeightPx: Int,
    private val expandedHeightPx: Int,
) {
    private var boundContent: View? = null
    private var naturalHeightPx: Int? = null

    init {
        attachDragTouch(handleZone)
    }

    fun bindScrollableContent(content: View, vararg extraDragViews: View) {
        boundContent = content
        content.post {
            if (naturalHeightPx == null && content.height > 0) {
                naturalHeightPx = content.height.coerceAtMost(defaultHeightPx)
            }
        }
        extraDragViews.forEach { attachDragTouch(it) }
    }

    private fun minDragHeightPx(d: Float): Int {
        val floor = (64f * d).toInt()
        val nat = naturalHeightPx ?: defaultHeightPx
        return minOf(compactHeightPx, nat).coerceAtLeast(floor)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragTouch(target: View) {
        val d = sheetRoot.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        var downRawY = 0f
        var prevRawY = 0f
        var lastDy = 0f
        var startH = defaultHeightPx
        var startedAboveCompact = false

        target.setOnTouchListener { _, event ->
            val content = boundContent
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheetRoot.animate().cancel()
                    downRawY = event.rawY
                    prevRawY = downRawY
                    lastDy = 0f
                    if (content != null) {
                        val curH = content.height
                        if (naturalHeightPx == null && curH > 0) {
                            naturalHeightPx = curH.coerceAtMost(defaultHeightPx)
                        }
                        startH = curH.takeIf { it > 0 } ?: (naturalHeightPx ?: defaultHeightPx)
                        startedAboveCompact = startH > minDragHeightPx(d) + dp(12)
                    } else {
                        startedAboveCompact = false
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val totalDy = event.rawY - downRawY
                    lastDy = event.rawY - prevRawY
                    prevRawY = event.rawY

                    if (content == null) {
                        // Fixed-height drawer fallback: swipe down to dismiss, subtle rubber-band up
                        sheetRoot.translationY = if (totalDy >= 0f) {
                            totalDy
                        } else {
                            (totalDy * 0.22f).coerceAtLeast(-dp(22).toFloat())
                        }
                        return@setOnTouchListener true
                    }

                    val minDragH = minDragHeightPx(d)
                    val chromeH = (sheetRoot.height - content.height).coerceAtLeast(0)
                    val maxSheetH = (sheetRoot.resources.displayMetrics.heightPixels * 0.88f).toInt()
                    val maxH = minOf(expandedHeightPx, (maxSheetH - chromeH).coerceAtLeast(minDragH))

                    val desiredH = startH - totalDy.toInt()
                    if (desiredH >= minDragH) {
                        if (sheetRoot.translationY != 0f) sheetRoot.translationY = 0f
                        setContentHeight(content, desiredH.coerceAtMost(maxH))
                    } else {
                        setContentHeight(content, minDragH)
                        val overshoot = (minDragH - desiredH).toFloat()
                        // Damp overshoot while shrinking from a taller height so hitting compact
                        // height feels like a physical stop instead of accidentally dismissing.
                        sheetRoot.translationY = if (startedAboveCompact) overshoot * 0.65f else overshoot
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val shouldDismiss = if (startedAboveCompact) {
                        sheetRoot.translationY > dp(120)
                    } else {
                        sheetRoot.translationY > dp(72) || (sheetRoot.translationY > dp(28) && lastDy > dp(6))
                    }
                    if (shouldDismiss) {
                        sheetRoot.animate()
                            .translationY(sheetRoot.height.toFloat().coerceAtLeast(dp(300).toFloat()))
                            .setDuration(150)
                            .withEndAction { if (dialog.isShowing) dialog.dismiss() }
                            .start()
                    } else if (sheetRoot.translationY != 0f) {
                        sheetRoot.animate().translationY(0f).setDuration(160).start()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (sheetRoot.translationY != 0f) {
                        sheetRoot.animate().translationY(0f).setDuration(160).start()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun setContentHeight(content: View, heightPx: Int) {
        val lp = content.layoutParams ?: return
        var changed = false
        if (lp is LinearLayout.LayoutParams && lp.weight != 0f) {
            lp.weight = 0f
            changed = true
        }
        if (lp.height != heightPx) {
            lp.height = heightPx
            changed = true
        }
        if (changed) {
            content.layoutParams = lp
        }
    }

    fun show() {
        val act = UiKit.unwrapActivity(dialog.context)
        if (act != null && !act.isAlive()) return
        dialog.show()
    }
}

/**
 * Builds a thumb-friendly full-width top grab handle zone (centered pill bar) for fixed-height
 * bottom sheets that don't use [createDraggableBottomSheet].
 */
fun Activity.createSheetHandleZone(
    color: Int,
    pillWidthDp: Int = 40,
    bottomMarginDp: Int = 6,
): FrameLayout {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    return FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(28),
        ).apply { bottomMargin = dp(bottomMarginDp) }
        addView(View(this@createSheetHandleZone).apply {
            background = GradientDrawable().apply {
                cornerRadius = 3f * d
                setColor(color)
            }
            layoutParams = FrameLayout.LayoutParams(dp(pillWidthDp), dp(4), Gravity.CENTER)
        })
    }
}

/**
 * Attaches smooth vertical drag-to-dismiss to one or more handle/header views on any bottom-sheet
 * container (whether hosted in a [Dialog] or a floating [Activity] overlay). If a target is
 * clickable, short taps without vertical movement still trigger `performClick()`.
 */
@SuppressLint("ClickableViewAccessibility")
fun attachViewDragToDismiss(
    sheetRoot: View,
    vararg dragTargets: View,
    onDismiss: () -> Unit,
) {
    val d = sheetRoot.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val touchSlop = android.view.ViewConfiguration.get(sheetRoot.context).scaledTouchSlop
    dragTargets.forEach { target ->
        var downRawY = 0f
        var prevRawY = 0f
        var lastDy = 0f
        var dragged = false
        target.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheetRoot.animate().cancel()
                    downRawY = event.rawY
                    prevRawY = downRawY
                    lastDy = 0f
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val totalDy = event.rawY - downRawY
                    lastDy = event.rawY - prevRawY
                    prevRawY = event.rawY
                    if (!dragged && kotlin.math.abs(totalDy) > touchSlop) {
                        dragged = true
                    }
                    if (dragged) {
                        sheetRoot.translationY = totalDy.coerceAtLeast(0f)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        if (v.isClickable) v.performClick()
                    } else if (sheetRoot.translationY > dp(72) || (sheetRoot.translationY > dp(18) && lastDy > dp(5))) {
                        sheetRoot.animate()
                            .translationY(sheetRoot.height.toFloat().coerceAtLeast(dp(300).toFloat()))
                            .setDuration(150)
                            .withEndAction { onDismiss() }
                            .start()
                    } else if (sheetRoot.translationY != 0f) {
                        sheetRoot.animate().translationY(0f).setDuration(160).start()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (sheetRoot.translationY != 0f) {
                        sheetRoot.animate().translationY(0f).setDuration(160).start()
                    }
                    true
                }
                else -> false
            }
        }
    }
}

/**
 * Attaches smooth vertical drag-to-dismiss to one or more handle/header views on a fixed-height
 * bottom sheet dialog.
 */
@SuppressLint("ClickableViewAccessibility")
fun attachSheetDragToDismiss(
    dialog: Dialog,
    sheetRoot: View,
    vararg dragTargets: View,
    onDismiss: (() -> Unit)? = null,
) {
    attachViewDragToDismiss(sheetRoot, *dragTargets) {
        if (dialog.isShowing) {
            if (onDismiss != null) onDismiss() else dialog.dismiss()
        }
    }
}

fun Activity.createDraggableBottomSheet(
    theme: ThemeConfig,
    horizontalPaddingDp: Int = 18,
    bottomPaddingDp: Int = 22,
    defaultHeightFraction: Float = 0.48f,
): DraggableBottomSheet {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val screenH = resources.displayMetrics.heightPixels

    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val scrim = FrameLayout(this).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        setOnClickListener { dialog.dismiss() }
    }

    val sheetRoot = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setPadding(dp(horizontalPaddingDp), dp(4), dp(horizontalPaddingDp), dp(bottomPaddingDp))
        background = GradientDrawable().apply {
            setColor(theme.windowBg)
            val r = 22f * d
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        )
    }

    val handleZone = FrameLayout(this).apply {
        contentDescription = getString(com.nic.lgpower.R.string.sheet_drag_desc)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(28),
        )
        addView(View(this@createDraggableBottomSheet).apply {
            background = GradientDrawable().apply {
                cornerRadius = 3f * d
                setColor(ColorUtil.withAlpha(theme.secondaryText, 0x66))
            }
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(4), Gravity.CENTER)
        })
    }
    sheetRoot.addView(handleZone)
    scrim.addView(sheetRoot)

    dialog.setContentView(scrim)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
        setGravity(Gravity.BOTTOM)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.55f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }
    UiKit.applyBottomSheetInsets(dialog, sheetRoot)
    UiKit.bindDestroyAutoDismiss(dialog)

    return DraggableBottomSheet(
        dialog = dialog,
        sheetRoot = sheetRoot,
        handleZone = handleZone,
        compactHeightPx = (screenH * 0.15f).toInt().coerceAtLeast(dp(110)),
        defaultHeightPx = (screenH * defaultHeightFraction).toInt(),
        expandedHeightPx = (screenH * 0.84f).toInt(),
    )
}
