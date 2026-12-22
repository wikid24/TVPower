package com.nic.lgpower.ui.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppIconCache
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeManager

class AppGridAdapter(
    context: Context,
    private val maxSelected: Int = 8,
    private val onChanged: (List<DeviceApp>) -> Unit = {}
) : RecyclerView.Adapter<AppGridAdapter.VH>() {

    private val appContext: Context = context.applicationContext

    /** Set by the activity; a long-press on a selected app hands the holder to ItemTouchHelper. */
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

        holder.label.text = app.title
        holder.icon.alpha = if (sel) 1f else 0.5f
        // A holder recycled mid drag-animation would otherwise keep the lifted look
        holder.itemView.scaleX = 1f; holder.itemView.scaleY = 1f; holder.itemView.alpha = 1f
        bindBadge(holder, position)

        val memBmp = AppIconCache.loadCachedIconMemoryOnly(appContext, app.id)
        if (memBmp != null) {
            holder.icon.setImageBitmap(IconRenderer.toCircle(memBmp, cacheKey = app.id))
        } else {
            val theme = ThemeManager.getActiveTheme(appContext)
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
