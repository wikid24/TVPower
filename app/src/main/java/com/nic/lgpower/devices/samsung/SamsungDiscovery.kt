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
import com.nic.lgpower.core.network.LanNetwork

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
        AppExecutors.runParallel(candidateIps, timeoutMs = 2_000L) { ip ->
            probe(context, ip)?.let { found.add(it) }
        }
        return found.sortedBy { it.info.name.lowercase() }
    }

    /** Queries `http://<ip>:8001/api/v2/` to verify a Samsung Tizen TV and fetch its metadata. */
    fun probe(context: Context, ip: String, timeoutMs: Int = 1200): FoundSamsung? {
        if (!com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)) return null
        return try {
            val url = URL("http://$ip:${SamsungProto.PORT_WS}/api/v2/")
            val lan = if (LanNetwork.isTethered(context, ip)) null else LanNetwork.get(context)
            val conn = (lan?.openConnection(url) ?: url.openConnection()) as java.net.HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            try {
                val bytes = conn.inputStream.use { com.nic.lgpower.core.AppIconCache.readBounded(it, 64 * 1024) } ?: return null
                val body = String(bytes, Charsets.UTF_8)
                SamsungProto.parseDeviceInfo(body)?.let { FoundSamsung(ip, it) }
            } finally {
                runCatching { conn.disconnect() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun ssdpScan(context: Context, network: Network?, out: MutableSet<String>) {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val lock = wm.createMulticastLock("tvpower_samsung_ssdp")
        var socket: DatagramSocket? = null
        try {
            lock.acquire()
            socket = DatagramSocket().apply { soTimeout = 500 }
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
        } catch (_: Exception) {
        } finally {
            runCatching { socket?.close() }
            if (lock.isHeld) runCatching { lock.release() }
        }
    }

    private fun portScan(local: Inet4Address, network: Network?, out: MutableSet<String>) {
        LanNetwork.scanSubnetPort(local, network, SamsungProto.PORT_WS, connectTimeoutMs = 300, budgetMs = SCAN_MS, out = out)
    }

    private fun getLocalIp(context: Context, network: Network?, lanOnly: Boolean): Inet4Address? =
        LanNetwork.getLocalIpv4(context, network, lanOnly)
}
