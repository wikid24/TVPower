package com.nic.lgpower.ui.views

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.app.AlertDialog
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.nic.lgpower.ui.theme.ThemeConfig

/** Converts dp to integer pixels using this Context's display density. */
internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

/** Converts dp to float pixels using this Context's display density. */
internal fun Context.dpf(value: Float): Float = value * resources.displayMetrics.density

/** True when this Activity is still safe to host dialogs or UI updates. */
internal fun Activity.isAlive(): Boolean = !isFinishing && !isDestroyed

/** Emits a light tactile vibration tick using the appropriate API 26–36 Vibrator service. */
internal fun Context.vibrateTick(durationMs: Long = 24L, amplitude: Int = 48) {
    val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        getSystemService(android.os.Vibrator::class.java)
    }
    vibrator?.vibrate(android.os.VibrationEffect.createOneShot(durationMs, amplitude))
}

/**
 * Shows [dialog] only if this Activity is alive and binds an `ON_DESTROY` observer so the window
 * is always dismissed before teardown (preventing `WindowLeaked` crashes).
 */
internal fun ComponentActivity.showManagedDialog(dialog: Dialog): Boolean {
    if (!isAlive()) return false
    UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
    return true
}

/**
 * Shared programmatic drawable, dialog & bottom-sheet helpers used across dialogs and settings
 * screens to avoid duplicating GradientDrawable, AlertDialog styling, and Dialog window boilerplate.
 */
internal object UiKit {

    /** Responsive modal dialog width: 92% of screen width capped at [maxDp] so tablets/landscape stay readable. */
    fun modalDialogWidthPx(context: Context, maxDp: Int = 480): Int =
        minOf((context.resources.displayMetrics.widthPixels * 0.92f).toInt(), context.dp(maxDp))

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

    const val TAG_SHEET_DRAG_HANDLE = "sheet_drag_handle"

    fun sheetHandle(activity: Activity, color: Int, bottomMarginDp: Int = 14): View {
        val d = activity.resources.displayMetrics.density
        val pill = View(activity).apply {
            background = roundedBg(color, 2f * d)
            layoutParams = android.widget.FrameLayout.LayoutParams(
                (38f * d).toInt(),
                (4f * d).toInt(),
                Gravity.CENTER,
            )
        }
        return android.widget.FrameLayout(activity).apply {
            tag = TAG_SHEET_DRAG_HANDLE
            contentDescription = activity.getString(com.nic.lgpower.R.string.sheet_drag_desc)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (28f * d).toInt(),
            ).apply {
                bottomMargin = ((bottomMarginDp - 8).coerceAtLeast(2) * d).toInt()
            }
            addView(pill)
        }
    }

    /** Applies a rounded foreground Material ripple without disturbing the view's existing background. */
    fun applyRipple(view: View, theme: ThemeConfig, radiusDp: Float = 12f, pressedAlpha: Int = 0x2A) {
        val rippleColor = com.nic.lgpower.ui.theme.ColorUtil.withAlpha(theme.primaryText, pressedAlpha)
        val mask = roundedBg(android.graphics.Color.WHITE, view.context.dpf(radiusDp))
        view.foreground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(rippleColor),
            null,
            mask,
        )
    }

    fun themedEditText(
        context: Context,
        theme: ThemeConfig,
        hintText: String = "",
        initialText: String = "",
    ): EditText = EditText(context).apply {
        if (hintText.isNotEmpty()) hint = hintText
        if (initialText.isNotEmpty()) setText(initialText)
        setSingleLine()
        setTextColor(theme.primaryText)
        setHintTextColor(theme.secondaryText)
        background = roundedBg(
            fillColor = theme.windowBg,
            radiusPx = context.dpf(10f),
            strokeWidthPx = context.dp(1),
            strokeColor = theme.btnGhostBorder,
        )
        setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
    }

    fun styleAlertDialog(dialog: AlertDialog, theme: ThemeConfig) {
        val ctx = dialog.context
        dialog.window?.setBackgroundDrawable(roundedBg(theme.surfaceBg, ctx.dpf(16f)))
        @Suppress("DiscouragedApi")
        val titleId = ctx.resources.getIdentifier("alertTitle", "id", "android")
        val titleView: TextView? = (if (titleId != 0) dialog.findViewById(titleId) else null)
            ?: dialog.findViewById(android.R.id.title)
        titleView?.setTextColor(theme.primaryText)
        dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(theme.secondaryText)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(theme.secondaryText)
    }

    /**
     * Applies Android 15–16 edge-to-edge navigation-bar, cutout, and IME insets to bottom-sheet
     * dialog content so bottom action buttons never sit behind 3-button nav bars.
     */
    fun applyBottomSheetInsets(dialog: Dialog, content: View) {
        val baseL = content.paddingLeft
        val baseT = content.paddingTop
        val baseR = content.paddingRight
        val baseB = content.paddingBottom
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val sys = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.navigationBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
            )
            val imeBottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(
                baseL + sys.left,
                baseT,
                baseR + sys.right,
                baseB + maxOf(sys.bottom, imeBottom),
            )
            insets
        }
        dialog.window?.let { w ->
            val theme = com.nic.lgpower.ui.theme.ThemeManager.getActiveTheme(dialog.context)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
                    .isAppearanceLightNavigationBars = theme.statusBarLightIcons
            }
        }
        androidx.core.view.ViewCompat.requestApplyInsets(content)
    }

    /**
     * Attaches an `ON_DESTROY` observer to the host Activity's [Lifecycle] so [dialog] is always
     * dismissed before teardown without overwriting any caller `OnDismissListener`.
     */
    fun bindDestroyAutoDismiss(dialog: Dialog) {
        val owner = unwrapActivity(dialog.context) as? androidx.lifecycle.LifecycleOwner ?: return
        val lifecycle = owner.lifecycle
        val ref = java.lang.ref.WeakReference(dialog)
        lateinit var observer: LifecycleEventObserver
        observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                lifecycle.removeObserver(observer)
                ref.get()?.let { d ->
                    if (d.isShowing) runCatching { d.dismiss() }
                }
            }
        }
        lifecycle.addObserver(observer)
        dialog.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                lifecycle.removeObserver(observer)
            }
        })
    }

    fun showBottomSheetDialog(
        dialog: Dialog,
        content: View,
        heightPx: Int = WindowManager.LayoutParams.WRAP_CONTENT,
        softInputAdjust: Boolean = false,
    ) {
        val hostActivity = unwrapActivity(dialog.context)
        if (hostActivity != null && !hostActivity.isAlive()) return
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
        applyBottomSheetInsets(dialog, content)
        bindDestroyAutoDismiss(dialog)
        content.findViewWithTag<View>(TAG_SHEET_DRAG_HANDLE)?.let { handle ->
            attachSheetDragToDismiss(dialog, content, handle)
        }
        dialog.show()
    }

    /**
     * Reusable [android.widget.ScrollView] capped to [maxHeightPx] when measured with
     * `AT_MOST`/`UNSPECIFIED`, while still respecting `EXACTLY` during draggable sheet resize.
     */
    fun maxHeightScrollView(context: Context, maxHeightPx: Int): android.widget.ScrollView =
        object : android.widget.ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val mode = View.MeasureSpec.getMode(heightMeasureSpec)
                val size = View.MeasureSpec.getSize(heightMeasureSpec)
                val constrained = if (mode == View.MeasureSpec.EXACTLY) {
                    heightMeasureSpec
                } else {
                    val limit = if (mode == View.MeasureSpec.AT_MOST) minOf(size, maxHeightPx) else maxHeightPx
                    View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST)
                }
                super.onMeasure(widthMeasureSpec, constrained)
            }
        }

    internal fun unwrapActivity(context: Context): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }

    /**
     * Excludes Android's edge Back gesture along the left edge of a touchpad surface (API 29+)
     * so swiping right from near the left edge moves the cursor/swipe-pad instead of navigating
     * back. Clamps vertically to Android's 200 dp per-edge exclusion budget centered on the view.
     */
    fun excludeLeftEdgeSystemBackGesture(view: View) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return
        fun applyRects(v: View) {
            if (v.width <= 0 || v.height <= 0) return
            val d = v.resources.displayMetrics.density
            val stripW = (36f * d).toInt().coerceIn(1, v.width)
            val maxH = (200f * d).toInt()
            val h = minOf(v.height, maxH)
            val top = (v.height - h) / 2
            androidx.core.view.ViewCompat.setSystemGestureExclusionRects(
                v,
                listOf(android.graphics.Rect(0, top, stripW, top + h)),
            )
        }
        view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> applyRects(v) }
        if (view.width > 0 && view.height > 0) applyRects(view)
    }
}
