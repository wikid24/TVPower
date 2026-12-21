package com.nic.lgpower.ui.widgets

import android.content.Context
import android.content.SharedPreferences
import com.nic.lgpower.core.HomeNetworkDetector
import com.nic.lgpower.core.LanNetwork
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldMouseClient
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.webos.WebOsClient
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
 * Never schedules timers or background polling: live socket state is checked first in 0 ms,
 * falling back to a single bounded TCP check (cached for [PROBE_TTL_MS]) only when Android
 * or an explicit user/network event refreshes a widget on a worker thread.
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
    ): Boolean = prevCached != connected || lastRendered != connected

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
    internal fun probePortsFor(target: TvStore.Tv): IntArray = when (target.type) {
        TvStore.TYPE_WEBOS -> intArrayOf(3001)
        TvStore.TYPE_SAMSUNG -> if (target.clientKey.isNotBlank()) intArrayOf(8002, 8001) else intArrayOf(8001, 8002)
        TvStore.TYPE_ROKU -> intArrayOf(8060)
        TvStore.TYPE_SHIELD -> intArrayOf(6466, 8987)
        TvStore.TYPE_ANDROID_TV -> intArrayOf(6466)
        TvStore.TYPE_WIFI_PC -> intArrayOf(WifiPcProto.TCP_PORT)
        TvStore.TYPE_SMART_HOME -> intArrayOf(55443)
        else -> intArrayOf()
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
            val bt = BluetoothHidClient.getInstance(appCtx)
            val liveConnected = bt.isBluetoothEnabled() &&
                BluetoothHidClient.hasConnectPermission(appCtx) &&
                bt.isLiveConnectedTo(target.ip)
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

        val reachable = probeTargetLan(appCtx, prefs, target)
        cache[target.id] = CachedEntry(reachable, System.currentTimeMillis())
        return reachable
    }

    private fun hasLiveSession(appCtx: Context, target: TvStore.Tv): Boolean {
        val ip = target.ip
        if (ip.isBlank()) return false
        return when (target.type) {
            TvStore.TYPE_WEBOS -> WebOsClient.isLiveConnectedTo(ip)
            TvStore.TYPE_SAMSUNG -> SamsungTvClient.isConnectedTo(ip)
            TvStore.TYPE_SHIELD -> ShieldClient.isConnectedTo(ip) || ShieldMouseClient.getInstance(appCtx).isReadyFor(ip)
            TvStore.TYPE_ANDROID_TV -> ShieldClient.isConnectedTo(ip)
            TvStore.TYPE_WIFI_PC -> WifiPcClient.getInstance(appCtx).isConnectedTo(ip)
            else -> false
        }
    }

    private fun probeTargetLan(appCtx: Context, prefs: SharedPreferences, target: TvStore.Tv): Boolean {
        val net = LanNetwork.get(appCtx)
        if (TvStore.isSmartHome(target)) {
            val bulbs = SmartHomeStore.loadDevices(prefs, target.id)
            if (bulbs.isEmpty()) return false
            for (bulb in bulbs.take(3)) {
                val host = bulb.host.trim()
                if (host.isNotEmpty() && WebOsClient.isPrivateLanHost(host)) {
                    if (tcpPing(appCtx, net, host, if (bulb.port > 0) bulb.port else 55443)) {
                        return true
                    }
                }
            }
            return false
        }

        val ip = target.ip.trim()
        if (ip.isEmpty() || !WebOsClient.isPrivateLanHost(ip)) return false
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
