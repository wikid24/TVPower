package com.nic.lgpower.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * Reorderable RecyclerView adapter for saved devices in [SettingsActivity], with 1-tap
 * show/hide toggles for the top device pill strip.
 */
internal class DeviceOrderAdapter(
    private val context: Context,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
    private val onClick: (TvStore.Tv) -> Unit,
    private val onTogglePillVisibility: (TvStore.Tv) -> Unit,
    private val onOrderChanged: (List<String>) -> Unit,
) : RecyclerView.Adapter<DeviceOrderAdapter.Holder>() {

    private val items = ArrayList<TvStore.Tv>()
    private var activeId: String? = null
    private var theme: ThemeConfig = ThemeManager.getActiveTheme(context)
    private var orderDirty = false

    inner class Holder(
        val container: LinearLayout,
        val row: LinearLayout,
        val handle: TextView,
        val badge: ImageView,
        val title: TextView,
        val subtitle: TextView,
        val inUse: TextView,
        val pillEye: ImageButton,
        val chevron: ImageView,
        val divider: View,
    ) : RecyclerView.ViewHolder(container)

    @SuppressLint("NotifyDataSetChanged")
    fun submit(devices: List<TvStore.Tv>, activeId: String?, theme: ThemeConfig) {
        this.items.clear()
        this.items.addAll(devices)
        this.activeId = activeId
        this.theme = theme
        this.orderDirty = false
        notifyDataSetChanged()
    }

    fun moveItem(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices) return
        val moved = items.removeAt(from)
        items.add(to, moved)
        orderDirty = true
        notifyItemMoved(from, to)
    }

    fun commitOrder() {
        if (!orderDirty) return
        orderDirty = false
        onOrderChanged(items.map { it.id })
    }

    override fun getItemCount(): Int = items.size

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val d = context.resources.displayMetrics.density
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT,
            )
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (56 * d).toInt()
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            isClickable = true
            isFocusable = true
            val out = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
            setBackgroundResource(out.resourceId)
        }
        val handle = TextView(context).apply {
            text = "≡"
            textSize = 20f
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.settings_drag_reorder_desc)
            layoutParams = LinearLayout.LayoutParams(
                (32 * d).toInt(),
                LinearLayout.LayoutParams.MATCH_PARENT,
            ).also { it.marginEnd = (4 * d).toInt() }
        }
        val badge = ImageView(context).apply {
            val pad = (6 * d).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                (28 * d).toInt(),
                (28 * d).toInt(),
            ).also { it.marginEnd = (12 * d).toInt() }
        }
        val title = TextView(context).apply { textSize = 15f }
        val subtitle = TextView(context).apply { textSize = 12f }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            addView(title)
            addView(subtitle)
        }
        val inUse = TextView(context).apply {
            text = context.getString(R.string.settings_device_in_use)
            textSize = 12f
            setPadding(0, 0, (4 * d).toInt(), 0)
        }
        val pillEye = ImageButton(context).apply {
            val pad = (14 * d).toInt()
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = null
            layoutParams = LinearLayout.LayoutParams(
                (48 * d).toInt(),
                (48 * d).toInt(),
            )
        }
        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            layoutParams = LinearLayout.LayoutParams((16 * d).toInt(), (16 * d).toInt())
        }
        row.addView(handle)
        row.addView(badge)
        row.addView(textCol)
        row.addView(inUse)
        row.addView(pillEye)
        row.addView(chevron)
        val divider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                1,
            ).also { it.marginStart = (16 * d).toInt() }
        }
        container.addView(row)
        container.addView(divider)
        val vh = Holder(container, row, handle, badge, title, subtitle, inUse, pillEye, chevron, divider)
        handle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && items.size > 1) {
                onStartDrag(vh)
                true
            } else {
                false
            }
        }
        return vh
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val tv = items[position]
        val d = context.resources.displayMetrics.density
        val isBtPc = TvStore.isBtPc(tv)
        val isWifiPc = TvStore.isWifiPc(tv)
        val isSmartHome = TvStore.isSmartHome(tv)
        val showHandle = items.size > 1
        holder.handle.visibility = if (showHandle) View.VISIBLE else View.GONE
        holder.handle.setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xAA))
        val vPad = (8 * d).toInt()
        holder.row.setPadding(
            if (showHandle) (8 * d).toInt() else (16 * d).toInt(),
            vPad,
            (12 * d).toInt(),
            vPad,
        )

        val devAccent = TvStore.effectiveAccent(tv)
        val badgeTint = devAccent ?: when {
            isSmartHome -> ColorUtil.warningText(theme.surfaceBg)
            isWifiPc -> ColorUtil.pcTransportIconTint(true, theme.surfaceBg)
            isBtPc -> ColorUtil.pcTransportIconTint(false, theme.surfaceBg)
            else -> theme.secondaryText
        }
        holder.badge.setImageResource(
            when {
                isSmartHome -> R.drawable.ic_lightbulb
                isBtPc -> R.drawable.ic_transport_bluetooth
                else -> R.drawable.ic_transport_wifi
            }
        )
        holder.badge.imageTintList = ColorStateList.valueOf(badgeTint)
        holder.badge.background = GradientDrawable().apply {
            cornerRadius = 8f * d
            setColor(ColorUtil.withAlpha(badgeTint, 0x26))
        }

        holder.title.text = tv.name
        holder.title.setTextColor(theme.primaryText)
        val kind = DeviceCapabilities.forDevice(tv).displayLabel
        val parts = buildList {
            add(kind)
            if (tv.ip.isNotBlank() && !isSmartHome) add(tv.ip)
            tv.themeId?.let { ThemeManager.getThemeById(context, it)?.name }?.let { add(it) }
            if (tv.hiddenFromPills) add(context.getString(R.string.device_hidden_from_bar))
        }
        holder.subtitle.text = parts.joinToString(" · ")
        holder.subtitle.setTextColor(theme.secondaryText)

        holder.inUse.visibility = if (tv.id == activeId) View.VISIBLE else View.GONE
        holder.inUse.setTextColor(devAccent ?: theme.btnAccentBg)

        holder.pillEye.visibility = if (items.size > 1) View.VISIBLE else View.GONE
        holder.pillEye.setImageResource(
            if (tv.hiddenFromPills) R.drawable.ic_visibility_off else R.drawable.ic_visibility
        )
        val eyeTint = if (tv.hiddenFromPills) {
            ColorUtil.withAlpha(theme.secondaryText, 0x77)
        } else {
            devAccent ?: theme.secondaryText
        }
        holder.pillEye.imageTintList = ColorStateList.valueOf(eyeTint)
        holder.pillEye.contentDescription = context.getString(
            if (tv.hiddenFromPills) R.string.device_hidden_from_bar_desc else R.string.device_shown_on_bar_desc,
        )
        holder.pillEye.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onTogglePillVisibility(tv)
        }

        holder.chevron.imageTintList = ColorStateList.valueOf(
            if (theme.statusBarLightIcons) 0xFF555555.toInt() else 0xFFAAAAAA.toInt()
        )
        holder.divider.setBackgroundColor(theme.divider)
        holder.row.setOnClickListener { onClick(tv) }
    }
}
