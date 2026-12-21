package com.nic.lgpower.devices.pc

import android.content.Context
import android.net.Network
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import com.nic.lgpower.core.network.LanNetwork

/**
 * Discovers TV Power Wi-Fi PC Server instances on the local Wi-Fi/Ethernet LAN (and phone hotspot)
 * via UDP broadcast on port [WifiPcProto.DISCOVERY_PORT] (47890).
 */
object WifiPcDiscovery {

    fun discover(context: Context, timeoutMs: Int = 1500): List<WifiPcProto.DiscoveredPc> {
        val found = LinkedHashMap<String, WifiPcProto.DiscoveredPc>()
        val lan = LanNetwork.get(context)
        val broadcasts = collectBroadcastAddresses(context, lan)

        // 1. Primary LAN (Wi-Fi / Ethernet) socket
        probeOnNetwork(lan, broadcasts, timeoutMs, found)

        // 2. If phone is hosting a hotspot, also probe unbound for tethered clients
        if (lan != null && LanNetwork.tetheredAddresses(context).isNotEmpty()) {
            probeOnNetwork(null, broadcasts, 600, found)
        }

        return found.values.toList()
    }

    private fun probeOnNetwork(
        network: Network?,
        broadcasts: List<InetAddress>,
        timeoutMs: Int,
        out: MutableMap<String, WifiPcProto.DiscoveredPc>,
    ) {
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket()
            sock.broadcast = true
            if (network != null) {
                runCatching { network.bindSocket(sock) }
            }
            val payload = WifiPcProto.DISCOVERY_MAGIC.toByteArray(StandardCharsets.UTF_8)
            // Send twice spaced slightly apart to survive UDP packet loss on busy Wi-Fi
            repeat(2) { round ->
                for (addr in broadcasts) {
                    runCatching {
                        sock.send(DatagramPacket(payload, payload.size, addr, WifiPcProto.DISCOVERY_PORT))
                    }
                }
                val deadline = System.currentTimeMillis() + (if (round == 0) timeoutMs / 2 else timeoutMs / 2)
                val buf = ByteArray(512)
                val pkt = DatagramPacket(buf, buf.size)
                while (true) {
                    val rem = (deadline - System.currentTimeMillis()).toInt()
                    if (rem <= 0) break
                    sock.soTimeout = rem.coerceAtLeast(1)
                    try {
                        sock.receive(pkt)
                        val senderIp = pkt.address?.hostAddress ?: continue
                        val msg = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8)
                        WifiPcProto.parseDiscoveryReply(msg, senderIp)?.let { pc ->
                            out[pc.ip] = pc
                        }
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { sock?.close() }
        }
    }

    private fun collectBroadcastAddresses(context: Context, lan: Network?): List<InetAddress> {
        val addrs = LinkedHashSet<InetAddress>()
        runCatching { addrs.add(InetAddress.getByName("255.255.255.255")) }
        // Compute exact subnet broadcast from ConnectivityManager LinkProperties (reliable on Android 11+/GrapheneOS)
        if (lan != null) {
            runCatching {
                val cm = context.applicationContext
                    .getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                cm.getLinkProperties(lan)?.linkAddresses?.forEach { la ->
                    val ip = la.address
                    val prefix = la.prefixLength
                    if (ip is Inet4Address && prefix in 1..30) {
                        val raw = ip.address
                        val ipInt = ((raw[0].toInt() and 0xFF) shl 24) or
                            ((raw[1].toInt() and 0xFF) shl 16) or
                            ((raw[2].toInt() and 0xFF) shl 8) or
                            (raw[3].toInt() and 0xFF)
                        val mask = (-1) shl (32 - prefix)
                        val bcastInt = (ipInt and mask) or mask.inv()
                        val bcastBytes = byteArrayOf(
                            ((bcastInt ushr 24) and 0xFF).toByte(),
                            ((bcastInt ushr 16) and 0xFF).toByte(),
                            ((bcastInt ushr 8) and 0xFF).toByte(),
                            (bcastInt and 0xFF).toByte(),
                        )
                        addrs.add(InetAddress.getByAddress(bcastBytes))
                    }
                }
            }
        }
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (iface in ifaces.toList()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val bcast = ia.broadcast
                    if (bcast is Inet4Address) addrs.add(bcast)
                }
            }
        }
        return addrs.toList()
    }
}
