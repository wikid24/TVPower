package com.nic.lgpower.ui.main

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
import androidx.appcompat.content.res.AppCompatResources
import com.nic.lgpower.R
import com.nic.lgpower.TestLog
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.core.RemoteExtraButton
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.TvHdmiLink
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
import com.nic.lgpower.ui.smarthome.SmartHomeUi
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.IconRenderer
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showExtraButtonsSheet
import com.nic.lgpower.ui.views.showPickerSheet
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.widgets.WidgetRenderer
import java.util.concurrent.atomic.AtomicBoolean

internal fun MainActivity.setStatus(status: MainActivity.TvStatus) {
    tvConnected = (status == MainActivity.TvStatus.CONNECTED)
    if (status == MainActivity.TvStatus.CONNECTED && !(pcMode && !wifiPcMode)) {
        HomeNetworkDetector.recordHomeNetwork(this, appPrefs)
        NotificationMiniRemote.sync(this, appPrefs)
    }
    val activeId = TvStore.activeId(appPrefs).orEmpty()
    if (activeId.isNotBlank() &&
        (status == MainActivity.TvStatus.CONNECTED || status == MainActivity.TvStatus.DISCONNECTED)
    ) {
        com.nic.lgpower.ui.widgets.WidgetConnectionStatus.recordResult(
            this,
            activeId,
            connected = (status == MainActivity.TvStatus.CONNECTED),
        )
    }
    val dot = v<View>(R.id.status_dot)
    val color = when (status) {
        MainActivity.TvStatus.CHECKING     -> 0xFF888888.toInt()
        MainActivity.TvStatus.CONNECTED    -> 0xFF4CAF50.toInt()
        MainActivity.TvStatus.SEARCHING,
        MainActivity.TvStatus.PAIRING      -> 0xFFFF9800.toInt()
        MainActivity.TvStatus.DISCONNECTED -> 0xFFF44336.toInt()
    }
    dot.contentDescription = when (status) {
        MainActivity.TvStatus.CHECKING     -> getString(R.string.status_checking)
        MainActivity.TvStatus.CONNECTED    -> getString(R.string.status_connected)
        MainActivity.TvStatus.SEARCHING    -> getString(R.string.status_searching)
        MainActivity.TvStatus.PAIRING      -> getString(R.string.status_pairing_retry)
        MainActivity.TvStatus.DISCONNECTED -> getString(R.string.pc_status_disconnected)
    }
    dot.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }
}

internal fun MainActivity.startWatching() {
    stopWatching?.invoke()
    stopWatching = null
    val gen = switchGeneration
    val activeDemo = TvStore.active(appPrefs)
    if (com.nic.lgpower.core.DemoMode.isDemoDevice(activeDemo)) {
        setStatus(MainActivity.TvStatus.CONNECTED)
        if (activeDemo?.capabilities?.supportsExactVolumeSlider == true) {
            setVolumeState(42, false)
        }
        if (lgMode) setBrightnessBar(65)
        stopWatching = {}
        return
    }
    if (smartHomeMode) {
        setStatus(MainActivity.TvStatus.CHECKING)
        smartHomeController?.refreshAll { online, total ->
            if (!isFinishing && !isDestroyed && switchGeneration == gen && smartHomeMode) {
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
            val wifiListener: (WifiPcClient.State) -> Unit = { st ->
                runOnUiThread {
                    if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                        applyWifiPcState(st)
                    }
                }
            }
            wifiPc.addStateListener(wifiListener)
            wifiPc.onLedStateChanged = { mask ->
                runOnUiThread {
                    if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                        applyPcLedMask(mask)
                    }
                }
            }
            wifiPc.onLaunchResult = { ok, msg ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        val text = if (ok) "Launching $msg…" else msg.ifBlank { "Could not launch app" }
                        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            stopWatching = {
                wifiPc.removeStateListener(wifiListener)
                wifiPc.onLedStateChanged = null
                wifiPc.onLaunchResult = null
                wifiPc.releaseAll()
            }
            wifiPc.connect(ip, token, name)
            applyWifiPcState(wifiPc.state())
            applyPcLedMask(wifiPc.currentLedMask())
            return
        }
        val addr = TvStore.active(appPrefs)?.bluetoothAddress.orEmpty()
        btManualReconnectAttempt = false
        btReconnectFailedOnce = false
        btHid.setKeepActive(true)
        val btListener: (BluetoothHidClient.State) -> Unit = { st ->
            runOnUiThread {
                if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                    applyBluetoothPcState(st)
                }
            }
        }
        btHid.addStateListener(btListener)
        btHid.onLedStateChanged = { mask ->
            runOnUiThread {
                if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                    applyPcLedMask(mask)
                }
            }
        }
        stopWatching = {
            btHid.setKeepActive(false)
            btHid.removeStateListener(btListener)
            btHid.onLedStateChanged = null
            btHid.releaseAll()
        }
        applyBluetoothPcState(btHid.state())
        applyPcLedMask(btHid.currentLedMask())
        // Run Bluetooth adapter/bond/HID proxy checks off the UI thread so Binder IPCs never stall taps
        AppExecutors.io {
            if (!isFinishing && !isDestroyed && switchGeneration == gen && pcMode && !wifiPcMode && stopWatching != null) {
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
            if (!watchAlive.get() || isFinishing || isDestroyed || !shieldMode) return
            val companionConnected = !androidTvMode && shieldMouseClient.isReadyFor(targetIp)
            val dotStatus = when {
                lastRemoteStatus == ShieldClient.Status.Connected || companionConnected -> MainActivity.TvStatus.CONNECTED
                lastRemoteStatus == ShieldClient.Status.Connecting -> MainActivity.TvStatus.CHECKING
                else -> MainActivity.TvStatus.DISCONNECTED
            }
            setStatus(dotStatus)
        }

        val shieldMouseListener: ((Boolean) -> Unit)? = if (!androidTvMode) {
            val cb: (Boolean) -> Unit = { runOnUiThread { updateShieldStatusDot() } }
            shieldMouseClient.addConnectionListener(cb)
            shieldMouseClient.connectIfPaired(targetIp)
            cb
        } else null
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
            shieldMouseListener?.let { shieldMouseClient.removeConnectionListener(it) }
            stopShield()
        }
        updateShieldStatusDot()
        return
    }
    if (samsungMode) {
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicDeviceProbe(intervalMs = 4000L) {
            val info = samsungClient.probeInfo(timeoutMs = 1500)
            if (info != null && switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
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
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicDeviceProbe(intervalMs = 4000L) {
            val info = rokuClient.probeInfo()
            if (info != null && switchGeneration == gen && TvStore.activeId(appPrefs) == targetId &&
                rokuClient.deviceMac.isBlank() && info.bestMac.isNotBlank()
            ) {
                appPrefs.edit().putString("tv_mac", info.bestMac).apply()
                TvStore.syncFromLive(appPrefs)
            }
            info != null && info.isPoweredOn
        }
        return
    }
    if (fireTvMode) {
        startPeriodicStatusProbe(intervalMs = 5000L) {
            if (com.nic.lgpower.devices.firetv.FireTvClient.isConnectedTo(fireTvClient.deviceIp)) {
                return@startPeriodicStatusProbe MainActivity.TvStatus.CONNECTED
            }
            when (fireTvClient.probe()) {
                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.Connected -> MainActivity.TvStatus.CONNECTED
                is com.nic.lgpower.devices.androidtv.ShieldAdbClient.ProbeResult.AuthRejected -> MainActivity.TvStatus.PAIRING
                else -> MainActivity.TvStatus.DISCONNECTED
            }
        }
        return
    }
    if (vizioMode) {
        startPeriodicDeviceProbe(intervalMs = 4000L) {
            vizioClient.probePowerMode() == true
        }
        return
    }
    if (sonyMode) {
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicDeviceProbe(intervalMs = 4000L) {
            val on = sonyClient.getPowerStatus() == true
            if (on && switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                sonyClient.getVolumeState()?.let { vs ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen && sonyMode && !volumeDragging) {
                            setVolumeState(vs.volume, vs.muted)
                        }
                    }
                }
            }
            on
        }
        return
    }
    if (kodiMode) {
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicStatusProbe(intervalMs = 4000L) {
            when (kodiClient.ping()) {
                is com.nic.lgpower.core.CommandResult.Success -> {
                    if (switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                        kodiClient.getAudioState()?.let { audio ->
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && switchGeneration == gen && kodiMode && !volumeDragging) {
                                    setVolumeState(audio.volume, audio.muted)
                                }
                            }
                        }
                    }
                    MainActivity.TvStatus.CONNECTED
                }
                is com.nic.lgpower.core.CommandResult.NeedsPairing -> MainActivity.TvStatus.PAIRING
                else -> MainActivity.TvStatus.DISCONNECTED
            }
        }
        return
    }
    if (plexMode) {
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicStatusProbe(intervalMs = 4000L) {
            val state = plexClient.pollTimeline()
            if (state != null) {
                if (switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                    val vol = state.volume
                    if (vol != null) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && switchGeneration == gen && plexMode && !volumeDragging) {
                                setVolumeState(vol, state.muted == true || vol == 0)
                            }
                        }
                    }
                }
                MainActivity.TvStatus.CONNECTED
            } else {
                MainActivity.TvStatus.DISCONNECTED
            }
        }
        return
    }
    if (jellyfinMode) {
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicStatusProbe(intervalMs = 4000L) {
            val (sessions, res) = jellyfinClient.listControllableSessions()
            when (res) {
                is com.nic.lgpower.core.CommandResult.Success -> {
                    if (switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                        val active = jellyfinClient.pickActiveSession(sessions)
                        val vol = active?.volumeLevel
                        if (vol != null) {
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && switchGeneration == gen && jellyfinMode && !volumeDragging) {
                                    setVolumeState(vol, active.isMuted == true)
                                }
                            }
                        }
                    }
                    if (sessions.isNotEmpty()) MainActivity.TvStatus.CONNECTED else MainActivity.TvStatus.DISCONNECTED
                }
                is com.nic.lgpower.core.CommandResult.NeedsPairing -> MainActivity.TvStatus.PAIRING
                else -> MainActivity.TvStatus.DISCONNECTED
            }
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
        runOnUiThread {
            if (switchGeneration == gen && !isFinishing && !isDestroyed) applyPresence(p)
        }
        WebOsIpHeal.onPresence(this, p, client.unreachableNeverOpened) {
            // The watcher is asleep on its retry pause with the old address; a new one connects at once
            runOnUiThread {
                if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                    startWatching()
                }
            }
        }
    }
}

internal fun MainActivity.applyPresence(p: WebOsClient.Presence) {
    if (stopWatching == null || !lgMode) return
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
    WebOsIpHeal.onWake()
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
    if (isFinishing || isDestroyed || wakeHint?.isShowing == true) return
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
        title = getString(R.string.dialog_wake_help_title),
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
        val activeDev = tvs.firstOrNull { it.id == activeId }
        val baseItems = tvs.map {
            val baseLabel = when {
                TvStore.isSmartHome(it) -> "${it.name} (Lights)"
                TvStore.isWifiPc(it) -> "${it.name} (Wi-Fi PC)"
                TvStore.isBtPc(it) -> "${it.name} (Bluetooth PC)"
                TvStore.isShield(it) -> "${it.name} (Shield)"
                TvStore.isAndroidTv(it) -> "${it.name} (Android TV)"
                TvStore.isSamsung(it) -> "${it.name} (Samsung)"
                TvStore.isRoku(it) -> "${it.name} (Roku)"
                TvStore.isFireTv(it) -> "${it.name} (Fire TV)"
                TvStore.isVizio(it) -> "${it.name} (Vizio)"
                TvStore.isSony(it) -> "${it.name} (Sony)"
                TvStore.isKodi(it) -> "${it.name} (Kodi)"
                TvStore.isPlex(it) -> "${it.name} (Plex)"
                TvStore.isJellyfin(it) -> "${it.name} (Jellyfin)"
                else -> it.name
            }
            val label = if (it.hiddenFromPills) "$baseLabel · hidden" else baseLabel
            Triple(it.id, label, it.id == activeId)
        }
        val extraActions = buildList {
            if (activeDev != null && RemoteExtraButton.availableFor(activeDev.type).isNotEmpty()) {
                add(Triple("__extras", getString(R.string.device_picker_customize_extras), false))
            }
            add(Triple("__add", getString(R.string.device_picker_add_device), false))
        }
        val items = baseItems + extraActions
        showPickerSheet(
            getString(R.string.device_picker_title),
            items,
            onLongPress = { id -> if (id != "__add" && id != "__extras") showTvActions(id) },
        ) { id ->
            when {
                id == "__extras" -> activeDev?.let { dev ->
                    showExtraButtonsSheet(appPrefs, dev) { renderRemoteExtrasBar(force = true) }
                }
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
internal fun MainActivity.switchActiveDeviceInPlace(newId: String?) {
    val gen = ++switchGeneration
    ++wakeHomeGen
    wakeHint?.dismiss()
    wakeHint = null
    val wasWifiPc = wifiPcMode
    val wasShield = shieldMode

    // 1. Cleanly reset transient UI state & stop prior watchers immediately (zero blocking I/O / IPC)
    WebOsIpHeal.end()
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
    volumeSendRunnable = null
    volumeDragging = false
    shortcutPromptDialog?.dismiss()
    shortcutPromptDialog = null
    shieldCompanionPromptDialog?.dismiss()
    shieldCompanionPromptDialog = null
    textInputDialog?.dismiss()
    textInputDialog = null
    wifiRepairDialog?.dismiss()
    wifiRepairDialog = null
    shieldMousePairDialog?.dismiss()
    shieldMousePairDialog = null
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
    airMouseController.setSensitivity(
        com.nic.lgpower.core.AirMouseEngine.getSensitivity(appPrefs, activeDev?.id)
    )
    airMouseController.setBaseGain(airMouseBaseGainForActiveDevice())
    // Stop background keepalive pings/reconnects when switching away from Wi-Fi PC or Shield
    if (wasWifiPc && !wifiPcMode) wifiPc.disconnect()
    if (wasShield && !shieldMode) {
        shieldClient.disconnect()
        shieldMouseClient.disconnect()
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
    findViewById<TextView>(R.id.tv_main_title).text = activeDev?.name ?: getString(R.string.app_name)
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
            findViewById<TextView>(R.id.volume_label)?.text = ""
            findViewById<View>(R.id.volume_bar)?.let { bar ->
                bar.layoutParams = bar.layoutParams.apply { height = 0 }
                bar.requestLayout()
            }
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
        if (lgMode) {
            val cachedVolume = appPrefs.getInt("last_volume", -1)
            val cachedMuted = com.nic.lgpower.core.AppPrefs.getMuted(appPrefs, activeDev)
            if (cachedVolume >= 0) setVolumeState(cachedVolume, cachedMuted) else applyMuteUi(cachedMuted)
            val cachedBrightness = appPrefs.getInt("last_brightness", -1)
            if (cachedBrightness >= 0) setBrightnessBar(cachedBrightness)
        } else {
            findViewById<TextView>(R.id.volume_label)?.text = ""
            findViewById<View>(R.id.volume_bar)?.let { bar ->
                bar.layoutParams = bar.layoutParams.apply { height = 0 }
                bar.requestLayout()
            }
            applyMuteUi(com.nic.lgpower.core.AppPrefs.getMuted(appPrefs, activeDev))
        }
        setStatus(MainActivity.TvStatus.CHECKING)
    }
    refreshAirMouseUi()

    // 6. Frame-1 connection switch: runs immediately after the new UI frame commits so
    //    watchers, locks, and Bluetooth/network calls never delay UI rendering.
    findViewById<View>(R.id.main_root).post {
        if (switchGeneration != gen || isFinishing) return@post
        if (!smartHomeMode && !pcMode) {
            when {
                shieldMode -> shieldClient.resumeConnection()
                lgMode -> {
                    client.resumeConnection()
                    WebOsIpHeal.begin()
                }
                else -> Unit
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
            val iconDrawable = AppCompatResources.getDrawable(this, R.mipmap.ic_launcher)
            val iconBmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
            iconDrawable?.setBounds(0, 0, 192, 192)
            iconDrawable?.draw(Canvas(iconBmp))
            @Suppress("DEPRECATION")
            setTaskDescription(ActivityManager.TaskDescription(getString(R.string.app_name), iconBmp, 0xFF0F172A.toInt()))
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
                    !TvStore.isPc(dev) && !TvStore.isSmartHome(dev) -> {
                        val raw = appPrefs.getString("app_shortcuts_${dev.id}", null) ?: return@forEach
                        runCatching {
                            val arr = org.json.JSONArray(raw)
                            for (i in 0 until arr.length()) {
                                val appId = arr.getJSONObject(i).optString("id")
                                if (appId.isNotBlank()) {
                                    com.nic.lgpower.core.AppIconCache.loadCachedIcon(this, appId)?.let { bmp ->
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
        fireTvMode -> "fire_tv"
        vizioMode -> "vizio"
        sonyMode -> "sony"
        kodiMode -> "kodi"
        plexMode -> "plex"
        jellyfinMode -> "jellyfin"
        else -> "webos"
    }
    if (lastAppliedTvBodyModeKey == modeKey) {
        renderRemoteExtrasBar()
        applyBrightnessVisibility()
        return
    }
    lastAppliedTvBodyModeKey = modeKey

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
            (btnInput.parent as? View)?.visibility = View.INVISIBLE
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
    } else if (fireTvMode || kodiMode || plexMode || jellyfinMode) {
        // Streaming box / media center: unified single bottom row (Rew / Play-Pause / FF + device extras)
        v<View>(R.id.touchpad_col).visibility = View.VISIBLE
        v<View>(R.id.dpad_btn_col).visibility = View.GONE
        v<View>(R.id.col_media).visibility = View.INVISIBLE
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
    val pillToggleLabel = if (tv.hiddenFromPills) "Show on pill bar" else "Hide from pill bar"
    val actions = listOf(
        Triple("toggle_pill", pillToggleLabel, false),
        Triple("rename", getString(R.string.common_rename), false),
        Triple("remove", getString(R.string.common_remove), false),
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
                title = getString(R.string.dialog_remove_device_title_fmt, tv.name),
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
    val gen = switchGeneration
    AppExecutors.io {
        val found = WebOsDiscovery.discover(this)
        runOnUiThread {
            discovering = false
            if (isFinishing || isDestroyed || switchGeneration != gen || !lgMode) return@runOnUiThread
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
) = startPeriodicStatusProbe(intervalMs) {
    if (probeIsOn()) MainActivity.TvStatus.CONNECTED else MainActivity.TvStatus.DISCONNECTED
}

private fun MainActivity.startPeriodicStatusProbe(
    intervalMs: Long,
    probeStatus: () -> MainActivity.TvStatus,
) {
    setStatus(MainActivity.TvStatus.CHECKING)
    val alive = AtomicBoolean(true)
    lateinit var tick: Runnable
    tick = Runnable {
        if (!alive.get()) return@Runnable
        AppExecutors.io {
            if (!alive.get()) return@io
            val status = probeStatus()
            runOnUiThread {
                if (alive.get() && stopWatching != null) {
                    setStatus(status)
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
