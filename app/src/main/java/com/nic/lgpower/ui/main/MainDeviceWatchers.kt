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
import android.app.AlertDialog
import androidx.core.content.ContextCompat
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
    val activeId = TvStore.activeId(appPrefs).orEmpty()
    if (lastRenderedStatus == status && lastRenderedStatusDeviceId == activeId) return
    lastRenderedStatus = status
    lastRenderedStatusDeviceId = activeId
    tvConnected = (status == MainActivity.TvStatus.CONNECTED)
    if (status == MainActivity.TvStatus.CONNECTED && !(pcMode && !wifiPcMode)) {
        HomeNetworkDetector.recordHomeNetwork(this, appPrefs)
        NotificationMiniRemote.sync(this, appPrefs)
    }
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
    val gd = (dot.background as? GradientDrawable)?.mutate() as? GradientDrawable
        ?: GradientDrawable().apply { shape = GradientDrawable.OVAL }.also { dot.background = it }
    gd.shape = GradientDrawable.OVAL
    gd.setColor(color)
}

internal fun MainActivity.startWatching() {
    stopWatching?.invoke()
    stopWatching = null
    if (!shieldMode || isDemoActive()) {
        // Release any warm Shield / Android TV IME sessions (ports 6466 & 8987) immediately when
        // controlling another remote or Demo Mode so Shield never keeps showing "Use the keyboard
        // on your mobile device".
        ShieldClient.disconnectShared()
        com.nic.lgpower.devices.androidtv.ShieldMouseClient.peekInstance()?.disconnect()
    }
    if (noDeviceMode) {
        setStatus(MainActivity.TvStatus.CHECKING)
        stopWatching = {}
        return
    }
    val gen = switchGeneration
    val activeDemo = TvStore.active(appPrefs)
    if (com.nic.lgpower.core.DemoMode.isDemoDevice(activeDemo)) {
        setStatus(MainActivity.TvStatus.CONNECTED)
        findViewById<View>(R.id.pc_status_banner)?.visibility = View.GONE
        if (activeDemo?.capabilities?.supportsExactVolumeSlider == true) {
            setVolumeState(42, false)
        }
        if (lgMode) setBrightnessBar(65)
        if (pcMode) {
            renderPcAudioPill(if (wifiPcMode) com.nic.lgpower.core.DemoMode.demoPcAudioState() else null)
            renderPcNowPlaying(if (wifiPcMode) com.nic.lgpower.core.DemoMode.demoPcNowPlaying() else null)
        }
        renderMediaNowPlaying(demoMediaNowPlayingForActive())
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
                        renderPcAudioPill(wifiPc.currentAudioState())
                        renderPcNowPlaying(wifiPc.currentNowPlaying())
                    }
                }
            }
            val audioListener: (WifiPcProto.PcAudioState?) -> Unit = { audio ->
                runOnUiThread {
                    if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                        renderPcAudioPill(audio)
                    }
                }
            }
            val nowPlayingListener: (WifiPcProto.PcNowPlaying?) -> Unit = { np ->
                runOnUiThread {
                    if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                        renderPcNowPlaying(np)
                    }
                }
            }
            wifiPc.addStateListener(wifiListener)
            wifiPc.addAudioListener(audioListener)
            wifiPc.addNowPlayingListener(nowPlayingListener)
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
                        val text = if (ok) getString(R.string.main_launching_app_fmt, msg) else msg.ifBlank { getString(R.string.main_launch_app_failed) }
                        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            stopWatching = {
                wifiPc.removeStateListener(wifiListener)
                wifiPc.removeAudioListener(audioListener)
                wifiPc.removeNowPlayingListener(nowPlayingListener)
                wifiPc.onLedStateChanged = null
                wifiPc.onLaunchResult = null
                wifiPc.releaseAll()
            }
            wifiPc.connect(ip, token, name)
            applyWifiPcState(wifiPc.state())
            applyPcLedMask(wifiPc.currentLedMask())
            renderPcAudioPill(wifiPc.currentAudioState())
            renderPcNowPlaying(wifiPc.currentNowPlaying())
            return
        }
        renderPcAudioPill(null)
        renderPcNowPlaying(null)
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
        val onShieldImeShow: (String, String) -> Unit = { imeKey, _ ->
            runOnUiThread {
                if (!watchAlive.get() || !shieldMode || isDemoActive() || isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                    textInputDialog?.isShowing != true &&
                    lastAutoOpenedShieldImeKey != imeKey
                ) {
                    lastAutoOpenedShieldImeKey = imeKey
                    showTextInputDialog()
                }
            }
        }
        val shieldMouseImeShowListener: ((String, String) -> Unit)? = if (!androidTvMode) {
            shieldMouseClient.addImeShowListener(onShieldImeShow)
            onShieldImeShow
        } else null
        shieldClient.onVolumeChanged = { info ->
            runOnUiThread {
                if (!watchAlive.get()) return@runOnUiThread
                val lvl = info.levelPercent
                if (lvl != null) setVolumeState(lvl, info.muted) else applyMuteUi(info.muted)
            }
        }
        shieldClient.onImeShowRequested = onShieldImeShow
        shieldClient.onVoiceBeginRemotely = { sid, _ ->
            runOnUiThread {
                if (!watchAlive.get() || !shieldMode || isDemoActive() || isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                    !voiceSearchActive.get() &&
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        this,
                        android.Manifest.permission.RECORD_AUDIO,
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    startShieldVoiceSearch(existingSessionId = sid)
                }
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
            shieldClient.onImeShowRequested = null
            shieldClient.onVoiceBeginRemotely = null
            shieldMouseListener?.let { shieldMouseClient.removeConnectionListener(it) }
            shieldMouseImeShowListener?.let { shieldMouseClient.removeImeShowListener(it) }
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
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicDeviceProbe(intervalMs = 4000L) {
            val on = vizioClient.probePowerMode() == true
            if (on && switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                vizioClient.getVolumeState()?.let { vs ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen &&
                            vizioMode && !volumeDragging && !volumeWriteQueue.isSettling()
                        ) {
                            setVolumeState(vs.volume, vs.muted)
                        }
                    }
                }
            }
            on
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
                        if (!isFinishing && !isDestroyed && switchGeneration == gen &&
                            sonyMode && !volumeDragging && !volumeWriteQueue.isSettling()
                        ) {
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
        startAdaptiveStatusProbe {
            val snap = kodiClient.pollStatusAndNowPlaying()
            when (snap.result) {
                is com.nic.lgpower.core.CommandResult.Success -> {
                    if (switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && switchGeneration == gen && kodiMode) {
                                snap.audio?.let { audio ->
                                    if (!volumeDragging && !isVolumeRedirected()) {
                                        setVolumeState(audio.volume, audio.muted)
                                    }
                                }
                                renderMediaNowPlaying(snap.nowPlaying, fromPoll = true)
                            }
                        }
                    }
                    // Poll every 4s while playing (local 1s ticker handles smooth scrub updates)
                    // and back off to 6s while connected & idle to save Wi-Fi radio power.
                    val nextDelayMs = if (snap.nowPlaying != null) 4_000L else 6_000L
                    MainActivity.TvStatus.CONNECTED to nextDelayMs
                }
                is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen && kodiMode) {
                            renderMediaNowPlaying(null, fromPoll = true)
                        }
                    }
                    MainActivity.TvStatus.PAIRING to 5_000L
                }
                else -> {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen && kodiMode) {
                            renderMediaNowPlaying(null, fromPoll = true)
                        }
                    }
                    MainActivity.TvStatus.DISCONNECTED to 5_000L
                }
            }
        }
        return
    }
    if (plexMode) {
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicStatusProbe(intervalMs = 3500L) {
            val state = plexClient.pollTimeline()
            if (state != null) {
                if (switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                    val vol = state.volume
                    val np = plexClient.buildNowPlaying(targetId, state)
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen && plexMode) {
                            if (vol != null && !volumeDragging && !isVolumeRedirected()) {
                                setVolumeState(vol, state.muted == true || vol == 0)
                            }
                            renderMediaNowPlaying(np, fromPoll = true)
                        }
                    }
                }
                MainActivity.TvStatus.CONNECTED
            } else {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && switchGeneration == gen && plexMode) {
                        renderMediaNowPlaying(null, fromPoll = true)
                    }
                }
                MainActivity.TvStatus.DISCONNECTED
            }
        }
        return
    }
    if (jellyfinMode) {
        val targetId = TvStore.activeId(appPrefs)
        startPeriodicStatusProbe(intervalMs = 3500L) {
            val (sessions, res) = jellyfinClient.listControllableSessions()
            when (res) {
                is com.nic.lgpower.core.CommandResult.Success -> {
                    if (switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                        val active = jellyfinClient.pickActiveSession(sessions)
                        val vol = active?.volumeLevel
                        val np = active?.nowPlaying
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && switchGeneration == gen && jellyfinMode) {
                                if (vol != null && !volumeDragging && !isVolumeRedirected()) {
                                    setVolumeState(vol, active.isMuted == true)
                                }
                                renderMediaNowPlaying(np, fromPoll = true)
                            }
                        }
                    }
                    if (sessions.isNotEmpty()) MainActivity.TvStatus.CONNECTED else MainActivity.TvStatus.DISCONNECTED
                }
                is com.nic.lgpower.core.CommandResult.NeedsPairing -> {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen && jellyfinMode) {
                            renderMediaNowPlaying(null, fromPoll = true)
                        }
                    }
                    MainActivity.TvStatus.PAIRING
                }
                else -> {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && switchGeneration == gen && jellyfinMode) {
                            renderMediaNowPlaying(null, fromPoll = true)
                        }
                    }
                    MainActivity.TvStatus.DISCONNECTED
                }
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
    if (tvConnected) {
        // Restart the 5 s level poll after onPause/onResume even when tvConnected stayed true,
        // without resetting its cadence on repeated power reports while already running.
        if (!levelsPollActive) {
            levelsPollActive = true
            statusHandler.removeCallbacks(levelsRefresh)
            statusHandler.post(levelsRefresh)
        }
        if (!wasOn) {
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
        }
    } else {
        levelsPollActive = false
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
    val body = getString(R.string.wake_hint_body) +
        (if (hasIr) "\n\n" + getString(R.string.wake_hint_ir_note) else "")
    wakeHint = showWarningSheet(
        chipText = getString(R.string.wake_hint_chip),
        title = getString(R.string.dialog_wake_help_title),
        body = body,
        buttonText = getString(R.string.common_got_it),
        cancelClosesScreen = false,
        onAccept = { wakeHint = null },
        onCancel = { wakeHint = null }
    )
}

/**
 * Silently handles non-critical startup tasks (recents icon, silent update check) and
 * pre-warms PC Trackpad, Smart Lights cards, and saved app shortcut icons once the main
 * thread goes idle after startup—so cold start is faster and first taps have zero inflation.
 */
internal fun MainActivity.scheduleIdlePrewarm(checkUpdates: Boolean = false) {
    Looper.myQueue().addIdleHandler {
        if (isFinishing) return@addIdleHandler false
        // Deferred recents task icon (uses resource ID on API 28+ with zero bitmap allocation)
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                setTaskDescription(ActivityManager.TaskDescription(getString(R.string.app_name), R.mipmap.ic_launcher, 0xFF0F172A.toInt()))
            } else {
                val iconDrawable = ContextCompat.getDrawable(this, R.mipmap.ic_launcher)
                val iconBmp = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
                iconDrawable?.setBounds(0, 0, 192, 192)
                iconDrawable?.draw(Canvas(iconBmp))
                @Suppress("DEPRECATION")
                setTaskDescription(ActivityManager.TaskDescription(getString(R.string.app_name), iconBmp, 0xFF0F172A.toInt()))
            }
        }
        if (checkUpdates) {
            com.nic.lgpower.ui.settings.AppUpdaterUi.checkSilentlyIfDue(this, appPrefs)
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
                applyPcBodyTheme(ThemeManager.getActiveTheme(this))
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
                                        IconRenderer.toCircle(bmp, cacheKey = appId, maxSizePx = 144)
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
) = startAdaptiveStatusProbe {
    probeStatus() to intervalMs
}

private fun MainActivity.startAdaptiveStatusProbe(
    probeStatusWithNextDelay: () -> Pair<MainActivity.TvStatus, Long>,
) {
    setStatus(MainActivity.TvStatus.CHECKING)
    val alive = AtomicBoolean(true)
    lateinit var tick: Runnable
    tick = Runnable {
        if (!alive.get()) return@Runnable
        AppExecutors.io {
            if (!alive.get()) return@io
            val (status, nextDelayMs) = probeStatusWithNextDelay()
            runOnUiThread {
                if (alive.get() && stopWatching != null) {
                    setStatus(status)
                    statusHandler.postDelayed(tick, nextDelayMs.coerceAtLeast(1_000L))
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
