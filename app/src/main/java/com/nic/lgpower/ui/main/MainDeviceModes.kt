package com.nic.lgpower.ui.main

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import android.view.animation.LinearInterpolator
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.appcompat.content.res.AppCompatResources
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.HoldTracker
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.KeyFailGate
import com.nic.lgpower.core.LowLatencyWifi
import com.nic.lgpower.core.ReleaseNotes
import com.nic.lgpower.core.RightPill
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldAdbClient
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.androidtv.ShieldMouseProto
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.androidtv.ShieldSwipePadGesture
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.PcTouchpadGesture
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeController
import com.nic.lgpower.devices.smarthome.SmartHomeUi
import com.nic.lgpower.devices.webos.TvDiscovery
import com.nic.lgpower.devices.webos.TvIpHeal
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.settings.SettingsActivity
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.settings.showReleaseNotesDialog
import com.nic.lgpower.ui.setup.SetupActivity
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.LockRevealView
import com.nic.lgpower.ui.views.ShieldTouchpadGesture
import com.nic.lgpower.ui.views.TouchpadGesture
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.TestLog
import com.nic.lgpower.devices.webos.LgIrCodes

internal fun MainActivity.setStatus(status: MainActivity.TvStatus) {
    tvConnected = (status == MainActivity.TvStatus.CONNECTED)
    if (status == MainActivity.TvStatus.CONNECTED && !(pcMode && !wifiPcMode)) {
        HomeNetworkDetector.recordHomeNetwork(this, appPrefs)
        NotificationMiniRemote.sync(this, appPrefs)
    }
    val dot = v<View>(R.id.status_dot)
    val color = when (status) {
        MainActivity.TvStatus.CHECKING     -> 0xFF888888.toInt()
        MainActivity.TvStatus.CONNECTED    -> 0xFF4CAF50.toInt()
        MainActivity.TvStatus.SEARCHING,
        MainActivity.TvStatus.PAIRING      -> 0xFFFF9800.toInt()
        MainActivity.TvStatus.DISCONNECTED -> 0xFFF44336.toInt()
    }
    dot.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }
}

internal fun MainActivity.startWatching() {
    stopWatching?.invoke()
    stopWatching = null
    if (smartHomeMode) {
        setStatus(MainActivity.TvStatus.CHECKING)
        smartHomeController?.refreshAll { online, total ->
            if (!isFinishing && smartHomeMode) {
                updateSmartHomeStatusDot(online, total)
            }
        }
        stopWatching = {}
        return
    }
    if (pcMode) {
        if (wifiPcMode) {
            val active = TvStore.active(appPrefs)
            val ip = active?.ip.orEmpty()
            val token = active?.clientKey.orEmpty()
            val name = active?.name ?: "PC"
            wifiPc.onStateChanged = { st ->
                runOnUiThread {
                    if (stopWatching != null) applyWifiPcState(st)
                }
            }
            wifiPc.onLedStateChanged = { mask ->
                runOnUiThread {
                    if (stopWatching != null) applyPcLedMask(mask)
                }
            }
            wifiPc.onLaunchResult = { ok, msg ->
                runOnUiThread {
                    if (!isFinishing) {
                        val text = if (ok) "Launching $msg…" else msg.ifBlank { "Could not launch app" }
                        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            stopWatching = {
                wifiPc.onStateChanged = null
                wifiPc.onLedStateChanged = null
                wifiPc.onLaunchResult = null
                wifiPc.releaseAll()
            }
            wifiPc.connect(ip, token, name)
            applyWifiPcState(wifiPc.state())
            applyPcLedMask(wifiPc.currentLedMask())
            return
        }
        val addr = TvStore.active(appPrefs)?.ip.orEmpty()
        btManualReconnectAttempt = false
        btReconnectFailedOnce = false
        btHid.setKeepActive(true)
        btHid.onStateChanged = { st ->
            runOnUiThread {
                if (stopWatching != null) applyBluetoothPcState(st)
            }
        }
        btHid.onLedStateChanged = { mask ->
            runOnUiThread {
                if (stopWatching != null) applyPcLedMask(mask)
            }
        }
        stopWatching = {
            btHid.setKeepActive(false)
            btHid.onStateChanged = null
            btHid.onLedStateChanged = null
            btHid.releaseAll()
        }
        applyBluetoothPcState(btHid.state())
        applyPcLedMask(btHid.currentLedMask())
        // Run Bluetooth adapter/bond/HID proxy checks off the UI thread so Binder IPCs never stall taps
        AppExecutors.io {
            if (!isFinishing && pcMode && !wifiPcMode && stopWatching != null) {
                btHid.start(addr)
            }
        }
        return
    }
    if (shieldMode) {
        val targetIp = shieldClient.deviceIp
        if (targetIp.isBlank()) {
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            return
        }
        val watchAlive = AtomicBoolean(true)
        var lastRemoteStatus: ShieldClient.Status = ShieldClient.Status.Connecting
        fun updateShieldStatusDot() {
            if (!watchAlive.get() || isFinishing || !shieldMode) return
            val companionConnected = !androidTvMode && shieldMouseClient.isReadyFor(targetIp)
            val dotStatus = when {
                lastRemoteStatus == ShieldClient.Status.Connected || companionConnected -> MainActivity.TvStatus.CONNECTED
                lastRemoteStatus == ShieldClient.Status.Connecting -> MainActivity.TvStatus.CHECKING
                else -> MainActivity.TvStatus.DISCONNECTED
            }
            setStatus(dotStatus)
        }

        if (!androidTvMode) {
            shieldMouseClient.onConnectionChanged = {
                runOnUiThread { updateShieldStatusDot() }
            }
            shieldMouseClient.connectIfPaired(targetIp)
        }
        shieldClient.onVolumeChanged = { info ->
            runOnUiThread {
                if (!watchAlive.get()) return@runOnUiThread
                val lvl = info.levelPercent
                if (lvl != null) setVolumeState(lvl, info.muted) else applyMuteUi(info.muted)
            }
        }
        val stopShield = shieldClient.watchConnection(keepSocketOnStop = true) { st ->
            runOnUiThread {
                lastRemoteStatus = st
                updateShieldStatusDot()
            }
        }
        stopWatching = {
            watchAlive.set(false)
            shieldClient.onVolumeChanged = null
            shieldMouseClient.onConnectionChanged = null
            stopShield()
        }
        updateShieldStatusDot()
        return
    }
    if (samsungMode) {
        startPeriodicDeviceProbe(intervalMs = 4000L) {
            val info = samsungClient.probeInfo(timeoutMs = 1500)
            if (info != null) {
                samsungClient.isFrameTv = info.frameTvSupport
                if (samsungClient.tvMac.isBlank() && info.wifiMac.isNotBlank()) {
                    appPrefs.edit().putString("tv_mac", info.wifiMac).apply()
                    TvStore.syncFromLive(appPrefs)
                }
            }
            info != null && info.powerState.equals("on", ignoreCase = true)
        }
        return
    }
    if (rokuMode) {
        startPeriodicDeviceProbe(intervalMs = 4000L) {
            val info = rokuClient.probeInfo()
            if (info != null && rokuClient.deviceMac.isBlank() && info.bestMac.isNotBlank()) {
                appPrefs.edit().putString("tv_mac", info.bestMac).apply()
                TvStore.syncFromLive(appPrefs)
            }
            info != null && info.isPoweredOn
        }
        return
    }
    if (client.tvIp.isBlank()) {
        setStatus(MainActivity.TvStatus.SEARCHING)
        autoDiscover()
        return
    }
    // Starts the pointer's TLS handshake alongside the command session's instead of after the
    // "TV is on" report; it registers once the command session has
    client.warmPointerSession()
    stopWatching = client.watchPower { p ->
        runOnUiThread { applyPresence(p) }
        TvIpHeal.onPresence(this, p, client.unreachableNeverOpened) {
            // The watcher is asleep on its retry pause with the old address; a new one connects at once
            runOnUiThread { if (stopWatching != null) startWatching() }
        }
    }
}

internal fun MainActivity.applyPresence(p: WebOsClient.Presence) {
    if (stopWatching == null || pcMode || shieldMode || samsungMode || rokuMode || smartHomeMode) return
    val wasOn = tvConnected
    when (p) {
        WebOsClient.Presence.Unknown      -> setStatus(MainActivity.TvStatus.CHECKING)
        WebOsClient.Presence.Unreachable  -> setStatus(MainActivity.TvStatus.DISCONNECTED)
        WebOsClient.Presence.NeedsPairing -> setStatus(MainActivity.TvStatus.PAIRING)
        is WebOsClient.Presence.Reported -> {
            setStatus(if (p.isOn) MainActivity.TvStatus.CONNECTED else MainActivity.TvStatus.DISCONNECTED)
            if (p.isOn) client.warmPointerSession()
            setScreenOffButton(p.isOn && p.screenOff)
        }
    }
    if (tvConnected && !wasOn) {
        statusHandler.removeCallbacks(levelsRefresh)
        statusHandler.post(levelsRefresh)
        // Refreshes the cached input list so the after-wake picker has it with the TV off
        AppExecutors.io { client.getExternalInputList() }
        // Retry any LG TV shortcut icons that were waiting for the TV to come online
        val activeId = TvStore.activeId(appPrefs) ?: "_default"
        if (!pendingShortcutIcons[activeId].isNullOrEmpty()) {
            val targetPx = (44 * resources.displayMetrics.density).toInt().coerceAtLeast(84)
            loadMissingShortcutIcons(
                deviceId = activeId,
                targetPx = targetPx,
                isCouch = false,
                isShield = false,
                isSamsung = false,
                isRoku = false,
                fallbackBg = ThemeManager.getActiveTheme(this).circleBtnBg,
            )
        }
    } else if (!tvConnected) {
        statusHandler.removeCallbacks(levelsRefresh)
    }
}

internal fun MainActivity.tvIsOn() =
    (client.awaitPresence(3_000) as? WebOsClient.Presence.Reported)?.isOn == true

// WoL, then retry the action until webOS answers: ~3 s from Quick Start standby,
// 15-20 s from a cold boot. A TV woken over the network can come up with its panel
// dark, so the screen is forced on afterwards.
internal fun MainActivity.wakeTv(gen: Int, action: () -> WebOsClient.Result) {
    client.sendWakeOnLan()
    TvIpHeal.onWake()
    val hintAfter = appPrefs.getInt("wake_hint_after_s", WAKE_HINT_FIRST_S)
    val inFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    repeat(maxOf(WAKE_RETRIES, hintAfter + 1)) { i ->
        if (wakeHomeGen != gen) return
        if (i == hintAfter) runOnUiThread { showWakeHint() }
        // Attempts that overlap all wait on the same connecting command session and are
        // released together when it registers, so each would send the action
        if (inFlight.compareAndSet(false, true)) AppExecutors.io {
            try {
                if (wakeHomeGen == gen && action() is WebOsClient.Result.Success) {
                    ++wakeHomeGen
                    client.turnOnScreen()
                    runOnUiThread { wakeHint?.dismiss() }
                }
            } finally {
                inFlight.set(false)
            }
        }
        Thread.sleep(1_000)
    }
}

// Every "the power button doesn't turn the TV on" report so far was one of two TV
// settings. The hint waits a little longer each time it has been shown, so a TV that
// is merely slow to boot doesn't keep triggering it.
internal fun MainActivity.showWakeHint() {
    if (isFinishing || wakeHint?.isShowing == true) return
    val shownAfter = appPrefs.getInt("wake_hint_after_s", WAKE_HINT_FIRST_S)
    appPrefs.edit().putInt("wake_hint_after_s", minOf(shownAfter + WAKE_HINT_STEP_S, WAKE_HINT_MAX_S)).apply()
    val hasIr = (getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager)?.hasIrEmitter() == true
    val body = "The TV hasn't answered yet. If it is still dark, check these two settings on the TV:" +
        "\n\n• Turn on via Wi-Fi (TV On With Mobile): Settings › General › Devices › External Devices. " +
        "On 2025 and newer sets it is Support › IP control settings › Wake on LAN." +
        "\n\n• Quick Start+ (Always Ready on 2022 and newer sets): Settings › General. " +
        "Without it the TV's network goes to sleep a few minutes after switching off, so waking only works right after." +
        (if (hasIr) "\n\nThis phone has an infrared blaster: hold Power to turn the TV on with that instead." else "")
    wakeHint = showWarningSheet(
        chipText = "NO ANSWER FROM TV",
        title = "Is the TV not turning on?",
        body = body,
        buttonText = "Got it",
        cancelClosesScreen = false,
        onAccept = { wakeHint = null },
        onCancel = { wakeHint = null }
    )
}

/** The title is the active device's name and opens the saved-device picker. */
internal fun MainActivity.setupTitlePicker() {
    val title = findViewById<TextView>(R.id.tv_main_title)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density
    title.text = TvStore.activeName(appPrefs)
    title.compoundDrawableTintList = ColorStateList.valueOf(theme.secondaryText)
    // Pressed state hugs the text as a rounded pill; the borderless ripple is a circle
    title.background = android.graphics.drawable.RippleDrawable(
        ColorStateList.valueOf(ColorUtil.withAlpha(theme.primaryText, 0x22)),
        null,
        GradientDrawable().apply { cornerRadius = 12 * d; setColor(android.graphics.Color.WHITE) })
    title.setOnClickListener {
        val tvs = TvStore.list(appPrefs)
        val activeId = TvStore.activeId(appPrefs)
        val items = tvs.map {
            val baseLabel = when {
                TvStore.isSmartHome(it) -> "${it.name} (Lights)"
                TvStore.isWifiPc(it) -> "${it.name} (Wi-Fi PC)"
                TvStore.isBtPc(it) -> "${it.name} (Bluetooth PC)"
                TvStore.isShield(it) -> "${it.name} (Shield)"
                TvStore.isAndroidTv(it) -> "${it.name} (Android TV)"
                TvStore.isSamsung(it) -> "${it.name} (Samsung)"
                TvStore.isRoku(it) -> "${it.name} (Roku)"
                else -> it.name
            }
            val label = if (it.hiddenFromPills) "$baseLabel · hidden" else baseLabel
            Triple(it.id, label, it.id == activeId)
        } + Triple("__add", "Add TV, Shield, PC, or Lights…", false)
        showPickerSheet("Devices", items, onLongPress = { id -> if (id != "__add") showTvActions(id) }) { id ->
            when {
                id == "__add" -> startActivity(android.content.Intent(this, SetupActivity::class.java)
                    .putExtra(SetupActivity.EXTRA_ADD_TV, true))
                id != activeId -> switchActiveDeviceInPlace(id)
            }
        }
    }
}

internal fun MainActivity.ensurePcCouchGestures() {
    if (pcCouchMode && pcCouchOverlayGesture == null) {
        pcCouchOverlayGesture = PcTouchpadGesture(pcSink(), resources.displayMetrics.density, onDragLockChanged = {})
        pcCouchPadGesture = PcTouchpadGesture(pcSink(), resources.displayMetrics.density, onDragLockChanged = {})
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
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        }
    )
    val inner = findViewById<View>(R.id.main_scroll_inner)
    val d = resources.displayMetrics.density
    val bottomPad = ((if (usePcTrackpadLayout) 10 else 48) * d).toInt()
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
internal fun MainActivity.switchActiveDeviceInPlace(newId: String?) {
    val gen = ++switchGeneration
    ++wakeHomeGen
    wakeHint?.dismiss()
    wakeHint = null
    val wasWifiPc = wifiPcMode
    val wasShield = shieldMode

    // 1. Cleanly reset transient UI state & stop prior watchers immediately (zero blocking I/O / IPC)
    TvIpHeal.end()
    stopWatching?.invoke()
    stopWatching = null
    if (pcMode && !pcCouchMode) {
        dismissPcSoftKeyboard()
    } else {
        pcKeyRepeatRunnable?.let { statusHandler.removeCallbacks(it) }
        pcKeyRepeatRunnable = null
    }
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
    shortcutPromptDialog?.dismiss()
    shortcutPromptDialog = null
    shieldCompanionPromptDialog?.dismiss()
    shieldCompanionPromptDialog = null
    exitTouchpadFn?.invoke()
    if (numpadOpen) setNumpadMode(false)
    if (colorRowOpen) {
        colorRowOpen = false
        slideRow().visibility = View.GONE
        findViewById<View>(R.id.normal_bottom_row).visibility = View.VISIBLE
    }

    // 2. Persist the device switch when triggered from a pill / picker (in-memory SharedPrefs edit)
    if (newId != null) {
        TvStore.switchTo(appPrefs, newId)
    }

    // 3. Recompute active device flags & reset ephemeral per-session state
    val activeDev = TvStore.active(appPrefs)
    lastActiveDeviceId = activeDev?.id
    samsungMode = TvStore.isSamsung(activeDev)
    rokuMode = TvStore.isRoku(activeDev)
    shieldMode = TvStore.isAndroidTvFamily(activeDev)
    androidTvMode = TvStore.isAndroidTv(activeDev)
    pcMode = TvStore.isPc(activeDev)
    wifiPcMode = TvStore.isWifiPc(activeDev)
    pcCouchMode = pcMode && PcExperimental.isCouchMode(appPrefs)
    smartHomeMode = TvStore.isSmartHome(activeDev)
    // Stop background keepalive pings/reconnects when switching away from Wi-Fi PC or Shield
    if (wasWifiPc && !wifiPcMode) wifiPc.disconnect()
    if (wasShield && !shieldMode) shieldMouseClient.disconnect()
    currentVolume = null
    currentBrightness = null
    currentMuted = false
    currentScreenOff = false
    lastPadDefaultMode = null
    pcShortcutsEditMode = false
    btManualReconnectAttempt = false
    btReconnectFailedOnce = false
    pcOneShotMods = 0
    pcLockedMods = 0
    pcLedMask = 0
    if (!pcMode) MainActivity.lastAutoHdmiPcId = null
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
    findViewById<TextView>(R.id.tv_main_title).text = activeDev?.name ?: "TV Power"
    refreshQuickSwitch()
    updateBackCallback()

    if (smartHomeMode) {
        setupSmartHomeMode()
        if (baseChanged) smartHomePanel?.render(forceRebuild = true)
        applyDeviceMode()
    } else if (pcMode) {
        applyDeviceMode()
        if (pcCouchMode) {
            applyPadMode()
            applyVolumeVisibility()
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
        when {
            shieldMode -> {
                applyMuteUi(appPrefs.getBoolean("shield_last_muted_${shieldClient.deviceIp}", false))
            }
            samsungMode -> {
                applyMuteUi(appPrefs.getBoolean("samsung_last_muted_${samsungClient.tvIp}", false))
            }
            rokuMode -> {
                applyMuteUi(appPrefs.getBoolean("roku_last_muted_${rokuClient.deviceIp}", false))
            }
            else -> {
                val cachedVolume = appPrefs.getInt("last_volume", -1)
                val cachedMuted = appPrefs.getBoolean("last_muted", false)
                if (cachedVolume >= 0) setVolumeState(cachedVolume, cachedMuted) else applyMuteUi(false)
                val cachedBrightness = appPrefs.getInt("last_brightness", -1)
                if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness)
            }
        }
        setStatus(MainActivity.TvStatus.CHECKING)
    }

    // 6. Frame-1 connection switch: runs immediately after the new UI frame commits so
    //    watchers, locks, and Bluetooth/network calls never delay UI rendering.
    findViewById<View>(R.id.main_root).post {
        if (switchGeneration != gen || isFinishing) return@post
        if (!smartHomeMode && !pcMode) {
            when {
                shieldMode -> shieldClient.resumeConnection()
                samsungMode || rokuMode -> Unit
                else -> {
                    client.resumeConnection()
                    TvIpHeal.begin()
                }
            }
        }
        startWatching()
        QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
    }
}

/**
 * Silently handles non-critical startup tasks (recents icon, silent update check) and
 * pre-warms PC Trackpad, Smart Lights cards, and saved app shortcut icons once the main
 * thread goes idle after startup—so cold start is faster and first taps have zero inflation.
 */
internal fun MainActivity.scheduleIdlePrewarm(checkUpdates: Boolean = false) {
    Looper.myQueue().addIdleHandler {
        if (isFinishing) return@addIdleHandler false
        // Deferred recents task icon (avoids allocating & drawing a 192x192 bitmap during onCreate)
        runCatching {
            val iconDrawable = AppCompatResources.getDrawable(this, R.drawable.ic_launcher_foreground)
            val iconBmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
            iconDrawable?.setBounds(0, 0, 192, 192)
            val iconCanvas = Canvas(iconBmp)
            iconCanvas.scale(1.5f, 1.5f, 96f, 96f)
            iconDrawable?.draw(iconCanvas)
            @Suppress("DEPRECATION")
            setTaskDescription(ActivityManager.TaskDescription(getString(R.string.app_name), iconBmp, Color.TRANSPARENT))
        }
        if (checkUpdates) {
            AppUpdater.checkSilentlyIfDue(this, appPrefs)
        }
        val all = TvStore.list(appPrefs)
        val hasPc = all.any { TvStore.isPc(it) }
        if (hasPc && vOrNull<View>(R.id.pc_remote_body) == null) {
            findViewById<android.view.ViewStub>(R.id.stub_pc_remote_body)?.inflate()?.let { pcBody ->
                pcBody.visibility = View.GONE
                hotViewCache.put(R.id.pc_remote_body, pcBody)
                applyPressAnimations(pcBody)
                if (!pcControlsInitialized) {
                    setupPcModeControls()
                    pcControlsInitialized = true
                }
                applyTheme()
            }
        }
        // Pre-build Smart Lights cards while idle (kept GONE, zero bulb polling until user taps Lights)
        if (smartHomePanel == null) {
            val firstLights = all.firstOrNull { TvStore.isSmartHome(it) }
            if (firstLights != null) {
                buildSmartHomePanelFor(firstLights.id)
            }
        }
        // Pre-decode saved app shortcut icons into IconRenderer's RAM cache on a worker thread
        AppExecutors.io {
            val activeId = TvStore.activeId(appPrefs)
            all.forEach { dev ->
                if (dev.id == activeId) return@forEach
                when {
                    TvStore.isWifiPc(dev) -> {
                        val raw = appPrefs.getString("app_shortcuts_${dev.id}", null) ?: return@forEach
                        runCatching {
                            val arr = org.json.JSONArray(raw)
                            for (i in 0 until arr.length()) {
                                val appId = arr.getJSONObject(i).optString("id")
                                if (appId.isNotBlank()) wifiPc.loadCachedAppIcon(appId)
                            }
                        }
                    }
                    TvStore.isLgTv(dev) || TvStore.isAndroidTvFamily(dev) || TvStore.isSamsung(dev) || TvStore.isRoku(dev) -> {
                        val raw = appPrefs.getString("app_shortcuts_${dev.id}", null) ?: return@forEach
                        runCatching {
                            val arr = org.json.JSONArray(raw)
                            for (i in 0 until arr.length()) {
                                val appId = arr.getJSONObject(i).optString("id")
                                if (appId.isNotBlank()) {
                                    client.loadCachedIcon(appId)?.let { bmp ->
                                        IconRenderer.toCircle(bmp, cacheKey = appId)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        false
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
    smartHomePanel = SmartHomeUi.Panel(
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
    val linkedTvId = PcExperimental.getLinkedTvId(appPrefs, activeId)
    val linkedTv = linkedTvId?.let { id -> TvStore.list(appPrefs).firstOrNull { it.id == id } }
    val items = ArrayList<Triple<String, String, Boolean>>()
    if (linkedTv != null) {
        val hdmi = PcExperimental.hdmiLabel(PcExperimental.getLinkedHdmiInput(appPrefs, activeId))
        items.add(Triple("switch_hdmi", "Switch ${linkedTv.name} to $hdmi", false))
    }
    items.add(Triple("more", "Display, Power & Shortcuts…", false))
    items.add(Triple("trackpad", "Switch to Trackpad & Keyboard layout", false))
    if (wifiPcMode) {
        items.add(Triple("wol", "Wake PC (Wake-on-LAN)", false))
        items.add(Triple("lock", "Lock Screen", false))
        items.add(Triple("sleep", "Sleep PC", false))
        items.add(Triple("screen_off", "Turn Monitor Off", false))
        items.add(Triple("reboot", "Restart PC", false))
        items.add(Triple("shutdown", "Shut Down PC", false))
    }
    showPickerSheet("PC Power & Mode", items) { action ->
        when (action) {
            "switch_hdmi" -> PcExperimental.switchLinkedTvIfConfigured(this, appPrefs, activeId) { _, _, msg ->
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
            }
            "more" -> showPcMoreCategoriesSheet()
            "trackpad" -> if (activeId != null) {
                PcExperimental.setCouchMode(appPrefs, activeId, false)
                switchActiveDeviceInPlace(null)
            }
            "wol" -> AppExecutors.io { client.sendWakeOnLan() }
            "lock" -> pcSink().sendSystemAction(WifiPcProto.SYS_LOCK)
            "sleep" -> pcSink().sendSystemAction(WifiPcProto.SYS_SLEEP)
            "screen_off" -> pcSink().sendSystemAction(WifiPcProto.SYS_MONITOR_OFF)
            "reboot" -> pcSink().sendSystemAction(WifiPcProto.SYS_REBOOT)
            "shutdown" -> pcSink().sendSystemAction(WifiPcProto.SYS_SHUTDOWN)
        }
    }
}

internal fun MainActivity.applyDeviceMode() {
    val showTvBody = !smartHomeMode && (!pcMode || pcCouchMode)
    v<View>(R.id.tv_remote_body).visibility = if (showTvBody) View.VISIBLE else View.GONE
    vOrNull<View>(R.id.pc_remote_body)?.visibility = if (pcMode && !pcCouchMode) View.VISIBLE else View.GONE
    v<View>(R.id.lights_remote_body).visibility = if (smartHomeMode) View.VISIBLE else View.GONE
    if ((pcMode && !pcCouchMode) || smartHomeMode) return

    val modeKey = when {
        pcCouchMode -> "pc_couch"
        shieldMode && androidTvMode -> "android_tv"
        shieldMode -> "shield"
        samsungMode -> "samsung"
        rokuMode -> "roku"
        else -> "webos"
    }
    if (lastAppliedTvBodyModeKey == modeKey) {
        applyBrightnessVisibility()
        return
    }
    lastAppliedTvBodyModeKey = modeKey

    val normalRow = v<LinearLayout>(R.id.normal_bottom_row)
    val mediaRow = v<View>(R.id.media_buttons_row)
    val btnInput = v<android.widget.ImageButton>(R.id.btn_input)
    val btnHome = v<android.widget.ImageButton>(R.id.btn_home)
    val btnBack = v<android.widget.ImageButton>(R.id.btn_back)
    val btnSettings = v<android.widget.ImageButton>(R.id.btn_settings)
    val btnMute = v<android.widget.ImageButton>(R.id.btn_mute)
    val btnKeyboard = v<android.widget.ImageButton>(R.id.btn_keyboard)
    // Use one consistent Android Material icon set across LG TV, NVIDIA Shield, Roku, and PC
    setImgRes(btnKeyboard, R.drawable.ic_android_keyboard)
    setImgRes(btnMute, R.drawable.ic_android_mute)
    setImgRes(btnBack, R.drawable.ic_android_back)
    setImgRes(btnSettings, if (pcCouchMode) R.drawable.ic_more_actions else R.drawable.ic_settings)
    btnHome.contentDescription = "Home"
    btnBack.contentDescription = if (pcCouchMode) "Backspace" else "Back"
    btnSettings.contentDescription = when {
        pcCouchMode -> "More PC Actions"
        rokuMode -> "Options (*)"
        else -> "Settings"
    }
    v<TextView>(R.id.tv_home_label).text = "Home"
    v<TextView>(R.id.tv_back_label).text = if (pcCouchMode) "Backspace" else "Back"
    v<TextView>(R.id.tv_settings_label).text = when {
        pcCouchMode -> "More"
        rokuMode -> "Options"
        else -> "Menu"
    }

    val btnPicture = v<android.widget.ImageButton>(R.id.btn_picture)
    val btnSound = v<android.widget.ImageButton>(R.id.btn_sound)
    val tvPictureLabel = v<TextView>(R.id.tv_picture_label)
    val tvSoundLabel = v<TextView>(R.id.tv_sound_label)

    if (pcCouchMode) {
        // Shield-style Couch Remote for PCs: top app/Steam shortcuts, Power + Touchpad + Keyboard,
        // D-pad/in-place multi-touch PC trackpad with Left/Right click, Volume pill, and Media row.
        v<View>(R.id.col_media).visibility = View.INVISIBLE
        v<View>(R.id.space_top_left).visibility = View.VISIBLE
        v<View>(R.id.brightness_col).visibility = View.INVISIBLE
        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_menu)
        btnInput.contentDescription = "PC Menu Key"
        v<TextView>(R.id.tv_input_label).text = "Menu"
        v<View>(R.id.pad_mouse_buttons).visibility =
            if (navPadMode == MainActivity.NavPadMode.TOUCHPAD) View.VISIBLE else View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Left"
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
            // Generic Android TV / Google TV has no pointer cursor, so the top button toggles D-pad <-> Swipe Pad
            v<View>(R.id.space_top_left).visibility = View.VISIBLE
            v<View>(R.id.touchpad_col).visibility = View.VISIBLE
            v<View>(R.id.dpad_btn_col).visibility = View.GONE
            (btnInput.parent as? View)?.visibility = View.VISIBLE
            setImgRes(btnInput, R.drawable.ic_input)
            btnInput.contentDescription = "Input Source"
            v<TextView>(R.id.tv_input_label).text = "Input"
            v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        } else {
            v<View>(R.id.space_top_left).visibility = View.VISIBLE
            v<View>(R.id.brightness_col).visibility = View.INVISIBLE
            (btnInput.parent as? View)?.visibility = View.INVISIBLE
            v<View>(R.id.pad_mouse_buttons).visibility =
                if (navPadMode == MainActivity.NavPadMode.TOUCHPAD) View.VISIBLE else View.GONE
            vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Left"
            vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.VISIBLE
        }

        normalRow.visibility = View.GONE
        v<View>(R.id.col_media_play).visibility = View.GONE
        v<View>(R.id.col_media_pause).visibility = View.GONE
        v<View>(R.id.col_media_play_pause).visibility = View.VISIBLE
        (mediaRow as? LinearLayout)?.weightSum = 3f
        mediaRow.visibility = View.VISIBLE
        colorRowOpen = false
    } else if (rokuMode) {
        // Roku TV / Streaming device: D-pad <-> Swipe Pad, Input picker, Replay, Find Remote, Media row
        v<View>(R.id.space_top_left).visibility = View.VISIBLE
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE
        v<View>(R.id.col_media).visibility = View.INVISIBLE

        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_input)
        btnInput.contentDescription = "Input Source"
        v<TextView>(R.id.tv_input_label).text = "Input"
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Click"
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        normalRow.visibility = View.GONE
        v<View>(R.id.col_media_play).visibility = View.GONE
        v<View>(R.id.col_media_pause).visibility = View.GONE
        v<View>(R.id.col_media_play_pause).visibility = View.VISIBLE
        (mediaRow as? LinearLayout)?.weightSum = 3f
        mediaRow.visibility = View.VISIBLE
        colorRowOpen = false
    } else if (samsungMode) {
        // Samsung Tizen has no pointer cursor, so the top button toggles D-pad <-> Swipe Pad
        v<View>(R.id.space_top_left).visibility = View.VISIBLE
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE
        v<View>(R.id.col_media).visibility = View.VISIBLE

        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_input)
        btnInput.contentDescription = "Source"
        v<TextView>(R.id.tv_input_label).text = "Source"
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Click"
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        // Hide LG-only Screen Off & More Actions; repurpose Picture -> Ambient/Art Mode, Sound -> TV Guide
        v<View>(R.id.col_screen_off).visibility = View.GONE
        v<View>(R.id.col_more_actions).visibility = View.GONE
        v<View>(R.id.col_picture).visibility = View.VISIBLE
        v<View>(R.id.col_sound).visibility = View.VISIBLE
        setImgRes(btnPicture, R.drawable.ic_picture)
        btnPicture.contentDescription = "Ambient Mode"
        tvPictureLabel.text = "Ambient"
        setImgRes(btnSound, R.drawable.ic_guide)
        btnSound.contentDescription = "TV Guide"
        tvSoundLabel.text = "Guide"

        normalRow.weightSum = 4f
        normalRow.visibility = View.VISIBLE
        v<View>(R.id.col_media_play).visibility = View.VISIBLE
        v<View>(R.id.col_media_pause).visibility = View.VISIBLE
        v<View>(R.id.col_media_play_pause).visibility = View.GONE
        (mediaRow as? LinearLayout)?.weightSum = 4f
        mediaRow.visibility = View.GONE
    } else {
        v<View>(R.id.space_top_left).visibility = View.VISIBLE
        v<View>(R.id.col_media).visibility = View.VISIBLE

        (btnInput.parent as? View)?.visibility = View.VISIBLE
        setImgRes(btnInput, R.drawable.ic_input)
        btnInput.contentDescription = "Input Source"
        v<TextView>(R.id.tv_input_label).text = "Input"
        v<View>(R.id.pad_mouse_buttons).visibility = View.GONE
        vOrNull<Button>(R.id.btn_touchpad_click)?.text = "Click"
        vOrNull<View>(R.id.btn_touchpad_right_click)?.visibility = View.GONE

        v<View>(R.id.col_screen_off).visibility = View.VISIBLE
        v<View>(R.id.col_picture).visibility = View.VISIBLE
        v<View>(R.id.col_sound).visibility = View.VISIBLE
        v<View>(R.id.col_more_actions).visibility = View.VISIBLE
        setImgRes(btnPicture, R.drawable.ic_picture)
        btnPicture.contentDescription = "Picture Mode"
        tvPictureLabel.text = "Picture"
        setImgRes(btnSound, R.drawable.ic_sound)
        btnSound.contentDescription = "Sound Mode"
        tvSoundLabel.text = "Sound"

        normalRow.weightSum = 6f
        normalRow.visibility = View.VISIBLE
        v<View>(R.id.col_media_play).visibility = View.VISIBLE
        v<View>(R.id.col_media_pause).visibility = View.VISIBLE
        v<View>(R.id.col_media_play_pause).visibility = View.GONE
        (mediaRow as? LinearLayout)?.weightSum = 4f
        mediaRow.visibility = View.GONE
    }
    applyBrightnessVisibility()
}

internal fun MainActivity.showTvActions(id: String) {
    val tv = TvStore.list(appPrefs).firstOrNull { it.id == id } ?: return
    val pillToggleLabel = if (tv.hiddenFromPills) "Show on pill bar" else "Hide from pill bar"
    val actions = listOf(
        Triple("toggle_pill", pillToggleLabel, false),
        Triple("rename", "Rename", false),
        Triple("remove", "Remove", false),
    )
    showPickerSheet(tv.name, actions) { action ->
        when (action) {
            "toggle_pill" -> {
                TvStore.setHiddenFromPills(appPrefs, id, !tv.hiddenFromPills)
                refreshQuickSwitch()
            }
            "rename" -> showRenameDialog(tv)
            "remove" -> showWarningSheet(
                chipText = if (TvStore.isSmartHome(tv)) "REMOVE LIGHTS" else "REMOVE DEVICE",
                title = "Remove ${tv.name}?",
                body = if (TvStore.isSmartHome(tv)) {
                    "This Lights profile and its saved smart lights and groups are removed from TV Power."
                } else {
                    "The pairing with this device is forgotten. You can add it again from the device picker."
                },
                buttonText = "Remove",
                cancelClosesScreen = false,
                onAccept = {
                    if (TvStore.isBtPc(tv)) {
                        btHid.stopAndUnregister(tv.ip)
                    } else if (TvStore.isWifiPc(tv) && wifiPc.isConnectedTo(tv.ip)) {
                        wifiPc.disconnect()
                    }
                    TvStore.remove(appPrefs, id)
                    if (TvStore.list(appPrefs).isEmpty() && client.tvIp.isBlank()) {
                        NotificationMiniRemote.sync(this, appPrefs)
                        WidgetRenderer.refreshAllAsync(this)
                        startActivity(android.content.Intent(this, SetupActivity::class.java)); finish()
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
    val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
        .setTitle("Rename device")
        .setView(wrap)
        .setPositiveButton("Save") { _, _ ->
            TvStore.rename(appPrefs, tv.id, field.text.toString())
            findViewById<TextView>(R.id.tv_main_title).text = TvStore.activeName(appPrefs)
            refreshQuickSwitch()
            QuickAccessPrefs.notifyActiveDeviceChanged(this, appPrefs)
        }
        .setNegativeButton("Cancel", null)
        .create()
    dialog.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 16 * d })
    dialog.show()
    dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(theme.primaryText)
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(theme.btnAccentBg)
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(theme.secondaryText)
    field.requestFocus()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
}

internal fun MainActivity.autoDiscover() {
    if (discovering) return
    discovering = true
    AppExecutors.io {
        val found = TvDiscovery.discover(this)
        runOnUiThread {
            discovering = false
            if (found.isNotEmpty()) {
                client.saveTvIp(found[0])
                startWatching()
            } else {
                setStatus(MainActivity.TvStatus.DISCONNECTED)
            }
        }
    }
}

/**
 * Runs a pooled periodic LAN power probe on [AppExecutors.io] scheduled via [statusHandler],
 * replacing per-device polling threads and 250ms busy-sleep loops with zero idle wakeups.
 */
private fun MainActivity.startPeriodicDeviceProbe(
    intervalMs: Long,
    probeIsOn: () -> Boolean,
) {
    setStatus(MainActivity.TvStatus.CHECKING)
    val alive = AtomicBoolean(true)
    lateinit var tick: Runnable
    tick = Runnable {
        if (!alive.get()) return@Runnable
        AppExecutors.io {
            if (!alive.get()) return@io
            val on = probeIsOn()
            runOnUiThread {
                if (alive.get() && stopWatching != null) {
                    setStatus(if (on) MainActivity.TvStatus.CONNECTED else MainActivity.TvStatus.DISCONNECTED)
                    statusHandler.postDelayed(tick, intervalMs)
                }
            }
        }
    }
    stopWatching = {
        alive.set(false)
        statusHandler.removeCallbacks(tick)
    }
    tick.run()
}
