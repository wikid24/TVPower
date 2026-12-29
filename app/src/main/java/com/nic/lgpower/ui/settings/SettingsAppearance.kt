package com.nic.lgpower.ui.settings

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import android.app.AlertDialog
import com.nic.lgpower.R
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.theme.showColorPicker
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.showPickerSheet

internal fun SettingsActivity.refreshThemeLabel() {
    val themes = ThemeManager.listThemes(this)
    val globalId = ThemeManager.getGlobalThemeId(this)
    findViewById<TextView>(R.id.tv_current_theme).text =
        themes.firstOrNull { it.id == globalId }?.name ?: getString(R.string.settings_theme_dark)
}

internal fun SettingsActivity.refreshLanguageLabel() {
    findViewById<TextView>(R.id.tv_current_language)?.text =
        com.nic.lgpower.core.AppLocaleManager.displayLabel(this)
}

internal fun SettingsActivity.openLanguagePicker() {
    val current = com.nic.lgpower.core.AppLocaleManager.getSelectedTag(this)
    val items = buildList {
        add(
            Triple(
                com.nic.lgpower.core.AppLocaleManager.TAG_SYSTEM,
                getString(R.string.settings_language_system),
                current.isEmpty(),
            ),
        )
        com.nic.lgpower.core.AppLocaleManager.SUPPORTED_LANGUAGES.forEach { lang ->
            add(Triple(lang.tag, lang.nativeName, current.equals(lang.tag, ignoreCase = true)))
        }
    }
    showPickerSheet(getString(R.string.settings_language), items) { chosenTag ->
        com.nic.lgpower.core.AppLocaleManager.setSelectedTag(this, chosenTag)
        refreshLanguageLabel()
    }
}

internal fun SettingsActivity.refreshDeviceProfileSwitcher() {
    val devices = TvStore.list(prefs)
    val scroll = findViewById<android.widget.HorizontalScrollView>(R.id.settings_device_switcher_scroll) ?: return
    val strip = findViewById<android.widget.LinearLayout>(R.id.settings_device_switcher) ?: return
    val active = TvStore.active(prefs)
    val showForPage = hubController.currentPage == SettingsPage.HUB || hubController.currentPage.deviceScoped
    if (active == null || devices.size <= 1 || !showForPage) {
        scroll.visibility = View.GONE
        return
    }
    val animateScroll = scroll.visibility == View.VISIBLE && scroll.width > 0
    scroll.visibility = View.VISIBLE
    strip.removeAllViews()
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()
    var selectedPill: View? = null
    devices.forEachIndexed { idx, dev ->
        val selected = dev.id == active.id
        val isWifiPc = TvStore.isWifiPc(dev)
        val isBtPc = TvStore.isBtPc(dev)
        val isSmartHome = TvStore.isSmartHome(dev)
        val devAccent = TvStore.effectiveAccent(dev)
        val selectedBg = devAccent ?: theme.btnAccentBg
        val selectedFg = if (devAccent != null) ColorUtil.contrastText(devAccent) else theme.btnAccentText
        val pill = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(11f), dp(7f), dp(12f), dp(7f))
            isClickable = !selected
            isFocusable = !selected
            background = GradientDrawable().apply {
                cornerRadius = 15f * d
                setColor(if (selected) selectedBg else theme.surfaceBg)
                if (!selected) setStroke(dp(1f), theme.btnGhostBorder)
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { if (idx > 0) it.marginStart = dp(8f) }
        }
        when {
            isSmartHome -> {
                val iconTint = when {
                    selected -> selectedFg
                    devAccent != null -> devAccent
                    else -> 0xFFF59E0B.toInt()
                }
                pill.addView(android.widget.ImageView(this).apply {
                    setImageResource(R.drawable.ic_lightbulb)
                    imageTintList = ColorStateList.valueOf(iconTint)
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(13f), dp(13f)).also {
                        it.marginEnd = dp(5f)
                    }
                })
            }
            isWifiPc || isBtPc -> {
                val iconRes = if (isWifiPc) R.drawable.ic_transport_wifi else R.drawable.ic_transport_bluetooth
                val pillBg = if (selected) selectedBg else theme.surfaceBg
                val iconTint = ColorUtil.pcTransportIconTint(isWifi = isWifiPc, bgColor = pillBg)
                pill.addView(android.widget.ImageView(this).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(iconTint)
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(13f), dp(13f)).also {
                        it.marginEnd = dp(5f)
                    }
                })
            }
            !selected && devAccent != null -> {
                pill.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(devAccent)
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(8f), dp(8f)).also {
                        it.marginEnd = dp(6f)
                    }
                })
            }
        }
        pill.addView(TextView(this).apply {
            text = dev.name
            textSize = 13f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            setTextColor(if (selected) selectedFg else theme.secondaryText)
        })
        if (!selected) {
            pill.setOnClickListener {
                TvStore.switchTo(prefs, dev.id)
                QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
                refreshSettingsInPlace()
            }
        } else {
            selectedPill = pill
        }
        strip.addView(pill)
    }
    selectedPill?.let { target ->
        var scrolled = false
        val scrollToSelected = {
            if (!scrolled && !isFinishing && !isDestroyed && target.isAttachedToWindow && target.parent === strip && scroll.width > 0 && target.width > 0) {
                scrolled = true
                val maxScroll = (strip.width - scroll.width + scroll.paddingLeft + scroll.paddingRight).coerceAtLeast(0)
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
            if (!scrolled && scroll.width > 0 && target.width > 0 && target.isAttachedToWindow && target.parent === strip) {
                target.removeOnLayoutChangeListener(listener)
                scrollToSelected()
            }
        }
    }
}

internal fun SettingsActivity.refreshDeviceAppearanceRows() {
    val active = TvStore.active(prefs) ?: return
    val themes = ThemeManager.listThemes(this)
    val globalId = ThemeManager.getGlobalThemeId(this)
    val globalName = themes.firstOrNull { it.id == globalId }?.name ?: getString(R.string.settings_theme_dark)
    val overrideName = active.themeId?.let { id -> themes.firstOrNull { it.id == id }?.name }
    findViewById<TextView>(R.id.tv_device_theme_settings_value)?.text =
        overrideName ?: getString(R.string.settings_follow_app_theme_fmt, globalName)

    val dot = findViewById<View>(R.id.view_device_accent_dot) ?: return
    val label = findViewById<TextView>(R.id.tv_device_accent_summary) ?: return
    val activeAccent = TvStore.effectiveAccent(active)
    if (activeAccent != null) {
        dot.visibility = View.VISIBLE
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(activeAccent)
        }
        label.text = TvStore.ACCENT_SWATCHES.firstOrNull { it.second == activeAccent }?.first
            ?: ColorUtil.toHex(activeAccent)
    } else {
        dot.visibility = View.GONE
        label.text = getString(R.string.common_off)
    }
}

internal fun SettingsActivity.openActiveDeviceThemePicker() {
    val active = TvStore.active(prefs) ?: return
    val themes = ThemeManager.listThemes(this)
    val globalId = ThemeManager.getGlobalThemeId(this)
    val globalName = themes.firstOrNull { it.id == globalId }?.name ?: getString(R.string.settings_theme_dark)
    val items = buildList {
        add(Triple("__follow", getString(R.string.settings_follow_app_theme_fmt, globalName), active.themeId.isNullOrBlank()))
        themes.forEach { t -> add(Triple(t.id, t.name, t.id == active.themeId)) }
    }
    showPickerSheet(getString(R.string.settings_device_theme_title_fmt, active.name), items) { picked ->
        val newThemeId = if (picked == "__follow") null else picked
        TvStore.updateAppearance(prefs, active.id, active.accentColor, newThemeId)
        refreshSettingsInPlace()
    }
}

internal fun SettingsActivity.refreshDeviceAccentSummary() {
    refreshDeviceAppearanceRows()
    refreshDeviceProfileSwitcher()
}

internal fun SettingsActivity.openDeviceAccentDialog() {
    val devices = TvStore.list(prefs)
    if (devices.isEmpty()) {
        Toast.makeText(this, getString(R.string.settings_add_device_accent_first), Toast.LENGTH_SHORT).show()
        return
    }
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()

    var selectedDeviceId = TvStore.activeId(prefs)?.takeIf { id -> devices.any { it.id == id } }
        ?: devices.first().id

    val dialog = android.app.Dialog(this)
    dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

    val root = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        setPadding(dp(20f), dp(20f), dp(20f), dp(16f))
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 22f * d
        }
        layoutParams = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    root.addView(TextView(this).apply {
        text = getString(R.string.settings_device_accent_colors)
        textSize = 18f
        setTypeface(null, android.graphics.Typeface.BOLD)
        setTextColor(theme.primaryText)
    })
    root.addView(TextView(this).apply {
        text = getString(R.string.settings_device_accent_colors_sub)
        textSize = 12.5f
        setTextColor(theme.secondaryText)
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(4f) }
    })

    val deviceTabsScroll = android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(14f) }
    }
    val deviceTabs = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
    }
    deviceTabsScroll.addView(deviceTabs)
    root.addView(deviceTabsScroll)

    val modesRow = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(14f) }
    }
    root.addView(modesRow)

    val swatchGrid = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.topMargin = dp(12f) }
    }
    root.addView(swatchGrid)

    lateinit var renderContent: () -> Unit
    renderContent = {
        val latestDevices = TvStore.list(prefs)
        val currentDev = latestDevices.firstOrNull { it.id == selectedDeviceId } ?: latestDevices.first()
        selectedDeviceId = currentDev.id
        val effective = TvStore.effectiveAccent(currentDev)
        val suggested = TvStore.defaultAccentForType(currentDev.type)

        deviceTabs.removeAllViews()
        latestDevices.forEachIndexed { idx, dev ->
            val activeTab = dev.id == selectedDeviceId
            val devColor = TvStore.effectiveAccent(dev)
            val tab = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(11f), dp(6f), dp(12f), dp(6f))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(
                        when {
                            activeTab && devColor != null -> devColor
                            activeTab -> theme.btnAccentBg
                            else -> ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.08f)
                        }
                    )
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { if (idx > 0) it.marginStart = dp(8f) }
            }
            if (!activeTab && devColor != null) {
                tab.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(devColor)
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(8f), dp(8f)).also {
                        it.marginEnd = dp(6f)
                    }
                })
            }
            tab.addView(TextView(this).apply {
                text = dev.name
                textSize = 12.5f
                maxLines = 1
                setTypeface(null, if (activeTab) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(
                    when {
                        activeTab && devColor != null -> ColorUtil.contrastText(devColor)
                        activeTab -> theme.btnAccentText
                        else -> theme.secondaryText
                    }
                )
            })
            tab.setOnClickListener {
                selectedDeviceId = dev.id
                renderContent()
            }
            deviceTabs.addView(tab)
        }

        fun applyColor(color: Int?) {
            TvStore.updateAppearance(prefs, currentDev.id, color, currentDev.themeId)
            refreshTvRows()
            refreshDeviceAccentSummary()
            renderContent()
            com.nic.lgpower.quickaccess.QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
        }

        modesRow.removeAllViews()
        fun modeBtn(label: String, dotColor: Int?, selected: Boolean, onClick: () -> Unit): View {
            val chip = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                isClickable = true
                isFocusable = true
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(
                        if (selected) ColorUtil.mix(theme.surfaceBg, dotColor ?: theme.btnAccentBg, 0.22f)
                        else ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.06f)
                    )
                    setStroke(
                        dp(if (selected) 1.5f else 1f),
                        if (selected) (dotColor ?: theme.btnAccentBg) else theme.btnGhostBorder,
                    )
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            if (dotColor != null) {
                chip.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(dotColor)
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(12f), dp(12f)).also {
                        it.marginEnd = dp(6f)
                    }
                })
            }
            chip.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (selected) theme.primaryText else theme.secondaryText)
            })
            chip.setOnClickListener { onClick() }
            return chip
        }
        modesRow.addView(modeBtn(getString(R.string.settings_accent_off_default), null, effective == null) { applyColor(null) })
        modesRow.addView(View(this).apply { layoutParams = android.widget.LinearLayout.LayoutParams(dp(10f), 1) })
        modesRow.addView(modeBtn(getString(R.string.settings_accent_suggested), suggested, effective == suggested) { applyColor(suggested) })

        swatchGrid.removeAllViews()
        TvStore.ACCENT_SWATCHES.chunked(5).forEachIndexed { rowIdx, chunk ->
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also { if (rowIdx > 0) it.topMargin = dp(10f) }
            }
            chunk.forEach { (name, color) ->
                val chosen = effective == color
                val cell = android.widget.FrameLayout(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, dp(40f), 1f)
                    isClickable = true
                    isFocusable = true
                    contentDescription = name
                }
                val circle = TextView(this).apply {
                    text = if (chosen) "✓" else ""
                    textSize = 15f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(ColorUtil.contrastText(color))
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                        if (chosen) setStroke(dp(2.5f), theme.primaryText)
                    }
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        dp(34f), dp(34f), android.view.Gravity.CENTER
                    )
                }
                cell.addView(circle)
                cell.setOnClickListener { applyColor(color) }
                row.addView(cell)
            }
            swatchGrid.addView(row)
        }

        val customColor = effective?.takeIf { c -> TvStore.ACCENT_SWATCHES.none { it.second == c } }
        val customRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            isClickable = true
            isFocusable = true
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(ColorUtil.mix(theme.surfaceBg, theme.primaryText, 0.06f))
                if (customColor != null) setStroke(dp(1.5f), customColor)
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).also { it.topMargin = dp(12f) }
        }
        customRow.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(effective ?: suggested)
                setStroke(dp(1f), ColorUtil.withAlpha(theme.primaryText, 0x33))
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(18f), dp(18f))
        })
        customRow.addView(TextView(this).apply {
            text = if (customColor != null) getString(R.string.settings_custom_color_fmt, ColorUtil.toHex(customColor)) else getString(R.string.settings_pick_custom_color)
            textSize = 13f
            setTextColor(if (customColor != null) theme.primaryText else theme.secondaryText)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).also { it.marginStart = dp(10f) }
        })
        customRow.setOnClickListener {
            showColorPicker(getString(R.string.settings_device_accent_title_fmt, currentDev.name), effective ?: suggested) { picked ->
                applyColor(picked or 0xFF000000.toInt())
            }
        }
        swatchGrid.addView(customRow)
    }

    renderContent()

    val btnDone = Button(this).apply {
        text = getString(R.string.common_done)
        isAllCaps = false
        textSize = 15f
        setTypeface(null, android.graphics.Typeface.BOLD)
        setTextColor(theme.btnAccentText)
        background = GradientDrawable().apply {
            cornerRadius = 12f * d
            setColor(theme.btnAccentBg)
        }
        layoutParams = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44f),
        ).also { it.topMargin = dp(16f) }
        setOnClickListener { dialog.dismiss() }
    }
    root.addView(btnDone)

    val scroll = android.widget.ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(root)
    }
    dialog.setContentView(scroll)
    val modalW = (resources.displayMetrics.widthPixels - dp(40f)).coerceAtMost(dp(420f))
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(
            modalW,
            android.view.WindowManager.LayoutParams.WRAP_CONTENT,
        )
        setGravity(android.view.Gravity.CENTER)
        addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.55f)
    }
    if (isFinishing || isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
}


internal fun SettingsActivity.openThemePicker() {
    val themes = ThemeManager.listThemes(this)
    val globalId = ThemeManager.getGlobalThemeId(this)
    showPickerSheet(
        getString(R.string.settings_app_theme_title),
        themes.map { Triple(it.id, it.name, it.id == globalId) },
    ) { id ->
        ThemeManager.setActiveThemeId(this, id)
        refreshSettingsInPlace()
        com.nic.lgpower.quickaccess.QuickAccessPrefs.notifyActiveDeviceChanged(this, prefs)
    }
}

