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
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

/**
 * Single flat categorized PC shortcuts editor for [SettingsActivity].
 *
 * Uses one flat [RecyclerView] + [androidx.recyclerview.widget.ItemTouchHelper] so:
 * - Dragging a **shortcut** (`≡` or long-press) reorders it within its category **or drags it
 *   directly across a category header into any other category** (including empty or custom ones).
 * - Dragging a **category header** (`≡` or long-press) reorders the entire category (moving all
 *   of its shortcuts together with it on drop).
 * - Built-in categories show `Shown`/`Hidden` + `+` + collapse chevron; custom categories also
 *   show an edit/remove button (`✎`).
 */
class PcShortcutSettingsAdapter(
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
    private val onCategoryOrderCommitted: (List<String>) -> Unit,
    private val onShortcutsCommitted: (List<PcShortcutStore.Shortcut>) -> Unit,
    private val onToggleCategoryVisible: (String, Boolean) -> Unit,
    private val onAddShortcutToCategory: (String) -> Unit,
    private val onEditCustomCategory: (PcShortcutStore.CategoryInfo) -> Unit,
    private val onEditShortcut: (PcShortcutStore.Shortcut) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Row {
        data class CategoryHeader(
            val info: PcShortcutStore.CategoryInfo,
            val count: Int,
            val visible: Boolean,
            val expanded: Boolean,
        ) : Row()

        data class ShortcutItem(
            val shortcut: PcShortcutStore.Shortcut,
            val isLastInCategory: Boolean,
        ) : Row()

        data class EmptyDropZone(
            val categoryKey: String,
        ) : Row()
    }

    companion object {
        const val TYPE_CATEGORY = 0
        const val TYPE_SHORTCUT = 1
        const val TYPE_EMPTY = 2

        /**
         * Pure helper: derives the updated category key ordering from the top-to-bottom order of
         * [Row.CategoryHeader] entries in [rows] after dragging a category header.
         */
        fun extractCategoryOrder(rows: List<Row>): List<String> =
            rows.mapNotNull { (it as? Row.CategoryHeader)?.info?.key }

        /**
         * Pure helper: walks [rows] top-to-bottom after dragging a shortcut, assigning each
         * [Row.ShortcutItem] to the nearest preceding [Row.CategoryHeader], while preserving
         * shortcuts from any currently collapsed categories unchanged in [hiddenByCollapse].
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
                    is Row.CategoryHeader -> {
                        // Emit collapsed items for the previous category before switching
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
                    is Row.EmptyDropZone -> Unit
                }
            }
            currentCatKey?.let { last ->
                collapsedShortcutsByCat[last]?.let { out.addAll(it) }
            }
            // Safety: include any collapsed categories whose header wasn't encountered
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

    /** True while the user is dragging a [Row.CategoryHeader], false while dragging a [Row.ShortcutItem]. */
    var draggingCategory: Boolean = false
        private set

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
                expandedMap[cat.key] = cat.key !in hiddenCategoryKeys
            }
        }
        rebuildRows()
    }

    private fun rebuildRows() {
        rows.clear()
        val byCat = allShortcuts.groupBy { it.categoryKey }
        categories.forEach { cat ->
            val visible = cat.key !in hiddenKeys
            val expanded = expandedMap[cat.key] ?: visible
            val items = byCat[cat.key].orEmpty()
            rows.add(Row.CategoryHeader(cat, items.size, visible, expanded))
            if (expanded) {
                if (items.isEmpty()) {
                    rows.add(Row.EmptyDropZone(cat.key))
                } else {
                    items.forEachIndexed { idx, s ->
                        rows.add(Row.ShortcutItem(s, isLastInCategory = idx == items.lastIndex))
                    }
                }
            }
        }
        notifyDataSetChanged()
    }

    fun isDraggable(position: Int): Boolean =
        position in rows.indices && rows[position] !is Row.EmptyDropZone

    fun beginDrag(position: Int) {
        draggingCategory = position in rows.indices && rows[position] is Row.CategoryHeader
    }

    fun canMove(from: Int, to: Int): Boolean {
        if (from !in rows.indices || to !in rows.indices || from == to) return false
        return if (draggingCategory) {
            true
        } else {
            // A shortcut can never be placed above the very first category header (index 0)
            to >= 1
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
                val expanded = expandedMap[cat.key] ?: (cat.key !in hiddenKeys)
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
        is Row.EmptyDropZone -> TYPE_EMPTY
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        return when (viewType) {
            TYPE_CATEGORY -> {
                val root = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(9), dp(10), dp(9))
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(8)
                    }
                }
                val handle = ImageView(ctx).apply {
                    contentDescription = "Drag to reorder category"
                    scaleType = ImageView.ScaleType.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
                }
                val title = TextView(ctx).apply {
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(4) }
                }
                val countBadge = TextView(ctx).apply {
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(7), dp(2), dp(7), dp(2))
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
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(26)).apply { marginEnd = dp(5) }
                }
                val visPill = TextView(ctx).apply {
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(5) }
                }
                val addBtn = TextView(ctx).apply {
                    text = "+"
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    contentDescription = "Add shortcut to category"
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(26)).apply { marginEnd = dp(4) }
                }
                val chevron = TextView(ctx).apply {
                    textSize = 13f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(26))
                }
                root.addView(handle)
                root.addView(title)
                root.addView(countBadge)
                root.addView(spacer)
                root.addView(editCatBtn)
                root.addView(visPill)
                root.addView(addBtn)
                root.addView(chevron)
                CategoryHeaderVH(root, handle, title, countBadge, editCatBtn, visPill, addBtn, chevron)
            }

            TYPE_SHORTCUT -> {
                val container = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    )
                }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(8), dp(12), dp(8))
                }
                val handle = ImageView(ctx).apply {
                    contentDescription = "Drag to reorder or move shortcut"
                    scaleType = ImageView.ScaleType.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                }
                val colorDot = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                        marginStart = dp(6)
                    }
                }
                val textCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    ).apply {
                        marginStart = dp(8)
                        marginEnd = dp(8)
                    }
                }
                val labelView = TextView(ctx).apply {
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val specView = TextView(ctx).apply {
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                textCol.addView(labelView)
                textCol.addView(specView)

                val editHint = TextView(ctx).apply {
                    text = "›"
                    textSize = 17f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(24))
                }
                row.addView(handle)
                row.addView(colorDot)
                row.addView(textCol)
                row.addView(editHint)

                val divider = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1),
                    ).apply { marginStart = dp(48) }
                }
                container.addView(row)
                container.addView(divider)
                ShortcutVH(container, row, handle, colorDot, labelView, specView, editHint, divider)
            }

            else -> {
                val hint = TextView(ctx).apply {
                    text = "No shortcuts — tap + or drag a shortcut here"
                    textSize = 12f
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    )
                }
                EmptyVH(hint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val activeTheme = theme ?: ThemeManager.getActiveTheme(holder.itemView.context)
        val d = holder.itemView.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        when (val row = rows[position]) {
            is Row.CategoryHeader -> {
                val vh = holder as CategoryHeaderVH
                val cat = row.info
                val topRadii = if (row.expanded) {
                    floatArrayOf(12f * d, 12f * d, 12f * d, 12f * d, 0f, 0f, 0f, 0f)
                } else {
                    floatArrayOf(12f * d, 12f * d, 12f * d, 12f * d, 12f * d, 12f * d, 12f * d, 12f * d)
                }
                vh.root.background = GradientDrawable().apply {
                    cornerRadii = topRadii
                    setColor(activeTheme.surfaceBg)
                    setStroke(dp(1), activeTheme.btnGhostBorder)
                }
                vh.root.alpha = if (row.visible) 1f else 0.68f
                (vh.root.layoutParams as? RecyclerView.LayoutParams)?.topMargin =
                    if (position == 0) 0 else dp(10)

                vh.handle.setImageDrawable(DragHandleDrawable(activeTheme.secondaryText, d))
                vh.handle.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        val pos = vh.bindingAdapterPosition
                        if (pos >= 0) {
                            beginDrag(pos)
                            onStartDrag(vh)
                        }
                        true
                    } else {
                        false
                    }
                }

                vh.title.text = cat.label
                vh.title.setTextColor(activeTheme.primaryText)

                vh.countBadge.text = row.count.toString()
                vh.countBadge.setTextColor(activeTheme.secondaryText)
                vh.countBadge.background = GradientDrawable().apply {
                    cornerRadius = 8f * d
                    setColor(activeTheme.circleBtnBg)
                }

                // Custom categories get a 1-tap rename/delete button
                if (cat.isBuiltIn) {
                    vh.editCatBtn.visibility = View.GONE
                } else {
                    vh.editCatBtn.visibility = View.VISIBLE
                    vh.editCatBtn.setTextColor(activeTheme.secondaryText)
                    vh.editCatBtn.background = GradientDrawable().apply {
                        cornerRadius = 8f * d
                        setColor(0)
                        setStroke(dp(1), activeTheme.btnGhostBorder)
                    }
                    vh.editCatBtn.setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onEditCustomCategory(cat)
                    }
                }

                vh.visPill.text = if (row.visible) "Shown" else "Hidden"
                vh.visPill.setTextColor(
                    if (row.visible) activeTheme.btnAccentText else activeTheme.secondaryText
                )
                vh.visPill.background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    if (row.visible) {
                        setColor(activeTheme.btnAccentBg)
                    } else {
                        setColor(0)
                        setStroke(dp(1), activeTheme.btnGhostBorder)
                    }
                }
                vh.visPill.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val newVis = !row.visible
                    expandedMap[cat.key] = newVis
                    onToggleCategoryVisible(cat.key, newVis)
                }

                vh.addBtn.setTextColor(activeTheme.btnAccentBg)
                vh.addBtn.background = GradientDrawable().apply {
                    cornerRadius = 8f * d
                    setColor(0)
                    setStroke(dp(1), activeTheme.btnGhostBorder)
                }
                vh.addBtn.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    expandedMap[cat.key] = true
                    onAddShortcutToCategory(cat.key)
                }

                vh.chevron.text = if (row.expanded) "▴" else "▾"
                vh.chevron.setTextColor(activeTheme.secondaryText)

                vh.root.setOnClickListener {
                    expandedMap[cat.key] = !row.expanded
                    rebuildRows()
                }
                vh.root.setOnLongClickListener {
                    val pos = vh.bindingAdapterPosition
                    if (pos >= 0) {
                        beginDrag(pos)
                        onStartDrag(vh)
                    }
                    true
                }
            }

            is Row.ShortcutItem -> {
                val vh = holder as ShortcutVH
                val item = row.shortcut
                val radii = if (row.isLastInCategory) {
                    floatArrayOf(0f, 0f, 0f, 0f, 12f * d, 12f * d, 12f * d, 12f * d)
                } else {
                    floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
                }
                vh.container.background = GradientDrawable().apply {
                    cornerRadii = radii
                    setColor(activeTheme.surfaceBg)
                    setStroke(dp(1), activeTheme.btnGhostBorder)
                }

                vh.handle.setImageDrawable(DragHandleDrawable(activeTheme.secondaryText, d))
                vh.handle.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        val pos = vh.bindingAdapterPosition
                        if (pos >= 0) {
                            beginDrag(pos)
                            onStartDrag(vh)
                        }
                        true
                    } else {
                        false
                    }
                }

                val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
                val isDanger = sys == PcShortcutStore.SystemAction.SHUTDOWN ||
                    sys == PcShortcutStore.SystemAction.REBOOT
                val isWol = sys == PcShortcutStore.SystemAction.WAKE_ON_LAN

                val effectiveColor = item.color ?: when {
                    isDanger -> 0xFFFF6B6B.toInt()
                    isWol -> 0xFF34C759.toInt()
                    else -> activeTheme.primaryText
                }

                if (item.color != null) {
                    vh.colorDot.visibility = View.VISIBLE
                    vh.colorDot.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(item.color)
                    }
                } else {
                    vh.colorDot.visibility = View.GONE
                }

                vh.labelView.text = item.label
                vh.labelView.setTextColor(effectiveColor)

                val subtitle = PcShortcutStore.displaySubtitleFor(item.spec)
                vh.specView.text = subtitle
                vh.specView.setTextColor(activeTheme.secondaryText)
                vh.specView.visibility =
                    if (subtitle.equals(item.label, ignoreCase = true)) View.GONE else View.VISIBLE

                vh.editHint.setTextColor(activeTheme.secondaryText)

                vh.divider.setBackgroundColor(activeTheme.btnGhostBorder)
                vh.divider.alpha = 0.45f
                vh.divider.visibility = if (row.isLastInCategory) View.GONE else View.VISIBLE

                vh.row.setOnClickListener {
                    val pos = vh.bindingAdapterPosition
                    val cur = (rows.getOrNull(pos) as? Row.ShortcutItem)?.shortcut ?: return@setOnClickListener
                    onEditShortcut(cur)
                }
                vh.row.setOnLongClickListener {
                    val pos = vh.bindingAdapterPosition
                    if (pos >= 0) {
                        beginDrag(pos)
                        onStartDrag(vh)
                    }
                    true
                }
            }

            is Row.EmptyDropZone -> {
                val vh = holder as EmptyVH
                vh.textView.setTextColor(activeTheme.secondaryText)
                vh.textView.background = GradientDrawable().apply {
                    cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, 12f * d, 12f * d, 12f * d, 12f * d)
                    setColor(activeTheme.surfaceBg)
                    setStroke(dp(1), activeTheme.btnGhostBorder)
                }
            }
        }
    }

    private class CategoryHeaderVH(
        val root: LinearLayout,
        val handle: ImageView,
        val title: TextView,
        val countBadge: TextView,
        val editCatBtn: TextView,
        val visPill: TextView,
        val addBtn: TextView,
        val chevron: TextView,
    ) : RecyclerView.ViewHolder(root)

    private class ShortcutVH(
        val container: LinearLayout,
        val row: LinearLayout,
        val handle: ImageView,
        val colorDot: View,
        val labelView: TextView,
        val specView: TextView,
        val editHint: TextView,
        val divider: View,
    ) : RecyclerView.ViewHolder(container)

    private class EmptyVH(val textView: TextView) : RecyclerView.ViewHolder(textView)

    private class DragHandleDrawable(color: Int, private val d: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            alpha = 180
            style = Paint.Style.FILL
        }

        override fun getIntrinsicWidth(): Int = (16 * d).toInt()
        override fun getIntrinsicHeight(): Int = (14 * d).toInt()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = 14f * d
            val h = 1.6f * d
            val gap = 4.2f * d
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
