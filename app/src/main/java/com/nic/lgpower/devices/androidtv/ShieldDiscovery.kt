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
import com.nic.lgpower.core.network.LanNetwork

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

    fun discover(
        context: Context,
        lanOnly: Boolean = false,
        includeSubnetScan: Boolean = true,
    ): List<FoundShield> {
        val names = ConcurrentHashMap<String, Pair<String?, String?>>()
        val ips = Collections.synchronizedSet(LinkedHashSet<String>())
        val network = LanNetwork.get(context)
        val local = if (includeSubnetScan) getLocalIp(context, network, lanOnly) else null

        val latch = CountDownLatch(if (local != null) 2 else 1)
        AppExecutors.io {
            nsdScan(context, ips, names)
            latch.countDown()
        }
        if (local != null) {
            AppExecutors.io {
                portScan(local, network, ips)
                latch.countDown()
            }
        }

        latch.await(SCAN_MS + 600L, TimeUnit.MILLISECONDS)

        // Probe NVIDIA Shield companion port (8987) in parallel for discovered Android TV hosts
        // so NVIDIA Shield is classified distinctly from generic Android TV / Google TV devices.
        val ipList = ips.toList()
        val shieldFlags = ConcurrentHashMap<String, Boolean>()
        if (ipList.isNotEmpty()) {
            AppExecutors.runParallel(ipList, timeoutMs = 1_200L) { ip ->
                val info = names[ip]
                val nameLooksShield = classifyAsShield(info?.first, info?.second, false)
                val portOpen = if (nameLooksShield) true else isCompanionPortOpen(context, ip)
                shieldFlags[ip] = classifyAsShield(info?.first, info?.second, portOpen)
            }
        }

        return ipList.map { ip ->
            val info = names[ip]
            FoundShield(ip, info?.first, info?.second, isShield = shieldFlags[ip] == true)
        }
    }

    /** Classifies an IP discovered via TCP port 6466 fallback as NVIDIA Shield vs generic Android TV. */
    fun probeHost(context: Context, ip: String): FoundShield {
        val isShield = classifyAsShield(null, null, isCompanionPortOpen(context, ip))
        return FoundShield(ip = ip, name = null, serviceName = null, isShield = isShield)
    }

    private fun isCompanionPortOpen(context: Context, ip: String): Boolean {
        if (!com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)) return false
        return try {
            val network = LanNetwork.networkForTarget(context, ip)
            val socket = network?.socketFactory?.createSocket() ?: Socket()
            socket.use { it.connect(InetSocketAddress(ip, SHIELD_COMPANION_PORT), 800) }
            true
        } catch (_: Exception) {
            false
        }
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

        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
        val resolveWorker = Executors.newSingleThreadExecutor()

        fun resolveNext(info: NsdServiceInfo) {
            if (stopped.get()) return
            runCatching {
                resolveWorker.submit {
                    if (stopped.get()) return@submit
                    val done = CountDownLatch(1)
                    runCatching {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                done.countDown()
                            }
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                val host = serviceInfo.host?.hostAddress
                                if (!host.isNullOrBlank() &&
                                    !host.contains(':') &&
                                    com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(host)
                                ) {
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
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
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
            stopped.set(true)
            runCatching { nsd.stopServiceDiscovery(listener) }
            resolveWorker.shutdownNow()
        }
    }

    private fun portScan(local: Inet4Address, network: Network?, out: MutableSet<String>) {
        LanNetwork.scanSubnetPort(local, network, REMOTE_PORT, connectTimeoutMs = 300, budgetMs = SCAN_MS, out = out)
    }

    private fun getLocalIp(context: Context, network: Network?, lanOnly: Boolean): Inet4Address? =
        LanNetwork.getLocalIpv4(context, network, lanOnly)
}
