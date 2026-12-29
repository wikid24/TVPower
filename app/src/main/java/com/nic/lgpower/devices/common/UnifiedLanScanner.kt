package com.nic.lgpower.devices.common

import android.content.Context
import android.net.Network
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Unified, router-friendly LAN TCP host & multi-port scanner used by Setup Discovery.
 *
 * Replaces 9 simultaneous brute-force `/24` TCP sweeps (~2,300 concurrent SYNs across 256 threads)
 * with a single paced 48-socket live-host sweep + targeted multi-port probes on confirmed live hosts:
 *
 * 1. **Single `/24` primary sweep (port 8096, 48 sockets max):**
 *    - `SYN-ACK` → host is live AND has Jellyfin's default port open.
 *    - `TCP RST` (`ECONNREFUSED`, ~2–10 ms) → host is live (Linux/Android/TV/Pi/NAS), eliminating
 *      the need to re-scan empty IPs across 8 other brand ports.
 *    - `Timeout` / `NoRouteToHost` → empty IP or stealth-firewalled host.
 * 2. **Targeted multi-port probe on confirmed live hosts only:** checks all brand service ports
 *    (including multi-instance Docker ports `8096–8099` and `8080/8081/80/8090`) on live IPs in
 *    <200 ms total.
 * 3. **Unified paced fallback sweep on non-live IPs:** sweeps stealth-firewalled brand ports
 *    (`6466` Shield/Android TV, `5555` Fire TV, `7345` Vizio, `3001` LG webOS, `8001` Samsung,
 *    `8060` Roku, `8080` Kodi, `32500` Plex) under a single shared concurrency cap so hosts that
 *    silently drop closed-port SYNs are still discovered without flooding Wi-Fi.
 */
internal object UnifiedLanScanner {

    enum class ConnectOutcome {
        OPEN,
        LIVE_REFUSED,
        TIMEOUT_OR_UNREACHABLE,
    }

    data class LiveSweepResult(
        val primaryOpenHosts: Set<String>,
        val liveHosts: Set<String>,
        val scannedSubnets: List<Pair<Inet4Address, Network?>>,
    )

    private const val SWEEP_CONCURRENCY = 48

    /** Classifies a `Socket.connect()` failure into live (`ECONNREFUSED` RST) vs unreachable/timeout. */
    internal fun classifyConnectError(error: Throwable): ConnectOutcome {
        if (error is ConnectException) {
            val msg = error.message.orEmpty()
            if (msg.contains("refused", ignoreCase = true) || msg.contains("ECONNREFUSED", ignoreCase = true)) {
                return ConnectOutcome.LIVE_REFUSED
            }
        }
        return ConnectOutcome.TIMEOUT_OR_UNREACHABLE
    }

    /** Probes one resolved `(address, port)` over [network] and classifies OPEN vs LIVE_REFUSED vs TIMEOUT. */
    private fun probeTcpAddress(
        network: Network?,
        address: InetAddress,
        port: Int,
        timeoutMs: Int,
    ): ConnectOutcome {
        if (port !in 1..65535) return ConnectOutcome.TIMEOUT_OR_UNREACHABLE
        return try {
            val sock = network?.socketFactory?.createSocket() ?: Socket()
            sock.use {
                it.connect(InetSocketAddress(address, port), timeoutMs)
            }
            ConnectOutcome.OPEN
        } catch (t: Throwable) {
            classifyConnectError(t)
        }
    }

    /** Returns true only if a resolved [InetAddress] is itself a private LAN IP (defends against `.local` DNS rebinding). */
    internal fun isPrivateResolvedAddress(address: InetAddress): Boolean {
        val ip = address.hostAddress?.substringBefore('%').orEmpty()
        return ip.isNotBlank() && LanHostValidator.isPrivateLanHost(ip)
    }

    /** Probes one `(host, port)` over [network] and classifies OPEN vs LIVE_REFUSED vs TIMEOUT. */
    fun probeTcp(
        network: Network?,
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ConnectOutcome {
        if (!LanHostValidator.isPrivateLanHost(host) || port !in 1..65535) {
            return ConnectOutcome.TIMEOUT_OR_UNREACHABLE
        }
        val resolved = runCatching {
            network?.getByName(host) ?: InetAddress.getByName(host)
        }.getOrNull() ?: return ConnectOutcome.TIMEOUT_OR_UNREACHABLE
        if (!isPrivateResolvedAddress(resolved)) {
            return ConnectOutcome.TIMEOUT_OR_UNREACHABLE
        }
        return probeTcpAddress(network, resolved, port, timeoutMs)
    }

    /** Collects the primary private-LAN IPv4 subnet plus any distinct private tethered hotspot subnets. */
    fun collectSubnets(context: Context, lanOnly: Boolean = false): List<Pair<Inet4Address, Network?>> {
        val network = LanNetwork.get(context)
        val local = LanNetwork.getLocalIpv4(context, network, lanOnly)
            ?.takeIf { isPrivateResolvedAddress(it) }
        val subnets = ArrayList<Pair<Inet4Address, Network?>>(2)
        if (local != null) subnets.add(local to network)
        val tethered = LanNetwork.tetheredAddresses(context)
            .filter { isPrivateResolvedAddress(it) }
            .filter { local == null || !it.address.copyOf(3).contentEquals(local.address.copyOf(3)) }
        for (t in tethered) subnets.add(t to null)
        return subnets
    }

    /**
     * Sweeps each LAN `/24` subnet ONCE on [primaryPort] (default Jellyfin `8096`) at a
     * router-friendly concurrency (`48` sockets max) under a single shared [budgetMs] deadline,
     * returning both hosts open on [primaryPort] and all hosts confirmed alive via `TCP RST`.
     */
    fun sweepLiveHosts(
        context: Context,
        primaryPort: Int = 8096,
        connectTimeoutMs: Int = 340,
        budgetMs: Long = 3_600L,
        isCancelled: () -> Boolean = { false },
    ): LiveSweepResult {
        val subnets = collectSubnets(context, lanOnly = false)
            .filter { (local, _) -> isPrivateResolvedAddress(local) }
        if (subnets.isEmpty() || isCancelled()) {
            return LiveSweepResult(emptySet(), emptySet(), subnets)
        }
        val primaryOpen = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        val live = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        val overallDeadline = System.currentTimeMillis() + budgetMs

        for ((idx, entry) in subnets.withIndex()) {
            val (local, network) = entry
            val remTotal = overallDeadline - System.currentTimeMillis()
            if (isCancelled() || remTotal <= 0L) break
            val remainingSubnets = (subnets.size - idx).coerceAtLeast(1)
            val sliceBudget = (remTotal / remainingSubnets).coerceAtLeast(minOf(remTotal, 1_500L))
            val base = local.address
            val myLast = base[3].toInt() and 0xFF
            val hosts = (1..254).filter { it != myLast }
            val sliceDeadline = System.currentTimeMillis() + sliceBudget
            AppExecutors.runParallel(
                items = hosts,
                timeoutMs = sliceBudget,
                maxConcurrency = SWEEP_CONCURRENCY,
            ) { hostOctet ->
                if (isCancelled() || System.currentTimeMillis() >= sliceDeadline) return@runParallel
                val hostBytes = byteArrayOf(base[0], base[1], base[2], hostOctet.toByte())
                val ip = hostBytes.joinToString(".") { b -> (b.toInt() and 0xFF).toString() }
                val outcome = try {
                    val sock = network?.socketFactory?.createSocket() ?: Socket()
                    sock.use {
                        it.connect(InetSocketAddress(InetAddress.getByAddress(hostBytes), primaryPort), connectTimeoutMs)
                    }
                    ConnectOutcome.OPEN
                } catch (t: Throwable) {
                    classifyConnectError(t)
                }
                when (outcome) {
                    ConnectOutcome.OPEN -> {
                        primaryOpen.add(ip)
                        live.add(ip)
                    }
                    ConnectOutcome.LIVE_REFUSED -> {
                        live.add(ip)
                    }
                    ConnectOutcome.TIMEOUT_OR_UNREACHABLE -> Unit
                }
            }
        }
        return LiveSweepResult(
            primaryOpenHosts = primaryOpen.toSet(),
            liveHosts = live.toSet(),
            scannedSubnets = subnets,
        )
    }

    /** Reconstructs resolved host entries in the caller's exact priority order. */
    internal fun orderResolvedHosts(
        orderedHosts: List<String>,
        resolvedByHost: Map<String, Pair<InetAddress, Network?>>,
    ): List<Triple<String, InetAddress, Network?>> =
        orderedHosts.mapNotNull { host ->
            resolvedByHost[host]?.let { (addr, net) -> Triple(host, addr, net) }
        }

    /**
     * Probes every `(host, port)` pair in parallel on confirmed [hosts] (typically 5–25 live LAN
     * devices), resolving each unique host once on its proper [LanNetwork.networkForTarget] (so
     * Tailscale/VPN routing works and offline `.local` names never block 15× in DNS).
     */
    fun probeOpenPortsOnHosts(
        context: Context,
        hosts: Collection<String>,
        ports: IntArray,
        connectTimeoutMs: Int = 350,
        budgetMs: Long = 2_000L,
        isCancelled: () -> Boolean = { false },
    ): Map<Int, Set<String>> {
        val cleanHosts = hosts.map { LanHostValidator.sanitizeHost(it) }
            .filter { it.isNotBlank() && LanHostValidator.isPrivateLanHost(it) }
            .distinct()
        if (cleanHosts.isEmpty() || ports.isEmpty() || isCancelled()) return emptyMap()

        // Resolve each host once (numeric literals resolve instantly without DNS; `.local` resolves
        // once on the target Wi-Fi network instead of repeating across all 15 ports), validating the
        // resolved IP against private-LAN ranges and preserving the caller's `cleanHosts` priority
        // order so offline saved IPs never starve confirmed live hosts of the scan budget.
        val resolvedByHost = ConcurrentHashMap<String, Pair<InetAddress, Network?>>()
        AppExecutors.runParallel(cleanHosts, timeoutMs = 800L, maxConcurrency = 16) { host ->
            if (isCancelled()) return@runParallel
            val targetNet = LanNetwork.networkForTarget(context, host)
            val addr = runCatching {
                targetNet?.getByName(host) ?: InetAddress.getByName(host)
            }.getOrNull() ?: return@runParallel
            if (!isPrivateResolvedAddress(addr)) return@runParallel
            resolvedByHost[host] = addr to targetNet
        }
        val resolvedHosts = orderResolvedHosts(cleanHosts, resolvedByHost)
        if (resolvedHosts.isEmpty() || isCancelled()) return emptyMap()

        val openByPort = ConcurrentHashMap<Int, MutableSet<String>>()
        val pairs = ArrayList<Pair<Triple<String, InetAddress, Network?>, Int>>(resolvedHosts.size * ports.size)
        for (entry in resolvedHosts) {
            for (p in ports) pairs.add(entry to p)
        }
        val deadline = System.currentTimeMillis() + budgetMs
        AppExecutors.runParallel(
            items = pairs,
            timeoutMs = budgetMs,
            maxConcurrency = SWEEP_CONCURRENCY,
        ) { (entry, port) ->
            if (isCancelled() || System.currentTimeMillis() >= deadline) return@runParallel
            val (host, addr, targetNet) = entry
            if (probeTcpAddress(targetNet, addr, port, connectTimeoutMs) == ConnectOutcome.OPEN) {
                openByPort.computeIfAbsent(port) {
                    Collections.newSetFromMap(ConcurrentHashMap())
                }.add(host)
            }
        }
        return openByPort.mapValues { it.value.toSet() }
    }

    /**
     * Paced multi-port `/24` fallback sweep skipping [excludeHosts] (already checked live hosts),
     * used for stealth-firewalled hosts that silently drop SYNs on closed ports. Shares a single
     * [maxConcurrency] socket cap across all [ports] in priority order and allocates
     * [perSubnetBudgetMs] per private subnet (up to 2 subnets) so tail ports are never starved on
     * multi-subnet (Wi-Fi + hotspot) setups or under realistic socket overhead.
     */
    fun sweepRemainingHostsForPorts(
        subnets: List<Pair<Inet4Address, Network?>>,
        ports: IntArray,
        excludeHosts: Set<String>,
        connectTimeoutMs: Int = 200,
        perSubnetBudgetMs: Long = 8_600L,
        maxConcurrency: Int = 56,
        isCancelled: () -> Boolean = { false },
    ): Map<Int, Set<String>> {
        val validPorts = ports.filter { it in 1..65535 }.distinct()
        val privateSubnets = subnets.filter { (local, _) -> isPrivateResolvedAddress(local) }.take(2)
        if (privateSubnets.isEmpty() || validPorts.isEmpty() || isCancelled()) return emptyMap()
        val foundByPort = ConcurrentHashMap<Int, MutableSet<String>>()
        for ((local, network) in privateSubnets) {
            if (isCancelled()) break
            val base = local.address
            val myLast = base[3].toInt() and 0xFF
            val hostTargets = (1..254).mapNotNull { octet ->
                if (octet == myLast) return@mapNotNull null
                val bytes = byteArrayOf(base[0], base[1], base[2], octet.toByte())
                val ip = bytes.joinToString(".") { b -> (b.toInt() and 0xFF).toString() }
                if (ip in excludeHosts) null else (bytes to ip)
            }
            if (hostTargets.isEmpty()) continue
            val probes = ArrayList<Triple<ByteArray, String, Int>>(hostTargets.size * validPorts.size)
            for (port in validPorts) {
                for ((bytes, ip) in hostTargets) {
                    probes.add(Triple(bytes, ip, port))
                }
            }
            val sliceDeadline = System.currentTimeMillis() + perSubnetBudgetMs
            AppExecutors.runParallel(
                items = probes,
                timeoutMs = perSubnetBudgetMs,
                maxConcurrency = maxConcurrency,
            ) { (bytes, ip, port) ->
                if (isCancelled() || System.currentTimeMillis() >= sliceDeadline) return@runParallel
                runCatching {
                    val sock = network?.socketFactory?.createSocket() ?: Socket()
                    sock.use {
                        it.connect(InetSocketAddress(InetAddress.getByAddress(bytes), port), connectTimeoutMs)
                    }
                    foundByPort.computeIfAbsent(port) {
                        Collections.newSetFromMap(ConcurrentHashMap())
                    }.add(ip)
                }
            }
        }
        return foundByPort.mapValues { it.value.toSet() }
    }
}
