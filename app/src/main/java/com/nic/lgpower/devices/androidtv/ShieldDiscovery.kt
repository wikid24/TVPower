package com.nic.lgpower.devices.androidtv

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.LanNetwork

/**
 * Discovers NVIDIA Shield / Android TV devices on the local network using mDNS
 * (`_androidtvremote2._tcp.`) plus a fast /24 TCP port 6466 fallback scan.
 */
internal object ShieldDiscovery {

    const val SERVICE_TYPE = "_androidtvremote2._tcp."
    const val REMOTE_PORT = 6466
    private const val SHIELD_COMPANION_PORT = 8987
    private const val SCAN_MS = 3000L

    data class FoundShield(
        val ip: String,
        val name: String?,
        val serviceName: String?,
        val isShield: Boolean = false,
    )

    internal fun classifyAsShield(name: String?, serviceName: String?, hasShieldPort: Boolean): Boolean {
        if (hasShieldPort) return true
        val matches: (String?) -> Boolean = { s ->
            s != null && (s.contains("shield", ignoreCase = true) || s.contains("nvidia", ignoreCase = true))
        }
        return matches(name) || matches(serviceName)
    }

    fun discover(context: Context, lanOnly: Boolean = false): List<FoundShield> {
        val names = ConcurrentHashMap<String, Pair<String?, String?>>()
        val ips = Collections.synchronizedSet(LinkedHashSet<String>())
        val network = LanNetwork.get(context)
        val local = getLocalIp(context, network, lanOnly)

        val latch = CountDownLatch(2)
        AppExecutors.io {
            nsdScan(context, ips, names)
            latch.countDown()
        }
        AppExecutors.io {
            local?.let { portScan(it, network, ips) }
            latch.countDown()
        }

        latch.await(SCAN_MS + 600L, TimeUnit.MILLISECONDS)

        // Probe NVIDIA Shield companion port (8987) in parallel for discovered Android TV hosts
        // so NVIDIA Shield is classified distinctly from generic Android TV / Google TV devices.
        val ipList = ips.toList()
        val shieldFlags = ConcurrentHashMap<String, Boolean>()
        if (ipList.isNotEmpty()) {
            val probeLatch = CountDownLatch(ipList.size)
            val pool = Executors.newFixedThreadPool(minOf(ipList.size, 8))
            for (ip in ipList) {
                pool.submit {
                    try {
                        val info = names[ip]
                        val nameLooksShield = classifyAsShield(info?.first, info?.second, false)
                        val portOpen = if (nameLooksShield) true else isPortOpen(context, ip, SHIELD_COMPANION_PORT, 800)
                        shieldFlags[ip] = classifyAsShield(info?.first, info?.second, portOpen)
                    } finally {
                        probeLatch.countDown()
                    }
                }
            }
            probeLatch.await(1200L, TimeUnit.MILLISECONDS)
            pool.shutdownNow()
        }

        return ipList.map { ip ->
            val info = names[ip]
            FoundShield(ip, info?.first, info?.second, isShield = shieldFlags[ip] == true)
        }
    }

    fun isShieldReachable(context: Context, ip: String): Boolean =
        isPortOpen(context, ip, REMOTE_PORT, 400)

    private fun isPortOpen(context: Context, ip: String, port: Int, timeoutMs: Int): Boolean = try {
        val network = if (LanNetwork.isTethered(context, ip)) null else LanNetwork.get(context)
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        socket.use { it.connect(InetSocketAddress(ip, port), timeoutMs) }
        true
    } catch (_: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    private fun nsdScan(
        context: Context,
        outIps: MutableSet<String>,
        names: MutableMap<String, Pair<String?, String?>>,
    ) {
        val nsd = runCatching {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return

        val pending = Collections.synchronizedList(ArrayList<NsdServiceInfo>())
        val resolveWorker = Executors.newSingleThreadExecutor()

        fun resolveNext(info: NsdServiceInfo) {
            resolveWorker.submit {
                val done = CountDownLatch(1)
                runCatching {
                    nsd.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            done.countDown()
                        }
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val host = serviceInfo.host?.hostAddress
                            if (!host.isNullOrBlank() && !host.contains(':')) {
                                outIps.add(host)
                                val friendly = serviceInfo.serviceName?.trim()?.takeIf { it.isNotEmpty() }
                                names[host] = friendly to serviceInfo.serviceName
                            }
                            done.countDown()
                        }
                    })
                }.onFailure { done.countDown() }
                done.await(1000L, TimeUnit.MILLISECONDS)
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                pending.add(service)
                resolveNext(service)
            }
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }

        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            Thread.sleep(SCAN_MS)
        } catch (_: Exception) {
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
            resolveWorker.shutdownNow()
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
                    socket.use { it.connect(InetSocketAddress(InetAddress.getByAddress(hostBytes), REMOTE_PORT), 300) }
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
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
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
