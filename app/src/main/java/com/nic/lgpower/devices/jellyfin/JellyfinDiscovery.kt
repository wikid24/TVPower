package com.nic.lgpower.devices.jellyfin

import android.content.Context
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Discovers local-LAN Jellyfin servers via three complementary channels:
 * 1) Official UDP broadcast on port 7359 (`"who is JellyfinServer?"`) — finds servers on any custom port,
 * 2) Parallel `/24` TCP port 8096 subnet scan — finds Docker/NAS/Windows-Firewall servers where UDP 7359 is blocked,
 * 3) Direct port 8096 / 8920 probe on already-saved LAN hosts (e.g. a saved Windows/Linux PC).
 */
internal object JellyfinDiscovery {

    data class FoundJellyfin(
        val address: String,
        val name: String,
        val serverId: String,
    )

    private const val UDP_SCAN_MS = 2_000L
    private const val TCP_BUDGET_MS = 3_600L
    /** Default port plus common adjacent Docker/multi-instance Jellyfin ports. */
    internal val EXTRA_PORTS = intArrayOf(8096, 8097, 8098, 8099)

    /** Blocking — call on a background thread. */
    fun discover(context: Context, includeSubnetScan: Boolean = true): List<FoundJellyfin> {
        val found = ConcurrentHashMap<String, FoundJellyfin>()
        val tcpOpenHosts = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        val network = LanNetwork.get(context)
        val local = LanNetwork.getLocalIpv4(context, network, lanOnly = false)
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        val multicastLock = runCatching {
            wifi?.createMulticastLock("tvpower_jellyfin_udp")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        try {
            val runTcp = includeSubnetScan && local != null
            val latch = CountDownLatch(if (runTcp) 2 else 1)

            // Channel 1: Official Jellyfin UDP port-7359 broadcast (2 spaced rounds to survive initial scan burst)
            AppExecutors.io {
                try {
                    val query = JellyfinProto.DISCOVERY_QUERY.toByteArray(Charsets.UTF_8)
                    DatagramSocket().use { sock ->
                        sock.broadcast = true
                        runCatching { network?.bindSocket(sock) }

                        val targets = collectBroadcastTargets(context, network, local)
                        val buf = ByteArray(2048)
                        val roundMs = UDP_SCAN_MS / 2
                        repeat(2) {
                            for (dest in targets) {
                                runCatching {
                                    sock.send(DatagramPacket(query, query.size, dest, JellyfinProto.DISCOVERY_PORT))
                                }
                            }
                            val roundDeadline = System.currentTimeMillis() + roundMs
                            while (true) {
                                val rem = (roundDeadline - System.currentTimeMillis()).toInt()
                                if (rem <= 0) break
                                sock.soTimeout = rem.coerceAtLeast(1)
                                val pkt = DatagramPacket(buf, buf.size)
                                try {
                                    sock.receive(pkt)
                                } catch (_: SocketTimeoutException) {
                                    break
                                } catch (_: Exception) {
                                    return@repeat
                                }
                                val senderIp = pkt.address?.hostAddress
                                val body = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                                val parsed = JellyfinProto.parseDiscoveryResponse(body, senderIp) ?: continue
                                found.putIfAbsent(
                                    parsed.address,
                                    FoundJellyfin(
                                        address = parsed.address,
                                        name = parsed.name,
                                        serverId = parsed.serverId,
                                    ),
                                )
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }

            // Channel 2: Parallel /24 TCP scan on Jellyfin's default HTTP port 8096
            if (runTcp) {
                AppExecutors.io {
                    try {
                        LanNetwork.scanSubnetPort(
                            local = local,
                            network = network,
                            port = JellyfinProto.DEFAULT_PORT,
                            connectTimeoutMs = 350,
                            budgetMs = TCP_BUDGET_MS,
                            out = tcpOpenHosts,
                        )
                    } catch (_: Exception) {
                    } finally {
                        latch.countDown()
                    }
                }
            }

            latch.await(if (runTcp) 4_000L else UDP_SCAN_MS + 400L, TimeUnit.MILLISECONDS)
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
        }

        // Channel 3: Probe default + adjacent multi-instance Docker ports (8096–8099) on every
        // host found via TCP/UDP (prioritized first) and on already-saved LAN device hosts.
        val probeHosts = LinkedHashSet<String>()
        tcpOpenHosts.forEach { probeHosts.add(it) }
        found.keys.forEach { addr ->
            val h = LanHostValidator.sanitizeHost(addr)
            if (h.isNotBlank() && LanHostValidator.isPrivateLanHost(h)) probeHosts.add(h)
        }
        runCatching {
            TvStore.list(AppPrefs.get(context)).forEach { tv ->
                val host = tv.hostAddress
                if (host.isNotBlank() && LanHostValidator.isPrivateLanHost(host)) {
                    probeHosts.add(host)
                }
            }
        }

        val unverifiedEndpoints = ArrayList<Triple<String, Int, Boolean>>()
        for (host in probeHosts) {
            for (port in EXTRA_PORTS) {
                val ep = JellyfinProto.Endpoint(host = host, port = port)
                val formatted = ep.formatted()
                if (!found.containsKey(formatted)) {
                    val alreadyTcpOpen = port == JellyfinProto.DEFAULT_PORT && host in tcpOpenHosts
                    unverifiedEndpoints.add(Triple(host, port, alreadyTcpOpen))
                }
            }
        }

        // Verify candidate host:port endpoints on AppExecutors.scan (not the smaller io pool) with
        // a fast 350 ms TCP pre-check on unconfirmed ports so offline/firewalled saved hosts never
        // stall verification of live Jellyfin instances.
        if (unverifiedEndpoints.isNotEmpty()) {
            val client = JellyfinClient(context)
            AppExecutors.runParallel(unverifiedEndpoints, timeoutMs = 2_400L, maxConcurrency = 32) { (host, port, alreadyOpen) ->
                if (!alreadyOpen && !isTcpPortOpen(network, host, port)) {
                    return@runParallel
                }
                val ep = JellyfinProto.Endpoint(host = host, port = port)
                val formatted = ep.formatted()
                val info = client.probePublicInfo(formatted) ?: return@runParallel
                found.putIfAbsent(
                    formatted,
                    FoundJellyfin(
                        address = formatted,
                        name = info.first,
                        serverId = info.second,
                    ),
                )
            }
        }

        return deduplicateByServerId(found.values)
    }

    private fun isTcpPortOpen(
        network: android.net.Network?,
        host: String,
        port: Int,
    ): Boolean = runCatching {
        val sock = network?.socketFactory?.createSocket() ?: java.net.Socket()
        sock.use {
            it.connect(java.net.InetSocketAddress(host, port), 350)
        }
        true
    }.getOrDefault(false)

    /**
     * Collapses dual-NIC duplicates of the exact same Jellyfin instance (same non-blank `serverId`,
     * e.g. Ethernet + Wi-Fi on a Raspberry Pi) while preserving multiple distinct containers/ports
     * on the same host (each has its own unique `serverId`).
     */
    internal fun deduplicateByServerId(items: Collection<FoundJellyfin>): List<FoundJellyfin> {
        val sorted = items.sortedBy { it.address }
        val seenIds = HashSet<String>()
        val result = ArrayList<FoundJellyfin>(sorted.size)
        for (item in sorted) {
            val sid = item.serverId.trim()
            if (sid.isNotEmpty()) {
                if (!seenIds.add(sid)) continue
            }
            result.add(item)
        }
        return result
    }

    private fun collectBroadcastTargets(
        context: Context,
        network: android.net.Network?,
        local: java.net.Inet4Address?,
    ): List<InetAddress> {
        val addrs = LinkedHashSet<InetAddress>()
        runCatching { addrs.add(InetAddress.getByName("255.255.255.255")) }
        if (network != null) {
            runCatching {
                val cm = context.applicationContext
                    .getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                cm.getLinkProperties(network)?.linkAddresses?.forEach { la ->
                    val ip = la.address
                    val prefix = la.prefixLength
                    if (ip is java.net.Inet4Address && prefix in 1..30) {
                        val raw = ip.address
                        val ipInt = ((raw[0].toInt() and 0xFF) shl 24) or
                            ((raw[1].toInt() and 0xFF) shl 16) or
                            ((raw[2].toInt() and 0xFF) shl 8) or
                            (raw[3].toInt() and 0xFF)
                        val mask = (-1) shl (32 - prefix)
                        val bcastInt = (ipInt and mask) or mask.inv()
                        addrs.add(
                            InetAddress.getByAddress(
                                byteArrayOf(
                                    ((bcastInt ushr 24) and 0xFF).toByte(),
                                    ((bcastInt ushr 16) and 0xFF).toByte(),
                                    ((bcastInt ushr 8) and 0xFF).toByte(),
                                    (bcastInt and 0xFF).toByte(),
                                ),
                            ),
                        )
                    }
                }
            }
        }
        local?.let { addr ->
            val b = addr.address
            runCatching {
                addrs.add(InetAddress.getByAddress(byteArrayOf(b[0], b[1], b[2], 255.toByte())))
            }
        }
        return addrs.toList()
    }
}
