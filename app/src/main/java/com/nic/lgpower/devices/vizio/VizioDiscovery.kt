package com.nic.lgpower.devices.vizio

import android.content.Context
import android.net.Network
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.Inet4Address
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Request

/**
 * Discovers Vizio SmartCast TVs on the local LAN by scanning HTTPS port 7345 and verifying
 * the SmartCast `/state/device/power_mode` endpoint.
 */
internal object VizioDiscovery {

    data class FoundVizio(
        val ip: String,
        val name: String,
    )

    private const val SCAN_MS = 2200L

    /** Blocking — call on a background thread. */
    fun discover(context: Context, lanOnly: Boolean = false): List<FoundVizio> {
        val candidateIps = Collections.synchronizedSet(LinkedHashSet<String>())
        val network = LanNetwork.get(context)
        val local = LanNetwork.getLocalIpv4(context, network, lanOnly)
        val tethered = LanNetwork.tetheredAddresses(context)
            .filter { local == null || !it.address.copyOf(3).contentEquals(local.address.copyOf(3)) }

        val latch = CountDownLatch(1 + tethered.size)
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
        val found = Collections.synchronizedList(mutableListOf<FoundVizio>())
        AppExecutors.runParallel(candidateIps, timeoutMs = 3_000L) { ip ->
            probe(context, ip)?.let { found.add(it) }
        }
        return found.distinctBy { it.ip }.sortedBy { it.name.lowercase() }
    }

    fun probe(context: Context, ip: String): FoundVizio? {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null
        val client = AppHttp.lanClientFor(
            context = context,
            targetIp = ip,
            trustAll = true,
            connectTimeoutMs = 1_500L,
            readTimeoutMs = 1_800L,
        )
        for (port in intArrayOf(VizioProto.PORT_PRIMARY, VizioProto.PORT_LEGACY)) {
            val verified = runCatching {
                val req = Request.Builder()
                    .url("${VizioProto.baseUrl(ip, port)}/state/device/power_mode")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val body = AppHttp.readBoundedUtf8(resp.body, 64 * 1024) ?: return@use false
                    VizioProto.parsePowerMode(body) != null || VizioProto.isStatusSuccess(body)
                }
            }.getOrDefault(false)
            if (verified) {
                val friendly = runCatching {
                    val req = Request.Builder()
                        .url("${VizioProto.baseUrl(ip, port)}/state/device/deviceinfo")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = AppHttp.readBoundedUtf8(resp.body, 64 * 1024) ?: return@use null
                        VizioProto.parseDeviceName(body)
                    }
                }.getOrNull()
                return FoundVizio(ip = ip, name = friendly?.ifBlank { null } ?: "Vizio TV")
            }
        }
        return null
    }

    private fun portScan(local: Inet4Address, network: Network?, out: MutableSet<String>) {
        LanNetwork.scanSubnetPort(
            local = local,
            network = network,
            port = VizioProto.PORT_PRIMARY,
            connectTimeoutMs = 280,
            budgetMs = SCAN_MS,
            out = out,
            skipSelf = true,
        )
    }
}
