package com.nic.lgpower.ui.main

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.nic.lgpower.R
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager

/**
 * Top device quick-switch pill bar rendering and fast-path active-pill restyling
 * extracted from [MainActivity].
 */
internal fun MainActivity.styleQuickSwitchPill(
    pill: TextView,
    dev: TvStore.Tv,
    selected: Boolean,
    theme: ThemeConfig,
    d: Float,
) {
    val isWifiPc = TvStore.isWifiPc(dev)
    val isBtPc = TvStore.isBtPc(dev)
    val isSmartHome = TvStore.isSmartHome(dev)
    val devAccent = TvStore.effectiveAccent(dev)
    val selectedBg = devAccent ?: theme.btnAccentBg
    val selectedFg = if (devAccent != null) ColorUtil.contrastText(devAccent) else theme.btnAccentText
    val fgColor = if (selected) selectedFg else theme.secondaryText
    pill.setTextColor(fgColor)
    pill.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)

    when {
        isSmartHome -> {
            val iconTint = when {
                selected -> selectedFg
                devAccent != null -> devAccent
                else -> ColorUtil.warningText(theme.surfaceBg)
            }
            val existing = pill.compoundDrawablesRelative[0]
            val dr = existing ?: ContextCompat.getDrawable(this, R.drawable.ic_lightbulb)?.mutate()?.also {
                it.setBounds(0, 0, (13 * d).toInt(), (13 * d).toInt())
            }
            dr?.setTint(iconTint)
            if (existing == null) {
                pill.setCompoundDrawablesRelative(dr, null, null, null)
                pill.compoundDrawablePadding = (5 * d).toInt()
            }
        }
        isWifiPc || isBtPc -> {
            val iconRes = if (isWifiPc) R.drawable.ic_transport_wifi else R.drawable.ic_transport_bluetooth
            val pillBg = if (selected) selectedBg else theme.surfaceBg
            val iconTint = ColorUtil.pcTransportIconTint(isWifi = isWifiPc, bgColor = pillBg)
            val existing = pill.compoundDrawablesRelative[0]
            val dr = existing ?: ContextCompat.getDrawable(this, iconRes)?.mutate()?.also {
                it.setBounds(0, 0, (13 * d).toInt(), (13 * d).toInt())
            }
            dr?.setTint(iconTint)
            if (existing == null) {
                pill.setCompoundDrawablesRelative(dr, null, null, null)
                pill.compoundDrawablePadding = (5 * d).toInt()
            }
        }
        !selected && devAccent != null -> {
            val dotSize = (7 * d).toInt().coerceAtLeast(6)
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(devAccent)
                setBounds(0, 0, dotSize, dotSize)
            }
            pill.setCompoundDrawablesRelative(dot, null, null, null)
            pill.compoundDrawablePadding = (6 * d).toInt()
        }
        else -> {
            if (pill.compoundDrawablesRelative[0] != null) {
                pill.setCompoundDrawablesRelative(null, null, null, null)
            }
        }
    }

    val bg = (pill.background as? GradientDrawable) ?: GradientDrawable().also {
        it.cornerRadius = 14 * d
        pill.background = it
    }
    bg.setColor(if (selected) selectedBg else theme.surfaceBg)
    if (selected) {
        pill.foreground = null
        pill.setOnClickListener(null)
    } else {
        com.nic.lgpower.ui.views.UiKit.applyRipple(pill, theme, radiusDp = 14f)
        pill.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            hideActiveSoftKeyboard()
            switchActiveDeviceInPlace(dev.id)
        }
    }
}

internal fun MainActivity.refreshQuickSwitch() {
    val scroll = findViewById<HorizontalScrollView>(R.id.device_quick_switch_scroll)
    val container = findViewById<LinearLayout>(R.id.device_quick_switch)
    val allDevices = TvStore.list(appPrefs)
    val devices = TvStore.visibleInPills(allDevices)
    if (allDevices.size <= 1 || devices.isEmpty()) {
        scroll.visibility = View.GONE
        renderedPillStructureSig = ""
        renderedPillActiveId = null
        pillViewsById.clear()
        pillDevicesById.clear()
        return
    }
    scroll.visibility = View.VISIBLE
    val activeId = TvStore.activeId(appPrefs)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val baseSig = ThemeManager.getActiveBaseThemeSignature(this)
    val structSig = buildString {
        append(baseSig)
        devices.forEach { dev ->
            append('|').append(dev.id).append(':').append(dev.name)
                .append(':').append(dev.type).append(':').append(dev.accentColor)
        }
    }

    // Fast path: pill bar structure & theme unchanged — only restyle the 2 pills that changed!
    if (structSig == renderedPillStructureSig && pillViewsById.size == devices.size) {
        val prevId = renderedPillActiveId
        if (prevId != activeId) {
            if (prevId != null) {
                val prevPill = pillViewsById[prevId]
                val prevDev = pillDevicesById[prevId]
                if (prevPill != null && prevDev != null) {
                    styleQuickSwitchPill(prevPill, prevDev, selected = false, theme = theme, d = d)
                }
            }
            if (activeId != null) {
                val newPill = pillViewsById[activeId]
                val newDev = pillDevicesById[activeId]
                if (newPill != null && newDev != null) {
                    styleQuickSwitchPill(newPill, newDev, selected = true, theme = theme, d = d)
                }
            }
            renderedPillActiveId = activeId
        }
        activeId?.let { pillViewsById[it] }?.let { target ->
            val visLeft = scroll.scrollX
            val visRight = visLeft + scroll.width
            if (scroll.width > 0 && (target.left < visLeft || target.right > visRight)) {
                val targetCenter = (target.left + target.right) / 2
                val scrollTarget = (targetCenter - scroll.width / 2).coerceAtLeast(0)
                scroll.smoothScrollTo(scrollTarget, 0)
            }
        }
        return
    }

    container.removeAllViews()
    pillViewsById.clear()
    pillDevicesById.clear()
    renderedPillStructureSig = structSig
    renderedPillActiveId = activeId
    var selectedPill: View? = null
    devices.forEachIndexed { idx, dev ->
        val selected = dev.id == activeId
        val pill = TextView(this).apply {
            text = dev.name
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (172 * d).toInt()
            gravity = Gravity.CENTER_VERTICAL
            setPadding((11 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
            isClickable = true
            isFocusable = true
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                hideActiveSoftKeyboard()
                showTvActions(dev.id)
                true
            }
        }
        styleQuickSwitchPill(pill, dev, selected, theme, d)
        pillViewsById[dev.id] = pill
        pillDevicesById[dev.id] = dev
        if (selected) selectedPill = pill
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        if (idx > 0) lp.marginStart = (8 * d).toInt()
        container.addView(pill, lp)
    }
    val animateScroll = scroll.visibility == View.VISIBLE && scroll.width > 0 && renderedPillActiveId != null
    selectedPill?.let { target ->
        var scrolled = false
        val scrollToSelected = {
            if (!scrolled && !isFinishing && !isDestroyed && target.isAttachedToWindow && target.parent === container && scroll.width > 0 && target.width > 0) {
                scrolled = true
                val maxScroll = (container.width - scroll.width + scroll.paddingLeft + scroll.paddingRight).coerceAtLeast(0)
                val targetCenter = (target.left + target.right) / 2
                val scrollTarget = (targetCenter - scroll.width / 2).coerceIn(0, maxScroll)
                if (animateScroll) scroll.smoothScrollTo(scrollTarget, 0) else scroll.scrollTo(scrollTarget, 0)
            }
        }
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
            ) {
                if (scroll.width <= 0 || target.width <= 0) return
                v.removeOnLayoutChangeListener(this)
                scroll.post { scrollToSelected() }
            }
        }
        target.addOnLayoutChangeListener(listener)
        scroll.post {
            if (!scrolled && scroll.width > 0 && target.width > 0 && target.isAttachedToWindow && target.parent === container) {
                target.removeOnLayoutChangeListener(listener)
                scrollToSelected()
            }
        }
    }
}
