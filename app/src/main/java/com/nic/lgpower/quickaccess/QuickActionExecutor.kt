package com.nic.lgpower.quickaccess

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.core.network.WakeOnLan
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.TvHdmiLink
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcInputSink
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.smarthome.SmartCommand
import com.nic.lgpower.devices.smarthome.SmartDevice
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.smarthome.YeelightDriver
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.ui.widgets.WidgetConnectionStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unified headless command executor shared by the optional Lock Screen Remote and
 * Home-Screen Widgets.
 *
 * Always runs on a worker thread, delegates device-specific protocols through
 * [RemoteDriverRegistry], never mutates [TvStore]'s active device prefs when targeting
 * a pinned device, and notifies [HeadlessIdleReaper] after every background command so idle
 * sockets and keepalive ping timers are torn down automatically after 8 seconds of inactivity.
 */
object QuickActionExecutor {

    data class ActionOutcome(
        val ok: Boolean,
        val deviceName: String? = null,
        val message: String? = null,
        val wolSent: Boolean = false,
    )

    fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        configuredTargetId: String,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long = 0L,
    ): ActionOutcome {
        val target = QuickAccessPrefs.resolveControllableDevice(prefs, configuredTargetId)
            ?: return ActionOutcome(false, message = context.getString(com.nic.lgpower.R.string.quickpad_no_device))
        return executeActionForTarget(context, prefs, target, action, deadlineMs)
    }

    internal fun executeActionForTarget(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long = 0L,
    ): ActionOutcome {
        if (com.nic.lgpower.core.DemoMode.isDemoDevice(target)) {
            WidgetConnectionStatus.recordResult(context.applicationContext, target.id, connected = true)
            return ActionOutcome(true, target.name)
        }
        val appCtx = context.applicationContext
        HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)
        try {
            TvHdmiLink.maybeTriggerAutoSwitch(appCtx, prefs, target.id, fromHeadless = true)
            val driver = RemoteDriverRegistry.forDevice(target)
            val outcome = driver?.executeAction(appCtx, prefs, target, action, deadlineMs)
                ?: ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_unsupported_device))
            // Blind UDP Wake-on-LAN doesn't prove LAN reachability — don't poison home fingerprints or force dot green.
            if (!outcome.wolSent) {
                if (outcome.ok && !TvStore.isBtPc(target)) {
                    HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
                }
                WidgetConnectionStatus.recordResult(appCtx, target.id, connected = outcome.ok)
            }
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
        val addr = pc.bluetoothAddress
        if (addr.isBlank() || !BluetoothHidClient.isSupported() || !BluetoothHidClient.hasConnectPermission(appCtx)) {
            return null
        }
        val bt = BluetoothHidClient.getInstance(appCtx)
        if (bt.isLiveConnectedTo(addr)) return bt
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

    private fun btFailureMessage(context: Context, pc: TvStore.Tv): String {
        if (!BluetoothHidClient.isSupported()) return context.getString(com.nic.lgpower.R.string.qa_err_bt_android9)
        val bt = BluetoothHidClient.peekInstance() ?: BluetoothHidClient.getInstance(context.applicationContext)
        return when (bt.state()) {
            BluetoothHidClient.State.BluetoothOff -> context.getString(com.nic.lgpower.R.string.quickpad_bt_off)
            BluetoothHidClient.State.NeedsPermission -> context.getString(com.nic.lgpower.R.string.qa_err_bt_permission)
            is BluetoothHidClient.State.NotPaired -> context.getString(com.nic.lgpower.R.string.qa_err_bt_not_paired_fmt, pc.name)
            else -> context.getString(com.nic.lgpower.R.string.qa_err_bt_not_connected_fmt, pc.name)
        }
    }

    internal fun runVerifiedBtSend(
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
                bt.forceReconnect(pc.bluetoothAddress)
            }
        }
        return ActionOutcome(false, pc.name, context.getString(com.nic.lgpower.R.string.qa_err_send_failed_fmt, pc.name))
    }

    internal fun executePcSinkAction(
        sink: PcInputSink,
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
            else -> Unit
        }
        return ActionOutcome(true, pcName)
    }

    /**
     * Unified headless app launcher shared by home-screen widgets and [com.nic.lgpower.ui.quickpad.QuickPadActivity].
     * Never mutates active device prefs when targeting a pinned device.
     */
    fun executeLaunchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String = "",
    ): ActionOutcome {
        if (com.nic.lgpower.core.DemoMode.isDemoDevice(target)) {
            WidgetConnectionStatus.recordResult(context.applicationContext, target.id, connected = true)
            return ActionOutcome(true, target.name)
        }
        val appCtx = context.applicationContext
        HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)
        try {
            TvHdmiLink.maybeTriggerAutoSwitch(appCtx, prefs, target.id, fromHeadless = true)
            val driver = RemoteDriverRegistry.forDevice(target)
            val outcome = driver?.launchApp(appCtx, prefs, target, appId, appTitle)
                ?: ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_apps_unsupported_fmt, target.name))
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
     * Executes any saved PC key shortcut or system action (e.g. `Alt+Tab`, `Win+D`, `action:lock`,
     * `action:wol`) on the target Wi-Fi or Bluetooth PC from widgets or [com.nic.lgpower.ui.quickpad.QuickPadActivity].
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
                ?: return ActionOutcome(false, message = appCtx.getString(com.nic.lgpower.R.string.qa_err_no_pc_saved))
            if (!TvStore.isPc(target)) {
                return ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_shortcuts_pc_only))
            }
            val sys = PcShortcutStore.SystemAction.fromSpec(spec)
            val isPowerDownAction = sys == PcShortcutStore.SystemAction.LOCK ||
                sys == PcShortcutStore.SystemAction.SLEEP ||
                sys == PcShortcutStore.SystemAction.MONITOR_OFF ||
                sys == PcShortcutStore.SystemAction.SHUTDOWN
            if (!isPowerDownAction) {
                TvHdmiLink.maybeTriggerAutoSwitch(appCtx, prefs, target.id, fromHeadless = true)
            }
            if (sys == PcShortcutStore.SystemAction.WAKE_ON_LAN) {
                if (macList(target.mac).isEmpty()) {
                    return ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_no_mac_fmt, target.name))
                }
                val sent = WakeOnLan.send(appCtx, target.ip, target.mac)
                return if (sent) ActionOutcome(true, target.name, wolSent = true)
                else ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_invalid_mac_fmt, target.name))
            }
            val isWifi = TvStore.isWifiPc(target)
            if (isWifi) {
                val wifi = ensureWifiPcConnected(appCtx, target)
                if (wifi == null) {
                    WidgetConnectionStatus.recordResult(appCtx, target.id, connected = false)
                    return ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.quickpad_device_not_connected_fmt, target.name))
                }
                if (sys != null) {
                    val wireId = sys.wireId
                    val handled = wireId != null && wifi.sendSystemAction(wireId)
                    if (!handled) {
                        val fb = sys.btFallbackSpec?.let { HidProtocol.parseShortcut(it) }
                        if (fb != null) {
                            wifi.sendShortcut(fb)
                        } else {
                            return ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_requires_wifi_pc_fmt, sys.label))
                        }
                    }
                    val flushed = wifi.flushPendingActions(600L)
                    if (flushed) HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
                    WidgetConnectionStatus.recordResult(appCtx, target.id, connected = flushed)
                    return if (flushed) ActionOutcome(true, target.name)
                    else ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_send_failed_fmt, target.name))
                }
                val parsed = HidProtocol.parseShortcut(spec)
                    ?: return ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_invalid_shortcut_fmt, shortcutLabel.ifBlank { spec }))
                wifi.sendShortcut(parsed)
                val flushed = wifi.flushPendingActions(600L)
                if (flushed) HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
                WidgetConnectionStatus.recordResult(appCtx, target.id, connected = flushed)
                return if (flushed) ActionOutcome(true, target.name)
                else ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_send_failed_fmt, target.name))
            }

            // Bluetooth PC path: validate shortcut before connecting and verify HID report delivery
            val btShortcut: HidProtocol.ParsedShortcut = if (sys != null) {
                sys.btFallbackSpec?.let { HidProtocol.parseShortcut(it) }
                    ?: return ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_requires_wifi_pc_fmt, sys.label))
            } else {
                HidProtocol.parseShortcut(spec)
                    ?: return ActionOutcome(false, target.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_invalid_shortcut_fmt, shortcutLabel.ifBlank { spec }))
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
            ?: return profile.name to emptyList()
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
                    val st = runCatching { SmartDriverRegistry.byId(bulb.driverId)?.fetchState(bulb) }.getOrNull()
                    if (st != null && st.online) {
                        anyAnswered.set(true)
                        if (st.isOn) anyOn.set(true)
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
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
                    val ok = runCatching {
                        SmartDriverRegistry.byId(bulb.driverId)?.sendCommand(bulb, command) == true
                    }.getOrDefault(false)
                    if (ok) okCount.incrementAndGet()
                } finally {
                    latch.countDown()
                }
            }
        }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        HeadlessIdleReaper.touchBackgroundActivity(appCtx)
        return okCount.get() > 0
    }
}
