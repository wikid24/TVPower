package com.nic.lgpower.devices.roku

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.Request

/**
 * Discovers Roku TVs and Roku Streaming devices on the local LAN using:
 * 1) SSDP M-SEARCH for `ST: roku:ecp` (`239.255.255.250:1900`), and
 * 2) Parallel TCP port-8060 fallback sweep, verified via `GET /query/device-info`.
 */
internal object RokuDiscovery {

    data class FoundRoku(
        val ip: String,
        val name: String,
        val model: String,
        val udn: String,
        val mac: String,
        val isTv: Boolean,
    )

    private const val SCAN_MS = 2200L

    private val http by lazy {
        AppHttp.newBuilder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(1800, TimeUnit.MILLISECONDS)
            .build()
    }

    /** Blocking — call on a background thread. */
    fun discover(context: Context, lanOnly: Boolean = false): List<FoundRoku> {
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
        latch.await(SCAN_MS + 400L, TimeUnit.MILLISECONDS)

        if (candidateIps.isEmpty()) return emptyList()
        val found = Collections.synchronizedList(mutableListOf<FoundRoku>())
        AppExecutors.runParallel(candidateIps, timeoutMs = 3_000L) { ip ->
            probe(context, ip)?.let { found.add(it) }
        }
        return found.distinctBy { it.udn.ifBlank { it.ip } }.sortedBy { it.name.lowercase() }
    }

    /** Probes `GET http://<ip>:8060/query/device-info` to verify a Roku device. */
    fun probe(context: Context, ip: String): FoundRoku? {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null
        val net = if (LanNetwork.isTethered(context, ip)) null else LanNetwork.get(context)
        val client = if (net != null) http.newBuilder().socketFactory(net.socketFactory).build() else http
        return runCatching {
            val req = Request.Builder().url(RokuProto.deviceInfoUrl(ip)).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val xml = AppHttp.readBoundedUtf8(resp.body, 256 * 1024) ?: return null
                val info = RokuProto.parseDeviceInfo(xml) ?: return null
                FoundRoku(
                    ip = ip,
                    name = info.displayName,
                    model = info.modelName,
                    udn = info.udn,
                    mac = info.bestMac,
                    isTv = info.isTv,
                )
            }
        }.getOrNull()
    }

    private fun ssdpScan(context: Context, network: Network?, out: MutableSet<String>) {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wm?.createMulticastLock("tvpower_roku_ssdp")?.apply { acquire() } }.getOrNull()
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket().apply { soTimeout = 450 }
            network?.bindSocket(sock)
            val mSearch = (
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:${RokuProto.SSDP_PORT}\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "ST: ${RokuProto.SSDP_ST}\r\n" +
                    "MX: 2\r\n\r\n"
                ).toByteArray()
            val group = InetAddress.getByName("239.255.255.250")
            val sendPkt = DatagramPacket(mSearch, mSearch.size, group, RokuProto.SSDP_PORT)
            repeat(2) { runCatching { sock.send(sendPkt) } }
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + SCAN_MS
            while (System.currentTimeMillis() < deadline) {
                try {
                    val rx = DatagramPacket(buf, buf.size)
                    sock.receive(rx)
                    val text = String(rx.data, 0, rx.length)
                    val host = RokuProto.parseSsdpLocationHost(text)
                        ?: if (text.contains("roku", ignoreCase = true)) rx.address.hostAddress else null
                    if (!host.isNullOrBlank() && LanHostValidator.isPrivateLanHost(host)) {
                        out.add(host)
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { sock?.close() }
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    private fun portScan(local: Inet4Address, network: Network?, out: MutableSet<String>) {
        LanNetwork.scanSubnetPort(
            local = local,
            network = network,
            port = RokuProto.ECP_PORT,
            connectTimeoutMs = 280,
            budgetMs = SCAN_MS,
            out = out,
            skipSelf = true,
        )
    }

    private fun getLocalIp(context: Context, network: Network?, lanOnly: Boolean): Inet4Address? =
        LanNetwork.getLocalIpv4(context, network, lanOnly)
}
