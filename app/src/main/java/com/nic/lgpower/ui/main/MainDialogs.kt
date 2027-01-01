package com.nic.lgpower.ui.main

import com.nic.lgpower.ui.main.pc.*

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
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.webos.LgPictureModes
import com.nic.lgpower.devices.webos.LgSoundOutputs
import com.nic.lgpower.devices.webos.TypingSupport
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.KeyboardFocus
import com.nic.lgpower.devices.webos.isPermissionError
import com.nic.lgpower.ui.views.PickerTab
import com.nic.lgpower.ui.views.showShieldServicePairDialog
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.PcKeyEditText
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showTabbedPickerSheet

/** Picture, Sound, Input, Shield Mouse pairing, and TV Text Input dialogs for MainActivity. */

private fun MainActivity.pictureRangePrefKey(foregroundAppId: String?): String {
    val tvId = com.nic.lgpower.core.TvStore.activeId(appPrefs).orEmpty()
    val fg = foregroundAppId?.trim().orEmpty()
    return if (fg.isNotEmpty()) "lg_pic_range_${tvId}_$fg" else "lg_pic_range_$tvId"
}

internal fun MainActivity.showPicturePicker() {
    val labels = LgPictureModes.Labels(
        vivid = getString(R.string.lg_pic_vivid),
        standard = getString(R.string.lg_pic_standard),
        eco = getString(R.string.lg_pic_eco),
        cinemaHome = getString(R.string.lg_pic_cinema_home),
        cinema = getString(R.string.lg_pic_cinema),
        expertBright = getString(R.string.lg_pic_expert1),
        expertDark = getString(R.string.lg_pic_expert2),
        game = getString(R.string.lg_pic_game),
        filmmaker = getString(R.string.lg_pic_filmmaker),
        sports = getString(R.string.lg_pic_sports),
    )
    val gen = switchGeneration
    if (isDemoActive()) {
        displayPicturePicker(
            labels = labels,
            initialRange = LgPictureModes.SignalRange.SDR,
            current = "cinema",
            foregroundAppId = null,
            gen = gen,
        )
        return
    }
    AppExecutors.io {
        val ctx = webOsClient.getPictureContext()
        val remembered = LgPictureModes.SignalRange.fromKey(
            appPrefs.getString(pictureRangePrefKey(ctx.foregroundAppId), null)
        )
        val initialRange = ctx.detectedRange ?: remembered ?: LgPictureModes.SignalRange.SDR
        runOnUiThread {
            if (!isFinishing && !isDestroyed &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                switchGeneration == gen
            ) {
                displayPicturePicker(
                    labels = labels,
                    initialRange = initialRange,
                    current = ctx.currentMode,
                    foregroundAppId = ctx.foregroundAppId,
                    gen = gen,
                )
            }
        }
    }
}

internal fun MainActivity.displayPicturePicker(
    labels: LgPictureModes.Labels,
    initialRange: LgPictureModes.SignalRange,
    current: String?,
    foregroundAppId: String?,
    gen: Int = switchGeneration,
) {
    if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
    val tabs = listOf(
        PickerTab(
            id = LgPictureModes.SignalRange.SDR.name,
            label = getString(R.string.lg_pic_range_sdr),
            items = LgPictureModes.modesForRange(LgPictureModes.SignalRange.SDR, current, labels)
                .map { (id, label) -> Triple(id, label, id == current) },
        ),
        PickerTab(
            id = LgPictureModes.SignalRange.HDR.name,
            label = getString(R.string.lg_pic_range_hdr),
            items = LgPictureModes.modesForRange(LgPictureModes.SignalRange.HDR, current, labels)
                .map { (id, label) -> Triple(id, label, id == current) },
        ),
        PickerTab(
            id = LgPictureModes.SignalRange.DOLBY_VISION.name,
            label = getString(R.string.lg_pic_range_dv),
            items = LgPictureModes.modesForRange(LgPictureModes.SignalRange.DOLBY_VISION, current, labels)
                .map { (id, label) -> Triple(id, label, id == current) },
        ),
    )
    showTabbedPickerSheet(
        title = getString(R.string.remote_picture_mode),
        tabs = tabs,
        initialTabId = initialRange.name,
    ) { tabId, id ->
        if (switchGeneration != gen || isFinishing || isDestroyed) return@showTabbedPickerSheet
        if (isDemoActive()) {
            showDemoAction("Picture → $id")
        } else {
            appPrefs.edit().putString(pictureRangePrefKey(foregroundAppId), tabId).apply()
            // Backlight changes per picture mode on LG TVs; wait for a fresh read before stepping brightness.
            brightnessAwaitingModeRead = true
            brightnessWriteQueue.dropPending()
            sendCommand {
                val res = webOsClient.setPictureMode(id)
                if (res is CommandResult.Success) {
                    runOnUiThread {
                        if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                            scheduleBrightnessRefresh(delayMs = 350L)
                            statusHandler.postDelayed({
                                if (switchGeneration == gen && lgMode && !isFinishing && !isDestroyed) {
                                    scheduleBrightnessRefresh(delayMs = 0L)
                                }
                            }, 1_100L)
                        }
                    }
                } else {
                    brightnessAwaitingModeRead = false
                }
                res
            }
        }
    }
}

internal const val SOUND_TAB_OUTPUT = "output"
internal const val SOUND_TAB_MODE = "mode"

private fun MainActivity.soundTabPrefKey(): String {
    val tvId = com.nic.lgpower.core.TvStore.activeId(appPrefs).orEmpty()
    return "lg_sound_tab_$tvId"
}

internal fun MainActivity.showSoundPicker(initialTab: String? = null) {
    val modes = listOf(
        "standard"    to getString(R.string.lg_pic_standard),
        "movie"       to getString(R.string.lg_sound_movie),
        "music"       to getString(R.string.lg_sound_music),
        "sports"      to getString(R.string.lg_pic_sports),
        "game"        to getString(R.string.lg_sound_game),
        "news"        to getString(R.string.lg_sound_news),
        "aiSoundPlus" to getString(R.string.lg_sound_ai_plus),
    )
    val outputLabels = LgSoundOutputs.Labels(
        tvSpeaker = getString(R.string.lg_sound_out_tv_speaker),
        hdmiArc = getString(R.string.lg_sound_out_hdmi_arc),
        optical = getString(R.string.lg_sound_out_optical),
        bluetooth = getString(R.string.lg_sound_out_bluetooth),
        headphones = getString(R.string.lg_sound_out_headphones),
        lineOut = getString(R.string.lg_sound_out_lineout),
        tvAndOptical = getString(R.string.lg_sound_out_tv_optical),
        tvAndHeadphones = getString(R.string.lg_sound_out_tv_headphones),
        tvAndBluetooth = getString(R.string.lg_sound_out_tv_bluetooth),
    )
    val gen = switchGeneration
    val resolvedTab = initialTab
        ?: appPrefs.getString(soundTabPrefKey(), SOUND_TAB_OUTPUT)
        ?: SOUND_TAB_OUTPUT
    if (isDemoActive()) {
        displaySoundPicker(
            modes = modes,
            outputLabels = outputLabels,
            currentMode = "movie",
            currentOutput = "external_arc",
            initialTab = resolvedTab,
            gen = gen,
        )
        return
    }
    AppExecutors.io {
        val ctx = webOsClient.getSoundContext()
        runOnUiThread {
            if (!isFinishing && !isDestroyed &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                switchGeneration == gen
            ) {
                displaySoundPicker(
                    modes = modes,
                    outputLabels = outputLabels,
                    currentMode = ctx.soundMode,
                    currentOutput = ctx.soundOutput,
                    initialTab = resolvedTab,
                    gen = gen,
                )
            }
        }
    }
}

internal fun MainActivity.displaySoundPicker(
    modes: List<Pair<String, String>>,
    outputLabels: LgSoundOutputs.Labels,
    currentMode: String?,
    currentOutput: String?,
    initialTab: String = SOUND_TAB_OUTPUT,
    gen: Int = switchGeneration,
) {
    if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
    val tabs = listOf(
        PickerTab(
            id = SOUND_TAB_OUTPUT,
            label = getString(R.string.lg_sound_tab_output),
            items = LgSoundOutputs.itemsFor(currentOutput, outputLabels),
        ),
        PickerTab(
            id = SOUND_TAB_MODE,
            label = getString(R.string.lg_sound_tab_mode),
            items = modes.map { (id, label) -> Triple(id, label, id == currentMode) },
        ),
    )
    showTabbedPickerSheet(
        title = getString(R.string.remote_sound_title),
        tabs = tabs,
        initialTabId = initialTab,
    ) { tabId, id ->
        if (switchGeneration != gen || isFinishing || isDestroyed) return@showTabbedPickerSheet
        if (isDemoActive()) {
            val prefix = if (tabId == SOUND_TAB_OUTPUT) "Audio Output" else "Sound Mode"
            showDemoAction("$prefix → $id")
        } else {
            appPrefs.edit().putString(soundTabPrefKey(), tabId).apply()
            if (tabId == SOUND_TAB_OUTPUT) {
                sendCommand {
                    val res = webOsClient.setSoundOutput(id)
                    if (res is CommandResult.Success) {
                        runOnUiThread {
                            if (switchGeneration == gen && lgMode && !isFinishing && !isDestroyed) {
                                scheduleVolumeRefresh()
                            }
                        }
                    }
                    res
                }
            } else {
                sendCommand { webOsClient.setSoundMode(id) }
            }
        }
    }
}

internal fun MainActivity.showSonySoundOutputPicker() {
    val active = com.nic.lgpower.core.TvStore.active(appPrefs) ?: return
    val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(active) ?: return
    val gen = switchGeneration
    if (isDemoActive()) {
        val demo = listOf(
            Triple("speaker", "TV Speakers", false),
            Triple("audioSystem", "Audio System (HDMI ARC)", true),
        )
        showPickerSheet(getString(R.string.lg_sound_output_title), demo) { id ->
            if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                showDemoAction("Audio Output → $id")
            }
        }
        return
    }
    AppExecutors.io {
        val options = driver.listAudioOutputs(this, appPrefs, active)
        runOnUiThread {
            if (!isFinishing && !isDestroyed &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                switchGeneration == gen
            ) {
                if (options.isEmpty()) {
                    Toast.makeText(this, R.string.tv_sound_options_unavailable, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                showPickerSheet(
                    getString(R.string.lg_sound_output_title),
                    options.map { Triple(it.id, it.label, it.isCurrent) },
                ) { value ->
                    if (switchGeneration != gen || isFinishing || isDestroyed) return@showPickerSheet
                    sendCommand {
                        val res = driver.setAudioOutput(this, appPrefs, active, value)
                        if (res is CommandResult.Success) {
                            runOnUiThread {
                                if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                                    scheduleVolumeRefresh()
                                }
                            }
                        }
                        res
                    }
                }
            }
        }
    }
}

internal fun MainActivity.showVizioPicturePicker() {
    val active = com.nic.lgpower.core.TvStore.active(appPrefs) ?: return
    val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(active) ?: return
    val gen = switchGeneration
    if (isDemoActive()) {
        val demo = listOf(
            Triple("Vivid", "Vivid", false),
            Triple("Standard", "Standard", false),
            Triple("Calibrated", "Calibrated", true),
            Triple("Calibrated Dark", "Calibrated Dark", false),
            Triple("Game", "Game", false),
        )
        showPickerSheet(getString(R.string.remote_picture_mode), demo) { mode ->
            if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                showDemoAction("Picture → $mode")
            }
        }
        return
    }
    AppExecutors.io {
        val options = driver.listPictureModes(this, appPrefs, active)
        runOnUiThread {
            if (!isFinishing && !isDestroyed &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                switchGeneration == gen
            ) {
                if (options.isEmpty()) {
                    Toast.makeText(this, R.string.tv_picture_modes_unavailable, Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                showPickerSheet(
                    getString(R.string.remote_picture_mode),
                    options.map { Triple(it.id, it.label, it.isCurrent) },
                ) { mode ->
                    if (switchGeneration != gen || isFinishing || isDestroyed) return@showPickerSheet
                    sendCommand { driver.setPictureMode(this, appPrefs, active, mode) }
                }
            }
        }
    }
}

internal fun MainActivity.showVizioSoundPicker(initialTab: String? = null) {
    val active = com.nic.lgpower.core.TvStore.active(appPrefs) ?: return
    val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(active) ?: return
    val gen = switchGeneration
    val resolvedTab = initialTab
        ?: appPrefs.getString(soundTabPrefKey(), SOUND_TAB_OUTPUT)
        ?: SOUND_TAB_OUTPUT
    if (isDemoActive()) {
        val tabs = listOf(
            PickerTab(
                id = SOUND_TAB_OUTPUT,
                label = getString(R.string.lg_sound_tab_output),
                items = listOf(
                    Triple("Auto", "Auto", true),
                    Triple("On", "On", false),
                    Triple("Off", "Off", false),
                ),
            ),
            PickerTab(
                id = SOUND_TAB_MODE,
                label = getString(R.string.lg_sound_tab_mode),
                items = listOf(
                    Triple("Standard", "Standard", true),
                    Triple("Movie", "Movie", false),
                    Triple("Music", "Music", false),
                ),
            ),
        )
        showTabbedPickerSheet(getString(R.string.remote_sound_title), tabs, resolvedTab) { tabId, id ->
            if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                val prefix = if (tabId == SOUND_TAB_OUTPUT) "Audio Output" else "Sound Mode"
                showDemoAction("$prefix → $id")
            }
        }
        return
    }
    AppExecutors.io {
        val speakerItems = driver.listAudioOutputs(this, appPrefs, active)
            .map { Triple(it.id, it.label, it.isCurrent) }
        val eqItems = driver.listSoundModes(this, appPrefs, active)
            .map { Triple(it.id, it.label, it.isCurrent) }
        runOnUiThread {
            if (!isFinishing && !isDestroyed &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                switchGeneration == gen
            ) {
                when {
                    speakerItems.isNotEmpty() && eqItems.isNotEmpty() -> {
                        val tabs = listOf(
                            PickerTab(SOUND_TAB_OUTPUT, getString(R.string.lg_sound_tab_output), speakerItems),
                            PickerTab(SOUND_TAB_MODE, getString(R.string.lg_sound_tab_mode), eqItems),
                        )
                        showTabbedPickerSheet(getString(R.string.remote_sound_title), tabs, resolvedTab) { tabId, id ->
                            if (switchGeneration != gen || isFinishing || isDestroyed) return@showTabbedPickerSheet
                            appPrefs.edit().putString(soundTabPrefKey(), tabId).apply()
                            if (tabId == SOUND_TAB_OUTPUT) {
                                sendCommand {
                                    val res = driver.setAudioOutput(this, appPrefs, active, id)
                                    if (res is CommandResult.Success) {
                                        runOnUiThread {
                                            if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                                                scheduleVolumeRefresh()
                                            }
                                        }
                                    }
                                    res
                                }
                            } else {
                                sendCommand { driver.setSoundMode(this, appPrefs, active, id) }
                            }
                        }
                    }
                    speakerItems.isNotEmpty() -> {
                        showPickerSheet(getString(R.string.lg_sound_output_title), speakerItems) { id ->
                            if (switchGeneration != gen || isFinishing || isDestroyed) return@showPickerSheet
                            sendCommand {
                                val res = driver.setAudioOutput(this, appPrefs, active, id)
                                if (res is CommandResult.Success) {
                                    runOnUiThread {
                                        if (switchGeneration == gen && !isFinishing && !isDestroyed) {
                                            scheduleVolumeRefresh()
                                        }
                                    }
                                }
                                res
                            }
                        }
                    }
                    eqItems.isNotEmpty() -> {
                        showPickerSheet(getString(R.string.remote_sound_mode), eqItems) { id ->
                            if (switchGeneration != gen || isFinishing || isDestroyed) return@showPickerSheet
                            sendCommand { driver.setSoundMode(this, appPrefs, active, id) }
                        }
                    }
                    else -> {
                        Toast.makeText(this, R.string.tv_sound_options_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }
            }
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
    if (shieldMode && !isDemoActive()) {
        shieldClient.resumeConnection(forceStart = true)
    }
    val dialog = android.app.Dialog(this)
    dialog.setContentView(R.layout.dialog_keyboard_input)
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        setGravity(android.view.Gravity.BOTTOM)
        val softInputResizeMode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or softInputResizeMode)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(0.88f)
        attributes = attributes.also { it.windowAnimations = android.R.style.Animation_InputMethod }
    }

    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density

    dialog.findViewById<LinearLayout>(R.id.keyboard_card).background = GradientDrawable().apply {
        setColor(theme.circleBtnBg)
        cornerRadius = 24 * d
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
    val sendAccent = ThemeManager.getActiveAccentColor(this) ?: theme.btnAccentBg
    val sendOval = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(sendAccent)
    }
    // Keep a concentric 36dp visual circle centered inside the 48dp touch target
    sendBtn.background = android.graphics.drawable.InsetDrawable(sendOval, (6 * d).toInt())
    sendBtn.imageTintList = ColorStateList.valueOf(com.nic.lgpower.ui.theme.ColorUtil.contrastText(sendAccent))

    val status = dialog.findViewById<TextView>(R.id.keyboard_status)
    status.background = GradientDrawable().apply {
        setColor(theme.circleBtnBg)
        cornerRadius = 16 * d
    }
    // The error stays up until the next send; the focus hint comes and goes with the TV.
    // Once the TV has refused typing, Send opens the text as a web search on the TV instead
    var error: String? = null
    var syncedText = ""
    var shieldWorkerSyncedText = ""
    var shieldUserEdited = false
    var shieldResetting = false
    val shieldPendingTarget = java.util.concurrent.atomic.AtomicReference<Pair<String, Int>?>(null)
    val shieldDrainActive = java.util.concurrent.atomic.AtomicBoolean(false)
    var pcDialogCursorPos = 0
    var pcDialogPendingEdit: Runnable? = null
    var shieldPendingEdit: Runnable? = null

    fun cancelPcDialogPendingEdit() {
        pcDialogPendingEdit?.let { statusHandler.removeCallbacks(it) }
        pcDialogPendingEdit = null
    }

    fun cancelShieldPendingEdit() {
        shieldPendingEdit?.let { statusHandler.removeCallbacks(it) }
        shieldPendingEdit = null
    }

    fun drainShieldTargetOnWorker() {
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
            val authoritative = shieldClient.hasAuthoritativeImeState()
            val edit = com.nic.lgpower.devices.androidtv.ShieldKeyboardLogic.computeEdit(
                shieldWorkerSyncedText,
                targetText,
            )
            if (edit.isNoOp && (!authoritative || shieldClient.currentImeText() == targetText)) continue
            shieldWorkerSyncedText = targetText
            val res = shieldClient.applyTextEdit(
                deletes = edit.deletes,
                inserts = edit.inserts,
                fullText = targetText,
                cursorPos = cursorPos,
            )
            if (res is com.nic.lgpower.core.CommandResult.Error) {
                runOnUiThread {
                    if (dialog.isShowing) {
                        error = res.message
                        status.text = res.message
                        status.setTextColor(0xFFE05555.toInt())
                        status.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    fun enqueueShieldSync(targetText: String, cursorPos: Int) {
        syncedText = targetText
        shieldPendingTarget.set(targetText to cursorPos)
        if (shieldDrainActive.compareAndSet(false, true)) {
            AppExecutors.forDevice("shield_ime") { drainShieldTargetOnWorker() }
        }
    }

    // Prefill with the TV's live focused IME text when opening Shield keyboard so mid-sentence
    // edits match what is already on screen, and record this IME session so closing the dialog
    // won't immediately re-auto-open for the same text field.
    if (shieldMode && !isDemoActive()) {
        if (shieldClient.hasActiveImeField()) {
            lastAutoOpenedShieldImeKey = shieldClient.currentImeSessionKey()
        }
        val initialIme = shieldClient.currentImeText()
        if (initialIme.isNotEmpty()) {
            syncedText = initialIme
            shieldWorkerSyncedText = initialIme
            editText.setText(initialIme)
            editText.setSelection(initialIme.length)
        }
    }

    var appleTvHadInitialText = false
    if (appleTvMode && !isDemoActive()) {
        val activeAtvId = com.nic.lgpower.core.TvStore.activeId(appPrefs)
        com.nic.lgpower.devices.appletv.AppleTvSessionManager.currentRtiSessionKey(activeAtvId)?.let {
            lastAutoOpenedAppleTvRtiKey = it
        }
        val initialAtvText = com.nic.lgpower.devices.appletv.AppleTvSessionManager.currentKeyboardText(activeAtvId)
        if (initialAtvText.isNotEmpty()) {
            appleTvHadInitialText = true
            editText.setText(initialAtvText)
            editText.setSelection(initialAtvText.length)
        }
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
        !lgMode && !shieldMode && !appleTvMode -> KeyboardFocus.FIELD
        shieldMode -> if (shieldClient.hasActiveImeField()) KeyboardFocus.FIELD else KeyboardFocus.NO_FIELD
        appleTvMode -> {
            val activeAtvId = com.nic.lgpower.core.TvStore.activeId(appPrefs)
            if (isDemoActive() || com.nic.lgpower.devices.appletv.AppleTvSessionManager.isKeyboardFocused(activeAtvId)) {
                KeyboardFocus.FIELD
            } else {
                KeyboardFocus.NO_FIELD
            }
        }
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
                status.text = when {
                    shieldMode -> getString(R.string.remote_select_field_shield_fmt, if (androidTvMode) "Android TV" else "Shield")
                    appleTvMode -> getString(R.string.remote_select_field_shield_fmt, "Apple TV")
                    else -> getString(R.string.remote_select_field_tv)
                }
                status.setTextColor(theme.secondaryText)
            }
            else -> { status.text = ""; status.visibility = View.GONE; return }
        }
        status.visibility = View.VISIBLE
    }
    if (error != null || searchOnly || ((shieldMode || appleTvMode) && focus == KeyboardFocus.NO_FIELD)) showStatus()
    // A firmware update lifts the refusal; the version is read now, so the sheet leaves search
    // mode on its own when the TV reports a new one
    if (lgMode) {
        AppExecutors.io {
            webOsClient.refreshSoftwareVersion()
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
            cancelShieldPendingEdit()
            val cursorPos = editText.selectionEnd.takeIf { it >= 0 } ?: text.length
            syncedText = text
            shieldPendingTarget.set(text to cursorPos)
            sendBtn.isEnabled = false
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            AppExecutors.forDevice("shield_ime") {
                if (shieldDrainActive.compareAndSet(false, true)) {
                    drainShieldTargetOnWorker()
                }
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
            if (text.isEmpty() && !(appleTvMode && appleTvHadInitialText)) { dialog.dismiss(); return }
            val dev = com.nic.lgpower.core.TvStore.active(appPrefs) ?: return
            val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(dev) ?: return
            sendBtn.isEnabled = false
            window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            AppExecutors.io {
                val res = if (appleTvMode && appleTvHadInitialText) {
                    com.nic.lgpower.devices.appletv.AppleTvDriver.replaceText(this, appPrefs, dev, text)
                } else {
                    driver.sendText(this, appPrefs, dev, text)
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
                    when (val r = webOsClient.openInBrowser(text)) {
                        is CommandResult.Success -> WebOsClient.TypeResult.Typed
                        is CommandResult.NeedsPairing -> WebOsClient.TypeResult.NeedsPairing
                        is CommandResult.Error -> WebOsClient.TypeResult.Failed(
                            if (isPermissionError(r.message)) getString(R.string.remote_tv_link_blocked) else r.message)
                    }
                }
                else -> webOsClient.typeText(text)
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
            AppExecutors.forDevice("shield_ime") { shieldClient.sendBackspace(1) }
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
                        AppExecutors.forDevice("shield_ime") { shieldClient.sendBackspace(1) }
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
        if (shieldResetting) return@doAfterTextChanged
        shieldUserEdited = true
        fun flushShieldDialogEdit() {
            cancelShieldPendingEdit()
            val now = editText.text?.toString().orEmpty()
            val cursorPos = editText.selectionEnd.takeIf { it >= 0 } ?: now.length
            val edit = com.nic.lgpower.devices.androidtv.ShieldKeyboardLogic.computeEdit(syncedText, now)
            if (edit.isNoOp && (!shieldClient.hasAuthoritativeImeState() || shieldClient.currentImeText() == now)) return
            enqueueShieldSync(now, cursorPos)
        }
        val preview = com.nic.lgpower.devices.androidtv.ShieldKeyboardLogic.computeEdit(syncedText, current)
        if (preview.isNoOp && (!shieldClient.hasAuthoritativeImeState() || shieldClient.currentImeText() == current)) {
            cancelShieldPendingEdit()
            return@doAfterTextChanged
        }
        // When Shield echoes authoritative IME state, every edit (including mid-sentence edits and
        // autocorrect) applies in a single ~35 ms atomic RemoteImeBatchEdit — flush immediately
        // with zero UI debounce. Only debounce non-echoing apps that fall back to KEYCODE_DEL loops.
        val needsDebounce = !shieldClient.hasAuthoritativeImeState() && (preview.shouldCoalesce || shieldPendingEdit != null)
        if (needsDebounce) {
            cancelShieldPendingEdit()
            val task = Runnable {
                shieldPendingEdit = null
                flushShieldDialogEdit()
            }
            shieldPendingEdit = task
            statusHandler.postDelayed(task, 140L)
        } else {
            flushShieldDialogEdit()
        }
    }

    val stopFocusWatch: () -> Unit = when {
        !lgMode && !shieldMode && !appleTvMode -> { {} }
        appleTvMode -> {
            val activeAtvId = com.nic.lgpower.core.TvStore.activeId(appPrefs)
            val onAtvFocus: (Boolean) -> Unit = { focused ->
                runOnUiThread {
                    if (!dialog.isShowing) return@runOnUiThread
                    focus = if (focused) KeyboardFocus.FIELD else KeyboardFocus.NO_FIELD
                    if (focused) {
                        error = null
                        com.nic.lgpower.devices.appletv.AppleTvSessionManager.currentRtiSessionKey(activeAtvId)?.let {
                            lastAutoOpenedAppleTvRtiKey = it
                        }
                        if (editText.text.isNullOrEmpty()) {
                            val live = com.nic.lgpower.devices.appletv.AppleTvSessionManager.currentKeyboardText(activeAtvId)
                            if (live.isNotEmpty()) {
                                appleTvHadInitialText = true
                                editText.setText(live)
                                editText.setSelection(live.length)
                            }
                        }
                    } else {
                        lastAutoOpenedAppleTvRtiKey = null
                    }
                    showStatus()
                }
            }
            com.nic.lgpower.devices.appletv.AppleTvSessionManager.addKeyboardFocusListener(onAtvFocus)
            val cleanup: () -> Unit = {
                com.nic.lgpower.devices.appletv.AppleTvSessionManager.removeKeyboardFocusListener(onAtvFocus)
            }
            cleanup
        }
        shieldMode -> {
            val onFocusChange: (Boolean) -> Unit = { hasField ->
                runOnUiThread {
                    val active = hasField || shieldClient.hasActiveImeField()
                    if (!active) lastAutoOpenedShieldImeKey = null
                    if (!dialog.isShowing) return@runOnUiThread
                    focus = if (active) KeyboardFocus.FIELD else KeyboardFocus.NO_FIELD
                    if (active) {
                        lastAutoOpenedShieldImeKey = shieldClient.currentImeSessionKey()
                        val live = shieldClient.currentImeText()
                        if (!shieldUserEdited && editText.text.isNullOrEmpty() && live.isNotEmpty()) {
                            shieldResetting = true
                            syncedText = live
                            shieldWorkerSyncedText = live
                            editText.setText(live)
                            editText.setSelection(live.length)
                            shieldResetting = false
                        }
                    }
                    showStatus()
                }
            }
            shieldClient.onImeFocusChanged = onFocusChange
            if (!androidTvMode) shieldMouseClient.addImeFocusListener(onFocusChange)
            val stopShieldFocus: () -> Unit = {
                if (shieldClient.onImeFocusChanged === onFocusChange) shieldClient.onImeFocusChanged = null
                if (!androidTvMode) shieldMouseClient.removeImeFocusListener(onFocusChange)
            }
            stopShieldFocus
        }
        else -> {
            webOsClient.watchKeyboardFocus { f ->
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
        if (shieldMode && shieldPendingEdit != null) {
            cancelShieldPendingEdit()
            val now = editText.text?.toString().orEmpty()
            val cursorPos = editText.selectionEnd.takeIf { it >= 0 } ?: now.length
            val edit = com.nic.lgpower.devices.androidtv.ShieldKeyboardLogic.computeEdit(syncedText, now)
            if (!edit.isNoOp) {
                enqueueShieldSync(now, cursorPos)
            }
        }
        cancelShieldPendingEdit()
        if (textInputDialog === dialog) textInputDialog = null
        stopFocusWatch()
        stopKeyboardFocus = null
        dialog.window?.let { win ->
            androidx.core.view.WindowCompat.getInsetsController(win, editText)
                .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        editText.windowToken?.let { imm?.hideSoftInputFromWindow(it, 0) }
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
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
                kbRoot?.setPadding(basePadL + nav.left, basePadT, basePadR + nav.right, basePadB + maxOf(nav.bottom, ime.bottom))
                val imeVisible = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
                if (imeVisible) {
                    imeWasVisible = true
                } else if (imeWasVisible && dialog.isShowing) {
                    dialog.dismiss()
                }
            } else {
                // On API 26-29, SOFT_INPUT_ADJUST_RESIZE moves the dialog window above the IME;
                // only pad for nav bars here so Type.ime() doesn't leave the card behind the keyboard.
                kbRoot?.setPadding(basePadL + nav.left, basePadT, basePadR + nav.right, basePadB + nav.bottom)
            }
            androidx.core.view.ViewCompat.onApplyWindowInsets(v, insets)
        }
    }

    if (isFinishing || isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
    editText.requestFocus()
    editText.post {
        if (!dialog.isShowing) return@post
        editText.requestFocus()
        dialog.window?.let { win ->
            androidx.core.view.WindowCompat.getInsetsController(win, editText)
                .show(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.showSoftInput(editText, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }
}

