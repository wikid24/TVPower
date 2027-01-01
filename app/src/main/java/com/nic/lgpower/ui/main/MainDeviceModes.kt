package com.nic.lgpower.ui.main

import com.nic.lgpower.ui.main.pc.*

import com.nic.lgpower.ui.main.media.*

import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.ConsumerIrManager
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.app.AlertDialog
import androidx.core.content.ContextCompat
import com.nic.lgpower.R
import com.nic.lgpower.TestLog
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.update.AppUpdater
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.pc.PcModePrefs
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.smarthome.SmartHomeController
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.WebOsDiscovery
import com.nic.lgpower.devices.webos.WebOsIpHeal
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.gestures.PcTouchpadGesture
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.smarthome.SmartHomePanel
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showExtraButtonsSheet
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer
import java.util.concurrent.atomic.AtomicBoolean

/** The title is the active device's name and opens the saved-device picker. */
internal fun MainActivity.setupTitlePicker() {
    val title = findViewById<TextView>(R.id.tv_main_title)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    title.text = if (TvStore.list(appPrefs).isEmpty()) {
        getString(R.string.main_no_device_title)
    } else {
        TvStore.activeName(appPrefs)
    }
    title.compoundDrawableTintList = ColorStateList.valueOf(theme.secondaryText)
    // Pressed state hugs the text as a rounded pill; the borderless ripple is a circle
    title.background = android.graphics.drawable.RippleDrawable(
        ColorStateList.valueOf(ColorUtil.withAlpha(theme.primaryText, 0x22)),
        null,
        GradientDrawable().apply { cornerRadius = 12 * d; setColor(android.graphics.Color.WHITE) })
    title.setOnClickListener {
        hideActiveSoftKeyboard()
        val tvs = TvStore.list(appPrefs)
        val activeId = TvStore.activeId(appPrefs)
        val baseItems = tvs.map {
            val baseLabel = when {
                TvStore.isSmartHome(it) -> getString(R.string.device_picker_lights_fmt, it.name)
                TvStore.isWifiPc(it) -> "${it.name} (Wi-Fi PC)"
                TvStore.isBtPc(it) -> "${it.name} (Bluetooth PC)"
                TvStore.isShield(it) -> "${it.name} (Shield)"
                TvStore.isAndroidTv(it) -> "${it.name} (Android TV)"
                TvStore.isSamsung(it) -> "${it.name} (Samsung)"
                TvStore.isRoku(it) -> "${it.name} (Roku)"
                TvStore.isFireTv(it) -> "${it.name} (Fire TV)"
                TvStore.isAppleTv(it) -> "${it.name} (Apple TV · Beta)"
                TvStore.isVizio(it) -> "${it.name} (Vizio)"
                TvStore.isSony(it) -> "${it.name} (Sony)"
                TvStore.isKodi(it) -> "${it.name} (Kodi)"
                TvStore.isPlex(it) -> "${it.name} (Plex)"
                TvStore.isJellyfin(it) -> "${it.name} (Jellyfin)"
                else -> it.name
            }
            val label = if (it.hiddenFromPills) {
                getString(R.string.device_picker_hidden_fmt, baseLabel)
            } else {
                baseLabel
            }
            Triple(it.id, label, it.id == activeId)
        }
        val extraActions = buildList {
            add(Triple("__add", getString(R.string.device_picker_add_device), false))
            if (tvs.isEmpty()) {
                add(Triple("__demo", getString(R.string.empty_state_try_demo), false))
            }
        }
        val items = baseItems + extraActions
        showPickerSheet(
            getString(R.string.device_picker_title),
            items,
            onLongPress = { id -> if (id != "__add" && id != "__demo") showTvActions(id) },
        ) { id ->
            when {
                id == "__add" -> startActivity(android.content.Intent(this, SetupActivity::class.java)
                    .putExtra(SetupActivity.EXTRA_ADD_TV, true))
                id == "__demo" -> {
                    com.nic.lgpower.core.DemoMode.setEnabled(appPrefs, true)
                    switchActiveDeviceInPlace(null)
                }
                id != activeId -> switchActiveDeviceInPlace(id)
            }
        }
    }
}

internal fun MainActivity.ensurePcCouchGestures() {
    if (pcCouchMode && pcCouchOverlayGesture == null) {
        pcCouchOverlayGesture = PcTouchpadGesture(
            hid = pcSink(),
            density = resources.displayMetrics.density,
            onDragLockChanged = { locked ->
                vOrNull<TextView>(R.id.touchpad_hint)?.text = if (locked) {
                    getString(R.string.quickpad_dragging_release)
                } else {
                    getString(if (isAirMouseActive) R.string.air_mouse_overlay_hint else R.string.remote_touchpad_drag_hint)
                }
            },
        )
        pcCouchPadGesture = PcTouchpadGesture(
            hid = pcSink(),
            density = resources.displayMetrics.density,
            onDragLockChanged = { locked ->
                val hintView = vOrNull<TextView>(R.id.tv_pad_air_hint)
                val iconView = vOrNull<View>(R.id.iv_pad_icon)
                if (locked) {
                    iconView?.visibility = View.GONE
                    hintView?.text = getString(R.string.quickpad_dragging_release)
                    hintView?.visibility = View.VISIBLE
                } else {
                    hintView?.text = getString(R.string.remote_air_mouse_pad_hint)
                    hintView?.visibility = if (isAirMouseActive) View.VISIBLE else View.GONE
                    iconView?.visibility = if (!isAirMouseActive) View.VISIBLE else View.GONE
                }
            },
        )
    }
}

internal fun MainActivity.applyWindowModeForCurrentDevice() {
    val usePcTrackpadLayout = pcMode && !pcCouchMode
    val windowBg = ThemeManager.getActiveTheme(this).windowBg
    val modeKey = usePcTrackpadLayout to windowBg
    if (lastAppliedWindowModeKey == modeKey) return
    lastAppliedWindowModeKey = modeKey
    SystemBars.applyTo(
        this,
        findViewById(R.id.main_root),
        windowBg,
        includeIme = usePcTrackpadLayout,
    )
    @Suppress("DEPRECATION")
    window.setSoftInputMode(
        if (usePcTrackpadLayout) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        }
    )
    val inner = findViewById<View>(R.id.main_scroll_inner)
    val d = resources.displayMetrics.density
    val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val bottomPad = ((when {
        isLandscape -> 6
        usePcTrackpadLayout -> 10
        else -> 48
    }) * d).toInt()
    inner.setPadding(inner.paddingLeft, inner.paddingTop, inner.paddingRight, bottomPad)
}

/**
 * Switches the active remote in-place without calling [recreate] — zero Activity teardown,
 * zero XML re-inflation, and zero window flash.
 */
/**
 * Switches the active remote in-place without calling [recreate]:
 * - Frame 0 (synchronous, <2 ms): swaps title, pill highlight, visible remote body, accent
 *   views, and zero-disk shortcuts so the new remote paints on the very next vsync frame.
 * - Frame 1 (posted right after Frame 0 commits): tears down the old watcher and starts
 *   watching/resuming the new device off the critical paint path.
 */
/**
 * Unconditionally dismisses any open Android IME soft keyboard and parks focus on `main_root`
 * so `pc_keyboard_input` (or any other EditText) never retains or recaptures focus across remote switches.
 */
internal fun MainActivity.hideActiveSoftKeyboard() {
    val pcInput = findViewById<EditText>(R.id.pc_keyboard_input)
    if (pcInput != null && ((pcMode && !pcCouchMode) || pcInputFocused || pcInput.hasFocus())) {
        dismissPcSoftKeyboard()
    } else {
        pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
        pcKeyRepeatRunnable = null
    }
    val mainRoot = findViewById<View>(R.id.main_root)
    val focused = currentFocus
    mainRoot?.requestFocus()
    if (focused != null && focused !== mainRoot && focused.hasFocus()) {
        focused.clearFocus()
    }
    val targetView = mainRoot ?: focused ?: window.decorView
    androidx.core.view.WindowCompat.getInsetsController(window, targetView)
        .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
    val token = focused?.windowToken ?: mainRoot?.windowToken ?: window.decorView.windowToken
    if (token != null) {
        imm?.hideSoftInputFromWindow(token, 0)
    }
}

internal fun MainActivity.switchActiveDeviceInPlace(newId: String?) {
    val gen = ++switchGeneration
    ++wakeHomeGen
    wakeHint?.dismiss()
    wakeHint = null
    val wasWifiPc = wifiPcMode

    // 1. Cleanly reset transient UI state & stop prior watchers immediately (zero blocking I/O / IPC)
    WebOsIpHeal.end()
    stopWatching?.invoke()
    stopWatching = null
    hideActiveSoftKeyboard()
    pcTouchpadGesture?.cancelActiveState()
    pcCouchOverlayGesture?.cancelActiveState()
    pcCouchPadGesture?.cancelActiveState()
    releaseAllActiveHolds()
    stopKeyboardFocus?.invoke()
    stopKeyboardFocus = null
    statusHandler.removeCallbacksAndMessages(null)
    lockHandler.removeCallbacksAndMessages(null)
    readoutHandler.removeCallbacksAndMessages(null)
    brightnessSendRunnable = null
    volumeSendRunnable = null
    volumeDragging = false
    mediaNpScrubbing = false
    mediaNpPollHoldoffUntilMs = 0L
    shieldCompanionPromptDialog?.dismiss()
    shieldCompanionPromptDialog = null
    val hadTextInputDialog = textInputDialog?.isShowing == true
    textInputDialog?.dismiss()
    textInputDialog = null
    if (hadTextInputDialog) hideActiveSoftKeyboard()
    wifiRepairDialog?.dismiss()
    wifiRepairDialog = null
    shieldMousePairDialog?.dismiss()
    shieldMousePairDialog = null
    activeExpandedPlayerDialog?.dismiss()
    activeExpandedPlayerDialog = null
    activeMediaTracksDialog?.dismiss()
    activeMediaTracksDialog = null
    activeMediaLibraryDialog?.dismiss()
    activeMediaLibraryDialog = null
    dismissPcSharingDialogs()
    smartHomePanel?.dismissFloatingDropDock()
    stopMediaNowPlayingTicker()
    stopShieldVoiceSearch(cancelOnTv = false)
    stopAirMouse()
    exitTouchpadFn?.invoke()
    numpadDialog?.dismiss()
    numpadDialog = null
    if (colorRowOpen) {
        colorRowOpen = false
        slideRow().visibility = View.GONE
        restoreRestingBottomRow()
    }

    // 2. Persist the device switch when triggered from a pill / picker (in-memory SharedPrefs edit)
    if (newId != null) {
        TvStore.switchTo(appPrefs, newId)
    }

    // 3. Recompute active device flags & reset ephemeral per-session state
    val activeDev = TvStore.active(appPrefs)
    lastActiveDeviceId = activeDev?.id
    refreshActiveMode(activeDev)
    if (airMouseControllerInitialized) {
        airMouseController.setSensitivity(
            com.nic.lgpower.ui.gestures.AirMouseEngine.getSensitivity(appPrefs, activeDev?.id)
        )
        airMouseController.setBaseGain(airMouseBaseGainForActiveDevice())
    }
    // Stop background keepalive pings/reconnects when switching away from Wi-Fi PC or onto a non-Shield remote
    com.nic.lgpower.core.DevDiagnostics.log(
        "Switch",
        "switchActiveDevice -> ${activeDev?.name ?: "none"} [${activeDev?.type ?: "-"}] shieldMode=$shieldMode",
    )
    refreshDevToolsButton()
    if (wasWifiPc && !wifiPcMode) wifiPc.disconnect()
    if (!shieldMode) {
        com.nic.lgpower.devices.androidtv.ShieldClient.disconnectShared()
        com.nic.lgpower.devices.androidtv.ShieldMouseClient.peekInstance()?.disconnect()
    }
    currentVolume = null
    currentBrightness = null
    currentMuted = false
    currentScreenOff = false
    lastPadDefaultMode = null
    pcShortcutsEditMode = false
    pcState.resetSession()
    TvHdmiLink.notifyDeviceActivity(activeDev?.id)
    refreshAutoSwitchHdmiFlag()

    val usePcTrackpadLayout = pcMode && !pcCouchMode
    var justInflatedPc = false
    if (usePcTrackpadLayout && findViewById<View>(R.id.pc_remote_body) == null) {
        findViewById<android.view.ViewStub>(R.id.stub_pc_remote_body)?.inflate()?.let { pcBody ->
            applyPressAnimations(pcBody)
        }
        justInflatedPc = true
    }
    if (usePcTrackpadLayout && !pcControlsInitialized) {
        setupPcModeControls()
        pcControlsInitialized = true
    }
    ensurePcCouchGestures()
    applyWindowModeForCurrentDevice()

    // 4. Fast-path theme update: skip completely if unchanged, update only the 4 accent views
    //    if only per-device accent changed, and run full applyTheme() only if base theme changed
    //    or PC views were newly inflated.
    val newBaseSig = ThemeManager.getActiveBaseThemeSignature(this)
    val newVisualSig = ThemeManager.getActiveVisualSignature(this)
    val baseChanged = newBaseSig != lastAppliedBaseThemeSig
    if (baseChanged || justInflatedPc) {
        lastAppliedBaseThemeSig = newBaseSig
        lastAppliedVisualSig = newVisualSig
        applyTheme()
    } else if (newVisualSig != lastAppliedVisualSig) {
        lastAppliedVisualSig = newVisualSig
        applyDeviceAccentViews(ThemeManager.getActiveTheme(this))
    }

    // 5. Frame-0 UI swap (title, in-place pill highlight, remote body, shortcuts)
    findViewById<TextView>(R.id.tv_main_title).text = activeDev?.name ?: getString(R.string.main_no_device_title)
    refreshQuickSwitch()
    updateBackCallback()

    if (!smartHomeMode) smartHomePanel?.dismissFloatingDropDock()
    if (noDeviceMode) {
        applyDeviceMode()
        setStatus(MainActivity.TvStatus.CHECKING)
    } else if (smartHomeMode) {
        setupSmartHomeMode()
        if (baseChanged) smartHomePanel?.render(forceRebuild = true)
        applyDeviceMode()
    } else if (pcMode) {
        applyDeviceMode()
        if (pcCouchMode) {
            applyPadMode()
            applyVolumeVisibility()
            vOrNull<TextView>(R.id.volume_label)?.text = ""
            vOrNull<View>(R.id.volume_bar)?.let { setPillBarLevel(it, 0) }
            applyMuteUi(com.nic.lgpower.core.AppPrefs.getMuted(appPrefs, activeDev))
            refreshShortcuts()
        } else {
            refreshPcShortcuts()
            refreshPcModifierUi()
            refreshPcFnDrawerUi()
        }
        if (wifiPcMode) {
            val targetIp = activeDev?.ip.orEmpty()
            val frame0State = if (wifiPc.isConnectedTo(targetIp)) wifiPc.state() else WifiPcClient.State.Connecting
            applyWifiPcState(frame0State)
        } else {
            applyBluetoothPcState(btHid.state())
        }
    } else {
        configureRightPill()
        applyDeviceMode()
        applyPadMode()
        applyVolumeVisibility()
        applyBrightnessVisibility()
        refreshShortcuts()
        setScreenOffButton(false)
        renderMediaNowPlaying(null)
        if (lgMode && !isVolumeRedirected()) {
            val cachedVolume = appPrefs.getInt("last_volume", -1)
            val cachedMuted = com.nic.lgpower.core.AppPrefs.getMuted(appPrefs, activeDev)
            if (cachedVolume >= 0) setVolumeState(cachedVolume, cachedMuted, persist = false) else applyMuteUi(cachedMuted)
            val cachedBrightness = appPrefs.getInt("last_brightness", -1)
            if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness, persist = false)
        } else {
            vOrNull<TextView>(R.id.volume_label)?.text = ""
            vOrNull<View>(R.id.volume_bar)?.let { setPillBarLevel(it, 0) }
            applyMuteUi(com.nic.lgpower.core.AppPrefs.getMuted(appPrefs, activeDev))
            if (lgMode) {
                val cachedBrightness = appPrefs.getInt("last_brightness", -1)
                if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness, persist = false)
            }
            if (isVolumeRedirected()) refreshRedirectedVolumeState()
        }
        setStatus(MainActivity.TvStatus.CHECKING)
    }
    refreshAirMouseUi()
    // Ensure newly revealed/inflated PC EditText never auto-grabs focus during remote switch.
    findViewById<View>(R.id.main_root)?.requestFocus()

    // 6. Frame-1 connection switch: runs immediately after the new UI frame commits so
    //    watchers, locks, and Bluetooth/network calls never delay UI rendering.
    findViewById<View>(R.id.main_root).post {
        if (switchGeneration != gen || isFinishing) return@post
        if (!smartHomeMode && !pcMode) {
            when {
                shieldMode -> shieldClient.resumeConnection()
                lgMode -> {
                    webOsClient.resumeConnection()
                    WebOsIpHeal.begin()
                }
                else -> Unit
            }
        }
        startWatching()
        QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
    }
}

internal fun MainActivity.setupSmartHomeMode() {
    if (!smartHomeMode) return
    val profileId = TvStore.activeId(appPrefs) ?: return
    buildSmartHomePanelFor(profileId)
}

internal fun MainActivity.buildSmartHomePanelFor(profileId: String) {
    // Reuse the already-built Lights panel when switching back to the same Lights profile
    // so returning to Lights is a single visibility flip with zero card inflation.
    if (smartHomeProfileId == profileId && smartHomeController != null && smartHomePanel != null) {
        return
    }
    smartHomePanel?.dismissFloatingDropDock()
    smartHomeController?.close(closeSockets = false)
    val container = v<LinearLayout>(R.id.lights_remote_body)
    val ctrl = SmartHomeController(
        context = this,
        prefs = appPrefs,
        profileId = profileId,
        onStateChanged = {
            if (!isFinishing && smartHomeMode) {
                smartHomePanel?.render()
                val devs = smartHomeController?.devices().orEmpty()
                val online = devs.count { smartHomeController?.stateOf(it.id)?.online == true }
                updateSmartHomeStatusDot(online, devs.size)
            }
        },
    )
    smartHomeProfileId = profileId
    smartHomeController = ctrl
    smartHomePanel = SmartHomePanel(
        activity = this,
        root = container,
        prefs = appPrefs,
        profileId = profileId,
        controller = ctrl,
        onStatusChange = { online, total -> updateSmartHomeStatusDot(online, total) },
    )
    smartHomePanel?.render(forceRebuild = true)
}

internal fun MainActivity.updateSmartHomeStatusDot(onlineCount: Int, totalCount: Int) {
    when {
        totalCount == 0 -> setStatus(MainActivity.TvStatus.DISCONNECTED)
        onlineCount > 0 -> setStatus(MainActivity.TvStatus.CONNECTED)
        else -> setStatus(MainActivity.TvStatus.DISCONNECTED)
    }
}

internal fun MainActivity.showPcCouchPowerSheet() {
    val activeId = TvStore.activeId(appPrefs)
    val linkedTvId = TvHdmiLink.getLinkedTvId(appPrefs, activeId)
    val linkedTv = linkedTvId?.let { id -> TvStore.list(appPrefs).firstOrNull { it.id == id } }
    val items = ArrayList<Triple<String, String, Boolean>>()
    if (linkedTv != null) {
        val hdmi = TvHdmiLink.hdmiLabel(TvHdmiLink.getLinkedHdmiInput(appPrefs, activeId))
        items.add(Triple("switch_hdmi", getString(R.string.pc_switch_hdmi_fmt, linkedTv.name, hdmi), false))
    }
    items.add(Triple("more", getString(R.string.pc_more_actions_item), false))
    items.add(Triple("trackpad", getString(R.string.pc_switch_to_trackpad), false))
    if (wifiPcMode) {
        items.add(Triple("wol", getString(R.string.pc_action_wol), false))
        items.add(Triple("lock", getString(R.string.pc_action_lock), false))
        items.add(Triple("sleep", getString(R.string.pc_action_sleep), false))
        items.add(Triple("screen_off", getString(R.string.pc_action_monitor_off), false))
        items.add(Triple("reboot", getString(R.string.pc_action_reboot), false))
        items.add(Triple("shutdown", getString(R.string.pc_action_shutdown), false))
    }
    showPickerSheet(getString(R.string.pc_power_mode_title), items) { action ->
        when (action) {
            "switch_hdmi" -> TvHdmiLink.switchLinkedTvIfConfigured(this, appPrefs, activeId) { _, _, msg ->
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
            }
            "more" -> showPcMoreCategoriesSheet()
            "trackpad" -> if (activeId != null) {
                PcModePrefs.setCouchMode(appPrefs, activeId, false)
                switchActiveDeviceInPlace(null)
            }
            "wol" -> {
                val active = TvStore.active(appPrefs)
                AppExecutors.io {
                    com.nic.lgpower.core.network.WakeOnLan.send(this, active?.ip.orEmpty(), active?.mac.orEmpty())
                }
            }
            "lock" -> pcSink().sendSystemAction(WifiPcProto.SYS_LOCK)
            "sleep" -> pcSink().sendSystemAction(WifiPcProto.SYS_SLEEP)
            "screen_off" -> pcSink().sendSystemAction(WifiPcProto.SYS_MONITOR_OFF)
            "reboot" -> showWarningSheet(
                chipText = getString(R.string.pc_action_reboot),
                title = getString(R.string.pc_action_reboot),
                body = getString(R.string.pc_confirm_reboot),
                buttonText = getString(R.string.pc_action_reboot),
                cancelClosesScreen = false,
                onAccept = { pcSink().sendSystemAction(WifiPcProto.SYS_REBOOT) },
            )
            "shutdown" -> showWarningSheet(
                chipText = getString(R.string.pc_action_shutdown),
                title = getString(R.string.pc_action_shutdown),
                body = getString(R.string.pc_confirm_shutdown),
                buttonText = getString(R.string.pc_action_shutdown),
                cancelClosesScreen = false,
                onAccept = { pcSink().sendSystemAction(WifiPcProto.SYS_SHUTDOWN) },
            )
        }
    }
}

internal fun MainActivity.applyDeviceMode() {
    val emptyBody = v<LinearLayout>(R.id.empty_device_body)
    if (noDeviceMode) {
        v<View>(R.id.tv_remote_body).visibility = View.GONE
        vOrNull<View>(R.id.pc_remote_body)?.visibility = View.GONE
        v<View>(R.id.lights_remote_body).visibility = View.GONE
        vOrNull<View>(R.id.lights_remote_scroll)?.visibility = View.GONE
        emptyBody.visibility = View.VISIBLE
        renderEmptyDeviceBody(ThemeManager.getActiveTheme(this))
        return
    }
    emptyBody.visibility = View.GONE
    val showTvBody = !smartHomeMode && (!pcMode || pcCouchMode)
    v<View>(R.id.tv_remote_body).visibility = if (showTvBody) View.VISIBLE else View.GONE
    vOrNull<View>(R.id.pc_remote_body)?.visibility = if (pcMode && !pcCouchMode) View.VISIBLE else View.GONE
    v<View>(R.id.lights_remote_body).visibility = if (smartHomeMode) View.VISIBLE else View.GONE
    vOrNull<View>(R.id.lights_remote_scroll)?.visibility = if (smartHomeMode) View.VISIBLE else View.GONE
    if ((pcMode && !pcCouchMode) || smartHomeMode) return

    val modeKey = when {
        pcCouchMode -> "pc_couch"
        shieldMode && androidTvMode -> "android_tv"
        shieldMode -> "shield"
        samsungMode -> "samsung"
        rokuMode -> "roku"
        fireTvMode -> "fire_tv"
        vizioMode -> "vizio"
        sonyMode -> "sony"
        kodiMode -> "kodi"
        plexMode -> "plex"
        jellyfinMode -> "jellyfin"
        else -> "webos"
    }
    if (lastAppliedTvBodyModeKey == modeKey) {
        syncPortraitShortcutsForMediaNowPlaying()
        renderRemoteExtrasBar()
        applyBrightnessVisibility()
        return
    }
    lastAppliedTvBodyModeKey = modeKey
    syncPortraitShortcutsForMediaNowPlaying()

    val caps = activeMode.caps
    val normalRow = v<LinearLayout>(R.id.normal_bottom_row)
    val mediaRow = v<View>(R.id.media_buttons_row)
    val btnPower = v<android.widget.ImageButton>(R.id.btn_power)
    val btnInput = v<android.widget.ImageButton>(R.id.btn_input)
    val btnHome = v<android.widget.ImageButton>(R.id.btn_home)
    val btnBack = v<android.widget.ImageButton>(R.id.btn_back)
    val btnSettings = v<android.widget.ImageButton>(R.id.btn_settings)
    val btnMute = v<android.widget.ImageButton>(R.id.btn_mute)
    val btnKeyboard = v<android.widget.ImageButton>(R.id.btn_keyboard)
    // Strict capability-driven top row visibility (hide Power on Kodi, hide Keyboard on Vizio)
    val showPower = pcCouchMode || caps.supportsPower
    val showKeyboard = pcCouchMode || caps.supportsKeyboard
    (btnPower.parent as? View)?.visibility = if (showPower) View.VISIBLE else View.GONE
    v<View>(R.id.space_top_left).visibility = if (showPower) View.VISIBLE else View.GONE
    (btnKeyboard.parent as? View)?.visibility = if (showKeyboard) View.VISIBLE else View.GONE
    v<View>(R.id.space_top_right).visibility = if (showKeyboard) View.VISIBLE else View.GONE

    // Use one consistent Android Material icon set across all remotes
    setImgRes(btnKeyboard, R.drawable.ic_android_keyboard)
    setImgRes(btnMute, R.drawable.ic_android_mute)
    setImgRes(btnBack, R.drawable.ic_android_back)
    setImgRes(
        btnSettings,
        if (pcCouchMode) R.drawable.ic_more_actions else RemoteExtraButton.menuIconFor(activeMode.caps.type),
    )
    btnHome.contentDescription = getString(R.string.remote_home)
    btnBack.contentDescription = getString(if (pcCouchMode) R.string.pc_key_backspace_desc else R.string.remote_back)
    btnSettings.contentDescription = when {
        pcCouchMode -> getString(R.string.remote_more_pc_actions)
        rokuMode -> getString(R.string.remote_options_star)
        sonyMode -> getString(R.string.common_options)
        kodiMode || plexMode || jellyfinMode -> getString(R.string.remote_context_menu)
        else -> getString(R.string.remote_menu)
    }
    v<TextView>(R.id.tv_home_label).text = getString(R.string.remote_home)
    v<TextView>(R.id.tv_back_label).text = getString(if (pcCouchMode) R.string.pc_key_backspace_desc else R.string.remote_back)
    v<TextView>(R.id.tv_settings_label).text = when {
        pcCouchMode -> getString(R.string.common_more)
        rokuMode || sonyMode -> getString(R.string.common_options)
        else -> getString(R.string.remote_menu)
    }

    if (pcCouchMode) {
        // Couch Remote for PCs: top app/Steam shortcuts, Power + Touchpad + Keyboard,
        // D-pad/in-place multi-touch PC trackpad with Left/Right click, Volume pill, and Media row.
        v<View>(R.id.col_media).visibility = View.INVISIBLE
        v<View>(R.id.brightness_col).visibility = View.INVISIBLE
        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_menu)
        btnInput.contentDescription = getString(R.string.remote_pc_menu_key)
        v<TextView>(R.id.tv_input_label).text = getString(R.string.remote_menu)
        v<View>(R.id.pad_mouse_buttons).visibility =
            if (navPadMode == MainActivity.NavPadMode.TOUCHPAD) View.VISIBLE else View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = getString(R.string.remote_left)
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.VISIBLE

        normalRow.visibility = View.GONE
        v<View>(R.id.col_media_play).visibility = View.GONE
        v<View>(R.id.col_media_pause).visibility = View.GONE
        v<View>(R.id.col_media_play_pause).visibility = View.VISIBLE
        (mediaRow as? LinearLayout)?.weightSum = 3f
        mediaRow.visibility = View.VISIBLE
        colorRowOpen = false
    } else if (shieldMode) {
        v<View>(R.id.col_media).visibility = View.INVISIBLE
        if (androidTvMode) {
            v<View>(R.id.touchpad_col).visibility = View.VISIBLE
            v<View>(R.id.dpad_btn_col).visibility = View.GONE
            (btnInput.parent as? View)?.visibility = View.VISIBLE
            setImgRes(btnInput, R.drawable.ic_input)
            btnInput.contentDescription = getString(R.string.remote_input_source)
            v<TextView>(R.id.tv_input_label).text = getString(R.string.remote_input)
            v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        } else {
            v<View>(R.id.brightness_col).visibility = View.INVISIBLE
            (btnInput.parent as? View)?.visibility = View.VISIBLE
            setImgRes(btnInput, R.drawable.ic_mic)
            btnInput.contentDescription = getString(R.string.remote_voice_search)
            v<TextView>(R.id.tv_input_label).text = getString(R.string.remote_voice)
            v<View>(R.id.pad_mouse_buttons).visibility =
                if (navPadMode == MainActivity.NavPadMode.TOUCHPAD) View.VISIBLE else View.GONE
            vOrNull<Button>(R.id.btn_touchpad_click)?.text = getString(R.string.remote_left)
            vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.VISIBLE
        }

        mediaRow.visibility = View.GONE
        colorRowOpen = false
    } else if (rokuMode) {
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE
        v<View>(R.id.col_media).visibility = View.INVISIBLE

        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_input)
        btnInput.contentDescription = getString(R.string.remote_input_source)
        v<TextView>(R.id.tv_input_label).text = getString(R.string.remote_input)
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = getString(R.string.remote_touchpad_click)
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        mediaRow.visibility = View.GONE
        colorRowOpen = false
    } else if (fireTvMode || appleTvMode || kodiMode || plexMode || jellyfinMode) {
        // Streaming box / media center: unified single bottom row (Rew / Play-Pause / FF + device extras)
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE
        val hasLibraryBrowser = kodiMode || plexMode || jellyfinMode
        v<View>(R.id.col_media).visibility = if (hasLibraryBrowser) View.VISIBLE else View.INVISIBLE
        if (hasLibraryBrowser) {
            val btnMedia = v<android.widget.ImageButton>(R.id.btn_media)
            setImgRes(btnMedia, R.drawable.ic_library)
            btnMedia.contentDescription = getString(R.string.remote_browse_library)
            vOrNull<TextView>(R.id.tv_media_label)?.text = getString(R.string.remote_library)
        }
        if (jellyfinMode) {
            (btnInput.parent as? View)?.visibility = View.VISIBLE
            setImgRes(btnInput, R.drawable.ic_input)
            btnInput.contentDescription = getString(R.string.remote_switch_jellyfin_player)
            v<TextView>(R.id.tv_input_label).text = getString(R.string.remote_player)
        } else {
            (btnInput.parent as? View)?.visibility = View.INVISIBLE
        }
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = getString(R.string.remote_touchpad_click)
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        mediaRow.visibility = View.GONE
        colorRowOpen = false
    } else if (vizioMode || sonyMode) {
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE
        v<View>(R.id.col_media).visibility = View.VISIBLE
        v<android.widget.ImageButton>(R.id.btn_media).let {
            setImgRes(it, R.drawable.ic_media)
            it.contentDescription = getString(R.string.remote_media_keys)
        }
        vOrNull<TextView>(R.id.tv_media_label)?.text = getString(R.string.remote_media)

        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_input)
        btnInput.contentDescription = getString(R.string.remote_input_source)
        v<TextView>(R.id.tv_input_label).text = getString(R.string.remote_input)
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = getString(R.string.remote_touchpad_click)
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        v<View>(R.id.col_media_play).visibility = View.VISIBLE
        v<View>(R.id.col_media_pause).visibility = View.VISIBLE
        v<View>(R.id.col_media_play_pause).visibility = View.GONE
        (mediaRow as? LinearLayout)?.weightSum = 4f
        mediaRow.visibility = View.GONE
        colorRowOpen = false
    } else if (samsungMode) {
        // Samsung Tizen has no pointer cursor, so the top button toggles D-pad <-> Swipe Pad
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE
        v<View>(R.id.col_media).visibility = View.VISIBLE
        v<android.widget.ImageButton>(R.id.btn_media).let {
            setImgRes(it, R.drawable.ic_media)
            it.contentDescription = getString(R.string.remote_media_keys)
        }
        vOrNull<TextView>(R.id.tv_media_label)?.text = getString(R.string.remote_media)

        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_input)
        btnInput.contentDescription = getString(R.string.common_source)
        v<TextView>(R.id.tv_input_label).text = getString(R.string.common_source)
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = getString(R.string.remote_touchpad_click)
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        v<View>(R.id.col_media_play).visibility = View.VISIBLE
        v<View>(R.id.col_media_pause).visibility = View.VISIBLE
        v<View>(R.id.col_media_play_pause).visibility = View.GONE
        (mediaRow as? LinearLayout)?.weightSum = 4f
        mediaRow.visibility = View.GONE
    } else {
        v<View>(R.id.col_media).visibility = View.VISIBLE
        v<android.widget.ImageButton>(R.id.btn_media).let {
            setImgRes(it, R.drawable.ic_media)
            it.contentDescription = getString(R.string.remote_media_keys)
        }
        vOrNull<TextView>(R.id.tv_media_label)?.text = getString(R.string.remote_media)

        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_input)
        btnInput.contentDescription = getString(R.string.remote_input_source)
        v<TextView>(R.id.tv_input_label).text = getString(R.string.remote_input)
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = getString(R.string.remote_touchpad_click)
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        v<View>(R.id.col_media_play).visibility = View.VISIBLE
        v<View>(R.id.col_media_pause).visibility = View.VISIBLE
        v<View>(R.id.col_media_play_pause).visibility = View.GONE
        (mediaRow as? LinearLayout)?.weightSum = 4f
        mediaRow.visibility = View.GONE
    }
    renderRemoteExtrasBar(force = true)
    applyBrightnessVisibility()
}

internal fun MainActivity.showTvActions(id: String) {
    val tv = TvStore.list(appPrefs).firstOrNull { it.id == id } ?: return
    val pillToggleLabel = getString(
        if (tv.hiddenFromPills) R.string.device_show_on_pill_bar else R.string.device_hide_from_pill_bar,
    )
    val actions = buildList {
        if (TvStore.isWifiPc(tv)) {
            add(Triple("repair_wifi_pc", getString(R.string.detail_repair_device), false))
        }
        add(Triple("toggle_pill", pillToggleLabel, false))
        add(Triple("rename", getString(R.string.common_rename), false))
        add(Triple("remove", getString(R.string.common_remove), false))
    }
    showPickerSheet(tv.name, actions) { action ->
        when (action) {
            "repair_wifi_pc" -> promptWifiPcRepair(tv.ip, tv.name, tv.id)
            "toggle_pill" -> {
                TvStore.setHiddenFromPills(appPrefs, id, !tv.hiddenFromPills)
                refreshQuickSwitch()
            }
            "rename" -> showRenameDialog(tv)
            "remove" -> showWarningSheet(
                chipText = getString(if (TvStore.isSmartHome(tv)) R.string.device_remove_lights_chip else R.string.device_remove_chip),
                title = getString(R.string.dialog_remove_device_title_fmt, tv.name),
                body = getString(if (TvStore.isSmartHome(tv)) R.string.device_remove_lights_body else R.string.device_remove_body),
                buttonText = getString(R.string.common_remove),
                cancelClosesScreen = false,
                onAccept = {
                    if (TvStore.isBtPc(tv)) {
                        btHid.stopAndUnregister(tv.ip)
                    } else if (TvStore.isWifiPc(tv) && wifiPc.isConnectedTo(tv.ip)) {
                        wifiPc.disconnect()
                    }
                    TvStore.remove(appPrefs, id)
                    if (TvStore.list(appPrefs).isEmpty() && webOsClient.tvIp.isBlank()) {
                        NotificationMiniRemote.sync(this, appPrefs)
                        WidgetRenderer.refreshAllAsync(this)
                        appPrefs.edit().putBoolean(MainActivity.PREF_SKIPPED_SETUP, true).apply()
                        switchActiveDeviceInPlace(null)
                    } else switchActiveDeviceInPlace(null)
                }
            )
        }
    }
}

internal fun MainActivity.showRenameDialog(tv: TvStore.Tv) {
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    val field = EditText(this).apply {
        setText(tv.name); selectAll()
        setSingleLine()
        setTextColor(theme.primaryText)
        background = GradientDrawable().apply {
            setColor(theme.windowBg); cornerRadius = 10 * d
            setStroke((1f * d).toInt(), theme.btnGhostBorder)
        }
        setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
    }
    val wrap = android.widget.FrameLayout(this).apply {
        setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
        addView(field)
    }
    val dialog = AlertDialog.Builder(this)
        .setTitle(R.string.dialog_rename_device_title)
        .setView(wrap)
        .setPositiveButton(R.string.common_save) { _, _ ->
            TvStore.rename(appPrefs, tv.id, field.text.toString())
            findViewById<TextView>(R.id.tv_main_title).text = TvStore.activeName(appPrefs)
            refreshQuickSwitch()
            QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
        }
        .setNegativeButton(R.string.common_cancel, null)
        .create()
    if (isFinishing || isDestroyed) return
    com.nic.lgpower.ui.views.UiKit.bindDestroyAutoDismiss(dialog)
    dialog.show()
    com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
    field.requestFocus()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
}

/**
 * Renders the zero-device exploration card when the user skips first-run setup (or removes their
 * last device) so they can browse Settings, test themes, or launch Demo Mode without pairing first.
 */
internal fun MainActivity.renderEmptyDeviceBody(theme: com.nic.lgpower.ui.theme.ThemeConfig) {
    val container = vOrNull<LinearLayout>(R.id.empty_device_body) ?: return
    container.removeAllViews()
    val d = resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val accent = theme.btnAccentBg
    val accentText = theme.btnAccentText

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = android.view.Gravity.CENTER_HORIZONTAL
        setPadding(dp(24), dp(28), dp(24), dp(24))
        background = com.nic.lgpower.ui.views.UiKit.roundedBg(
            fillColor = theme.surfaceBg,
            radiusPx = 22f * d,
            strokeWidthPx = dp(1),
            strokeColor = ColorUtil.withAlpha(theme.btnGhostBorder, 0x99),
        )
        val maxW = minOf(resources.displayMetrics.widthPixels - dp(32), dp(380))
        layoutParams = LinearLayout.LayoutParams(maxW, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }
    }

    val iconBadge = android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_launcher_foreground)
        scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtil.withAlpha(accent, 0x22))
        }
        layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
            bottomMargin = dp(16)
        }
    }
    card.addView(iconBadge)

    card.addView(TextView(this).apply {
        text = getString(R.string.empty_state_title)
        textSize = 20f
        setTypeface(null, android.graphics.Typeface.BOLD)
        setTextColor(theme.primaryText)
        gravity = android.view.Gravity.CENTER
    })

    card.addView(TextView(this).apply {
        text = getString(R.string.empty_state_subtitle)
        textSize = 14f
        setTextColor(theme.secondaryText)
        gravity = android.view.Gravity.CENTER
        setLineSpacing(dp(2).toFloat(), 1f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(8)
            bottomMargin = dp(22)
        }
    })

    fun makeActionButton(label: String, primary: Boolean, topMarginDp: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14.5f
            setTypeface(null, if (primary) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            setTextColor(if (primary) accentText else theme.primaryText)
            background = com.nic.lgpower.ui.views.UiKit.roundedBg(
                fillColor = if (primary) accent else 0,
                radiusPx = 12f * d,
                strokeWidthPx = if (primary) 0 else dp(1),
                strokeColor = theme.btnGhostBorder,
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46),
            ).apply {
                if (topMarginDp > 0) topMargin = dp(topMarginDp)
            }
            setOnClickListener { onClick() }
        }

    card.addView(makeActionButton(getString(R.string.empty_state_add_device), primary = true, topMarginDp = 0) {
        startActivity(
            android.content.Intent(this, SetupActivity::class.java)
                .putExtra(SetupActivity.EXTRA_ADD_TV, true)
        )
    })

    card.addView(makeActionButton(getString(R.string.empty_state_try_demo), primary = false, topMarginDp = 10) {
        com.nic.lgpower.core.DemoMode.setEnabled(appPrefs, true)
        switchActiveDeviceInPlace(null)
    })

    card.addView(makeActionButton(getString(R.string.empty_state_open_settings), primary = false, topMarginDp = 10) {
        startActivity(android.content.Intent(this, com.nic.lgpower.ui.settings.SettingsActivity::class.java))
    })

    container.addView(card)
}

