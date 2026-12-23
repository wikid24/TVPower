package com.nic.lgpower.devices.pc

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceApp
import com.nic.lgpower.core.DeviceShortcutCodec
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.WakeOnLan
import com.nic.lgpower.core.network.macList
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

/**
 * [RemoteDriver] implementation for Wi-Fi PCs running `tvpower-server`.
 */
object WifiPcDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_WIFI_PC)

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: QuickAccessPrefs.MiniAction,
        deadlineMs: Long,
    ): QuickActionExecutor.ActionOutcome {
        when (action) {
            QuickAccessPrefs.MiniAction.OPEN_PAD,
            QuickAccessPrefs.MiniAction.KEYBOARD,
            QuickAccessPrefs.MiniAction.KEY_SHORTCUTS,
            QuickAccessPrefs.MiniAction.APP_SHORTCUTS ->
                return QuickActionExecutor.ActionOutcome(true, target.name)
            else -> Unit
        }
        val budgetMs = if (deadlineMs > 0L) (deadlineMs - System.currentTimeMillis()).coerceIn(800L, 4_000L) else 0L
        val connectTimeout = if (budgetMs > 0L) minOf(2_200L, budgetMs) else 2_200L
        if (action == QuickAccessPrefs.MiniAction.POWER) {
            val powerTimeout = if (budgetMs > 0L) minOf(1_500L, budgetMs) else 1_500L
            val wifi = QuickActionExecutor.ensureWifiPcConnected(context, target, timeoutMs = powerTimeout)
            if (wifi != null) {
                wifi.sendSystemAction(WifiPcProto.SYS_SLEEP)
                val flushed = wifi.flushPendingActions(600L)
                return if (flushed) QuickActionExecutor.ActionOutcome(true, target.name)
                else QuickActionExecutor.ActionOutcome(false, target.name, "Could not send sleep command to ${target.name}")
            }
            if (macList(target.mac).isNotEmpty()) {
                val wolOk = WakeOnLan.send(context, target.ip, target.mac)
                return if (wolOk) QuickActionExecutor.ActionOutcome(true, target.name, wolSent = true)
                else QuickActionExecutor.ActionOutcome(false, target.name, "Invalid MAC address for ${target.name}")
            }
            return QuickActionExecutor.ActionOutcome(false, target.name, "${target.name} is not connected")
        }
        val wifi = QuickActionExecutor.ensureWifiPcConnected(context, target, timeoutMs = connectTimeout)
            ?: return QuickActionExecutor.ActionOutcome(false, target.name, "${target.name} is not connected")
        val out = QuickActionExecutor.executePcSinkAction(wifi, target.name, action)
        val flushed = wifi.flushPendingActions(600L)
        return if (flushed) out
        else QuickActionExecutor.ActionOutcome(false, target.name, "Could not send command to ${target.name}")
    }

    override fun launchApp(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        appId: String,
        appTitle: String,
    ): QuickActionExecutor.ActionOutcome {
        val wifi = QuickActionExecutor.ensureWifiPcConnected(context, target)
            ?: return QuickActionExecutor.ActionOutcome(false, target.name, "${target.name} is not connected")
        wifi.launchApp(appId)
        val flushed = wifi.flushPendingActions(600L)
        return if (flushed) QuickActionExecutor.ActionOutcome(true, target.name)
        else QuickActionExecutor.ActionOutcome(false, target.name, "Could not launch app on ${target.name}")
    }

    override fun loadShortcuts(context: Context, target: TvStore.Tv): List<DeviceApp> {
        val prefs = AppPrefs.get(context)
        val raw = prefs.getString(TvStore.shortcutsKeyFor(target.id), null) ?: return emptyList()
        return DeviceShortcutCodec.parse(raw)
    }

    override fun disconnectIdle(context: Context) {
        WifiPcClient.peekInstance()?.disconnect()
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean =
        WifiPcClient.peekInstance()?.isConnectedTo(target.ip) == true

    override fun probePorts(target: TvStore.Tv): IntArray = intArrayOf(WifiPcProto.TCP_PORT)
}
