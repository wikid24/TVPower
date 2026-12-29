package com.nic.lgpower.ui.main.pc

import com.nic.lgpower.ui.main.*

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.ui.localizedLabel
import com.nic.lgpower.ui.pc.PcShortcutsVisualEditor
import com.nic.lgpower.ui.pc.applyPcCategoryHeaderIcon
import com.nic.lgpower.ui.pc.showPcAppPickerDialog
import com.nic.lgpower.ui.pc.showPcShortcutDialog
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.WrapLayout

/**
 * Clean, viewport-locked Landscape PC Remote controller:
 * - ~43% trackpad / ~57% controls split with 1-tap Left/Right side swap (`btn_pc_swap_sides`)
 * - Outer viewport is locked to exact screen height (zero outer scrolling; trackpad top & bottom always visible)
 * - Minimalist pill bar: `Shortcuts` · `Numpad` · `Fn` + `More ▾`
 * - `Shortcuts` scrolls internally and renders Top Bar + ALL visible More categories (including PC Apps & Games)
 * - `Numpad` renders a 4x5 standard HID keypad (NumLock-independent, modifier-aware)
 * - `Fn` renders a 4-row F1–F12 + Nav Keys deck with live CapsLock / ScrollLock LED indicators
 */
internal const val PC_LAND_TAB_SHORTCUTS = "__shortcuts"
internal const val PC_LAND_TAB_NUMPAD = "__numpad"
internal const val PC_LAND_TAB_FKEYS = "__fkeys"

internal fun MainActivity.isPcLandscapeLayout(): Boolean =
    findViewById<View>(R.id.pc_control_pane) != null

private data class LandNumpadKey(
    val label: String,
    val char: Char? = null,
    val hidCode: Int? = null,
    val weight: Float = 1f,
    val isAccent: Boolean = false,
    val isOperator: Boolean = false,
    val repeatable: Boolean = false,
    val contentDescRes: Int? = null,
)

private val LAND_NUMPAD_ROWS: List<List<LandNumpadKey>> = listOf(
    listOf(
        LandNumpadKey("7", char = '7'),
        LandNumpadKey("8", char = '8'),
        LandNumpadKey("9", char = '9'),
        LandNumpadKey("/", char = '/', isOperator = true),
        LandNumpadKey("⌫", hidCode = HidProtocol.KEY_BACKSPACE, isOperator = true, repeatable = true, contentDescRes = R.string.pc_key_backspace_desc),
    ),
    listOf(
        LandNumpadKey("4", char = '4'),
        LandNumpadKey("5", char = '5'),
        LandNumpadKey("6", char = '6'),
        LandNumpadKey("*", char = '*', isOperator = true),
        LandNumpadKey("=", char = '=', isOperator = true),
    ),
    listOf(
        LandNumpadKey("1", char = '1'),
        LandNumpadKey("2", char = '2'),
        LandNumpadKey("3", char = '3'),
        LandNumpadKey("−", char = '-', isOperator = true),
        LandNumpadKey("Tab", hidCode = HidProtocol.KEY_TAB, isOperator = true),
    ),
    listOf(
        LandNumpadKey("0", char = '0', weight = 2f),
        LandNumpadKey(".", char = '.'),
        LandNumpadKey("+", char = '+', isOperator = true),
        LandNumpadKey("↵", hidCode = HidProtocol.KEY_ENTER, isAccent = true, contentDescRes = R.string.numpad_enter_desc),
    ),
)

private val LAND_FKEYS_ROWS: List<List<HidProtocol.SpecialKey>> = listOf(
    HidProtocol.FUNCTION_KEYS.subList(0, 6),
    HidProtocol.FUNCTION_KEYS.subList(6, 12),
    HidProtocol.NAV_SPECIAL_KEYS.subList(0, 6), // Home, End, PgUp, PgDn, Ins, PrtSc
    listOf(
        HidProtocol.NAV_SPECIAL_KEYS[8], // Caps
        HidProtocol.NAV_SPECIAL_KEYS[6], // ScrLk
        HidProtocol.NAV_SPECIAL_KEYS[7], // Pause
        HidProtocol.NAV_SPECIAL_KEYS[9], // Menu
    ),
)

internal fun MainActivity.setupPcLandscapeControls() {
    if (!isPcLandscapeLayout()) return

    // 1. Left / Right Side Swap button on trackpad header
    findViewById<View>(R.id.btn_pc_swap_sides)?.setOnClickListener { v ->
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val activeId = TvStore.activeId(appPrefs) ?: return@setOnClickListener
        val next = !PcModePrefs.isLandscapeSwapped(appPrefs, activeId)
        PcModePrefs.setLandscapeSwapped(appPrefs, activeId, next)
        applyPcLandscapeSwap()
    }

    // 2. "More ▾" button on right end of tab row (matches portrait More ▾ button)
    findViewById<View>(R.id.btn_pc_land_more)?.apply {
        setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showPcMoreCategoriesSheet(startInEditMode = false)
        }
        setOnLongClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showPcMoreCategoriesSheet(startInEditMode = true)
            true
        }
    }

    // Ensure inner Shortcuts NestedScrollView scrolls smoothly without outer ScrollView intercepting
    findViewById<View>(R.id.pc_land_shortcuts_scroll)?.setOnTouchListener { v, ev ->
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            v.parent?.requestDisallowInterceptTouchEvent(true)
        }
        false
    }

    // 3. Populate Desktop Numpad and F-Keys grids
    buildPcLandscapeNumpad()
    buildPcLandscapeFkeys()

    // 4. Smart IME collapse: when Android's soft keyboard opens in landscape and squeezes the
    // control pane below ~185dp, hide the tabs + content area so the 2-row modifiers + input box
    // stay spacious and completely unobstructed.
    val controlPane = findViewById<View>(R.id.pc_control_pane)
    val d = resources.displayMetrics.density
    val minExpandedPx = (185f * d).toInt()
    controlPane?.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
        val h = bottom - top
        if (h <= 0) return@addOnLayoutChangeListener
        val compactForIme = h < minExpandedPx
        val vis = if (compactForIme) View.GONE else View.VISIBLE
        listOf(R.id.pc_land_tabs_bar, R.id.pc_land_content_frame).forEach { id ->
            findViewById<View>(id)?.let { v ->
                if (v.visibility != vis) v.visibility = vis
            }
        }
    }

    applyPcLandscapeSwap()
}

internal fun MainActivity.applyPcLandscapeSwap() {
    val body = findViewById<LinearLayout>(R.id.pc_remote_body) ?: return
    val pad = findViewById<View>(R.id.pc_touchpad_surface) ?: return
    val controls = findViewById<View>(R.id.pc_control_pane) ?: return
    if (body.childCount < 2) return

    val swapped = PcModePrefs.isLandscapeSwapped(appPrefs, TvStore.activeId(appPrefs))
    val isCurrentlySwapped = body.getChildAt(0) === controls && body.getChildAt(1) === pad
    if (swapped != isCurrentlySwapped) {
        val padLp = pad.layoutParams
        val ctrlLp = controls.layoutParams
        body.removeView(pad)
        body.removeView(controls)
        if (swapped) {
            body.addView(controls, 0, ctrlLp)
            body.addView(pad, 1, padLp)
        } else {
            body.addView(pad, 0, padLp)
            body.addView(controls, 1, ctrlLp)
        }
    }

    val gapPx = (14f * resources.displayMetrics.density).toInt()
    (pad.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
        val endMargin = if (swapped) 0 else gapPx
        if (lp.marginEnd != endMargin || lp.marginStart != 0) {
            lp.marginStart = 0
            lp.marginEnd = endMargin
            pad.layoutParams = lp
        }
    }
    (controls.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
        val endMargin = if (swapped) gapPx else 0
        if (lp.marginEnd != endMargin || lp.marginStart != 0) {
            lp.marginStart = 0
            lp.marginEnd = endMargin
            controls.layoutParams = lp
        }
    }
}

internal fun MainActivity.applyPcLandscapeTheme(theme: ThemeConfig) {
    if (!isPcLandscapeLayout()) return
    val d = resources.displayMetrics.density
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    fun dp(v: Int) = (v * d).toInt()

    // Swap button matches overlay pill styling
    findViewById<View>(R.id.btn_pc_swap_sides)?.background = GradientDrawable().apply {
        cornerRadius = 99f * d
        setColor(ColorUtil.withAlpha(theme.circleBtnBg, 0xCC))
        setStroke(dp(1), theme.btnGhostBorder)
    }
    findViewById<ImageView>(R.id.iv_pc_swap_sides)?.imageTintList =
        ColorStateList.valueOf(theme.primaryText)

    // "More ▾" button matches portrait's clean subtle styling
    findViewById<TextView>(R.id.btn_pc_land_more)?.apply {
        setTextColor(theme.primaryText)
        background = GradientDrawable().apply {
            cornerRadius = 99f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
    }

    stylePcLandscapeNumpad(theme, accent)
    refreshPcLandscapeFkeysLedState()
    pcState.lastLandscapeTabsSig = ""
    pcState.lastShortcutsSig = ""
}

private fun MainActivity.buildPcLandscapeNumpad() {
    val container = findViewById<LinearLayout>(R.id.pc_land_numpad) ?: return
    container.removeAllViews()
    val d = resources.displayMetrics.density
    val gap = (6f * d).toInt()

    LAND_NUMPAD_ROWS.forEachIndexed { rowIdx, rowKeys ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).also { if (rowIdx > 0) it.topMargin = gap }
        }
        rowKeys.forEachIndexed { colIdx, key ->
            val btn = TextView(this).apply {
                tag = key
                text = key.label
                textSize = if (key.label.length > 2) 12f else 15.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                maxLines = 1
                isClickable = true
                isFocusable = true
                key.contentDescRes?.let { contentDescription = getString(it) }
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    key.weight,
                ).also { if (colIdx > 0) it.marginStart = gap }
            }
            if (key.repeatable && key.hidCode != null) {
                bindLandscapeRepeatableKey(btn, key.hidCode)
            } else {
                btn.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    fireLandscapeNumpadKey(key)
                }
            }
            row.addView(btn)
        }
        container.addView(row)
    }
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    stylePcLandscapeNumpad(theme, accent)
}

private fun MainActivity.fireLandscapeNumpadKey(key: LandNumpadKey) {
    if (key.hidCode != null) {
        sendPcKeyWithActiveMods(key.hidCode)
        if (key.hidCode == HidProtocol.KEY_ENTER) clearPcKeyboardBuffer()
        return
    }
    val ch = key.char ?: return
    if (isDemoActive()) {
        clearPcKeyboardBuffer()
        consumePcOneShotModifiers()
        return
    }
    if (!pcSink().isConnected()) {
        reconnectActivePc()
        return
    }
    val mapped = HidProtocol.charToHid(ch) ?: return
    val activeMods = pcOneShotMods or pcLockedMods
    val combinedMods = mapped.first or activeMods
    flushPendingPcTextEdit()
    clearPcKeyboardBuffer()
    pcSink().sendKeyTap(mapped.second, combinedMods)
    consumePcOneShotModifiers()
}

private fun MainActivity.stylePcLandscapeNumpad(theme: ThemeConfig, accent: Int) {
    val container = findViewById<LinearLayout>(R.id.pc_land_numpad) ?: return
    val d = resources.displayMetrics.density
    val strokePx = (1f * d).toInt().coerceAtLeast(1)
    for (r in 0 until container.childCount) {
        val row = container.getChildAt(r) as? LinearLayout ?: continue
        for (c in 0 until row.childCount) {
            val tv = row.getChildAt(c) as? TextView ?: continue
            val key = tv.tag as? LandNumpadKey ?: continue
            when {
                key.isAccent -> {
                    tv.setTextColor(ColorUtil.contrastText(accent))
                    tv.background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(accent)
                    }
                }
                key.isOperator -> {
                    tv.setTextColor(theme.primaryText)
                    tv.background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(theme.surfaceBg)
                        setStroke(strokePx, theme.btnGhostBorder)
                    }
                }
                else -> {
                    tv.setTextColor(theme.primaryText)
                    tv.background = GradientDrawable().apply {
                        cornerRadius = 10f * d
                        setColor(theme.circleBtnBg)
                        setStroke(strokePx, theme.btnGhostBorder)
                    }
                }
            }
        }
    }
}

private fun MainActivity.buildPcLandscapeFkeys() {
    val container = findViewById<LinearLayout>(R.id.pc_land_fkeys) ?: return
    container.removeAllViews()
    val d = resources.displayMetrics.density
    val gap = (6f * d).toInt()

    LAND_FKEYS_ROWS.forEachIndexed { rowIdx, rowKeys ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).also { if (rowIdx > 0) it.topMargin = gap }
        }
        rowKeys.forEachIndexed { colIdx, key ->
            val btn = TextView(this).apply {
                tag = key
                text = key.label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                maxLines = 1
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f,
                ).also { if (colIdx > 0) it.marginStart = gap }
            }
            if (key.repeatable) {
                bindLandscapeRepeatableKey(btn, key.keyCode)
            } else {
                btn.setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    sendPcKeyWithActiveMods(key.keyCode)
                }
            }
            row.addView(btn)
        }
        container.addView(row)
    }
    refreshPcLandscapeFkeysLedState()
}

private fun MainActivity.bindLandscapeRepeatableKey(view: View, hidCode: Int) {
    var repeatTask: Runnable? = null
    var didRepeat = false
    val stop: () -> Unit = {
        view.isPressed = false
        repeatTask?.let { statusHandler.removeCallbacks(it) }
        repeatTask = null
    }
    view.setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.isPressed = true
                didRepeat = false
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sendPcKeyWithActiveMods(hidCode)
                val r = object : Runnable {
                    override fun run() {
                        if (!v.isPressed) return
                        didRepeat = true
                        if (isDemoActive()) {
                            clearPcKeyboardBuffer()
                        } else if (!pcSink().isConnected()) {
                            reconnectActivePc()
                        } else {
                            clearPcKeyboardBuffer()
                            pcSink().sendKeyTap(hidCode, pcOneShotMods or pcLockedMods)
                        }
                        statusHandler.postDelayed(this, 60L)
                    }
                }
                repeatTask = r
                activeHoldReleases[v] = stop
                statusHandler.postDelayed(r, 320L)
                true
            }
            MotionEvent.ACTION_UP -> {
                activeHoldReleases.remove(v)
                stop()
                if (!didRepeat) v.performClick()
                else consumePcOneShotModifiers()
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                activeHoldReleases.remove(v)
                stop()
                true
            }
            else -> true
        }
    }
}

internal fun MainActivity.refreshPcLandscapeFkeysLedState() {
    val container = findViewById<LinearLayout>(R.id.pc_land_fkeys) ?: return
    val theme = ThemeManager.getActiveTheme(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    val strokePx = (1f * d).toInt().coerceAtLeast(1)
    val capsOn = (pcLedMask and HidProtocol.LED_CAPS_LOCK) != 0
    val scrollOn = (pcLedMask and HidProtocol.LED_SCROLL_LOCK) != 0

    for (r in 0 until container.childCount) {
        val row = container.getChildAt(r) as? LinearLayout ?: continue
        for (c in 0 until row.childCount) {
            val tv = row.getChildAt(c) as? TextView ?: continue
            val key = tv.tag as? HidProtocol.SpecialKey ?: continue
            val lockActive = when (key.keyCode) {
                HidProtocol.KEY_CAPS_LOCK -> capsOn
                HidProtocol.KEY_SCROLL_LOCK -> scrollOn
                else -> false
            }
            tv.text = if (lockActive) "${key.label} ●" else key.label
            tv.setTextColor(if (lockActive) ColorUtil.contrastText(accent) else theme.primaryText)
            tv.background = GradientDrawable().apply {
                cornerRadius = 9f * d
                if (lockActive) {
                    setColor(accent)
                } else {
                    setColor(if (r < 2) theme.circleBtnBg else theme.surfaceBg)
                    setStroke(strokePx, theme.btnGhostBorder)
                }
            }
        }
    }
}

internal fun MainActivity.togglePcLandscapeFnTab() {
    val activeId = TvStore.activeId(appPrefs) ?: return
    val cur = normalizeLandscapeTab(PcModePrefs.getLandscapeTab(appPrefs, activeId))
    val next = if (cur == PC_LAND_TAB_FKEYS) {
        normalizeLandscapeTab(pcState.lastNonFkeysLandscapeTab)
            .takeIf { it != PC_LAND_TAB_FKEYS } ?: PC_LAND_TAB_SHORTCUTS
    } else {
        pcState.lastNonFkeysLandscapeTab = cur
        PC_LAND_TAB_FKEYS
    }
    PcModePrefs.setLandscapeTab(appPrefs, activeId, next)
    pcShortcutsEditMode = false
    refreshPcLandscapePane()
    refreshPcFnDrawerUi()
}

private fun normalizeLandscapeTab(raw: String): String = when (raw) {
    PC_LAND_TAB_SHORTCUTS, PC_LAND_TAB_NUMPAD, PC_LAND_TAB_FKEYS -> raw
    else -> PC_LAND_TAB_SHORTCUTS
}

private data class LandTabSpec(
    val key: String,
    val label: String,
    val contentDesc: String = label,
)

internal fun MainActivity.refreshPcLandscapePane() {
    if (!isPcLandscapeLayout()) return
    refreshPcMouseButtonsVisibility()
    applyPcLandscapeSwap()

    val tabsRow = findViewById<LinearLayout>(R.id.pc_land_tabs_row) ?: return
    val shortcutsScroll = findViewById<View>(R.id.pc_land_shortcuts_scroll) ?: return
    val numpadView = findViewById<View>(R.id.pc_land_numpad) ?: return
    val fkeysView = findViewById<View>(R.id.pc_land_fkeys) ?: return
    val wrap = findViewById<WrapLayout>(R.id.pc_shortcuts_wrap) ?: return
    val extraSections = findViewById<LinearLayout>(R.id.pc_land_extra_sections) ?: return

    val activeId = TvStore.activeId(appPrefs)
    val theme = ThemeManager.getActiveTheme(this)
    val baseSig = ThemeManager.getActiveBaseThemeSignature(this)
    val accent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    // Exact 3-tab pill bar: Shortcuts · Numpad · Fn  (+ More ▾ on the right)
    val tabs = listOf(
        LandTabSpec(PC_LAND_TAB_SHORTCUTS, getString(R.string.pc_land_tab_shortcuts)),
        LandTabSpec(PC_LAND_TAB_NUMPAD, getString(R.string.pc_land_tab_numpad)),
        LandTabSpec(PC_LAND_TAB_FKEYS, "Fn", getString(R.string.pc_land_tab_fkeys)),
    )

    val selectedTab = normalizeLandscapeTab(PcModePrefs.getLandscapeTab(appPrefs, activeId))
    if (selectedTab != PC_LAND_TAB_FKEYS) {
        pcState.lastNonFkeysLandscapeTab = selectedTab
    }

    // Rebuild borderless tab bar when signature changes
    val tabsSig = buildString {
        append(baseSig).append('|').append(accent).append('|').append(selectedTab)
        tabs.forEach { append('|').append(it.key).append(':').append(it.label) }
    }
    if (tabsRow.childCount == 0 || pcState.lastLandscapeTabsSig != tabsSig) {
        pcState.lastLandscapeTabsSig = tabsSig
        tabsRow.removeAllViews()
        tabs.forEachIndexed { idx, spec ->
            val active = spec.key == selectedTab
            val tabView = TextView(this).apply {
                text = spec.label
                contentDescription = spec.contentDesc
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(4), dp(12), dp(4))
                setTextColor(if (active) ColorUtil.contrastText(accent) else theme.secondaryText)
                background = if (active) {
                    GradientDrawable().apply {
                        cornerRadius = 99f * d
                        setColor(accent)
                    }
                } else {
                    null
                }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(28),
                ).also { if (idx > 0) it.marginStart = dp(4) }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (activeId != null && selectedTab != spec.key) {
                        PcModePrefs.setLandscapeTab(appPrefs, activeId, spec.key)
                        pcShortcutsEditMode = false
                        refreshPcLandscapePane()
                        refreshPcFnDrawerUi()
                    }
                }
            }
            tabsRow.addView(tabView)
        }
    }

    // Switch visible content pane
    when (selectedTab) {
        PC_LAND_TAB_NUMPAD -> {
            shortcutsScroll.visibility = View.GONE
            numpadView.visibility = View.VISIBLE
            fkeysView.visibility = View.GONE
            stylePcLandscapeNumpad(theme, accent)
            refreshPcFnDrawerUi()
            return
        }
        PC_LAND_TAB_FKEYS -> {
            shortcutsScroll.visibility = View.GONE
            numpadView.visibility = View.GONE
            fkeysView.visibility = View.VISIBLE
            refreshPcLandscapeFkeysLedState()
            refreshPcFnDrawerUi()
            return
        }
        else -> {
            shortcutsScroll.visibility = View.VISIBLE
            numpadView.visibility = View.GONE
            fkeysView.visibility = View.GONE
            refreshPcFnDrawerUi()
        }
    }

    val size = PcShortcutStore.getButtonSize(appPrefs)
    renderLandscapeAllShortcuts(wrap, extraSections, size, theme, baseSig, accent)
}

private fun MainActivity.renderLandscapeAllShortcuts(
    topWrap: WrapLayout,
    extraSections: LinearLayout,
    size: PcShortcutStore.ButtonSize,
    theme: ThemeConfig,
    baseSig: String,
    accent: Int,
) {
    val topBarKey = PcShortcutStore.Category.CUSTOM.key
    val showTopBar = PcShortcutStore.isCategoryVisible(appPrefs, topBarKey)
    val editMode = pcShortcutsEditMode && showTopBar
    val topItems = if (showTopBar) PcShortcutStore.listForCategoryKey(appPrefs, topBarKey) else emptyList()
    val pinnedApps = if (wifiPcMode) wifiPc.loadShortcuts() else emptyList()

    // Mirror the exact visible categories from the "More" menu (including PC Apps & Games on Wi-Fi PC)
    val moreCategories = PcShortcutStore.visibleMoreCategories(appPrefs, includePcApps = wifiPcMode)
        .filter { cat ->
            if (cat.key == PcShortcutStore.PC_APPS_CATEGORY_KEY) {
                pinnedApps.isNotEmpty()
            } else {
                PcShortcutStore.listForCategoryKey(appPrefs, cat.key).isNotEmpty()
            }
        }

    val sig = buildString {
        append("land_all|").append(baseSig).append('|').append(accent)
            .append('|').append(showTopBar).append('|').append(editMode).append('|').append(size.name)
            .append('|').append(wifiPcMode).append('|').append(isDemoActive())
            .append('|').append(wifiPc.isConnected()).append('|').append(wifiPc.sharingAvailability().name)
        topItems.forEach { append('|').append(it.id).append(':').append(it.label).append(':').append(it.spec) }
        moreCategories.forEach { cat ->
            append('#').append(cat.key).append(':').append(cat.label)
            if (cat.key == PcShortcutStore.PC_APPS_CATEGORY_KEY) {
                pinnedApps.forEach { append('|').append(it.id).append(':').append(it.title) }
            } else {
                PcShortcutStore.listForCategoryKey(appPrefs, cat.key)
                    .forEach { append('|').append(it.id).append(':').append(it.label).append(':').append(it.spec) }
            }
        }
    }
    if ((topWrap.childCount > 0 || extraSections.childCount > 0) && lastPcShortcutsSig == sig) return
    lastPcShortcutsSig = sig

    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    // 1. Top Bar shortcuts
    topWrap.removeAllViews()
    topWrap.hGapPx = dp(size.gapDp)
    topWrap.vGapPx = dp(size.gapDp)
    topWrap.visibility = if (showTopBar) View.VISIBLE else View.GONE

    if (showTopBar) {
        if (editMode) {
            topItems.forEach { item ->
                topWrap.addView(
                    PcShortcutsVisualEditor.buildOrganizeChip(
                        activity = this,
                        item = item,
                        categoryKey = topBarKey,
                        size = size,
                        theme = theme,
                        accentColor = accent,
                        onLongPressEdit = {
                            showPcShortcutDialog(appPrefs, editing = item) {
                                lastPcShortcutsSig = ""
                                refreshPcLandscapePane()
                            }
                        },
                    )
                )
            }
            PcShortcutsVisualEditor.attachLiveWrapDrag(
                dropContainer = topWrap,
                wrap = topWrap,
                categoryKey = topBarKey,
                onDropAtIndex = { draggedId, insertIndex ->
                    PcShortcutStore.moveShortcutToIndex(appPrefs, draggedId, topBarKey, insertIndex)
                    lastPcShortcutsSig = ""
                    refreshPcLandscapePane()
                },
            )
        } else {
            topWrap.setOnDragListener(null)
            topWrap.layoutTransition = null
            topItems.forEach { item ->
                topWrap.addView(
                    buildPcShortcutChip(
                        item = item,
                        size = size,
                        theme = theme,
                        onTap = { executePcShortcut(item) },
                        onLongPress = {
                            pcShortcutsEditMode = true
                            refreshPcLandscapePane()
                        },
                    )
                )
            }
        }

        val addChip = TextView(this).apply {
            tag = "wrap_ctrl"
            text = "+"
            textSize = size.textSp + 1f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
            setPadding(dp(size.padHDp), dp(size.padVDp - 1), dp(size.padHDp), dp(size.padVDp - 1))
            contentDescription = getString(R.string.pc_add_shortcut_top_desc)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(0)
                setStroke(dp(1), theme.btnGhostBorder)
            }
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showPcShortcutDialog(appPrefs, initialCategoryKey = topBarKey) {
                    lastPcShortcutsSig = ""
                    refreshPcLandscapePane()
                }
            }
        }
        topWrap.addView(addChip)

        if (editMode) {
            val doneChip = TextView(this).apply {
                tag = "wrap_ctrl"
                text = getString(R.string.common_done)
                textSize = size.textSp
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ColorUtil.contrastText(accent))
                setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
                contentDescription = getString(R.string.pc_finish_organizing_desc)
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(accent)
                }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    pcShortcutsEditMode = false
                    refreshPcLandscapePane()
                }
            }
            topWrap.addView(doneChip)
        }
    } else {
        topWrap.setOnDragListener(null)
        topWrap.layoutTransition = null
    }

    // 2. All visible "More" categories (including PC Apps & Games, Media, Display, Power, Misc, custom)
    extraSections.removeAllViews()
    extraSections.visibility = if (moreCategories.isNotEmpty() && !editMode) View.VISIBLE else View.GONE
    if (!editMode && moreCategories.isNotEmpty()) {
        val missingIcons = ArrayList<Pair<DeviceApp, ImageView>>()
        val chipIconPx = dp(when (size) {
            PcShortcutStore.ButtonSize.SMALL -> 15
            PcShortcutStore.ButtonSize.MEDIUM -> 17
            PcShortcutStore.ButtonSize.LARGE -> 19
        })

        moreCategories.forEachIndexed { idx, cat ->
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).also {
                    it.topMargin = if (idx == 0 && !showTopBar) dp(2) else dp(12)
                    it.bottomMargin = dp(6)
                }
            }
            headerRow.addView(TextView(this).apply {
                text = cat.localizedLabel(context).uppercase()
                textSize = 11f
                letterSpacing = 0.08f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.sectionLabel)
                applyPcCategoryHeaderIcon(cat.key, theme.sectionLabel, iconSizeDp = 13)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (cat.key == PcShortcutStore.PC_APPS_CATEGORY_KEY) {
                headerRow.addView(TextView(this).apply {
                    text = getString(R.string.pc_sheet_add_app)
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(accent)
                    setPadding(dp(8), dp(2), dp(2), dp(2))
                    setOnClickListener { v ->
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        showPcAppPickerDialog(this@renderLandscapeAllShortcuts, wifiPc) {
                            lastPcShortcutsSig = ""
                            refreshPcLandscapePane()
                        }
                    }
                })
            }
            extraSections.addView(headerRow)

            val catWrap = WrapLayout(this).apply {
                hGapPx = dp(size.gapDp)
                vGapPx = dp(size.gapDp)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }

            if (cat.key == PcShortcutStore.PC_APPS_CATEGORY_KEY) {
                pinnedApps.forEach { app ->
                    val chip = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
                        background = GradientDrawable().apply {
                            cornerRadius = 10f * d
                            setColor(theme.circleBtnBg)
                            setStroke(dp(1), theme.btnGhostBorder)
                        }
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { v ->
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            if (isDemoActive()) {
                                showDemoAction("Launch ${app.title}")
                                return@setOnClickListener
                            }
                            if (!wifiPc.isConnected()) {
                                Toast.makeText(v.context, getString(R.string.pc_not_connected_wifi_reconnecting), Toast.LENGTH_SHORT).show()
                                reconnectActivePc()
                                return@setOnClickListener
                            }
                            maybeAutoSwitchLinkedTvOnInput()
                            wifiPc.launchApp(app.id)
                        }
                        setOnLongClickListener { v ->
                            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            showPcMoreCategoriesSheet(startInEditMode = true)
                            true
                        }
                    }
                    val iconView = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        layoutParams = LinearLayout.LayoutParams(chipIconPx, chipIconPx).also { it.marginEnd = dp(6) }
                    }
                    val cached = wifiPc.loadCachedAppIconMemoryOnly(app.id)
                    if (cached != null) {
                        iconView.setImageBitmap(cached)
                        iconView.imageTintList = null
                    } else {
                        iconView.setImageResource(R.drawable.ic_apps)
                        iconView.imageTintList = ColorStateList.valueOf(theme.secondaryText)
                        missingIcons.add(app to iconView)
                    }
                    chip.addView(iconView)
                    chip.addView(TextView(this).apply {
                        text = app.title
                        textSize = size.textSp
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(theme.primaryText)
                        maxLines = 1
                    })
                    catWrap.addView(chip)
                }
            } else {
                PcShortcutStore.listForCategoryKey(appPrefs, cat.key).forEach { item ->
                    catWrap.addView(
                        buildPcShortcutChip(
                            item = item,
                            size = size,
                            theme = theme,
                            onTap = { executePcShortcut(item) },
                            onLongPress = { showPcMoreCategoriesSheet(startInEditMode = true) },
                        )
                    )
                }
            }
            extraSections.addView(catWrap)
        }

        if (missingIcons.isNotEmpty()) {
            val gen = switchGeneration
            AppExecutors.io {
                missingIcons.forEach { (app, iv) ->
                    val bmp = wifiPc.loadCachedAppIcon(app.id) ?: return@forEach
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen && iv.isAttachedToWindow) {
                            iv.imageTintList = null
                            iv.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }
    }
}
