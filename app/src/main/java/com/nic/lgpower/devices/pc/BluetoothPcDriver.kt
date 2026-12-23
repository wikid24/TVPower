package com.nic.lgpower.devices.pc

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.RemoteDriver
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.quickaccess.QuickActionExecutor

/**
 * [RemoteDriver] implementation for Bluetooth Classic HID PCs.
 */
object BluetoothPcDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_BT_PC)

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
            QuickAccessPrefs.MiniAction.POWER ->
                return QuickActionExecutor.ActionOutcome(false, target.name, "${target.name} does not support Power over Bluetooth")
            else -> Unit
        }
        val budgetMs = if (deadlineMs > 0L) (deadlineMs - System.currentTimeMillis()).coerceIn(800L, 4_500L) else 0L
        val connectTimeout = if (budgetMs > 0L) minOf(4_500L, budgetMs) else 5_000L
        return QuickActionExecutor.runVerifiedBtSend(context, target, connectTimeout) { bt ->
            QuickActionExecutor.executePcSinkAction(bt, target.name, action)
        }
    }

    override fun disconnectIdle(context: Context) {
        if (BluetoothHidClient.isSupported() &&
            !com.nic.lgpower.quickaccess.BluetoothWidgetService.isHoldingConnection()
        ) {
            BluetoothHidClient.peekInstance()?.cancelPendingConnection()
        }
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean {
        if (!BluetoothHidClient.isSupported() || !BluetoothHidClient.hasConnectPermission(context)) return false
        val bt = BluetoothHidClient.peekInstance() ?: return false
        return bt.isBluetoothEnabled() && bt.isLiveConnectedTo(target.bluetoothAddress)
    }
}
