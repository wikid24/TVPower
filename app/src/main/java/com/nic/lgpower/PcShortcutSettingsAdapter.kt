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
 * Clean, calm, categorized PC shortcuts editor for [SettingsActivity].
 *
 * Visual hierarchy:
 * - **Category headers** start collapsed by default (tap to expand) and use an elevated rounded
 *   card (`circleBtnBg`) with a left accent stripe and bold `15sp` title.
 * - **Shortcuts** inside an expanded category are indented `24dp` with a vertical guide rail and
 *   rendered as compact single-line rows (`13.5sp` regular weight, label left + key combo right).
 * - Dragging a **shortcut's `≡` handle** (or long-pressing) reorders within its category or moves
 *   it directly across any category header (expanded or collapsed) into another category.
 * - Dragging a **category header's `≡` handle** (or long-pressing) reorders categories cleanly.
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
        // Start categories collapsed by default so Settings stays compact and clean
        orderedCategories.forEach { cat ->
            if (!expandedMap.containsKey(cat.key)) {
                expandedMap[cat.key] = false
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
        categories.forEach { cat ->
            val visible = cat.key !in hiddenKeys
            val expanded = expandedMap[cat.key] ?: false
            val items = byCat[cat.key].orEmpty()
            rows.add(Row.CategoryHeader(cat, items.size, visible, expanded))
            if (expanded) {
                items.forEachIndexed { idx, s ->
                    rows.add(Row.ShortcutItem(s, isLastInCategory = idx == items.lastIndex))
                }
                rows.add(Row.AddFooter(cat.key, cat.label, isEmpty = items.isEmpty()))
            }
        }
        notifyDataSetChanged()
    }

    fun isDraggable(position: Int): Boolean =
        position in rows.indices && rows[position] !is Row.AddFooter

    fun beginDrag(position: Int) {
        draggingCategory = position in rows.indices && rows[position] is Row.CategoryHeader
    }

    fun canMove(from: Int, to: Int): Boolean {
        if (from !in rows.indices || to !in rows.indices || from == to) return false
        return if (draggingCategory) {
            true
        } else {
            // A shortcut can never move above the very first category header (index 0)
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
                val expanded = expandedMap[cat.key] ?: false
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
                // Indented wrapper with left hierarchy guide bar so shortcuts clearly nest under categories
                val outer = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(20)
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
                    setPadding(dp(4), dp(9), dp(6), dp(9))
                }
                val handle = ImageView(ctx).apply {
                    contentDescription = "Drag to reorder or move shortcut"
                    scaleType = ImageView.ScaleType.CENTER
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(26))
                }
                val labelView = TextView(ctx).apply {
                    textSize = 13.5f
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
                    ).apply { marginStart = dp(34) }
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
                        marginStart = dp(20)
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
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val activeTheme = theme ?: ThemeManager.getActiveTheme(holder.itemView.context)
        val d = holder.itemView.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        when (val row = rows[position]) {
            is Row.CategoryHeader -> {
                val vh = holder as CategoryHeaderVH
                val cat = row.info
                vh.root.background = GradientDrawable().apply {
                    cornerRadius = 11f * d
                    setColor(activeTheme.circleBtnBg)
                    setStroke(dp(1), activeTheme.btnGhostBorder)
                }
                vh.root.alpha = if (row.visible) 1f else 0.6f
                (vh.root.layoutParams as? RecyclerView.LayoutParams)?.topMargin =
                    if (position == 0) 0 else dp(8)

                vh.accentBar.background = GradientDrawable().apply {
                    cornerRadius = 2f * d
                    setColor(if (row.visible) activeTheme.btnAccentBg else activeTheme.secondaryText)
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

                vh.title.text = cat.label
                vh.title.setTextColor(activeTheme.primaryText)

                vh.countView.text = "· ${row.count}"
                vh.countView.setTextColor(activeTheme.secondaryText)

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
                    onToggleCategoryVisible(cat.key, !row.visible)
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

                vh.guideRail.setBackgroundColor(ColorUtil.withAlpha(activeTheme.btnAccentBg, 0x66))
                vh.outer.setBackgroundColor(0)

                vh.handle.setImageDrawable(DragHandleDrawable(activeTheme.secondaryText, d))
                vh.handle.alpha = 0.7f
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
                vh.row.setOnLongClickListener {
                    val pos = vh.bindingAdapterPosition
                    if (pos >= 0) {
                        beginDrag(pos)
                        onStartDrag(vh)
                    }
                    true
                }
            }

            is Row.AddFooter -> {
                val vh = holder as AddFooterVH
                vh.guideRail.setBackgroundColor(ColorUtil.withAlpha(activeTheme.btnAccentBg, 0x44))
                vh.addLabel.text = if (row.isEmpty) {
                    "+ Add shortcut to ${row.categoryLabel} (or drag one here)"
                } else {
                    "+ Add shortcut to ${row.categoryLabel}"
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
        return when (sys) {
            PcShortcutStore.SystemAction.DISPLAY_INTERNAL -> "PC Only"
            PcShortcutStore.SystemAction.DISPLAY_CLONE -> "Duplicate"
            PcShortcutStore.SystemAction.DISPLAY_EXTEND -> "Extend"
            PcShortcutStore.SystemAction.DISPLAY_EXTERNAL -> "2nd Screen"
            PcShortcutStore.SystemAction.WAKE_ON_LAN -> "WoL"
            PcShortcutStore.SystemAction.LOCK -> "Lock"
            PcShortcutStore.SystemAction.SLEEP -> "Sleep"
            PcShortcutStore.SystemAction.MONITOR_OFF -> "Screen Off"
            PcShortcutStore.SystemAction.REBOOT -> "Reboot"
            PcShortcutStore.SystemAction.SHUTDOWN -> "Power Off"
        }
    }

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
