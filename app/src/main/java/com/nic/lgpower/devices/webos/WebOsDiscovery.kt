package com.nic.lgpower.devices.webos

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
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

object WebOsDiscovery {

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val WEBOS_PORT = 3001
    private const val SCAN_MS   = 3000L

    /** A found TV: address plus, when it answered SSDP, the unique device name from its description. */
    data class Found(val ip: String, val udn: String?)

    private fun ssdpSearch(st: String) =
        "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_ADDR:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n"

    /** Blocking — call from a background thread. Returns deduplicated IPs. */
    fun discover(context: Context): List<String> = discoverDetailed(context).map { it.ip }

    /**
     * Same, with the SSDP fingerprint for TVs that answered the multicast search. [lanOnly] is for
     * the background search, which must never run over mobile data: without a Wi-Fi/Ethernet
     * network it scans only the phone's own hotspot.
     */
    fun discoverDetailed(
        context: Context,
        lanOnly: Boolean = false,
        includeSubnetScan: Boolean = true,
    ): List<Found> {
        // LOCATION header per responding IP, kept so the description can be fetched afterwards.
        // Per call: the background search and the Add TV scan can run at the same time.
        val locations = java.util.concurrent.ConcurrentHashMap<String, String>()
        val ips = discoverIps(context, locations, lanOnly, includeSubnetScan)
        return ips.map { ip -> Found(ip, locations[ip]?.let { udnFrom(context, it) }) }
    }

    /**
     * Unicast SSDP search straight at one address, for TVs that were typed in by hand.
     * Returns the UDN, or null if nothing answered within a second.
     */
    fun fingerprint(context: Context, ip: String): String? = try {
        DatagramSocket().apply { soTimeout = 1000 }.use { socket ->
            LanNetwork.networkForTarget(context, ip)?.bindSocket(socket)
            val data = ssdpSearch("urn:lge-com:service:webos-second-screen:1").toByteArray()
            socket.send(DatagramPacket(data, data.size, InetAddress.getByName(ip), SSDP_PORT))
            val buf = ByteArray(2048)
            val pkt = DatagramPacket(buf, buf.size)
            socket.receive(pkt)
            locationOf(String(pkt.data, 0, pkt.length))?.let { udnFrom(context, it) }
        }
    } catch (_: Exception) { null }

    private fun locationOf(response: String): String? =
        response.lines().firstOrNull { it.startsWith("LOCATION", ignoreCase = true) }
            ?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() }

    private fun udnFrom(context: Context, location: String): String? {
        return try {
            val url = URL(location)
            val scheme = url.protocol?.lowercase(java.util.Locale.US)
            if (scheme != "http" && scheme != "https") return null
            if (!com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(url.host.orEmpty())) return null
            // Unbound, this goes over mobile data whenever Android prefers it to a Wi-Fi without internet;
            // a hotspot subnet is not a Network and is routed fine unbound
            val lan = LanNetwork.networkForTarget(context, url.host)
            val conn = (lan?.openConnection(url) ?: url.openConnection()).apply {
                connectTimeout = 800
                readTimeout = 800
                if (this is java.net.HttpURLConnection) instanceFollowRedirects = false
            }
            val bytes = try {
                conn.getInputStream().use { com.nic.lgpower.core.cache.AppIconCache.readBounded(it, 64 * 1024) }
            } finally {
                if (conn is java.net.HttpURLConnection) conn.disconnect()
            } ?: return null
            val xml = String(bytes, Charsets.UTF_8)
            Regex("<UDN>\\s*(?:uuid:)?([^<]+?)\\s*</UDN>", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1)?.trim()
        } catch (_: Exception) {
            null
        }
    }

    private fun discoverIps(
        context: Context,
        locations: MutableMap<String, String>,
        lanOnly: Boolean,
        includeSubnetScan: Boolean,
    ): List<String> {
        val results  = Collections.synchronizedSet(LinkedHashSet<String>())
        val network  = LanNetwork.get(context)
        val local    = getLocalIp(context, network, lanOnly)
        // Only subnets the LAN scan does not already cover; a second /24 sweep of the
        // same range just competes for the 3 s window
        val tethered = LanNetwork.tetheredAddresses(context)
            .filter { local == null || !it.address.copyOf(3).contentEquals(local.address.copyOf(3)) }
        val tasks = ArrayList<() -> Unit>()
        if (network != null || !lanOnly) {
            tasks.add { ssdpScan(context, network, results, locations) }
        }
        if (includeSubnetScan && local != null) {
            tasks.add { portScan(local, network, results) }
        }
        // A TV joined to the phone's own hotspot lives on a subnet no Network object covers
        for (tAddr in tethered) {
            tasks.add { ssdpScanFrom(context, tAddr, results, locations) }
            if (includeSubnetScan) {
                tasks.add { portScan(tAddr, null, results) }
            }
        }
        if (tasks.isEmpty()) return emptyList()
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

        latch.await(SCAN_MS + 1000, TimeUnit.MILLISECONDS)
        return results.toList()
    }

    // ── SSDP ──────────────────────────────────────────────────────────────────

    private fun ssdpScan(context: Context, network: Network?, out: MutableSet<String>, locations: MutableMap<String, String>) {
        val wm   = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wm?.createMulticastLock("lg_power_ssdp")?.also { it.acquire() } }.getOrNull()
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 500
                network?.bindSocket(socket)
                val addr = InetAddress.getByName(SSDP_ADDR)
                // Ask only for the webOS service — ssdp:all/DIAL make every UPnP device
                // on the network respond (PCs, routers, phones). Sent twice: UDP.
                repeat(2) {
                    val data = ssdpSearch("urn:lge-com:service:webos-second-screen:1").toByteArray()
                    socket.send(DatagramPacket(data, data.size, addr, SSDP_PORT))
                }
                val buf      = ByteArray(2048)
                val deadline = System.currentTimeMillis() + SCAN_MS
                val checked  = HashSet<String>()
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        extractIp(String(pkt.data, 0, pkt.length), locations)
                            ?.takeIf { checked.add(it) && isWebOsTv(it, network) }
                            ?.let { out.add(it) }
                    } catch (_: SocketTimeoutException) { }
                }
            }
        } catch (_: Exception) {
        } finally {
            if (lock != null && lock.isHeld) runCatching { lock.release() }
        }
    }

    // Same search, sent out of a hotspot interface instead of the LAN network
    private fun ssdpScanFrom(context: Context, local: Inet4Address, out: MutableSet<String>, locations: MutableMap<String, String>) {
        val wm   = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wm?.createMulticastLock("lg_power_ssdp_ap")?.also { it.acquire() } }.getOrNull()
        try {
            MulticastSocket(InetSocketAddress(local, 0)).use { socket ->
                socket.soTimeout = 500
                socket.networkInterface = NetworkInterface.getByInetAddress(local)
                val addr = InetAddress.getByName(SSDP_ADDR)
                repeat(2) {
                    val data = ssdpSearch("urn:lge-com:service:webos-second-screen:1").toByteArray()
                    socket.send(DatagramPacket(data, data.size, addr, SSDP_PORT))
                }
                val buf      = ByteArray(2048)
                val deadline = System.currentTimeMillis() + SCAN_MS
                val checked  = HashSet<String>()
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        extractIp(String(pkt.data, 0, pkt.length), locations)
                            ?.takeIf { checked.add(it) && isWebOsTv(it, null) }
                            ?.let { out.add(it) }
                    } catch (_: SocketTimeoutException) { }
                }
            }
        } catch (_: Exception) {
        } finally {
            if (lock != null && lock.isHeld) runCatching { lock.release() }
        }
    }

    // A live SSAP port is what separates a webOS TV from any other UPnP responder
    private fun isWebOsTv(ip: String, network: Network?): Boolean = try {
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        socket.use { it.connect(InetSocketAddress(ip, WEBOS_PORT), 300) }
        true
    } catch (_: Exception) {
        false
    }

    private fun extractIp(response: String, locations: MutableMap<String, String>): String? {
        val location = locationOf(response) ?: return null
        val url = runCatching { URL(location) }.getOrNull() ?: return null
        val scheme = url.protocol?.lowercase(java.util.Locale.US)
        if (scheme != "http" && scheme != "https") return null
        val host = url.host?.takeIf { it.isNotEmpty() && com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(it) }
            ?: return null
        locations[host] = location
        return host
    }

    // ── Port scan ─────────────────────────────────────────────────────────────
    // Scan every host on the local /24 for port 3001 (WebOS WSS port).
    // With 50 threads and 300ms timeout this takes ~2s for 254 hosts.

    private fun portScan(local: Inet4Address, network: Network?, out: MutableSet<String>) {
        LanNetwork.scanSubnetPort(local, network, WEBOS_PORT, connectTimeoutMs = 300, budgetMs = SCAN_MS, out = out)
    }

    private fun getLocalIp(context: Context, network: Network?, lanOnly: Boolean): Inet4Address? =
        LanNetwork.getLocalIpv4(context, network, lanOnly)
}
