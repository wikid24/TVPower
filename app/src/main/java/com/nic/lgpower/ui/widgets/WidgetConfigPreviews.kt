package com.nic.lgpower.ui.widgets

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import kotlin.math.abs

// ── 1:1 WYSIWYG Live Interactive Widget Previews ────────────────────────

internal fun WidgetConfigActivity.renderLivePreview(theme: ThemeConfig) {
    previewStage.removeAllViews()
    when (kind) {
        WidgetKind.QUICK_ACTION -> previewStage.addView(buildQuickActionPreview(theme))
        WidgetKind.MINI_REMOTE -> previewStage.addView(buildMiniRemotePreview(theme))
        WidgetKind.DPAD_REMOTE -> previewStage.addView(buildDpadRemotePreview(theme))
    }
}

private fun WidgetConfigActivity.widgetFgColor(): Int =
    androidx.core.content.ContextCompat.getColor(this, R.color.widget_fg)

private fun WidgetConfigActivity.widgetSubColor(): Int =
    androidx.core.content.ContextCompat.getColor(this, R.color.widget_sub)

private fun WidgetConfigActivity.widgetSurfaceColor(): Int =
    androidx.core.content.ContextCompat.getColor(this, R.color.widget_surface_bg)

internal fun WidgetConfigActivity.widgetCardBg(d: Float): GradientDrawable = GradientDrawable().apply {
    setColor(widgetSurfaceColor())
    cornerRadius = 22f * d
    setStroke(
        (1 * d).toInt().coerceAtLeast(1),
        androidx.core.content.ContextCompat.getColor(this@widgetCardBg, R.color.widget_surface_stroke),
    )
}

internal fun WidgetConfigActivity.widgetBtnBg(d: Float, strokeColor: Int = 0, dashed: Boolean = false): GradientDrawable =
    GradientDrawable().apply {
        setColor(androidx.core.content.ContextCompat.getColor(this@widgetBtnBg, R.color.widget_btn_bg))
        cornerRadius = 14f * d
        if (strokeColor != 0) {
            val w = (1.5f * d).toInt().coerceAtLeast(1)
            if (dashed) setStroke(w, strokeColor, 6f * d, 4f * d) else setStroke(w, strokeColor)
        }
    }

internal fun WidgetConfigActivity.buildTransportIconView(target: TvStore.Tv?, sizeDp: Int): ImageView {
    val d = resources.displayMetrics.density
    if (target == null) {
        return ImageView(this).apply { visibility = View.GONE }
    }
    val reachability = com.nic.lgpower.core.network.HomeNetworkDetector.checkTargetReachability(
        this,
        prefs,
        target,
        allowQuickProbe = false,
    )
    val surface = widgetSurfaceColor()
    val awayTint = 0xFF666666.toInt()
    val iconRes: Int
    val tint: Int
    when {
        TvStore.isBtPc(target) -> {
            iconRes = R.drawable.ic_transport_bluetooth
            tint = if (reachability.isAvailable) ColorUtil.pcTransportIconTint(false, surface) else awayTint
        }
        TvStore.isSmartHome(target) -> {
            iconRes = R.drawable.ic_lightbulb
            tint = if (reachability.isAvailable) ColorUtil.warningText(surface) else awayTint
        }
        else -> {
            iconRes = R.drawable.ic_transport_wifi
            tint = if (reachability.isAvailable) ColorUtil.pcTransportIconTint(true, surface) else awayTint
        }
    }
    return ImageView(this).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams((sizeDp * d).toInt(), (sizeDp * d).toInt()).apply {
            marginEnd = (4 * d).toInt()
        }
    }
}

internal fun WidgetConfigActivity.buildConnectionDotView(target: TvStore.Tv?, sizeDp: Float): View {
    val d = resources.displayMetrics.density
    val reachability = com.nic.lgpower.core.network.HomeNetworkDetector.checkTargetReachability(
        this,
        prefs,
        target,
        allowQuickProbe = false,
    )
    val dotColor = WidgetConnectionStatus.resolveWidgetDotColor(
        this,
        prefs,
        target,
        reachability,
        allowTcpProbe = false,
        recordRendered = false,
    )
    return View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
        layoutParams = LinearLayout.LayoutParams((sizeDp * d).toInt(), (sizeDp * d).toInt()).apply {
            marginEnd = (5 * d).toInt()
        }
    }
}

private fun WidgetConfigActivity.buildQuickActionPreview(theme: ThemeConfig): View {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val action = currentQuickAction()
    val target = when (action) {
        is WidgetAction.LightsPower -> TvStore.list(prefs).firstOrNull { it.id == action.profileId }
        is WidgetAction.LightsScene -> TvStore.list(prefs).firstOrNull { it.id == action.profileId }
        else -> resolveEffectiveTarget()
    }
    val caps = target?.let { DeviceCapabilities.forDevice(it) }
    val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
    val autoTitle = when (action) {
        is WidgetAction.DeviceCmd -> if (action.command == WidgetCommand.OPEN_PAD && target != null) {
            QuickAccessPrefs.padModeShortLabel(this, preferredPad, caps)
        } else {
            action.command.shortLabelFor(this, caps)
        }
        else -> action.defaultLabel(this)
    }
    val title = customLabelText.trim().ifBlank { autoTitle }
    val subtitle = when (action) {
        is WidgetAction.LightsPower, is WidgetAction.LightsScene -> lightsTargetLabel()
        else -> target?.name.orEmpty()
    }

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = widgetCardBg(d)
        setPadding(dp(12), dp(14), dp(12), dp(14))
        layoutParams = FrameLayout.LayoutParams(dp(146), dp(96), Gravity.CENTER)
        setOnClickListener {
            if (qaCategory == WidgetConfigActivity.ActionCategory.COMMAND) {
                val allowed = WidgetCommand.quickActionOptionsFor(target, QuickAccessPrefs.controllableDevices(prefs))
                openCommandPicker(theme, allowed, caps)
            }
        }
    }

    var usedBitmap = false
    if (action is WidgetAction.LaunchApp && action.appId.isNotBlank()) {
        val rawBmp = if (target != null && TvStore.isWifiPc(target)) {
            WifiPcClient.getInstance(this).loadCachedAppIcon(action.appId)
        } else {
            AppIconCache.loadCachedIcon(this, action.appId)
        }
        if (rawBmp != null) {
            card.addView(ImageView(this).apply {
                setImageBitmap(IconRenderer.toCircle(rawBmp, cacheKey = "wcfg_${action.appId}"))
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            })
            usedBitmap = true
        }
    }
    if (!usedBitmap) {
        val iconRes = if (action is WidgetAction.DeviceCmd) {
            if (action.command == WidgetCommand.OPEN_PAD && target != null) {
                QuickAccessPrefs.padModeIcon(preferredPad)
            } else {
                action.command.iconFor(caps)
            }
        } else {
            action.iconRes()
        }
        card.addView(ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(widgetFgColor())
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
        })
    }

    card.addView(TextView(this).apply {
        text = title
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(widgetFgColor())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        setPadding(0, dp(4), 0, 0)
    })

    if (subtitle.isNotBlank()) {
        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setPadding(0, dp(2), 0, 0)
        }
        subRow.addView(buildTransportIconView(target, sizeDp = 11))
        if (target != null) subRow.addView(buildConnectionDotView(target, sizeDp = 6f))
        subRow.addView(TextView(this).apply {
            text = subtitle
            textSize = 11f
            setTextColor(widgetSubColor())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        })
        card.addView(subRow)
    }

    return card
}

private fun WidgetConfigActivity.buildMiniRemotePreview(theme: ThemeConfig): View {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val target = resolveEffectiveTarget()
    val caps = target?.let { DeviceCapabilities.forDevice(it) }
    val headerTitle = customLabelText.trim().ifBlank { target?.name ?: getString(R.string.app_name) }
    val rightBadge = target?.let { DeviceCapabilities.forDevice(it).shortLabel }
        ?: getString(R.string.widget_follow_active_short)

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = widgetCardBg(d)
        setPadding(dp(12), dp(10), dp(12), dp(12))
        clipChildren = false
        clipToPadding = false
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    // Exact widget header strip
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2), 0, dp(2), dp(8))
    }
    headerRow.addView(buildTransportIconView(target, sizeDp = 12))
    if (target != null) headerRow.addView(buildConnectionDotView(target, sizeDp = 6.5f))
    headerRow.addView(TextView(this).apply {
        text = headerTitle
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(widgetFgColor())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    })
    headerRow.addView(TextView(this).apply {
        text = rightBadge
        textSize = 11f
        setTextColor(widgetSubColor())
    })
    card.addView(headerRow)

    // Interactive draggable button bar (1–5 buttons + optional "+" slot)
    val barRow = buildDraggableHorizontalBar(
        buttons = miniButtons,
        target = target,
        caps = caps,
        theme = theme,
        showLabels = true,
        minButtons = 1,
        pickerOptions = { WidgetCommand.miniPickerOptionsFor(target, QuickAccessPrefs.controllableDevices(prefs)) },
        onMutated = { renderLivePreview(theme) },
    )
    card.addView(barRow)
    return card
}

private fun WidgetConfigActivity.buildDpadRemotePreview(theme: ThemeConfig): View {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val target = resolveEffectiveTarget()
    val caps = target?.let { DeviceCapabilities.forDevice(it) }
    val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
    val overlayPad = QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, target)
    val headerTitle = when {
        customLabelText.trim().isNotBlank() -> customLabelText.trim()
        target != null -> DeviceCapabilities.compactDeviceTag(target)
        else -> getString(R.string.app_name)
    }

    val outer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = widgetCardBg(d)
        setPadding(dp(12), dp(10), dp(12), dp(12))
        clipChildren = false
        clipToPadding = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    // Exact D-Pad widget header: Transport icon + Device Name + Overlay Pad pill
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2), 0, dp(2), dp(10))
    }
    headerRow.addView(buildTransportIconView(target, sizeDp = 13))
    if (target != null) headerRow.addView(buildConnectionDotView(target, sizeDp = 7f))
    headerRow.addView(TextView(this).apply {
        text = headerTitle
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(widgetFgColor())
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    })
    val padPill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = widgetBtnBg(d)
        setPadding(dp(8), dp(5), dp(8), dp(5))
    }
    padPill.addView(ImageView(this).apply {
        setImageResource(QuickAccessPrefs.padModeIcon(overlayPad))
        imageTintList = ColorStateList.valueOf(widgetFgColor())
        layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
    })
    padPill.addView(TextView(this).apply {
        text = QuickAccessPrefs.padModeShortLabel(this@buildDpadRemotePreview, overlayPad, caps)
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        setTextColor(widgetFgColor())
        setPadding(dp(4), 0, 0, 0)
    })
    headerRow.addView(padPill)
    card.addView(headerRow)

    // Interactive 3×3 D-Pad Grid: tap ANY slot to change, drag ANY slot onto another to swap!
    val gridWrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        clipChildren = false
        clipToPadding = false
    }
    val slotViews = arrayOfNulls<View>(WidgetCommand.DPAD_GRID_SIZE)
    for (r in 0 until 3) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(58),
            ).apply { if (r > 0) topMargin = dp(6) }
        }
        for (c in 0 until 3) {
            val idx = r * 3 + c
            val cmd = dpadSlots.getOrElse(idx) { WidgetCommand.OK }
            val cell = buildDpadPreviewCell(cmd, caps, preferredPad, d)
            cell.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (c == 1) {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
            }
            slotViews[idx] = cell
            row.addView(cell)
        }
        gridWrap.addView(row)
    }
    attachDpadGridSwapGestures(gridWrap, slotViews, accent, theme)
    card.addView(gridWrap)

    // Subtle divider + label for the optional bottom quick bar (visible when resized taller)
    card.addView(TextView(this).apply {
        text = getString(R.string.widget_bottom_bar_header)
        isAllCaps = true
        textSize = 9.5f
        letterSpacing = 0.06f
        setTextColor(widgetSubColor())
        setPadding(dp(2), dp(10), dp(2), dp(5))
    })

    val bottomBar = buildDraggableHorizontalBar(
        buttons = dpadBottomButtons,
        target = target,
        caps = caps,
        theme = theme,
        showLabels = false,
        minButtons = 0,
        pickerOptions = { WidgetCommand.miniPickerOptionsFor(target, QuickAccessPrefs.controllableDevices(prefs)) },
        onMutated = {
            dpadCustomized = true
            renderLivePreview(theme)
        },
    )
    card.addView(bottomBar)
    outer.addView(card)

    // 1-tap Reset to default layout button
    val resetRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(dp(4), dp(8), dp(4), 0)
    }
    resetRow.addView(TextView(this).apply {
        text = getString(R.string.widget_reset_default_layout)
        textSize = 12.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accent)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            dpadCustomized = false
            dpadSlots.clear()
            dpadSlots.addAll(WidgetCommand.defaultDpadSlotsFor(target))
            dpadBottomButtons.clear()
            dpadBottomButtons.addAll(WidgetCommand.defaultDpadBottomFor(target, dpadSlots))
            renderLivePreview(theme)
        }
    })
    outer.addView(resetRow)
    return outer
}

private fun WidgetConfigActivity.buildDpadPreviewCell(
    cmd: WidgetCommand,
    caps: DeviceCapabilities?,
    preferredPad: QuickAccessPrefs.PadStartMode,
    d: Float,
): LinearLayout {
    fun dp(v: Int) = (v * d).toInt()
    val isOk = cmd == WidgetCommand.OK
    val isArrow = cmd == WidgetCommand.UP || cmd == WidgetCommand.DOWN ||
        cmd == WidgetCommand.LEFT || cmd == WidgetCommand.RIGHT
    val isOpenPad = cmd == WidgetCommand.OPEN_PAD
    val iconRes = if (isOpenPad) QuickAccessPrefs.padModeIcon(preferredPad) else cmd.iconFor(caps)
    val shortLbl = if (isOpenPad) {
        QuickAccessPrefs.padModeShortLabel(this, preferredPad, caps)
    } else {
        cmd.shortLabelFor(this, caps)
    }

    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = widgetBtnBg(d)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        if (isOk) {
            addView(TextView(this@buildDpadPreviewCell).apply {
                text = getString(R.string.common_ok)
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(widgetFgColor())
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            })
        } else {
            addView(ImageView(this@buildDpadPreviewCell).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(widgetFgColor())
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    dp(if (isArrow) 23 else 19),
                    dp(if (isArrow) 23 else 19),
                )
            })
            if (!isArrow) {
                addView(TextView(this@buildDpadPreviewCell).apply {
                    text = shortLbl
                    textSize = 9.5f
                    setTextColor(widgetSubColor())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    setPadding(0, dp(2), 0, 0)
                })
            }
        }
    }
}

/**
 * Attaches unified tap-to-edit + drag-to-swap gestures on [gridWrap] for all 9 cells of the
 * live D-Pad preview.
 *
 * Touch handling lives on the parent [gridWrap] and uses [View.setTranslationZ] (never
 * `bringToFront()` inside a `LinearLayout`), guaranteeing 1:1 finger tracking with zero
 * layout jumping or premature touch cancellation.
 */
@SuppressLint("ClickableViewAccessibility")
private fun WidgetConfigActivity.attachDpadGridSwapGestures(
    gridWrap: LinearLayout,
    slotViews: Array<View?>,
    accent: Int,
    theme: ThemeConfig,
) {
    val d = resources.displayMetrics.density
    val loc = IntArray(2)
    val slotRects = Array(slotViews.size) { android.graphics.Rect() }

    var fromIdx = -1
    var draggedCell: View? = null
    var draggedRow: View? = null
    var downRawX = 0f
    var downRawY = 0f
    var dragging = false
    var hoveredIdx = -1

    fun snapshotRects() {
        for (i in slotViews.indices) {
            val v = slotViews[i] ?: continue
            v.getLocationOnScreen(loc)
            slotRects[i].set(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        }
    }

    fun findCellUnder(rawX: Float, rawY: Float): Int {
        val ix = rawX.toInt()
        val iy = rawY.toInt()
        for (i in slotRects.indices) {
            if (slotViews[i] != null && slotRects[i].contains(ix, iy)) return i
        }
        return -1
    }

    fun clearHover() {
        if (hoveredIdx in slotViews.indices && hoveredIdx != fromIdx) {
            slotViews[hoveredIdx]?.background = widgetBtnBg(d)
        }
        hoveredIdx = -1
    }

    gridWrap.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                snapshotRects()
                fromIdx = findCellUnder(ev.rawX, ev.rawY)
                draggedCell = if (fromIdx in slotViews.indices) slotViews[fromIdx] else null
                draggedRow = draggedCell?.parent as? View
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
                hoveredIdx = -1
                if (draggedCell != null) {
                    // Claim the gesture immediately so ScrollView never intercepts vertical grid swaps
                    rootScroll.requestDisallowInterceptTouchEvent(true)
                    true
                } else {
                    false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val v = draggedCell ?: return@setOnTouchListener false
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragging = true
                    rootScroll.requestDisallowInterceptTouchEvent(true)
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    draggedRow?.translationZ = 16f * d
                    v.translationZ = 16f * d
                    v.background = widgetBtnBg(d, strokeColor = accent)
                    v.animate().scaleX(1.07f).scaleY(1.07f).alpha(0.92f).setDuration(80).start()
                }
                if (dragging) {
                    v.translationX = dx
                    v.translationY = dy
                    val over = findCellUnder(ev.rawX, ev.rawY)
                    if (over != hoveredIdx) {
                        clearHover()
                        if (over in slotViews.indices && over != fromIdx) {
                            hoveredIdx = over
                            slotViews[over]?.background = widgetBtnBg(d, strokeColor = accent, dashed = true)
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                rootScroll.requestDisallowInterceptTouchEvent(false)
                val v = draggedCell
                val rowView = draggedRow
                val startSlot = fromIdx
                val dropTarget = if (ev.actionMasked == MotionEvent.ACTION_UP) hoveredIdx else -1
                val wasDragging = dragging
                clearHover()
                fromIdx = -1
                draggedCell = null
                draggedRow = null
                dragging = false

                if (v == null || startSlot !in dpadSlots.indices) return@setOnTouchListener false

                if (wasDragging) {
                    if (dropTarget in dpadSlots.indices && dropTarget != startSlot) {
                        v.translationZ = 0f
                        rowView?.translationZ = 0f
                        val tmp = dpadSlots[startSlot]
                        dpadSlots[startSlot] = dpadSlots[dropTarget]
                        dpadSlots[dropTarget] = tmp
                        dpadCustomized = true
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        renderLivePreview(theme)
                    } else {
                        v.animate()
                            .translationX(0f)
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(140)
                            .setInterpolator(slideInterpolator)
                            .withEndAction {
                                v.translationZ = 0f
                                rowView?.translationZ = 0f
                                v.background = widgetBtnBg(d)
                            }.start()
                    }
                } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    openDpadSlotPicker(startSlot, theme)
                }
                true
            }
            else -> false
        }
    }
}

/**
 * Reusable horizontal live-preview bar (used by both **Remote Bar** and **D-Pad Bottom Bar**):
 * - **Tap** any button tile → replace or remove it.
 * - **Drag horizontally** (past [touchSlop]) → tracks finger 1:1 while smoothly sliding
 *   sibling tiles into their shifted slots, committing the new order on release without ever
 *   detaching views mid-gesture.
 * - When fewer than [WidgetCommand.MAX_MINI_BUTTONS] buttons exist, appends a dashed `+` tile.
 */
@SuppressLint("ClickableViewAccessibility")
private fun WidgetConfigActivity.buildDraggableHorizontalBar(
    buttons: MutableList<WidgetCommand>,
    target: TvStore.Tv?,
    caps: DeviceCapabilities?,
    theme: ThemeConfig,
    showLabels: Boolean,
    minButtons: Int,
    pickerOptions: () -> List<WidgetCommand>,
    onMutated: () -> Unit,
): LinearLayout {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)

    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(if (showLabels) 56 else 44),
        )
    }

    val itemViews = ArrayList<View>(buttons.size)
    buttons.forEachIndexed { idx, cmd ->
        val isOpenPad = cmd == WidgetCommand.OPEN_PAD && target != null
        val iconRes = if (isOpenPad) QuickAccessPrefs.padModeIcon(preferredPad) else cmd.iconFor(caps)
        val shortLbl = if (isOpenPad) {
            QuickAccessPrefs.padModeShortLabel(this, preferredPad, caps)
        } else {
            cmd.shortLabelFor(this, caps)
        }

        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = widgetBtnBg(d)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            }
            addView(ImageView(this@buildDraggableHorizontalBar).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(widgetFgColor())
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(if (showLabels) 20 else 18), dp(if (showLabels) 20 else 18))
            })
            if (showLabels) {
                addView(TextView(this@buildDraggableHorizontalBar).apply {
                    text = shortLbl
                    textSize = 10f
                    setTextColor(widgetSubColor())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    setPadding(0, dp(3), 0, 0)
                })
            }
        }
        itemViews.add(tile)
        row.addView(tile)
    }

    // Dashed "+" slot when fewer than 5 buttons exist
    var addTileView: View? = null
    if (buttons.size < WidgetCommand.MAX_MINI_BUTTONS) {
        val surfaceColor = widgetSurfaceColor()
        val addTint = if (kotlin.math.abs(ColorUtil.luminance(accent) - ColorUtil.luminance(surfaceColor)) >= 0.25f) {
            accent
        } else {
            widgetFgColor()
        }
        val addTile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = widgetBtnBg(d, strokeColor = ColorUtil.withAlpha(addTint, 0xCC), dashed = true)
            layoutParams = LinearLayout.LayoutParams(
                if (buttons.isEmpty()) LinearLayout.LayoutParams.MATCH_PARENT else dp(44),
                LinearLayout.LayoutParams.MATCH_PARENT,
            ).apply {
                if (buttons.isNotEmpty()) marginStart = dp(6)
            }
            addView(TextView(this@buildDraggableHorizontalBar).apply {
                text = if (buttons.isEmpty()) getString(R.string.widget_add_button_chip) else "+"
                textSize = if (buttons.isEmpty()) 13f else 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(addTint)
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            })
        }
        addTileView = addTile
        row.addView(addTile)
    }

    // Single parent-level touch handler: zero removeAllViews() mid-gesture, zero premature cancel!
    val loc = IntArray(2)
    var slotLefts = FloatArray(0)
    var slotCenters = FloatArray(0)
    var slotWidth = 0f
    var hitPlus = false
    var startIdx = -1
    var targetIdx = -1
    var downRawX = 0f
    var downRawY = 0f
    var dragging = false

    fun snapshotBarGeometry() {
        slotLefts = FloatArray(itemViews.size)
        slotCenters = FloatArray(itemViews.size)
        itemViews.forEachIndexed { i, v ->
            v.getLocationOnScreen(loc)
            slotLefts[i] = loc[0].toFloat()
            slotCenters[i] = loc[0] + v.width / 2f
            if (i == 0) slotWidth = v.width.toFloat()
        }
    }

    fun updateSiblingSlides(from: Int, to: Int) {
        val pitch = if (itemViews.size >= 2) slotLefts[1] - slotLefts[0] else slotWidth + dp(6)
        itemViews.forEachIndexed { i, v ->
            if (i == from) return@forEachIndexed
            val shiftSlots = when {
                from < to && i in (from + 1)..to -> -1
                from > to && i in to until from -> 1
                else -> 0
            }
            v.animate()
                .translationX(shiftSlots * pitch)
                .setDuration(140)
                .setInterpolator(slideInterpolator)
                .start()
        }
    }

    row.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                snapshotBarGeometry()
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
                hitPlus = false
                startIdx = -1
                targetIdx = -1

                // Check "+" tile first
                val plus = addTileView
                if (plus != null) {
                    plus.getLocationOnScreen(loc)
                    if (ev.rawX >= loc[0] && ev.rawX <= loc[0] + plus.width &&
                        ev.rawY >= loc[1] && ev.rawY <= loc[1] + plus.height
                    ) {
                        hitPlus = true
                        return@setOnTouchListener true
                    }
                }

                // Hit-test button tiles
                for (i in itemViews.indices) {
                    val v = itemViews[i]
                    v.getLocationOnScreen(loc)
                    if (ev.rawX >= loc[0] && ev.rawX <= loc[0] + v.width &&
                        ev.rawY >= loc[1] && ev.rawY <= loc[1] + v.height
                    ) {
                        startIdx = i
                        targetIdx = i
                        break
                    }
                }
                if (startIdx >= 0) {
                    if (itemViews.size > 1) {
                        // Claim gesture immediately so slight vertical thumb drift doesn't cancel the drag
                        rootScroll.requestDisallowInterceptTouchEvent(true)
                    }
                    true
                } else {
                    false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (hitPlus || startIdx !in itemViews.indices) return@setOnTouchListener hitPlus
                val v = itemViews[startIdx]
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!dragging && abs(dx) > touchSlop && abs(dx) >= abs(dy) * 0.6f && itemViews.size > 1) {
                    dragging = true
                    rootScroll.requestDisallowInterceptTouchEvent(true)
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    v.translationZ = 14f * d
                    v.background = widgetBtnBg(d, strokeColor = accent)
                    v.animate().scaleX(1.06f).scaleY(1.06f).alpha(0.92f).setDuration(80).start()
                }
                if (dragging) {
                    // Clamp horizontal drag cleanly within the bar bounds
                    val minTx = slotLefts.first() - slotLefts[startIdx]
                    val maxTx = slotLefts.last() - slotLefts[startIdx]
                    val clampedDx = dx.coerceIn(minTx - dp(8), maxTx + dp(8))
                    v.translationX = clampedDx

                    // Pick closest original slot center to dragged button's live center
                    val draggedCenter = slotCenters[startIdx] + clampedDx
                    var closest = targetIdx
                    var bestDist = Float.MAX_VALUE
                    for (i in slotCenters.indices) {
                        val dist = abs(draggedCenter - slotCenters[i])
                        if (dist < bestDist) {
                            bestDist = dist
                            closest = i
                        }
                    }
                    if (closest != targetIdx) {
                        targetIdx = closest
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        updateSiblingSlides(startIdx, targetIdx)
                    }
                }
                true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                rootScroll.requestDisallowInterceptTouchEvent(false)
                if (hitPlus) {
                    hitPlus = false
                    if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        row.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        openBarAddButtonPicker(
                            buttons = buttons,
                            caps = caps,
                            target = target,
                            options = pickerOptions(),
                            onMutated = onMutated,
                        )
                    }
                    return@setOnTouchListener true
                }

                val from = startIdx
                val to = if (ev.actionMasked == MotionEvent.ACTION_UP) targetIdx else from
                val wasDragging = dragging
                startIdx = -1
                targetIdx = -1
                dragging = false

                if (from !in itemViews.indices) return@setOnTouchListener false
                val v = itemViews[from]

                if (wasDragging) {
                    val finalTx = if (to in slotLefts.indices) slotLefts[to] - slotLefts[from] else 0f
                    if (to != from && to in buttons.indices) {
                        val moved = buttons.removeAt(from)
                        buttons.add(to, moved)
                        v.animate()
                            .translationX(finalTx)
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(120)
                            .setInterpolator(slideInterpolator)
                            .withEndAction { onMutated() }
                            .start()
                    } else {
                        // Cancelled or dropped back onto original slot
                        itemViews.forEach { child ->
                            child.animate().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f)
                                .setDuration(130).setInterpolator(slideInterpolator).start()
                        }
                        v.postDelayed({
                            v.translationZ = 0f
                            v.background = widgetBtnBg(d)
                        }, 135)
                    }
                } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    openBarSlotEditor(
                        slotIndex = from,
                        buttons = buttons,
                        minButtons = minButtons,
                        caps = caps,
                        target = target,
                        options = pickerOptions(),
                        onMutated = onMutated,
                    )
                }
                true
            }
            else -> false
        }
    }

    return row
}

