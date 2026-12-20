package com.nic.lgpower.devices.samsung

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.LanNetwork

/**
 * Discovers Samsung Tizen Smart TVs on the local LAN (or phone hotspot) via SSDP multicast
 * and a parallel port-8001 scan, verifying each candidate via `GET http://<ip>:8001/api/v2/`
 * to obtain friendly name, UDN fingerprint, Wi-Fi MAC (for Wake-on-LAN), and capabilities.
 */
object SamsungDiscovery {

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val SCAN_MS = 3000L

    data class FoundSamsung(
        val ip: String,
        val info: SamsungProto.DeviceInfo,
    )

    private fun ssdpSearch(st: String) =
        "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_ADDR:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n"

    /** Blocking — call on a background thread. */
    fun discover(context: Context, lanOnly: Boolean = false): List<FoundSamsung> {
        val candidateIps = Collections.synchronizedSet(LinkedHashSet<String>())
        val network = LanNetwork.get(context)
        val local = getLocalIp(context, network, lanOnly)
        val tethered = LanNetwork.tetheredAddresses(context)
            .filter { local == null || !it.address.copyOf(3).contentEquals(local.address.copyOf(3)) }

        val latch = CountDownLatch(2 + tethered.size)
        AppExecutors.io {
            if (network != null || !lanOnly) ssdpScan(context, network, candidateIps)
            latch.countDown()
        }
        AppExecutors.io {
            local?.let { portScan(it, network, candidateIps) }
            latch.countDown()
        }
        for (tAddr in tethered) {
            AppExecutors.io {
                portScan(tAddr, null, candidateIps)
                latch.countDown()
            }
        }
        latch.await(SCAN_MS + 400, TimeUnit.MILLISECONDS)

        if (candidateIps.isEmpty()) return emptyList()
        val found = Collections.synchronizedList(mutableListOf<FoundSamsung>())
        val probeLatch = CountDownLatch(candidateIps.size)
        val pool = Executors.newFixedThreadPool(minOf(12, candidateIps.size))
        for (ip in candidateIps) {
            pool.submit {
                try {
                    probe(context, ip)?.let { found.add(it) }
                } finally {
                    probeLatch.countDown()
                }
            }
        }
        probeLatch.await(2000, TimeUnit.MILLISECONDS)
        pool.shutdownNow()
        return found.sortedBy { it.info.name.lowercase() }
    }

    /** Queries `http://<ip>:8001/api/v2/` to verify a Samsung Tizen TV and fetch its metadata. */
    fun probe(context: Context, ip: String, timeoutMs: Int = 1200): FoundSamsung? = try {
        val url = URL("http://$ip:${SamsungProto.PORT_WS}/api/v2/")
        val lan = if (LanNetwork.isTethered(context, ip)) null else LanNetwork.get(context)
        val conn = (lan?.openConnection(url) ?: url.openConnection()).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
        }
        val body = conn.getInputStream().bufferedReader().use { it.readText() }
        SamsungProto.parseDeviceInfo(body)?.let { FoundSamsung(ip, it) }
    } catch (_: Exception) {
        null
    }

    private fun ssdpScan(context: Context, network: Network?, out: MutableSet<String>) {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wm.createMulticastLock("tvpower_samsung_ssdp").also { it.acquire() }
        try {
            val socket = DatagramSocket().apply { soTimeout = 500 }
            network?.bindSocket(socket)
            val addr = InetAddress.getByName(SSDP_ADDR)
            for (st in listOf(
                "urn:samsung.com:device:RemoteControlReceiver:1",
                "urn:schemas-upnp-org:device:MediaRenderer:1",
            )) {
                val data = ssdpSearch(st).toByteArray()
                socket.send(DatagramPacket(data, data.size, addr, SSDP_PORT))
            }
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + SCAN_MS
            while (System.currentTimeMillis() < deadline) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    socket.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length)
                    if (msg.contains("Samsung", ignoreCase = true) ||
                        msg.contains("RemoteControlReceiver", ignoreCase = true)
                    ) {
                        val host = pkt.address?.hostAddress
                        if (!host.isNullOrBlank()) out.add(host)
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
            socket.close()
        } catch (_: Exception) {
        } finally {
            lock.release()
        }
    }

    private fun portScan(local: Inet4Address, network: Network?, out: MutableSet<String>) {
        val base = local.address
        val executor = Executors.newFixedThreadPool(50)
        val latch = CountDownLatch(254)
        for (i in 1..254) {
            val hostBytes = byteArrayOf(base[0], base[1], base[2], i.toByte())
            executor.submit {
                try {
                    val socket = network?.socketFactory?.createSocket() ?: Socket()
                    socket.use {
                        it.connect(InetSocketAddress(InetAddress.getByAddress(hostBytes), SamsungProto.PORT_WS), 300)
                    }
                    out.add(hostBytes.joinToString(".") { b -> (b.toInt() and 0xFF).toString() })
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await(SCAN_MS, TimeUnit.MILLISECONDS)
        executor.shutdownNow()
    }

    private fun getLocalIp(context: Context, network: Network?, lanOnly: Boolean): Inet4Address? {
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
        return NetworkInterface.getNetworkInterfaces()?.asSequence()
            ?.filter { it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.asSequence() }
            ?.filterIsInstance<Inet4Address>()
            ?.firstOrNull()
    }
}
