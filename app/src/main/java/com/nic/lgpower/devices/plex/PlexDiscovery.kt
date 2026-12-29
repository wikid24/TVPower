package com.nic.lgpower.devices.plex

import android.content.Context
import android.net.wifi.WifiManager
import com.nic.lgpower.core.AppExecutors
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
 * Discovers local-LAN Plex clients (Plex for Android TV/Shield, Plex HTPC, Plex Desktop) via:
 * 1) Plex GDM (Good Day Mate) UDP queries on port 32412 (multicast `239.0.0.250` + broadcast),
 * 2) Parallel `/24` TCP port 32500 scan — catches players when routers block UDP multicast.
 */
internal object PlexDiscovery {

    data class FoundPlex(
        val address: String,
        val name: String,
        val resourceId: String,
        val product: String,
    )

    private const val UDP_SCAN_MS = 1600L
    private const val TCP_BUDGET_MS = 1800L

    /** Blocking — call on a background thread. */
    fun discover(context: Context, includeSubnetScan: Boolean = true): List<FoundPlex> {
        val found = ConcurrentHashMap<String, FoundPlex>()
        val tcpOpenHosts = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        val network = LanNetwork.get(context)
        val local = LanNetwork.getLocalIpv4(context, network, lanOnly = false)
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wifi?.createMulticastLock("tvpower_plex_gdm")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        try {
            val runTcp = includeSubnetScan && local != null
            val latch = CountDownLatch(if (runTcp) 2 else 1)

            // Channel 1: Plex GDM UDP port 32412
            AppExecutors.io {
                try {
                    val query = PlexProto.GDM_QUERY.toByteArray(Charsets.UTF_8)
                    DatagramSocket().use { sock ->
                        sock.broadcast = true
                        sock.soTimeout = 300
                        runCatching { network?.bindSocket(sock) }

                        val targets = LinkedHashSet<InetAddress>().apply {
                            runCatching { add(InetAddress.getByName(PlexProto.GDM_MULTICAST_ADDR)) }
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
                                sock.send(DatagramPacket(query, query.size, dest, PlexProto.GDM_PLAYER_PORT))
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
                            val senderIp = pkt.address?.hostAddress ?: continue
                            val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                            val parsed = PlexProto.parseGdmResponse(text, senderIp) ?: continue
                            found.putIfAbsent(
                                parsed.address,
                                FoundPlex(
                                    address = parsed.address,
                                    name = parsed.name,
                                    resourceId = parsed.resourceIdentifier,
                                    product = parsed.product,
                                ),
                            )
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }

            // Channel 2: Parallel /24 TCP scan on Plex Companion default port 32500
            if (runTcp) {
                AppExecutors.io {
                    try {
                        LanNetwork.scanSubnetPort(
                            local = local,
                            network = network,
                            port = PlexProto.DEFAULT_PORT,
                            connectTimeoutMs = 260,
                            budgetMs = TCP_BUDGET_MS,
                            out = tcpOpenHosts,
                        )
                    } catch (_: Exception) {
                    } finally {
                        latch.countDown()
                    }
                }
            }

            latch.await(2_600L, TimeUnit.MILLISECONDS)

            val unverified = tcpOpenHosts.filter { host ->
                found.keys.none { addr -> addr == host || addr.startsWith("$host:") }
            }
            if (unverified.isNotEmpty()) {
                val verifyLatch = CountDownLatch(unverified.size)
                for (host in unverified) {
                    AppExecutors.io {
                        try {
                            probeHost(context, host)?.let { hit ->
                                found.putIfAbsent(hit.address, hit)
                            }
                        } finally {
                            verifyLatch.countDown()
                        }
                    }
                }
                verifyLatch.await(1_400L, TimeUnit.MILLISECONDS)
            }
        } finally {
            runCatching { multicastLock?.release() }
        }
        return LinkedHashMap(found).values.toList()
    }

    /** Probes a known LAN host IP on port 32500 for an active Plex player. */
    fun probeHost(context: Context, hostIp: String): FoundPlex? {
        val ep = PlexProto.parseEndpoint(hostIp) ?: return null
        val client = PlexClient(context)
        val probed = client.probePlayer(ep.formatted(), "") ?: return null
        return FoundPlex(
            address = ep.formatted(),
            name = probed.first,
            resourceId = probed.second,
            product = "Plex",
        )
    }
}
