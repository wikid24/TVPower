package com.nic.lgpower

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

/**
 * Two-zone drag-and-drop PC shortcuts organizer shared by [SettingsActivity] and the PC remote's
 * "Organize Shortcuts" modal sheet:
 *
 * - **Zone 1 · Top Bar** ([PcShortcutStore.Category.CUSTOM]): anchored at the top, always shown
 *   on the PC remote.
 * - **Zone 2 · More Actions** (`Media`, `Display`, `Power`, and custom categories): collapsible
 *   categories that can be reordered among themselves and toggled `Shown` / `Hidden`.
 * - Dragging any shortcut's `≡` handle (or long-pressing any shortcut row) reorders it within its
 *   category or moves it seamlessly between **Top Bar** and **every category** in **More Actions**.
 */
class PcShortcutSettingsAdapter(
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
    private val onCategoryOrderCommitted: (List<String>) -> Unit,
    private val onShortcutsCommitted: (List<PcShortcutStore.Shortcut>) -> Unit,
    private val onToggleCategoryVisible: (String, Boolean) -> Unit,
    private val onAddShortcutToCategory: (String) -> Unit,
    private val onEditCustomCategory: (PcShortcutStore.CategoryInfo) -> Unit,
    private val onEditShortcut: (PcShortcutStore.Shortcut) -> Unit,
    private val expandAllInitially: Boolean = false,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Row {
        data class SectionBanner(
            val title: String,
            val subtitle: String,
            val isMoreZone: Boolean,
        ) : Row()

        data class CategoryHeader(
            val info: PcShortcutStore.CategoryInfo,
            val count: Int,
            val visible: Boolean,
            val expanded: Boolean,
            val isTopBar: Boolean = info.key == PcShortcutStore.Category.CUSTOM.key,
        ) : Row()

        data class ShortcutItem(
            val shortcut: PcShortcutStore.Shortcut,
            val isLastInCategory: Boolean,
        ) : Row()

        data class AddFooter(
            val categoryKey: String,
            val categoryLabel: String,
            val isEmpty: Boolean,
        ) : Row()
    }

    companion object {
        const val TYPE_CATEGORY = 0
        const val TYPE_SHORTCUT = 1
        const val TYPE_ADD_FOOTER = 2
        const val TYPE_SECTION_BANNER = 3

        /**
         * Pure helper: derives updated category key order from top-to-bottom [Row.CategoryHeader]
         * entries in [rows] after dragging a category header.
         */
        fun extractCategoryOrder(rows: List<Row>): List<String> =
            rows.mapNotNull { (it as? Row.CategoryHeader)?.info?.key }

        /**
         * Pure helper: walks [rows] top-to-bottom after dragging a shortcut, assigning each
         * [Row.ShortcutItem] to the nearest preceding [Row.CategoryHeader] while preserving
         * shortcuts belonging to currently collapsed categories in [collapsedShortcutsByCat].
         */
        fun extractShortcutsWithCrossCategoryMoves(
            rows: List<Row>,
            collapsedShortcutsByCat: Map<String, List<PcShortcutStore.Shortcut>>,
        ): List<PcShortcutStore.Shortcut> {
            val out = mutableListOf<PcShortcutStore.Shortcut>()
            var currentCatKey: String? = null
            val seenHeaderCats = LinkedHashSet<String>()
            for (row in rows) {
                when (row) {
                    is Row.SectionBanner -> Unit
                    is Row.CategoryHeader -> {
                        currentCatKey?.let { prev ->
                            collapsedShortcutsByCat[prev]?.let { out.addAll(it) }
                        }
                        currentCatKey = row.info.key
                        seenHeaderCats.add(row.info.key)
                    }
                    is Row.ShortcutItem -> {
                        val targetKey = currentCatKey ?: row.shortcut.categoryKey
                        out.add(row.shortcut.copy(categoryKey = targetKey))
                    }
                    is Row.AddFooter -> Unit
                }
            }
            currentCatKey?.let { last ->
                collapsedShortcutsByCat[last]?.let { out.addAll(it) }
            }
            collapsedShortcutsByCat.forEach { (catKey, list) ->
                if (catKey !in seenHeaderCats) out.addAll(list)
            }
            return out
        }
    }

    private var categories: List<PcShortcutStore.CategoryInfo> = emptyList()
    private var hiddenKeys: Set<String> = emptySet()
    private var allShortcuts: List<PcShortcutStore.Shortcut> = emptyList()
    private val expandedMap = HashMap<String, Boolean>()
    private val rows = mutableListOf<Row>()
    private var theme: ThemeConfig? = null

    var draggingCategory: Boolean = false
        private set

    /**
     * Attaches a vertical drag-and-drop [ItemTouchHelper] configured for this adapter to
     * [recyclerView], complete with pickup haptics, lift animation, drop commit, and optional
     * edge auto-scrolling when nested inside [scrollParent].
     */
    fun attachDragHelper(
        recyclerView: RecyclerView,
        scrollParent: androidx.core.widget.NestedScrollView? = null,
    ): ItemTouchHelper {
        val helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                val pos = vh.bindingAdapterPosition
                val drag = if (pos >= 0 && isDraggable(pos)) {
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN
                } else 0
                return makeMovementFlags(drag, 0)
            }

            override fun onMove(
                rv: RecyclerView,
                from: RecyclerView.ViewHolder,
                to: RecyclerView.ViewHolder,
            ): Boolean {
                val f = from.bindingAdapterPosition
                val t = to.bindingAdapterPosition
                if (!canMove(f, t)) return false
                moveRow(f, t)
                return true
            }

            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh != null) {
                    vh.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    val scale = if (draggingCategory) 1.03f else 1.02f
                    vh.itemView.animate().scaleX(scale).scaleY(scale).alpha(0.92f).setDuration(100).start()
                    recyclerView.parent?.requestDisallowInterceptTouchEvent(true)
                }
            }

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                vh.itemView.animate().cancel()
                vh.itemView.scaleX = 1f
                vh.itemView.scaleY = 1f
                vh.itemView.alpha = 1f
                recyclerView.parent?.requestDisallowInterceptTouchEvent(false)
                commitDrag()
            }

            override fun onChildDraw(
                c: Canvas,
                rv: RecyclerView,
                vh: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean,
            ) {
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
                if (scrollParent != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG && isCurrentlyActive) {
                    val itemLoc = IntArray(2)
                    val svLoc = IntArray(2)
                    vh.itemView.getLocationOnScreen(itemLoc)
                    scrollParent.getLocationOnScreen(svLoc)
                    val relTop = itemLoc[1] - svLoc[1]
                    val relBottom = relTop + vh.itemView.height
                    val d = recyclerView.resources.displayMetrics.density
                    val edge = (56 * d).toInt()
                    val step = (9 * d).toInt()
                    if (relTop < edge && dY < 0f) {
                        scrollParent.scrollBy(0, -step)
                    } else if (relBottom > scrollParent.height - edge && dY > 0f) {
                        scrollParent.scrollBy(0, step)
                    }
                }
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
            override fun isLongPressDragEnabled(): Boolean = false
        })
        helper.attachToRecyclerView(recyclerView)
        return helper
    }

    fun setData(
        orderedCategories: List<PcShortcutStore.CategoryInfo>,
        hiddenCategoryKeys: Set<String>,
        shortcuts: List<PcShortcutStore.Shortcut>,
        activeTheme: ThemeConfig,
    ) {
        categories = orderedCategories
        hiddenKeys = hiddenCategoryKeys
        allShortcuts = shortcuts
        theme = activeTheme
        orderedCategories.forEach { cat ->
            if (!expandedMap.containsKey(cat.key)) {
                expandedMap[cat.key] = expandAllInitially || (cat.key == PcShortcutStore.Category.CUSTOM.key)
            }
        }
        rebuildRows()
    }

    fun expandCategory(categoryKey: String) {
        expandedMap[categoryKey] = true
    }

    private fun rebuildRows() {
        rows.clear()
        val byCat = allShortcuts.groupBy { it.categoryKey }
        val topBarCat = categories.firstOrNull { it.key == PcShortcutStore.Category.CUSTOM.key }
            ?: PcShortcutStore.CategoryInfo(
                PcShortcutStore.Category.CUSTOM.key,
                PcShortcutStore.Category.CUSTOM.label,
                isBuiltIn = true,
            )
        val moreCats = categories.filter { it.key != PcShortcutStore.Category.CUSTOM.key }

        // Zone 1: Top Bar (toggle off to move shortcuts into More ▾; More ▾ button stays visible)
        rows.add(
            Row.SectionBanner(
                title = "TOP BAR",
                subtitle = "Toggle off to move into More ▾",
                isMoreZone = false,
            )
        )
        val topItems = byCat[topBarCat.key].orEmpty()
        val topVisible = topBarCat.key !in hiddenKeys
        val topExpanded = expandedMap[topBarCat.key] ?: true
        rows.add(
            Row.CategoryHeader(
                info = topBarCat,
                count = topItems.size,
                visible = topVisible,
                expanded = topExpanded,
                isTopBar = true,
            )
        )
        if (topExpanded) {
            topItems.forEachIndexed { idx, s ->
                rows.add(Row.ShortcutItem(s, isLastInCategory = idx == topItems.lastIndex))
            }
            rows.add(Row.AddFooter(topBarCat.key, topBarCat.label, isEmpty = topItems.isEmpty()))
        }

        // Zone 2: More Actions categories
        rows.add(
            Row.SectionBanner(
                title = "MORE ACTIONS",
                subtitle = "Shown in More ▾ menu",
                isMoreZone = true,
            )
        )
        moreCats.forEach { cat ->
            val visible = cat.key !in hiddenKeys
            val expanded = expandedMap[cat.key] ?: expandAllInitially
            val items = byCat[cat.key].orEmpty()
            rows.add(
                Row.CategoryHeader(
                    info = cat,
                    count = items.size,
                    visible = visible,
                    expanded = expanded,
                    isTopBar = false,
                )
            )
            if (expanded) {
                items.forEachIndexed { idx, s ->
                    rows.add(Row.ShortcutItem(s, isLastInCategory = idx == items.lastIndex))
                }
                rows.add(Row.AddFooter(cat.key, cat.label, isEmpty = items.isEmpty()))
            }
        }
        notifyDataSetChanged()
    }

    fun isDraggable(position: Int): Boolean {
        val row = rows.getOrNull(position) ?: return false
        return when (row) {
            is Row.CategoryHeader -> !row.isTopBar
            is Row.ShortcutItem -> true
            is Row.SectionBanner, is Row.AddFooter -> false
        }
    }

    fun beginDrag(position: Int) {
        val row = rows.getOrNull(position)
        draggingCategory = row is Row.CategoryHeader && !row.isTopBar
    }

    fun canMove(from: Int, to: Int): Boolean {
        if (from !in rows.indices || to !in rows.indices || from == to) return false
        return if (draggingCategory) {
            // More Actions categories reorder strictly inside the More Actions zone
            val moreBannerIdx = rows.indexOfFirst { it is Row.SectionBanner && it.isMoreZone }
            to > moreBannerIdx
        } else {
            // Shortcuts can move anywhere below the Top Bar header (across all categories)
            val firstCatIdx = rows.indexOfFirst { it is Row.CategoryHeader }
            to > firstCatIdx
        }
    }

    fun moveRow(from: Int, to: Int) {
        if (!canMove(from, to)) return
        val step = if (from < to) 1 else -1
        var i = from
        while (i != to) {
            Collections.swap(rows, i, i + step)
            i += step
        }
        notifyItemMoved(from, to)
    }

    fun commitDrag() {
        if (draggingCategory) {
            val newOrder = extractCategoryOrder(rows)
            draggingCategory = false
            onCategoryOrderCommitted(newOrder)
        } else {
            val byCat = allShortcuts.groupBy { it.categoryKey }
            val collapsedByCat = HashMap<String, List<PcShortcutStore.Shortcut>>()
            categories.forEach { cat ->
                val expanded = expandedMap[cat.key]
                    ?: (expandAllInitially || cat.key == PcShortcutStore.Category.CUSTOM.key)
                if (!expanded) {
                    collapsedByCat[cat.key] = byCat[cat.key].orEmpty()
                }
            }
            val updated = extractShortcutsWithCrossCategoryMoves(rows, collapsedByCat)
            allShortcuts = updated
            onShortcutsCommitted(updated)
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is Row.CategoryHeader -> TYPE_CATEGORY
        is Row.ShortcutItem -> TYPE_SHORTCUT
        is Row.AddFooter -> TYPE_ADD_FOOTER
        is Row.SectionBanner -> TYPE_SECTION_BANNER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        return when (viewType) {
            TYPE_SECTION_BANNER -> {
                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    )
                }
                val divider = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1),
                    ).apply {
                        topMargin = dp(10)
                        bottomMargin = dp(10)
                    }
                }
                val labelRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), dp(2), dp(2), dp(6))
                }
                val title = TextView(ctx).apply {
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = 0.08f
                }
                val subtitle = TextView(ctx).apply {
                    textSize = 11f
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    ).apply { marginStart = dp(8) }
                    gravity = Gravity.END
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                labelRow.addView(title)
                labelRow.addView(subtitle)
                root.addView(divider)
                root.addView(labelRow)
                SectionBannerVH(root, divider, title, subtitle)
            }

            TYPE_CATEGORY -> {
                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6), dp(10), dp(12), dp(10))
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(8)
                    }
                }
                val accentBar = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(3), dp(22)).apply {
                        marginStart = dp(2)
                        marginEnd = dp(4)
                    }
                }
                val handle = ImageView(ctx).apply {
                    contentDescription = "Drag to reorder category"
                    scaleType = ImageView.ScaleType.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                }
                val title = TextView(ctx).apply {
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(4) }
                }
                val countView = TextView(ctx).apply {
                    textSize = 12.5f
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(6) }
                }
                val spacer = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                }
                val editCatBtn = TextView(ctx).apply {
                    text = "✎"
                    textSize = 13f
                    gravity = Gravity.CENTER
                    contentDescription = "Rename or delete custom category"
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(26)).apply { marginEnd = dp(6) }
                }
                val visPill = TextView(ctx).apply {
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(9), dp(4), dp(9), dp(4))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(8) }
                }
                val chevron = TextView(ctx).apply {
                    textSize = 14f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(26))
                }
                root.addView(accentBar)
                root.addView(handle)
                root.addView(title)
                root.addView(countView)
                root.addView(spacer)
                root.addView(editCatBtn)
                root.addView(visPill)
                root.addView(chevron)
                CategoryHeaderVH(root, accentBar, handle, title, countView, editCatBtn, visPill, chevron)
            }

            TYPE_SHORTCUT -> {
                val outer = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(18)
                        marginEnd = dp(4)
                    }
                }
                val guideRail = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(2), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                        marginEnd = dp(10)
                    }
                }
                val innerCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    )
                }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), dp(9), dp(6), dp(9))
                }
                val handle = ImageView(ctx).apply {
                    contentDescription = "Drag to move or reorder shortcut"
                    scaleType = ImageView.ScaleType.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(32), dp(30))
                }
                val labelView = TextView(ctx).apply {
                    textSize = 14f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    ).apply {
                        marginStart = dp(6)
                        marginEnd = dp(8)
                    }
                }
                val specView = TextView(ctx).apply {
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginEnd = dp(6)
                    }
                }
                val editHint = TextView(ctx).apply {
                    text = "›"
                    textSize = 15f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(16), dp(22))
                }
                row.addView(handle)
                row.addView(labelView)
                row.addView(specView)
                row.addView(editHint)

                val divider = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1),
                    ).apply { marginStart = dp(38) }
                }
                innerCol.addView(row)
                innerCol.addView(divider)
                outer.addView(guideRail)
                outer.addView(innerCol)
                ShortcutVH(outer, guideRail, row, handle, labelView, specView, editHint, divider)
            }

            else -> {
                val outer = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(18)
                        marginEnd = dp(4)
                        bottomMargin = dp(4)
                    }
                }
                val guideRail = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(2), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                        marginEnd = dp(10)
                    }
                }
                val addLabel = TextView(ctx).apply {
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    )
                }
                outer.addView(guideRail)
                outer.addView(addLabel)
                AddFooterVH(outer, guideRail, addLabel)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindDragTriggers(handle: View, longPressTarget: View, vh: RecyclerView.ViewHolder) {
        fun trigger(): Boolean {
            val pos = vh.bindingAdapterPosition
            if (pos >= 0 && isDraggable(pos)) {
                beginDrag(pos)
                onStartDrag(vh)
                return true
            }
            return false
        }
        handle.setOnTouchListener { _, event ->
            event.actionMasked == MotionEvent.ACTION_DOWN && trigger()
        }
        longPressTarget.setOnLongClickListener { trigger() }
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val activeTheme = theme ?: ThemeManager.getActiveTheme(holder.itemView.context)
        val d = holder.itemView.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun roundedBox(radiusDp: Float, fill: Int, stroke: Int? = null) = GradientDrawable().apply {
            cornerRadius = radiusDp * d
            setColor(fill)
            if (stroke != null) setStroke(dp(1), stroke)
        }

        when (val row = rows[position]) {
            is Row.SectionBanner -> {
                val vh = holder as SectionBannerVH
                vh.divider.visibility = if (row.isMoreZone) View.VISIBLE else View.GONE
                vh.divider.setBackgroundColor(activeTheme.btnGhostBorder)
                vh.divider.alpha = 0.55f

                vh.title.text = row.title
                vh.title.setTextColor(
                    if (row.isMoreZone) activeTheme.secondaryText else activeTheme.btnAccentBg
                )
                vh.subtitle.text = row.subtitle
                vh.subtitle.setTextColor(activeTheme.secondaryText)
            }

            is Row.CategoryHeader -> {
                val vh = holder as CategoryHeaderVH
                val cat = row.info
                val isFirstAfterBanner = position > 0 && rows[position - 1] is Row.SectionBanner
                vh.root.background = if (row.isTopBar) {
                    roundedBox(
                        11f,
                        activeTheme.circleBtnBg,
                        ColorUtil.withAlpha(activeTheme.btnAccentBg, 0x77),
                    )
                } else {
                    roundedBox(11f, activeTheme.circleBtnBg, activeTheme.btnGhostBorder)
                }
                vh.root.alpha = if (row.visible) 1f else 0.6f
                (vh.root.layoutParams as? RecyclerView.LayoutParams)?.topMargin =
                    if (position == 0 || isFirstAfterBanner) 0 else dp(8)

                vh.accentBar.background = roundedBox(
                    2f,
                    if (row.visible) activeTheme.btnAccentBg else activeTheme.secondaryText,
                )

                if (row.isTopBar) {
                    vh.handle.visibility = View.GONE
                    vh.handle.setOnTouchListener(null)
                    vh.root.setOnLongClickListener(null)
                } else {
                    vh.handle.visibility = View.VISIBLE
                    vh.handle.setImageDrawable(DragHandleDrawable(activeTheme.secondaryText, d))
                    bindDragTriggers(vh.handle, vh.root, vh)
                }

                vh.title.text = cat.label
                vh.title.setTextColor(activeTheme.primaryText)

                vh.countView.text = "· ${row.count}"
                vh.countView.setTextColor(activeTheme.secondaryText)

                if (cat.isBuiltIn || row.isTopBar) {
                    vh.editCatBtn.visibility = View.GONE
                } else {
                    vh.editCatBtn.visibility = View.VISIBLE
                    vh.editCatBtn.setTextColor(activeTheme.secondaryText)
                    vh.editCatBtn.background = roundedBox(8f, 0, activeTheme.btnGhostBorder)
                    vh.editCatBtn.setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onEditCustomCategory(cat)
                    }
                }

                vh.visPill.text = when {
                    row.visible -> "Shown"
                    row.isTopBar -> "In More ▾"
                    else -> "Hidden"
                }
                vh.visPill.setTextColor(
                    if (row.visible) activeTheme.btnAccentText else activeTheme.secondaryText
                )
                vh.visPill.background = if (row.visible) {
                    roundedBox(10f, activeTheme.btnAccentBg)
                } else {
                    roundedBox(10f, 0, activeTheme.btnGhostBorder)
                }
                vh.visPill.isClickable = true
                vh.visPill.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onToggleCategoryVisible(cat.key, !row.visible)
                }

                vh.chevron.text = if (row.expanded) "▴" else "▾"
                vh.chevron.setTextColor(activeTheme.secondaryText)

                vh.root.setOnClickListener {
                    expandedMap[cat.key] = !row.expanded
                    rebuildRows()
                }
            }

            is Row.ShortcutItem -> {
                val vh = holder as ShortcutVH
                val item = row.shortcut

                vh.guideRail.setBackgroundColor(ColorUtil.withAlpha(activeTheme.btnAccentBg, 0x66))
                vh.outer.setBackgroundColor(0)

                vh.handle.setImageDrawable(DragHandleDrawable(activeTheme.secondaryText, d))
                vh.handle.alpha = 0.8f
                bindDragTriggers(vh.handle, vh.row, vh)

                val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
                val isDanger = sys == PcShortcutStore.SystemAction.SHUTDOWN ||
                    sys == PcShortcutStore.SystemAction.REBOOT
                val isWol = sys == PcShortcutStore.SystemAction.WAKE_ON_LAN

                vh.labelView.text = item.label
                vh.labelView.setTextColor(
                    when {
                        isDanger -> 0xFFFF6B6B.toInt()
                        isWol -> 0xFF34C759.toInt()
                        else -> activeTheme.primaryText
                    }
                )

                val compactHint = compactActionHint(item.spec)
                vh.specView.text = compactHint
                vh.specView.setTextColor(activeTheme.secondaryText)
                vh.specView.visibility =
                    if (compactHint.equals(item.label, ignoreCase = true)) View.GONE else View.VISIBLE

                vh.editHint.setTextColor(activeTheme.secondaryText)
                vh.editHint.alpha = 0.7f

                vh.divider.setBackgroundColor(activeTheme.btnGhostBorder)
                vh.divider.alpha = 0.35f
                vh.divider.visibility = if (row.isLastInCategory) View.GONE else View.VISIBLE

                vh.row.setOnClickListener {
                    val pos = vh.bindingAdapterPosition
                    val cur = (rows.getOrNull(pos) as? Row.ShortcutItem)?.shortcut ?: return@setOnClickListener
                    onEditShortcut(cur)
                }
            }

            is Row.AddFooter -> {
                val vh = holder as AddFooterVH
                vh.guideRail.setBackgroundColor(ColorUtil.withAlpha(activeTheme.btnAccentBg, 0x44))
                val isTop = row.categoryKey == PcShortcutStore.Category.CUSTOM.key
                vh.addLabel.text = when {
                    isTop && row.isEmpty -> "+ Add to Top Bar (or drag any shortcut here)"
                    isTop -> "+ Add shortcut to Top Bar"
                    row.isEmpty -> "+ Add shortcut to ${row.categoryLabel} (or drag one here)"
                    else -> "+ Add shortcut to ${row.categoryLabel}"
                }
                vh.addLabel.setTextColor(activeTheme.btnAccentBg)
                vh.addLabel.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onAddShortcutToCategory(row.categoryKey)
                }
            }
        }
    }

    private fun compactActionHint(spec: String): String {
        val sys = PcShortcutStore.SystemAction.fromSpec(spec) ?: return spec
        return if (sys == PcShortcutStore.SystemAction.WAKE_ON_LAN) "WoL" else sys.label
    }

    private class SectionBannerVH(
        root: LinearLayout,
        val divider: View,
        val title: TextView,
        val subtitle: TextView,
    ) : RecyclerView.ViewHolder(root)

    private class CategoryHeaderVH(
        val root: LinearLayout,
        val accentBar: View,
        val handle: ImageView,
        val title: TextView,
        val countView: TextView,
        val editCatBtn: TextView,
        val visPill: TextView,
        val chevron: TextView,
    ) : RecyclerView.ViewHolder(root)

    private class ShortcutVH(
        val outer: LinearLayout,
        val guideRail: View,
        val row: LinearLayout,
        val handle: ImageView,
        val labelView: TextView,
        val specView: TextView,
        val editHint: TextView,
        val divider: View,
    ) : RecyclerView.ViewHolder(outer)

    private class AddFooterVH(
        outer: LinearLayout,
        val guideRail: View,
        val addLabel: TextView,
    ) : RecyclerView.ViewHolder(outer)

    private class DragHandleDrawable(color: Int, private val d: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            alpha = 175
            style = Paint.Style.FILL
        }

        override fun getIntrinsicWidth(): Int = (15 * d).toInt()
        override fun getIntrinsicHeight(): Int = (13 * d).toInt()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = 13f * d
            val h = 1.5f * d
            val gap = 3.8f * d
            val left = b.exactCenterX() - w / 2f
            val cy = b.exactCenterY()
            val r = h / 2f
            for (offset in listOf(-gap, 0f, gap)) {
                val top = cy + offset - h / 2f
                canvas.drawRoundRect(left, top, left + w, top + h, r, r, paint)
            }
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
