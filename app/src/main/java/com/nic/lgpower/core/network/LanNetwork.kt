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

    /**
     * IPv4 addresses of the phone's own hotspot interfaces. A hotspot is not a
     * ConnectivityManager network, so it never shows up in [get]; it is an up interface
     * with a private address that no known network owns. Android routes tethered
     * subnets for unbound sockets, so traffic to them must NOT be bound to [get].
     */
    @Suppress("DEPRECATION")
    fun tetheredSubnets(context: Context): List<Pair<Inet4Address, Int>> = try {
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
