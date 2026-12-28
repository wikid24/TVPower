package com.nic.lgpower.ui.setup

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.common.DeviceShortcutStore
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickAccessPrefs.PadStartMode
import com.nic.lgpower.ui.pc.showPcAppPickerDialog
import com.nic.lgpower.ui.settings.buildControlsSummary
import com.nic.lgpower.ui.settings.showAppGridPickerSheet
import com.nic.lgpower.ui.settings.showDeviceControlsSheet
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.dp
import com.nic.lgpower.ui.views.dpf
import com.nic.lgpower.ui.views.isAlive
import com.nic.lgpower.ui.views.showPickerSheet
import java.util.UUID

private const val MAX_QUICK_SHORTCUTS = 8

/**
 * Post-pairing Quick Setup choices rendered directly inside the "Connected!" card in
 * [SetupActivity] so users can configure the highest-value settings for the device they just
 * paired — and optionally chain straight into pairing another device.
 */
internal data class QuickConfigSelection(
    val draftDeviceId: String = UUID.randomUUID().toString(),
    var accentColor: Int? = null,
    var pcCouchMode: Boolean = false,
    var defaultNavPad: PadStartMode = PadStartMode.DPAD,
    var linkedTvId: String? = null,
    var linkedHdmiInput: String = "HDMI_1",
    var appsLoaded: Boolean = false,
    var availableApps: List<DeviceApp> = emptyList(),
    var selectedApps: MutableList<DeviceApp> = mutableListOf(),
    var userEditedApps: Boolean = false,
    var shortcutStyleLargeButtons: Boolean = false,
)

internal fun SetupActivity.buildQuickConfigUi(
    ip: String,
    type: String,
    initialTheme: ThemeConfig,
    excludeDeviceId: String? = null,
): QuickConfigSelection {
    val suggestedAccent = TvStore.defaultAccentForType(type)
    val selection = QuickConfigSelection(
        draftDeviceId = excludeDeviceId ?: UUID.randomUUID().toString(),
        accentColor = suggestedAccent,
    )
    val container = findViewById<LinearLayout>(R.id.quick_config_container) ?: return selection
    val caps = DeviceCapabilities.forType(type)
    val isFirstDevice = TvStore.list(prefs).none { it.id != excludeDeviceId }
    var activeTheme = initialTheme
    var appsSummaryView: TextView? = null
    var appsFetchFailed = false

    fun updateAppsSummary(tv: TextView?, theme: ThemeConfig) {
        tv ?: return
        when {
            !selection.appsLoaded && !appsFetchFailed -> {
                tv.text = getString(R.string.setup_quick_apps_loading)
                tv.setTextColor(theme.secondaryText)
            }
            appsFetchFailed && selection.availableApps.isEmpty() -> {
                tv.text = getString(R.string.setup_quick_apps_unavailable)
                tv.setTextColor(theme.secondaryText)
            }
            selection.selectedApps.isEmpty() -> {
                tv.text = getString(R.string.setup_quick_apps_none)
                tv.setTextColor(theme.secondaryText)
            }
            else -> {
                val preview = selection.selectedApps.take(3).joinToString(", ") { it.title }
                val suffix = if (selection.selectedApps.size > 3) "$preview…" else preview
                tv.text = getString(R.string.setup_quick_apps_selected_fmt, selection.selectedApps.size, suffix)
                tv.setTextColor(theme.primaryText)
            }
        }
    }

    if (caps.supportsAppShortcuts) {
        val fetchGen = discoveryGen.get()
        AppExecutors.io {
            val (apps, defaults) = fetchQuickSetupApps(ip, type)
            runOnUiThread {
                if (!isAlive() || discoveryGen.get() != fetchGen) return@runOnUiThread
                selection.appsLoaded = true
                selection.availableApps = apps
                appsFetchFailed = apps.isEmpty()
                if (!selection.userEditedApps && defaults.isNotEmpty()) {
                    selection.selectedApps.clear()
                    selection.selectedApps.addAll(defaults.take(MAX_QUICK_SHORTCUTS))
                }
                updateAppsSummary(appsSummaryView, activeTheme)
            }
        }
    }

    fun sectionLabel(textRes: Int, theme: ThemeConfig, topMarginDp: Int): TextView =
        TextView(this).apply {
            text = getString(textRes)
            isAllCaps = true
            textSize = 11.5f
            letterSpacing = 0.06f
            setTextColor(theme.sectionLabel)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (topMarginDp > 0) topMargin = dp(topMarginDp)
                bottomMargin = dp(8)
            }
        }

    fun render(theme: ThemeConfig) {
        activeTheme = theme
        stylePairingSuccessCard(theme, previewAccent = selection.accentColor)
        applyQuickAccentBackdrop(theme, selection.accentColor)
        container.removeAllViews()

        // 1. Accent Color Swatches (Suggested default + Off + curated palette)
        container.addView(sectionLabel(R.string.settings_accent_color, theme, topMarginDp = 0))
        val swatchScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val swatchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val swatchViews = ArrayList<Pair<Int?, View>>()

        fun refreshSwatches() {
            for ((colorVal, v) in swatchViews) {
                val selected = selection.accentColor == colorVal
                val border = when {
                    selected && colorVal != null -> colorVal
                    selected -> theme.primaryText
                    else -> ColorUtil.withAlpha(theme.btnGhostBorder, 0xCC)
                }
                val borderW = if (selected) dp(2) else dp(1)
                when (v) {
                    is LinearLayout -> {
                        v.background = UiKit.roundedBg(
                            fillColor = if (selected) ColorUtil.mix(theme.surfaceBg, suggestedAccent, 0.22f) else theme.windowBg,
                            radiusPx = dpf(99f),
                            strokeWidthPx = borderW,
                            strokeColor = border,
                        )
                        (v.getChildAt(1) as? TextView)?.setTextColor(
                            if (selected) theme.primaryText else theme.secondaryText
                        )
                    }
                    is TextView -> {
                        v.background = UiKit.roundedBg(
                            fillColor = if (selected) ColorUtil.mix(theme.surfaceBg, theme.btnAccentBg, 0.22f) else theme.windowBg,
                            radiusPx = dpf(99f),
                            strokeWidthPx = borderW,
                            strokeColor = border,
                        )
                        v.setTextColor(if (selected) theme.primaryText else theme.secondaryText)
                    }
                    else -> {
                        v.background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(colorVal ?: theme.btnAccentBg)
                            setStroke(borderW, if (selected) theme.primaryText else ColorUtil.withAlpha(theme.btnGhostBorder, 0xCC))
                        }
                    }
                }
            }
        }

        fun applyAccentPreview() {
            refreshSwatches()
            stylePairingSuccessCard(activeTheme, previewAccent = selection.accentColor)
            applyQuickAccentBackdrop(activeTheme, selection.accentColor)
        }

        // Suggested pill (pre-selected by default)
        val suggestedPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32),
            ).apply { marginEnd = dp(8) }
            addView(View(this@buildQuickConfigUi).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(suggestedAccent)
                }
                layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(6) }
            })
            addView(TextView(this@buildQuickConfigUi).apply {
                text = getString(R.string.settings_accent_suggested)
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
            })
            setOnClickListener {
                selection.accentColor = suggestedAccent
                applyAccentPreview()
            }
        }
        swatchViews.add(suggestedAccent to suggestedPill)
        swatchRow.addView(suggestedPill)

        // Off pill
        val offPill = TextView(this).apply {
            text = getString(R.string.common_off)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32),
            ).apply { marginEnd = dp(8) }
            setOnClickListener {
                selection.accentColor = null
                applyAccentPreview()
            }
        }
        swatchViews.add(null to offPill)
        swatchRow.addView(offPill)

        // Remaining curated color dots (skip duplicate of suggestedAccent)
        val otherSwatches = TvStore.ACCENT_SWATCHES.filter { it.second != suggestedAccent }
        otherSwatches.forEachIndexed { idx, (label, colorVal) ->
            val dot = View(this).apply {
                contentDescription = label
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                    if (idx < otherSwatches.lastIndex) marginEnd = dp(8)
                }
                setOnClickListener {
                    selection.accentColor = colorVal
                    applyAccentPreview()
                }
            }
            swatchViews.add(colorVal to dot)
            swatchRow.addView(dot)
        }
        refreshSwatches()
        swatchScroll.addView(swatchRow)
        container.addView(swatchScroll)

        var refreshControlsRow: (() -> Unit)? = null

        // 2. PC Remote Style (PCs only) + Default Navigation Pad (all applicable devices)
        if (caps.isPc) {
            container.addView(sectionLabel(R.string.setup_quick_pc_layout, theme, topMarginDp = 14))
            container.addView(
                buildSegmentedControl(
                    theme = theme,
                    options = listOf(
                        false to getString(R.string.setup_quick_trackpad),
                        true to getString(R.string.settings_pc_couch_remote),
                    ),
                    selectedValue = selection.pcCouchMode,
                    onSelected = { couch ->
                        if (selection.pcCouchMode != couch) {
                            selection.pcCouchMode = couch
                            render(theme)
                        }
                    },
                )
            )
            if (selection.pcCouchMode) {
                container.addView(sectionLabel(R.string.setup_quick_nav, theme, topMarginDp = 12))
                container.addView(
                    buildSegmentedControl(
                        theme = theme,
                        options = listOf(
                            PadStartMode.DPAD to getString(R.string.remote_dpad_title),
                            PadStartMode.TOUCHPAD to getString(R.string.remote_touchpad),
                            PadStartMode.SWIPE to getString(R.string.remote_swipe_pad),
                        ),
                        selectedValue = selection.defaultNavPad,
                        onSelected = {
                            selection.defaultNavPad = it
                            refreshControlsRow?.invoke()
                        },
                    )
                )
            }
        } else {
            val navOptions = buildList {
                if (caps.supportsTvNav) add(PadStartMode.DPAD to getString(R.string.remote_dpad_title))
                if (caps.supportsPointerTouchpad) add(PadStartMode.TOUCHPAD to getString(R.string.remote_touchpad))
                if (caps.supportsSwipePad) add(PadStartMode.SWIPE to getString(R.string.remote_swipe_pad))
            }
            if (navOptions.size >= 2) {
                if (navOptions.none { it.first == selection.defaultNavPad }) {
                    selection.defaultNavPad = navOptions.first().first
                }
                container.addView(sectionLabel(R.string.setup_quick_nav, theme, topMarginDp = 14))
                container.addView(
                    buildSegmentedControl(
                        theme = theme,
                        options = navOptions,
                        selectedValue = selection.defaultNavPad,
                        onSelected = {
                            selection.defaultNavPad = it
                            refreshControlsRow?.invoke()
                        },
                    )
                )
            }
        }

        // 3. App Shortcuts / Kodi Add-ons / PC Apps & Steam Games picker
        if (caps.supportsAppShortcuts) {
            val labelRes = when (type) {
                TvStore.TYPE_KODI -> R.string.settings_hub_kodi_library_addons
                TvStore.TYPE_PLEX, TvStore.TYPE_JELLYFIN -> R.string.settings_hub_library_shortcuts
                TvStore.TYPE_WIFI_PC -> R.string.settings_pc_apps_games
                else -> R.string.settings_hub_app_shortcuts
            }
            container.addView(sectionLabel(labelRes, theme, topMarginDp = 14))
            val appsBtn = TextView(this).apply {
                textSize = 13.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = UiKit.roundedBg(theme.windowBg, dpf(10f), dp(1), theme.btnGhostBorder)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            appsSummaryView = appsBtn
            updateAppsSummary(appsBtn, theme)
            appsBtn.setOnClickListener {
                if (type == TvStore.TYPE_WIFI_PC) {
                    showPcAppPickerDialog(
                        activity = this,
                        wifiPc = wifiPc,
                        initialSelection = selection.selectedApps,
                        preloadedApps = selection.availableApps.takeIf { it.isNotEmpty() },
                        accentOverride = selection.accentColor,
                        onConfirmSelection = { picked ->
                            selection.userEditedApps = true
                            selection.selectedApps.clear()
                            selection.selectedApps.addAll(picked.take(MAX_QUICK_SHORTCUTS))
                            updateAppsSummary(appsSummaryView, activeTheme)
                        },
                    )
                    return@setOnClickListener
                }
                if (selection.availableApps.isEmpty()) return@setOnClickListener
                val auth = if (type == TvStore.TYPE_KODI) kodiClient.authHeader() else null
                val lgOrigin = if (type == TvStore.TYPE_WEBOS && ip.isNotBlank()) "http://$ip:3000" else null
                showAppGridPickerSheet(
                    title = getString(labelRes),
                    theme = activeTheme,
                    allApps = selection.availableApps,
                    selectedApps = selection.selectedApps,
                    authHeader = auth,
                    relativeLanOrigin = lgOrigin,
                    accentOverride = selection.accentColor,
                    largeButtonsInitial = selection.shortcutStyleLargeButtons,
                    onLargeButtonsChanged = { large -> selection.shortcutStyleLargeButtons = large },
                    onConfirmed = { picked ->
                        selection.userEditedApps = true
                        selection.selectedApps.clear()
                        selection.selectedApps.addAll(picked.take(MAX_QUICK_SHORTCUTS))
                        updateAppsSummary(appsSummaryView, activeTheme)
                    },
                )
            }
            container.addView(appsBtn)
        }

        // 4. Controls & Gestures (reuses the exact same layout_settings_controls menu as Settings)
        val supportsControlsMenu = type != TvStore.TYPE_SMART_HOME && (!caps.isPc || selection.pcCouchMode)
        if (supportsControlsMenu) {
            fun currentDraftDevice(): TvStore.Tv {
                val draftName = findViewById<android.widget.EditText>(R.id.edit_tv_name)
                    ?.text?.toString()?.trim().orEmpty().ifBlank { TvStore.nextDefaultName(prefs, type) }
                // Keep Couch Mode & Default Nav Pad synced into draft prefs so the shared sheet reflects live choices
                if (caps.isPc) PcModePrefs.setCouchMode(prefs, selection.draftDeviceId, selection.pcCouchMode)
                QuickAccessPrefs.setInAppPreferredPadMode(prefs, selection.draftDeviceId, selection.defaultNavPad)
                return TvStore.Tv(
                    id = selection.draftDeviceId,
                    name = draftName,
                    ip = ip,
                    mac = "",
                    clientKey = "",
                    udn = "",
                    type = type,
                    accentColor = selection.accentColor,
                )
            }
            container.addView(sectionLabel(R.string.settings_hub_controls, theme, topMarginDp = 14))
            val controlsBtn = TextView(this).apply {
                textSize = 13.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setTextColor(theme.primaryText)
                background = UiKit.roundedBg(theme.windowBg, dpf(10f), dp(1), theme.btnGhostBorder)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            fun updateControlsSummary() {
                controlsBtn.text = buildControlsSummary(this, prefs, currentDraftDevice())
            }
            refreshControlsRow = ::updateControlsSummary
            updateControlsSummary()
            controlsBtn.setOnClickListener {
                val draft = currentDraftDevice()
                showDeviceControlsSheet(
                    prefs = prefs,
                    device = draft,
                    theme = activeTheme,
                    wakeInputsProvider = if (type == TvStore.TYPE_WEBOS) {
                        { client.getExternalInputList().first.ifEmpty { client.cachedInputs() } }
                    } else null,
                    wakeAppsProvider = if (type == TvStore.TYPE_WEBOS) {
                        { selection.selectedApps.toList() }
                    } else null,
                    onChanged = {
                        val updatedPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, draft)
                        if (updatedPad != selection.defaultNavPad) {
                            selection.defaultNavPad = updatedPad
                            render(activeTheme)
                        } else {
                            controlsBtn.text = buildControlsSummary(this, prefs, draft)
                        }
                    },
                )
            }
            container.addView(controlsBtn)
        }

        // 5. Auto-Switch TV HDMI (shown automatically when pairing a PC/streamer after a TV is saved)
        val linkableTvs = TvHdmiLink.linkableTvs(prefs, excludeDeviceId = excludeDeviceId)
        val canLinkHdmi = caps.isPc ||
            caps.category == DeviceCapabilities.DeviceCategory.STREAMING_BOX ||
            type == TvStore.TYPE_ROKU
        if (canLinkHdmi && linkableTvs.isNotEmpty()) {
            container.addView(sectionLabel(R.string.settings_hdmi_auto_switch, theme, topMarginDp = 14))
            val hdmiBtn = TextView(this).apply {
                textSize = 13.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = UiKit.roundedBg(theme.windowBg, dpf(10f), dp(1), theme.btnGhostBorder)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            val currentName = findViewById<android.widget.EditText>(R.id.edit_tv_name)?.text?.toString().orEmpty()
            val cachedSuggestion: Pair<TvStore.Tv, Pair<String, String>>? = linkableTvs.firstNotNullOfOrNull { tv ->
                val match = TvHdmiLink.suggestMatchingInput(
                    TvHdmiLink.inputChoicesForTv(this, tv),
                    type,
                    currentName,
                )
                match?.let { tv to it }
            }
            fun updateHdmiLabel() {
                val tv = linkableTvs.firstOrNull { it.id == selection.linkedTvId }
                if (tv == null) {
                    if (cachedSuggestion != null) {
                        hdmiBtn.text = getString(
                            R.string.setup_quick_hdmi_suggested_fmt,
                            cachedSuggestion.first.name,
                            cachedSuggestion.second.second,
                        )
                    } else {
                        hdmiBtn.text = getString(R.string.setup_quick_hdmi_off)
                    }
                    hdmiBtn.setTextColor(theme.secondaryText)
                } else {
                    hdmiBtn.text = getString(
                        R.string.settings_section_fmt,
                        tv.name,
                        TvHdmiLink.displayLabelForInput(this, tv, selection.linkedHdmiInput),
                    )
                    hdmiBtn.setTextColor(theme.primaryText)
                }
            }
            updateHdmiLabel()

            fun openInputPickerFor(chosenTv: TvStore.Tv, includeOff: Boolean) {
                val nameForMatch = findViewById<android.widget.EditText>(R.id.edit_tv_name)?.text?.toString().orEmpty()
                TvHdmiLink.fetchInputChoicesForTv(this, prefs, chosenTv) { liveChoices ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val suggested = TvHdmiLink.suggestMatchingInput(liveChoices, type, nameForMatch)
                        val ordered = if (suggested != null) {
                            listOf(suggested) + liveChoices.filterNot { it.first == suggested.first }
                        } else {
                            liveChoices
                        }
                        val inputs = buildList {
                            if (includeOff) {
                                add(Triple("__off", getString(R.string.common_off), selection.linkedTvId == null))
                            }
                            ordered.forEach { (id, lbl) ->
                                val displayLbl = if (suggested != null && id == suggested.first) {
                                    getString(R.string.setup_quick_hdmi_input_suggested_fmt, lbl)
                                } else {
                                    lbl
                                }
                                add(
                                    Triple(
                                        id,
                                        displayLbl,
                                        selection.linkedTvId == chosenTv.id && selection.linkedHdmiInput == id,
                                    )
                                )
                            }
                        }
                        showPickerSheet(chosenTv.name, inputs) { pickedInput ->
                            if (pickedInput == "__off") {
                                selection.linkedTvId = null
                            } else {
                                selection.linkedTvId = chosenTv.id
                                selection.linkedHdmiInput = pickedInput
                            }
                            updateHdmiLabel()
                        }
                    }
                }
            }

            hdmiBtn.setOnClickListener {
                if (linkableTvs.size == 1) {
                    openInputPickerFor(linkableTvs.first(), includeOff = true)
                    return@setOnClickListener
                }
                val tvChoices = buildList {
                    add(Triple("__off", getString(R.string.common_off), selection.linkedTvId == null))
                    linkableTvs.forEach { tv ->
                        add(Triple(tv.id, tv.name, selection.linkedTvId == tv.id))
                    }
                }
                showPickerSheet(getString(R.string.settings_hdmi_auto_switch), tvChoices) { pickedTvId ->
                    if (pickedTvId == "__off") {
                        selection.linkedTvId = null
                        updateHdmiLabel()
                        return@showPickerSheet
                    }
                    val chosenTv = linkableTvs.firstOrNull { it.id == pickedTvId } ?: return@showPickerSheet
                    openInputPickerFor(chosenTv, includeOff = false)
                }
            }
            container.addView(hdmiBtn)
        }

        // 6. App Theme quick strip (first device only — live previews the theme immediately)
        if (isFirstDevice) {
            container.addView(sectionLabel(R.string.settings_app_theme_title, theme, topMarginDp = 14))
            val themeScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
            }
            val themeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val activeThemeId = ThemeManager.getGlobalThemeId(this)
            val themes = ThemeManager.listThemes(this)
            themes.forEachIndexed { idx, t ->
                val selected = t.id == activeThemeId
                val chip = TextView(this).apply {
                    text = t.name
                    textSize = 12f
                    setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (selected) theme.btnAccentText else theme.primaryText)
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    background = UiKit.roundedBg(
                        fillColor = if (selected) theme.btnAccentBg else theme.windowBg,
                        radiusPx = dpf(99f),
                        strokeWidthPx = if (selected) 0 else dp(1),
                        strokeColor = theme.btnGhostBorder,
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx < themes.lastIndex) marginEnd = dp(8)
                    }
                    setOnClickListener {
                        if (ThemeManager.getGlobalThemeId(this@buildQuickConfigUi) != t.id) {
                            ThemeManager.setActiveThemeId(this@buildQuickConfigUi, t.id)
                            val updatedTheme = ThemeManager.getActiveTheme(this@buildQuickConfigUi)
                            applyTheme()
                            render(updatedTheme)
                        }
                    }
                }
                themeRow.addView(chip)
            }
            themeScroll.addView(themeRow)
            container.addView(themeScroll)
        }

        // Subtle reassurance note that every option can be adjusted later in Device Settings
        container.addView(TextView(this).apply {
            text = getString(R.string.setup_quick_settings_hint)
            textSize = 12f
            setTextColor(theme.secondaryText)
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        })
    }

    render(initialTheme)
    return selection
}

/** Fetches installed apps & smart defaults for the newly paired device on a worker thread. */
private fun SetupActivity.fetchQuickSetupApps(ip: String, type: String): Pair<List<DeviceApp>, List<DeviceApp>> {
    val preferredStreaming = listOf("YouTube", "Netflix", "Prime Video", "Disney+", "Plex", "Spotify")
    fun pickStreaming(apps: List<DeviceApp>, preferred: List<String> = preferredStreaming): List<DeviceApp> =
        preferred.mapNotNull { name -> apps.firstOrNull { it.title.equals(name, ignoreCase = true) } }
            .take(4)
            .ifEmpty { apps.take(4) }

    return runCatching {
        when (type) {
            TvStore.TYPE_WEBOS -> {
                val (apps, _) = client.listApps()
                apps to client.pickDefaultShortcuts(apps)
            }
            TvStore.TYPE_SHIELD, TvStore.TYPE_ANDROID_TV -> {
                val apps = shieldClient.listApps()
                apps to ShieldClient.pickDefaultShortcuts(apps)
            }
            TvStore.TYPE_SAMSUNG -> {
                val apps = samsungClient.fetchInstalledApps()
                apps to pickStreaming(apps)
            }
            TvStore.TYPE_ROKU -> {
                val (apps, _) = rokuClient.listApps(ip)
                apps to pickStreaming(apps)
            }
            TvStore.TYPE_FIRE_TV -> {
                val (apps, _) = fireTvClient.listApps(ip)
                apps to pickStreaming(apps, listOf("Prime Video", "YouTube", "Netflix", "Disney+", "Plex", "Spotify"))
            }
            TvStore.TYPE_APPLE_TV -> {
                val creds = pendingAppleTvCredentials
                val (host, port) = com.nic.lgpower.devices.appletv.AppleTvCredentialsStore.parseHostPort(ip)
                val apps = if (creds != null && host.isNotBlank() && port in 1..65535) {
                    val temp = com.nic.lgpower.devices.appletv.CompanionClient(
                        host = host,
                        port = port,
                        credentials = creds,
                        socketFactory = {
                            com.nic.lgpower.core.network.LanNetwork.networkForTarget(this, host)
                                ?.socketFactory?.createSocket() ?: java.net.Socket()
                        },
                    )
                    try {
                        temp.connect()
                        temp.appList().entries
                            .map { (id, title) -> DeviceApp(id, title) }
                            .sortedBy { it.title.lowercase() }
                    } finally {
                        temp.disconnectGracefully()
                    }
                } else {
                    emptyList()
                }
                apps to pickStreaming(apps, listOf("YouTube", "Netflix", "Apple TV", "Prime Video", "Disney+", "Plex", "Spotify"))
            }
            TvStore.TYPE_VIZIO -> {
                com.nic.lgpower.devices.vizio.VizioProto.POPULAR_APPS to
                    com.nic.lgpower.devices.vizio.VizioProto.DEFAULT_SHORTCUTS
            }
            TvStore.TYPE_SONY -> {
                val (apps, _) = sonyClient.listApps(ip)
                apps to pickStreaming(apps)
            }
            TvStore.TYPE_KODI -> {
                val (addons, _) = kodiClient.listAddons(ip)
                addons to addons.take(4)
            }
            TvStore.TYPE_PLEX -> {
                val defaults = com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts()
                val options = plexClient.listShortcutOptions(null).first.ifEmpty { defaults }
                options to defaults
            }
            TvStore.TYPE_JELLYFIN -> {
                val defaults = com.nic.lgpower.devices.media.MediaLibraryShortcuts.defaultShortcuts()
                val options = jellyfinClient.listShortcutOptions().first.ifEmpty { defaults }
                options to defaults
            }
            TvStore.TYPE_WIFI_PC -> {
                val token = prefs.getString(com.nic.lgpower.core.AppPrefs.KEY_CLIENT_KEY, "").orEmpty()
                if (ip.isNotBlank() && token.isNotBlank() && !wifiPc.isConnectedTo(ip)) {
                    wifiPc.connect(ip, token, "PC")
                }
                val apps = wifiPc.fetchApps(timeoutMs = 5000L).getOrDefault(emptyList())
                // Leave PC apps unselected by default so users consciously pin their preferred games/apps
                apps to emptyList()
            }
            else -> emptyList<DeviceApp>() to emptyList()
        }
    }.getOrDefault(emptyList<DeviceApp>() to emptyList())
}

private fun <T> SetupActivity.buildSegmentedControl(
    theme: ThemeConfig,
    options: List<Pair<T, String>>,
    selectedValue: T,
    onSelected: (T) -> Unit,
): LinearLayout {
    var current = selectedValue
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(3), dp(3), dp(3), dp(3))
        background = UiKit.roundedBg(theme.windowBg, dpf(10f), dp(1), theme.btnGhostBorder)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val buttons = ArrayList<Pair<T, TextView>>()
    fun update() {
        for ((value, btn) in buttons) {
            val selected = value == current
            btn.background = if (selected) UiKit.roundedBg(theme.btnAccentBg, dpf(8f)) else null
            btn.setTextColor(if (selected) theme.btnAccentText else theme.secondaryText)
            btn.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }
    for ((value, label) in options) {
        val btn = TextView(this).apply {
            text = label
            textSize = if (options.size >= 3) 12.5f else 13f
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(9), dp(6), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                if (current != value) {
                    current = value
                    update()
                    onSelected(value)
                }
            }
        }
        buttons.add(value to btn)
        row.addView(btn)
    }
    update()
    return row
}

/**
 * Applies the same top ambient accent gradient wash used on the main remote (`device_accent_glow`)
 * to [SetupActivity]'s root container so users can live-preview their device accent color in place.
 */
internal fun SetupActivity.applyQuickAccentBackdrop(theme: ThemeConfig, accentColor: Int?) {
    val root = findViewById<View>(R.id.setup_root) ?: return
    if (accentColor == null) {
        root.setBackgroundColor(theme.windowBg)
        return
    }
    val topAlpha = if (theme.statusBarLightIcons) 0x26 else 0x38
    val midAlpha = if (theme.statusBarLightIcons) 0x0C else 0x14
    val base = android.graphics.drawable.ColorDrawable(theme.windowBg)
    val glow = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(
            ColorUtil.withAlpha(accentColor, topAlpha),
            ColorUtil.withAlpha(accentColor, midAlpha),
            android.graphics.Color.TRANSPARENT,
        ),
    )
    root.background = android.graphics.drawable.LayerDrawable(arrayOf(base, glow)).apply {
        setLayerHeight(1, dp(240))
        setLayerGravity(1, Gravity.TOP or Gravity.FILL_HORIZONTAL)
    }
}

internal fun SetupActivity.stylePairingSuccessCard(theme: ThemeConfig, previewAccent: Int? = null) {
    val d = resources.displayMetrics.density
    findViewById<View>(R.id.pairing_card)?.background = GradientDrawable().apply {
        setColor(theme.surfaceBg)
        cornerRadius = 16 * d
        if (previewAccent != null) {
            setStroke((1.5f * d).toInt().coerceAtLeast(1), ColorUtil.withAlpha(previewAccent, 0x70))
        }
    }
    findViewById<TextView>(R.id.pairing_ip)?.setTextColor(theme.primaryText)
    findViewById<TextView>(R.id.pairing_message)?.setTextColor(theme.btnAccentBg)
    findViewById<TextView>(R.id.name_label)?.setTextColor(theme.sectionLabel)
    findViewById<android.widget.EditText>(R.id.edit_tv_name)?.apply {
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
        background = GradientDrawable().apply {
            setColor(theme.windowBg)
            cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
    }
    findViewById<View>(R.id.btn_name_done)?.let { applyButton(it, theme, accent = true) }
    findViewById<View>(R.id.btn_pair_another)?.let { applyButton(it, theme, accent = false) }
}

internal fun SetupActivity.applyQuickConfig(saved: TvStore.Tv, selection: QuickConfigSelection) {
    val caps = DeviceCapabilities.forDevice(saved)
    TvStore.updateAppearance(prefs, saved.id, selection.accentColor, saved.themeId)
    if (caps.isPc) {
        PcModePrefs.setCouchMode(prefs, saved.id, selection.pcCouchMode)
        if (selection.pcCouchMode) {
            QuickAccessPrefs.setInAppPreferredPadMode(prefs, saved.id, selection.defaultNavPad)
        }
    } else if (caps.supportsPointerTouchpad || caps.supportsSwipePad) {
        QuickAccessPrefs.setInAppPreferredPadMode(prefs, saved.id, selection.defaultNavPad)
    }
    if (caps.supportsAppShortcuts && !caps.isPc) {
        val style = if (selection.shortcutStyleLargeButtons) {
            com.nic.lgpower.core.RemotePrefs.STYLE_BUTTONS
        } else {
            com.nic.lgpower.core.RemotePrefs.STYLE_ICONS
        }
        TvStore.updateShortcutStyle(prefs, saved.id, style)
    }
    if (caps.supportsAppShortcuts && (selection.userEditedApps || selection.selectedApps.isNotEmpty())) {
        val chosen = selection.selectedApps.take(MAX_QUICK_SHORTCUTS)
        DeviceShortcutStore.saveForDevice(prefs, saved.id, chosen)
        if (chosen.isNotEmpty()) {
            val auth = if (saved.type == TvStore.TYPE_KODI) kodiClient.authHeader() else null
            val lanOrigin = when {
                saved.type == TvStore.TYPE_KODI -> kodiClient.endpointOrigin(saved.ip)
                saved.type == TvStore.TYPE_WEBOS && saved.ip.isNotBlank() -> "http://${saved.ip}:3000"
                else -> null
            }
            AppExecutors.io {
                if (saved.type == TvStore.TYPE_WIFI_PC) {
                    chosen.forEach { app -> wifiPc.fetchAppIcon(app.id) }
                } else {
                    chosen.forEach { app ->
                        app.iconUrl?.let { AppIconCache.cacheIcon(this, app.id, it, auth, relativeLanOrigin = lanOrigin) }
                    }
                }
            }
        }
    }
    val linkedTv = selection.linkedTvId
    if (!linkedTv.isNullOrBlank()) {
        TvHdmiLink.setLinkedTvId(prefs, saved.id, linkedTv)
        TvHdmiLink.setLinkedHdmiInput(prefs, saved.id, selection.linkedHdmiInput)
        TvHdmiLink.setAutoSwitchHdmi(prefs, saved.id, true)
        TvHdmiLink.resetAutoSwitchTracker()
    }
}
