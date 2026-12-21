package com.nic.lgpower.quickaccess

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.widgets.WidgetCommand


/** Direct, simple PC keyboard typing panel (no autocorrect fight, reliable Backspace & Enter). */
internal fun QuickPadActivity.renderPcKeyboardPanel(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val sink = pcSink()

    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }

    val inputRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = UiKit.roundedBg(theme.windowBg, 14f * d, strokeWidthPx = dp(1), strokeColor = theme.divider)
        setPadding(dp(12), dp(6), dp(8), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48),
        )
    }

    var lastSent = ""
    var resetting = false

    val input = PcKeyEditText(this).apply {
        hint = "Type to send to ${targetDevice.name}…"
        textSize = 15f
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x88))
        background = null
        isSingleLine = true
        // Plain text with autocorrect disabled so every character & backspace maps 1:1 to PC HID keys
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
    }
    activeKeyboardInput = input

    fun clearBuffer() {
        resetting = true
        lastSent = ""
        input.setText("")
        resetting = false
    }

    input.onEmptyBackspace = {
        if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_BACKSPACE)
    }
    input.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
            if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_ENTER)
            clearBuffer()
            true
        } else false
    }
    input.setOnKeyListener { _, keyCode, ev ->
        if (ev.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> if (input.text.isNullOrEmpty()) {
                    if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_BACKSPACE)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_ENTER -> {
                    if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_ENTER)
                    clearBuffer()
                    return@setOnKeyListener true
                }
            }
        }
        false
    }
    input.doAfterTextChanged { editable ->
        if (resetting) return@doAfterTextChanged
        val now = editable?.toString().orEmpty()
        if (now == lastSent) return@doAfterTextChanged
        if (!sink.isConnected()) {
            lastSent = now
            return@doAfterTextChanged
        }
        var common = 0
        val minLen = minOf(lastSent.length, now.length)
        while (common < minLen && lastSent[common] == now[common]) common++
        val deletes = lastSent.length - common
        val additions = now.substring(common)
        repeat(deletes) { sink.sendKeyTap(HidProtocol.KEY_BACKSPACE) }
        if (additions.isNotEmpty()) sink.sendText(additions)
        lastSent = now
    }
    inputRow.addView(input)

    val clearBtn = ImageButton(this).apply {
        setImageResource(R.drawable.ic_close)
        imageTintList = ColorStateList.valueOf(theme.secondaryText)
        background = null
        contentDescription = "Clear"
        layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        setOnClickListener { clearBuffer() }
    }
    inputRow.addView(clearBtn)
    panel.addView(inputRow)

    // Compact PC Special Key Row: Esc, Tab, Win, Backspace, Enter
    val keysRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(42),
        ).apply { topMargin = dp(10) }
    }
    val specialKeys = listOf(
        "Esc" to HidProtocol.KEY_ESC,
        "Tab" to HidProtocol.KEY_TAB,
        "Win" to -1,
        "⌫" to HidProtocol.KEY_BACKSPACE,
        "↵ Enter" to HidProtocol.KEY_ENTER,
    )
    specialKeys.forEachIndexed { idx, (label, hidCode) ->
        keysRow.addView(TextView(this).apply {
            text = label
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(theme.primaryText)
            background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (sink.isConnected()) {
                    if (hidCode == -1) {
                        sink.sendKeyTap(0, HidProtocol.MOD_LEFT_GUI)
                    } else {
                        sink.sendKeyTap(hidCode)
                    }
                } else {
                    Toast.makeText(this@renderPcKeyboardPanel, "${targetDevice.name} is not connected", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }
    panel.addView(keysRow)

    // Arrow keys row for quick cursor/menu navigation while typing
    val arrowRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(40),
        ).apply { topMargin = dp(8) }
    }
    val arrows = listOf(
        R.drawable.ic_arrow_left to HidProtocol.KEY_LEFT,
        R.drawable.ic_arrow_down to HidProtocol.KEY_DOWN,
        R.drawable.ic_arrow_up to HidProtocol.KEY_UP,
        R.drawable.ic_arrow_right to HidProtocol.KEY_RIGHT,
    )
    arrows.forEachIndexed { idx, (iconRes, hidCode) ->
        arrowRow.addView(ImageButton(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (sink.isConnected()) sink.sendKeyTap(hidCode)
            }
        })
    }
    panel.addView(arrowRow)

    padHost.addView(panel)

    // Pop up the soft keyboard immediately when entering Keyboard mode
    input.post {
        input.requestFocus()
        WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime())
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }
}

/** Scrollable grid of saved PC keyboard shortcuts & system actions. */
internal fun QuickPadActivity.renderPcShortcutsPanel(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val shortcuts = PcShortcutStore.listForDevice(prefs, targetDevice.id)

    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }
    if (shortcuts.isEmpty()) {
        scroll.addView(TextView(this).apply {
            text = "No PC shortcuts saved yet"
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(theme.secondaryText)
            setPadding(dp(16), dp(36), dp(16), dp(36))
        })
        padHost.addView(scroll)
        return
    }

    val wrap = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
        setPadding(dp(2), dp(4), dp(2), dp(4))
    }
    shortcuts.forEach { item ->
        val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
        val isDanger = sys == PcShortcutStore.SystemAction.SHUTDOWN || sys == PcShortcutStore.SystemAction.REBOOT
        val textColor = if (isDanger) 0xFFFF6B6B.toInt() else theme.primaryText
        wrap.addView(TextView(this).apply {
            text = item.label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor)
            background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
            setPadding(dp(13), dp(9), dp(13), dp(9))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                AppExecutors.io {
                    val outcome = QuickActionExecutor.executePcShortcut(
                        this@renderPcShortcutsPanel,
                        prefs,
                        targetDevice.id,
                        item.spec,
                        item.label,
                    )
                    if (!outcome.ok && outcome.message != null) {
                        runOnUiThread {
                            if (!isFinishing) Toast.makeText(this@renderPcShortcutsPanel, outcome.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        })
    }
    scroll.addView(wrap)
    padHost.addView(scroll)
}

/** Scrollable grid of saved App Shortcuts (PC Apps & Steam Games for Wi-Fi PC, or TV Apps for TVs). */
internal fun QuickPadActivity.renderAppsPanel(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val apps = loadSavedAppsForTarget()

    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }
    val wrap = WrapLayout(this).apply {
        hGapPx = dp(8)
        vGapPx = dp(8)
        setPadding(dp(2), dp(4), dp(2), dp(4))
    }
    val accent = DeviceCapabilities.badgeColor(targetDevice)
    val isWifiPc = TvStore.isWifiPc(targetDevice)
    val wifiPc = if (isWifiPc) WifiPcClient.getInstance(this) else null
    val webOs = if (!isWifiPc) WebOsClient(this) else null

    apps.forEach { app ->
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
            setPadding(dp(10), dp(8), dp(12), dp(8))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                launchSavedApp(app)
            }
        }
        val rawIcon = if (isWifiPc) {
            wifiPc?.loadCachedAppIcon(app.id)
        } else {
            webOs?.loadCachedIcon(app.id)
        }
        val iconBmp = if (rawIcon != null) {
            IconRenderer.toCircle(rawIcon, cacheKey = "qpad_${app.id}")
        } else {
            IconRenderer.makeLetterCircle(app.title, accent, dp(26))
        }
        chip.addView(ImageView(this).apply {
            setImageBitmap(iconBmp)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) }
        })
        chip.addView(TextView(this).apply {
            text = app.title
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            maxLines = 1
        })
        wrap.addView(chip)
    }
    scroll.addView(wrap)
    padHost.addView(scroll)
}

internal fun QuickPadActivity.loadSavedAppsForTarget(): List<WebOsClient.TvApp> =
    QuickAccessPrefs.loadSavedAppShortcuts(this, prefs, targetDevice)

internal fun QuickPadActivity.launchSavedApp(app: WebOsClient.TvApp) {
    val dev = targetDevice
    AppExecutors.io {
        val isActive = dev.id == TvStore.activeId(prefs)
        val err: String? = when {
            TvStore.isWifiPc(dev) -> {
                val wifi = QuickActionExecutor.ensureWifiPcConnected(this, dev)
                if (wifi != null) {
                    wifi.launchApp(app.id)
                    HomeNetworkDetector.recordHomeNetwork(this, prefs)
                    null
                } else "${dev.name} is not connected"
            }
            TvStore.isRoku(dev) -> {
                val res = RokuClient(this).launchApp(app.id, dev.ip)
                if (res is WebOsClient.Result.Success) {
                    HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                } else (res as? WebOsClient.Result.Error)?.message ?: "Could not launch ${app.title}"
            }
            TvStore.isSamsung(dev) -> {
                val samsung = SamsungTvClient(this)
                val res = if (isActive && dev.ip == samsung.tvIp) {
                    samsung.launchApp(app.id)
                } else {
                    samsung.launchAppOnTarget(dev.ip, dev.clientKey, app.id)
                }
                if (res is SamsungTvClient.Result.Error) res.message else null
            }
            TvStore.isAndroidTvFamily(dev) -> {
                val shield = ShieldClient(this)
                val res = if (isActive && dev.ip == shield.deviceIp) {
                    shield.launchApp(app.id)
                } else {
                    shield.launchAppOnTarget(dev, app.id)
                }
                if (res is WebOsClient.Result.Error) res.message else null
            }
            TvStore.isLgTv(dev) -> {
                val client = WebOsClient(this)
                val res = if (isActive && dev.ip == client.tvIp) {
                    QuickActionExecutor.runActiveLgWithRetry(client) { client.launchApp(app.id) }
                } else {
                    client.sendQuickActionToTarget(ip = dev.ip, macStr = dev.mac, clientKey = dev.clientKey, action = "launch:${app.id}")
                }
                if (res is WebOsClient.Result.Success) {
                    HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                } else (res as? WebOsClient.Result.Error)?.message ?: "Accept pairing on ${dev.name}"
            }
            else -> "App launching not supported on ${dev.name}"
        }
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            val msg = err ?: "Launching ${app.title}"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun QuickPadActivity.hideSoftKeyboard() {
    val view = activeKeyboardInput ?: currentFocus ?: return
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(view.windowToken, 0)
}

internal fun QuickPadActivity.renderDpadGrid(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val accent = TvStore.effectiveAccent(targetDevice) ?: ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg

    val grid = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }

    fun makeCell(iconRes: Int?, label: String?, accentFill: Boolean = false, onTap: (() -> Unit)?): View {
        if (onTap == null) {
            return View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            }
        }
        val bgColor = if (accentFill) accent else theme.circleBtnBg
        val fgColor = if (accentFill) ColorUtil.contrastText(accent) else theme.circleBtnIconTint
        return if (iconRes != null) {
            ImageButton(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(fgColor)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = label
                background = UiKit.roundedBg(bgColor, 18f * d)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onTap()
                }
            }
        } else {
            TextView(this).apply {
                text = label
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(fgColor)
                background = UiKit.roundedBg(bgColor, 18f * d)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onTap()
                }
            }
        }
    }

    fun addRow(cells: List<View>) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        cells.forEach { row.addView(it) }
        grid.addView(row)
    }

    val topRightAction = when (targetDevice.type) {
        TvStore.TYPE_WEBOS, TvStore.TYPE_SAMSUNG, TvStore.TYPE_ROKU, TvStore.TYPE_ANDROID_TV ->
            QuickAccessPrefs.MiniAction.INPUT
        else -> QuickAccessPrefs.MiniAction.MUTE
    }
    addRow(listOf(
        if (caps.supportsTvNav) {
            makeCell(R.drawable.ic_home, "Home") { fireAction(QuickAccessPrefs.MiniAction.HOME) }
        } else {
            makeCell(null, null, onTap = null)
        },
        makeCell(R.drawable.ic_arrow_up, "Up") { fireAction(QuickAccessPrefs.MiniAction.UP) },
        makeCell(topRightAction.iconFor(caps), topRightAction.labelFor(caps)) {
            if (topRightAction == QuickAccessPrefs.MiniAction.INPUT && QuickPadActivity.PadMode.INPUTS in availableModes) {
                activeMode = QuickPadActivity.PadMode.INPUTS
                renderModeTabs(theme)
                renderPadSurface(theme)
            } else {
                fireAction(topRightAction)
            }
        },
    ))
    addRow(listOf(
        makeCell(R.drawable.ic_arrow_left, "Left") { fireAction(QuickAccessPrefs.MiniAction.LEFT) },
        makeCell(null, "OK", accentFill = true) { fireAction(QuickAccessPrefs.MiniAction.OK) },
        makeCell(R.drawable.ic_arrow_right, "Right") { fireAction(QuickAccessPrefs.MiniAction.RIGHT) },
    ))
    addRow(listOf(
        if (caps.supportsTvNav) {
            makeCell(R.drawable.ic_android_back, "Back") { fireAction(QuickAccessPrefs.MiniAction.BACK) }
        } else {
            makeCell(null, null, onTap = null)
        },
        makeCell(R.drawable.ic_arrow_down, "Down") { fireAction(QuickAccessPrefs.MiniAction.DOWN) },
        if (caps.supportsTvNav) {
            makeCell(R.drawable.ic_settings, QuickAccessPrefs.MiniAction.MENU.labelFor(caps)) {
                fireAction(QuickAccessPrefs.MiniAction.MENU)
            }
        } else {
            makeCell(null, null, onTap = null)
        },
    ))
    padHost.addView(grid)
}

internal fun QuickPadActivity.renderInputsPanel(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val dev = targetDevice

    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }
    val listCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(2), dp(2), dp(2), dp(6))
    }
    scroll.addView(listCol)
    padHost.addView(scroll)

    fun renderList(inputs: List<WebOsClient.InputSource>, loading: Boolean) {
        listCol.removeAllViews()
        if (inputs.isEmpty()) {
            listCol.addView(TextView(this).apply {
                text = if (loading) "Loading inputs from ${dev.name}…" else "No inputs found on ${dev.name}"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(theme.secondaryText)
                setPadding(dp(12), dp(40), dp(12), dp(12))
            })
            return
        }
        val wrap = WrapLayout(this).apply {
            hGapPx = dp(8)
            vGapPx = dp(8)
        }
        inputs.forEach { inp ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
                setPadding(dp(14), dp(11), dp(14), dp(11))
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    switchInputOnTarget(inp)
                }
            }
            chip.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_input)
                imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) }
            })
            chip.addView(TextView(this).apply {
                text = inp.label
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.primaryText)
                maxLines = 1
            })
            wrap.addView(chip)
        }
        listCol.addView(wrap)
    }

    // Show cached LG inputs or standard Roku inputs immediately, then refresh live in background
    val initial = when (dev.type) {
        TvStore.TYPE_WEBOS -> WebOsClient(this).cachedInputsForTv(dev.id)
        TvStore.TYPE_ROKU -> listOf(
            WebOsClient.InputSource("tvinput.hdmi1", "HDMI 1"),
            WebOsClient.InputSource("tvinput.hdmi2", "HDMI 2"),
            WebOsClient.InputSource("tvinput.hdmi3", "HDMI 3"),
            WebOsClient.InputSource("tvinput.hdmi4", "HDMI 4"),
            WebOsClient.InputSource("tvinput.dtv", "Live TV"),
        )
        else -> emptyList()
    }
    renderList(initial, loading = true)

    AppExecutors.io {
        val live = when (dev.type) {
            TvStore.TYPE_WEBOS -> {
                val client = WebOsClient(this)
                if (dev.id == TvStore.activeId(prefs) && dev.ip == client.tvIp) {
                    client.getExternalInputList().first
                } else {
                    client.cachedInputsForTv(dev.id).ifEmpty {
                        listOf(
                            WebOsClient.InputSource("HDMI_1", "HDMI 1"),
                            WebOsClient.InputSource("HDMI_2", "HDMI 2"),
                            WebOsClient.InputSource("HDMI_3", "HDMI 3"),
                            WebOsClient.InputSource("HDMI_4", "HDMI 4"),
                        )
                    }
                }
            }
            TvStore.TYPE_ROKU -> RokuClient(this).listInputs(dev.ip).ifEmpty { initial }
            else -> emptyList()
        }
        runOnUiThread {
            if (!isFinishing && activeMode == QuickPadActivity.PadMode.INPUTS && targetDevice.id == dev.id) {
                renderList(live.ifEmpty { initial }, loading = false)
            }
        }
    }
}

internal fun QuickPadActivity.switchInputOnTarget(inp: WebOsClient.InputSource) {
    val dev = targetDevice
    AppExecutors.io {
        val err: String? = when (dev.type) {
            TvStore.TYPE_WEBOS -> {
                val client = WebOsClient(this)
                val res = if (dev.id == TvStore.activeId(prefs) && dev.ip == client.tvIp) {
                    QuickActionExecutor.runActiveLgWithRetry(client) { client.switchInput(inp.id) }
                } else {
                    client.switchInputForLinkedTv(dev.ip, dev.clientKey, inp.id).first
                }
                if (res is WebOsClient.Result.Success) {
                    HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                } else (res as? WebOsClient.Result.Error)?.message ?: "Could not switch to ${inp.label}"
            }
            TvStore.TYPE_ROKU -> {
                val res = RokuClient(this).launchApp(inp.id, dev.ip)
                if (res is WebOsClient.Result.Success) {
                    HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                } else (res as? WebOsClient.Result.Error)?.message ?: "Could not switch to ${inp.label}"
            }
            else -> null
        }
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            Toast.makeText(this, err ?: "Switching to ${inp.label}", Toast.LENGTH_SHORT).show()
            if (err == null) finishAndRemoveTask()
        }
    }
}

internal fun QuickPadActivity.addMouseClickButtons(theme: ThemeConfig, onLeft: () -> Unit, onRight: () -> Unit) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    mouseBtnRow.visibility = View.VISIBLE
    val left = TextView(this).apply {
        text = "Left Click"
        textSize = 13.5f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(theme.primaryText)
        background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(8)
        }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onLeft()
        }
    }
    val right = TextView(this).apply {
        text = "Right Click"
        textSize = 13.5f
        setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(theme.primaryText)
        background = UiKit.roundedBg(theme.circleBtnBg, 14f * d)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onRight()
        }
    }
    mouseBtnRow.addView(left)
    mouseBtnRow.addView(right)
}

