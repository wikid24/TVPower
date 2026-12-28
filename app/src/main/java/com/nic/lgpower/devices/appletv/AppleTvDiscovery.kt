package com.nic.lgpower.devices.appletv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.nic.lgpower.core.network.LanHostValidator
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Discovers Apple TV devices on the local LAN via Bonjour/mDNS (`_companion-link._tcp.`).
 *
 * Macs and HomePods also advertise `_companion-link._tcp.`; this scanner filters them out
 * using the `rpMd` TXT attribute (`AppleTV*`) or, if `rpMd` is absent, the PIN-pairable flag
 * bit (`rpFl & 0x4000`). Holds a `MulticastLock` while scanning so Wi-Fi radios receive mDNS
 * responses reliably across Android devices, and uses `registerServiceInfoCallback` on API 34+
 * to prefer private IPv4 over IPv6 when both A and AAAA records are advertised.
 */
internal object AppleTvDiscovery {

    const val SERVICE_TYPE = "_companion-link._tcp."
    private const val TXT_MODEL = "rpMd"
    private const val TXT_FLAGS = "rpFl"
    /** `pyatv` `PAIRING_WITH_PIN_SUPPORTED_MASK` — set on Apple TVs, not on Macs/HomePods. */
    private const val PAIRABLE_MASK = 0x4000L
    private const val DEFAULT_SCAN_MS = 3_500L

    data class FoundAppleTv(
        val ip: String,
        val port: Int,
        val name: String,
        val serviceName: String,
        val model: String? = null,
    ) {
        val hostPort: String
            get() = if (ip.contains(':') && !ip.startsWith('[')) "[$ip]:$port" else "$ip:$port"
    }

    /** Pure filter helper (unit-testable without Android NSD). */
    internal fun isAppleTvTxt(model: String?, flagsRaw: String?): Boolean {
        val trimmedModel = model?.trim().orEmpty()
        if (trimmedModel.isNotEmpty()) {
            return trimmedModel.startsWith("AppleTV", ignoreCase = true)
        }
        val flags = parseHexFlags(flagsRaw)
        return (flags and PAIRABLE_MASK) != 0L
    }

    internal fun parseHexFlags(flagsRaw: String?): Long {
        val cleaned = flagsRaw?.trim()?.removePrefix("0x")?.removePrefix("0X").orEmpty()
        if (cleaned.isEmpty()) return 0L
        return cleaned.toLongOrNull(16) ?: 0L
    }

    /** Selects the best private LAN address from [candidates], preferring IPv4 over IPv6. */
    internal fun pickBestLanIp(candidates: List<InetAddress>): String? {
        val privateV4 = candidates.filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress?.trim() }
            .firstOrNull { ip -> ip.isNotEmpty() && LanHostValidator.isPrivateLanHost(ip) }
        if (privateV4 != null) return privateV4
        return candidates
            .mapNotNull { it.hostAddress?.trim() }
            .firstOrNull { ip -> ip.isNotEmpty() && LanHostValidator.isPrivateLanHost(ip) }
    }

    fun discover(context: Context, scanMs: Long = DEFAULT_SCAN_MS): List<FoundAppleTv> {
        val found = ConcurrentHashMap<String, FoundAppleTv>()
        scan(context, scanMs) { dev ->
            found[dev.serviceName] = dev
            false
        }
        return found.values.sortedBy { it.name.lowercase() }
    }

    /**
     * Re-resolves an Apple TV's current `ip:port` by Bonjour [serviceName] (or matching [hostHint]
     * if [serviceName] is blank). Companion Link uses an ephemeral TCP port that changes after
     * every Apple TV reboot, so callers invoke this whenever a cached `ip:port` refuses connection.
     */
    fun resolveEndpoint(
        context: Context,
        serviceName: String?,
        hostHint: String?,
        timeoutMs: Long = 4_000L,
    ): FoundAppleTv? {
        val targetService = serviceName?.trim().orEmpty()
        val targetHost = hostHint?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        if (targetService.isEmpty() && targetHost.isEmpty()) return null

        val match = AtomicReference<FoundAppleTv?>(null)
        scan(context, timeoutMs) { dev ->
            val matched = when {
                targetService.isNotEmpty() && dev.serviceName.equals(targetService, ignoreCase = true) -> true
                targetHost.isNotEmpty() && dev.ip.equals(targetHost, ignoreCase = true) -> true
                else -> false
            }
            if (matched) {
                match.set(dev)
                true
            } else {
                false
            }
        }
        return match.get()
    }

    private fun scan(
        context: Context,
        durationMs: Long,
        onFound: (FoundAppleTv) -> Boolean,
    ) {
        val appContext = context.applicationContext
        val nsd = runCatching {
            appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return

        val wifi = runCatching {
            appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        }.getOrNull()

        val multicastLock = runCatching {
            wifi?.createMulticastLock("tvpower-appletv-nsd")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val stopped = AtomicBoolean(false)
        val earlyStopLatch = CountDownLatch(1)
        val seenNames = ConcurrentHashMap.newKeySet<String>()
        val resolveWorker = Executors.newSingleThreadExecutor { r ->
            Thread(r, "TVPower-AppleTV-Nsd").apply { isDaemon = true }
        }
        val activeApi34Callbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

        fun handleResolved(serviceInfo: NsdServiceInfo) {
            if (stopped.get()) return
            val dev = parseResolvedService(serviceInfo) ?: return
            if (stopped.get()) return
            if (onFound(dev)) {
                stopped.set(true)
                earlyStopLatch.countDown()
            }
        }

        @Suppress("DEPRECATION")
        fun resolveLegacy(info: NsdServiceInfo) {
            if (stopped.get()) return
            runCatching {
                resolveWorker.submit {
                    if (stopped.get()) return@submit
                    val resolveLatch = CountDownLatch(1)
                    runCatching {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                resolveLatch.countDown()
                            }

                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                try {
                                    handleResolved(serviceInfo)
                                } finally {
                                    resolveLatch.countDown()
                                }
                            }
                        })
                    }.onFailure { resolveLatch.countDown() }
                    try {
                        resolveLatch.await(1_500L, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }

        fun resolveApi34(info: NsdServiceInfo) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || stopped.get()) return
            val key = info.serviceName.trim()
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    activeApi34Callbacks.remove(key)
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    handleResolved(serviceInfo)
                }

                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            activeApi34Callbacks[key] = callback
            runCatching {
                nsd.registerServiceInfoCallback(info, resolveWorker, callback)
            }.onFailure {
                activeApi34Callbacks.remove(key)
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                earlyStopLatch.countDown()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (stopped.get()) return
                val svcType = serviceInfo.serviceType.trimEnd('.')
                if (!svcType.equals(SERVICE_TYPE.trimEnd('.'), ignoreCase = true)) return
                val name = serviceInfo.serviceName.trim()
                if (name.isNotEmpty() && seenNames.add(name)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        resolveApi34(serviceInfo)
                    } else {
                        resolveLegacy(serviceInfo)
                    }
                }
            }
        }

        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            earlyStopLatch.await(durationMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            // Discovery aborted or NSD unavailable
        } finally {
            stopped.set(true)
            runCatching { nsd.stopServiceDiscovery(listener) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activeApi34Callbacks.values.forEach { cb ->
                    runCatching { nsd.unregisterServiceInfoCallback(cb) }
                }
                activeApi34Callbacks.clear()
            }
            resolveWorker.shutdownNow()
            runCatching { multicastLock?.let { if (it.isHeld) it.release() } }
        }
    }

    @Suppress("DEPRECATION")
    private fun parseResolvedService(info: NsdServiceInfo): FoundAppleTv? {
        val port = info.port
        if (port !in 1..65535) return null
        val candidates: List<InetAddress> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses
        } else {
            listOfNotNull(info.host)
        }
        val ip = pickBestLanIp(candidates) ?: return null

        val attrs = info.attributes
        val model = attrs[TXT_MODEL]?.toString(Charsets.UTF_8)?.trim()
        val flags = attrs[TXT_FLAGS]?.toString(Charsets.UTF_8)?.trim()
        if (!isAppleTvTxt(model, flags)) return null

        val svcName = info.serviceName.trim().ifEmpty { "Apple TV" }
        return FoundAppleTv(
            ip = ip,
            port = port,
            name = svcName,
            serviceName = svcName,
            model = model?.takeIf { it.isNotEmpty() },
        )
    }
}
