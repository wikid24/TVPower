package com.nic.lgpower.quickaccess

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldProto
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuProto
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartCommand
import com.nic.lgpower.devices.smarthome.SmartDevice
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.smarthome.YeelightDriver
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.macList
import com.nic.lgpower.ui.widgets.WidgetConnectionStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unified headless command executor shared by the optional Lock Screen Remote and
 * Home-Screen Widgets.
 *
 * Always runs on a worker thread, never mutates [TvStore]'s active device prefs when targeting
 * a pinned device, and notifies [HeadlessIdleReaper] after every background command so idle
 * sockets and keepalive ping timers are torn down automatically after 8 seconds of inactivity.
 */
object QuickActionExecutor {

    data class ActionOutcome(
        val ok: Boolean,
        val deviceName: String? = null,
        val message: String? = null,
    )

    fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        configuredTargetId: String,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long = 0L,
    ): ActionOutcome {
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, configuredTargetId)
            ?: return ActionOutcome(false, message = "No controllable device saved")
        val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(target)
        return driver?.executeAction(context, prefs, target, action, deadlineMs)
            ?: executeActionForTarget(context, prefs, target, action, deadlineMs)
    }

    internal fun executeActionForTarget(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long = 0L,
    ): ActionOutcome {
        val appCtx = context.applicationContext
        HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)
        try {
            val activeId = TvStore.activeId(prefs)
            val isActive = target.id == activeId
            val budgetMs = if (deadlineMs > 0L) {
                (deadlineMs - System.currentTimeMillis()).coerceIn(800L, 4_000L)
            } else {
                0L
            }

            val outcome = when {
                TvStore.isRoku(target) -> executeRoku(appCtx, target, action)
                TvStore.isSamsung(target) -> executeSamsung(appCtx, target, isActive, action)
                TvStore.isAndroidTvFamily(target) -> executeAndroidTv(appCtx, target, isActive, action)
                TvStore.isWifiPc(target) -> executeWifiPc(appCtx, target, action, budgetMs)
                TvStore.isBtPc(target) -> executeBtPc(appCtx, target, action, budgetMs)
                else -> executeLgWebOs(appCtx, target, isActive, action)
            }
            if (outcome.ok && !TvStore.isBtPc(target)) {
                HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
            }
            WidgetConnectionStatus.recordResult(appCtx, target.id, connected = outcome.ok)
            return outcome
        } finally {
            HeadlessIdleReaper.onBackgroundCommandFinished(appCtx)
        }
    }

    /**
     * Runs an LG webOS command on the existing warm socket first for instant response (~15 ms),
     * falling back to one automatic `forceResetConnection()` retry if the socket went stale.
     */
    internal fun runActiveLgWithRetry(
        client: WebOsClient,
        send: () -> WebOsClient.Result,
    ): WebOsClient.Result {
        val first = send()
        if (first !is WebOsClient.Result.Error) return first
        client.forceResetConnection()
        return send()
    }

    /**
     * Ensures [WifiPcClient] is connected to [pc] for a headless command, returning the client
     * if connected within [timeoutMs], or null if unreachable. Uses an event-driven listener latch
     * instead of busy-polling.
     */
    internal fun ensureWifiPcConnected(
        context: Context,
        pc: TvStore.Tv,
        timeoutMs: Long = 2_200L,
    ): WifiPcClient? {
        val wifi = WifiPcClient.getInstance(context.applicationContext)
        if (wifi.isConnectedTo(pc.ip)) return wifi
        if (pc.ip.isBlank() || pc.clientKey.isBlank()) return null
        val latch = CountDownLatch(1)
        val listener: (WifiPcClient.State) -> Unit = { st ->
            if ((st is WifiPcClient.State.Connected && st.ip.equals(pc.ip, ignoreCase = true)) ||
                st is WifiPcClient.State.NeedsPairing
            ) {
                latch.countDown()
            }
        }
        wifi.addStateListener(listener)
        try {
            wifi.connect(pc.ip, pc.clientKey, pc.name)
            if (!wifi.isConnectedTo(pc.ip)) {
                runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
            }
        } finally {
            wifi.removeStateListener(listener)
        }
        return if (wifi.isConnectedTo(pc.ip)) wifi else null
    }

    /**
     * Ensures [BluetoothHidClient] is connected to [pc] for a headless command or shortcut,
     * actively starting the HID connection if idle and returning the client if connected within
     * [timeoutMs], or null if Bluetooth is off / unbonded / unreachable.
     */
    internal fun ensureBluetoothPcConnected(
        context: Context,
        pc: TvStore.Tv,
        timeoutMs: Long = 5_000L,
    ): BluetoothHidClient? {
        val appCtx = context.applicationContext
        val bt = BluetoothHidClient.getInstance(appCtx)
        val addr = pc.ip
        if (bt.isLiveConnectedTo(addr)) return bt
        if (addr.isBlank() || !BluetoothHidClient.isSupported() || !BluetoothHidClient.hasConnectPermission(appCtx)) {
            return null
        }
        val until = System.currentTimeMillis() + timeoutMs
        val retriedWithReset = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        val listener: (BluetoothHidClient.State) -> Unit = { st ->
            when (st) {
                is BluetoothHidClient.State.Connected -> {
                    if (addr.isBlank() || st.address.equals(addr, ignoreCase = true)) {
                        latch.countDown()
                    }
                }
                BluetoothHidClient.State.BluetoothOff,
                BluetoothHidClient.State.NeedsPermission,
                BluetoothHidClient.State.Unsupported,
                is BluetoothHidClient.State.NotPaired -> latch.countDown()
                BluetoothHidClient.State.Disconnected -> {
                    val remaining = until - System.currentTimeMillis()
                    if (remaining > 1_200L && retriedWithReset.compareAndSet(false, true)) {
                        AppExecutors.io { bt.forceReconnect(addr) }
                    }
                }
                else -> Unit
            }
        }
        bt.addStateListener(listener)
        try {
            bt.start(addr)
            if (!bt.isLiveConnectedTo(addr)) {
                val cur = bt.state()
                if (cur is BluetoothHidClient.State.Disconnected &&
                    (until - System.currentTimeMillis()) > 1_200L &&
                    retriedWithReset.compareAndSet(false, true)
                ) {
                    bt.forceReconnect(addr)
                }
                val waitMs = (until - System.currentTimeMillis()).coerceAtLeast(1L)
                runCatching { latch.await(waitMs, TimeUnit.MILLISECONDS) }
            }
        } finally {
            bt.removeStateListener(listener)
        }
        return if (bt.isLiveConnectedTo(addr)) bt else null
    }

    private fun executeLgWebOs(
        context: Context,
        tv: TvStore.Tv,
        isActive: Boolean,
        action: QuickAccessPrefs.MiniAction,
    ): ActionOutcome {
        // Reuse the warm shared command + pointer sessions for BOTH active and pinned LG TVs
        // without mutating active prefs (WebOsClient pinnedTarget avoids 2x cold TLS per tap).
        val client = if (isActive) WebOsClient(context) else WebOsClient(context, pinnedTarget = tv)
        val res = if (action == QuickAccessPrefs.MiniAction.POWER) {
            val presence = run {
                val stop = client.watchPower { }
                try { client.awaitPresence(2_000, whileConnectingMs = 4_000) } finally { stop() }
            }
            when {
                presence is WebOsClient.Presence.Reported && presence.isOn -> client.turnOff()
                presence is WebOsClient.Presence.Unknown && client.commandMaybeUp() -> {
                    val off = client.turnOff()
                    if (off is WebOsClient.Result.Error && macList(tv.mac).isNotEmpty()) {
                        client.sendWakeOnLanTo(tv.ip, tv.mac)
                        WebOsClient.Result.Success
                    } else off
                }
                macList(tv.mac).isNotEmpty() -> {
                    client.sendWakeOnLanTo(tv.ip, tv.mac)
                    WebOsClient.Result.Success
                }
                else -> WebOsClient.Result.Error("Can't reach ${tv.name}")
            }
        } else {
            runActiveLgWithRetry(client) {
                when (action) {
                    QuickAccessPrefs.MiniAction.MUTE -> client.muteToggle()
                    QuickAccessPrefs.MiniAction.VOL_UP -> client.volumeUp()
                    QuickAccessPrefs.MiniAction.VOL_DOWN -> client.volumeDown()
                    QuickAccessPrefs.MiniAction.PREV_TRACK -> client.pressKey("REWIND")
                    QuickAccessPrefs.MiniAction.PLAY_PAUSE -> client.pressKey("PLAY")
                    QuickAccessPrefs.MiniAction.NEXT_TRACK -> client.pressKey("FASTFORWARD")
                    QuickAccessPrefs.MiniAction.OK -> client.pressEnter()
                    QuickAccessPrefs.MiniAction.BACK -> client.pressKey("BACK")
                    QuickAccessPrefs.MiniAction.HOME -> client.pressKey("HOME")
                    QuickAccessPrefs.MiniAction.MENU -> client.pressKey("MENU")
                    QuickAccessPrefs.MiniAction.INPUT -> client.pressKey("HOME")
                    QuickAccessPrefs.MiniAction.UP -> client.pressUp()
                    QuickAccessPrefs.MiniAction.DOWN -> client.pressDown()
                    QuickAccessPrefs.MiniAction.LEFT -> client.pressLeft()
                    QuickAccessPrefs.MiniAction.RIGHT -> client.pressRight()
                    QuickAccessPrefs.MiniAction.POWER,
                    QuickAccessPrefs.MiniAction.OPEN_PAD,
                    QuickAccessPrefs.MiniAction.KEYBOARD,
                    QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
                    QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> WebOsClient.Result.Success
                }
            }
        }
        return when (res) {
            is WebOsClient.Result.Success -> ActionOutcome(true, tv.name)
            is WebOsClient.Result.NeedsPairing -> ActionOutcome(false, tv.name, "Accept pairing on ${tv.name}")
            is WebOsClient.Result.Error -> ActionOutcome(false, tv.name, res.message)
        }
    }

    private fun executeSamsung(
        context: Context,
        tv: TvStore.Tv,
        isActive: Boolean,
        action: QuickAccessPrefs.MiniAction,
    ): ActionOutcome {
        val samsung = if (isActive) SamsungTvClient(context) else SamsungTvClient(context, pinnedTarget = tv)
        val key = when (action) {
            QuickAccessPrefs.MiniAction.POWER -> SamsungProto.KEY_POWER
            QuickAccessPrefs.MiniAction.MUTE -> SamsungProto.KEY_MUTE
            QuickAccessPrefs.MiniAction.VOL_UP -> SamsungProto.KEY_VOLUP
            QuickAccessPrefs.MiniAction.VOL_DOWN -> SamsungProto.KEY_VOLDOWN
            QuickAccessPrefs.MiniAction.PREV_TRACK -> SamsungProto.KEY_REWIND
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> SamsungProto.KEY_PLAY
            QuickAccessPrefs.MiniAction.NEXT_TRACK -> SamsungProto.KEY_FF
            QuickAccessPrefs.MiniAction.OK -> SamsungProto.KEY_ENTER
            QuickAccessPrefs.MiniAction.BACK -> SamsungProto.KEY_RETURN
            QuickAccessPrefs.MiniAction.HOME -> SamsungProto.KEY_HOME
            QuickAccessPrefs.MiniAction.MENU -> SamsungProto.KEY_MENU
            QuickAccessPrefs.MiniAction.INPUT -> SamsungProto.KEY_SOURCE
            QuickAccessPrefs.MiniAction.UP -> SamsungProto.KEY_UP
            QuickAccessPrefs.MiniAction.DOWN -> SamsungProto.KEY_DOWN
            QuickAccessPrefs.MiniAction.LEFT -> SamsungProto.KEY_LEFT
            QuickAccessPrefs.MiniAction.RIGHT -> SamsungProto.KEY_RIGHT
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> return ActionOutcome(true, tv.name)
        }
        if (action == QuickAccessPrefs.MiniAction.POWER) {
            val res = if (isActive) samsung.togglePower(fullPowerOff = false)
            else samsung.togglePowerOnTarget(tv.ip, tv.clientKey, tv.mac)
            return when (res) {
                is SamsungTvClient.Result.Success -> ActionOutcome(true, tv.name)
                is SamsungTvClient.Result.Error -> ActionOutcome(false, tv.name, res.message)
            }
        }
        // Reuse the warm persistent WebSocket for both active and pinned Samsung TVs
        val first = samsung.sendKey(key)
        val res = if (first is SamsungTvClient.Result.Error) {
            SamsungTvClient.resetConnection()
            samsung.sendKey(key)
        } else first
        return when (res) {
            is SamsungTvClient.Result.Success -> ActionOutcome(true, tv.name)
            is SamsungTvClient.Result.Error -> ActionOutcome(false, tv.name, res.message)
        }
    }

    private fun executeAndroidTv(
        context: Context,
        tv: TvStore.Tv,
        isActive: Boolean,
        action: QuickAccessPrefs.MiniAction,
    ): ActionOutcome {
        val keyCode = when (action) {
            QuickAccessPrefs.MiniAction.POWER -> ShieldProto.KEYCODE_POWER
            QuickAccessPrefs.MiniAction.MUTE -> ShieldProto.KEYCODE_VOLUME_MUTE
            QuickAccessPrefs.MiniAction.VOL_UP -> ShieldProto.KEYCODE_VOLUME_UP
            QuickAccessPrefs.MiniAction.VOL_DOWN -> ShieldProto.KEYCODE_VOLUME_DOWN
            QuickAccessPrefs.MiniAction.PREV_TRACK -> ShieldProto.KEYCODE_MEDIA_REWIND
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> ShieldProto.KEYCODE_MEDIA_PLAY_PAUSE
            QuickAccessPrefs.MiniAction.NEXT_TRACK -> ShieldProto.KEYCODE_MEDIA_FAST_FORWARD
            QuickAccessPrefs.MiniAction.OK -> ShieldProto.KEYCODE_DPAD_CENTER
            QuickAccessPrefs.MiniAction.BACK -> ShieldProto.KEYCODE_BACK
            QuickAccessPrefs.MiniAction.HOME -> ShieldProto.KEYCODE_HOME
            QuickAccessPrefs.MiniAction.MENU -> ShieldProto.KEYCODE_SETTINGS
            QuickAccessPrefs.MiniAction.INPUT -> ShieldProto.KEYCODE_TV_INPUT
            QuickAccessPrefs.MiniAction.UP -> ShieldProto.KEYCODE_DPAD_UP
            QuickAccessPrefs.MiniAction.DOWN -> ShieldProto.KEYCODE_DPAD_DOWN
            QuickAccessPrefs.MiniAction.LEFT -> ShieldProto.KEYCODE_DPAD_LEFT
            QuickAccessPrefs.MiniAction.RIGHT -> ShieldProto.KEYCODE_DPAD_RIGHT
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> return ActionOutcome(true, tv.name)
        }
        // Reuse the warm persistent mTLS session for both active and pinned Shield/Android TVs
        val shield = if (isActive) ShieldClient(context) else ShieldClient(context, pinnedTarget = tv)
        if (action == QuickAccessPrefs.MiniAction.MENU && TvStore.isShield(tv)) {
            val ok = shield.pressSettings() is WebOsClient.Result.Success || shield.openSettingsOnTarget(tv)
            return if (ok) ActionOutcome(true, tv.name) else ActionOutcome(false, tv.name, "Could not reach ${tv.name}")
        }
        val isPower = action == QuickAccessPrefs.MiniAction.POWER
        if (isPower && tv.mac.isNotBlank()) {
            runCatching { com.nic.lgpower.core.WakeOnLan.send(context, tv.ip, tv.mac) }
        }
        val first = shield.sendKey(keyCode)
        if (first is WebOsClient.Result.Success) return ActionOutcome(true, tv.name)
        if (first is WebOsClient.Result.NeedsPairing) {
            return ActionOutcome(false, tv.name, "Re-pair ${tv.name} in app")
        }
        // Fall back to retry-enabled one-shot TLS (handles sleeping/waking Shield cleanly)
        val fallbackOk = shield.sendKeyToTarget(
            tv.ip,
            keyCode,
            timeoutMs = if (isPower) 4_000 else 2_800,
            mac = tv.mac,
            isPower = isPower,
        )
        return if (fallbackOk) ActionOutcome(true, tv.name)
        else ActionOutcome(false, tv.name, "Could not reach ${tv.name}")
    }

    private fun executeRoku(
        context: Context,
        tv: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
    ): ActionOutcome {
        val roku = RokuClient(context)
        val res = when (action) {
            QuickAccessPrefs.MiniAction.POWER -> roku.togglePower(tv.ip, tv.mac)
            QuickAccessPrefs.MiniAction.MUTE -> roku.pressKey(RokuProto.KEY_VOLUME_MUTE, tv.ip)
            QuickAccessPrefs.MiniAction.VOL_UP -> roku.pressKey(RokuProto.KEY_VOLUME_UP, tv.ip)
            QuickAccessPrefs.MiniAction.VOL_DOWN -> roku.pressKey(RokuProto.KEY_VOLUME_DOWN, tv.ip)
            QuickAccessPrefs.MiniAction.PREV_TRACK -> roku.pressKey(RokuProto.KEY_REV, tv.ip)
            QuickAccessPrefs.MiniAction.PLAY_PAUSE -> roku.pressKey(RokuProto.KEY_PLAY, tv.ip)
            QuickAccessPrefs.MiniAction.NEXT_TRACK -> roku.pressKey(RokuProto.KEY_FWD, tv.ip)
            QuickAccessPrefs.MiniAction.OK -> roku.pressKey(RokuProto.KEY_SELECT, tv.ip)
            QuickAccessPrefs.MiniAction.BACK -> roku.pressKey(RokuProto.KEY_BACK, tv.ip)
            QuickAccessPrefs.MiniAction.HOME -> roku.pressKey(RokuProto.KEY_HOME, tv.ip)
            QuickAccessPrefs.MiniAction.MENU -> roku.pressKey(RokuProto.KEY_INFO, tv.ip)
            QuickAccessPrefs.MiniAction.INPUT -> roku.pressKey(RokuProto.KEY_HOME, tv.ip)
            QuickAccessPrefs.MiniAction.UP -> roku.pressKey(RokuProto.KEY_UP, tv.ip)
            QuickAccessPrefs.MiniAction.DOWN -> roku.pressKey(RokuProto.KEY_DOWN, tv.ip)
            QuickAccessPrefs.MiniAction.LEFT -> roku.pressKey(RokuProto.KEY_LEFT, tv.ip)
            QuickAccessPrefs.MiniAction.RIGHT -> roku.pressKey(RokuProto.KEY_RIGHT, tv.ip)
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> WebOsClient.Result.Success
        }
        return when (res) {
            is WebOsClient.Result.Success -> ActionOutcome(true, tv.name)
            is WebOsClient.Result.NeedsPairing -> ActionOutcome(false, tv.name, "Enable ECP on ${tv.name}")
            is WebOsClient.Result.Error -> ActionOutcome(false, tv.name, res.message)
        }
    }

    private fun executeWifiPc(
        context: Context,
        pc: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        budgetMs: Long = 0L,
    ): ActionOutcome {
        val connectTimeout = if (budgetMs > 0L) minOf(2_200L, budgetMs) else 2_200L
        if (action == QuickAccessPrefs.MiniAction.POWER) {
            val powerTimeout = if (budgetMs > 0L) minOf(1_500L, budgetMs) else 1_500L
            val wifi = ensureWifiPcConnected(context, pc, timeoutMs = powerTimeout)
            if (wifi != null) {
                wifi.sendSystemAction(WifiPcProto.SYS_SLEEP)
                wifi.flushPendingActions(600L)
                return ActionOutcome(true, pc.name)
            }
            if (macList(pc.mac).isNotEmpty()) {
                WebOsClient(context).sendWakeOnLanTo(pc.ip, pc.mac)
                return ActionOutcome(true, pc.name)
            }
            return ActionOutcome(false, pc.name, "${pc.name} is not connected")
        }
        val wifi = ensureWifiPcConnected(context, pc, timeoutMs = connectTimeout)
            ?: return ActionOutcome(false, pc.name, "${pc.name} is not connected")
        val out = executePcSinkAction(wifi, pc.name, action)
        wifi.flushPendingActions(600L)
        return out
    }

    private fun btFailureMessage(context: Context, pc: TvStore.Tv): String {
        val bt = BluetoothHidClient.getInstance(context.applicationContext)
        return when (bt.state()) {
            BluetoothHidClient.State.BluetoothOff -> "Bluetooth is off"
            BluetoothHidClient.State.NeedsPermission -> "Bluetooth permission required — open TV Power"
            is BluetoothHidClient.State.NotPaired -> "${pc.name} is not paired over Bluetooth"
            else -> "${pc.name} Bluetooth not connected"
        }
    }

    private fun runVerifiedBtSend(
        context: Context,
        pc: TvStore.Tv,
        connectTimeoutMs: Long,
        dispatch: (BluetoothHidClient) -> Unit,
    ): ActionOutcome {
        repeat(2) { attempt ->
            val timeout = if (attempt == 0) connectTimeoutMs else 2_500L
            val bt = ensureBluetoothPcConnected(context, pc, timeoutMs = timeout)
                ?: return ActionOutcome(false, pc.name, btFailureMessage(context, pc))
            bt.awaitHostSettleIfJustConnected(420L)
            bt.wakeLink()
            bt.beginSendBatch()
            dispatch(bt)
            if (bt.flushPendingActions(700L)) {
                return ActionOutcome(true, pc.name)
            }
            if (attempt == 0) {
                bt.forceReconnect(pc.ip)
            }
        }
        return ActionOutcome(false, pc.name, "Could not send command to ${pc.name}")
    }

    private fun executeBtPc(
        context: Context,
        pc: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        budgetMs: Long = 0L,
    ): ActionOutcome {
        if (action == QuickAccessPrefs.MiniAction.POWER) {
            return ActionOutcome(false, pc.name, "${pc.name} does not support Power over Bluetooth")
        }
        val connectTimeout = if (budgetMs > 0L) minOf(4_500L, budgetMs) else 5_000L
        return runVerifiedBtSend(context, pc, connectTimeout) { bt ->
            executePcSinkAction(bt, pc.name, action)
        }
    }

    private fun executePcSinkAction(
        sink: com.nic.lgpower.devices.pc.PcInputSink,
        pcName: String,
        action: QuickAccessPrefs.MiniAction,
    ): ActionOutcome {
        when (action) {
            QuickAccessPrefs.MiniAction.MUTE ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_MUTE))
            QuickAccessPrefs.MiniAction.VOL_UP ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_UP))
            QuickAccessPrefs.MiniAction.VOL_DOWN ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_DOWN))
            QuickAccessPrefs.MiniAction.PREV_TRACK ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PREV_TRACK))
            QuickAccessPrefs.MiniAction.PLAY_PAUSE ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PLAY_PAUSE))
            QuickAccessPrefs.MiniAction.NEXT_TRACK ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_NEXT_TRACK))
            QuickAccessPrefs.MiniAction.OK -> sink.sendKeyTap(HidProtocol.KEY_ENTER)
            QuickAccessPrefs.MiniAction.BACK -> sink.sendKeyTap(HidProtocol.KEY_ESC)
            QuickAccessPrefs.MiniAction.HOME -> sink.sendKeyTap(HidProtocol.KEY_HOME)
            QuickAccessPrefs.MiniAction.MENU,
            QuickAccessPrefs.MiniAction.INPUT -> sink.sendKeyTap(HidProtocol.KEY_MENU)
            QuickAccessPrefs.MiniAction.UP -> sink.sendKeyTap(HidProtocol.KEY_UP)
            QuickAccessPrefs.MiniAction.DOWN -> sink.sendKeyTap(HidProtocol.KEY_DOWN)
            QuickAccessPrefs.MiniAction.LEFT -> sink.sendKeyTap(HidProtocol.KEY_LEFT)
            QuickAccessPrefs.MiniAction.RIGHT -> sink.sendKeyTap(HidProtocol.KEY_RIGHT)
            QuickAccessPrefs.MiniAction.POWER,
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> Unit
        }
        return ActionOutcome(true, pcName)
    }

    /**
     * Unified headless app launcher shared by home-screen widgets and [QuickPadActivity].
     * Never mutates active device prefs when targeting a pinned device.
     */
    fun executeLaunchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String = "",
    ): ActionOutcome {
        val appCtx = context.applicationContext
        HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)
        try {
            val isActive = target.id == TvStore.activeId(prefs)
            val label = appTitle.ifBlank { appId }
            val err: String? = when {
                TvStore.isWifiPc(target) -> {
                    val wifi = ensureWifiPcConnected(appCtx, target)
                    if (wifi != null) {
                        wifi.launchApp(appId)
                        wifi.flushPendingActions(600L)
                        null
                    } else "${target.name} is not connected"
                }
                TvStore.isRoku(target) -> {
                    val res = RokuClient(appCtx).launchApp(appId, target.ip)
                    when (res) {
                        WebOsClient.Result.Success -> null
                        WebOsClient.Result.NeedsPairing -> "Accept pairing on ${target.name}"
                        is WebOsClient.Result.Error -> res.message.ifBlank { "Could not launch $label" }
                    }
                }
                TvStore.isSamsung(target) -> {
                    val samsung = if (isActive) SamsungTvClient(appCtx) else SamsungTvClient(appCtx, pinnedTarget = target)
                    val res = samsung.launchApp(appId)
                    if (res is SamsungTvClient.Result.Error) "Error launching $label: ${res.message}" else null
                }
                TvStore.isAndroidTvFamily(target) -> {
                    val shield = if (isActive) ShieldClient(appCtx) else ShieldClient(appCtx, pinnedTarget = target)
                    val res = shield.launchApp(appId)
                    when (res) {
                        WebOsClient.Result.Success -> null
                        WebOsClient.Result.NeedsPairing -> "Pair ${target.name} in the app"
                        is WebOsClient.Result.Error -> res.message.ifBlank { "Could not launch $label" }
                    }
                }
                TvStore.isLgTv(target) -> {
                    val client = if (isActive) WebOsClient(appCtx) else WebOsClient(appCtx, pinnedTarget = target)
                    val res = runActiveLgWithRetry(client) { client.launchApp(appId) }
                    when (res) {
                        WebOsClient.Result.Success -> null
                        WebOsClient.Result.NeedsPairing -> "Accept pairing on ${target.name}"
                        is WebOsClient.Result.Error -> res.message.ifBlank { "Could not launch $label" }
                    }
                }
                else -> "App launching isn't supported on ${target.name}"
            }
            if (err == null && !TvStore.isBtPc(target)) {
                HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
            }
            WidgetConnectionStatus.recordResult(appCtx, target.id, connected = (err == null))
            return ActionOutcome(err == null, target.name, err)
        } finally {
            HeadlessIdleReaper.onBackgroundCommandFinished(appCtx)
        }
    }

    /**
     * Executes any saved PC key shortcut or system action (e.g. `Alt+Tab`, `Win+D`, `action:lock`,
     * `action:wol`) on the target Wi-Fi or Bluetooth PC from widgets or [QuickPadActivity].
     */
    fun executePcShortcut(
        context: Context,
        prefs: SharedPreferences,
        configuredTargetId: String,
        spec: String,
        shortcutLabel: String = "",
    ): ActionOutcome {
        val appCtx = context.applicationContext
        HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)
        try {
            val target = QuickAccessPrefs.resolveControllableDevice(prefs, configuredTargetId)
                ?: return ActionOutcome(false, message = "No PC device saved")
            if (!TvStore.isPc(target)) {
                return ActionOutcome(false, target.name, "Key shortcuts are only supported on PC devices")
            }
            val sys = PcShortcutStore.SystemAction.fromSpec(spec)
            if (sys == PcShortcutStore.SystemAction.WAKE_ON_LAN) {
                if (macList(target.mac).isEmpty()) {
                    return ActionOutcome(false, target.name, "No MAC address saved for ${target.name}")
                }
                com.nic.lgpower.core.WakeOnLan.send(appCtx, target.ip, target.mac)
                return ActionOutcome(true, target.name)
            }
            val isWifi = TvStore.isWifiPc(target)
            if (isWifi) {
                val wifi = ensureWifiPcConnected(appCtx, target)
                if (wifi == null) {
                    WidgetConnectionStatus.recordResult(appCtx, target.id, connected = false)
                    return ActionOutcome(false, target.name, "${target.name} is not connected")
                }
                if (sys != null) {
                    val wireId = sys.wireId
                    val handled = wireId != null && wifi.sendSystemAction(wireId)
                    if (!handled) {
                        val fb = sys.btFallbackSpec?.let { HidProtocol.parseShortcut(it) }
                        if (fb != null) {
                            wifi.sendShortcut(fb)
                        } else {
                            return ActionOutcome(false, target.name, "${sys.label} requires Wi-Fi PC Server")
                        }
                    }
                    wifi.flushPendingActions(600L)
                    HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
                    WidgetConnectionStatus.recordResult(appCtx, target.id, connected = true)
                    return ActionOutcome(true, target.name)
                }
                val parsed = HidProtocol.parseShortcut(spec)
                    ?: return ActionOutcome(false, target.name, "Invalid shortcut ${shortcutLabel.ifBlank { spec }}")
                wifi.sendShortcut(parsed)
                wifi.flushPendingActions(600L)
                HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
                WidgetConnectionStatus.recordResult(appCtx, target.id, connected = true)
                return ActionOutcome(true, target.name)
            }

            // Bluetooth PC path: validate shortcut before connecting and verify HID report delivery
            val btShortcut: HidProtocol.ParsedShortcut = if (sys != null) {
                sys.btFallbackSpec?.let { HidProtocol.parseShortcut(it) }
                    ?: return ActionOutcome(false, target.name, "${sys.label} requires Wi-Fi PC Server")
            } else {
                HidProtocol.parseShortcut(spec)
                    ?: return ActionOutcome(false, target.name, "Invalid shortcut ${shortcutLabel.ifBlank { spec }}")
            }
            val outcome = runVerifiedBtSend(appCtx, target, connectTimeoutMs = 5_000L) { bt ->
                bt.sendShortcut(btShortcut)
            }
            WidgetConnectionStatus.recordResult(appCtx, target.id, connected = outcome.ok)
            return outcome
        } finally {
            HeadlessIdleReaper.onBackgroundCommandFinished(appCtx)
        }
    }

    // ── Smart Lights shared query & parallel broadcast ──────────────────────

    internal fun resolveLightBulbs(
        prefs: SharedPreferences,
        profileId: String,
        groupId: String,
    ): Pair<String, List<SmartDevice>> {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        val profile = profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull()
            ?: return "Smart Lights" to emptyList()
        val all = SmartHomeStore.loadDevices(prefs, profile.id)
        if (groupId.isBlank()) return profile.name to all
        val group = SmartHomeStore.loadGroups(prefs, profile.id).firstOrNull { it.id == groupId }
            ?: return profile.name to all
        val byId = all.associateBy { it.id }
        return group.name to group.deviceIds.mapNotNull { byId[it] }
    }

    internal fun queryBulbsAnyOn(
        context: Context,
        bulbs: List<SmartDevice>,
        timeoutMs: Long = 1_600L,
    ): Boolean? {
        if (bulbs.isEmpty()) return null
        val appCtx = context.applicationContext
        YeelightDriver.bindContext(appCtx)
        val anyOn = AtomicBoolean(false)
        val anyAnswered = AtomicBoolean(false)
        val latch = CountDownLatch(bulbs.size)
        bulbs.forEach { bulb ->
            AppExecutors.io {
                try {
                    val st = SmartDriverRegistry.byId(bulb.driverId)?.fetchState(bulb)
                    if (st != null && st.online) {
                        anyAnswered.set(true)
                        if (st.isOn) anyOn.set(true)
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        HeadlessIdleReaper.touchBackgroundActivity(appCtx)
        return if (anyAnswered.get()) anyOn.get() else null
    }

    internal fun broadcastSmartCommand(
        context: Context,
        bulbs: List<SmartDevice>,
        command: SmartCommand,
        timeoutMs: Long = 2_000L,
    ): Boolean {
        if (bulbs.isEmpty()) return false
        val appCtx = context.applicationContext
        YeelightDriver.bindContext(appCtx)
        val okCount = AtomicInteger(0)
        val latch = CountDownLatch(bulbs.size)
        bulbs.forEach { bulb ->
            AppExecutors.io {
                try {
                    if (SmartDriverRegistry.byId(bulb.driverId)?.sendCommand(bulb, command) == true) {
                        okCount.incrementAndGet()
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        HeadlessIdleReaper.touchBackgroundActivity(appCtx)
        return okCount.get() > 0
    }
}
