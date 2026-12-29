package com.nic.lgpower.core.network

import com.nic.lgpower.core.AppExecutors

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * The TV is only reachable over the local network. When Android's default
 * network is cellular (it falls back to mobile data whenever the Wi-Fi fails
 * internet validation), unbound sockets route over mobile data and never reach
 * the TV — discovery finds nothing and commands time out. All LAN traffic is
 * therefore explicitly bound to the Wi-Fi/Ethernet network.
 */
object LanNetwork {

    private fun isUsableLan(caps: NetworkCapabilities?): Boolean {
        if (caps == null) return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        ) {
            return false
        }
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    @Suppress("DEPRECATION") // allNetworks fallback needed when activeNetwork is cellular/VPN
    fun get(context: Context): Network? = try {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork
        if (active != null && isUsableLan(cm.getNetworkCapabilities(active))) {
            active
        } else {
            cm.allNetworks.firstOrNull { n -> isUsableLan(cm.getNetworkCapabilities(n)) }
        }
    } catch (_: Exception) {
        // Null falls back to unbound sockets (pre-bind behavior) — degraded, never fatal
        null
    }

    /** Returns true when Android currently has an active VPN transport (Tailscale, WireGuard, etc.). */
    @Suppress("DEPRECATION")
    fun hasActiveVpn(context: Context): Boolean = try {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork
        if (active != null &&
            cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        ) {
            true
        } else {
            cm.allNetworks.any { n ->
                cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }
    } catch (_: Exception) {
        false
    }

    /**
     * Pure routing decision for [networkForTarget]. Returns `true` when sockets to [targetHost]
     * must stay unbound so Android's system routing table sends them over a tethered hotspot,
     * Tailscale (`100.64.0.0/10` / `fd7a:115c:a1e0::/48`), or an active WireGuard / VPN tunnel
     * instead of bypassing the tunnel via raw Wi-Fi binding.
     */
    internal fun shouldBypassLanBinding(
        targetHost: String?,
        hasActiveVpn: Boolean,
        lanSubnets: List<Pair<String, Int>>,
        isTethered: Boolean = false,
    ): Boolean {
        if (isTethered) return true
        val host = LanHostValidator.sanitizeHost(targetHost)
        if (host.isEmpty()) return false
        if (LanHostValidator.isTailscaleAddress(host)) return true
        if (!hasActiveVpn) return false
        // mDNS `.local` names and link-local IPv6 (`fe80::`) are strictly local-link LAN targets
        val lower = host.lowercase(java.util.Locale.ROOT)
        if (lower.endsWith(".local") || lower.startsWith("fe80:")) return false
        if (lanSubnets.isEmpty()) return true
        val onLocalLanSubnet = lanSubnets.any { (localIp, prefix) ->
            HomeNetworkDetector.isSameSubnet(localIp, prefix, host)
        }
        return !onLocalLanSubnet
    }

    /**
     * Returns the [Network] to bind a socket to when connecting to [targetHost], or `null` to
     * leave the socket unbound so Android routes through a tethered hotspot, Tailscale, or
     * WireGuard / VPN tunnel.
     *
     * When a full-tunnel VPN is active on Wi-Fi and [targetHost] sits on the local Wi-Fi subnet,
     * the Wi-Fi [Network] is still returned so local LAN TVs keep working alongside the VPN.
     */
    fun networkForTarget(context: Context, targetHost: String?): Network? {
        val host = LanHostValidator.sanitizeHost(targetHost)
        if (host.isNotEmpty() && LanHostValidator.isTailscaleAddress(host)) return null
        if (host.isNotEmpty() && isTethered(context, host)) return null
        val lan = get(context) ?: return null
        if (host.isEmpty()) return lan
        val vpnActive = hasActiveVpn(context)
        if (!vpnActive) return lan
        val lanSubnets = ipv4SubnetsOf(context, lan)
        return if (shouldBypassLanBinding(host, hasActiveVpn = true, lanSubnets = lanSubnets, isTethered = false)) {
            null
        } else {
            lan
        }
    }

    private fun ipv4SubnetsOf(context: Context, network: Network): List<Pair<String, Int>> = try {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { la ->
            val addr = la.address as? Inet4Address ?: return@mapNotNull null
            val host = addr.hostAddress ?: return@mapNotNull null
            if (addr.isLoopbackAddress) return@mapNotNull null
            host to la.prefixLength.coerceIn(1, 32)
        }
    } catch (_: Exception) {
        emptyList()
    }

    private const val TETHERED_CACHE_TTL_MS = 4_000L
    private val tetheredCacheLock = Any()
    @Volatile private var cachedTetheredSubnets: List<Pair<Inet4Address, Int>> = emptyList()
    @Volatile private var cachedTetheredAtMs: Long = Long.MIN_VALUE

    /** Clears the short-lived tethered interface cache (called when connectivity changes). */
    fun invalidateTetheredCache() {
        cachedTetheredAtMs = Long.MIN_VALUE
    }

    /**
     * IPv4 addresses of the phone's own hotspot interfaces. A hotspot is not a
     * ConnectivityManager network, so it never shows up in [get]; it is an up interface
     * with a private address that no known network owns. Android routes tethered
     * subnets for unbound sockets, so traffic to them must NOT be bound to [get].
     */
    @Suppress("DEPRECATION")
    fun tetheredSubnets(context: Context): List<Pair<Inet4Address, Int>> {
        val now = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }
        val age = now - cachedTetheredAtMs
        if (cachedTetheredAtMs != Long.MIN_VALUE && age in 0 until TETHERED_CACHE_TTL_MS) {
            return cachedTetheredSubnets
        }
        return synchronized(tetheredCacheLock) {
            val age2 = now - cachedTetheredAtMs
            if (cachedTetheredAtMs != Long.MIN_VALUE && age2 in 0 until TETHERED_CACHE_TTL_MS) {
                return@synchronized cachedTetheredSubnets
            }
            val fresh = try {
                val cm = context.applicationContext
                    .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val owned = cm.allNetworks
                    .flatMap { n -> cm.getLinkProperties(n)?.linkAddresses?.map { it.address } ?: emptyList() }
                    .toSet()
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                    .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                    .flatMap { it.interfaceAddresses }
                    .mapNotNull { ia ->
                        val addr = ia.address as? Inet4Address ?: return@mapNotNull null
                        if (addr.isSiteLocalAddress && addr !in owned) {
                            addr to ia.networkPrefixLength.toInt().coerceIn(1, 32)
                        } else null
                    }
            } catch (_: Exception) {
                emptyList()
            }
            cachedTetheredSubnets = fresh
            cachedTetheredAtMs = now
            fresh
        }
    }

    fun tetheredAddresses(context: Context): List<Inet4Address> =
        tetheredSubnets(context).map { it.first }

    fun isTethered(context: Context, ip: String): Boolean =
        isAnyTethered(context, listOf(ip))

    fun isAnyTethered(context: Context, ips: Collection<String>): Boolean {
        if (ips.isEmpty()) return false
        val subnets = tetheredSubnets(context)
        if (subnets.isEmpty()) return false
        return ips.any { targetIp ->
            subnets.any { (localAddr, prefix) ->
                val localIp = localAddr.hostAddress ?: return@any false
                HomeNetworkDetector.isSameSubnet(localIp, prefix, targetIp)
            }
        }
    }

    /** Returns the primary IPv4 address for [network] (or first up non-loopback interface). */
    fun getLocalIpv4(context: Context, network: Network?, lanOnly: Boolean): Inet4Address? {
        if (network != null) {
            val cm = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.getLinkProperties(network)?.linkAddresses
                ?.map { it.address }
                ?.filterIsInstance<Inet4Address>()
                ?.firstOrNull()
                ?.let { return it }
        }
        if (lanOnly) return null
        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.asSequence()
                ?.filter { it.isUp && !it.isLoopback }
                ?.flatMap { it.inetAddresses.asSequence() }
                ?.filterIsInstance<Inet4Address>()
                ?.firstOrNull()
        }.getOrNull()
    }

    /**
     * Scans all hosts in [local]'s /24 subnet for an open TCP [port] using the shared bounded
     * [AppExecutors.scan] pool, collecting responsive IPv4 strings into [out].
     */
    fun scanSubnetPort(
        local: Inet4Address,
        network: Network?,
        port: Int,
        connectTimeoutMs: Int,
        budgetMs: Long,
        out: MutableSet<String>,
        skipSelf: Boolean = false,
    ) {
        val base = local.address
        val myLast = base[3].toInt() and 0xFF
        val hosts = (1..254).filter { !skipSelf || it != myLast }
        val deadline = System.currentTimeMillis() + budgetMs
        AppExecutors.runParallel(hosts, timeoutMs = budgetMs) { host ->
            if (System.currentTimeMillis() >= deadline) return@runParallel
            val hostBytes = byteArrayOf(base[0], base[1], base[2], host.toByte())
            runCatching {
                val socket = network?.socketFactory?.createSocket() ?: java.net.Socket()
                socket.use {
                    it.connect(
                        java.net.InetSocketAddress(java.net.InetAddress.getByAddress(hostBytes), port),
                        connectTimeoutMs,
                    )
                }
                out.add(hostBytes.joinToString(".") { b -> (b.toInt() and 0xFF).toString() })
            }
        }
    }
}
