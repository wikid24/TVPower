package com.nic.lgpower.ui.widgets

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import com.nic.lgpower.devices.RemoteDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-battery per-device connection status tracker for home-screen widgets and the QuickPad
 * popup overlay, using the exact same color language as the in-app header dot:
 * - Green (`#4CAF50`): connected / reachable
 * - Red (`#F44336`): disconnected / unreachable / off
 * - Gray (`#888888`): checking / connecting
 * - Amber (`#FF9800`): pairing required
 *
 * Never schedules timers or background polling: live socket state is checked first in 0 ms via
 * [RemoteDriverRegistry], falling back to a single bounded TCP check (cached for [PROBE_TTL_MS])
 * only when Android or an explicit user/network event refreshes a widget on a worker thread.
 */
object WidgetConnectionStatus {

    const val COLOR_CONNECTED: Int = 0xFF4CAF50.toInt()
    const val COLOR_DISCONNECTED: Int = 0xFFF44336.toInt()
    const val COLOR_CONNECTING: Int = 0xFF888888.toInt()
    const val COLOR_PAIRING: Int = 0xFFFF9800.toInt()

    internal const val PROBE_TTL_MS = 10_000L
    private const val TCP_PROBE_TIMEOUT_MS = 380

    private data class CachedEntry(val connected: Boolean, val recordedAtMs: Long)

    private val cache = ConcurrentHashMap<String, CachedEntry>()
    // Tracks what was actually last painted on a widget so recordResult() never skips a refresh
    // when a widget rendered red while cache still held a stale true (or vice versa).
    private val lastRenderedConnected = ConcurrentHashMap<String, Boolean>()

    internal fun shouldTriggerWidgetRefresh(
        prevCached: Boolean?,
        lastRendered: Boolean?,
        connected: Boolean,
    ): Boolean {
        // Avoid cold-start full-widget refresh storms when a device is reported disconnected
        // before any widget has rendered a green dot in this process.
        if (prevCached == null && lastRendered == null && !connected) return false
        return prevCached != connected || lastRendered != connected
    }

    /**
     * Records a fresh live connection verdict for [deviceId] (from a widget tap, QuickPad popup,
     * BluetoothWidgetService, or MainActivity) and refreshes placed widgets whenever either the
     * cached state or the last rendered widget dot disagrees with [connected].
     */
    fun recordResult(
        context: Context,
        deviceId: String,
        connected: Boolean,
        refreshWidgets: Boolean = true,
    ) {
        if (deviceId.isBlank()) return
        val prev = cache.put(deviceId, CachedEntry(connected, System.currentTimeMillis()))
        val lastRendered = lastRenderedConnected[deviceId]
        if (refreshWidgets && shouldTriggerWidgetRefresh(prev?.connected, lastRendered, connected)) {
            if (WidgetRenderer.hasAnyWidgets(context)) {
                WidgetRenderer.refreshAllAsync(context)
            }
        }
    }

    /** Clears cached reachability probes (e.g. when the phone's Wi-Fi network changes). */
    fun clearCache() {
        cache.clear()
    }

    /** Returns the indicator dot color for a widget showing [target]. Must be called off UI thread. */
    fun resolveWidgetDotColor(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv?,
        reachability: HomeNetworkDetector.Reachability,
        allowTcpProbe: Boolean = true,
        recordRendered: Boolean = true,
    ): Int {
        if (target == null) return COLOR_DISCONNECTED
        val connected = isConnectedForWidget(context, prefs, target, reachability, allowTcpProbe)
        if (recordRendered) {
            lastRenderedConnected[target.id] = connected
        }
        return if (connected) COLOR_CONNECTED else COLOR_DISCONNECTED
    }

    /** Pure port list helper used for non-invasive LAN reachability probes. */
    internal fun probePortsFor(target: TvStore.Tv): IntArray {
        val driver = RemoteDriverRegistry.forDevice(target)
        if (driver != null) return driver.probePorts(target)
        return if (TvStore.isSmartHome(target)) intArrayOf(55443) else intArrayOf()
    }

    internal fun isConnectedForWidget(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
        reachability: HomeNetworkDetector.Reachability,
        allowTcpProbe: Boolean = true,
    ): Boolean {
        if (!reachability.isAvailable) {
            cache[target.id] = CachedEntry(false, System.currentTimeMillis())
            return false
        }
        val appCtx = context.applicationContext

        if (TvStore.isBtPc(target)) {
            val liveConnected = hasLiveSession(appCtx, target)
            cache[target.id] = CachedEntry(liveConnected, System.currentTimeMillis())
            return liveConnected
        }

        // Fast path (0 ms): reuse any live persistent socket already open in this process
        if (hasLiveSession(appCtx, target)) {
            cache[target.id] = CachedEntry(true, System.currentTimeMillis())
            return true
        }

        // Recent cached verdict avoids duplicate probes when multiple widgets target the same device
        val now = System.currentTimeMillis()
        val cached = cache[target.id]
        if (cached != null && (now - cached.recordedAtMs) < PROBE_TTL_MS) {
            return cached.connected
        }

        if (!allowTcpProbe) {
            return cached?.connected ?: false
        }

        val probeStartedAtMs = System.currentTimeMillis()
        val reachable = probeTargetLan(appCtx, prefs, target)
        // Do not let a slow TCP probe overwrite a fresher live command verdict recorded mid-probe
        cache.compute(target.id) { _, existing ->
            if (existing != null && existing.recordedAtMs > probeStartedAtMs) existing
            else CachedEntry(reachable, System.currentTimeMillis())
        }
        return cache[target.id]?.connected ?: reachable
    }

    private fun hasLiveSession(appCtx: Context, target: TvStore.Tv): Boolean {
        if (target.ip.isBlank()) return false
        return RemoteDriverRegistry.forDevice(target)?.hasLiveSession(appCtx, target) == true
    }

    private fun probeTargetLan(appCtx: Context, prefs: SharedPreferences, target: TvStore.Tv): Boolean {
        val net = LanNetwork.get(appCtx)
        if (TvStore.isSmartHome(target)) {
            val bulbs = SmartHomeStore.loadDevices(prefs, target.id)
            if (bulbs.isEmpty()) return false
            for (bulb in bulbs.take(3)) {
                val host = bulb.host.trim()
                if (host.isNotEmpty() && LanHostValidator.isPrivateLanHost(host)) {
                    if (tcpPing(appCtx, net, host, if (bulb.port > 0) bulb.port else 55443)) {
                        return true
                    }
                }
            }
            return false
        }

        val ip = target.hostAddress
        if (ip.isEmpty() || !LanHostValidator.isPrivateLanHost(ip)) return false
        for (port in probePortsFor(target)) {
            if (tcpPing(appCtx, net, ip, port)) return true
        }
        return false
    }

    private fun tcpPing(
        appCtx: Context,
        net: android.net.Network?,
        ip: String,
        port: Int,
    ): Boolean {
        var sock: Socket? = null
        return try {
            sock = Socket()
            if (net != null && !LanNetwork.isTethered(appCtx, ip)) {
                runCatching { net.bindSocket(sock) }
            }
            sock.connect(InetSocketAddress(ip, port), TCP_PROBE_TIMEOUT_MS)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { sock?.close() }
        }
    }
}
