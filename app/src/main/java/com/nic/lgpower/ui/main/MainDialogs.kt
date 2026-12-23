package com.nic.lgpower.ui.main

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.devices.webos.toCommandResult
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.webos.TypingSupport
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.KeyboardFocus
import com.nic.lgpower.devices.webos.isPermissionError
import com.nic.lgpower.ui.views.showShieldServicePairDialog
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.showPickerSheet

/** Picture, Sound, Input, Shield Mouse pairing, and TV Text Input dialogs for MainActivity. */

internal fun MainActivity.showPicturePicker() {
    // LG C4 SDR picture modes — the API doesn't expose a modes list
    val modes = listOf(
        "vivid"      to getString(R.string.lg_pic_vivid),
        "standard"   to getString(R.string.lg_pic_standard),
        "eco"        to getString(R.string.lg_pic_eco),
        "cinema"     to getString(R.string.lg_pic_cinema),
        "expert1"    to getString(R.string.lg_pic_expert1),
        "expert2"    to getString(R.string.lg_pic_expert2),
        "game"       to getString(R.string.lg_pic_game),
        "filmMaker"  to getString(R.string.lg_pic_filmmaker),
        "sports"     to getString(R.string.lg_pic_sports),
    )
    if (isDemoActive()) {
        displayPicturePicker(modes, "cinema")
        return
    }
    val gen = switchGeneration
    AppExecutors.io {
        val current = client.getCurrentPictureMode()
        runOnUiThread {
            if (!isFinishing && !isDestroyed && switchGeneration == gen) {
                displayPicturePicker(modes, current)
            }
        }
    }
}


internal fun MainActivity.displayPicturePicker(modes: List<Pair<String, String>>, current: String?) {
    if (isFinishing || isDestroyed) return
    showPickerSheet(getString(R.string.remote_picture_mode), modes.map { (id, label) -> Triple(id, label, id == current) }) { id ->
        if (isDemoActive()) {
            showDemoAction("Picture → $id")
        } else {
            sendCommand { client.setPictureMode(id).toCommandResult() }
        }
    }
}

internal fun MainActivity.showSoundPicker() {
    val modes = listOf(
        "standard"    to getString(R.string.lg_pic_standard),
        "movie"       to getString(R.string.lg_sound_movie),
        "music"       to getString(R.string.lg_sound_music),
        "sports"      to getString(R.string.lg_pic_sports),
        "game"        to getString(R.string.lg_sound_game),
        "news"        to getString(R.string.lg_sound_news),
        "aiSoundPlus" to getString(R.string.lg_sound_ai_plus),
    )
    if (isDemoActive()) {
        displaySoundPicker(modes, "movie")
        return
    }
    val gen = switchGeneration
    AppExecutors.io {
        val current = client.getSoundMode()
        runOnUiThread {
            if (!isFinishing && !isDestroyed && switchGeneration == gen) {
                displaySoundPicker(modes, current)
            }
        }
    }
}

internal fun MainActivity.displaySoundPicker(modes: List<Pair<String, String>>, current: String?) {
    if (isFinishing || isDestroyed) return
    showPickerSheet(getString(R.string.remote_sound_mode), modes.map { (id, label) -> Triple(id, label, id == current) }) { id ->
        if (isDemoActive()) {
            showDemoAction("Sound → $id")
        } else {
            sendCommand { client.setSoundMode(id).toCommandResult() }
        }
    }
}

internal fun MainActivity.promptShieldMousePairing(onPaired: () -> Unit = {}) {
    showShieldServicePairDialog(
        shieldMouseClient = shieldMouseClient,
        ip = shieldClient.deviceIp,
        existingDialog = shieldMousePairDialog,
        onDialogShown = { shieldMousePairDialog = it },
        onPaired = onPaired,
    )
}

internal fun MainActivity.showTextInputDialog() {
    val dialog = android.app.Dialog(this)
    dialog.setContentView(R.layout.dialog_keyboard_input)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        setGravity(android.view.Gravity.BOTTOM)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.88f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }

    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density

    dialog.findViewById<LinearLayout>(R.id.keyboard_card).background = GradientDrawable().apply {
        setColor(theme.circleBtnBg)
        cornerRadius = 23 * d
    }

    val editText = dialog.findViewById<PcKeyEditText>(R.id.keyboard_input)
    editText.setTextColor(theme.primaryText)
    editText.setHintTextColor(theme.secondaryText)
    editText.onImeBack = {
        (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(editText.windowToken, 0)
        if (dialog.isShowing) dialog.dismiss()
    }

    val sendBtn = dialog.findViewById<ImageButton>(R.id.keyboard_send)
    sendBtn.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#555555"))
    }
    sendBtn.imageTintList = ColorStateList.valueOf(Color.WHITE)

    val status = dialog.findViewById<TextView>(R.id.keyboard_status)
    status.background = GradientDrawable().apply {
        setColor(theme.circleBtnBg)
        cornerRadius = 16 * d
    }
    // The error stays up until the next send; the focus hint comes and goes with the TV.
    // Once the TV has refused typing, Send opens the text as a web search on the TV instead
    var error: String? = null
    var syncedText = ""
    var pcDialogCursorPos = 0
    var pcDialogPendingEdit: Runnable? = null

    fun cancelPcDialogPendingEdit() {
        pcDialogPendingEdit?.let { statusHandler.removeCallbacks(it) }
        pcDialogPendingEdit = null
    }

    fun flushPcDialogEdit(): Boolean {
        cancelPcDialogPendingEdit()
        if (!pcMode) return true
        val current = editText.text?.toString() ?: ""
        val edit = com.nic.lgpower.devices.pc.PcKeyboardLogic.computeCursorEdit(
            previous = syncedText,
            current = current,
            previousCursor = pcDialogCursorPos,
            currentSelectionEnd = editText.selectionEnd,
        )
        if (edit.isNoOp) return true
        if (isDemoActive()) {
            syncedText = current
            pcDialogCursorPos = edit.newCursor
            return true
        }
        if (!pcSink().isConnected()) {
            error = getString(if (wifiPcMode) R.string.pc_not_connected_wifi else R.string.pc_not_connected_bt)
            return false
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
            pcSink().sendText(edit.textToType)
        }
        syncedText = current
        pcDialogCursorPos = edit.newCursor
        return true
    }
    var focus = when {
        !lgMode && !shieldMode -> KeyboardFocus.FIELD
        shieldMode -> if (shieldClient.hasActiveImeField()) KeyboardFocus.FIELD else KeyboardFocus.NO_FIELD
        else -> KeyboardFocus.UNKNOWN
    }
    var searchOnly = lgMode && TypingSupport.isRefused(appPrefs)
    if (pcMode && !isDemoActive() && !pcSink().isConnected()) {
        error = getString(if (wifiPcMode) R.string.pc_not_connected_wifi else R.string.pc_not_connected_bt)
    }
    fun showStatus() {
        val e = error
        when {
            e != null -> { status.text = e; status.setTextColor(0xFFE05555.toInt()) }
            searchOnly -> {
                status.text = getString(R.string.remote_lg_typing_blocked)
                status.setTextColor(theme.secondaryText)
            }
            focus == KeyboardFocus.NO_FIELD -> {
                status.text = if (shieldMode) {
                    getString(R.string.remote_select_field_shield_fmt, if (androidTvMode) "Android TV" else "Shield")
                } else {
                    getString(R.string.remote_select_field_tv)
                }
                status.setTextColor(theme.secondaryText)
            }
            else -> { status.text = ""; status.visibility = View.GONE; return }
        }
        status.visibility = View.VISIBLE
    }
    if (error != null || searchOnly || (shieldMode && focus == KeyboardFocus.NO_FIELD)) showStatus()
    // A firmware update lifts the refusal; the version is read now, so the sheet leaves search
    // mode on its own when the TV reports a new one
    if (lgMode) {
        AppExecutors.io {
            client.refreshSoftwareVersion()
            if (searchOnly && !TypingSupport.isRefused(appPrefs)) runOnUiThread {
                if (!dialog.isShowing) return@runOnUiThread
                searchOnly = false
                showStatus()
            }
        }
    }

    fun send() {
        // The IME's Send action still fires while the button is disabled for a send in flight
        if (!sendBtn.isEnabled) return
        val text = editText.text.toString()
        if (isDemoActive()) {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showDemoAction(if (text.isBlank()) "Enter" else "Type \"$text\"")
            dialog.dismiss()
            return
        }
        if (pcMode) {
            if (!pcSink().isConnected()) {
                error = getString(if (wifiPcMode) R.string.pc_not_connected_wifi else R.string.pc_not_connected_bt)
                showStatus()
                reconnectActivePc()
                return
            }
            if (!flushPcDialogEdit()) {
                showStatus()
                reconnectActivePc()
                return
            }
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            pcSink().sendKeyTap(HidProtocol.KEY_ENTER)
            dialog.dismiss()
            return
        }
        if (shieldMode) {
            val pending = if (text.length > syncedText.length && text.startsWith(syncedText)) {
                text.substring(syncedText.length)
            } else ""
            syncedText = text
            sendBtn.isEnabled = false
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            keyExecutor.execute {
                if (pending.isNotEmpty()) shieldClient.sendTextDelta(pending)
                val res = shieldClient.sendEnter()
                runOnUiThread {
                    sendBtn.isEnabled = true
                    when (res) {
                        is com.nic.lgpower.core.CommandResult.Success -> dialog.dismiss()
                        is com.nic.lgpower.core.CommandResult.Error -> if (dialog.isShowing) {
                            error = res.message
                            showStatus()
                        }
                        is com.nic.lgpower.core.CommandResult.NeedsPairing -> if (dialog.isShowing) {
                            error = "Accept pairing on your device, then try again"
                            showStatus()
                        }
                    }
                }
            }
            return
        }
        if (!lgMode) {
            if (text.isEmpty()) { dialog.dismiss(); return }
            val dev = com.nic.lgpower.core.TvStore.active(appPrefs) ?: return
            val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(dev) ?: return
            sendBtn.isEnabled = false
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            AppExecutors.io {
                val res = driver.sendText(this, appPrefs, dev, text)
                runOnUiThread {
                    sendBtn.isEnabled = true
                    when (res) {
                        CommandResult.Success -> dialog.dismiss()
                        is CommandResult.Error -> {
                            if (dialog.isShowing) {
                                error = res.message
                                showStatus()
                            }
                        }
                        CommandResult.NeedsPairing -> {
                            if (dialog.isShowing) {
                                error = getString(R.string.remote_auth_required)
                                showStatus()
                            }
                        }
                    }
                }
            }
            return
        }
        if (text.isEmpty()) { dialog.dismiss(); return }
        sendBtn.isEnabled = false
        window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val search = searchOnly
        AppExecutors.io {
            val result: WebOsClient.TypeResult = when {
                search -> {
                    when (val r = client.openInBrowser(text)) {
                        is WebOsClient.Result.Success -> WebOsClient.TypeResult.Typed
                        is WebOsClient.Result.NeedsPairing -> WebOsClient.TypeResult.NeedsPairing
                        is WebOsClient.Result.Error -> WebOsClient.TypeResult.Failed(
                            if (isPermissionError(r.message)) getString(R.string.remote_tv_link_blocked) else r.message)
                    }
                }
                else -> client.typeText(text)
            }
            if (result is WebOsClient.TypeResult.Refused) TypingSupport.markRefused(appPrefs)
            runOnUiThread {
                sendBtn.isEnabled = true
                if (result is WebOsClient.TypeResult.Typed) { dialog.dismiss(); return@runOnUiThread }
                if (result is WebOsClient.TypeResult.Refused) searchOnly = true
                if (!dialog.isShowing) {
                    if (result is WebOsClient.TypeResult.Failed && !isFinishing)
                        Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                error = when (result) {
                    is WebOsClient.TypeResult.NeedsPairing -> getString(R.string.err_tv_accept_pairing)
                    is WebOsClient.TypeResult.Failed -> result.message.ifEmpty { getString(R.string.remote_text_rejected) }
                    else -> null
                }
                showStatus()
            }
        }
    }

    sendBtn.setOnClickListener { send() }
    editText.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
            send(); true
        } else false
    }
    editText.onEmptyBackspace = {
        if (pcMode) {
            if (!isDemoActive()) {
                if (flushPcDialogEdit() && pcSink().isConnected()) {
                    pcSink().sendKeyTap(HidProtocol.KEY_BACKSPACE)
                } else {
                    error = getString(if (wifiPcMode) R.string.pc_not_connected_wifi else R.string.pc_not_connected_bt)
                    showStatus()
                }
            }
        } else if (shieldMode && !isDemoActive()) {
            keyExecutor.execute { shieldClient.sendBackspace(1) }
        }
    }
    editText.setOnKeyListener { _, keyCode, event ->
        if ((shieldMode || pcMode) && event.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> if (editText.text.isNullOrEmpty()) {
                    if (pcMode) {
                        if (!isDemoActive()) {
                            if (flushPcDialogEdit() && pcSink().isConnected()) {
                                pcSink().sendKeyTap(HidProtocol.KEY_BACKSPACE)
                            } else {
                                error = getString(if (wifiPcMode) R.string.pc_not_connected_wifi else R.string.pc_not_connected_bt)
                                showStatus()
                            }
                        }
                    } else if (!isDemoActive()) {
                        keyExecutor.execute { shieldClient.sendBackspace(1) }
                    }
                    return@setOnKeyListener true
                }
                KeyEvent.KEYCODE_ENTER -> {
                    send()
                    return@setOnKeyListener true
                }
            }
        }
        false
    }
    editText.doAfterTextChanged { editable ->
        if (error != null) { error = null; showStatus() }
        if (!shieldMode && !pcMode) return@doAfterTextChanged
        val current = editable?.toString() ?: ""
        if (pcMode) {
            val preview = com.nic.lgpower.devices.pc.PcKeyboardLogic.computeCursorEdit(
                previous = syncedText,
                current = current,
                previousCursor = pcDialogCursorPos,
                currentSelectionEnd = editText.selectionEnd,
            )
            if (preview.isNoOp) {
                cancelPcDialogPendingEdit()
                return@doAfterTextChanged
            }
            if (preview.shouldCoalesce || pcDialogPendingEdit != null) {
                cancelPcDialogPendingEdit()
                val task = Runnable {
                    pcDialogPendingEdit = null
                    if (!flushPcDialogEdit() && dialog.isShowing) showStatus()
                }
                pcDialogPendingEdit = task
                statusHandler.postDelayed(task, 220L)
            } else if (!flushPcDialogEdit()) {
                showStatus()
            }
            return@doAfterTextChanged
        }
        val prev = syncedText
        if (current == prev) return@doAfterTextChanged
        syncedText = current
        var prefix = 0
        val minLen = minOf(prev.length, current.length)
        while (prefix < minLen && prev[prefix] == current[prefix]) prefix++
        val deletes = prev.length - prefix
        val inserts = current.substring(prefix)
        keyExecutor.execute {
            if (deletes > 0) shieldClient.sendBackspace(deletes)
            if (inserts.isNotEmpty()) {
                val res = shieldClient.sendTextDelta(inserts)
                if (res is com.nic.lgpower.core.CommandResult.Error) {
                    runOnUiThread {
                        if (dialog.isShowing) {
                            error = res.message
                            showStatus()
                        }
                    }
                }
            }
        }
    }

    val stopFocusWatch: () -> Unit = when {
        !lgMode && !shieldMode -> { {} }
        shieldMode -> {
            shieldClient.onImeFocusChanged = { hasField ->
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    focus = if (hasField) KeyboardFocus.FIELD else KeyboardFocus.NO_FIELD
                    showStatus()
                }
            }
            { shieldClient.onImeFocusChanged = null }
        }
        else -> {
            client.watchKeyboardFocus { f ->
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    focus = f
                    showStatus()
                }
            }
        }
    }

    val priorSoftInputMode = window.attributes?.softInputMode ?: WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    stopKeyboardFocus = stopFocusWatch
    textInputDialog?.dismiss()
    textInputDialog = dialog
    dialog.setOnDismissListener {
        if (pcMode && pcDialogPendingEdit != null) {
            flushPcDialogEdit()
        }
        cancelPcDialogPendingEdit()
        if (textInputDialog === dialog) textInputDialog = null
        stopFocusWatch()
        stopKeyboardFocus = null
        window.setSoftInputMode(priorSoftInputMode)
        lastAppliedWindowModeKey = null
        applyWindowModeForCurrentDevice()
    }

    // Pad dialog content for nav-bar / IME edge-to-edge insets AND auto-dismiss when the soft
    // keyboard is hidden (e.g., gesture Back or keyboard down-arrow) so the textbox never lingers.
    var imeWasVisible = false
    val kbRoot = dialog.findViewById<View>(R.id.keyboard_root)
    val basePadL = kbRoot?.paddingLeft ?: 0
    val basePadT = kbRoot?.paddingTop ?: 0
    val basePadR = kbRoot?.paddingRight ?: 0
    val basePadB = kbRoot?.paddingBottom ?: 0
    dialog.window?.decorView?.let { decor ->
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(decor) { v, insets ->
            val nav = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            kbRoot?.setPadding(basePadL + nav.left, basePadT, basePadR + nav.right, basePadB + maxOf(nav.bottom, ime.bottom))
            val imeVisible = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
            if (imeVisible) {
                imeWasVisible = true
            } else if (imeWasVisible && dialog.isShowing) {
                dialog.dismiss()
            }
            androidx.core.view.ViewCompat.onApplyWindowInsets(v, insets)
        }
    }

    if (isFinishing || isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
    editText.requestFocus()
}

