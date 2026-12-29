package com.nic.lgpower.quickaccess

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.core.network.WakeOnLan
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.common.TvHdmiLink
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.HidProtocol
import com.nic.lgpower.devices.pc.PcDriverHelpers
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.smarthome.SmartCommand
import com.nic.lgpower.devices.smarthome.SmartDevice
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.ui.localizedLabel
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
        val isVolumeAction = action == QuickAccessPrefs.MiniAction.VOL_UP ||
            action == QuickAccessPrefs.MiniAction.VOL_DOWN ||
            action == QuickAccessPrefs.MiniAction.MUTE
        val effectiveTarget = if (isVolumeAction) {
            com.nic.lgpower.devices.common.VolumeTargetLink.resolveTarget(prefs, target)
        } else {
            target
        }
        val volumeRedirected = effectiveTarget.id != target.id
        if (com.nic.lgpower.core.DemoMode.isDemoDevice(effectiveTarget)) {
            WidgetConnectionStatus.recordResult(context.applicationContext, effectiveTarget.id, connected = true)
            return ActionOutcome(true, effectiveTarget.name)
        }
        val appCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(context)
        HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)
        try {
            if (!volumeRedirected) {
                TvHdmiLink.maybeTriggerAutoSwitch(appCtx, prefs, target.id, fromHeadless = true)
            }
            val driver = RemoteDriverRegistry.forDevice(effectiveTarget)
            val outcome = driver?.executeAction(appCtx, prefs, effectiveTarget, action.toRemoteAction(), deadlineMs)
                ?: ActionOutcome(false, effectiveTarget.name, appCtx.getString(com.nic.lgpower.R.string.qa_err_unsupported_device))
            // Blind UDP Wake-on-LAN doesn't prove LAN reachability — don't poison home fingerprints or force dot green.
            if (!outcome.wolSent) {
                if (outcome.ok && !TvStore.isBtPc(effectiveTarget)) {
                    HomeNetworkDetector.recordHomeNetwork(appCtx, prefs)
                }
                WidgetConnectionStatus.recordResult(appCtx, effectiveTarget.id, connected = outcome.ok)
            }
            return outcome
        } finally {
            HeadlessIdleReaper.onBackgroundCommandFinished(appCtx)
        }
    }

    internal fun runActiveLgWithRetry(
        client: com.nic.lgpower.devices.webos.WebOsClient,
        send: () -> com.nic.lgpower.core.CommandResult,
    ): com.nic.lgpower.core.CommandResult =
        com.nic.lgpower.devices.webos.WebOsDriver.runWithRetry(client, send)

    internal fun ensureWifiPcConnected(
        context: Context,
        pc: TvStore.Tv,
        timeoutMs: Long = 2_200L,
    ): WifiPcClient? = PcDriverHelpers.ensureWifiPcConnected(context, pc, timeoutMs)

    internal fun runVerifiedBtSend(
        context: Context,
        pc: TvStore.Tv,
        connectTimeoutMs: Long,
        dispatch: (BluetoothHidClient) -> Unit,
    ): ActionOutcome = PcDriverHelpers.runVerifiedBtSend(context, pc, connectTimeoutMs, dispatch)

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
        val appCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(context)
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
        val appCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(context)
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
            if (sys == PcShortcutStore.SystemAction.SHARE || sys == PcShortcutStore.SystemAction.SEND_FILES) {
                return ActionOutcome(
                    false,
                    target.name,
                    appCtx.getString(
                        com.nic.lgpower.R.string.qa_err_open_app_for_sharing_fmt,
                        sys.localizedLabel(appCtx),
                    ),
                )
            }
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
                            return ActionOutcome(
                                false,
                                target.name,
                                appCtx.getString(
                                    com.nic.lgpower.R.string.qa_err_requires_wifi_pc_fmt,
                                    sys.localizedLabel(appCtx),
                                ),
                            )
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
                    ?: return ActionOutcome(
                        false,
                        target.name,
                        appCtx.getString(
                            com.nic.lgpower.R.string.qa_err_requires_wifi_pc_fmt,
                            sys.localizedLabel(appCtx),
                        ),
                    )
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
        SmartDriverRegistry.bindContext(appCtx)
        val anyOn = AtomicBoolean(false)
        val anyAnswered = AtomicBoolean(false)
        val byDriver = bulbs.groupBy { it.driverId }
        val latch = CountDownLatch(bulbs.size)
        for ((driverId, groupBulbs) in byDriver) {
            val driver = SmartDriverRegistry.byId(driverId)
            if (driver != null && groupBulbs.size > 1) {
                AppExecutors.io {
                    val batch = runCatching { driver.fetchStatesBatch(groupBulbs) }.getOrNull()
                    if (batch != null) {
                        for (bulb in groupBulbs) {
                            val st = batch[bulb.id]
                            if (st != null && st.online) {
                                anyAnswered.set(true)
                                if (st.isOn) anyOn.set(true)
                            }
                            latch.countDown()
                        }
                    } else {
                        for (bulb in groupBulbs) {
                            AppExecutors.io {
                                try {
                                    val st = runCatching { driver.fetchState(bulb) }.getOrNull()
                                    if (st != null && st.online) {
                                        anyAnswered.set(true)
                                        if (st.isOn) anyOn.set(true)
                                    }
                                } finally {
                                    latch.countDown()
                                }
                            }
                        }
                    }
                }
            } else {
                for (bulb in groupBulbs) {
                    AppExecutors.io {
                        try {
                            val st = runCatching { driver?.fetchState(bulb) }.getOrNull()
                            if (st != null && st.online) {
                                anyAnswered.set(true)
                                if (st.isOn) anyOn.set(true)
                            }
                        } finally {
                            latch.countDown()
                        }
                    }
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
        SmartDriverRegistry.bindContext(appCtx)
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
