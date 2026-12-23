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
    private var naturalDefaultHeightPx: Int? = null

    fun bindScrollableContent(content: View, vararg extraDragViews: View) {
        boundContent = content
        content.post {
            if (naturalDefaultHeightPx == null && content.height > 0) {
                naturalDefaultHeightPx = content.height.coerceIn(compactHeightPx, defaultHeightPx)
            }
        }
        attachDragTouch(handleZone)
        extraDragViews.forEach { attachDragTouch(it) }
    }

    private fun restingDefaultHeight(): Int = naturalDefaultHeightPx ?: defaultHeightPx

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragTouch(target: View) {
        val d = sheetRoot.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        var downRawY = 0f
        var prevRawY = 0f
        var lastDy = 0f
        var startH = defaultHeightPx

        target.setOnTouchListener { _, event ->
            val content = boundContent ?: return@setOnTouchListener false
            val baseDefaultH = restingDefaultHeight()
            val minDragH = minOf(compactHeightPx, baseDefaultH)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheetRoot.animate().cancel()
                    downRawY = event.rawY
                    prevRawY = downRawY
                    lastDy = 0f
                    startH = content.height.takeIf { it > 0 } ?: baseDefaultH
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val totalDy = event.rawY - downRawY
                    lastDy = event.rawY - prevRawY
                    prevRawY = event.rawY

                    val desiredH = startH - totalDy.toInt()
                    if (desiredH >= minDragH) {
                        if (sheetRoot.translationY != 0f) sheetRoot.translationY = 0f
                        setContentHeight(content, desiredH.coerceAtMost(expandedHeightPx))
                    } else {
                        setContentHeight(content, minDragH)
                        sheetRoot.translationY = (minDragH - desiredH).toFloat()
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (sheetRoot.translationY > dp(72) || (sheetRoot.translationY > dp(18) && lastDy > dp(5))) {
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

                else -> false
            }
        }
    }

    private fun setContentHeight(content: View, heightPx: Int) {
        val lp = content.layoutParams ?: return
        if (lp.height != heightPx) {
            lp.height = heightPx
            content.layoutParams = lp
        }
    }

    fun show() {
        val act = dialog.context as? Activity
        if (act != null && !act.isAlive()) return
        UiKit.bindDestroyAutoDismiss(dialog)
        dialog.show()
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

    return DraggableBottomSheet(
        dialog = dialog,
        sheetRoot = sheetRoot,
        handleZone = handleZone,
        compactHeightPx = (screenH * 0.28f).toInt(),
        defaultHeightPx = (screenH * defaultHeightFraction).toInt(),
        expandedHeightPx = (screenH * 0.84f).toInt(),
    )
}
