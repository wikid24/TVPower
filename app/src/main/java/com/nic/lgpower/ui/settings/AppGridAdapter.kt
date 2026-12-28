package com.nic.lgpower.ui.settings

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.dp
import com.nic.lgpower.ui.views.dpf
import com.nic.lgpower.ui.views.isAlive

class AppGridAdapter(
    context: Context,
    private val maxSelected: Int = 8,
    private val onChanged: (List<DeviceApp>) -> Unit = {}
) : RecyclerView.Adapter<AppGridAdapter.VH>() {

    private val appContext: Context = context.applicationContext

    /** Set by [attachToGrid]; a long-press on a selected app hands the holder to ItemTouchHelper. */
    var onStartDrag: ((VH) -> Unit)? = null

    private val selected   = mutableListOf<DeviceApp>()
    private val unselected = mutableListOf<DeviceApp>()
    private val uiHandler  = Handler(Looper.getMainLooper())

    val selectedApps:  List<DeviceApp> get() = selected.toList()
    val selectedCount: Int get() = selected.size

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        uiHandler.removeCallbacksAndMessages(null)
        super.onDetachedFromRecyclerView(recyclerView)
    }

    /** Configures [recyclerView] as a 4-column icon grid with long-press drag-to-reorder. */
    fun attachToGrid(recyclerView: RecyclerView, spanCount: Int = 4) {
        recyclerView.adapter = this
        recyclerView.layoutManager = GridLayoutManager(recyclerView.context, spanCount)
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            0,
        ) {
            override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                val pos = vh.bindingAdapterPosition
                val drag = if (pos >= 0 && isSelected(pos)) {
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                } else {
                    0
                }
                return makeMovementFlags(drag, 0)
            }

            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val f = from.bindingAdapterPosition
                val t = to.bindingAdapterPosition
                if (f < 0 || t < 0 || t >= selectedCount) return false
                moveItem(f, t)
                return true
            }

            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh != null) {
                    vh.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    vh.itemView.animate().scaleX(1.12f).scaleY(1.12f).alpha(0.85f).setDuration(120).start()
                    // The grid sits inside a parent scroll view/sheet, which otherwise steals the drag
                    recyclerView.parent?.requestDisallowInterceptTouchEvent(true)
                }
            }

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                vh.itemView.animate().cancel()
                vh.itemView.scaleX = 1f; vh.itemView.scaleY = 1f; vh.itemView.alpha = 1f
                recyclerView.parent?.requestDisallowInterceptTouchEvent(false)
                commitOrder()
            }

            override fun isLongPressDragEnabled() = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
        })
        touchHelper.attachToRecyclerView(recyclerView)
        onStartDrag = { vh -> touchHelper.startDrag(vh) }
    }

    /** Downloads any uncached icons for [apps] in the background and rebinds each tile as it arrives. */
    fun prefetchIcons(
        apps: List<DeviceApp>,
        authHeader: String? = null,
        relativeLanOrigin: String? = null,
        isAlive: () -> Boolean,
    ) {
        apps.forEach { app ->
            val url = app.iconUrl
            if (url.isNullOrEmpty()) return@forEach
            if (AppIconCache.loadCachedIconMemoryOnly(appContext, app.id) != null) return@forEach
            AppExecutors.io {
                if (!isAlive()) return@io
                if (AppIconCache.loadCachedIcon(appContext, app.id) != null) return@io
                AppIconCache.cacheIcon(appContext, app.id, url, authHeader, relativeLanOrigin)
                uiHandler.post {
                    if (isAlive()) refreshItem(app.id)
                }
            }
        }
    }

    fun setApps(all: List<DeviceApp>, currentSelection: List<DeviceApp>) {
        val selectedIds = currentSelection.map { it.id }.toSet()
        selected.clear()
        unselected.clear()
        currentSelection.mapNotNull { s -> all.find { it.id == s.id } }.forEach { selected.add(it) }
        all.filter { it.id !in selectedIds }.forEach { unselected.add(it) }
        notifyDataSetChanged()
    }

    override fun getItemCount() = selected.size + unselected.size

    fun getApp(pos: Int): DeviceApp =
        if (pos < selected.size) selected[pos] else unselected[pos - selected.size]

    fun isSelected(pos: Int) = pos in 0 until selected.size

    /** Rebind a single item after its icon has been cached. */
    fun refreshItem(appId: String) {
        val pos = (0 until itemCount).firstOrNull { getApp(it).id == appId } ?: return
        notifyItemChanged(pos)
    }

    /** Called by ItemTouchHelper during drag: only the move, badges and saving wait for [commitOrder]. */
    fun moveItem(from: Int, to: Int) {
        val item = selected.removeAt(from)
        selected.add(to, item)
        notifyItemMoved(from, to)
    }

    /** Drag finished: renumber the badges and persist. Rebinding mid-drag made the drag stutter. */
    fun commitOrder() {
        // Payload rebind touches only the badge; a full rebind swaps holders through the
        // change animation, which flickers icons and strands a scaled holder for reuse
        notifyItemRangeChanged(0, selected.size, PAYLOAD_BADGE)
        onChanged(selected.toList())
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (PAYLOAD_BADGE in payloads) bindBadge(holder, position) else super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindBadge(holder: VH, position: Int) {
        val app = getApp(position)
        if (isSelected(position)) {
            holder.badge.visibility = View.VISIBLE
            holder.badge.text = (selected.indexOf(app) + 1).toString()
        } else {
            holder.badge.visibility = View.GONE
        }
    }

    companion object {
        private const val PAYLOAD_BADGE = "badge"
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_app_grid, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val app = getApp(position)
        val sel = isSelected(position)
        val theme = ThemeManager.getActiveTheme(appContext)

        holder.label.text = app.title
        holder.label.setTextColor(if (sel) theme.primaryText else theme.secondaryText)
        holder.icon.alpha = if (sel) 1f else 0.5f
        // A holder recycled mid drag-animation would otherwise keep the lifted look
        holder.itemView.scaleX = 1f; holder.itemView.scaleY = 1f; holder.itemView.alpha = 1f
        bindBadge(holder, position)

        val memBmp = AppIconCache.loadCachedIconMemoryOnly(appContext, app.id)
        if (memBmp != null) {
            holder.icon.setImageBitmap(IconRenderer.toCircle(memBmp, cacheKey = app.id))
        } else {
            holder.icon.setImageBitmap(
                IconRenderer.makeLetterCircle(app.title, bgColor = theme.windowBg, size = 160, textColor = theme.secondaryText)
            )
            val boundAppId = app.id
            AppExecutors.io {
                val bmp = AppIconCache.loadCachedIcon(appContext, boundAppId) ?: return@io
                val circle = IconRenderer.toCircle(bmp, cacheKey = boundAppId)
                uiHandler.post {
                    val curPos = holder.bindingAdapterPosition
                    if (curPos in 0 until itemCount && getApp(curPos).id == boundAppId) {
                        holder.icon.setImageBitmap(circle)
                    }
                }
            }
        }

        // Explicit drag start: ItemTouchHelper's own long-press detection is easily lost
        // to the scroll view this grid lives in
        holder.itemView.setOnLongClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos >= 0 && isSelected(pos)) { onStartDrag?.invoke(holder); true } else false
        }
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos < 0 || pos >= itemCount) return@setOnClickListener
            val clickedApp = getApp(pos)
            val newPos: Int
            if (isSelected(pos)) {
                selected.removeAt(pos)
                val idx = unselected.indexOfFirst { it.title.lowercase() > clickedApp.title.lowercase() }
                val insertAt = if (idx == -1) unselected.size else idx
                unselected.add(insertAt, clickedApp)
                newPos = selected.size + insertAt
            } else {
                if (selected.size >= maxSelected) {
                    Toast.makeText(appContext, appContext.getString(R.string.settings_max_shortcuts_fmt, maxSelected), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                unselected.removeAt(pos - selected.size)
                selected.add(clickedApp)
                newPos = selected.size - 1
            }
            if (pos != newPos) {
                notifyItemMoved(pos, newPos)
            }
            notifyItemChanged(newPos)
            if (selected.isNotEmpty()) {
                notifyItemRangeChanged(0, selected.size, PAYLOAD_BADGE)
            }
            onChanged(selected.toList())
        }
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val icon:  ImageView = view.findViewById(R.id.app_icon)
        val badge: TextView  = view.findViewById(R.id.app_badge)
        val label: TextView  = view.findViewById(R.id.app_label)
    }
}

/**
 * Reusable bottom sheet hosting the same [AppGridAdapter] 4-column icon grid used in Settings
 * (real circular icons, numbered 1-8 badges, and long-press drag-to-reorder).
 */
fun Activity.showAppGridPickerSheet(
    title: String,
    theme: ThemeConfig,
    allApps: List<DeviceApp>,
    selectedApps: List<DeviceApp>,
    authHeader: String? = null,
    relativeLanOrigin: String? = null,
    accentOverride: Int? = null,
    largeButtonsInitial: Boolean? = null,
    onLargeButtonsChanged: ((Boolean) -> Unit)? = null,
    onConfirmed: (List<DeviceApp>) -> Unit,
) {
    if (!isAlive()) return
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val accent = accentOverride ?: theme.btnAccentBg
    val accentFg = if (accentOverride != null) ColorUtil.contrastText(accent) else theme.btnAccentText

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.sheetSurfaceBg(theme.surfaceBg, dpf(20f))
        setPadding(dp(16), dp(12), dp(16), dp(16))
    }
    root.addView(UiKit.sheetHandle(this, ColorUtil.withAlpha(theme.secondaryText, 0x55), bottomMarginDp = 10))

    root.addView(TextView(this).apply {
        text = title
        textSize = 15.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(theme.primaryText)
        setPadding(dp(4), 0, dp(4), dp(4))
    })

    val summaryTv = TextView(this).apply {
        text = getString(R.string.settings_shortcuts_selected_fmt, selectedApps.size)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        setPadding(dp(4), 0, dp(4), dp(10))
    }
    root.addView(summaryTv)

    val grid = RecyclerView(this).apply {
        val maxH = (resources.displayMetrics.heightPixels * 0.48f).toInt().coerceAtLeast(dp(220))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            maxH,
        )
        overScrollMode = View.OVER_SCROLL_NEVER
    }
    val gridAdapter = AppGridAdapter(this) { chosen ->
        summaryTv.text = getString(R.string.settings_shortcuts_selected_fmt, chosen.size)
    }
    gridAdapter.attachToGrid(grid)
    gridAdapter.setApps(allApps, selectedApps)
    root.addView(grid)

    if (largeButtonsInitial != null && onLargeButtonsChanged != null) {
        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = UiKit.roundedBg(
                fillColor = theme.windowBg,
                radiusPx = dpf(12f),
                strokeWidthPx = dp(1),
                strokeColor = theme.btnGhostBorder,
            )
            setPadding(dp(14), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = getString(R.string.settings_shortcut_style_large_buttons)
            textSize = 14f
            setTextColor(theme.primaryText)
        })
        textCol.addView(TextView(this).apply {
            text = getString(R.string.settings_shortcut_style_large_buttons_sub)
            textSize = 11.5f
            setTextColor(theme.secondaryText)
        })
        val sw = android.widget.Switch(this).apply {
            isChecked = largeButtonsInitial
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(theme.switchTrackOn, theme.switchTrackOff),
            )
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(theme.switchThumbOn, theme.switchThumbOff),
            )
            setOnCheckedChangeListener { _, checked -> onLargeButtonsChanged(checked) }
        }
        toggleRow.addView(textCol)
        toggleRow.addView(sw)
        makeRowToggle(sw)
        root.addView(toggleRow)
    }

    val doneBtn = Button(this).apply {
        text = getString(R.string.common_done)
        isAllCaps = false
        textSize = 14.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(accentFg)
        background = UiKit.roundedBg(accent, dpf(12f))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44),
        ).apply { topMargin = dp(12) }
        setOnClickListener {
            onConfirmed(gridAdapter.selectedApps)
            dialog.dismiss()
        }
    }
    root.addView(doneBtn)

    UiKit.showBottomSheetDialog(
        dialog = dialog,
        content = root,
        heightPx = WindowManager.LayoutParams.WRAP_CONTENT,
    )
    gridAdapter.prefetchIcons(
        apps = allApps,
        authHeader = authHeader,
        relativeLanOrigin = relativeLanOrigin,
        isAlive = { isAlive() && dialog.isShowing },
    )
}

