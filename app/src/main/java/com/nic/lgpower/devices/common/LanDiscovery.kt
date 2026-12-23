package com.nic.lgpower.devices.common

import android.content.Context
import android.net.Network
import android.net.wifi.WifiManager
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shared LAN device discovery primitives (SSDP M-SEARCH + local/tethered `/24` TCP port sweep)
 * reused across TV, streaming box, and media-center discovery modules so every brand shares
 * identical multicast locking, private-LAN validation, and tethered hotspot support.
 */
internal object LanDiscovery {

    data class SsdpQuery(
        val searchTarget: String,
        val lockTag: String,
        val port: Int = 1900,
        val extractHost: (responseText: String, senderIp: String?) -> String?,
    )

    /**
     * Runs an SSDP M-SEARCH multicast scan on `239.255.255.250:[query.port]` and adds validated
     * private LAN hosts to [out].
     */
    fun ssdpScan(
        context: Context,
        network: Network?,
        query: SsdpQuery,
        scanMs: Long,
        out: MutableSet<String>,
    ) {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wm?.createMulticastLock(query.lockTag)?.apply { acquire() } }.getOrNull()
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket().apply { soTimeout = 450 }
            network?.bindSocket(sock)
            val mSearch = (
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:${query.port}\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "ST: ${query.searchTarget}\r\n" +
                    "MX: 2\r\n\r\n"
                ).toByteArray()
            val group = InetAddress.getByName("239.255.255.250")
            val sendPkt = DatagramPacket(mSearch, mSearch.size, group, query.port)
            repeat(2) { runCatching { sock.send(sendPkt) } }
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + scanMs
            while (System.currentTimeMillis() < deadline) {
                try {
                    val rx = DatagramPacket(buf, buf.size)
                    sock.receive(rx)
                    val text = String(rx.data, 0, rx.length)
                    val host = query.extractHost(text, rx.address?.hostAddress)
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

    /**
     * Collects candidate LAN host IPs in parallel by combining optional SSDP M-SEARCH and
     * local + tethered subnet TCP port scans.
     */
    fun collectCandidateIps(
        context: Context,
        lanOnly: Boolean = false,
        scanMs: Long = 2200L,
        ssdpQueries: List<SsdpQuery> = emptyList(),
        tcpPorts: IntArray = intArrayOf(),
        connectTimeoutMs: Int = 280,
    ): Set<String> {
        val candidateIps = Collections.synchronizedSet(LinkedHashSet<String>())
        val network = LanNetwork.get(context)
        val local = if (tcpPorts.isNotEmpty()) LanNetwork.getLocalIpv4(context, network, lanOnly) else null
        val tethered: List<Inet4Address> = if (tcpPorts.isNotEmpty()) {
            LanNetwork.tetheredAddresses(context)
                .filter { local == null || !it.address.copyOf(3).contentEquals(local.address.copyOf(3)) }
        } else {
            emptyList()
        }

        val tasks = ArrayList<() -> Unit>()
        if (network != null || !lanOnly) {
            for (q in ssdpQueries) {
                tasks.add { ssdpScan(context, network, q, scanMs, candidateIps) }
            }
        }
        if (local != null) {
            for (port in tcpPorts) {
                tasks.add {
                    LanNetwork.scanSubnetPort(
                        local = local,
                        network = network,
                        port = port,
                        connectTimeoutMs = connectTimeoutMs,
                        budgetMs = scanMs,
                        out = candidateIps,
                        skipSelf = true,
                    )
                }
            }
        }
        for (tAddr in tethered) {
            for (port in tcpPorts) {
                tasks.add {
                    LanNetwork.scanSubnetPort(
                        local = tAddr,
                        network = null,
                        port = port,
                        connectTimeoutMs = connectTimeoutMs,
                        budgetMs = scanMs,
                        out = candidateIps,
                        skipSelf = true,
                    )
                }
            }
        }

        if (tasks.isEmpty()) return emptySet()
        val latch = CountDownLatch(tasks.size)
        for (task in tasks) {
            AppExecutors.io {
                try {
                    task()
                } finally {
                    latch.countDown()
                }
            }
        }
        runCatching { latch.await(scanMs + 400L, TimeUnit.MILLISECONDS) }
        return synchronized(candidateIps) { candidateIps.toSet() }
    }

    /** Probes all [candidateIps] in parallel and returns non-null results. */
    fun <T> probeCandidates(
        candidateIps: Collection<String>,
        timeoutMs: Long = 3_000L,
        probe: (ip: String) -> T?,
    ): List<T> {
        if (candidateIps.isEmpty()) return emptyList()
        val found = Collections.synchronizedList(mutableListOf<T>())
        AppExecutors.runParallel(candidateIps, timeoutMs = timeoutMs) { ip ->
            probe(ip)?.let { found.add(it) }
        }
        return synchronized(found) { found.toList() }
    }
}
