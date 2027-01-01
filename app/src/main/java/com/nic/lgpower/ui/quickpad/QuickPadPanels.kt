package com.nic.lgpower.ui.quickpad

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
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor
import com.nic.lgpower.ui.confirmMessage
import com.nic.lgpower.ui.pc.applyPcShortcutMediaIcon
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.showWarningSheet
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
    var cursorPos = 0
    var resetting = false
    var pendingEdit: Runnable? = null

    val input = PcKeyEditText(this).apply {
        hint = getString(R.string.quickpad_type_hint_fmt, targetDevice.name)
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

    fun cancelPendingEdit() {
        pendingEdit?.let { input.removeCallbacks(it) }
        pendingEdit = null
    }

    fun flushPendingEdit() {
        cancelPendingEdit()
        val now = input.text?.toString().orEmpty()
        val edit = com.nic.lgpower.devices.pc.PcKeyboardLogic.computeCursorEdit(
            previous = lastSent,
            current = now,
            previousCursor = cursorPos,
            currentSelectionEnd = input.selectionEnd,
        )
        if (edit.isNoOp) return
        if (!sink.isConnected()) {
            lastSent = now
            cursorPos = now.length
            return
        }
        if (edit.cursorDelta < 0) {
            sink.sendKeyRepeat(HidProtocol.KEY_LEFT, -edit.cursorDelta)
        } else if (edit.cursorDelta > 0) {
            sink.sendKeyRepeat(HidProtocol.KEY_RIGHT, edit.cursorDelta)
        }
        if (edit.backspaces > 0) {
            sink.sendKeyRepeat(HidProtocol.KEY_BACKSPACE, edit.backspaces)
        }
        if (edit.textToType.isNotEmpty()) {
            sink.sendText(edit.textToType)
        }
        lastSent = now
        cursorPos = edit.newCursor
    }

    fun clearBuffer() {
        cancelPendingEdit()
        resetting = true
        lastSent = ""
        cursorPos = 0
        input.setText("")
        resetting = false
    }

    input.onEmptyBackspace = {
        flushPendingEdit()
        if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_BACKSPACE)
    }
    input.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
            flushPendingEdit()
            if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_ENTER)
            clearBuffer()
            true
        } else false
    }
    input.setOnKeyListener { _, keyCode, ev ->
        if (ev.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> if (input.text.isNullOrEmpty()) {
                    flushPendingEdit()
                    if (sink.isConnected()) sink.sendKeyTap(HidProtocol.KEY_BACKSPACE)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_ENTER -> {
                    flushPendingEdit()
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
        val preview = com.nic.lgpower.devices.pc.PcKeyboardLogic.computeCursorEdit(
            previous = lastSent,
            current = now,
            previousCursor = cursorPos,
            currentSelectionEnd = input.selectionEnd,
        )
        if (preview.isNoOp) {
            cancelPendingEdit()
            return@doAfterTextChanged
        }
        if (preview.shouldCoalesce || pendingEdit != null) {
            cancelPendingEdit()
            val task = Runnable {
                pendingEdit = null
                flushPendingEdit()
            }
            pendingEdit = task
            input.postDelayed(task, 220L)
        } else {
            flushPendingEdit()
        }
    }
    input.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            if (pendingEdit != null) {
                flushPendingEdit()
            } else {
                cancelPendingEdit()
            }
        }
    })
    inputRow.addView(input)

    val clearBtn = ImageButton(this).apply {
        setImageResource(R.drawable.ic_close)
        scaleType = ImageView.ScaleType.CENTER
        imageTintList = ColorStateList.valueOf(theme.secondaryText)
        background = null
        contentDescription = getString(R.string.common_clear)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { clearBuffer() }
    }
    inputRow.addView(clearBtn)
    panel.addView(inputRow)

    // Compact PC Special Key Row: Esc, Tab, Win / ⌘ Cmd, Backspace, Enter
    val isMac = com.nic.lgpower.devices.pc.PcModePrefs.getHostOs(prefs, targetDevice.id).isMacOs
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
        (if (isMac) "⌘ Cmd" else "Win") to -1,
        "⌫" to HidProtocol.KEY_BACKSPACE,
        "↵ Enter" to HidProtocol.KEY_ENTER,
    )
    specialKeys.forEachIndexed { idx, (label, hidCode) ->
        keysRow.addView(TextView(this).apply {
            text = label
            contentDescription = if (hidCode == HidProtocol.KEY_BACKSPACE) getString(R.string.pc_key_backspace_desc) else label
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
                    if (hidCode == HidProtocol.KEY_BACKSPACE && !input.text.isNullOrEmpty()) {
                        input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                        input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
                        return@setOnClickListener
                    }
                    flushPendingEdit()
                    if (hidCode == -1) {
                        sink.sendKeyTap(0, HidProtocol.MOD_LEFT_GUI)
                    } else {
                        sink.sendKeyTap(hidCode)
                        if (hidCode == HidProtocol.KEY_ENTER) {
                            clearBuffer()
                        }
                    }
                } else {
                    Toast.makeText(this@renderPcKeyboardPanel, getString(R.string.quickpad_device_not_connected_fmt, targetDevice.name), Toast.LENGTH_SHORT).show()
                }
            }
        })
    }
    panel.addView(keysRow)

    // Arrow keys row for quick cursor/menu navigation while typing
    val arrowRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(40),
        ).apply { topMargin = dp(8) }
    }
    val arrows = listOf(
        Triple(R.drawable.ic_arrow_left, HidProtocol.KEY_LEFT, getString(R.string.pc_key_left_desc)),
        Triple(R.drawable.ic_arrow_up, HidProtocol.KEY_UP, getString(R.string.pc_key_up_desc)),
        Triple(R.drawable.ic_arrow_down, HidProtocol.KEY_DOWN, getString(R.string.pc_key_down_desc)),
        Triple(R.drawable.ic_arrow_right, HidProtocol.KEY_RIGHT, getString(R.string.pc_key_right_desc)),
    )
    arrows.forEachIndexed { idx, (iconRes, hidCode, desc) ->
        arrowRow.addView(ImageButton(this).apply {
            setImageResource(iconRes)
            contentDescription = desc
            imageTintList = ColorStateList.valueOf(theme.circleBtnIconTint)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                if (sink.isConnected()) {
                    sink.sendKeyTap(hidCode)
                } else {
                    Toast.makeText(this@renderPcKeyboardPanel, getString(R.string.quickpad_device_not_connected_fmt, targetDevice.name), Toast.LENGTH_SHORT).show()
                }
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

/**
 * Lightweight text-entry panel for TVs, streaming boxes, and media centers launched from
 * home-screen widgets. NVIDIA Shield / Android TV stream live character deltas & backspaces
 * immediately as you type (matching the in-app keyboard dialog), while other TVs send on Submit.
 */
internal fun QuickPadActivity.renderTvKeyboardPanel(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val accent = TvStore.effectiveAccent(targetDevice) ?: theme.btnAccentBg
    val isShieldOrAtv = TvStore.isShield(targetDevice) || TvStore.isAndroidTv(targetDevice)
    val isDemo = com.nic.lgpower.core.DemoMode.isDemoDevice(targetDevice)
    val dangerColor = ColorUtil.dangerText(theme.surfaceBg)
    val shield = if (isShieldOrAtv) shieldClientFor(targetDevice) else null

    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    val statusText = TextView(this).apply {
        textSize = 12f
        setTextColor(theme.secondaryText)
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(8) }
    }
    panel.addView(statusText)

    val inputRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48),
        )
    }
    val input = PcKeyEditText(this).apply {
        hint = getString(R.string.quickpad_type_hint_fmt, targetDevice.name)
        textSize = 15f
        setTextColor(theme.primaryText)
        setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x88))
        background = UiKit.roundedBg(theme.windowBg, 14f * d, strokeWidthPx = dp(1), strokeColor = theme.divider)
        setPadding(dp(14), 0, dp(14), 0)
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        inputType = if (isShieldOrAtv) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(8)
        }
    }
    activeKeyboardInput = input

    val sendBtn = TextView(this).apply {
        text = getString(R.string.common_send)
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(ColorUtil.contrastText(accent))
        gravity = Gravity.CENTER
        background = UiKit.roundedBg(accent, 14f * d)
        UiKit.applyRipple(this, theme, radiusDp = 14f)
        setPadding(dp(16), 0, dp(16), 0)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.MATCH_PARENT,
        )
    }

    var syncedText = ""
    var shieldWorkerSyncedText = ""
    var shieldUserEdited = false
    var resetting = false
    var shieldPendingEdit: Runnable? = null
    val shieldPendingTarget = java.util.concurrent.atomic.AtomicReference<Pair<String, Int>?>(null)
    val shieldDrainActive = java.util.concurrent.atomic.AtomicBoolean(false)

    fun cancelShieldPendingEdit() {
        shieldPendingEdit?.let { input.removeCallbacks(it) }
        shieldPendingEdit = null
    }

    fun drainShieldQuickPadOnWorker(sh: ShieldClient) {
        while (true) {
            val target = shieldPendingTarget.getAndSet(null)
            if (target == null) {
                shieldDrainActive.set(false)
                if (shieldPendingTarget.get() != null && shieldDrainActive.compareAndSet(false, true)) {
                    continue
                }
                break
            }
            val (targetText, cursorPos) = target
            val authoritative = sh.hasAuthoritativeImeState()
            val edit = com.nic.lgpower.devices.androidtv.ShieldKeyboardLogic.computeEdit(
                shieldWorkerSyncedText,
                targetText,
            )
            if (edit.isNoOp && (!authoritative || sh.currentImeText() == targetText)) continue
            shieldWorkerSyncedText = targetText
            maybeAutoSwitchLinkedTv()
            val res = sh.applyTextEdit(
                deletes = edit.deletes,
                inserts = edit.inserts,
                fullText = targetText,
                cursorPos = cursorPos,
            )
            runOnUiThread {
                if (isFinishing || isDestroyed || !statusText.isAttachedToWindow) return@runOnUiThread
                when (res) {
                    is com.nic.lgpower.core.CommandResult.Success -> {
                        statusText.visibility = View.GONE
                    }
                    is com.nic.lgpower.core.CommandResult.Error -> {
                        statusText.text = res.message
                        statusText.setTextColor(dangerColor)
                        statusText.visibility = View.VISIBLE
                    }
                    is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                        statusText.text = getString(R.string.quickpad_pair_auth_first_fmt, targetDevice.name)
                        statusText.setTextColor(dangerColor)
                        statusText.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    fun flushShieldQuickPadEdit() {
        val sh = shield ?: return
        cancelShieldPendingEdit()
        val now = input.text?.toString().orEmpty()
        val cursorPos = input.selectionEnd.takeIf { it >= 0 } ?: now.length
        val edit = com.nic.lgpower.devices.androidtv.ShieldKeyboardLogic.computeEdit(syncedText, now)
        if (edit.isNoOp && (!sh.hasAuthoritativeImeState() || sh.currentImeText() == now)) return
        syncedText = now
        shieldPendingTarget.set(now to cursorPos)
        if (shieldDrainActive.compareAndSet(false, true)) {
            val devId = targetDevice.id
            AppExecutors.forDevice(devId) { drainShieldQuickPadOnWorker(sh) }
        }
    }

    if (shield != null && !isDemo) {
        shield.resumeConnection(forceStart = true)
        val initialIme = shield.currentImeText()
        if (initialIme.isNotEmpty()) {
            syncedText = initialIme
            shieldWorkerSyncedText = initialIme
            input.setText(initialIme)
            input.setSelection(initialIme.length)
        }
        val brandLabel = if (TvStore.isAndroidTv(targetDevice)) "Android TV" else "Shield"
        if (!shield.hasActiveImeField()) {
            statusText.text = getString(R.string.remote_select_field_shield_fmt, brandLabel)
            statusText.setTextColor(theme.secondaryText)
            statusText.visibility = View.VISIBLE
        }
        val mouseClient = if (!TvStore.isAndroidTv(targetDevice)) {
            com.nic.lgpower.devices.androidtv.ShieldMouseClient.getInstance(this)
        } else null
        val focusCb: (Boolean) -> Unit = { hasField ->
            runOnUiThread {
                if (isFinishing || isDestroyed || !statusText.isAttachedToWindow) return@runOnUiThread
                val active = hasField || shield.hasActiveImeField()
                if (active) {
                    statusText.visibility = View.GONE
                    val live = shield.currentImeText()
                    if (!shieldUserEdited && input.text.isNullOrEmpty() && live.isNotEmpty()) {
                        resetting = true
                        syncedText = live
                        shieldWorkerSyncedText = live
                        input.setText(live)
                        input.setSelection(live.length)
                        resetting = false
                    }
                } else {
                    statusText.text = getString(R.string.remote_select_field_shield_fmt, brandLabel)
                    statusText.setTextColor(theme.secondaryText)
                    statusText.visibility = View.VISIBLE
                }
            }
        }
        shield.onImeFocusChanged = focusCb
        mouseClient?.addImeFocusListener(focusCb)
        input.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (shieldPendingEdit != null) {
                    flushShieldQuickPadEdit()
                } else {
                    cancelShieldPendingEdit()
                }
                if (shield.onImeFocusChanged === focusCb) shield.onImeFocusChanged = null
                mouseClient?.removeImeFocusListener(focusCb)
            }
        })

        val devId = targetDevice.id
        input.onEmptyBackspace = {
            cancelShieldPendingEdit()
            AppExecutors.forDevice(devId) {
                maybeAutoSwitchLinkedTv()
                shield.sendBackspace(1)
            }
        }
        input.setOnKeyListener { _, keyCode, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DEL && input.text.isNullOrEmpty()) {
                cancelShieldPendingEdit()
                AppExecutors.forDevice(devId) {
                    maybeAutoSwitchLinkedTv()
                    shield.sendBackspace(1)
                }
                true
            } else false
        }
        input.doAfterTextChanged { editable ->
            if (resetting) return@doAfterTextChanged
            shieldUserEdited = true
            val current = editable?.toString().orEmpty()
            val preview = com.nic.lgpower.devices.androidtv.ShieldKeyboardLogic.computeEdit(syncedText, current)
            if (preview.isNoOp && (!shield.hasAuthoritativeImeState() || shield.currentImeText() == current)) {
                cancelShieldPendingEdit()
                return@doAfterTextChanged
            }
            val needsDebounce = !shield.hasAuthoritativeImeState() && (preview.shouldCoalesce || shieldPendingEdit != null)
            if (needsDebounce) {
                cancelShieldPendingEdit()
                val task = Runnable {
                    shieldPendingEdit = null
                    flushShieldQuickPadEdit()
                }
                shieldPendingEdit = task
                input.postDelayed(task, 140L)
            } else {
                flushShieldQuickPadEdit()
            }
        }
    }

    fun submitText() {
        val text = input.text?.toString().orEmpty()
        if (!sendBtn.isEnabled) return
        if (isDemo) {
            sendBtn.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            resetting = true
            syncedText = ""
            input.setText("")
            resetting = false
            statusText.text = getString(R.string.quickpad_sent_to_fmt, targetDevice.name)
            statusText.setTextColor(theme.secondaryText)
            statusText.visibility = View.VISIBLE
            return
        }
        if (shield != null) {
            cancelShieldPendingEdit()
            val cursorPos = input.selectionEnd.takeIf { it >= 0 } ?: text.length
            syncedText = text
            shieldPendingTarget.set(text to cursorPos)
            sendBtn.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            sendBtn.isEnabled = false
            sendBtn.alpha = 0.6f
            val dev = targetDevice
            AppExecutors.forDevice(dev.id) {
                maybeAutoSwitchLinkedTv()
                if (shieldDrainActive.compareAndSet(false, true)) {
                    drainShieldQuickPadOnWorker(shield)
                }
                val res = shield.sendEnter()
                if (res is com.nic.lgpower.core.CommandResult.Success) {
                    shieldWorkerSyncedText = ""
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    sendBtn.isEnabled = true
                    sendBtn.alpha = 1f
                    when (res) {
                        is com.nic.lgpower.core.CommandResult.Success -> {
                            resetting = true
                            syncedText = ""
                            shieldUserEdited = false
                            input.setText("")
                            resetting = false
                            statusText.text = getString(R.string.quickpad_sent_to_fmt, dev.name)
                            statusText.setTextColor(theme.secondaryText)
                            statusText.visibility = View.VISIBLE
                        }
                        is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                            statusText.text = getString(R.string.quickpad_pair_auth_first_fmt, dev.name)
                            statusText.setTextColor(dangerColor)
                            statusText.visibility = View.VISIBLE
                        }
                        is com.nic.lgpower.core.CommandResult.Error -> {
                            statusText.text = res.message
                            statusText.setTextColor(dangerColor)
                            statusText.visibility = View.VISIBLE
                        }
                    }
                }
            }
            return
        }
        if (text.isEmpty()) return
        sendBtn.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        sendBtn.isEnabled = false
        sendBtn.alpha = 0.6f
        statusText.visibility = View.GONE
        val dev = targetDevice
        AppExecutors.forDevice(dev.id) {
            val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(dev)
            val res = driver?.sendText(this, prefs, dev, text)
                ?: com.nic.lgpower.core.CommandResult.Error(getString(R.string.quickpad_text_unsupported_fmt, dev.name))
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                sendBtn.isEnabled = true
                sendBtn.alpha = 1f
                when (res) {
                    is com.nic.lgpower.core.CommandResult.Success -> {
                        input.setText("")
                        statusText.text = getString(R.string.quickpad_sent_to_fmt, dev.name)
                        statusText.setTextColor(theme.secondaryText)
                        statusText.visibility = View.VISIBLE
                    }
                    is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                        statusText.text = getString(R.string.quickpad_pair_auth_first_fmt, dev.name)
                        statusText.setTextColor(dangerColor)
                        statusText.visibility = View.VISIBLE
                    }
                    is com.nic.lgpower.core.CommandResult.Error -> {
                        statusText.text = res.message
                        statusText.setTextColor(dangerColor)
                        statusText.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    sendBtn.setOnClickListener { submitText() }
    input.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEND ||
            actionId == EditorInfo.IME_ACTION_DONE
        ) {
            submitText()
            true
        } else false
    }

    inputRow.addView(input)
    inputRow.addView(sendBtn)
    panel.addView(inputRow)

    // Quick companion keys below the input so users can focus/delete/confirm search fields cleanly
    val quickRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(40),
        ).apply { topMargin = dp(10) }
    }
    val quickItems = buildList<Pair<String, () -> Unit>> {
        if (shield != null) {
            add("⌫" to {
                if (!input.text.isNullOrEmpty()) {
                    input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                    input.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
                } else if (!isDemo) {
                    val devId = targetDevice.id
                    AppExecutors.forDevice(devId) {
                        maybeAutoSwitchLinkedTv()
                        shield.sendBackspace(1)
                    }
                }
            })
        }
        fun fireMini(act: QuickAccessPrefs.MiniAction): () -> Unit = {
            val dev = targetDevice
            AppExecutors.forDevice(dev.id) {
                val outcome = QuickActionExecutor.executeAction(this@renderTvKeyboardPanel, prefs, dev.id, act)
                if (!outcome.ok && !outcome.message.isNullOrBlank()) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this@renderTvKeyboardPanel, outcome.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        add(getString(R.string.remote_back) to fireMini(QuickAccessPrefs.MiniAction.BACK))
        add(getString(R.string.common_ok) to fireMini(QuickAccessPrefs.MiniAction.OK))
        if (caps.supportsSearch) add(getString(R.string.action_search) to fireMini(QuickAccessPrefs.MiniAction.SEARCH))
        add(getString(R.string.remote_home) to fireMini(QuickAccessPrefs.MiniAction.HOME))
    }
    quickItems.forEachIndexed { idx, (label, onTap) ->
        quickRow.addView(TextView(this).apply {
            text = label
            if (label == "⌫") contentDescription = getString(R.string.pc_key_backspace_desc)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(theme.primaryText)
            gravity = Gravity.CENTER
            background = UiKit.roundedBg(theme.circleBtnBg, 12f * d)
            UiKit.applyRipple(this, theme, radiusDp = 12f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onTap()
            }
        })
    }
    panel.addView(quickRow)

    padHost.addView(panel)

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
    val hostOs = com.nic.lgpower.devices.pc.PcModePrefs.getHostOs(prefs, targetDevice.id)
    val shortcuts = PcShortcutStore.listForDevice(prefs, targetDevice.id).filter { item ->
        val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
        val displayAllowed = hostOs.supportsDisplaySwitching || sys?.category != PcShortcutStore.Category.DISPLAY
        val headlessSupported = sys != PcShortcutStore.SystemAction.SHARE && sys != PcShortcutStore.SystemAction.SEND_FILES
        displayAllowed && headlessSupported
    }

    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }
    if (shortcuts.isEmpty()) {
        scroll.addView(TextView(this).apply {
            text = getString(R.string.widget_no_pc_shortcuts)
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
        val isWol = sys == PcShortcutStore.SystemAction.WAKE_ON_LAN
        val textColor = when {
            isDanger -> ColorUtil.dangerText(theme.circleBtnBg)
            isWol -> ColorUtil.successText(theme.circleBtnBg)
            else -> theme.primaryText
        }
        val runShortcut = {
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
        wrap.addView(TextView(this).apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(textColor)
            applyPcShortcutMediaIcon(
                spec = item.spec,
                rawLabel = item.label,
                iconSizePx = dp(16),
                tintColor = textColor,
            )
            background = UiKit.roundedBg(theme.circleBtnBg, 12f * d, strokeWidthPx = dp(1), strokeColor = theme.btnGhostBorder)
            UiKit.applyRipple(this, theme, radiusDp = 12f)
            setPadding(dp(13), dp(9), dp(13), dp(9))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val confirm = sys?.takeIf { isDanger }?.confirmMessage(this@renderPcShortcutsPanel)
                if (confirm != null) {
                    showWarningSheet(
                        chipText = item.label,
                        title = item.label,
                        body = confirm,
                        buttonText = item.label,
                        cancelClosesScreen = false,
                        onAccept = runShortcut,
                    )
                } else {
                    runShortcut()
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
        val memIcon = if (isWifiPc) {
            wifiPc?.loadCachedAppIconMemoryOnly(app.id)
        } else {
            com.nic.lgpower.core.cache.AppIconCache.loadCachedIconMemoryOnly(this, app.id)
        }
        val iconBmp = if (memIcon != null) {
            IconRenderer.toCircle(memIcon, cacheKey = app.id, maxSizePx = 144)
        } else {
            IconRenderer.makeLetterCircle(app.title, accent, dp(26))
        }
        val iconView = ImageView(this).apply {
            setImageBitmap(iconBmp)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(8) }
        }
        chip.addView(iconView)
        if (memIcon == null) {
            val appCtx = applicationContext
            val appId = app.id
            val pcRef = wifiPc
            AppExecutors.io {
                val diskIcon = if (isWifiPc) {
                    pcRef?.loadCachedAppIcon(appId)
                } else {
                    com.nic.lgpower.core.cache.AppIconCache.loadCachedIcon(appCtx, appId)
                } ?: return@io
                val circle = IconRenderer.toCircle(diskIcon, cacheKey = appId, maxSizePx = 144)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && iconView.isAttachedToWindow) {
                        iconView.setImageBitmap(circle)
                    }
                }
            }
        }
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

internal fun QuickPadActivity.loadSavedAppsForTarget(): List<DeviceApp> =
    QuickAccessPrefs.loadSavedAppShortcuts(this, prefs, targetDevice)

internal fun QuickPadActivity.launchSavedApp(app: DeviceApp) {
    val dev = targetDevice
    AppExecutors.io {
        val outcome = QuickActionExecutor.executeLaunchApp(this, prefs, dev, app.id, app.title)
        val err = if (outcome.ok) null else outcome.message
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val msg = err ?: getString(R.string.main_launching_app_fmt, app.title)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun QuickPadActivity.hideSoftKeyboard() {
    val focused = activeKeyboardInput ?: currentFocus
    focused?.clearFocus()
    val target = focused ?: window.decorView
    WindowCompat.getInsetsController(window, target)
        .hide(WindowInsetsCompat.Type.ime())
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    val token = focused?.windowToken ?: window.decorView.windowToken
    if (token != null) {
        imm?.hideSoftInputFromWindow(token, 0)
    }
}

internal fun QuickPadActivity.renderDpadGrid(theme: ThemeConfig) {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val accent = TvStore.effectiveAccent(targetDevice) ?: ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg

    val grid = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        layoutDirection = View.LAYOUT_DIRECTION_LTR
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

    val topRightAction = if (caps.supportsInputSwitch) {
        QuickAccessPrefs.MiniAction.INPUT
    } else {
        QuickAccessPrefs.MiniAction.MUTE
    }
    addRow(listOf(
        if (caps.supportsTvNav) {
            makeCell(R.drawable.ic_home, getString(R.string.remote_home)) { fireAction(QuickAccessPrefs.MiniAction.HOME) }
        } else {
            makeCell(null, null, onTap = null)
        },
        makeCell(R.drawable.ic_arrow_up, getString(R.string.remote_up)) { fireAction(QuickAccessPrefs.MiniAction.UP) },
        makeCell(topRightAction.iconFor(caps), topRightAction.labelFor(this, caps)) {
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
        makeCell(R.drawable.ic_arrow_left, getString(R.string.remote_left)) { fireAction(QuickAccessPrefs.MiniAction.LEFT) },
        makeCell(null, getString(R.string.common_ok), accentFill = true) { fireAction(QuickAccessPrefs.MiniAction.OK) },
        makeCell(R.drawable.ic_arrow_right, getString(R.string.remote_right)) { fireAction(QuickAccessPrefs.MiniAction.RIGHT) },
    ))
    addRow(listOf(
        if (caps.supportsTvNav) {
            makeCell(R.drawable.ic_android_back, getString(R.string.remote_back)) { fireAction(QuickAccessPrefs.MiniAction.BACK) }
        } else {
            makeCell(null, null, onTap = null)
        },
        makeCell(R.drawable.ic_arrow_down, getString(R.string.remote_down)) { fireAction(QuickAccessPrefs.MiniAction.DOWN) },
        if (caps.supportsTvNav) {
            makeCell(R.drawable.ic_settings, QuickAccessPrefs.MiniAction.MENU.labelFor(this, caps)) {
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

    fun renderList(inputs: List<DeviceInputSource>, loading: Boolean) {
        listCol.removeAllViews()
        if (inputs.isEmpty()) {
            listCol.addView(TextView(this).apply {
                text = getString(if (loading) R.string.quickpad_loading_inputs_fmt else R.string.quickpad_no_inputs_fmt, dev.name)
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

    // Show cached LG inputs or standard inputs immediately, then refresh live in background
    val initial = when (dev.type) {
        TvStore.TYPE_WEBOS -> WebOsClient(this).cachedInputsForTv(dev.id)
        TvStore.TYPE_ROKU -> listOf(
            DeviceInputSource("tvinput.hdmi1", "HDMI 1"),
            DeviceInputSource("tvinput.hdmi2", "HDMI 2"),
            DeviceInputSource("tvinput.hdmi3", "HDMI 3"),
            DeviceInputSource("tvinput.hdmi4", "HDMI 4"),
            DeviceInputSource("tvinput.dtv", "Live TV"),
        )
        TvStore.TYPE_VIZIO -> listOf(
            DeviceInputSource("HDMI-1", "HDMI-1"),
            DeviceInputSource("HDMI-2", "HDMI-2"),
            DeviceInputSource("HDMI-3", "HDMI-3"),
            DeviceInputSource("HDMI-4", "HDMI-4"),
        )
        TvStore.TYPE_SONY -> listOf(
            DeviceInputSource("extInput:hdmi?port=1", "HDMI 1"),
            DeviceInputSource("extInput:hdmi?port=2", "HDMI 2"),
            DeviceInputSource("extInput:hdmi?port=3", "HDMI 3"),
            DeviceInputSource("extInput:hdmi?port=4", "HDMI 4"),
        )
        else -> emptyList()
    }
    if (com.nic.lgpower.core.DemoMode.isDemoDevice(dev)) {
        renderList(com.nic.lgpower.core.DemoMode.demoInputsFor(dev.type), loading = false)
        return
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
                            DeviceInputSource("HDMI_1", "HDMI 1"),
                            DeviceInputSource("HDMI_2", "HDMI 2"),
                            DeviceInputSource("HDMI_3", "HDMI 3"),
                            DeviceInputSource("HDMI_4", "HDMI 4"),
                        )
                    }
                }
            }
            else -> com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(dev)
                ?.listInputs(this, prefs, dev)?.first
                ?.ifEmpty { initial }
                ?: initial
        }
        runOnUiThread {
            if (!isFinishing && activeMode == QuickPadActivity.PadMode.INPUTS && targetDevice.id == dev.id) {
                renderList(live.ifEmpty { initial }, loading = false)
            }
        }
    }
}

internal fun QuickPadActivity.switchInputOnTarget(inp: DeviceInputSource) {
    val dev = targetDevice
    if (com.nic.lgpower.core.DemoMode.isDemoDevice(dev)) {
        Toast.makeText(this, getString(R.string.quickpad_switching_to_fmt, inp.label), Toast.LENGTH_SHORT).show()
        finishAndRemoveTask()
        return
    }
    AppExecutors.io {
        val err: String? = when (dev.type) {
            TvStore.TYPE_WEBOS -> {
                val client = WebOsClient(this)
                val res = if (dev.id == TvStore.activeId(prefs) && dev.ip == client.tvIp) {
                    QuickActionExecutor.runActiveLgWithRetry(client) { client.switchInput(inp.id) }
                } else {
                    client.switchInputForLinkedTv(dev.ip, dev.clientKey, inp.id).first
                }
                if (res is com.nic.lgpower.core.CommandResult.Success) {
                    HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                } else (res as? com.nic.lgpower.core.CommandResult.Error)?.message ?: getString(R.string.quickpad_switch_input_err_fmt, inp.label)
            }
            else -> {
                val res = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(dev)
                    ?.switchInput(this, prefs, dev, inp.id)
                if (res is com.nic.lgpower.core.CommandResult.Success) {
                    HomeNetworkDetector.recordHomeNetwork(this, prefs); null
                } else (res as? com.nic.lgpower.core.CommandResult.Error)?.message ?: getString(R.string.quickpad_switch_input_err_fmt, inp.label)
            }
        }
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            Toast.makeText(this, err ?: getString(R.string.quickpad_switching_to_fmt, inp.label), Toast.LENGTH_SHORT).show()
            if (err == null) finishAndRemoveTask()
        }
    }
}

