package com.nic.lgpower.ui.main

import android.content.Context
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
import com.nic.lgpower.core.DeviceInputSource
import com.nic.lgpower.core.toCommandResult
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.TypingSupport
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.KeyboardFocus
import com.nic.lgpower.devices.webos.isPermissionError
import com.nic.lgpower.ui.setup.showShieldServicePairDialog
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.showPickerSheet

/** Picture, Sound, Input, Shield Mouse pairing, and TV Text Input dialogs for MainActivity. */

internal fun MainActivity.showPicturePicker() {
    // LG C4 SDR picture modes — the API doesn't expose a modes list
    val modes = listOf(
        "vivid"      to "Vivid",
        "standard"   to "Standard",
        "eco"        to "Eco",
        "cinema"     to "Cinema",
        "expert1"    to "Expert (Bright Room)",
        "expert2"    to "Expert (Dark Room)",
        "game"       to "Game Optimizer",
        "filmMaker"  to "Filmmaker Mode",
        "sports"     to "Sports",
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
    showPickerSheet("Picture Mode", modes.map { (id, label) -> Triple(id, label, id == current) }) { id ->
        if (isDemoActive()) {
            showDemoAction("Picture → $id")
        } else {
            sendCommand { client.setPictureMode(id).toCommandResult() }
        }
    }
}

internal fun MainActivity.showSoundPicker() {
    val modes = listOf(
        "standard"    to "Standard",
        "movie"       to "Movie",
        "music"       to "Music",
        "sports"      to "Sports",
        "game"        to "Game",
        "news"        to "News",
        "aiSoundPlus" to "AI Sound+",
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
    showPickerSheet("Sound Mode", modes.map { (id, label) -> Triple(id, label, id == current) }) { id ->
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

internal fun MainActivity.showInputPicker(inputs: List<DeviceInputSource>) {
    if (isFinishing || isDestroyed) return
    showPickerSheet("Input Source", inputs.map { Triple(it.id, it.label, false) }) { id ->
        sendCommand { client.switchInput(id).toCommandResult() }
    }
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
    var focus = when {
        !lgMode && !shieldMode -> KeyboardFocus.FIELD
        shieldMode -> if (shieldClient.hasActiveImeField()) KeyboardFocus.FIELD else KeyboardFocus.NO_FIELD
        else -> KeyboardFocus.UNKNOWN
    }
    var searchOnly = lgMode && TypingSupport.isRefused(appPrefs)
    if (pcMode && !pcSink().isConnected()) {
        error = if (wifiPcMode) "PC not connected over Wi-Fi" else "PC not connected over Bluetooth"
    }
    fun showStatus() {
        val e = error
        when {
            e != null -> { status.text = e; status.setTextColor(0xFFE05555.toInt()) }
            searchOnly -> {
                status.text = "Newer LG TVs (webOS 25 and 26) block typing from apps. Send searches the web on the TV instead."
                status.setTextColor(theme.secondaryText)
            }
            focus == KeyboardFocus.NO_FIELD -> {
                status.text = if (shieldMode) {
                    "Select a text field on your ${if (androidTvMode) "Android TV" else "Shield"} (keys still send directly)"
                } else {
                    "Select a text field on the TV first"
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
                error = if (wifiPcMode) "PC not connected over Wi-Fi" else "PC not connected over Bluetooth"
                showStatus()
                reconnectActivePc()
                return
            }
            val pending = if (text.length > syncedText.length && text.startsWith(syncedText)) {
                text.substring(syncedText.length)
            } else ""
            syncedText = text
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (pending.isNotEmpty()) pcSink().sendText(pending)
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
                    if (res is WebOsClient.Result.Success) {
                        dialog.dismiss()
                    } else if (res is WebOsClient.Result.Error && dialog.isShowing) {
                        error = res.message
                        showStatus()
                    }
                }
            }
            return
        }
        if (samsungMode) {
            if (text.isEmpty()) { dialog.dismiss(); return }
            sendBtn.isEnabled = false
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            AppExecutors.io {
                val res = samsungClient.sendText(text, finishInput = true)
                runOnUiThread {
                    sendBtn.isEnabled = true
                    when (res) {
                        SamsungTvClient.Result.Success -> dialog.dismiss()
                        is SamsungTvClient.Result.Error -> {
                            if (dialog.isShowing) {
                                error = res.message
                                showStatus()
                            }
                        }
                    }
                }
            }
            return
        }
        if (rokuMode) {
            if (text.isEmpty()) { dialog.dismiss(); return }
            sendBtn.isEnabled = false
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            AppExecutors.io {
                val res = rokuClient.sendText(text)
                if (res is CommandResult.Success) rokuClient.pressKey(RokuProto.KEY_ENTER)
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
                        CommandResult.NeedsPairing -> dialog.dismiss()
                    }
                }
            }
            return
        }
        if (fireTvMode || sonyMode || kodiMode) {
            if (text.isEmpty()) { dialog.dismiss(); return }
            sendBtn.isEnabled = false
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            AppExecutors.io {
                val res = when {
                    fireTvMode -> fireTvClient.sendText(text)
                    sonyMode -> sonyClient.sendText(text)
                    else -> kodiClient.sendText(text)
                }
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
                                error = "Device requires authentication — check settings"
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
                            if (isPermissionError(r.message)) "This TV won't open links from this app" else r.message)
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
                    is WebOsClient.TypeResult.NeedsPairing -> "Accept pairing on your TV, then try again"
                    is WebOsClient.TypeResult.Failed -> result.message.ifEmpty { "The device rejected the text" }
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
            pcSink().sendKeyTap(HidProtocol.KEY_BACKSPACE)
        } else if (shieldMode) {
            keyExecutor.execute { shieldClient.sendBackspace(1) }
        }
    }
    editText.setOnKeyListener { _, keyCode, event ->
        if ((shieldMode || pcMode) && event.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> if (editText.text.isNullOrEmpty()) {
                    if (pcMode) pcSink().sendKeyTap(HidProtocol.KEY_BACKSPACE)
                    else keyExecutor.execute { shieldClient.sendBackspace(1) }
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
        val prev = syncedText
        if (current == prev) return@doAfterTextChanged
        syncedText = current
        var prefix = 0
        val minLen = minOf(prev.length, current.length)
        while (prefix < minLen && prev[prefix] == current[prefix]) prefix++
        val deletes = prev.length - prefix
        val inserts = current.substring(prefix)
        if (pcMode) {
            if (!pcSink().isConnected()) {
                error = if (wifiPcMode) "PC not connected over Wi-Fi" else "PC not connected over Bluetooth"
                showStatus()
                return@doAfterTextChanged
            }
            repeat(deletes) { pcSink().sendKeyTap(HidProtocol.KEY_BACKSPACE) }
            if (inserts.isNotEmpty()) pcSink().sendText(inserts)
            return@doAfterTextChanged
        }
        keyExecutor.execute {
            if (deletes > 0) shieldClient.sendBackspace(deletes)
            if (inserts.isNotEmpty()) {
                val res = shieldClient.sendTextDelta(inserts)
                if (res is WebOsClient.Result.Error) {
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

    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    stopKeyboardFocus = stopFocusWatch
    textInputDialog?.dismiss()
    textInputDialog = dialog
    dialog.setOnDismissListener {
        if (textInputDialog === dialog) textInputDialog = null
        stopFocusWatch()
        stopKeyboardFocus = null
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED)
    }

    // Also dismiss the dialog whenever the soft keyboard is hidden (e.g., Android gesture Back
    // or the keyboard's down-arrow dismiss button) so the dimmed textbox never lingers alone.
    var imeWasVisible = false
    dialog.window?.decorView?.let { decor ->
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(decor) { v, insets ->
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
    dialog.show()
    editText.requestFocus()
}

