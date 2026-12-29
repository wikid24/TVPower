package com.nic.lgpower.devices.kodi

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Discovers Kodi Media Center instances on the local LAN via four complementary channels:
 * 1) mDNS / Zeroconf (`_xbmc-jsonrpc-h._tcp.`) — finds Kodi on any custom port with its friendly name,
 * 2) SSDP / UPnP M-SEARCH — finds Kodi on Windows/Android/Linux even without Bonjour/mDNS,
 * 3) Fast multi-port probe (`8080`, `8081`, `80`, `8090`) on saved LAN devices (e.g. Shield / PC),
 * 4) Parallel `/24` TCP port `8080` subnet scan.
 */
internal object KodiDiscovery {

    data class FoundKodi(
        val ip: String,
        val name: String,
        val requiresAuth: Boolean = false,
    )

    private const val MDNS_SERVICE_TYPE = "_xbmc-jsonrpc-h._tcp."
    private const val SCAN_MS = 2200L
    private val EXTRA_PORTS = intArrayOf(8080, 8081, 80, 8090)
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private data class Candidate(
        val host: String,
        val port: Int,
        val friendlyName: String? = null,
        val confirmedKodi: Boolean = false,
    ) {
        val address: String get() = KodiProto.formatAddress(host, port)
    }

    /** Blocking — call on a background thread. */
    fun discover(
        context: Context,
        lanOnly: Boolean = false,
        hintIps: Collection<String> = emptyList(),
        includeSubnetScan: Boolean = true,
    ): List<FoundKodi> {
        val candidates = ConcurrentHashMap<String, Candidate>()
        fun addCandidate(c: Candidate) {
            if (!LanHostValidator.isPrivateLanHost(c.host)) return
            candidates.merge(c.address, c) { prev, next ->
                Candidate(
                    host = prev.host,
                    port = prev.port,
                    friendlyName = prev.friendlyName ?: next.friendlyName,
                    confirmedKodi = prev.confirmedKodi || next.confirmedKodi,
                )
            }
        }

        // Seed fast candidates from already-saved LAN devices (PC, Shield, Android TV, Fire TV, etc.)
        val savedHosts = LinkedHashSet<String>()
        runCatching {
            val prefs = AppPrefs.get(context)
            TvStore.list(prefs).forEach { dev ->
                val h = dev.hostAddress
                if (h.isNotBlank() && LanHostValidator.isPrivateLanHost(h)) savedHosts.add(h)
            }
        }
        hintIps.forEach { raw ->
            val h = raw.trim().substringBefore(':')
            if (h.isNotBlank() && LanHostValidator.isPrivateLanHost(h)) savedHosts.add(h)
        }
        for (host in savedHosts) {
            for (port in EXTRA_PORTS) {
                addCandidate(Candidate(host = host, port = port))
            }
        }

        val network = LanNetwork.get(context)
        val local = if (includeSubnetScan) LanNetwork.getLocalIpv4(context, network, lanOnly) else null
        val tethered = if (includeSubnetScan) {
            LanNetwork.tetheredAddresses(context)
                .filter { local == null || !it.address.copyOf(3).contentEquals(local.address.copyOf(3)) }
        } else {
            emptyList()
        }

        val subnetIps = Collections.synchronizedSet(LinkedHashSet<String>())
        val ssdpIps = Collections.synchronizedSet(LinkedHashSet<String>())

        val latch = CountDownLatch(2 + (if (local != null) 1 else 0) + tethered.size)
        // 1. mDNS (_xbmc-jsonrpc-h._tcp.)
        AppExecutors.io {
            nsdScan(context) { host, port, name ->
                addCandidate(Candidate(host = host, port = port, friendlyName = name, confirmedKodi = true))
            }
            latch.countDown()
        }
        // 2. SSDP / UPnP (catches Kodi on Windows / Android without Bonjour)
        AppExecutors.io {
            if (network != null || !lanOnly) ssdpScan(context, network, ssdpIps)
            latch.countDown()
        }
        // 3. /24 subnet port 8080 scan (skipped when UnifiedLanScanner handles TCP sweeping)
        if (local != null) {
            AppExecutors.io {
                portScan(local, network, subnetIps)
                latch.countDown()
            }
        }
        for (tAddr in tethered) {
            AppExecutors.io {
                portScan(tAddr, null, subnetIps)
                latch.countDown()
            }
        }
        latch.await(SCAN_MS + 500L, TimeUnit.MILLISECONDS)

        for (ip in ssdpIps) {
            for (port in EXTRA_PORTS) {
                addCandidate(Candidate(host = ip, port = port, confirmedKodi = true))
            }
        }
        for (ip in subnetIps) {
            for (port in EXTRA_PORTS) {
                addCandidate(Candidate(host = ip, port = port))
            }
        }

        val toProbe = candidates.values.toList()
        if (toProbe.isEmpty()) return emptyList()

        // Probe candidates on AppExecutors.io so HTTP verification is never queued behind subnet scans
        val found = Collections.synchronizedList(mutableListOf<FoundKodi>())
        val probeLatch = CountDownLatch(toProbe.size)
        for (cand in toProbe) {
            AppExecutors.io {
                try {
                    probe(
                        context = context,
                        address = cand.address,
                        confirmedKodi = cand.confirmedKodi,
                        friendlyHint = cand.friendlyName,
                    )?.let { found.add(it) }
                } finally {
                    probeLatch.countDown()
                }
            }
        }
        probeLatch.await(2_500L, TimeUnit.MILLISECONDS)

        return found
            .distinctBy { it.ip }
            .sortedBy { it.name.lowercase() }
    }

    fun probe(
        context: Context,
        address: String,
        confirmedKodi: Boolean = false,
        friendlyHint: String? = null,
    ): FoundKodi? {
        val ep = KodiProto.parseEndpoint(address) ?: return null
        val client = AppHttp.lanClientFor(
            context = context,
            targetIp = ep.host,
            trustAll = false,
            connectTimeoutMs = 1_200L,
            readTimeoutMs = 1_600L,
        )
        val formattedAddr = KodiProto.formatAddress(ep.host, ep.port)
        val url = KodiProto.jsonRpcUrl(ep)

        fun tryPing(authHeader: String?): Pair<Int, Pair<String?, String?>> {
            return runCatching {
                val rb = Request.Builder()
                    .url(url)
                    .post(KodiProto.pingJson().toRequestBody(JSON_MEDIA))
                if (authHeader != null) rb.header("Authorization", authHeader)
                client.newCall(rb.build()).execute().use { resp ->
                    val realm = KodiProto.parseBasicAuthRealm(resp.header("WWW-Authenticate"))
                    val body = AppHttp.readBoundedUtf8(resp.body, 32 * 1024)
                    resp.code to (body to realm)
                }
            }.getOrDefault(-1 to (null to null))
        }

        val (code, pair) = tryPing(null)
        val (body, realm) = pair
        if (code in 200..299 && body != null && KodiProto.isPong(body)) {
            return FoundKodi(ip = formattedAddr, name = friendlyHint?.ifBlank { null } ?: "Kodi", requiresAuth = false)
        }
        if (code == 401) {
            // Try Kodi's default username "kodi" with blank password before marking auth required
            val defaultAuth = KodiProto.basicAuthHeader("kodi:")
            val (code2, pair2) = tryPing(defaultAuth)
            if (code2 in 200..299 && pair2.first != null && KodiProto.isPong(pair2.first!!)) {
                return FoundKodi(ip = formattedAddr, name = friendlyHint?.ifBlank { null } ?: "Kodi", requiresAuth = false)
            }
            val realmLooksKodi = realm != null && (
                realm.contains("XBMC", ignoreCase = true) ||
                    realm.contains("Kodi", ignoreCase = true)
                )
            // Accept 401 Basic auth on POST /jsonrpc if confirmed by mDNS/SSDP, realm says Kodi/XBMC,
            // or non-empty Basic realm on port 8080/8081 (Kodi uses custom Device Name as HTTP realm)
            if (confirmedKodi || realmLooksKodi || (realm != null && ep.port in intArrayOf(8080, 8081))) {
                val label = when {
                    !friendlyHint.isNullOrBlank() -> friendlyHint
                    !realm.isNullOrBlank() &&
                        !realm.equals("Kodi", ignoreCase = true) &&
                        !realm.equals("XBMC", ignoreCase = true) -> "Kodi ($realm)"
                    else -> "Kodi"
                }
                return FoundKodi(ip = formattedAddr, name = label, requiresAuth = true)
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun nsdScan(
        context: Context,
        onFound: (host: String, port: Int, name: String?) -> Unit,
    ) {
        val nsd = runCatching {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return

        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
        val resolveWorker = Executors.newSingleThreadExecutor()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (stopped.get()) return
                runCatching {
                    resolveWorker.submit {
                        if (stopped.get()) return@submit
                        val done = CountDownLatch(1)
                        runCatching {
                            nsd.resolveService(service, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                    done.countDown()
                                }
                                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                    val host = serviceInfo.host?.hostAddress
                                    val port = serviceInfo.port
                                    if (!host.isNullOrBlank() && !host.contains(':') && port in 1..65535) {
                                        val friendly = serviceInfo.serviceName?.trim()?.takeIf { it.isNotEmpty() }
                                        onFound(host, port, friendly)
                                    }
                                    done.countDown()
                                }
                            })
                        }.onFailure { done.countDown() }
                        done.await(900L, TimeUnit.MILLISECONDS)
                    }
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }

        try {
            nsd.discoverServices(MDNS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            Thread.sleep(SCAN_MS)
        } catch (_: Exception) {
        } finally {
            stopped.set(true)
            runCatching { nsd.stopServiceDiscovery(listener) }
            resolveWorker.shutdownNow()
        }
    }

    private fun ssdpScan(context: Context, network: Network?, out: MutableSet<String>) {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wm?.createMulticastLock("tvpower_kodi_ssdp")?.apply { acquire() } }.getOrNull()
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket().apply { soTimeout = 400 }
            network?.bindSocket(sock)
            val group = InetAddress.getByName("239.255.255.250")
            val targets = listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "ssdp:all")
            for (st in targets) {
                val mSearch = (
                    "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "ST: $st\r\n" +
                        "MX: 2\r\n\r\n"
                    ).toByteArray()
                runCatching { sock.send(DatagramPacket(mSearch, mSearch.size, group, 1900)) }
            }
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + SCAN_MS
            while (System.currentTimeMillis() < deadline) {
                try {
                    val rx = DatagramPacket(buf, buf.size)
                    sock.receive(rx)
                    val text = String(rx.data, 0, rx.length)
                    KodiProto.parseSsdpKodiHost(text, rx.address?.hostAddress)?.let { out.add(it) }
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
            port = KodiProto.DEFAULT_PORT,
            connectTimeoutMs = 220,
            budgetMs = SCAN_MS,
            out = out,
            skipSelf = true,
        )
    }
}
