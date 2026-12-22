package com.nic.lgpower.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.firetv.FireTvClient
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure, JVM-testable state machine backing [HeadlessIdleReaper].
 *
 * Ensures that:
 * - While any UI screen is in the foreground, warm sockets are never torn down.
 * - After leaving the app or completing a headless widget or Lock Screen Remote tap,
 *   a debounced idle timer keeps sockets warm briefly (so rapid taps like Vol+ Vol+ Mute are instant)
 *   and then closes every persistent socket, WebSocket 15s ping timer, and reconnect loop so idle
 *   background battery usage stays at ~0%.
 */
internal class IdleReaperCoordinator(
    private val delayMs: Long = DEFAULT_IDLE_DELAY_MS,
    private val scheduleTask: (Long, Runnable) -> Unit,
    private val cancelTask: (Runnable) -> Unit,
    private val onReap: () -> Unit,
) {
    private val foregroundCount = AtomicInteger(0)
    private val inFlightCount = AtomicInteger(0)
    private val reapRunnable = Runnable {
        if (foregroundCount.get() == 0 && inFlightCount.get() == 0) {
            onReap()
        }
    }

    val isForeground: Boolean get() = foregroundCount.get() > 0

    val isBusy: Boolean get() = foregroundCount.get() > 0 || inFlightCount.get() > 0

    fun onUiStarted() {
        foregroundCount.incrementAndGet()
        cancelTask(reapRunnable)
    }

    fun onUiStopped() {
        val remaining = foregroundCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        if (remaining == 0 && inFlightCount.get() == 0) {
            reschedule()
        }
    }

    fun onBackgroundCommandStarted() {
        inFlightCount.incrementAndGet()
        cancelTask(reapRunnable)
    }

    fun onBackgroundCommandFinished() {
        val remaining = inFlightCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        if (remaining == 0 && foregroundCount.get() == 0) {
            reschedule()
        }
    }

    fun touchBackgroundActivity() {
        if (foregroundCount.get() == 0 && inFlightCount.get() == 0) {
            reschedule()
        }
    }

    private fun reschedule() {
        cancelTask(reapRunnable)
        scheduleTask(delayMs, reapRunnable)
    }

    companion object {
        const val DEFAULT_IDLE_DELAY_MS = 25_000L
    }
}

/**
 * Process-wide idle socket reaper for background battery hygiene.
 *
 * Tears down all persistent LAN sockets and WebSocket ping timers 25 seconds after the app goes
 * to the background or after the last headless widget or Lock Screen Remote tap.
 */
object HeadlessIdleReaper {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var appContext: Context? = null

    private val coordinator = IdleReaperCoordinator(
        delayMs = IdleReaperCoordinator.DEFAULT_IDLE_DELAY_MS,
        scheduleTask = { delay, r -> mainHandler.postDelayed(r, delay) },
        cancelTask = { r -> mainHandler.removeCallbacks(r) },
        onReap = {
            val ctx = appContext ?: return@IdleReaperCoordinator
            AppExecutors.io { reapAllIdleConnections(ctx) }
        },
    )

    val isUiForeground: Boolean get() = coordinator.isForeground

    fun onUiStarted(context: Context) {
        appContext = context.applicationContext
        coordinator.onUiStarted()
    }

    fun onUiStopped(context: Context) {
        appContext = context.applicationContext
        coordinator.onUiStopped()
    }

    fun onBackgroundCommandStarted(context: Context) {
        appContext = context.applicationContext
        coordinator.onBackgroundCommandStarted()
    }

    fun onBackgroundCommandFinished(context: Context) {
        appContext = context.applicationContext
        coordinator.onBackgroundCommandFinished()
    }

    /**
     * Call after any headless background command (widget or Lock Screen Remote) so rapid taps
     * reuse warm sockets while idle sockets are always closed cleanly.
     */
    fun touchBackgroundActivity(context: Context) {
        appContext = context.applicationContext
        coordinator.touchBackgroundActivity()
    }

    private fun reapAllIdleConnections(appCtx: Context) {
        if (coordinator.isBusy) return
        runCatching { WebOsClient(appCtx).forceResetConnection() }
        runCatching { SamsungTvClient.resetConnection() }
        runCatching { ShieldClient(appCtx).disconnect() }
        runCatching { ShieldMouseClient.peekInstance()?.disconnect() }
        runCatching { FireTvClient.resetConnection() }
        runCatching { WifiPcClient.peekInstance()?.disconnect() }
        if (BluetoothHidClient.isSupported() && !BluetoothWidgetService.isHoldingConnection()) {
            runCatching { BluetoothHidClient.peekInstance()?.cancelPendingConnection() }
        }
        runCatching { SmartDriverRegistry.closeAll() }
        runCatching { AppHttp.base.connectionPool.evictAll() }
    }
}
