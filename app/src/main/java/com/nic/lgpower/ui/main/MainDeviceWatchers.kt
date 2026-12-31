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
    val dotHit = vOrNull<View>(R.id.status_dot_hit) ?: dot
    val color = when (status) {
        MainActivity.TvStatus.CHECKING     -> 0xFF888888.toInt()
        MainActivity.TvStatus.CONNECTED    -> 0xFF4CAF50.toInt()
        MainActivity.TvStatus.SEARCHING,
        MainActivity.TvStatus.PAIRING      -> 0xFFFF9800.toInt()
        MainActivity.TvStatus.DISCONNECTED -> 0xFFF44336.toInt()
    }
    dotHit.contentDescription = when (status) {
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
    // LowLatencyWifi is acquired on-demand on touch/key input (10 s idle auto-release);
    // immediately drop any held lease when switching to Bluetooth PC, Smart Home, Demo, or empty state.
    if (!needsLowLatencyWifi()) {
        com.nic.lgpower.core.network.LowLatencyWifi.releaseAll()
    }
    if (!shieldMode || isDemoActive()) {
        // Release any warm Shield / Android TV IME sessions (ports 6466 & 8987) immediately when
        // controlling another remote or Demo Mode so Shield never keeps showing "Use the keyboard
        // on your mobile device".
        ShieldClient.disconnectShared()
        com.nic.lgpower.devices.androidtv.ShieldMouseClient.peekInstance()?.disconnect()
    }
    if (!appleTvMode || isDemoActive()) {
        com.nic.lgpower.devices.appletv.AppleTvSessionManager.disconnectShared()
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
            val sharingListener: (WifiPcClient.SharingAvailability) -> Unit = { _ ->
                runOnUiThread {
                    if (stopWatching != null && switchGeneration == gen && !isFinishing && !isDestroyed) {
                        refreshPcShortcuts()
                        refreshPcLandscapePane()
                    }
                }
            }
            wifiPc.addStateListener(wifiListener)
            wifiPc.addAudioListener(audioListener)
            wifiPc.addNowPlayingListener(nowPlayingListener)
            wifiPc.addSharingListener(sharingListener)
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
                wifiPc.removeSharingListener(sharingListener)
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
            cb
        } else null
        var toastedRepairThisWatch = false
        var promptedRepairThisWatch = false
        val shieldMousePairingListener: ((String, String?) -> Unit)? = if (!androidTvMode) {
            val cb: (String, String?) -> Unit = { failedIp, reason ->
                runOnUiThread {
                    if (!watchAlive.get() || !shieldMode || androidTvMode || isDemoActive() ||
                        isFinishing || isDestroyed || shieldClient.deviceIp != failedIp
                    ) {
                        return@runOnUiThread
                    }
                    updateShieldStatusDot()
                    if (reason != null &&
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                    ) {
                        if (!toastedRepairThisWatch) {
                            toastedRepairThisWatch = true
                            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                        }
                        if (!promptedRepairThisWatch && navPadMode == MainActivity.NavPadMode.TOUCHPAD) {
                            promptedRepairThisWatch = true
                            promptShieldMousePairing()
                        }
                    }
                }
            }
            shieldMouseClient.addPairingNeededListener(cb)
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
        if (!androidTvMode && shieldMouseClient.isPaired(targetIp)) {
            shieldMouseClient.connectIfPaired(targetIp)
        }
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
                if (st == ShieldClient.Status.Connected &&
                    watchAlive.get() &&
                    shieldMode &&
                    !androidTvMode &&
                    !isDemoActive() &&
                    shieldMouseClient.isPaired(targetIp) &&
                    !shieldMouseClient.isReadyFor(targetIp)
                ) {
                    shieldMouseClient.connectIfPaired(targetIp)
                }
            }
        }
        stopWatching = {
            watchAlive.set(false)
            shieldClient.onVolumeChanged = null
            shieldClient.onImeShowRequested = null
            shieldClient.onVoiceBeginRemotely = null
            shieldMouseListener?.let { shieldMouseClient.removeConnectionListener(it) }
            shieldMousePairingListener?.let { shieldMouseClient.removePairingNeededListener(it) }
            shieldMouseImeShowListener?.let { shieldMouseClient.removeImeShowListener(it) }
            stopShield()
        }
        updateShieldStatusDot()
        return
    }
    if (appleTvMode) {
        val activeAtv = TvStore.active(appPrefs)
        if (activeAtv == null || activeAtv.ip.isBlank()) {
            setStatus(MainActivity.TvStatus.DISCONNECTED)
            return
        }
        val watchAlive = AtomicBoolean(true)
        var retryCount = 0
        var reconnectRunnable: Runnable? = null

        fun scheduleReconnect() {
            if (!watchAlive.get() || retryCount >= 4) return
            reconnectRunnable?.let { statusHandler.removeCallbacks(it) }
            val delayMs = (3_000L shl retryCount.coerceAtMost(3)).coerceAtMost(20_000L)
            retryCount++
            val task = Runnable {
                if (!watchAlive.get() || switchGeneration != gen || isFinishing || isDestroyed) return@Runnable
                AppExecutors.io {
                    if (!watchAlive.get() || switchGeneration != gen) return@io
                    val (_, st) = com.nic.lgpower.devices.appletv.AppleTvSessionManager.getOrConnect(this, appPrefs, activeAtv)
                    runOnUiThread {
                        if (!watchAlive.get() || switchGeneration != gen) return@runOnUiThread
                        if (st == com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.CONNECTED) {
                            retryCount = 0
                        } else if (st == com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.DISCONNECTED) {
                            scheduleReconnect()
                        }
                    }
                }
            }
            reconnectRunnable = task
            statusHandler.postDelayed(task, delayMs)
        }

        fun applyAtvStatus(st: com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status) {
            if (!watchAlive.get() || isFinishing || isDestroyed || !appleTvMode || switchGeneration != gen) return
            if (st == com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.CONNECTED) {
                retryCount = 0
                reconnectRunnable?.let { statusHandler.removeCallbacks(it) }
                reconnectRunnable = null
            }
            setStatus(
                when (st) {
                    com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.CONNECTED -> MainActivity.TvStatus.CONNECTED
                    com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.CONNECTING -> MainActivity.TvStatus.CHECKING
                    com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.NEEDS_PAIRING -> MainActivity.TvStatus.PAIRING
                    com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.DISCONNECTED -> MainActivity.TvStatus.DISCONNECTED
                },
            )
            if (st == com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.DISCONNECTED) {
                scheduleReconnect()
            }
        }
        val statusCb: (com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status) -> Unit = { _ ->
            runOnUiThread {
                applyAtvStatus(com.nic.lgpower.devices.appletv.AppleTvSessionManager.statusFor(activeAtv.id))
            }
        }
        val kbdCb: (Boolean) -> Unit = { focused ->
            runOnUiThread {
                if (!watchAlive.get() || !appleTvMode || switchGeneration != gen || isDemoActive() || isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                if (!focused) {
                    lastAutoOpenedAppleTvRtiKey = null
                    return@runOnUiThread
                }
                val rtiKey = com.nic.lgpower.devices.appletv.AppleTvSessionManager.currentRtiSessionKey(activeAtv.id)
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                    textInputDialog?.isShowing != true &&
                    (rtiKey == null || lastAutoOpenedAppleTvRtiKey != rtiKey)
                ) {
                    lastAutoOpenedAppleTvRtiKey = rtiKey
                    showTextInputDialog()
                }
            }
        }
        com.nic.lgpower.devices.appletv.AppleTvSessionManager.addStatusListener(statusCb)
        com.nic.lgpower.devices.appletv.AppleTvSessionManager.addKeyboardFocusListener(kbdCb)
        stopWatching = {
            watchAlive.set(false)
            reconnectRunnable?.let { statusHandler.removeCallbacks(it) }
            reconnectRunnable = null
            lastAutoOpenedAppleTvRtiKey = null
            com.nic.lgpower.devices.appletv.AppleTvSessionManager.removeStatusListener(statusCb)
            com.nic.lgpower.devices.appletv.AppleTvSessionManager.removeKeyboardFocusListener(kbdCb)
        }
        val initialStatus = com.nic.lgpower.devices.appletv.AppleTvSessionManager.statusFor(activeAtv.id)
        setStatus(
            when (initialStatus) {
                com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.CONNECTED -> MainActivity.TvStatus.CONNECTED
                com.nic.lgpower.devices.appletv.AppleTvSessionManager.Status.NEEDS_PAIRING -> MainActivity.TvStatus.PAIRING
                else -> MainActivity.TvStatus.CHECKING
            },
        )
        AppExecutors.io {
            if (!watchAlive.get() || switchGeneration != gen) return@io
            val (_, st) = com.nic.lgpower.devices.appletv.AppleTvSessionManager.getOrConnect(this, appPrefs, activeAtv)
            runOnUiThread { applyAtvStatus(st) }
        }
        return
    }
    // Unified adaptive polling path for all periodic-poll ecosystems
    // (Samsung, Roku, Fire TV, Vizio, Sony, Kodi, Plex, Jellyfin).
    // Push/WebSocket ecosystems (LG webOS, Shield/Android TV, PC) stay on their real-time sockets.
    val activeDev = TvStore.active(appPrefs)
    if (!lgMode && activeDev != null) {
        val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(activeDev)
        if (driver != null) {
            val targetId = activeDev.id
            startAdaptiveStatusProbe {
                val snap = driver.pollLiveState(this, appPrefs, activeDev)
                    ?: return@startAdaptiveStatusProbe MainActivity.TvStatus.DISCONNECTED to 5_000L
                if (switchGeneration == gen && TvStore.activeId(appPrefs) == targetId) {
                    val mac = snap.discoveredMac
                    if (!mac.isNullOrBlank() && appPrefs.getString(com.nic.lgpower.core.AppPrefs.KEY_TV_MAC, "").isNullOrBlank()) {
                        appPrefs.edit().putString(com.nic.lgpower.core.AppPrefs.KEY_TV_MAC, mac).apply()
                        TvStore.syncFromLive(appPrefs)
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed || switchGeneration != gen || TvStore.activeId(appPrefs) != targetId) {
                            return@runOnUiThread
                        }
                        snap.volume?.let { vs ->
                            if (!volumeDragging && !volumeWriteQueue.isSettling() && !isVolumeRedirected()) {
                                setVolumeState(vs.volume, vs.muted)
                            }
                        }
                        if (snap.tracksNowPlaying) {
                            renderMediaNowPlaying(snap.nowPlaying, fromPoll = true)
                        }
                    }
                }
                val uiStatus = when (snap.status) {
                    is com.nic.lgpower.devices.RemoteDriver.ProbeStatus.Connected -> MainActivity.TvStatus.CONNECTED
                    is com.nic.lgpower.devices.RemoteDriver.ProbeStatus.NeedsPairing -> MainActivity.TvStatus.PAIRING
                    is com.nic.lgpower.devices.RemoteDriver.ProbeStatus.Disconnected -> MainActivity.TvStatus.DISCONNECTED
                }
                uiStatus to snap.nextPollDelayMs
            }
            return
        }
    }
    if (webOsClient.tvIp.isBlank()) {
        setStatus(MainActivity.TvStatus.SEARCHING)
        autoDiscover()
        return
    }
    // Starts the pointer's TLS handshake alongside the command session's instead of after the
    // "TV is on" report; it registers once the command session has
    webOsClient.warmPointerSession()
    stopWatching = webOsClient.watchPower { p ->
        runOnUiThread {
            if (switchGeneration == gen && !isFinishing && !isDestroyed) applyPresence(p)
        }
        WebOsIpHeal.onPresence(this, p, webOsClient.unreachableNeverOpened) {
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
            if (p.isOn) webOsClient.warmPointerSession()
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
            AppExecutors.io { webOsClient.getExternalInputList() }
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
    (webOsClient.awaitPresence(3_000) as? WebOsClient.Presence.Reported)?.isOn == true

// WoL, then retry the action until webOS answers: ~3 s from Quick Start standby,
// 15-20 s from a cold boot. A TV woken over the network can come up with its panel
// dark, so the screen is forced on afterwards.
internal fun MainActivity.wakeTv(gen: Int, action: () -> com.nic.lgpower.core.CommandResult) {
    webOsClient.sendWakeOnLan()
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
                if (wakeHomeGen == gen && action() is com.nic.lgpower.core.CommandResult.Success) {
                    ++wakeHomeGen
                    webOsClient.turnOnScreen()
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
                                    com.nic.lgpower.core.cache.AppIconCache.loadCachedIcon(this, appId)?.let { bmp ->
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
                webOsClient.saveTvIp(found[0])
                startWatching()
            } else {
                setStatus(MainActivity.TvStatus.DISCONNECTED)
            }
        }
    }
}

/**
 * Runs a pooled adaptive LAN status probe on [AppExecutors.io] scheduled via [statusHandler],
 * replacing per-device polling threads and 250ms busy-sleep loops with zero idle wakeups.
 */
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
