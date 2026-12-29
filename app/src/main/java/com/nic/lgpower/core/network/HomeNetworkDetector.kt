package com.nic.lgpower.core.network

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import com.nic.lgpower.quickaccess.NotificationMiniRemote
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.ui.widgets.WidgetConnectionStatus
import com.nic.lgpower.ui.widgets.WidgetRenderer
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-battery, zero-location-permission Home LAN & Bluetooth reachability detector.
 *
 * Determines whether the user is currently on their home network (or connected to a Bluetooth PC)
 * without ever requesting Wi-Fi SSID / location permissions and without any periodic polling:
 *
 * 1. **Instant fast-path (0ms, zero I/O):**
 *    - Cellular / offline (`LanNetwork.get(context) == null`) → [Reachability.AWAY_NO_WIFI]
 *    - Phone's Wi-Fi IPv4 CIDR subnet doesn't match target device's subnet → [Reachability.AWAY_DIFFERENT_NETWORK]
 *    - Current non-PII `LinkProperties` fingerprint (subnet + IPv4 gateway + DNS) matches a
 *      previously recorded home network → [Reachability.AVAILABLE] (works even when TVs are in
 *      standby / powered off so Wake-on-LAN Power tiles still work!)
 * 2. **Ambiguous foreign Wi-Fi fallback (e.g. cafe/hotel also on `192.168.1.0/24`):**
 *    - Runs one bounded TCP probe (~450ms) to saved LAN device ports (cached 20s per network
 *      fingerprint) when [allowQuickProbe] is true; if a saved device responds, automatically
 *      records the network as home.
 * 3. **Event-driven network monitor ([syncNetworkMonitor]):**
 *    - Registers a single lightweight `ConnectivityManager.registerDefaultNetworkCallback` only
 *      while auto-hide is active and the Lock Screen Remote or widgets are active. Leaving Wi-Fi
 *      immediately hides the Lock Screen Remote, refreshes home-screen widgets, and schedules
 *      [HeadlessIdleReaper]. Returning to home Wi-Fi restores them automatically.
 */
object HomeNetworkDetector {

    const val KEY_HOME_LAN_FINGERPRINTS = "home_lan_fingerprints"
    private const val MAX_SAVED_FINGERPRINTS = 6
    private const val PROBE_TIMEOUT_MS = 450
    private const val PROBE_CACHE_TTL_MS = 20_000L
    private const val MONITOR_DEBOUNCE_MS = 900L

    enum class Reachability(
        val isAvailable: Boolean,
        @param:androidx.annotation.StringRes val shortStatusRes: Int,
    ) {
        AVAILABLE(true, 0),
        AWAY_NO_WIFI(false, com.nic.lgpower.R.string.reach_no_wifi),
        AWAY_DIFFERENT_NETWORK(false, com.nic.lgpower.R.string.reach_away),
        BT_UNAVAILABLE(false, com.nic.lgpower.R.string.reach_bt_off),
        NO_TARGET(false, com.nic.lgpower.R.string.reach_no_device);

        fun shortStatus(context: Context): String =
            if (shortStatusRes == 0) "" else context.getString(shortStatusRes)
    }

    internal data class WifiSnapshot(
        val network: Network?,
        val subnets: List<Pair<String, Int>>,
        val fingerprint: String?,
    )

    private val probeLock = Any()
    @Volatile private var cachedProbeFingerprint: String? = null
    @Volatile private var cachedProbeResult: Boolean = false
    @Volatile private var cachedProbeTimeMs: Long = 0L

    private val monitorLock = Any()
    private val monitorRegistered = AtomicBoolean(false)
    @Volatile private var activeCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var activeVpnCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var activeWifiCallback: ConnectivityManager.NetworkCallback? = null
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var pendingRefreshRunnable: Runnable? = null
    @Volatile private var lastMonitorNetKey: String? = null
    @Volatile private var lastMonitorTransportKey: String? = null
    @Volatile private var lastDefaultCbKey: String? = null
    @Volatile private var lastMonitorVpn: Boolean = false

    internal fun formatTransportKey(handle: Long, onWifi: Boolean, onVpn: Boolean): String =
        "$handle:$onWifi:$onVpn"

    internal fun formatNetworkKey(handle: Long, onWifi: Boolean, onVpn: Boolean, fingerprint: String?): String =
        "$handle:$onWifi:$onVpn:${fingerprint.orEmpty()}"

    // ── Pure IPv4 subnet & fingerprint logic (unit-testable) ─────────────────

    internal fun parseIpv4ToInt(ip: String?): Int? {
        if (ip.isNullOrBlank()) return null
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        var acc = 0
        for (p in parts) {
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            acc = (acc shl 8) or v
        }
        return acc
    }

    internal fun subnetMaskForPrefix(prefixLength: Int): Int {
        val clamped = prefixLength.coerceIn(0, 32)
        return when (clamped) {
            0 -> 0
            32 -> -1
            else -> (-1) shl (32 - clamped)
        }
    }

    internal fun isSameSubnet(localIp: String, prefixLength: Int, targetIp: String): Boolean {
        val local = parseIpv4ToInt(localIp) ?: return false
        val target = parseIpv4ToInt(targetIp) ?: return false
        val mask = subnetMaskForPrefix(prefixLength)
        return (local and mask) == (target and mask)
    }

    internal fun formatSubnet(localIp: String, prefixLength: Int): String? {
        val local = parseIpv4ToInt(localIp) ?: return null
        val clamped = prefixLength.coerceIn(0, 32)
        val net = local and subnetMaskForPrefix(clamped)
        val a = (net ushr 24) and 0xFF
        val b = (net ushr 16) and 0xFF
        val c = (net ushr 8) and 0xFF
        val d = net and 0xFF
        return "$a.$b.$c.$d/$clamped"
    }

    internal fun buildNetworkFingerprint(
        subnet: String,
        gatewayIp: String?,
        dnsIps: List<String>,
    ): String {
        val cleanGw = gatewayIp?.trim().orEmpty()
        val cleanDns = dnsIps.mapNotNull { ip ->
            ip.trim().takeIf { parseIpv4ToInt(it) != null }
        }.distinct().sorted().take(2).joinToString(",")
        return "sub=$subnet|gw=$cleanGw|dns=$cleanDns"
    }

    /**
     * Pure reachability decision for LAN targets.
     *
     * Note: When [savedHomeFingerprints] is empty (first launch / upgrade before first device
     * connection records home Wi-Fi), matching the target IP's Wi-Fi subnet is treated as
     * [Reachability.AVAILABLE] so users are never locked out before their first connection.
     */
    internal fun evaluateLanReachability(
        autoHideEnabled: Boolean,
        hasWifi: Boolean,
        wifiSubnets: List<Pair<String, Int>>,
        currentFingerprint: String?,
        savedHomeFingerprints: Set<String>,
        targetIps: List<String>,
        isTethered: Boolean = false,
        hasVpn: Boolean = false,
        probeReachable: (() -> Boolean)? = null,
    ): Reachability {
        if (!autoHideEnabled) return Reachability.AVAILABLE
        if (isTethered) return Reachability.AVAILABLE
        if (hasVpn && targetIps.any { LanHostValidator.isTailscaleAddress(it) }) {
            return Reachability.AVAILABLE
        }
        if (!hasWifi) {
            return if (hasVpn && probeReachable != null && probeReachable()) {
                Reachability.AVAILABLE
            } else {
                Reachability.AWAY_NO_WIFI
            }
        }

        // Recognized home Wi-Fi fingerprint wins immediately (supports routed / multi-VLAN home LANs).
        if (currentFingerprint != null && currentFingerprint in savedHomeFingerprints) {
            return Reachability.AVAILABLE
        }

        val validTargets = targetIps.filter { parseIpv4ToInt(it) != null }
        if (validTargets.isNotEmpty() && wifiSubnets.isNotEmpty()) {
            val matchesSubnet = validTargets.any { targetIp ->
                wifiSubnets.any { (localIp, prefix) -> isSameSubnet(localIp, prefix, targetIp) }
            }
            if (!matchesSubnet) {
                return if (hasVpn && probeReachable != null && probeReachable()) {
                    Reachability.AVAILABLE
                } else {
                    Reachability.AWAY_DIFFERENT_NETWORK
                }
            }
        }

        if (savedHomeFingerprints.isEmpty()) {
            return Reachability.AVAILABLE
        }

        // Subnet matches (e.g. coffee shop also uses 192.168.1.0/24) but gateway/DNS doesn't match home.
        if (probeReachable != null && probeReachable()) {
            return Reachability.AVAILABLE
        }
        return Reachability.AWAY_DIFFERENT_NETWORK
    }

    // ── Home fingerprint persistence ────────────────────────────────────────

    fun savedHomeFingerprints(prefs: SharedPreferences): Set<String> =
        prefs.getStringSet(KEY_HOME_LAN_FINGERPRINTS, emptySet())?.toSet() ?: emptySet()

    /**
     * Records the phone's current Wi-Fi/Ethernet `LinkProperties` fingerprint as a trusted home
     * LAN. Called automatically whenever a LAN device connects or responds to a command.
     */
    fun recordHomeNetwork(context: Context, prefs: SharedPreferences) {
        val snap = readWifiSnapshot(context)
        val fp = snap.fingerprint ?: return
        val existing = savedHomeFingerprints(prefs)
        if (fp in existing) return
        val updated = LinkedHashSet<String>()
        updated.add(fp)
        existing.take(MAX_SAVED_FINGERPRINTS - 1).forEach { updated.add(it) }
        prefs.edit().putStringSet(KEY_HOME_LAN_FINGERPRINTS, updated).apply()
        synchronized(probeLock) {
            cachedProbeFingerprint = fp
            cachedProbeResult = true
            cachedProbeTimeMs = System.currentTimeMillis()
        }
    }

    fun clearProbeCache() {
        synchronized(probeLock) {
            cachedProbeFingerprint = null
            cachedProbeResult = false
            cachedProbeTimeMs = 0L
        }
        WidgetConnectionStatus.clearCache()
    }

    // ── Device reachability checks ──────────────────────────────────────────

    /**
     * Evaluates whether [target] is currently reachable (at home on Wi-Fi, or Bluetooth ready).
     *
     * Pass [allowQuickProbe] = `true` ONLY from a worker thread (`AppExecutors.io`) when you want
     * an unrecognized same-subnet Wi-Fi network to be probed with a fast 450ms TCP check.
     * On the main thread, keep [allowQuickProbe] = `false` (0ms, zero I/O).
     */
    fun checkTargetReachability(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv?,
        allowQuickProbe: Boolean = false,
    ): Reachability = checkTargetReachability(context, prefs, target, allowQuickProbe, wifiSnapshot = null)

    internal fun checkTargetReachability(
        context: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv?,
        allowQuickProbe: Boolean = false,
        wifiSnapshot: WifiSnapshot? = null,
    ): Reachability {
        if (target == null) return Reachability.NO_TARGET
        val autoHide = QuickAccessPrefs.isAutoHideWhenAway(prefs)
        if (!autoHide) return Reachability.AVAILABLE

        val appCtx = context.applicationContext

        if (TvStore.isBtPc(target)) {
            return checkBluetoothPcReachability(appCtx, prefs, target)
        }

        val targetIps = collectTargetLanIps(prefs, target)
        val tethered = LanNetwork.isAnyTethered(appCtx, targetIps)
        val hasVpn = LanNetwork.hasActiveVpn(appCtx)
        val snap = wifiSnapshot ?: readWifiSnapshot(appCtx)
        val savedFps = savedHomeFingerprints(prefs)
        val probeFp = if (hasVpn) "vpn:${snap.fingerprint.orEmpty()}" else snap.fingerprint

        val probeLambda: (() -> Boolean)? = if (probeFp != null && (snap.network != null || hasVpn)) {
            {
                checkCachedOrProbeLan(
                    context = appCtx,
                    prefs = prefs,
                    fingerprint = probeFp,
                    primaryTarget = target,
                    allowLiveProbe = allowQuickProbe,
                    recordHomeOnSuccess = !hasVpn,
                )
            }
        } else {
            null
        }

        return evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = snap.network != null,
            wifiSubnets = snap.subnets,
            currentFingerprint = snap.fingerprint,
            savedHomeFingerprints = savedFps,
            targetIps = targetIps,
            isTethered = tethered,
            hasVpn = hasVpn,
            probeReachable = probeLambda,
        )
    }

    /** Convenience check for Smart Lights tile/widget given a profile ID (or active profile). */
    fun checkLightsReachability(
        context: Context,
        prefs: SharedPreferences,
        profileId: String = "",
        allowQuickProbe: Boolean = false,
    ): Reachability {
        val profiles = TvStore.list(prefs).filter { TvStore.isSmartHome(it) }
        val profile = if (profileId.isNotBlank()) {
            profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull()
        } else {
            profiles.firstOrNull()
        }
        return checkTargetReachability(context, prefs, profile, allowQuickProbe = allowQuickProbe)
    }

    /**
     * Returns true if the current network is a same-subnet Wi-Fi network that does NOT yet match
     * [savedHomeFingerprints] and has no fresh cached probe — meaning a background async probe
     * could confirm whether this is actually a new/updated home router.
     */
    fun needsAsyncProbe(context: Context, prefs: SharedPreferences, target: TvStore.Tv?): Boolean {
        if (target == null || TvStore.isBtPc(target)) return false
        if (!QuickAccessPrefs.isAutoHideWhenAway(prefs)) return false
        val appCtx = context.applicationContext
        val hasVpn = LanNetwork.hasActiveVpn(appCtx)
        val snap = readWifiSnapshot(appCtx)
        val targetIps = collectTargetLanIps(prefs, target)
        if (hasVpn && targetIps.any { LanHostValidator.isTailscaleAddress(it) }) return false
        if (!hasVpn && (snap.network == null || snap.fingerprint == null)) return false
        val savedFps = savedHomeFingerprints(prefs)
        if (!hasVpn && (savedFps.isEmpty() || snap.fingerprint in savedFps)) return false
        if (hasVpn && snap.fingerprint != null && snap.fingerprint in savedFps) return false

        if (!hasVpn) {
            val matchesSubnet = targetIps.isEmpty() || targetIps.any { ip ->
                // Non-IPv4 targets (IPv6 literals or mDNS `.local` hostnames) cannot be matched by
                // IPv4 subnet math alone; let the async probe verify reachability on Wi-Fi.
                ':' in ip || ip.endsWith(".local", ignoreCase = true) ||
                    snap.subnets.any { (localIp, prefix) -> isSameSubnet(localIp, prefix, ip) }
            }
            if (!matchesSubnet) return false
        }

        val probeFp = if (hasVpn) "vpn:${snap.fingerprint.orEmpty()}" else snap.fingerprint
        synchronized(probeLock) {
            val elapsed = System.currentTimeMillis() - cachedProbeTimeMs
            val fresh = cachedProbeFingerprint == probeFp && elapsed in 0 until PROBE_CACHE_TTL_MS
            return !fresh
        }
    }

    private fun checkBluetoothPcReachability(
        appCtx: Context,
        prefs: SharedPreferences,
        target: TvStore.Tv,
    ): Reachability {
        if (!BluetoothHidClient.isSupported()) return Reachability.BT_UNAVAILABLE
        val bt = BluetoothHidClient.getInstance(appCtx)
        if (!bt.isBluetoothEnabled()) return Reachability.BT_UNAVAILABLE
        if (bt.isConnected()) return Reachability.AVAILABLE

        // If the phone is currently on a recognized home Wi-Fi network, allow BT controls so the
        // user can wake/connect to their desk PC at home. If they are away on cellular and not
        // connected over BT, hide/mark away so it doesn't clutter the lock screen on the go.
        val savedFps = savedHomeFingerprints(prefs)
        if (savedFps.isEmpty()) {
            val btAddr = target.ip.ifBlank { target.mac }
            return if (btAddr.isBlank() || bt.isHostBonded(btAddr)) {
                Reachability.AVAILABLE
            } else {
                Reachability.BT_UNAVAILABLE
            }
        }
        val snap = readWifiSnapshot(appCtx)
        val onHomeWifi = snap.network != null && snap.fingerprint != null && snap.fingerprint in savedFps
        return if (onHomeWifi) Reachability.AVAILABLE else Reachability.BT_UNAVAILABLE
    }

    private fun collectTargetLanIps(prefs: SharedPreferences, target: TvStore.Tv): List<String> {
        if (TvStore.isSmartHome(target)) {
            return SmartHomeStore.loadDevices(prefs, target.id)
                .map { it.host.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
        val host = target.hostAddress.trim()
        return if (host.isNotEmpty()) listOf(host) else emptyList()
    }

    internal fun readWifiSnapshot(context: Context): WifiSnapshot {
        val appCtx = context.applicationContext
        val wifiNet = LanNetwork.get(appCtx) ?: return WifiSnapshot(null, emptyList(), null)
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return WifiSnapshot(wifiNet, emptyList(), null)
        val lp: LinkProperties = runCatching { cm.getLinkProperties(wifiNet) }.getOrNull()
            ?: return WifiSnapshot(wifiNet, emptyList(), null)
        return buildSnapshotFromLinkProperties(wifiNet, lp)
    }

    private fun buildSnapshotFromLinkProperties(network: Network, lp: LinkProperties): WifiSnapshot {
        val subnets = lp.linkAddresses.mapNotNull { la ->
            val addr = la.address as? Inet4Address ?: return@mapNotNull null
            val host = addr.hostAddress ?: return@mapNotNull null
            if (addr.isLoopbackAddress) return@mapNotNull null
            host to la.prefixLength
        }
        val primarySub = subnets.firstOrNull()?.let { (ip, prefix) -> formatSubnet(ip, prefix) }
        val gateway = lp.routes.firstOrNull { route ->
            route.isDefaultRoute && route.gateway is Inet4Address
        }?.gateway?.hostAddress
            ?: lp.routes.firstOrNull { route ->
                val gw = route.gateway as? Inet4Address
                gw != null && !gw.isAnyLocalAddress
            }?.gateway?.hostAddress
        val dnsIps = lp.dnsServers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }

        val fp = if (primarySub != null) buildNetworkFingerprint(primarySub, gateway, dnsIps) else null
        return WifiSnapshot(network, subnets, fp)
    }

    private fun checkCachedOrProbeLan(
        context: Context,
        prefs: SharedPreferences,
        fingerprint: String,
        primaryTarget: TvStore.Tv,
        allowLiveProbe: Boolean,
        recordHomeOnSuccess: Boolean = true,
    ): Boolean {
        val now = System.currentTimeMillis()
        synchronized(probeLock) {
            if (cachedProbeFingerprint == fingerprint && (now - cachedProbeTimeMs) < PROBE_CACHE_TTL_MS) {
                return cachedProbeResult
            }
        }
        if (!allowLiveProbe) return false

        val endpoints = collectProbeEndpoints(prefs, primaryTarget)
        val anyReached = endpoints.any { (ip, port) ->
            val net = LanNetwork.networkForTarget(context, ip)
            probeTcpPort(net, ip, port, PROBE_TIMEOUT_MS)
        }
        synchronized(probeLock) {
            cachedProbeFingerprint = fingerprint
            cachedProbeResult = anyReached
            cachedProbeTimeMs = System.currentTimeMillis()
        }
        if (anyReached && recordHomeOnSuccess) {
            recordHomeNetwork(context, prefs)
        }
        return anyReached
    }

    private fun collectProbeEndpoints(
        prefs: SharedPreferences,
        primaryTarget: TvStore.Tv,
    ): List<Pair<String, Int>> {
        val out = LinkedHashSet<Pair<String, Int>>()
        fun addForDevice(dev: TvStore.Tv) {
            if (TvStore.isSmartHome(dev)) {
                SmartHomeStore.loadDevices(prefs, dev.id).take(2).forEach { light ->
                    val host = light.host.trim()
                    if (host.isNotBlank()) {
                        out.add(host to (light.port.takeIf { it > 0 } ?: 55443))
                    }
                }
                return
            }
            if (TvStore.isBtPc(dev) || dev.ip.isBlank()) return
            val ip = dev.ip.trim()
            when (dev.type) {
                TvStore.TYPE_ROKU -> out.add(ip to 8060)
                TvStore.TYPE_SAMSUNG -> { out.add(ip to 8002); out.add(ip to 8001) }
                TvStore.TYPE_SHIELD, TvStore.TYPE_ANDROID_TV -> out.add(ip to 6466)
                TvStore.TYPE_FIRE_TV -> out.add(ip to 5555)
                TvStore.TYPE_APPLE_TV -> {
                    val (host, port) = com.nic.lgpower.devices.appletv.AppleTvCredentialsStore.parseHostPort(ip)
                    if (host.isNotBlank() && port in 1..65535) out.add(host to port)
                }
                TvStore.TYPE_VIZIO -> out.add(ip to 7345)
                TvStore.TYPE_SONY -> out.add(ip to 80)
                TvStore.TYPE_KODI -> {
                    val ep = com.nic.lgpower.devices.kodi.KodiProto.parseEndpoint(ip)
                    if (ep != null) out.add(ep.host to ep.port)
                }
                TvStore.TYPE_PLEX -> {
                    val ep = com.nic.lgpower.devices.plex.PlexProto.parseEndpoint(ip)
                    if (ep != null) out.add(ep.host to ep.port)
                }
                TvStore.TYPE_JELLYFIN -> {
                    val ep = com.nic.lgpower.devices.jellyfin.JellyfinProto.parseEndpoint(ip)
                    if (ep != null) out.add(ep.host to ep.port)
                }
                TvStore.TYPE_WIFI_PC -> out.add(ip to 47891)
                else -> { out.add(ip to 3001); out.add(ip to 3000) } // LG webOS
            }
        }
        addForDevice(primaryTarget)
        TvStore.list(prefs).forEach { dev ->
            if (out.size >= 5) return@forEach
            if (dev.id != primaryTarget.id) addForDevice(dev)
        }
        return out.take(5)
    }

    private fun probeTcpPort(network: Network?, ip: String, port: Int, timeoutMs: Int): Boolean {
        if (!LanHostValidator.isPrivateLanHost(ip) || port !in 1..65535) return false
        return try {
            val resolvedAddrs = if (network != null) {
                network.getAllByName(ip)
            } else {
                java.net.InetAddress.getAllByName(ip)
            }
            val safeAddr = resolvedAddrs.firstOrNull { addr ->
                val raw = addr.hostAddress?.substringBefore('%')?.trim().orEmpty()
                raw.isNotEmpty() && LanHostValidator.isPrivateLanHost(raw)
            } ?: return false
            val socket = Socket()
            try {
                network?.let { runCatching { it.bindSocket(socket) } }
                socket.connect(InetSocketAddress(safeAddr, port), timeoutMs)
                true
            } finally {
                runCatching { socket.close() }
            }
        } catch (_: Exception) {
            false
        }
    }

    // ── Zero-battery event-driven network monitor ───────────────────────────

    /**
     * Registers (or unregisters) a single lightweight [ConnectivityManager.NetworkCallback] so the
     * Lock Screen Remote and Home-Screen Widgets automatically react when the phone leaves or
     * rejoins home Wi-Fi — with zero polling and zero background timers.
     */
    fun syncNetworkMonitor(context: Context, prefs: SharedPreferences) {
        val appCtx = context.applicationContext
        val autoHide = QuickAccessPrefs.isAutoHideWhenAway(prefs)
        if (!autoHide) {
            unregisterNetworkMonitor(appCtx)
            return
        }
        // Fast path: already registered and Lock Screen Remote alone keeps monitoring enabled
        // (avoids 3 AppWidgetManager Binder IPCs on every foreground sync).
        val miniEnabled = QuickAccessPrefs.isMiniRemoteEnabled(prefs)
        if (monitorRegistered.get() && miniEnabled) return

        val shouldMonitor = miniEnabled || WidgetRenderer.hasAnyWidgets(appCtx)
        if (!shouldMonitor) {
            unregisterNetworkMonitor(appCtx)
            return
        }
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return

        synchronized(monitorLock) {
            if (monitorRegistered.get()) return
            val initialSnap = readWifiSnapshot(appCtx)
            val initialOnWifi = initialSnap.network != null
            val initialOnVpn = LanNetwork.hasActiveVpn(appCtx)
            val initialHandle = initialSnap.network?.networkHandle ?: 0L
            lastMonitorVpn = initialOnVpn
            lastMonitorTransportKey = formatTransportKey(initialHandle, initialOnWifi, initialOnVpn)
            lastDefaultCbKey = null
            lastMonitorNetKey = formatNetworkKey(initialHandle, initialOnWifi, initialOnVpn, initialSnap.fingerprint)

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = scheduleRefreshIfChanged(appCtx)
                override fun onLost(network: Network) {
                    synchronized(monitorLock) { lastDefaultCbKey = null }
                    scheduleRefreshIfChanged(appCtx, force = true)
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    // Zero-IPC fast path: track the raw default-network callback key independently
                    // from the synthesized LAN+VPN key so VPN-over-Wi-Fi RSSI ticks never mismatch
                    // and churn Binder IPCs.
                    val isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    val hasLan = !isVpn &&
                        (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                    val cbKey = "${network.networkHandle}:$hasLan:$isVpn"
                    val changed = synchronized(monitorLock) {
                        if (cbKey != lastDefaultCbKey) {
                            lastDefaultCbKey = cbKey
                            true
                        } else {
                            false
                        }
                    }
                    if (changed) {
                        scheduleRefreshIfChanged(appCtx)
                    }
                }
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    // Only compute a LAN fingerprint when this callback is for the actual Wi-Fi/Ethernet
                    // network; never fabricate an offline key from VPN/cellular LinkProperties updates
                    // while underlying Wi-Fi may still be connected.
                    val cachedTransport = synchronized(monitorLock) { lastMonitorTransportKey }
                    val isLanNet = cachedTransport?.startsWith("${network.networkHandle}:true:") == true ||
                        LanNetwork.get(appCtx)?.networkHandle == network.networkHandle
                    if (!isLanNet) {
                        scheduleRefreshIfChanged(appCtx)
                        return
                    }
                    val snap = buildSnapshotFromLinkProperties(network, linkProperties)
                    val shouldRefresh = synchronized(monitorLock) {
                        val onVpn = lastMonitorVpn
                        val key = formatNetworkKey(network.networkHandle, true, onVpn, snap.fingerprint)
                        if (key != lastMonitorNetKey) {
                            lastMonitorNetKey = key
                            lastMonitorTransportKey = formatTransportKey(network.networkHandle, true, onVpn)
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldRefresh) {
                        scheduleRefresh(appCtx)
                    }
                }
            }
            val vpnCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    synchronized(monitorLock) { lastDefaultCbKey = null }
                    scheduleRefreshIfChanged(appCtx)
                }
                override fun onLost(network: Network) {
                    synchronized(monitorLock) { lastDefaultCbKey = null }
                    scheduleRefreshIfChanged(appCtx, force = true)
                }
            }
            // Dedicated Wi-Fi/Ethernet callback so switching between Wi-Fi and cellular under a
            // persistent VPN (where the default network stays the VPN interface) still updates state.
            val wifiCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scheduleRefreshIfChanged(appCtx)
                }
                override fun onLost(network: Network) {
                    scheduleRefreshIfChanged(appCtx, force = true)
                }
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    val snap = buildSnapshotFromLinkProperties(network, linkProperties)
                    val shouldRefresh = synchronized(monitorLock) {
                        val onVpn = lastMonitorVpn
                        val key = formatNetworkKey(network.networkHandle, true, onVpn, snap.fingerprint)
                        if (key != lastMonitorNetKey) {
                            lastMonitorNetKey = key
                            lastMonitorTransportKey = formatTransportKey(network.networkHandle, true, onVpn)
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldRefresh) {
                        scheduleRefresh(appCtx)
                    }
                }
            }
            try {
                cm.registerDefaultNetworkCallback(callback)
                activeCallback = callback
                val vpnReq = android.net.NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                runCatching {
                    cm.registerNetworkCallback(vpnReq, vpnCallback)
                    activeVpnCallback = vpnCallback
                }
                val wifiReq = android.net.NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
                runCatching {
                    cm.registerNetworkCallback(wifiReq, wifiCallback)
                    activeWifiCallback = wifiCallback
                }
                monitorRegistered.set(true)
            } catch (_: Exception) {
                activeCallback = null
                activeVpnCallback = null
                activeWifiCallback = null
                monitorRegistered.set(false)
            }
        }
    }

    fun unregisterNetworkMonitor(context: Context) {
        val cb: ConnectivityManager.NetworkCallback?
        val vpnCb: ConnectivityManager.NetworkCallback?
        val wifiCb: ConnectivityManager.NetworkCallback?
        synchronized(monitorLock) {
            if (!monitorRegistered.compareAndSet(true, false)) return
            cb = activeCallback
            vpnCb = activeVpnCallback
            wifiCb = activeWifiCallback
            activeCallback = null
            activeVpnCallback = null
            activeWifiCallback = null
            lastMonitorNetKey = null
            lastMonitorTransportKey = null
            lastDefaultCbKey = null
            lastMonitorVpn = false
            pendingRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingRefreshRunnable = null
        }
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cb != null) runCatching { cm?.unregisterNetworkCallback(cb) }
        if (vpnCb != null) runCatching { cm?.unregisterNetworkCallback(vpnCb) }
        if (wifiCb != null) runCatching { cm?.unregisterNetworkCallback(wifiCb) }
    }

    private fun computeMonitorNetworkKey(appCtx: Context): String {
        val snap = readWifiSnapshot(appCtx)
        val onWifi = snap.network != null
        val onVpn = LanNetwork.hasActiveVpn(appCtx)
        val handle = snap.network?.networkHandle ?: 0L
        synchronized(monitorLock) {
            lastMonitorVpn = onVpn
            lastMonitorTransportKey = formatTransportKey(handle, onWifi, onVpn)
        }
        return formatNetworkKey(handle, onWifi, onVpn, snap.fingerprint)
    }

    private fun scheduleRefreshIfChanged(appCtx: Context, force: Boolean = false) {
        LanNetwork.invalidateTetheredCache()
        val key = computeMonitorNetworkKey(appCtx)
        val shouldSchedule = synchronized(monitorLock) {
            if (!force && key == lastMonitorNetKey) {
                false
            } else {
                lastMonitorNetKey = key
                true
            }
        }
        if (shouldSchedule) {
            scheduleRefresh(appCtx)
        }
    }

    private fun scheduleRefresh(appCtx: Context) {
        synchronized(monitorLock) {
            if (!monitorRegistered.get()) return
            pendingRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            val task = Runnable {
                synchronized(monitorLock) { pendingRefreshRunnable = null }
                if (!monitorRegistered.get()) return@Runnable
                AppExecutors.io {
                    val prefs = AppPrefs.get(appCtx)
                    // Always invalidate per-device widget status cache on network transitions
                    WidgetConnectionStatus.clearCache()
                    // If both Wi-Fi and VPN dropped completely, clear stale probe cache & reap idle LAN sockets
                    if (LanNetwork.get(appCtx) == null && !LanNetwork.hasActiveVpn(appCtx)) {
                        clearProbeCache()
                        val btConnected = BluetoothHidClient.isSupported() &&
                            BluetoothHidClient.peekInstance()?.isConnected() == true
                        if (QuickAccessPrefs.isAutoHideWhenAway(prefs) &&
                            BluetoothWidgetService.isHoldingConnection() &&
                            !btConnected
                        ) {
                            BluetoothWidgetService.stopIfRunning(appCtx)
                        }
                        HeadlessIdleReaper.touchBackgroundActivity(appCtx)
                    } else if (!QuickAccessPrefs.isMiniRemoteEnabled(prefs)) {
                        // When Lock Screen Remote is off, still run a single quick probe if router/DNS
                        // changed on a matching subnet so widgets don't stay permanently stuck on "Away".
                        val probeTarget = QuickAccessPrefs.resolveControllableDevice(prefs, "")
                        if (needsAsyncProbe(appCtx, prefs, probeTarget)) {
                            checkTargetReachability(appCtx, prefs, probeTarget, allowQuickProbe = true)
                        }
                    }
                    NotificationMiniRemote.sync(appCtx, prefs, allowQuickProbe = true)
                    WidgetRenderer.refreshAll(appCtx)
                }
            }
            pendingRefreshRunnable = task
            mainHandler.postDelayed(task, MONITOR_DEBOUNCE_MS)
        }
    }
}
