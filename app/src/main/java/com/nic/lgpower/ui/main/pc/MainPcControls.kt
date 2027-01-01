package com.nic.lgpower.ui.main.pc

import com.nic.lgpower.ui.main.*

import com.nic.lgpower.ui.confirmMessage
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
import android.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.ui.localizedLabel
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.ui.views.UiKit
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.ui.pc.showWifiPcPairDialog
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
import com.nic.lgpower.devices.pc.PcKeyboardLogic
import com.nic.lgpower.ui.views.WrapLayout
import com.nic.lgpower.ui.views.createDraggableBottomSheet
import com.nic.lgpower.ui.views.showPickerSheet
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** PC Trackpad, inline keyboard/modifier dock, Fn drawer, PC shortcuts bar, and More Categories sheet. */

internal fun MainActivity.setupPcModeControls() {
    val dragLayer = findViewById<View>(R.id.pc_touchpad_drag_layer) ?: findViewById(R.id.pc_touchpad_surface)
    com.nic.lgpower.ui.views.UiKit.excludeLeftEdgeSystemBackGesture(dragLayer)
    // Keep touchpad non-focusable so touching/dragging never steals focus or dismisses the soft keyboard
    dragLayer.isFocusable = false
    dragLayer.isFocusableInTouchMode = false
    val dragBadge = findViewById<View>(R.id.pc_drag_badge)
    var pcLeftBtnHeld = false
    var pcRightBtnHeld = false
    pcTouchpadGesture = PcTouchpadGesture(
        hid = pcSink(),
        density = resources.displayMetrics.density,
        onDragLockChanged = { dragging ->
            dragBadge.visibility = if (dragging) View.VISIBLE else View.GONE
        },
        onMouseClick = {
            if (isAirMouseActive) airMouseController.stabilizeForClick()
            flushPendingPcTextEdit()
            clearPcKeyboardBuffer()
        },
    ).also {
        it.isCtrlLocked = { (pcLockedMods and HidProtocol.MOD_LEFT_CTRL) != 0 }
        it.isExternalButtonHeld = { pcLeftBtnHeld || pcRightBtnHeld }
    }
    findViewById<View>(R.id.btn_pc_air_mouse)?.apply {
        setOnClickListener { toggleAirMouse(it) }
        setOnLongClickListener { showAirMouseSensitivityPicker(it); true }
    }
    findViewById<View>(R.id.btn_pc_scroll_toggle)?.setOnClickListener { cycleAirMouseScrollSide(it) }
    bindAirMouseScrollWheel(findViewById(R.id.pc_air_mouse_scroll_left))
    bindAirMouseScrollWheel(findViewById(R.id.pc_air_mouse_scroll_right))
    dragLayer.setOnTouchListener { v, ev ->
        if (isAirMouseActive) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> airMouseController.setPaused(true, "pc_drag")
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    airMouseController.setPaused(false, "pc_drag")
                    airMouseController.stabilizeForClick()
                }
            }
        }
        pcTouchpadGesture?.onTouch(v, ev) ?: false
    }
    findViewById<View>(R.id.pc_status_banner).setOnClickListener {
        reconnectActivePc(userTappedBanner = true)
    }
    setupPcMouseClickButtons(
        onLeftHeldChanged = { pcLeftBtnHeld = it },
        onRightHeldChanged = { pcRightBtnHeld = it },
    )
    findViewById<View>(R.id.pc_touchpad_surface)?.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if ((bottom - top) != (oldBottom - oldTop) && isAirMouseActive) {
            v.post { if (!isFinishing && !isDestroyed && isAirMouseActive) refreshPcMouseButtonsVisibility() }
        }
    }
    findViewById<View>(R.id.pc_touchpad_middle_zone)?.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
        val availH = bottom - top
        val hint = findViewById<TextView>(R.id.pc_touchpad_hint)
        if (hint != null) {
            val fits = availH >= hint.measuredHeight + (4f * resources.displayMetrics.density).toInt()
            val targetAlpha = if (fits) 1f else 0f
            if (hint.alpha != targetAlpha) hint.alpha = targetAlpha
        }
        val minWheelH = (44f * resources.displayMetrics.density).toInt()
        val wheelsFit = availH >= minWheelH
        listOf(R.id.pc_air_mouse_scroll_left, R.id.pc_air_mouse_scroll_right).forEach { id ->
            findViewById<com.nic.lgpower.ui.views.AirMouseScrollWheelView>(id)?.let { w ->
                val targetAlpha = if (wheelsFit) 1f else 0f
                if (w.alpha != targetAlpha) w.alpha = targetAlpha
                if (!wheelsFit) w.cancelInteraction()
                w.isEnabled = wheelsFit
            }
        }
    }
    setupPcMediaAndAudioControls()
    setupPcInlineKeyboard()
    setupPcLandscapeControls()
}

internal fun MainActivity.refreshPcMouseButtonsVisibility() {
    val row = findViewById<View>(R.id.pc_mouse_buttons_row) ?: return
    val activeId = TvStore.activeId(appPrefs)
    val show = pcMode && !pcCouchMode &&
        com.nic.lgpower.devices.pc.PcModePrefs.isShowMouseButtons(appPrefs, activeId)
    row.visibility = if (show) View.VISIBLE else View.GONE
    val d = resources.displayMetrics.density
    val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val basePx = ((if (isLandscape) 36f else 40f) * d).toInt()
    val surfaceH = findViewById<View>(R.id.pc_touchpad_surface)?.height ?: 0
    val btnHeightPx = if (show && isAirMouseActive && !softKeyboardVisible) {
        com.nic.lgpower.ui.gestures.AirMouseEngine.getClickButtonSize(appPrefs, activeId).computeHeightPx(
            baseHeightPx = basePx,
            surfaceHeightPx = surfaceH,
            density = d,
            topReservePx = ((if (isLandscape) 92f else 98f) * d).toInt(),
        )
    } else {
        basePx
    }
    row.layoutParams?.let { lp ->
        if (lp.height != btnHeightPx) {
            lp.height = btnHeightPx
            row.layoutParams = lp
        }
    }
    val expanded = show && isAirMouseActive && btnHeightPx >= (60f * d).toInt()
    val theme = ThemeManager.getActiveTheme(this)
    fun syncButtonLabel(btn: TextView?, labelRes: Int) {
        btn ?: return
        btn.gravity = android.view.Gravity.CENTER
        btn.textSize = 13f
        btn.setTypeface(btn.typeface, android.graphics.Typeface.BOLD)
        val want = if (expanded) getString(labelRes) else ""
        if (btn.text?.toString() != want) btn.text = want
        if (expanded) {
            btn.setTextColor(ColorUtil.withAlpha(theme.secondaryText, 0xCC))
        }
    }
    syncButtonLabel(findViewById(R.id.btn_pc_left_click), R.string.remote_left)
    syncButtonLabel(findViewById(R.id.btn_pc_right_click), R.string.remote_right)

    findViewById<View>(R.id.pc_status_banner)?.let { banner ->
        (banner.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
            val targetBottom = if (show) {
                btnHeightPx + (8f * d).toInt()
            } else {
                ((if (isLandscape) 12f else 14f) * d).toInt()
            }
            if (lp.bottomMargin != targetBottom) {
                lp.bottomMargin = targetBottom
                banner.layoutParams = lp
            }
        }
    }
    findViewById<View>(R.id.pc_touchpad_middle_zone)?.let { zone ->
        (zone.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
            val targetBottom = if (show) {
                btnHeightPx + (4f * d).toInt()
            } else {
                ((if (isLandscape) 8f else 10f) * d).toInt()
            }
            if (lp.bottomMargin != targetBottom) {
                lp.bottomMargin = targetBottom
                zone.layoutParams = lp
            }
        }
    }
}

internal fun MainActivity.stylePcClickZoneButton(btn: TextView?, isLeft: Boolean, pressed: Boolean) {
    btn ?: return
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val r = 20.5f * d
    val radii = if (isLeft) {
        floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, r, r)
    } else {
        floatArrayOf(0f, 0f, 0f, 0f, r, r, 0f, 0f)
    }
    btn.setTextColor(
        if (pressed) theme.primaryText else ColorUtil.withAlpha(theme.secondaryText, 0xCC)
    )
    btn.background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadii = radii
        setColor(
            if (pressed) ColorUtil.withAlpha(theme.primaryText, 0x1A)
            else ColorUtil.withAlpha(theme.windowBg, 0x22)
        )
    }
}

private fun MainActivity.setupPcMouseClickButtons(
    onLeftHeldChanged: (Boolean) -> Unit,
    onRightHeldChanged: (Boolean) -> Unit,
) {
    fun bindButton(
        btn: TextView?,
        isLeft: Boolean,
        hidButton: Int,
        onHeldChanged: (Boolean) -> Unit,
    ) {
        btn ?: return
        var held = false
        val release: () -> Unit = {
            stylePcClickZoneButton(btn, isLeft = isLeft, pressed = false)
            if (held) {
                held = false
                onHeldChanged(false)
                pcSink().setMouseButton(hidButton, false)
            }
        }
        btn.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    held = true
                    onHeldChanged(true)
                    activeHoldReleases[btn] = release
                    if (isAirMouseActive) airMouseController.stabilizeForClick()
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    stylePcClickZoneButton(btn, isLeft = isLeft, pressed = true)
                    flushPendingPcTextEdit()
                    clearPcKeyboardBuffer()
                    maybeAutoSwitchLinkedTvOnInput()
                    pcSink().wakeLink()
                    pcSink().setMouseButton(hidButton, true)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    activeHoldReleases.remove(btn)
                    val wasHeld = held
                    release()
                    if (wasHeld) v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    activeHoldReleases.remove(btn)
                    release()
                    true
                }
                else -> true
            }
        }
    }

    bindButton(
        btn = findViewById(R.id.btn_pc_left_click),
        isLeft = true,
        hidButton = HidProtocol.MOUSE_LEFT,
        onHeldChanged = onLeftHeldChanged,
    )
    bindButton(
        btn = findViewById(R.id.btn_pc_right_click),
        isLeft = false,
        hidButton = HidProtocol.MOUSE_RIGHT,
        onHeldChanged = onRightHeldChanged,
    )
    refreshPcMouseButtonsVisibility()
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
        view.setOnClickListener {
            sendPcKeyWithActiveMods(hidCode)
        }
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
                            if (isDemoActive()) {
                                clearPcKeyboardBuffer()
                            } else if (!pcSink().isConnected()) {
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
                            activeHoldReleases.remove(v)
                            pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
                            pcKeyRepeatRunnable = null
                        }
                    }
                    false
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelledByScroll = true
                    v.isPressed = false
                    activeHoldReleases.remove(v)
                    pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
                    pcKeyRepeatRunnable = null
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    activeHoldReleases.remove(v)
                    pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
                    pcKeyRepeatRunnable = null
                    if (!cancelledByScroll) {
                        if (!didRepeat) {
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            v.performClick()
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
        if (isPcLandscapeLayout()) {
            togglePcLandscapeFnTab()
        } else {
            pcFnDrawerOpen = !pcFnDrawerOpen
            refreshPcFnDrawerUi()
        }
    }

    // Populate collapsible Fn special-key drawer (Navigation/System + F1..F12; portrait only)
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    fun populateFnRow(containerId: Int, keys: List<HidProtocol.SpecialKey>) {
        val row = findViewById<LinearLayout>(containerId) ?: return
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
        updateBackCallback()
        if (hasFocus && isAirMouseActive) {
            // Freeze cursor immediately during the ~100ms soft keyboard slide-in animation
            airMouseController.stabilizeForClick(400L)
        }
    }

    input.onEmptyBackspace = {
        if (pcMode) {
            pauseAirMouseForTypingPulse()
            sendPcKeyWithActiveMods(HidProtocol.KEY_BACKSPACE)
        }
    }

    input.onSelectionMoved = { _, selEnd ->
        // Only flush on a pure caret move (tap elsewhere in the sentence). During normal typing or
        // backspacing Android mutates `input.text` and fires `onSelectionChanged` *before*
        // `afterTextChanged`, in which case `input.text` no longer matches `pendingEditText`.
        if (!pcResettingInput && pcMode && pcPendingEditRunnable != null &&
            pcState.pendingEditSelectionEnd >= 0 && selEnd != pcState.pendingEditSelectionEnd &&
            pcState.pendingEditText != null && input.text?.toString() == pcState.pendingEditText
        ) {
            flushPendingPcTextEdit(input, selectionEndOverride = pcState.pendingEditSelectionEnd)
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
        pauseAirMouseForTypingPulse()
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
            val now = android.os.SystemClock.uptimeMillis()
            val pendingAge = if (pcState.pendingEditStartMs > 0L) now - pcState.pendingEditStartMs else 0L
            // Flush immediately once a pending edit reaches the 180ms cap so continuous typing
            // can never starve flushes or merge edits from two different parts of the sentence.
            if (pcPendingEditRunnable != null && pendingAge >= 180L) {
                flushPendingPcTextEdit(input)
            } else {
                schedulePcTextEditFlush(input)
            }
        } else {
            flushPendingPcTextEdit(input)
        }
    }
}

internal fun MainActivity.cancelPendingPcTextEdit() {
    pcPendingEditRunnable?.let { statusHandler.removeCallbacks(it) }
    pcPendingEditRunnable = null
    pcState.pendingEditStartMs = 0L
    pcState.pendingEditSelectionEnd = -1
    pcState.pendingEditText = null
}

internal fun MainActivity.schedulePcTextEditFlush(input: EditText) {
    pcPendingEditRunnable?.let { statusHandler.removeCallbacks(it) }
    if (pcState.pendingEditStartMs == 0L) {
        pcState.pendingEditStartMs = android.os.SystemClock.uptimeMillis()
    }
    pcState.pendingEditSelectionEnd = input.selectionEnd
    pcState.pendingEditText = input.text?.toString()
    val task = Runnable {
        pcPendingEditRunnable = null
        flushPendingPcTextEdit(input)
    }
    pcPendingEditRunnable = task
    statusHandler.postDelayed(task, 90L)
}

internal fun MainActivity.flushPendingPcTextEdit(
    input: EditText? = findViewById(R.id.pc_keyboard_input),
    selectionEndOverride: Int? = null,
) {
    val savedSel = selectionEndOverride ?: pcState.pendingEditSelectionEnd.takeIf { it >= 0 }
    cancelPendingPcTextEdit()
    if (!pcMode || input == null) return
    val current = input.text?.toString() ?: ""
    val edit = PcKeyboardLogic.computeCursorEdit(
        previous = pcLastSentText,
        current = current,
        previousCursor = pcCursorPos,
        currentSelectionEnd = savedSel ?: input.selectionEnd,
    )
    if (edit.isNoOp) return
    if (isDemoActive()) {
        pcLastSentText = current
        pcCursorPos = edit.newCursor
        return
    }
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
    val demo = isDemoActive()
    if (!demo && !pcSink().isConnected()) {
        reconnectActivePc()
        return
    }
    val mods = pcOneShotMods or pcLockedMods
    if (!demo) {
        pcSink().sendKeyTap(hidKeyCode, mods)
    }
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
            HidProtocol.KEY_DOWN,
            HidProtocol.KEY_HOME,
            HidProtocol.KEY_END,
            HidProtocol.KEY_PAGE_UP,
            HidProtocol.KEY_PAGE_DOWN -> clearPcKeyboardBuffer()
        }
    }
}

internal fun MainActivity.sendPcTypedWithActiveMods(typed: String) {
    if (isDemoActive()) {
        consumePcOneShotModifiers()
        return
    }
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
    val isMac = com.nic.lgpower.devices.pc.PcModePrefs.getHostOs(appPrefs).isMacOs
    val specs = listOf(
        Triple(R.id.btn_pc_mod_ctrl, HidProtocol.MOD_LEFT_CTRL, "Ctrl"),
        Triple(R.id.btn_pc_mod_shift, HidProtocol.MOD_LEFT_SHIFT, "Shift"),
        Triple(R.id.btn_pc_mod_alt, HidProtocol.MOD_LEFT_ALT, if (isMac) "Opt" else "Alt"),
        Triple(R.id.btn_pc_mod_win, HidProtocol.MOD_LEFT_GUI, if (isMac) "Cmd" else "Win"),
    )
    val activeLabels = ArrayList<String>(4)
    specs.forEach { (id, bit, label) ->
        val tv = findViewById<TextView>(id) ?: return@forEach
        val locked = (pcLockedMods and bit) != 0
        val oneShot = (pcOneShotMods and bit) != 0
        val active = locked || oneShot
        if (active) activeLabels.add(label)
        tv.text = if (locked) "$label ●" else label
        tv.contentDescription = label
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
        lockBadges.isNotEmpty() -> getString(R.string.pc_locks_on_placeholder_fmt, lockBadges.joinToString(" · "))
        else -> getString(R.string.pc_keyboard_placeholder)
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
    val landscape = isPcLandscapeLayout()
    val fnActive = if (landscape) {
        com.nic.lgpower.devices.pc.PcModePrefs.getLandscapeTab(appPrefs, TvStore.activeId(appPrefs)) == PC_LAND_TAB_FKEYS
    } else {
        pcFnDrawerOpen
    }

    val fnAccent = if (landscape) (ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg) else theme.btnAccentBg
    val fnAccentText = if (landscape) ColorUtil.contrastText(fnAccent) else theme.btnAccentText
    findViewById<View>(R.id.pc_fn_drawer)?.visibility = if (pcFnDrawerOpen) View.VISIBLE else View.GONE
    findViewById<TextView>(R.id.btn_pc_fn_toggle)?.apply {
        text = when {
            landscape && anyLockOn -> "Fn ●"
            landscape -> "Fn"
            fnActive -> "Fn ▾"
            anyLockOn -> "Fn ▴ ●"
            else -> "Fn ▴"
        }
        contentDescription = getString(if (fnActive) R.string.pc_fn_hide_desc else R.string.pc_fn_toggle_desc)
        tooltipText = getString(R.string.pc_fn_tooltip)
        setTextColor(
            when {
                fnActive -> fnAccentText
                anyLockOn -> fnAccent
                else -> theme.primaryText
            }
        )
        background = GradientDrawable().apply {
            cornerRadius = (if (landscape) 8f else 99f) * d
            if (fnActive) {
                setColor(fnAccent)
            } else {
                setColor(ColorUtil.withAlpha(fnAccent, if (anyLockOn) 0x38 else 0x26))
                setStroke(
                    (1f * d).toInt(),
                    ColorUtil.withAlpha(fnAccent, if (anyLockOn) 0xFF else 0x88),
                )
            }
        }
    }
    if (landscape) {
        refreshPcLandscapeFkeysLedState()
        return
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
    val mainRoot = findViewById<View>(R.id.main_root)
    if (hadFocus || softKeyboardVisible) {
        mainRoot?.requestFocus()
        if (input.hasFocus()) input.clearFocus()
        androidx.core.view.WindowCompat.getInsetsController(window, mainRoot ?: input)
            .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        val token = input.windowToken ?: window.decorView.windowToken
        if (token != null) {
            imm?.hideSoftInputFromWindow(token, 0)
        }
    }
    pcInputFocused = false
    updateBackCallback()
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
            schedulePcConnectingBanner(banner, getString(R.string.quickpad_connecting_bt))
        }
        BluetoothHidClient.State.NeedsPermission -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = getString(R.string.pc_banner_bt_permission)
            banner?.visibility = View.VISIBLE
        }
        BluetoothHidClient.State.BluetoothOff -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = getString(R.string.pc_banner_bt_off)
            banner?.visibility = View.VISIBLE
        }
        is BluetoothHidClient.State.NotPaired -> {
            cancelPendingPcBannerReveal()
            btManualReconnectAttempt = false
            btReconnectFailedOnce = false
            setStatus(MainActivity.TvStatus.PAIRING)
            banner?.text = getString(R.string.pc_banner_bt_not_paired)
            banner?.visibility = View.VISIBLE
        }
        BluetoothHidClient.State.Unsupported -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = getString(R.string.pc_banner_bt_android9)
            banner?.visibility = View.VISIBLE
        }
        BluetoothHidClient.State.Disconnected -> {
            cancelPendingPcBannerReveal()
            if (btManualReconnectAttempt) {
                btManualReconnectAttempt = false
                btReconnectFailedOnce = true
            }
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = getString(
                if (btReconnectFailedOnce) R.string.pc_banner_bt_reconnect_failed
                else R.string.pc_status_disconnected
            )
            banner?.visibility = View.VISIBLE
        }
    }
}

internal fun MainActivity.applyWifiPcState(state: WifiPcClient.State) {
    val banner = findViewById<TextView>(R.id.pc_status_banner)
    when (state) {
        is WifiPcClient.State.Connected -> {
            cancelPendingPcBannerReveal()
            wifiPairToastGen = -1
            setStatus(MainActivity.TvStatus.CONNECTED)
            banner?.visibility = View.GONE
            maybeBackfillWifiPcMac(state.ip)
            // Flush any keystrokes buffered while Wi-Fi briefly reconnected so typing never drops.
            if (pcMode && !pcCouchMode) {
                flushPendingPcTextEdit()
            }
            refreshPcShortcuts()
        }
        WifiPcClient.State.Connecting -> {
            setStatus(MainActivity.TvStatus.CHECKING)
            schedulePcConnectingBanner(banner, getString(R.string.pc_banner_wifi_connecting))
        }
        WifiPcClient.State.NeedsPairing -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.PAIRING)
            banner?.text = getString(R.string.pc_banner_wifi_pair)
            banner?.visibility = View.VISIBLE
            if (pcCouchMode && wifiPairToastGen != switchGeneration) {
                wifiPairToastGen = switchGeneration
                Toast.makeText(this, R.string.pc_couch_wifi_pair_toast, Toast.LENGTH_LONG).show()
            }
        }
        WifiPcClient.State.Disconnected -> {
            cancelPendingPcBannerReveal()
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            banner?.text = getString(R.string.pc_banner_wifi_unreachable)
            banner?.visibility = View.VISIBLE
            refreshPcShortcuts()
        }
    }
}

internal fun MainActivity.reconnectActivePc(userTappedBanner: Boolean = false) {
    if (isDemoActive()) return
    if (wifiPcMode) {
        val active = TvStore.active(appPrefs) ?: return
        if (wifiPc.state() is WifiPcClient.State.NeedsPairing || active.clientKey.isBlank()) {
            promptWifiPcRepair(active.ip, active.name, active.id)
        } else if (userTappedBanner) {
            wifiPc.reconnectTo(active.ip, active.clientKey, active.name)
        } else {
            // Avoid aborting an in-flight handshake if the user keeps typing during a brief blip.
            wifiPc.connect(active.ip, active.clientKey, active.name)
        }
        return
    }
    reconnectBluetoothPc(userTappedBanner)
}

internal fun MainActivity.promptWifiPcRepair(
    ip: String,
    name: String,
    deviceId: String? = TvStore.activeId(appPrefs),
) {
    showWifiPcPairDialog(
        prefs = appPrefs,
        deviceId = deviceId,
        ip = ip,
        name = name,
        onDialogChanged = { dlg ->
            if (dlg != null && wifiRepairDialog !== dlg) {
                wifiRepairDialog?.dismiss()
            }
            wifiRepairDialog = dlg
        },
    )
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
    if (!TvStore.isWifiPc(active) || ip.isBlank()) return
    val needsMac = active.mac.isBlank()
    val needsOs = com.nic.lgpower.devices.pc.PcModePrefs.getHostOs(appPrefs, active.id) ==
        com.nic.lgpower.devices.pc.PcModePrefs.HostOs.UNKNOWN
    if (!needsMac && !needsOs) return
    AppExecutors.io {
        val found = WifiPcDiscovery.discover(this, timeoutMs = 900)
            .firstOrNull { it.ip == ip && (it.mac.isNotBlank() || it.os.isNotBlank()) }
            ?: return@io
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val cur = TvStore.active(appPrefs) ?: return@runOnUiThread
            if (cur.id != active.id) return@runOnUiThread
            if (cur.mac.isBlank() && found.mac.isNotBlank()) {
                TvStore.update(appPrefs, cur.id, cur.name, cur.ip, found.mac)
            }
            if (needsOs && found.os.isNotBlank()) {
                val detected = com.nic.lgpower.devices.pc.PcModePrefs.setHostOsFromWire(appPrefs, cur.id, found.os)
                if (detected != com.nic.lgpower.devices.pc.PcModePrefs.HostOs.UNKNOWN) {
                    refreshPcModifierUi()
                    refreshPcShortcuts()
                    refreshPcLandscapePane()
                }
            }
        }
    }
}

internal fun MainActivity.executePcShortcut(item: PcShortcutStore.Shortcut) {
    val sys = PcShortcutStore.SystemAction.fromSpec(item.spec)
    if (sys != null) {
        if (sys == PcShortcutStore.SystemAction.SHARE) {
            openPcShareSheet()
            return
        }
        if (sys == PcShortcutStore.SystemAction.SEND_FILES) {
            launchPcFilePicker()
            return
        }
        if (sys == PcShortcutStore.SystemAction.WAKE_ON_LAN) {
            val active = TvStore.active(appPrefs)
            val mac = active?.mac.orEmpty()
            if (mac.isBlank()) {
                Toast.makeText(
                    this,
                    R.string.pc_wol_no_mac,
                    Toast.LENGTH_LONG,
                ).show()
                return
            }
            AppExecutors.io {
                webOsClient.sendWakeOnLan()
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.main_sent_wol_fmt, active?.name ?: "PC"), Toast.LENGTH_SHORT).show()
                }
            }
            return
        }

        val runAction = {
            if (isDemoActive()) {
                showDemoAction(item.label)
            } else if (!pcSink().isConnected()) {
                reconnectActivePc()
                Toast.makeText(this, getString(R.string.pc_connecting), Toast.LENGTH_SHORT).show()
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
                            getString(R.string.pc_action_requires_wifi_fmt, sys.localizedLabel(this)),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }

        val confirm = sys.confirmMessage(this)
        if (confirm != null) {
            val d = AlertDialog.Builder(this)
                .setTitle(item.label)
                .setMessage(confirm)
                .setPositiveButton(item.label) { _, _ -> runAction() }
                .setNegativeButton(R.string.common_cancel, null)
                .create()
            if (isFinishing || isDestroyed) return
            UiKit.bindDestroyAutoDismiss(d)
            d.show()
            UiKit.styleAlertDialog(d, ThemeManager.getActiveTheme(this))
        } else {
            runAction()
        }
        return
    }

    if (isDemoActive()) {
        val parsed = HidProtocol.parseShortcut(item.spec)
        if (wifiPcMode && parsed is HidProtocol.ParsedShortcut.ConsumerKey) {
            when (parsed.usage) {
                HidProtocol.CONSUMER_PLAY_PAUSE -> renderPcNowPlaying(com.nic.lgpower.core.DemoMode.demoPcMediaTogglePlayPause())
                HidProtocol.CONSUMER_NEXT_TRACK -> renderPcNowPlaying(com.nic.lgpower.core.DemoMode.demoPcMediaNext())
                HidProtocol.CONSUMER_PREV_TRACK -> renderPcNowPlaying(com.nic.lgpower.core.DemoMode.demoPcMediaPrev())
                HidProtocol.CONSUMER_VOL_UP -> {
                    val cur = com.nic.lgpower.core.DemoMode.demoPcAudioState().volume
                    renderPcAudioPill(com.nic.lgpower.core.DemoMode.setDemoPcAudioVolume((cur + 5).coerceAtMost(100), com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_MUTE_KEEP))
                }
                HidProtocol.CONSUMER_VOL_DOWN -> {
                    val cur = com.nic.lgpower.core.DemoMode.demoPcAudioState().volume
                    renderPcAudioPill(com.nic.lgpower.core.DemoMode.setDemoPcAudioVolume((cur - 5).coerceAtLeast(0), com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_MUTE_KEEP))
                }
                HidProtocol.CONSUMER_MUTE -> {
                    renderPcAudioPill(com.nic.lgpower.core.DemoMode.setDemoPcAudioVolume(com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_VOLUME_KEEP, com.nic.lgpower.devices.pc.WifiPcProto.AUDIO_MUTE_TOGGLE))
                }
            }
        }
        showDemoAction(item.label)
        return
    }

    if (!pcSink().isConnected()) {
        reconnectActivePc()
        Toast.makeText(this, getString(R.string.pc_connecting), Toast.LENGTH_SHORT).show()
        return
    }
    flushPendingPcTextEdit()
    clearPcKeyboardBuffer()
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
    val isDimmed = isPcSharingActionDimmed(item.spec)
    val textColor = when {
        isDanger -> com.nic.lgpower.ui.theme.ColorUtil.dangerText(theme.circleBtnBg)
        isWol -> com.nic.lgpower.ui.theme.ColorUtil.successText(theme.circleBtnBg)
        else -> theme.primaryText
    }
    return TextView(this).apply {
        textSize = size.textSp
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        gravity = android.view.Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        alpha = if (isDimmed) 0.42f else 1f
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
        UiKit.applyRipple(this, theme, radiusDp = 10f)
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
        Triple("edit_mode", getString(R.string.pc_shortcut_arrange), false),
        Triple("edit", getString(R.string.pc_shortcut_edit), false),
        Triple("delete", getString(R.string.common_delete), false),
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
    if (isPcLandscapeLayout()) {
        refreshPcLandscapePane()
        return
    }
    refreshPcMouseButtonsVisibility()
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
            .append('|').append(wifiPcMode).append('|').append(isDemoActive())
            .append('|').append(wifiPc.isConnected()).append('|').append(wifiPc.sharingAvailability().name)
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
            contentDescription = getString(R.string.pc_add_shortcut_top_desc)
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
            text = getString(R.string.pc_organize_all_btn)
            textSize = size.textSp
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
            setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            contentDescription = getString(R.string.pc_organize_categories_desc)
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
            text = getString(R.string.common_done)
            textSize = size.textSp
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(ColorUtil.contrastText(accentColor))
            setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            contentDescription = getString(R.string.pc_finish_organizing_desc)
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
            text = getString(R.string.pc_more_btn)
            textSize = size.textSp
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(theme.primaryText)
            setPadding(dp(size.padHDp), dp(size.padVDp), dp(size.padHDp), dp(size.padVDp))
            contentDescription = getString(R.string.pc_more_categories_desc)
            background = GradientDrawable().apply {
                cornerRadius = 10f * d
                setColor(theme.surfaceBg)
                setStroke(dp(1), theme.btnGhostBorder)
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

