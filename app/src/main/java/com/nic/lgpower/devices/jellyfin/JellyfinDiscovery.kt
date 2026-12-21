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
import java.util.LinkedHashMap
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

    private const val UDP_SCAN_MS = 1600L
    private const val TCP_BUDGET_MS = 1800L

    /** Blocking — call on a background thread. */
    fun discover(context: Context): List<FoundJellyfin> {
        val found = ConcurrentHashMap<String, FoundJellyfin>()
        val tcpOpenHosts = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        val network = LanNetwork.get(context)
        val local = LanNetwork.getLocalIpv4(context, network, lanOnly = false)

        val latch = CountDownLatch(2)

        // Channel 1: Official Jellyfin UDP port-7359 broadcast
        AppExecutors.io {
            try {
                val query = JellyfinProto.DISCOVERY_QUERY.toByteArray(Charsets.UTF_8)
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    sock.soTimeout = 300
                    runCatching { network?.bindSocket(sock) }

                    val targets = LinkedHashSet<InetAddress>().apply {
                        runCatching { add(InetAddress.getByName("255.255.255.255")) }
                        local?.let { addr ->
                            val b = addr.address
                            runCatching {
                                add(InetAddress.getByAddress(byteArrayOf(b[0], b[1], b[2], 255.toByte())))
                            }
                        }
                    }
                    for (dest in targets) {
                        runCatching {
                            sock.send(DatagramPacket(query, query.size, dest, JellyfinProto.DISCOVERY_PORT))
                        }
                    }

                    val buf = ByteArray(2048)
                    val deadline = System.currentTimeMillis() + UDP_SCAN_MS
                    while (System.currentTimeMillis() < deadline) {
                        val pkt = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(pkt)
                        } catch (_: SocketTimeoutException) {
                            continue
                        } catch (_: Exception) {
                            break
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
            } catch (_: Exception) {
            } finally {
                latch.countDown()
            }
        }

        // Channel 2: Parallel /24 TCP scan on Jellyfin's default HTTP port 8096
        AppExecutors.io {
            try {
                if (local != null) {
                    LanNetwork.scanSubnetPort(
                        local = local,
                        network = network,
                        port = JellyfinProto.DEFAULT_PORT,
                        connectTimeoutMs = 260,
                        budgetMs = TCP_BUDGET_MS,
                        out = tcpOpenHosts,
                    )
                }
            } catch (_: Exception) {
            } finally {
                latch.countDown()
            }
        }

        latch.await(2_600L, TimeUnit.MILLISECONDS)

        // Channel 3: Include already-saved LAN device hosts (e.g. a Wi-Fi PC running Jellyfin)
        val probeCandidates = LinkedHashSet<String>()
        tcpOpenHosts.forEach { probeCandidates.add(it) }
        runCatching {
            TvStore.list(AppPrefs.get(context)).forEach { tv ->
                val host = tv.hostAddress
                if (host.isNotBlank() && LanHostValidator.isPrivateLanHost(host)) {
                    probeCandidates.add(host)
                }
            }
        }

        // Verify candidate hosts via unauthenticated GET /System/Info/Public
        val unverified = probeCandidates.filter { host ->
            found.keys.none { addr -> addr == host || addr.startsWith("$host:") || addr.contains("://$host:") }
        }
        if (unverified.isNotEmpty()) {
            val client = JellyfinClient(context)
            val verifyLatch = CountDownLatch(unverified.size)
            for (host in unverified) {
                AppExecutors.io {
                    try {
                        val info = client.probePublicInfo(host)
                        if (info != null) {
                            val ep = JellyfinProto.parseEndpoint(host)
                            if (ep != null) {
                                found.putIfAbsent(
                                    ep.formatted(),
                                    FoundJellyfin(
                                        address = ep.formatted(),
                                        name = info.first,
                                        serverId = info.second,
                                    ),
                                )
                            }
                        }
                    } finally {
                        verifyLatch.countDown()
                    }
                }
            }
            verifyLatch.await(1_600L, TimeUnit.MILLISECONDS)
        }

        return LinkedHashMap(found).values.toList()
    }

    /** Probes a known LAN IP on default port 8096 via `/System/Info/Public`. */
    fun probeHost(context: Context, hostIp: String): FoundJellyfin? {
        val ep = JellyfinProto.parseEndpoint(hostIp) ?: return null
        val client = JellyfinClient(context)
        val info = client.probePublicInfo(ep.formatted()) ?: return null
        return FoundJellyfin(
            address = ep.formatted(),
            name = info.first,
            serverId = info.second,
        )
    }
}
