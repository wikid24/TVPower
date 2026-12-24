package com.nic.lgpower.devices.pc

import android.content.Context
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.ActionOutcome
import com.nic.lgpower.devices.RemoteAction
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared headless connection & input dispatch helpers for [WifiPcDriver] and [BluetoothPcDriver].
 * Kept inside `devices/pc/` so PC drivers have zero dependency on `quickaccess/` or UI resources.
 */
object PcDriverHelpers {

    /**
     * Ensures [WifiPcClient] is connected to [pc] for a headless command, returning the client
     * if connected within [timeoutMs], or null if unreachable. Uses an event-driven listener latch
     * instead of busy-polling.
     */
    fun ensureWifiPcConnected(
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
    fun ensureBluetoothPcConnected(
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
        if (!BluetoothHidClient.isSupported()) return "Bluetooth HID requires Android 9 or newer"
        val bt = BluetoothHidClient.peekInstance() ?: BluetoothHidClient.getInstance(context.applicationContext)
        return when (bt.state()) {
            BluetoothHidClient.State.BluetoothOff -> "Bluetooth is turned off"
            BluetoothHidClient.State.NeedsPermission -> "Bluetooth permission required"
            is BluetoothHidClient.State.NotPaired -> "${pc.name} is not paired over Bluetooth"
            else -> "${pc.name} is not connected over Bluetooth"
        }
    }

    fun runVerifiedBtSend(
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
        return ActionOutcome(false, pc.name, "Could not send command to ${pc.name}")
    }

    fun executePcSinkAction(
        sink: PcInputSink,
        pcName: String,
        action: RemoteAction,
    ): ActionOutcome {
        when (action) {
            RemoteAction.MUTE ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_MUTE))
            RemoteAction.VOL_UP ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_UP))
            RemoteAction.VOL_DOWN ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_VOL_DOWN))
            RemoteAction.PREV_TRACK ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PREV_TRACK))
            RemoteAction.PLAY_PAUSE ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_PLAY_PAUSE))
            RemoteAction.NEXT_TRACK ->
                sink.sendShortcut(HidProtocol.ParsedShortcut.ConsumerKey(HidProtocol.CONSUMER_NEXT_TRACK))
            RemoteAction.OK -> sink.sendKeyTap(HidProtocol.KEY_ENTER)
            RemoteAction.BACK -> sink.sendKeyTap(HidProtocol.KEY_ESC)
            RemoteAction.HOME -> sink.sendKeyTap(HidProtocol.KEY_HOME)
            RemoteAction.MENU,
            RemoteAction.INPUT -> sink.sendKeyTap(HidProtocol.KEY_MENU)
            RemoteAction.UP -> sink.sendKeyTap(HidProtocol.KEY_UP)
            RemoteAction.DOWN -> sink.sendKeyTap(HidProtocol.KEY_DOWN)
            RemoteAction.LEFT -> sink.sendKeyTap(HidProtocol.KEY_LEFT)
            RemoteAction.RIGHT -> sink.sendKeyTap(HidProtocol.KEY_RIGHT)
            else -> Unit
        }
        return ActionOutcome(true, pcName)
    }
}
