package com.nic.lgpower.ui.pc

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.localizedLabel
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import com.nic.lgpower.ui.views.showPickerSheet
import kotlin.math.hypot

/**
 * Shared live WYSIWYG drag-and-drop shortcuts engine for PC keyboard shortcuts and PC Apps & Games.
 *
 * Interaction model:
 * - **Drag anywhere on a shortcut or PC app chip** (past touch slop, or immediately on `≡`) to
 *   rearrange smoothly with FLIP animation — zero long-press delay, zero extra rows created.
 * - **Long-press (hold still)** on a chip to edit or delete it — plain taps never misfire!
 * - **Drag `≡` on any secondary category header** (including `PC APPS & GAMES`) to reorder
 *   categories without accidental drags while scrolling.
 * - Smart Lights-style dashed accent drop-target borders on eligible category cards while dragging.
 */
object PcShortcutsVisualEditor {

    private const val DRAG_MIME_SHORTCUT = "pc_shortcut_id"
    private const val DRAG_MIME_APP = "pc_app_id"
    private const val DRAG_MIME_CATEGORY = "pc_category_key"

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private fun confirmHaptic(view: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        view.performHapticFeedback(code)
    }

    internal data class ItemDragPayload(
        val itemId: String,
        val sourceCategoryKey: String,
        val isPcApp: Boolean,
        val sourceView: View,
    )

    internal data class CategoryDragPayload(
        val categoryKey: String,
        val sourceCard: View,
    )

    private class ScaledDragShadow(private val view: View) : View.DragShadowBuilder(view) {
        private val scale = 1.06f
        override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
            val w = (view.width * scale).toInt().coerceAtLeast(1)
            val h = (view.height * scale).toInt().coerceAtLeast(1)
            outShadowSize.set(w, h)
            outShadowTouchPoint.set(w / 2, h / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            canvas.save()
            canvas.scale(scale, scale)
            view.draw(canvas)
            canvas.restore()
        }
    }

    private fun chipColorFor(item: PcShortcutStore.Shortcut, theme: ThemeConfig): Int {
        val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
        return when {
            sys == PcShortcutStore.SystemAction.SHUTDOWN || sys == PcShortcutStore.SystemAction.REBOOT ->
                ColorUtil.dangerText(theme.circleBtnBg)
            sys == PcShortcutStore.SystemAction.WAKE_ON_LAN ->
                ColorUtil.successText(theme.circleBtnBg)
            else -> theme.primaryText
        }
    }

    private fun startItemDrag(view: View, itemId: String, categoryKey: String, isPcApp: Boolean) {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        view.parent?.requestDisallowInterceptTouchEvent(true)
        val mime = if (isPcApp) DRAG_MIME_APP else DRAG_MIME_SHORTCUT
        val clip = ClipData.newPlainText(mime, itemId)
        val payload = ItemDragPayload(itemId, categoryKey, isPcApp, view)
        view.startDragAndDrop(clip, ScaledDragShadow(view), payload, 0)
    }

    private fun startCategoryDrag(card: View, categoryKey: String) {
        card.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        card.parent?.requestDisallowInterceptTouchEvent(true)
        val clip = ClipData.newPlainText(DRAG_MIME_CATEGORY, categoryKey)
        val payload = CategoryDragPayload(categoryKey, card)
        card.startDragAndDrop(clip, ScaledDragShadow(card), payload, 0)
    }

    /**
     * Smooth FLIP reorder of [movingChild] to [targetChildIndex] inside [container] without using
     * `LayoutTransition.DISAPPEARING`, so [WrapLayout] never measures a ghost copy or spills onto
     * an extra row mid-drag.
     *
     * Always posts the `removeViewAt`/`addView` onto the next frame so it NEVER mutates a
     * `ViewGroup`'s `mChildrenInterestedInDrag` `HashSet` synchronously inside
     * `ViewGroup.dispatchDragEvent` (which throws `ConcurrentModificationException`).
     */
    private fun animateChildMove(
        container: ViewGroup,
        movingChild: View,
        targetChildIndex: Int,
        stillValid: () -> Boolean = { true },
    ) {
        container.post {
            if (!stillValid() || !container.isAttachedToWindow || movingChild.parent !== container) return@post
            val curIdx = container.indexOfChild(movingChild)
            val clamped = targetChildIndex.coerceIn(0, (container.childCount - 1).coerceAtLeast(0))
            if (curIdx < 0 || curIdx == clamped) return@post

            val beforePos = HashMap<View, Pair<Int, Int>>(container.childCount)
            for (i in 0 until container.childCount) {
                val c = container.getChildAt(i)
                beforePos[c] = c.left to c.top
            }

            container.removeViewAt(curIdx)
            container.addView(movingChild, clamped)

            container.doOnPreDraw {
                for (i in 0 until container.childCount) {
                    val c = container.getChildAt(i)
                    if (c === movingChild) continue
                    val old = beforePos[c] ?: continue
                    val dx = (old.first - c.left).toFloat()
                    val dy = (old.second - c.top).toFloat()
                    if (dx != 0f || dy != 0f) {
                        c.animate().cancel()
                        c.translationX += dx
                        c.translationY += dy
                        c.animate()
                            .translationX(0f)
                            .translationY(0f)
                            .setDuration(140L)
                            .start()
                    }
                }
            }
        }
    }

    /**
     * Computes the `0..chips.size` drop slot among [chips] in a multi-row [WrapLayout] for
     * cross-category drops at `(x, y)`.
     */
    internal fun computeDropIndex(chips: List<View>, x: Float, y: Float): Int {
        if (chips.isEmpty()) return 0
        val rows = mutableListOf<MutableList<Pair<Int, View>>>()
        chips.forEachIndexed { idx, v ->
            val cy = (v.top + v.bottom) * 0.5f
            val row = rows.firstOrNull { r ->
                val ref = r.first().second
                cy >= ref.top - 10f && cy <= ref.bottom + 10f
            }
            if (row != null) row.add(idx to v) else rows.add(mutableListOf(idx to v))
        }
        val targetRow = rows.minByOrNull { row ->
            val top = row.minOf { it.second.top }.toFloat()
            val bottom = row.maxOf { it.second.bottom }.toFloat()
            when {
                y < top -> top - y
                y > bottom -> y - bottom
                else -> 0f
            }
        } ?: return chips.size

        for ((origIdx, v) in targetRow) {
            val midX = (v.left + v.right) * 0.5f
            if (x < midX) return origIdx
        }
        return targetRow.last().first + 1
    }

    /**
     * Attaches drag-anywhere + long-press-to-edit touch behavior to an Organize Mode chip:
     * - Touching [handle] starts drag immediately on `ACTION_DOWN`.
     * - Dragging anywhere on [chip] past touch slop starts drag immediately (zero long-press wait).
     * - Holding still on [chip] triggers [onLongPressEdit] (plain taps never misfire!).
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun bindOrganizeChipTouch(
        activity: Activity,
        chip: View,
        handle: View,
        itemId: String,
        categoryKey: String,
        isPcApp: Boolean,
        onLongPressEdit: () -> Unit,
    ) {
        val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

        handle.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                startItemDrag(chip, itemId, categoryKey, isPcApp)
                true
            } else false
        }

        var downX = 0f
        var downY = 0f
        var dragStarted = false
        var longPressTriggered = false
        val longPressRunnable = Runnable {
            if (!dragStarted && chip.isAttachedToWindow && !activity.isFinishing && !activity.isDestroyed) {
                longPressTriggered = true
                chip.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPressEdit()
            }
        }

        chip.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                mainHandler.removeCallbacks(longPressRunnable)
            }
        })

        chip.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    dragStarted = false
                    longPressTriggered = false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, longPressTimeout)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragStarted && !longPressTriggered &&
                        hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > touchSlop * 0.75
                    ) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        dragStarted = true
                        startItemDrag(v, itemId, categoryKey, isPcApp)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    dragStarted = false
                    longPressTriggered = false
                    true
                }
                else -> false
            }
        }
    }

    /**
     * Builds an Organize Mode keyboard shortcut chip:
     * - Drag anywhere on the chip (or `≡`) to rearrange immediately.
     * - Long-press (hold still) to edit or delete — tapping never misfires.
     */
    fun buildOrganizeChip(
        activity: Activity,
        item: PcShortcutStore.Shortcut,
        categoryKey: String,
        size: PcShortcutStore.ButtonSize,
        theme: ThemeConfig,
        accentColor: Int,
        onLongPressEdit: () -> Unit,
    ): View {
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val textColor = chipColorFor(item, theme)

        val chip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp((size.padHDp - 4).coerceAtLeast(6)), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.circleBtnBg)
                setStroke(dp(1), ColorUtil.withAlpha(accentColor, 0x66))
            }
            tag = item.id
            isClickable = true
            isFocusable = true
        }

        val handle = TextView(activity).apply {
            text = "≡"
            textSize = (size.textSp + 1.5f).coerceAtLeast(13f)
            gravity = Gravity.CENTER
            setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xBB))
            setPadding(dp(2), 0, dp(6), 0)
            contentDescription = context.getString(R.string.pc_editor_drag_item_desc_fmt, item.label)
        }
        chip.addView(handle)

        val labelTv = TextView(activity).apply {
            textSize = size.textSp
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(textColor)
            applyPcShortcutMediaIcon(
                spec = item.spec,
                rawLabel = item.label,
                iconSizePx = dp((size.textSp + 3f).toInt()),
                tintColor = textColor,
            )
        }
        chip.addView(labelTv)

        bindOrganizeChipTouch(
            activity = activity,
            chip = chip,
            handle = handle,
            itemId = item.id,
            categoryKey = categoryKey,
            isPcApp = false,
            onLongPressEdit = onLongPressEdit,
        )
        return chip
    }

    /**
     * Builds an Organize Mode PC App / Steam Game chip (matching keyboard shortcut chips with its
     * cached PC icon + `≡` handle, drag-anywhere reorder, and long-press to remove/manage).
     */
    fun buildOrganizePcAppChip(
        activity: Activity,
        app: DeviceApp,
        wifiPc: WifiPcClient,
        size: PcShortcutStore.ButtonSize,
        theme: ThemeConfig,
        accentColor: Int,
        onLongPressEdit: () -> Unit,
    ): View {
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val chipIconPx = dp(when (size) {
            PcShortcutStore.ButtonSize.SMALL -> 16
            PcShortcutStore.ButtonSize.MEDIUM -> 18
            PcShortcutStore.ButtonSize.LARGE -> 20
        })

        val chip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp((size.padHDp - 4).coerceAtLeast(6)), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.circleBtnBg)
                setStroke(dp(1), ColorUtil.withAlpha(accentColor, 0x66))
            }
            tag = app.id
            isClickable = true
            isFocusable = true
        }

        val handle = TextView(activity).apply {
            text = "≡"
            textSize = (size.textSp + 1.5f).coerceAtLeast(13f)
            gravity = Gravity.CENTER
            setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xBB))
            setPadding(dp(2), 0, dp(6), 0)
            contentDescription = context.getString(R.string.pc_editor_drag_item_desc_fmt, app.title)
        }
        chip.addView(handle)

        val cached = wifiPc.loadCachedAppIconMemoryOnly(app.id)
        if (cached != null) {
            chip.addView(ImageView(activity).apply {
                setImageBitmap(cached)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(chipIconPx, chipIconPx).also { it.marginEnd = dp(6) }
            })
        }

        chip.addView(TextView(activity).apply {
            text = app.title
            textSize = size.textSp
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })

        bindOrganizeChipTouch(
            activity = activity,
            chip = chip,
            handle = handle,
            itemId = app.id,
            categoryKey = PcShortcutStore.PC_APPS_CATEGORY_KEY,
            isPcApp = true,
            onLongPressEdit = onLongPressEdit,
        )
        return chip
    }

    /**
     * Attaches smooth live FLIP drag-and-drop to a [WrapLayout] (and its enclosing [dropContainer]):
     * - **Same category:** the dragged chip stays in place as a faint ghost (`alpha = 0.22f`) and
     *   swaps dynamically in place via FLIP animation as you glide across sibling chips — keeping
     *   the exact same row count with zero extra width.
     * - **Cross category (keyboard shortcuts only):** every eligible keyboard category card lights
     *   up with Smart Lights' dashed border on drag start and glows solid on hover.
     */
    internal fun attachLiveWrapDrag(
        dropContainer: View,
        wrap: WrapLayout,
        categoryKey: String,
        acceptsPcApps: Boolean = false,
        scroll: ScrollView? = null,
        onDragVisualState: ((active: Boolean, hovered: Boolean) -> Unit)? = null,
        onCategoryDragOver: ((CategoryDragPayload, View, DragEvent) -> Boolean)? = null,
        onDropAtIndex: (draggedId: String, insertIndex: Int) -> Unit,
    ) {
        // Disable LayoutTransition so WrapLayout never measures ghost disappearing views
        wrap.layoutTransition = null

        var lastSwapMs = 0L
        var dimmedSourceView: View? = null
        var dragActive = false
        var dropCommitted = false

        fun draggableChips(): List<View> =
            (0 until wrap.childCount)
                .map { wrap.getChildAt(it) }
                .filter { v ->
                    v.tag is String &&
                        v.tag != "wrap_ctrl" &&
                        v.tag != "empty_hint" &&
                        v.visibility == View.VISIBLE
                }

        fun toWrapCoords(container: View, x: Float, y: Float): Pair<Float, Float> {
            if (container === wrap) return x to y
            val cLoc = IntArray(2)
            val wLoc = IntArray(2)
            container.getLocationOnScreen(cLoc)
            wrap.getLocationOnScreen(wLoc)
            return (x + cLoc[0] - wLoc[0]) to (y + cLoc[1] - wLoc[1])
        }

        fun maybeLiveSwapWithinCategory(payload: ItemDragPayload, wx: Float, wy: Float) {
            if (!dragActive) return
            val src = payload.sourceView
            if (src.parent !== wrap) return
            val chips = draggableChips()
            val curSlot = chips.indexOf(src)
            if (curSlot < 0) return

            val now = SystemClock.uptimeMillis()
            if (now - lastSwapMs < 130L) return

            val vPad = (wrap.vGapPx * 0.5f)
            val hPad = (wrap.hGapPx * 0.5f)
            val hoveredSlot = chips.indexOfFirst { c ->
                c !== src &&
                    wx >= c.left - hPad && wx <= c.right + hPad &&
                    wy >= c.top - vPad && wy <= c.bottom + vPad
            }
            if (hoveredSlot < 0 || hoveredSlot == curSlot) return

            val targetView = chips[hoveredSlot]
            val threshold = targetView.width * 0.30f
            val crossed = if (hoveredSlot > curSlot) {
                wx >= targetView.left + threshold
            } else {
                wx <= targetView.right - threshold
            }
            if (!crossed) return

            val targetChildIdx = wrap.indexOfChild(targetView)
            if (targetChildIdx < 0) return
            lastSwapMs = now
            animateChildMove(wrap, src, targetChildIdx) { dragActive }
            wrap.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }

        dropContainer.setOnDragListener { v, event ->
            val catPayload = event.localState as? CategoryDragPayload
            if (catPayload != null) {
                return@setOnDragListener onCategoryDragOver?.invoke(catPayload, v, event) ?: false
            }
            val payload = event.localState as? ItemDragPayload ?: return@setOnDragListener false
            // PC apps only reorder inside PC Apps & Games; keyboard shortcuts only drop in keyboard categories
            if (payload.isPcApp != acceptsPcApps) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> {
                    dragActive = true
                    dropCommitted = false
                    onDragVisualState?.invoke(true, false)
                    if (payload.sourceCategoryKey == categoryKey && payload.sourceView.parent === wrap) {
                        dimmedSourceView = payload.sourceView
                        payload.sourceView.alpha = 0.22f
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENTERED -> {
                    onDragVisualState?.invoke(true, true)
                    true
                }
                DragEvent.ACTION_DRAG_LOCATION -> {
                    scroll?.let { autoScrollOnDrag(it, v, event.y) }
                    if (payload.sourceCategoryKey == categoryKey) {
                        val (wx, wy) = toWrapCoords(v, event.x, event.y)
                        maybeLiveSwapWithinCategory(payload, wx, wy)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    onDragVisualState?.invoke(true, false)
                    true
                }
                DragEvent.ACTION_DROP -> {
                    dragActive = false
                    dropCommitted = true
                    onDragVisualState?.invoke(false, false)
                    val sameCategory = payload.sourceCategoryKey == categoryKey && payload.sourceView.parent === wrap
                    val dropCoords = if (!sameCategory) toWrapCoords(v, event.x, event.y) else null
                    dimmedSourceView?.alpha = 1f
                    dimmedSourceView = null
                    confirmHaptic(v)
                    // Defer DOM rebuild until AFTER ViewGroup.dispatchDragEvent finishes iterating
                    // mChildrenInterestedInDrag (prevents ConcurrentModificationException).
                    val itemId = payload.itemId
                    val srcView = payload.sourceView
                    dropContainer.post {
                        val chips = draggableChips()
                        val dropSlot = if (sameCategory && srcView.parent === wrap) {
                            chips.indexOf(srcView).coerceAtLeast(0)
                        } else if (dropCoords != null) {
                            computeDropIndex(chips, dropCoords.first, dropCoords.second)
                        } else {
                            chips.size
                        }
                        onDropAtIndex(itemId, dropSlot)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    dragActive = false
                    onDragVisualState?.invoke(false, false)
                    // If the user dragged past siblings and released outside a drop target,
                    // commit the live-swapped in-category order AFTER dispatchDragEvent finishes.
                    if (!event.result && !dropCommitted && payload.sourceCategoryKey == categoryKey && payload.sourceView.parent === wrap) {
                        dropCommitted = true
                        val itemId = payload.itemId
                        val srcView = payload.sourceView
                        dropContainer.post {
                            if (srcView.parent !== wrap) return@post
                            val chips = draggableChips()
                            val slot = chips.indexOf(srcView)
                            if (slot >= 0) {
                                onDropAtIndex(itemId, slot)
                            }
                        }
                    }
                    dimmedSourceView?.alpha = 1f
                    dimmedSourceView = null
                    true
                }
                else -> true
            }
        }
    }

    /**
     * Smoothly auto-scrolls [scroll] when dragging near its top or bottom edge so users can drag
     * shortcuts or categories across the full sheet effortlessly.
     */
    fun autoScrollOnDrag(scroll: ScrollView, targetView: View, localY: Float) {
        val scrollLoc = IntArray(2)
        val viewLoc = IntArray(2)
        scroll.getLocationOnScreen(scrollLoc)
        targetView.getLocationOnScreen(viewLoc)
        val yInScroll = (viewLoc[1] - scrollLoc[1]) + localY
        val edgeZone = (56 * scroll.resources.displayMetrics.density)
        val step = (18 * scroll.resources.displayMetrics.density).toInt()
        when {
            yInScroll < edgeZone -> scroll.scrollBy(0, -step)
            yInScroll > scroll.height - edgeZone -> scroll.scrollBy(0, step)
        }
    }

    /**
     * Renders live Organize Mode category cards (`TOP BAR`, `PC APPS & GAMES` on Wi-Fi PCs, plus
     * all secondary/custom categories) inside [container] in the user's exact category order.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun renderEditableCategoryCards(
        activity: Activity,
        prefs: SharedPreferences,
        container: LinearLayout,
        scroll: ScrollView,
        theme: ThemeConfig,
        accentColor: Int,
        wifiPc: WifiPcClient? = null,
        onMutated: () -> Unit,
    ) {
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val chipSize = PcShortcutStore.getButtonSize(prefs)
        val topBarKey = PcShortcutStore.Category.CUSTOM.key
        val includePcApps = wifiPc != null
        val allCats = PcShortcutStore.allCategories(prefs, includePcApps = includePcApps)
        val topBarCat = allCats.firstOrNull { it.key == topBarKey }
            ?: PcShortcutStore.CategoryInfo(topBarKey, "Top Bar", isBuiltIn = true)
        val secondaryCats = allCats.filter { it.key != topBarKey }
        val orderedCards = listOf(topBarCat) + secondaryCats

        var lastCatSwapMs = 0L
        var catDragActive = false

        fun currentCategoryOrderFromDom(): List<String> =
            (0 until container.childCount)
                .mapNotNull { container.getChildAt(it).tag as? String }
                .filter { it.startsWith("cat:") }
                .map { it.removePrefix("cat:") }

        orderedCards.forEachIndexed { cardIdx, cat ->
            val isTopBar = cat.key == topBarKey
            val isPcApps = cat.key == PcShortcutStore.PC_APPS_CATEGORY_KEY
            val visible = PcShortcutStore.isCategoryVisible(prefs, cat.key)

            fun cardRestBg() = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(theme.surfaceBg)
                if (isTopBar) setStroke(dp(1), ColorUtil.withAlpha(accentColor, 0x55))
            }

            fun cardDragReadyBg() = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(theme.surfaceBg)
                setStroke(dp(2).coerceAtLeast(2), ColorUtil.withAlpha(accentColor, 0xAA), dp(6).toFloat(), dp(4).toFloat())
            }

            fun cardHoverBg() = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(ColorUtil.withAlpha(accentColor, 0x20))
                setStroke(dp(2), accentColor)
            }

            val card = LinearLayout(activity).apply {
                tag = "cat:${cat.key}"
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(14))
                background = cardRestBg()
                alpha = if (visible) 1f else 0.62f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also {
                    if (cardIdx > 0 || container.childCount > 0) it.topMargin = dp(10)
                }
            }

            // Card Header: [≡ handle on secondary categories] | Title | Eye | +
            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { it.bottomMargin = dp(10) }
            }

            if (!isTopBar && secondaryCats.size > 1) {
                val catHandle = TextView(activity).apply {
                    text = "≡"
                    textSize = 19f
                    gravity = Gravity.CENTER
                    setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xBB))
                    contentDescription = context.getString(
                        R.string.pc_editor_drag_cat_desc_fmt,
                        cat.localizedLabel(context),
                    )
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(30)).also { it.marginEnd = dp(6) }
                    setOnTouchListener { _, ev ->
                        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                            startCategoryDrag(card, cat.key)
                            true
                        } else false
                    }
                }
                header.addView(catHandle)
            }

            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val catLabel = cat.localizedLabel(activity)
            val titleText = buildString {
                append(catLabel.uppercase())
                if (!cat.isBuiltIn) append("  ✎")
            }
            val headerColor = if (isTopBar) accentColor else theme.sectionLabel
            titleCol.addView(TextView(activity).apply {
                text = titleText
                textSize = 12f
                letterSpacing = 0.06f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(headerColor)
                applyPcCategoryHeaderIcon(cat.key, headerColor)
            })
            val subText = when {
                isTopBar && visible -> activity.getString(R.string.pc_editor_shown_above_trackpad)
                isTopBar -> activity.getString(R.string.pc_editor_hidden_top_bar)
                isPcApps && !visible -> activity.getString(R.string.pc_editor_hidden_more)
                isPcApps -> activity.getString(R.string.pc_editor_windows_steam_sub)
                !visible -> activity.getString(R.string.pc_editor_hidden_more)
                cat.key == PcShortcutStore.Category.MEDIA.key -> activity.getString(R.string.pc_editor_stays_open)
                else -> ""
            }
            if (subText.isNotEmpty()) {
                titleCol.addView(TextView(activity).apply {
                    text = subText
                    textSize = 11f
                    setTextColor(theme.secondaryText)
                    setPadding(0, dp(1), 0, 0)
                })
            }
            if (!cat.isBuiltIn) {
                titleCol.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    activity.showCustomCategoryDialog(prefs, editing = cat) { onMutated() }
                }
            }
            header.addView(titleCol)

            val eyeBtn = ImageButton(activity).apply {
                setImageResource(if (visible) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
                imageTintList = ColorStateList.valueOf(if (visible) accentColor else theme.secondaryText)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = context.getString(
                    if (visible) R.string.pc_editor_hide_cat_desc_fmt else R.string.pc_editor_show_cat_desc_fmt,
                    catLabel,
                )
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = 8f * d
                    setColor(theme.circleBtnBg)
                }
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).also { it.marginStart = dp(5) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    PcShortcutStore.setCategoryVisible(prefs, cat.key, !visible)
                    onMutated()
                }
            }
            header.addView(eyeBtn)

            val addBtn = TextView(activity).apply {
                text = "+"
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(accentColor)
                contentDescription = if (isPcApps) context.getString(R.string.pc_editor_manage_apps_desc) else context.getString(R.string.pc_editor_add_to_cat_desc_fmt, cat.label)
                background = GradientDrawable().apply {
                    cornerRadius = 8f * d
                    setColor(ColorUtil.withAlpha(accentColor, 0x1A))
                }
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).also { it.marginStart = dp(5) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (isPcApps && wifiPc != null) {
                        showPcAppPickerDialog(activity, wifiPc) { onMutated() }
                    } else {
                        activity.showPcShortcutDialog(prefs, initialCategoryKey = cat.key) { onMutated() }
                    }
                }
            }
            header.addView(addBtn)
            card.addView(header)

            // Chips grid
            val wrap = WrapLayout(activity).apply {
                hGapPx = dp(chipSize.gapDp)
                vGapPx = dp(chipSize.gapDp)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }

            if (isPcApps && wifiPc != null) {
                val pinnedApps = wifiPc.loadShortcuts()
                if (pinnedApps.isEmpty()) {
                    wrap.addView(TextView(activity).apply {
                        tag = "empty_hint"
                        text = context.getString(R.string.pc_editor_tap_plus_apps)
                        textSize = 12.5f
                        setTextColor(theme.secondaryText)
                        setPadding(dp(2), dp(6), dp(2), dp(6))
                    })
                } else {
                    pinnedApps.forEach { app ->
                        wrap.addView(
                            buildOrganizePcAppChip(
                                activity = activity,
                                app = app,
                                wifiPc = wifiPc,
                                size = chipSize,
                                theme = theme,
                                accentColor = accentColor,
                                onLongPressEdit = {
                                    activity.showPickerSheet(
                                        app.title,
                                        listOf(
                                            Triple("manage", activity.getString(R.string.pc_editor_manage_apps_menu), false),
                                            Triple("remove", activity.getString(R.string.pc_editor_remove_pinned_app), false),
                                        ),
                                    ) { choice ->
                                        when (choice) {
                                            "manage" -> showPcAppPickerDialog(activity, wifiPc) { onMutated() }
                                            "remove" -> {
                                                val updated = wifiPc.loadShortcuts().filter { it.id != app.id }
                                                wifiPc.saveShortcuts(updated)
                                                onMutated()
                                            }
                                        }
                                    }
                                },
                            )
                        )
                    }
                }
            } else {
                val items = PcShortcutStore.listForCategoryKey(prefs, cat.key)
                if (items.isEmpty()) {
                    wrap.addView(TextView(activity).apply {
                        tag = "empty_hint"
                        text = context.getString(R.string.pc_editor_drop_or_plus)
                        textSize = 12.5f
                        setTextColor(theme.secondaryText)
                        setPadding(dp(2), dp(6), dp(2), dp(6))
                    })
                } else {
                    items.forEach { item ->
                        wrap.addView(
                            buildOrganizeChip(
                                activity = activity,
                                item = item,
                                categoryKey = cat.key,
                                size = chipSize,
                                theme = theme,
                                accentColor = accentColor,
                                onLongPressEdit = {
                                    activity.showPcShortcutDialog(prefs, editing = item) { onMutated() }
                                },
                            )
                        )
                    }
                }
            }
            card.addView(wrap)

            attachLiveWrapDrag(
                dropContainer = card,
                wrap = wrap,
                categoryKey = cat.key,
                acceptsPcApps = isPcApps,
                scroll = scroll,
                onDragVisualState = { active, hovered ->
                    card.background = when {
                        hovered -> cardHoverBg()
                        active -> cardDragReadyBg()
                        else -> cardRestBg()
                    }
                },
                onCategoryDragOver = { catPayload, targetCard, event ->
                    // Top Bar stays anchored first; all secondary categories (including PC Apps) swap cleanly
                    if (isTopBar) return@attachLiveWrapDrag false
                    when (event.action) {
                        DragEvent.ACTION_DRAG_STARTED -> {
                            catDragActive = true
                            if (catPayload.categoryKey == cat.key) targetCard.alpha = 0.25f
                            true
                        }
                        DragEvent.ACTION_DRAG_LOCATION -> {
                            autoScrollOnDrag(scroll, targetCard, event.y)
                            if (catDragActive && catPayload.sourceCard !== targetCard) {
                                val now = SystemClock.uptimeMillis()
                                if (now - lastCatSwapMs >= 150L) {
                                    val targetIdx = container.indexOfChild(targetCard)
                                    val srcIdx = container.indexOfChild(catPayload.sourceCard)
                                    if (targetIdx >= 1 && srcIdx >= 1 && targetIdx != srcIdx) {
                                        lastCatSwapMs = now
                                        animateChildMove(container, catPayload.sourceCard, targetIdx) { catDragActive }
                                        targetCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            }
                            true
                        }
                        DragEvent.ACTION_DROP -> {
                            catDragActive = false
                            catPayload.sourceCard.alpha = if (PcShortcutStore.isCategoryVisible(prefs, catPayload.categoryKey)) 1f else 0.62f
                            confirmHaptic(targetCard)
                            // Defer DOM rebuild until AFTER ViewGroup.dispatchDragEvent finishes iterating
                            // mChildrenInterestedInDrag (prevents ConcurrentModificationException).
                            container.post {
                                if (activity.isFinishing || activity.isDestroyed) return@post
                                val newOrder = currentCategoryOrderFromDom()
                                if (newOrder.isNotEmpty()) {
                                    PcShortcutStore.setCategoryOrderKeys(prefs, newOrder)
                                    onMutated()
                                }
                            }
                            true
                        }
                        DragEvent.ACTION_DRAG_ENDED -> {
                            catDragActive = false
                            targetCard.alpha = if (PcShortcutStore.isCategoryVisible(prefs, cat.key)) 1f else 0.62f
                            // Persist live-swapped category order even if released over header or outside targets
                            if (!event.result && catPayload.categoryKey == cat.key) {
                                container.post {
                                    if (activity.isFinishing || activity.isDestroyed) return@post
                                    val newOrder = currentCategoryOrderFromDom()
                                    if (newOrder.isNotEmpty()) {
                                        PcShortcutStore.setCategoryOrderKeys(prefs, newOrder)
                                        onMutated()
                                    }
                                }
                            }
                            true
                        }
                        else -> true
                    }
                },
                onDropAtIndex = { draggedId, insertIndex ->
                    if (isPcApps && wifiPc != null) {
                        val current = wifiPc.loadShortcuts()
                        val updated = PcShortcutStore.moveItemByIdToIndex(current, draggedId, insertIndex) { it.id }
                        if (updated != current) wifiPc.saveShortcuts(updated)
                        onMutated()
                    } else {
                        PcShortcutStore.moveShortcutToIndex(prefs, draggedId, cat.key, insertIndex)
                        onMutated()
                    }
                },
            )

            container.addView(card)
        }

        // Footer: "+ New Category" button
        val newCatBtn = TextView(activity).apply {
            text = context.getString(R.string.pc_editor_new_category)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(accentColor)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1), ColorUtil.withAlpha(accentColor, 0x55))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(12) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                activity.showCustomCategoryDialog(prefs) { onMutated() }
            }
        }
        container.addView(newCatBtn)
    }

    /**
     * Standalone visual shortcuts organizer sheet (used by Settings › Keyboard Shortcuts) using the
     * exact same drag-anywhere chips, `≡` category handles, and PC Apps & Games support.
     */
    fun showEditorSheet(
        activity: Activity,
        prefs: SharedPreferences,
        onChanged: () -> Unit,
    ) {
        val theme = ThemeManager.getActiveTheme(activity)
        val accentColor = ThemeManager.getActiveAccentColor(activity) ?: theme.btnAccentBg
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val wifiPc = if (TvStore.activeIsWifiPc(prefs)) WifiPcClient.getInstance(activity) else null

        val sheet = activity.createDraggableBottomSheet(
            theme = theme,
            horizontalPaddingDp = 16,
            bottomPaddingDp = 18,
            defaultHeightFraction = 0.72f,
        )
        val dialog = sheet.dialog
        val root = sheet.sheetRoot

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(4) }
        }
        val titleView = TextView(activity).apply {
            text = context.getString(R.string.pc_organize_shortcuts_title)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(titleView)

        fun shortSizeLabel(s: PcShortcutStore.ButtonSize): String = when (s) {
            PcShortcutStore.ButtonSize.SMALL -> activity.getString(R.string.pc_size_small)
            PcShortcutStore.ButtonSize.MEDIUM -> activity.getString(R.string.pc_size_medium)
            PcShortcutStore.ButtonSize.LARGE -> activity.getString(R.string.pc_size_large)
        }

        val sizeBtn = TextView(activity).apply {
            text = shortSizeLabel(PcShortcutStore.getButtonSize(prefs))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(theme.secondaryText)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
        }
        val doneBtn = TextView(activity).apply {
            text = context.getString(R.string.common_done)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ColorUtil.contrastText(accentColor))
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(accentColor)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                dialog.dismiss()
            }
        }
        header.addView(sizeBtn)
        header.addView(doneBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.marginStart = dp(8) })
        root.addView(header)

        val subtitleView = TextView(activity).apply {
            text = context.getString(R.string.pc_editor_help_hint)
            textSize = 12f
            setTextColor(theme.secondaryText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.bottomMargin = dp(10) }
        }
        root.addView(subtitleView)

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                sheet.defaultHeightPx,
            )
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = android.widget.FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        scroll.addView(body)
        root.addView(scroll)

        lateinit var render: () -> Unit
        render = {
            val savedY = scroll.scrollY
            sizeBtn.text = shortSizeLabel(PcShortcutStore.getButtonSize(prefs))
            body.removeAllViews()
            renderEditableCategoryCards(
                activity = activity,
                prefs = prefs,
                container = body,
                scroll = scroll,
                theme = theme,
                accentColor = accentColor,
                wifiPc = wifiPc,
                onMutated = {
                    if (dialog.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                        render()
                    }
                    onChanged()
                },
            )
            scroll.post { scroll.scrollTo(0, savedY) }
        }

        sizeBtn.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            PcShortcutStore.cycleButtonSize(prefs)
            render()
            onChanged()
        }

        render()
        sheet.bindScrollableContent(scroll, titleView, subtitleView)
        sheet.show()
    }
}
