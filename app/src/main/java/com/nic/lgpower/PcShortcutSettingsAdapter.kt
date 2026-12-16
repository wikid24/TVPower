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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

/**
 * Categorized PC shortcuts editor for [SettingsActivity].
 *
 * Displays one rounded card per [PcShortcutStore.Category] (Shortcuts, Media, Display, Power):
 * - Dragging a category header handle (or long-pressing the header) reorders the categories
 *   themselves, updating the tab order shown on the PC remote screen.
 * - Dragging a shortcut row handle (or long-pressing a row) reorders shortcuts within that
 *   category, updating the button order on the PC remote screen.
 * - Tapping a shortcut opens the edit/delete/move-category dialog; tapping `+` adds directly
 *   to that category; tapping `Shown`/`Hidden` toggles visibility on the remote.
 */
class PcShortcutSettingsAdapter(
    private val onStartCategoryDrag: (RecyclerView.ViewHolder) -> Unit,
    private val onCategoryOrderCommitted: (List<PcShortcutStore.Category>) -> Unit,
    private val onToggleCategoryVisible: (PcShortcutStore.Category, Boolean) -> Unit,
    private val onAddShortcutToCategory: (PcShortcutStore.Category) -> Unit,
    private val onEditShortcut: (PcShortcutStore.Shortcut) -> Unit,
    private val onShortcutsReordered: (PcShortcutStore.Category, List<PcShortcutStore.Shortcut>) -> Unit,
) : RecyclerView.Adapter<PcShortcutSettingsAdapter.CategoryViewHolder>() {

    data class CategorySection(
        val category: PcShortcutStore.Category,
        val visible: Boolean,
        val shortcuts: MutableList<PcShortcutStore.Shortcut>,
    )

    private val sections = mutableListOf<CategorySection>()
    private val expandedMap = HashMap<PcShortcutStore.Category, Boolean>()
    private var theme: ThemeConfig? = null

    fun setData(
        orderedCategories: List<PcShortcutStore.Category>,
        hiddenCategories: Set<PcShortcutStore.Category>,
        allShortcuts: List<PcShortcutStore.Shortcut>,
        activeTheme: ThemeConfig,
    ) {
        theme = activeTheme
        sections.clear()
        orderedCategories.forEach { cat ->
            val visible = cat !in hiddenCategories
            if (!expandedMap.containsKey(cat)) {
                expandedMap[cat] = visible
            }
            val items = allShortcuts.filter { it.category == cat }.toMutableList()
            sections.add(CategorySection(cat, visible, items))
        }
        notifyDataSetChanged()
    }

    fun moveCategory(from: Int, to: Int) {
        if (from !in sections.indices || to !in sections.indices || from == to) return
        val step = if (from < to) 1 else -1
        var i = from
        while (i != to) {
            Collections.swap(sections, i, i + step)
            i += step
        }
        notifyItemMoved(from, to)
    }

    fun commitCategoryOrder() {
        onCategoryOrderCommitted(sections.map { it.category })
    }

    override fun getItemCount(): Int = sections.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CategoryViewHolder {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(10)
            }
        }

        // ── Category header row ──────────────────────────────────────────────
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(10), dp(10))
        }

        val dragHandle = ImageView(ctx).apply {
            contentDescription = "Drag to reorder category"
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        }

        val titleView = TextView(ctx).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(4)
            }
        }

        val countBadge = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(7), dp(2), dp(7), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(7)
            }
        }

        val spacer = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }

        val visibilityPill = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(4), dp(9), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(6)
            }
        }

        val addBtn = TextView(ctx).apply {
            text = "+"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = "Add shortcut to category"
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(26)).apply {
                marginEnd = dp(6)
            }
        }

        val chevron = TextView(ctx).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(26))
        }

        header.addView(dragHandle)
        header.addView(titleView)
        header.addView(countBadge)
        header.addView(spacer)
        header.addView(visibilityPill)
        header.addView(addBtn)
        header.addView(chevron)

        // ── Divider + nested shortcuts RecyclerView ──────────────────────────
        val headerDivider = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        }

        val shortcutsRv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            isNestedScrollingEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            (itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
                ?.supportsChangeAnimations = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val emptyHint = TextView(ctx).apply {
            text = "No shortcuts in this category — tap + to add one"
            textSize = 12f
            setPadding(dp(16), dp(10), dp(16), dp(12))
            visibility = View.GONE
        }

        card.addView(header)
        card.addView(headerDivider)
        card.addView(shortcutsRv)
        card.addView(emptyHint)

        return CategoryViewHolder(
            card = card,
            header = header,
            dragHandle = dragHandle,
            titleView = titleView,
            countBadge = countBadge,
            visibilityPill = visibilityPill,
            addBtn = addBtn,
            chevron = chevron,
            headerDivider = headerDivider,
            shortcutsRv = shortcutsRv,
            emptyHint = emptyHint,
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: CategoryViewHolder, position: Int) {
        val section = sections[position]
        val activeTheme = theme ?: ThemeManager.getActiveTheme(holder.card.context)
        val d = holder.card.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val expanded = expandedMap[section.category] ?: section.visible

        // Card container styling
        holder.card.background = GradientDrawable().apply {
            cornerRadius = 12f * d
            setColor(activeTheme.surfaceBg)
            setStroke(dp(1), activeTheme.btnGhostBorder)
        }
        holder.card.alpha = if (section.visible) 1f else 0.68f

        holder.dragHandle.setImageDrawable(DragHandleDrawable(activeTheme.secondaryText, d))
        holder.dragHandle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onStartCategoryDrag(holder)
                true
            } else {
                false
            }
        }

        holder.titleView.text = section.category.label
        holder.titleView.setTextColor(activeTheme.primaryText)

        holder.countBadge.text = section.shortcuts.size.toString()
        holder.countBadge.setTextColor(activeTheme.secondaryText)
        holder.countBadge.background = GradientDrawable().apply {
            cornerRadius = 8f * d
            setColor(activeTheme.circleBtnBg)
        }

        // Show / Hide toggle pill
        holder.visibilityPill.text = if (section.visible) "Shown" else "Hidden"
        holder.visibilityPill.setTextColor(
            if (section.visible) activeTheme.btnAccentText else activeTheme.secondaryText
        )
        holder.visibilityPill.background = GradientDrawable().apply {
            cornerRadius = 10f * d
            if (section.visible) {
                setColor(activeTheme.btnAccentBg)
            } else {
                setColor(0)
                setStroke(dp(1), activeTheme.btnGhostBorder)
            }
        }
        holder.visibilityPill.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val newVisible = !section.visible
            expandedMap[section.category] = newVisible
            onToggleCategoryVisible(section.category, newVisible)
        }

        // Per-category `+` button
        holder.addBtn.setTextColor(activeTheme.btnAccentBg)
        holder.addBtn.background = GradientDrawable().apply {
            cornerRadius = 8f * d
            setColor(0)
            setStroke(dp(1), activeTheme.btnGhostBorder)
        }
        holder.addBtn.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            expandedMap[section.category] = true
            onAddShortcutToCategory(section.category)
        }

        holder.chevron.text = if (expanded) "▴" else "▾"
        holder.chevron.setTextColor(activeTheme.secondaryText)

        holder.header.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos in sections.indices) {
                val cat = sections[pos].category
                expandedMap[cat] = !(expandedMap[cat] ?: sections[pos].visible)
                notifyItemChanged(pos)
            }
        }
        holder.header.setOnLongClickListener {
            onStartCategoryDrag(holder)
            true
        }

        holder.headerDivider.setBackgroundColor(activeTheme.btnGhostBorder)
        holder.emptyHint.setTextColor(activeTheme.secondaryText)

        if (expanded) {
            holder.headerDivider.visibility = View.VISIBLE
            if (section.shortcuts.isEmpty()) {
                holder.shortcutsRv.visibility = View.GONE
                holder.emptyHint.visibility = View.VISIBLE
            } else {
                holder.shortcutsRv.visibility = View.VISIBLE
                holder.emptyHint.visibility = View.GONE
                holder.bindShortcuts(
                    category = section.category,
                    items = section.shortcuts,
                    activeTheme = activeTheme,
                    onEdit = onEditShortcut,
                    onReordered = onShortcutsReordered,
                )
            }
        } else {
            holder.headerDivider.visibility = View.GONE
            holder.shortcutsRv.visibility = View.GONE
            holder.emptyHint.visibility = View.GONE
        }
    }

    class CategoryViewHolder(
        val card: LinearLayout,
        val header: LinearLayout,
        val dragHandle: ImageView,
        val titleView: TextView,
        val countBadge: TextView,
        val visibilityPill: TextView,
        val addBtn: TextView,
        val chevron: TextView,
        val headerDivider: View,
        val shortcutsRv: RecyclerView,
        val emptyHint: TextView,
    ) : RecyclerView.ViewHolder(card) {

        private var innerAdapter: ShortcutItemsAdapter? = null
        private var innerHelper: ItemTouchHelper? = null

        fun bindShortcuts(
            category: PcShortcutStore.Category,
            items: MutableList<PcShortcutStore.Shortcut>,
            activeTheme: ThemeConfig,
            onEdit: (PcShortcutStore.Shortcut) -> Unit,
            onReordered: (PcShortcutStore.Category, List<PcShortcutStore.Shortcut>) -> Unit,
        ) {
            var adapter = innerAdapter
            if (adapter == null) {
                lateinit var helper: ItemTouchHelper
                adapter = ShortcutItemsAdapter(
                    onStartDrag = { vh -> helper.startDrag(vh) },
                    onClick = { item -> onEdit(item) },
                )
                helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN,
                    0,
                ) {
                    override fun onMove(
                        rv: RecyclerView,
                        from: RecyclerView.ViewHolder,
                        to: RecyclerView.ViewHolder,
                    ): Boolean {
                        val f = from.bindingAdapterPosition
                        val t = to.bindingAdapterPosition
                        if (f < 0 || t < 0) return false
                        adapter.moveItem(f, t)
                        return true
                    }

                    override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                        super.onSelectedChanged(vh, actionState)
                        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh != null) {
                            vh.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            vh.itemView.animate().scaleX(1.02f).scaleY(1.02f).alpha(0.9f)
                                .setDuration(100).start()
                            shortcutsRv.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }

                    override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                        super.clearView(rv, vh)
                        vh.itemView.animate().cancel()
                        vh.itemView.scaleX = 1f
                        vh.itemView.scaleY = 1f
                        vh.itemView.alpha = 1f
                        shortcutsRv.parent?.requestDisallowInterceptTouchEvent(false)
                        adapter.currentCategory?.let { cat ->
                            onReordered(cat, adapter.currentItems())
                        }
                    }

                    override fun isLongPressDragEnabled() = false
                    override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
                })
                shortcutsRv.adapter = adapter
                helper.attachToRecyclerView(shortcutsRv)
                innerAdapter = adapter
                innerHelper = helper
            }
            adapter.setItems(category, items, activeTheme)
        }
    }

    private class ShortcutItemsAdapter(
        private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
        private val onClick: (PcShortcutStore.Shortcut) -> Unit,
    ) : RecyclerView.Adapter<ShortcutItemsAdapter.ShortcutViewHolder>() {

        var currentCategory: PcShortcutStore.Category? = null
            private set
        private var items: MutableList<PcShortcutStore.Shortcut> = mutableListOf()
        private var theme: ThemeConfig? = null

        fun setItems(
            category: PcShortcutStore.Category,
            list: MutableList<PcShortcutStore.Shortcut>,
            activeTheme: ThemeConfig,
        ) {
            currentCategory = category
            items = list
            theme = activeTheme
            notifyDataSetChanged()
        }

        fun moveItem(from: Int, to: Int) {
            if (from !in items.indices || to !in items.indices || from == to) return
            val step = if (from < to) 1 else -1
            var i = from
            while (i != to) {
                Collections.swap(items, i, i + step)
                i += step
            }
            notifyItemMoved(from, to)
        }

        fun currentItems(): List<PcShortcutStore.Shortcut> = items.toList()

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ShortcutViewHolder {
            val ctx = parent.context
            val d = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()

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
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }

            val handle = ImageView(ctx).apply {
                contentDescription = "Drag to reorder shortcut"
                scaleType = ImageView.ScaleType.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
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
            row.addView(textCol)
            row.addView(editHint)

            val divider = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1),
                ).apply {
                    marginStart = dp(48)
                }
            }

            container.addView(row)
            container.addView(divider)

            return ShortcutViewHolder(container, row, handle, labelView, specView, editHint, divider)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: ShortcutViewHolder, position: Int) {
            val item = items[position]
            val activeTheme = theme ?: ThemeManager.getActiveTheme(holder.container.context)
            val d = holder.container.resources.displayMetrics.density

            val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
            val isDanger = sys == PcShortcutStore.SystemAction.SHUTDOWN ||
                sys == PcShortcutStore.SystemAction.REBOOT
            val isWol = sys == PcShortcutStore.SystemAction.WAKE_ON_LAN

            holder.handle.setImageDrawable(DragHandleDrawable(activeTheme.secondaryText, d))
            holder.handle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    onStartDrag(holder)
                    true
                } else {
                    false
                }
            }

            holder.labelView.text = item.label
            holder.labelView.setTextColor(
                when {
                    isDanger -> 0xFFFF6B6B.toInt()
                    isWol -> 0xFF34C759.toInt()
                    else -> activeTheme.primaryText
                }
            )

            val subtitle = PcShortcutStore.displaySubtitleFor(item.spec)
            holder.specView.text = subtitle
            holder.specView.setTextColor(activeTheme.secondaryText)
            holder.specView.visibility =
                if (subtitle.equals(item.label, ignoreCase = true)) View.GONE else View.VISIBLE

            holder.editHint.setTextColor(activeTheme.secondaryText)

            holder.divider.setBackgroundColor(activeTheme.btnGhostBorder)
            holder.divider.alpha = 0.45f
            holder.divider.visibility = if (position < items.lastIndex) View.VISIBLE else View.GONE

            holder.row.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos in items.indices) onClick(items[pos])
            }
            holder.row.setOnLongClickListener {
                onStartDrag(holder)
                true
            }
        }

        class ShortcutViewHolder(
            val container: LinearLayout,
            val row: LinearLayout,
            val handle: ImageView,
            val labelView: TextView,
            val specView: TextView,
            val editHint: TextView,
            val divider: View,
        ) : RecyclerView.ViewHolder(container)
    }

    /** Crisp 3-bar drag grip icon rendered directly on Canvas (no bitmap or XML drawable needed). */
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
