package com.nic.lgpower.ui.main

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.ConsumerIrManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcDiscovery
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import com.nic.lgpower.ui.main.MainActivity.TvStatus
import com.nic.lgpower.ui.pc.PcShortcutsVisualEditor
import com.nic.lgpower.ui.pc.applyPcShortcutMediaIcon
import com.nic.lgpower.ui.pc.showPcAppPickerDialog
import com.nic.lgpower.ui.pc.showPcShortcutDialog
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.PcKeyboardLogic
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import com.nic.lgpower.ui.views.showPickerSheet
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** PC Trackpad, inline keyboard/modifier dock, Fn drawer, PC shortcuts bar, and More Categories sheet. */

internal fun MainActivity.setupPcModeControls() {
    val surface = findViewById<View>(R.id.pc_touchpad_surface)
    // Keep touchpad non-focusable so touching/dragging never steals focus or dismisses the soft keyboard
    surface.isFocusable = false
    surface.isFocusableInTouchMode = false
    val dragBadge = findViewById<View>(R.id.pc_drag_badge)
    pcTouchpadGesture = PcTouchpadGesture(
        hid = pcSink(),
        density = resources.displayMetrics.density,
        onDragLockChanged = { dragging ->
            dragBadge.visibility = if (dragging) View.VISIBLE else View.GONE
        },
        onMouseClick = {
            flushPendingPcTextEdit()
            clearPcKeyboardBuffer()
        },
    ).also {
        it.isCtrlLocked = { (pcLockedMods and HidProtocol.MOD_LEFT_CTRL) != 0 }
    }
    surface.setOnTouchListener { v, ev ->
        pcTouchpadGesture?.onTouch(v, ev) ?: false
    }
    findViewById<View>(R.id.pc_status_banner).setOnClickListener {
        reconnectActivePc(userTappedBanner = true)
    }
    setupPcInlineKeyboard()
}

internal fun MainActivity.setupPcInlineKeyboard() {
    val modButtons = listOf(
        R.id.btn_pc_mod_ctrl to HidProtocol.MOD_LEFT_CTRL,
        R.id.btn_pc_mod_shift to HidProtocol.MOD_LEFT_SHIFT,
        R.id.btn_pc_mod_alt to HidProtocol.MOD_LEFT_ALT,
        R.id.btn_pc_mod_win to HidProtocol.MOD_LEFT_GUI,
    )
    modButtons.forEach { (id, modBit) ->
        val btn = findViewById<TextView>(id)
        btn.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            togglePcModifier(modBit, lockDirect = false)
        }
        btn.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            togglePcModifier(modBit, lockDirect = true)
            true
        }
    }

    fun bindSpecialKey(id: Int, hidCode: Int) {
        findViewById<View>(id).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            sendPcKeyWithActiveMods(hidCode)
        }
    }
    val keyTouchSlop = android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat()
    fun bindRepeatableView(view: View, hidCode: Int) {
        var downX = 0f
        var downY = 0f
        var cancelledByScroll = false
        var didRepeat = false
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    cancelledByScroll = false
                    didRepeat = false
                    v.isPressed = true
                    pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
                    // Never fire on ACTION_DOWN inside a HorizontalScrollView: wait for tap-up
                    // or a stationary hold so dragging to scroll keys never triggers Delete/arrows.
                    val repeat = object : Runnable {
                        override fun run() {
                            if (!v.isPressed || cancelledByScroll) return
                            if (!didRepeat) {
                                didRepeat = true
                                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            }
                            if (!pcSink().isConnected()) {
                                reconnectActivePc()
                            } else {
                                // Clear local diff buffer on nav/delete holds so subsequent typing never desyncs
                                clearPcKeyboardBuffer()
                                pcSink().sendKeyTap(hidCode, pcOneShotMods or pcLockedMods)
                            }
                            statusHandler.postDelayed(this, 55L)
                        }
                    }
                    pcKeyRepeatRunnable = repeat
                    activeHoldReleases[v] = {
                        v.isPressed = false
                        cancelledByScroll = true
                        statusHandler.removeCallbacks(repeat)
                        if (pcKeyRepeatRunnable === repeat) pcKeyRepeatRunnable = null
                    }
                    statusHandler.postDelayed(repeat, 320L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!cancelledByScroll) {
                        val dist = kotlin.math.hypot(
                            (ev.rawX - downX).toDouble(),
                            (ev.rawY - downY).toDouble(),
                        ).toFloat()
                        if (dist > keyTouchSlop) {
                            cancelledByScroll = true
                            v.isPressed = false
                            pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
                            pcKeyRepeatRunnable = null
                        }
                    }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelledByScroll = true
                    v.isPressed = false
                    pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
                    pcKeyRepeatRunnable = null
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
                    pcKeyRepeatRunnable = null
                    if (!cancelledByScroll) {
                        if (!didRepeat) {
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            sendPcKeyWithActiveMods(hidCode)
                        } else {
                            consumePcOneShotModifiers()
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }
    bindRepeatableView(findViewById(R.id.btn_pc_key_left), HidProtocol.KEY_LEFT)
    bindRepeatableView(findViewById(R.id.btn_pc_key_up), HidProtocol.KEY_UP)
    bindRepeatableView(findViewById(R.id.btn_pc_key_down), HidProtocol.KEY_DOWN)
    bindRepeatableView(findViewById(R.id.btn_pc_key_right), HidProtocol.KEY_RIGHT)
    bindSpecialKey(R.id.btn_pc_key_tab, HidProtocol.KEY_TAB)
    bindSpecialKey(R.id.btn_pc_key_esc, HidProtocol.KEY_ESC)
    bindRepeatableView(findViewById(R.id.btn_pc_key_bksp), HidProtocol.KEY_BACKSPACE)
    bindRepeatableView(findViewById(R.id.btn_pc_key_del), HidProtocol.KEY_DELETE)
    findViewById<View>(R.id.btn_pc_key_enter).setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        sendPcKeyWithActiveMods(HidProtocol.KEY_ENTER)
        clearPcKeyboardBuffer()
    }

    findViewById<View>(R.id.btn_pc_fn_toggle).setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        pcFnDrawerOpen = !pcFnDrawerOpen
        refreshPcFnDrawerUi()
    }

    // Populate collapsible Fn special-key drawer (Navigation/System + F1..F12)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    fun populateFnRow(containerId: Int, keys: List<HidProtocol.SpecialKey>) {
        val row = findViewById<LinearLayout>(containerId)
        row.removeAllViews()
        keys.forEachIndexed { idx, key ->
            val chip = TextView(this).apply {
                tag = key
                text = key.label
                textSize = 11.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setPadding(dp(9), 0, dp(9), 0)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)
                ).also { if (idx > 0) it.marginStart = dp(5) }
            }
            if (key.repeatable) {
                bindRepeatableView(chip, key.keyCode)
            } else {
                chip.setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    sendPcKeyWithActiveMods(key.keyCode)
                }
            }
            row.addView(chip)
        }
    }
    populateFnRow(R.id.pc_fn_nav_row, HidProtocol.NAV_SPECIAL_KEYS)
    populateFnRow(R.id.pc_fn_fkeys_row, HidProtocol.FUNCTION_KEYS)
    refreshPcFnDrawerUi()

    val input = findViewById<PcKeyEditText>(R.id.pc_keyboard_input)
    input.isSaveEnabled = false
    val closeBtn = findViewById<View>(R.id.btn_pc_keyboard_close)
    closeBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        flushPendingPcTextEdit(input)
        clearPcKeyboardBuffer(input)
    }

    clearPcKeyboardBuffer(input)

    input.setOnFocusChangeListener { _, hasFocus ->
        pcInputFocused = hasFocus
    }

    input.onEmptyBackspace = {
        if (pcMode) {
            sendPcKeyWithActiveMods(HidProtocol.KEY_BACKSPACE)
        }
    }

    input.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
            sendPcKeyWithActiveMods(HidProtocol.KEY_ENTER)
            clearPcKeyboardBuffer(input)
            true
        } else false
    }

    input.setOnKeyListener { _, keyCode, event ->
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> {
                    if (input.text.isNullOrEmpty()) {
                        sendPcKeyWithActiveMods(HidProtocol.KEY_BACKSPACE)
                        return@setOnKeyListener true
                    }
                    return@setOnKeyListener false
                }
                KeyEvent.KEYCODE_ENTER -> {
                    sendPcKeyWithActiveMods(HidProtocol.KEY_ENTER)
                    clearPcKeyboardBuffer(input)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_TAB -> {
                    sendPcKeyWithActiveMods(HidProtocol.KEY_TAB)
                    clearPcKeyboardBuffer(input)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_ESCAPE -> {
                    sendPcKeyWithActiveMods(HidProtocol.KEY_ESC)
                    clearPcKeyboardBuffer(input)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    sendPcKeyWithActiveMods(HidProtocol.KEY_UP)
                    clearPcKeyboardBuffer(input)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    sendPcKeyWithActiveMods(HidProtocol.KEY_DOWN)
                    clearPcKeyboardBuffer(input)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    sendPcKeyWithActiveMods(HidProtocol.KEY_LEFT)
                    clearPcKeyboardBuffer(input)
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    sendPcKeyWithActiveMods(HidProtocol.KEY_RIGHT)
                    clearPcKeyboardBuffer(input)
                    return@setOnKeyListener true
                }
            }
        }
        false
    }

    input.doAfterTextChanged { editable ->
        if (pcResettingInput || !pcMode) return@doAfterTextChanged
        val current = editable?.toString() ?: ""
        updatePcKeyboardPlaceholderVisibility(current.isEmpty())

        val activeMods = pcOneShotMods or pcLockedMods
        // When Ctrl/Shift/Alt/Win is active and the user taps a key on the soft keyboard,
        // send that modified combo directly without polluting the visible text line.
        if (activeMods != 0) {
            cancelPendingPcTextEdit()
            val diff = PcKeyboardLogic.computeCursorEdit(pcLastSentText, current, pcCursorPos, input.selectionEnd)
            if (diff.textToType.isNotEmpty() && diff.backspaces == 0) {
                sendPcTypedWithActiveMods(diff.textToType)
                pcResettingInput = true
                input.setText(pcLastSentText)
                input.setSelection(pcCursorPos.coerceIn(0, pcLastSentText.length))
                pcResettingInput = false
                updatePcKeyboardPlaceholderVisibility(pcLastSentText.isEmpty())
                return@doAfterTextChanged
            } else if (diff.backspaces > 0 && diff.textToType.isEmpty()) {
                // Soft-keyboard Backspace with an active modifier (e.g., Ctrl+Backspace): send
                // modified Backspace, consume one-shot modifiers, and clear local diff buffer.
                pcSink().sendKeyRepeat(HidProtocol.KEY_BACKSPACE, diff.backspaces, activeMods)
                if (pcOneShotMods != 0) {
                    pcOneShotMods = 0
                    refreshPcModifierUi()
                }
                clearPcKeyboardBuffer()
                return@doAfterTextChanged
            }
        }

        val previewEdit = PcKeyboardLogic.computeCursorEdit(
            previous = pcLastSentText,
            current = current,
            previousCursor = pcCursorPos,
            currentSelectionEnd = input.selectionEnd,
        )
        if (previewEdit.isNoOp) {
            cancelPendingPcTextEdit()
            return@doAfterTextChanged
        }

        if (previewEdit.shouldCoalesce || pcPendingEditRunnable != null) {
            // Coalesce rapid mid-sentence edits / multi-char replacements so we move the PC
            // caret ONCE and apply one concise diff instead of cascading back and forth.
            schedulePcTextEditFlush(input)
        } else {
            flushPendingPcTextEdit(input)
        }
    }
}

internal fun MainActivity.cancelPendingPcTextEdit() {
    pcPendingEditRunnable?.let { statusHandler.removeCallbacks(it) }
    pcPendingEditRunnable = null
}

internal fun MainActivity.schedulePcTextEditFlush(input: EditText) {
    cancelPendingPcTextEdit()
    val task = Runnable {
        pcPendingEditRunnable = null
        flushPendingPcTextEdit(input)
    }
    pcPendingEditRunnable = task
    statusHandler.postDelayed(task, 220L)
}

internal fun MainActivity.flushPendingPcTextEdit(input: EditText? = findViewById(R.id.pc_keyboard_input)) {
    cancelPendingPcTextEdit()
    if (!pcMode || input == null) return
    val current = input.text?.toString() ?: ""
    val edit = PcKeyboardLogic.computeCursorEdit(
        previous = pcLastSentText,
        current = current,
        previousCursor = pcCursorPos,
        currentSelectionEnd = input.selectionEnd,
    )
    if (edit.isNoOp) return
    if (!pcSink().isConnected()) {
        reconnectActivePc()
        return
    }
    if (edit.cursorDelta < 0) {
        pcSink().sendKeyRepeat(HidProtocol.KEY_LEFT, -edit.cursorDelta)
    } else if (edit.cursorDelta > 0) {
        pcSink().sendKeyRepeat(HidProtocol.KEY_RIGHT, edit.cursorDelta)
    }
    if (edit.backspaces > 0) {
        pcSink().sendKeyRepeat(HidProtocol.KEY_BACKSPACE, edit.backspaces)
    }
    if (edit.textToType.isNotEmpty()) {
        sendPcTypedWithActiveMods(edit.textToType)
    }
    pcLastSentText = current
    pcCursorPos = edit.newCursor
}

internal fun MainActivity.updatePcKeyboardPlaceholderVisibility(empty: Boolean) {
    findViewById<View>(R.id.pc_keyboard_placeholder)?.visibility =
        if (empty) View.VISIBLE else View.GONE
    findViewById<View>(R.id.btn_pc_keyboard_close)?.visibility =
        if (empty) View.GONE else View.VISIBLE
}

internal fun MainActivity.clearPcKeyboardBuffer(input: EditText? = findViewById(R.id.pc_keyboard_input)) {
    cancelPendingPcTextEdit()
    pcLastSentText = ""
    pcCursorPos = 0
    if (input != null) {
        pcResettingInput = true
        input.setText("")
        pcResettingInput = false
    }
    updatePcKeyboardPlaceholderVisibility(true)
}

internal fun MainActivity.togglePcModifier(modBit: Int, lockDirect: Boolean) {
    flushPendingPcTextEdit()
    val next = PcKeyboardLogic.nextModifierState(
        PcKeyboardLogic.ModState(pcOneShotMods, pcLockedMods),
        modBit,
        longPress = lockDirect,
    )
    pcOneShotMods = next.oneShot
    pcLockedMods = next.locked
    pcSink().setModifier(modBit, next.isActive(modBit))
    refreshPcModifierUi()
}

internal fun MainActivity.consumePcOneShotModifiers() {
    val toRelease = pcOneShotMods
    if (toRelease == 0) return
    pcOneShotMods = 0
    listOf(
        HidProtocol.MOD_LEFT_CTRL,
        HidProtocol.MOD_LEFT_SHIFT,
        HidProtocol.MOD_LEFT_ALT,
        HidProtocol.MOD_LEFT_GUI,
    ).forEach { bit ->
        if ((toRelease and bit) != 0 && (pcLockedMods and bit) == 0) {
            pcSink().setModifier(bit, false)
        }
    }
    refreshPcModifierUi()
}

internal fun MainActivity.clearPcKeyboardModifiers() {
    val all = pcOneShotMods or pcLockedMods
    pcOneShotMods = 0
    pcLockedMods = 0
    if (all != 0) {
        listOf(
            HidProtocol.MOD_LEFT_CTRL,
            HidProtocol.MOD_LEFT_SHIFT,
            HidProtocol.MOD_LEFT_ALT,
            HidProtocol.MOD_LEFT_GUI,
        ).forEach { bit ->
            if ((all and bit) != 0) pcSink().setModifier(bit, false)
        }
    }
    refreshPcModifierUi()
}

internal fun MainActivity.sendPcKeyWithActiveMods(hidKeyCode: Int, fromTextDiff: Boolean = false) {
    if (!fromTextDiff) {
        flushPendingPcTextEdit()
    }
    if (!pcSink().isConnected()) {
        reconnectActivePc()
        return
    }
    val mods = pcOneShotMods or pcLockedMods
    pcSink().sendKeyTap(hidKeyCode, mods)
    consumePcOneShotModifiers()
    if (!fromTextDiff && pcLastSentText.isNotEmpty()) {
        when (hidKeyCode) {
            HidProtocol.KEY_BACKSPACE -> {
                if (pcCursorPos > 0) {
                    val removeStart = Character.offsetByCodePoints(pcLastSentText, pcCursorPos, -1)
                    val updated = pcLastSentText.removeRange(removeStart, pcCursorPos)
                    pcLastSentText = updated
                    pcCursorPos = removeStart
                    findViewById<EditText>(R.id.pc_keyboard_input)?.let { input ->
                        pcResettingInput = true
                        input.setText(updated)
                        input.setSelection(pcCursorPos)
                        pcResettingInput = false
                    }
                    updatePcKeyboardPlaceholderVisibility(updated.isEmpty())
                }
            }
            HidProtocol.KEY_DELETE -> {
                if (pcCursorPos < pcLastSentText.length) {
                    val removeEnd = Character.offsetByCodePoints(pcLastSentText, pcCursorPos, 1)
                    val updated = pcLastSentText.removeRange(pcCursorPos, removeEnd)
                    pcLastSentText = updated
                    findViewById<EditText>(R.id.pc_keyboard_input)?.let { input ->
                        pcResettingInput = true
                        input.setText(updated)
                        input.setSelection(pcCursorPos.coerceIn(0, updated.length))
                        pcResettingInput = false
                    }
                    updatePcKeyboardPlaceholderVisibility(updated.isEmpty())
                }
            }
            HidProtocol.KEY_ENTER,
            HidProtocol.KEY_TAB,
            HidProtocol.KEY_ESC,
            HidProtocol.KEY_LEFT,
            HidProtocol.KEY_RIGHT,
            HidProtocol.KEY_UP,
            HidProtocol.KEY_DOWN -> clearPcKeyboardBuffer()
        }
    }
}

internal fun MainActivity.sendPcTypedWithActiveMods(typed: String) {
    if (!pcSink().isConnected()) {
        reconnectActivePc()
        return
    }
    val activeMods = pcOneShotMods or pcLockedMods
    if (activeMods == 0) {
        pcSink().sendText(typed)
        return
    }
    // Apply active modifiers (Ctrl / Shift / Alt / Win) to each typed character cleanly
    for (ch in typed) {
        val mapped = HidProtocol.charToHid(ch) ?: continue
        val (charMod, keyCode) = mapped
        val currentMods = pcOneShotMods or pcLockedMods
        pcSink().sendKeyTap(keyCode, currentMods or charMod)
        consumePcOneShotModifiers()
    }
}

internal fun MainActivity.refreshPcModifierUi() {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val specs = listOf(
        Triple(R.id.btn_pc_mod_ctrl, HidProtocol.MOD_LEFT_CTRL, "Ctrl"),
        Triple(R.id.btn_pc_mod_shift, HidProtocol.MOD_LEFT_SHIFT, "Shift"),
        Triple(R.id.btn_pc_mod_alt, HidProtocol.MOD_LEFT_ALT, "Alt"),
        Triple(R.id.btn_pc_mod_win, HidProtocol.MOD_LEFT_GUI, "Win"),
    )
    val activeLabels = ArrayList<String>(4)
    specs.forEach { (id, bit, label) ->
        val tv = findViewById<TextView>(id) ?: return@forEach
        val locked = (pcLockedMods and bit) != 0
        val oneShot = (pcOneShotMods and bit) != 0
        val active = locked || oneShot
        if (active) activeLabels.add(label)
        tv.text = if (locked) "$label ●" else label
        tv.setTextColor(if (active) theme.btnAccentText else theme.primaryText)
        tv.background = GradientDrawable().apply {
            cornerRadius = 8f * d
            setColor(if (active) theme.btnAccentBg else theme.circleBtnBg)
            if (!active) setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
    }
    val lockBadges = buildList {
        if ((pcLedMask and HidProtocol.LED_CAPS_LOCK) != 0) add("CAPS")
        if ((pcLedMask and HidProtocol.LED_SCROLL_LOCK) != 0) add("SCRLK")
    }
    findViewById<TextView>(R.id.pc_keyboard_placeholder)?.text = when {
        activeLabels.isNotEmpty() -> "${activeLabels.joinToString("+")} + …"
        lockBadges.isNotEmpty() -> "${lockBadges.joinToString(" · ")} ON · Type to PC…"
        else -> "Type to PC…"
    }
}

internal fun MainActivity.applyPcLedMask(mask: Int) {
    pcLedMask = mask
    refreshPcModifierUi()
    refreshPcFnDrawerUi()
}

internal fun MainActivity.refreshPcFnDrawerUi() {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val capsOn = (pcLedMask and HidProtocol.LED_CAPS_LOCK) != 0
    val scrollOn = (pcLedMask and HidProtocol.LED_SCROLL_LOCK) != 0
    val anyLockOn = capsOn || scrollOn

    findViewById<View>(R.id.pc_fn_drawer)?.visibility = if (pcFnDrawerOpen) View.VISIBLE else View.GONE
    findViewById<TextView>(R.id.btn_pc_fn_toggle)?.apply {
        text = when {
            pcFnDrawerOpen -> "Fn ▾"
            anyLockOn -> "Fn ▴ ●"
            else -> "Fn ▴"
        }
        contentDescription = if (pcFnDrawerOpen) {
            "Hide F1 to F12 and special keys"
        } else {
            "Show F1 to F12 and special keys"
        }
        androidx.appcompat.widget.TooltipCompat.setTooltipText(
            this,
            "F1–F12, Caps Lock, Home, End, PgUp/Dn & more",
        )
        setTextColor(
            when {
                pcFnDrawerOpen -> theme.btnAccentText
                anyLockOn -> theme.btnAccentBg
                else -> theme.primaryText
            }
        )
        background = GradientDrawable().apply {
            cornerRadius = 99f * d
            if (pcFnDrawerOpen) {
                setColor(theme.btnAccentBg)
            } else {
                setColor(ColorUtil.withAlpha(theme.btnAccentBg, if (anyLockOn) 0x38 else 0x26))
                setStroke(
                    (1f * d).toInt(),
                    ColorUtil.withAlpha(theme.btnAccentBg, if (anyLockOn) 0xFF else 0x88),
                )
            }
        }
    }
    listOf(R.id.pc_fn_nav_row, R.id.pc_fn_fkeys_row).forEach { id ->
        val row = findViewById<LinearLayout>(id) ?: return@forEach
        for (i in 0 until row.childCount) {
            val tv = row.getChildAt(i) as? TextView ?: continue
            val key = tv.tag as? HidProtocol.SpecialKey
            val lockActive = when (key?.keyCode) {
                HidProtocol.KEY_CAPS_LOCK -> capsOn
                HidProtocol.KEY_SCROLL_LOCK -> scrollOn
                else -> false
            }
            if (key != null) {
                tv.text = if (lockActive) "${key.label} ●" else key.label
            }
            tv.setTextColor(if (lockActive) theme.btnAccentText else theme.primaryText)
            tv.background = GradientDrawable().apply {
                cornerRadius = 7f * d
                setColor(if (lockActive) theme.btnAccentBg else theme.surfaceBg)
                if (!lockActive) setStroke((1f * d).toInt(), theme.btnGhostBorder)
            }
        }
    }
}

internal fun MainActivity.dismissPcSoftKeyboard() {
    val input = findViewById<EditText>(R.id.pc_keyboard_input) ?: return
    val hadFocus = pcInputFocused || input.hasFocus()
    flushPendingPcTextEdit(input)
    pcFnDrawerOpen = false
    pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
    pcKeyRepeatRunnable = null
    clearPcKeyboardModifiers()
    clearPcKeyboardBuffer(input)
    if (hadFocus) {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }
    pcInputFocused = false
    findViewById<View>(R.id.btn_pc_keyboard_close)?.visibility = View.GONE
    refreshPcFnDrawerUi()
}

private fun MainActivity.cancelPendingPcBannerReveal() {
    pcBannerRevealRunnable?.let { statusHandler.removeCallbacks(it) }
    pcBannerRevealRunnable = null
}

private fun MainActivity.schedulePcConnectingBanner(banner: TextView?, message: String) {
    cancelPendingPcBannerReveal()
    if (banner == null) return
    // If already showing an offline/error banner, update text right away; otherwise wait
    // briefly so fast <450ms reconnects on app resume never flash a transient banner.
    if (banner.visibility == View.VISIBLE) {
        banner.text = message
        return
    }
    val reveal = Runnable {
        pcBannerRevealRunnable = null
        if (!isFinishing && pcMode) {
            banner.text = message
            banner.visibility = View.VISIBLE
        }
    }
    pcBannerRevealRunnable = reveal
    statusHandler.postDelayed(reveal, 450L)
}

internal fun MainActivity.applyBluetoothPcState(state: BluetoothHidClient.State) {
    val banner = findViewById<TextView>(R.id.pc_status_banner)
    when (state) {
        is BluetoothHidClient.State.Connected -> {
            cancelPendingPcBannerReveal()
            btManualReconnectAttempt = false
            btReconnectFailedOnce = false
            setStatus(MainActivity.TvStatus.CONNECTED)
            banner?.visibility = View.GONE
        }
        BluetoothHidClient.State.Connecting -> {
            setStatus(MainActivity.TvStatus.CHECKING)
            schedulePcConnectingBanner(banner, "Connecting via Bluetooth…")
        }
        BluetoothHidClient.State.NeedsPermission -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = "Tap to grant Bluetooth permission"
            banner?.visibility = View.VISIBLE
        }
        BluetoothHidClient.State.BluetoothOff -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = "Bluetooth is off — tap to enable"
            banner?.visibility = View.VISIBLE
        }
        is BluetoothHidClient.State.NotPaired -> {
            cancelPendingPcBannerReveal()
            btManualReconnectAttempt = false
            btReconnectFailedOnce = false
            setStatus(MainActivity.TvStatus.PAIRING)
            banner?.text = "PC not paired with this phone — tap to pair"
            banner?.visibility = View.VISIBLE
        }
        BluetoothHidClient.State.Unsupported -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = "Bluetooth HID requires Android 9+"
            banner?.visibility = View.VISIBLE
        }
        BluetoothHidClient.State.Disconnected -> {
            cancelPendingPcBannerReveal()
            if (btManualReconnectAttempt) {
                btManualReconnectAttempt = false
                btReconnectFailedOnce = true
            }
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = if (btReconnectFailedOnce) {
                "Couldn't connect — tap to re-pair this phone"
            } else {
                "Disconnected — tap to reconnect"
            }
            banner?.visibility = View.VISIBLE
        }
    }
}

internal fun MainActivity.applyWifiPcState(state: WifiPcClient.State) {
    val banner = findViewById<TextView>(R.id.pc_status_banner)
    when (state) {
        is WifiPcClient.State.Connected -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.CONNECTED)
            banner?.visibility = View.GONE
            maybeBackfillWifiPcMac(state.ip)
        }
        WifiPcClient.State.Connecting -> {
            setStatus(MainActivity.TvStatus.CHECKING)
            schedulePcConnectingBanner(banner, "Connecting to PC over Wi-Fi…")
        }
        WifiPcClient.State.NeedsPairing -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.PAIRING)
            banner?.text = "Pairing required — tap to enter 6-digit PIN"
            banner?.visibility = View.VISIBLE
        }
        WifiPcClient.State.Disconnected -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = "PC unreachable over Wi-Fi — tap to reconnect"
            banner?.visibility = View.VISIBLE
        }
    }
}

internal fun MainActivity.reconnectActivePc(userTappedBanner: Boolean = false) {
    if (wifiPcMode) {
        val active = TvStore.active(appPrefs) ?: return
        if (wifiPc.state() is WifiPcClient.State.NeedsPairing || active.clientKey.isBlank()) {
            promptWifiPcRepair(active.ip, active.name)
        } else {
            wifiPc.reconnectNow()
        }
        return
    }
    reconnectBluetoothPc(userTappedBanner)
}

internal fun MainActivity.promptWifiPcRepair(ip: String, name: String) {
    if (ip.isBlank()) return
    val targetDeviceId = TvStore.activeId(appPrefs)
    Toast.makeText(this, "Requesting pairing PIN from $name…", Toast.LENGTH_SHORT).show()
    AppExecutors.io {
        val res = wifiPc.startPairing(ip)
        runOnUiThread {
            if (isFinishing || isDestroyed) { res.getOrNull()?.close(); return@runOnUiThread }
            val session = res.getOrNull()
            if (session == null) {
                Toast.makeText(this, "Can't reach TV Power PC Server at $ip", Toast.LENGTH_SHORT).show()
                return@runOnUiThread
            }
            val input = EditText(this).apply {
                hint = "6-digit PIN"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setSingleLine(true)
            }
            val submitted = java.util.concurrent.atomic.AtomicBoolean(false)
            val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Pair with $name")
                .setMessage("Enter the 6-digit PIN shown in your PC's taskbar notification.")
                .setView(input)
                .setPositiveButton("Pair") { _, _ ->
                    submitted.set(true)
                    val pin = input.text.toString().trim()
                    AppExecutors.io {
                        val tokenRes = session.submitPin(pin)
                        session.close()
                        runOnUiThread {
                            val token = tokenRes.getOrNull()
                            if (token != null) {
                                // Only write live client_key if the same PC is still active so switching
                                // to a TV mid-PIN never overwrites the TV's saved pairing key.
                                if (targetDeviceId != null && TvStore.activeId(appPrefs) == targetDeviceId) {
                                    appPrefs.edit().putString("client_key", token).apply()
                                    TvStore.syncFromLive(appPrefs)
                                    wifiPc.connect(ip, token, name)
                                } else if (targetDeviceId != null) {
                                    TvStore.updateClientKey(appPrefs, targetDeviceId, token)
                                }
                            } else if (!isFinishing && !isDestroyed) {
                                Toast.makeText(this, "PIN didn't match — try again", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                .setNegativeButton("Cancel") { _, _ -> session.close() }
                .setOnCancelListener { session.close() }
                .setOnDismissListener {
                    if (!submitted.get()) session.close()
                    wifiRepairDialog = null
                }
                .create()
            wifiRepairDialog?.dismiss()
            wifiRepairDialog = dlg
            dlg.show()
        }
    }
}

internal fun MainActivity.openBluetoothPcRepair(deviceId: String) {
    startActivity(
        android.content.Intent(this, SetupActivity::class.java)
            .putExtra(SetupActivity.EXTRA_REPAIR_BT_ID, deviceId)
    )
}

internal fun MainActivity.reconnectBluetoothPc(userTappedBanner: Boolean = false) {
    if (!BluetoothHidClient.hasConnectPermission(this)) {
        val perms = BluetoothHidClient.requiredPermissions()
        if (perms.isNotEmpty()) requestPermissions(perms, MainActivity.REQ_BT_PERMS)
        return
    }
    if (!btHid.isBluetoothEnabled()) {
        if (userTappedBanner) {
            runCatching {
                startActivity(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }
        }
        return
    }
    val active = TvStore.active(appPrefs)
    val addr = active?.ip.orEmpty()
    val needsPair = btHid.state() is BluetoothHidClient.State.NotPaired ||
        (addr.isNotBlank() && !btHid.isHostBonded(addr))
    if (needsPair) {
        if (userTappedBanner && active != null) {
            openBluetoothPcRepair(active.id)
        } else {
            applyBluetoothPcState(BluetoothHidClient.State.NotPaired(addr))
        }
        return
    }
    if (userTappedBanner && btReconnectFailedOnce && active != null) {
        openBluetoothPcRepair(active.id)
        return
    }
    if (userTappedBanner) btManualReconnectAttempt = true
    if (addr.isNotBlank()) {
        if (userTappedBanner) {
            btHid.forceReconnect(addr)
        } else {
            btHid.connectAddress(addr)
        }
    } else {
        btHid.start()
    }
}

internal fun MainActivity.maybeBackfillWifiPcMac(ip: String) {
    val active = TvStore.active(appPrefs) ?: return
    if (!TvStore.isWifiPc(active) || active.mac.isNotBlank() || ip.isBlank()) return
    AppExecutors.io {
        val found = WifiPcDiscovery.discover(this, timeoutMs = 900)
            .firstOrNull { it.ip == ip && it.mac.isNotBlank() }
            ?: return@io
        runOnUiThread {
            val cur = TvStore.active(appPrefs) ?: return@runOnUiThread
            if (cur.id == active.id && cur.mac.isBlank()) {
                TvStore.update(appPrefs, cur.id, cur.name, cur.ip, found.mac)
            }
        }
    }
}

internal fun MainActivity.executePcShortcut(item: PcShortcutStore.Shortcut) {
    val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
    if (sys != null) {
        if (sys == PcShortcutStore.SystemAction.WAKE_ON_LAN) {
            val active = TvStore.active(appPrefs)
            val mac = active?.mac.orEmpty()
            if (mac.isBlank()) {
                Toast.makeText(
                    this,
                    "No MAC address saved yet — connect once over Wi-Fi or set it in Settings › Saved Devices",
                    Toast.LENGTH_LONG,
                ).show()
                return
            }
            AppExecutors.io {
                client.sendWakeOnLan()
                runOnUiThread {
                    Toast.makeText(this, "Sent Wake-on-LAN to ${active?.name ?: "PC"}", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }

        val runAction = {
            if (!pcSink().isConnected()) {
                reconnectActivePc()
                Toast.makeText(this, "Connecting to PC…", Toast.LENGTH_SHORT).show()
            } else {
                val wireId = sys.wireId
                val handled = wireId != null && pcSink().sendSystemAction(wireId)
                if (!handled) {
                    val fb = sys.btFallbackSpec?.let { HidProtocol.parseShortcut(it) }
                    if (fb != null) {
                        pcSink().sendShortcut(fb)
                    } else {
                        Toast.makeText(
                            this,
                            "${sys.label} requires Wi-Fi PC Server connection",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }

        val confirm = sys.confirmMessage
        if (confirm != null) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(item.label)
                .setMessage(confirm)
                .setPositiveButton(item.label) { _, _ -> runAction() }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            runAction()
        }
        return
    }

    if (!pcSink().isConnected()) {
        reconnectActivePc()
        Toast.makeText(this, "Connecting to PC…", Toast.LENGTH_SHORT).show()
        return
    }
    HidProtocol.parseShortcut(item.spec)?.let { parsed -> pcSink().sendShortcut(parsed) }
}

internal fun MainActivity.buildPcShortcutChip(
    item: PcShortcutStore.Shortcut,
    size: PcShortcutStore.ButtonSize,
    theme: ThemeConfig,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
): TextView {
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
    val isDanger = sys == PcShortcutStore.SystemAction.SHUTDOWN || sys == PcShortcutStore.SystemAction.REBOOT
    val isWol = sys == PcShortcutStore.SystemAction.WAKE_ON_LAN
    val textColor = when {
        isDanger -> 0xFFFF6B6B.toInt()
        isWol -> 0xFF34C759.toInt()
        else -> theme.primaryText
    }
    return TextView(this).apply {
        textSize = size.textSp
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        gravity = android.view.Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setTextColor(textColor)
        applyPcShortcutMediaIcon(
            spec = item.spec,
            rawLabel = item.label,
            iconSizePx = dp((size.textSp + 3f).toInt()),
            tintColor = textColor,
        )
        setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
        background = GradientDrawable().apply {
            cornerRadius = 10f * d
            setColor(theme.circleBtnBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onTap()
        }
        setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLongPress()
            true
        }
    }
}

/** Quick long-press menu to enter live drag-and-drop edit mode, edit, or delete a shortcut. */
internal fun MainActivity.showPcShortcutQuickActions(
    item: PcShortcutStore.Shortcut,
    onEnterEditMode: () -> Unit,
    onChanged: () -> Unit,
) {
    val actions = listOf(
        Triple("edit_mode", "Arrange shortcuts (drag & drop)", false),
        Triple("edit", "Edit shortcut", false),
        Triple("delete", "Delete", false),
    )
    showPickerSheet(item.label, actions) { action ->
        when (action) {
            "edit_mode" -> onEnterEditMode()
            "edit" -> showPcShortcutDialog(appPrefs, editing = item) { onChanged() }
            "delete" -> {
                PcShortcutStore.remove(appPrefs, item.id)
                onChanged()
            }
        }
    }
}

internal fun MainActivity.refreshPcShortcuts() {
    val wrap = findViewById<WrapLayout>(R.id.pc_shortcuts_wrap) ?: return
    val topBarKey = PcShortcutStore.Category.CUSTOM.key
    val showTopBar = PcShortcutStore.isCategoryVisible(appPrefs, topBarKey)
    val size = PcShortcutStore.getButtonSize(appPrefs)
    val editMode = pcShortcutsEditMode && showTopBar
    val baseSig = ThemeManager.getActiveBaseThemeSignature(this)
    val theme = ThemeManager.getActiveTheme(this)
    val accentColor = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val items = if (showTopBar) PcShortcutStore.listForCategoryKey(appPrefs, topBarKey) else emptyList()
    val sig = buildString {
        append(baseSig).append('|').append(accentColor).append('|').append(showTopBar)
            .append('|').append(editMode).append('|').append(size.name)
        items.forEach { append('|').append(it.id).append(':').append(it.label).append(':').append(it.spec).append(':').append(it.categoryKey) }
    }
    if (wrap.childCount > 0 && lastPcShortcutsSig == sig) {
        wrap.visibility = View.VISIBLE
        return
    }
    lastPcShortcutsSig = sig

    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    wrap.removeAllViews()
    wrap.visibility = View.VISIBLE

    wrap.hGapPx = dp(size.gapDp)
    wrap.vGapPx = dp(size.gapDp)

    if (showTopBar) {
        if (editMode) {
            items.forEach { item ->
                wrap.addView(
                    PcShortcutsVisualEditor.buildOrganizeChip(
                        activity = this,
                        item = item,
                        categoryKey = topBarKey,
                        size = size,
                        theme = theme,
                        accentColor = accentColor,
                        onLongPressEdit = {
                            showPcShortcutDialog(appPrefs, editing = item) { refreshPcShortcuts() }
                        },
                    )
                )
            }
            PcShortcutsVisualEditor.attachLiveWrapDrag(
                dropContainer = wrap,
                wrap = wrap,
                categoryKey = topBarKey,
                onDropAtIndex = { draggedId, insertIndex ->
                    PcShortcutStore.moveShortcutToIndex(appPrefs, draggedId, topBarKey, insertIndex)
                    lastPcShortcutsSig = ""
                    refreshPcShortcuts()
                },
            )
        } else {
            wrap.setOnDragListener(null)
            wrap.layoutTransition = null
            items.forEach { item ->
                wrap.addView(
                    buildPcShortcutChip(
                        item = item,
                        size = size,
                        theme = theme,
                        onTap = { executePcShortcut(item) },
                        onLongPress = {
                            // Long-pressing any Top Bar chip enters live in-place Organize Mode immediately
                            pcShortcutsEditMode = true
                            refreshPcShortcuts()
                        },
                    )
                )
            }
        }

        val addChip = TextView(this).apply {
            tag = "wrap_ctrl"
            text = "+"
            textSize = size.textSp + 1f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(theme.btnAccentBg)
            setPadding(dp(size.padHDp), dp(size.padVDp - 1), dp(size.padHDp), dp(size.padVDp - 1))
            contentDescription = "Add shortcut to Top Bar"
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(0)
                setStroke(dp(1), theme.btnGhostBorder)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showPcShortcutDialog(appPrefs, initialCategoryKey = topBarKey) { refreshPcShortcuts() }
            }
        }
        wrap.addView(addChip)
    } else {
        wrap.setOnDragListener(null)
        wrap.layoutTransition = null
    }

    if (editMode) {
        val categoriesChip = TextView(this).apply {
            tag = "wrap_ctrl"
            text = "≡ Organize All"
            textSize = size.textSp
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
            setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            contentDescription = "Organize all shortcut categories"
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                pcShortcutsEditMode = false
                refreshPcShortcuts()
                showPcMoreCategoriesSheet(startInEditMode = true)
            }
        }
        wrap.addView(categoriesChip)

        val doneChip = TextView(this).apply {
            tag = "wrap_ctrl"
            text = "Done"
            textSize = size.textSp
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(ColorUtil.contrastText(accentColor))
            setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            contentDescription = "Finish organizing shortcuts"
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(accentColor)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                pcShortcutsEditMode = false
                refreshPcShortcuts()
            }
        }
        wrap.addView(doneChip)
    } else {
        // Single consistent "More ▾" pill stays available even when Top Bar shortcuts are hidden
        val moreChip = TextView(this).apply {
            text = "More ▾"
            textSize = size.textSp
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (theme.statusBarLightIcons) theme.primaryText else accentColor)
            setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            contentDescription = "More PC categories (Media, Miscellaneous, Display, Power)"
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(ColorUtil.withAlpha(accentColor, if (theme.statusBarLightIcons) 0x22 else 0x2C))
                setStroke(dp(1), ColorUtil.withAlpha(accentColor, 0x88))
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showPcMoreCategoriesSheet(startInEditMode = false)
            }
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showPcMoreCategoriesSheet(startInEditMode = true)
                true
            }
        }
        wrap.addView(moreChip)
    }
}

/**
 * Spacious full-width bottom sheet for secondary PC categories (Media, Display, Power & custom)
 * with a live in-place **Edit** mode so users drag & drop chips directly on the actual shortcuts
 * layout and see changes on the Top Bar & categories in real time.
 */
internal fun MainActivity.showPcMoreCategoriesSheet(startInEditMode: Boolean = false) {
    val theme = ThemeManager.getActiveTheme(this)
    val accentColor = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    var editMode = startInEditMode

    val sheet = createDraggableBottomSheet(
        theme = theme,
        horizontalPaddingDp = 18,
        bottomPaddingDp = 24,
        defaultHeightFraction = if (startInEditMode) 0.70f else 0.50f,
    )
    val dialog = sheet.dialog
    val root = sheet.sheetRoot

    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(4) }
    }
    val titleView = TextView(this).apply {
        text = if (editMode) "Organize Shortcuts" else "More"
        textSize = 17.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        setTextColor(theme.primaryText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    header.addView(titleView)

    fun shortSizeLabel(s: PcShortcutStore.ButtonSize): String = when (s) {
        PcShortcutStore.ButtonSize.SMALL -> "Size: S"
        PcShortcutStore.ButtonSize.MEDIUM -> "Size: M"
        PcShortcutStore.ButtonSize.LARGE -> "Size: L"
    }

    fun styleEditPill(btn: TextView, active: Boolean) {
        btn.text = if (active) "Done" else "≡ Organize"
        btn.setTextColor(if (active) ColorUtil.contrastText(accentColor) else theme.primaryText)
        btn.background = GradientDrawable().apply {
            cornerRadius = 9f * d
            if (active) {
                setColor(accentColor)
            } else {
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
            }
        }
    }

    val sizeBtn = TextView(this).apply {
        text = shortSizeLabel(PcShortcutStore.getButtonSize(appPrefs))
        textSize = 11.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        setTextColor(theme.secondaryText)
        setPadding(dp(9), dp(5), dp(9), dp(5))
        background = GradientDrawable().apply {
            cornerRadius = 9f * d
            setColor(theme.surfaceBg)
            setStroke(dp(1), theme.btnGhostBorder)
        }
    }
    val editToggleBtn = TextView(this).apply {
        textSize = 12f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        setPadding(dp(10), dp(5), dp(10), dp(5))
    }
    styleEditPill(editToggleBtn, editMode)

    header.addView(editToggleBtn)
    header.addView(sizeBtn, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).also { it.marginStart = dp(6) })
    root.addView(header)

    val editHintView = TextView(this).apply {
        text = "Drag any shortcut (or ≡ on categories) to arrange · Hold a shortcut to edit or delete"
        textSize = 11.5f
        setTextColor(theme.secondaryText)
        visibility = if (editMode) View.VISIBLE else View.GONE
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).also { it.bottomMargin = dp(8) }
    }
    root.addView(editHintView)

    val scroll = object : android.widget.ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val mode = View.MeasureSpec.getMode(heightMeasureSpec)
            val size = View.MeasureSpec.getSize(heightMeasureSpec)
            val maxH = if (editMode) {
                (resources.displayMetrics.heightPixels * 0.72f).toInt()
            } else {
                sheet.defaultHeightPx
            }
            val constrained = if (mode == View.MeasureSpec.EXACTLY) {
                heightMeasureSpec
            } else {
                val limit = if (mode == View.MeasureSpec.AT_MOST) minOf(size, maxH) else maxH
                View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST)
            }
            super.onMeasure(widthMeasureSpec, constrained)
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    scroll.addView(body)
    root.addView(scroll)

    lateinit var renderSheet: () -> Unit
    renderSheet = render@{
        val savedScrollY = scroll.scrollY
        body.removeAllViews()
        val chipSize = PcShortcutStore.getButtonSize(appPrefs)
        sizeBtn.text = shortSizeLabel(chipSize)
        titleView.text = if (editMode) "Organize Shortcuts" else "More"
        editHintView.visibility = if (editMode) View.VISIBLE else View.GONE
        styleEditPill(editToggleBtn, editMode)
        scroll.requestLayout()

        if (editMode) {
            PcShortcutsVisualEditor.renderEditableCategoryCards(
                activity = this,
                prefs = appPrefs,
                container = body,
                scroll = scroll,
                theme = theme,
                accentColor = accentColor,
                wifiPc = if (wifiPcMode) wifiPc else null,
                onMutated = {
                    refreshPcShortcuts()
                    refreshShortcuts()
                    renderSheet()
                },
            )
            scroll.post { scroll.scrollTo(0, savedScrollY) }
            return@render
        }

        val topBarKey = PcShortcutStore.Category.CUSTOM.key
        val topBarHidden = !PcShortcutStore.isCategoryVisible(appPrefs, topBarKey)
        val topBarCat = PcShortcutStore.allCategories(appPrefs).firstOrNull { it.key == topBarKey }
        val topBarItems = if (topBarHidden) PcShortcutStore.listForCategoryKey(appPrefs, topBarKey) else emptyList()

        val pinnedPcApps = if (wifiPcMode) wifiPc.loadShortcuts() else emptyList()
        val secondaryCats = buildList {
            if (topBarHidden && topBarCat != null && topBarItems.isNotEmpty()) {
                add(topBarCat)
            }
            PcShortcutStore.visibleMoreCategories(appPrefs, includePcApps = wifiPcMode).forEach { cat ->
                if (cat.key != PcShortcutStore.PC_APPS_CATEGORY_KEY || pinnedPcApps.isNotEmpty()) {
                    add(cat)
                }
            }
        }

        if (secondaryCats.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = GradientDrawable().apply {
                    cornerRadius = 14f * d
                    setColor(theme.surfaceBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            emptyCard.addView(TextView(this).apply {
                text = "All categories are currently hidden for this PC."
                textSize = 14f
                setTextColor(theme.secondaryText)
            })
            emptyCard.addView(Button(this).apply {
                text = "Show Categories"
                isAllCaps = false
                textSize = 14f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(theme.btnAccentText)
                background = GradientDrawable().apply {
                    cornerRadius = 10f * d
                    setColor(theme.btnAccentBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(42),
                ).also { it.topMargin = dp(12) }
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    editMode = true
                    renderSheet()
                }
            })
            body.addView(emptyCard)
        } else {
            val missingMoreIcons = ArrayList<Pair<DeviceApp, android.widget.ImageView>>()
            val chipIconPx = dp(when (chipSize) {
                PcShortcutStore.ButtonSize.SMALL -> 16
                PcShortcutStore.ButtonSize.MEDIUM -> 18
                PcShortcutStore.ButtonSize.LARGE -> 20
            })

            secondaryCats.forEachIndexed { idx, cat ->
                if (cat.key == PcShortcutStore.PC_APPS_CATEGORY_KEY) {
                    val appsCard = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14), dp(12), dp(14), dp(14))
                        background = GradientDrawable().apply {
                            cornerRadius = 14f * d
                            setColor(theme.surfaceBg)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { if (idx > 0) it.topMargin = dp(12) }
                    }
                    val appsHeader = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).also { it.bottomMargin = dp(10) }
                    }
                    appsHeader.addView(TextView(this).apply {
                        text = cat.label.uppercase()
                        textSize = 12f
                        letterSpacing = 0.06f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(theme.sectionLabel)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    appsHeader.addView(TextView(this).apply {
                        text = "+ Add app"
                        textSize = 12.5f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(theme.btnAccentBg)
                        setPadding(dp(10), dp(2), dp(2), dp(2))
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            showPcAppPickerDialog(this@showPcMoreCategoriesSheet, wifiPc) {
                                refreshShortcuts()
                                renderSheet()
                            }
                        }
                    })
                    appsCard.addView(appsHeader)

                    val appsWrap = WrapLayout(this).apply {
                        hGapPx = dp(chipSize.gapDp)
                        vGapPx = dp(chipSize.gapDp)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        )
                    }
                    pinnedPcApps.forEach { app ->
                        val chip = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = android.view.Gravity.CENTER_VERTICAL
                            setPadding(dp(chipSize.padHDp), dp(chipSize.padVDp), dp(chipSize.padHDp), dp(chipSize.padVDp))
                            background = GradientDrawable().apply {
                                cornerRadius = 10f * d
                                setColor(theme.circleBtnBg)
                                setStroke(dp(1), theme.btnGhostBorder)
                            }
                            isClickable = true
                            isFocusable = true
                            setOnClickListener {
                                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                if (!wifiPc.isConnected()) {
                                    Toast.makeText(it.context, "PC not connected over Wi-Fi — reconnecting…", Toast.LENGTH_SHORT).show()
                                    reconnectActivePc()
                                    return@setOnClickListener
                                }
                                maybeAutoSwitchLinkedTvOnInput()
                                wifiPc.launchApp(app.id)
                                dialog.dismiss()
                            }
                            setOnLongClickListener {
                                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                editMode = true
                                renderSheet()
                                true
                            }
                        }
                        val iconView = android.widget.ImageView(this).apply {
                            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            layoutParams = LinearLayout.LayoutParams(chipIconPx, chipIconPx).also { it.marginEnd = dp(6) }
                        }
                        val cached = wifiPc.loadCachedAppIcon(app.id)
                        if (cached != null) {
                            iconView.setImageBitmap(cached)
                            iconView.visibility = View.VISIBLE
                        } else {
                            iconView.visibility = View.GONE
                            missingMoreIcons.add(app to iconView)
                        }
                        chip.addView(iconView)
                        chip.addView(TextView(this).apply {
                            text = app.title
                            textSize = chipSize.textSp
                            setTextColor(theme.primaryText)
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        appsWrap.addView(chip)
                    }
                    appsCard.addView(appsWrap)
                    body.addView(appsCard)
                    return@forEachIndexed
                }

                val isMovedTopBar = cat.key == topBarKey
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(14))
                    background = GradientDrawable().apply {
                        cornerRadius = 14f * d
                        setColor(theme.surfaceBg)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { if (idx > 0) it.topMargin = dp(12) }
                }

                val catHeader = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).also { it.bottomMargin = dp(10) }
                }
                val keepOpenHint = if (cat.key == PcShortcutStore.Category.MEDIA.key) " · stays open" else ""
                catHeader.addView(TextView(this).apply {
                    text = cat.label.uppercase() + keepOpenHint
                    textSize = 12f
                    letterSpacing = 0.06f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(theme.sectionLabel)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (isMovedTopBar) {
                    catHeader.addView(TextView(this).apply {
                        text = "Show on Top"
                        textSize = 11.5f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(accentColor)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                        background = GradientDrawable().apply {
                            cornerRadius = 8f * d
                            setColor(ColorUtil.withAlpha(accentColor, 0x1A))
                            setStroke(dp(1), ColorUtil.withAlpha(accentColor, 0x66))
                        }
                        setOnClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            PcShortcutStore.setCategoryVisible(appPrefs, topBarKey, true)
                            refreshPcShortcuts()
                            renderSheet()
                        }
                    })
                }
                catHeader.addView(TextView(this).apply {
                    text = "+ Add shortcut"
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(theme.btnAccentBg)
                    setPadding(dp(10), dp(2), dp(2), dp(2))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        showPcShortcutDialog(appPrefs, initialCategoryKey = cat.key) {
                            refreshPcShortcuts()
                            renderSheet()
                        }
                    }
                })
                card.addView(catHeader)

                val catWrap = WrapLayout(this).apply {
                    hGapPx = dp(chipSize.gapDp)
                    vGapPx = dp(chipSize.gapDp)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                }
                val items = PcShortcutStore.listForCategoryKey(appPrefs, cat.key)
                if (items.isEmpty()) {
                    catWrap.addView(TextView(this).apply {
                        text = "No shortcuts yet"
                        textSize = 13f
                        setTextColor(theme.secondaryText)
                    })
                } else {
                    val stayOpen = cat.key == PcShortcutStore.Category.MEDIA.key
                    items.forEach { item ->
                        catWrap.addView(
                            buildPcShortcutChip(
                                item = item,
                                size = chipSize,
                                theme = theme,
                                onTap = {
                                    executePcShortcut(item)
                                    if (!stayOpen) dialog.dismiss()
                                },
                                onLongPress = {
                                    showPcShortcutQuickActions(
                                        item = item,
                                        onEnterEditMode = {
                                            editMode = true
                                            renderSheet()
                                        },
                                        onChanged = {
                                            refreshPcShortcuts()
                                            renderSheet()
                                        },
                                    )
                                },
                            )
                        )
                    }
                }
                card.addView(catWrap)
                body.addView(card)
            }
            if (missingMoreIcons.isNotEmpty()) {
                AppExecutors.io {
                    missingMoreIcons.forEach { (app, iv) ->
                        val bmp = wifiPc.fetchAppIcon(app.id) ?: return@forEach
                        runOnUiThread {
                            if (dialog.isShowing && !isFinishing) {
                                iv.setImageBitmap(bmp)
                                iv.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            }
        }
    }

    editToggleBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        editMode = !editMode
        renderSheet()
    }
    sizeBtn.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        PcShortcutStore.cycleButtonSize(appPrefs)
        refreshPcShortcuts()
        renderSheet()
    }

    renderSheet()
    sheet.bindScrollableContent(scroll, titleView, editHintView)
    sheet.show()
}

