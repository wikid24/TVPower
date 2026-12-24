package com.nic.lgpower.devices.pc

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.RemoteAction
import com.nic.lgpower.devices.RemoteDriver

/**
 * [RemoteDriver] implementation for Bluetooth Classic HID PCs.
 */
object BluetoothPcDriver : RemoteDriver {

    override val supportedTypes: Set<String> = setOf(TvStore.TYPE_BT_PC)

    /** Optional app-level hook indicating a foreground service is holding the BT HID session. */
    @Volatile
    var isExternalSessionHeld: () -> Boolean = { false }

    override fun executeAction(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        action: RemoteAction,
        deadlineMs: Long,
    ): ActionOutcome {
        when (action) {
            RemoteAction.OPEN_PAD,
            RemoteAction.KEYBOARD,
            RemoteAction.KEY_SHORTCUTS,
            RemoteAction.APP_SHORTCUTS ->
                return ActionOutcome(true, target.name)
            RemoteAction.POWER ->
                return ActionOutcome(false, target.name, "${target.name} does not support Power over Bluetooth")
            else -> Unit
        }
        val budgetMs = if (deadlineMs > 0L) (deadlineMs - System.currentTimeMillis()).coerceIn(800L, 4_500L) else 0L
        val connectTimeout = if (budgetMs > 0L) minOf(4_500L, budgetMs) else 5_000L
        return PcDriverHelpers.runVerifiedBtSend(context, target, connectTimeout) { bt ->
            PcDriverHelpers.executePcSinkAction(bt, target.name, action)
        }
    }

    override fun disconnectIdle(context: Context) {
        if (BluetoothHidClient.isSupported() && !isExternalSessionHeld()) {
            BluetoothHidClient.peekInstance()?.cancelPendingConnection()
        }
    }

    override fun hasLiveSession(context: Context, target: TvStore.Tv): Boolean {
        if (!BluetoothHidClient.isSupported() || !BluetoothHidClient.hasConnectPermission(context)) return false
        val bt = BluetoothHidClient.peekInstance() ?: return false
        return bt.isBluetoothEnabled() && bt.isLiveConnectedTo(target.bluetoothAddress)
    }
}
