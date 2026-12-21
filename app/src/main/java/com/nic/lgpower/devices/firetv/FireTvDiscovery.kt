package com.nic.lgpower.devices.firetv

import android.content.Context
import android.net.Network
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.Inet4Address
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Discovers Amazon Fire TV / Fire TV Stick devices with ADB Debugging enabled on TCP port 5555.
 */
internal object FireTvDiscovery {

    data class FoundFireTv(
        val ip: String,
        val name: String,
    )

    private const val SCAN_MS = 2200L

    /** Blocking — call on a background thread. */
    fun discover(context: Context, lanOnly: Boolean = false): List<FoundFireTv> {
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

        return candidateIps
            .filter { LanHostValidator.isPrivateLanHost(it) }
            .sorted()
            .map { FoundFireTv(ip = it, name = "Fire TV") }
    }

    private fun portScan(local: Inet4Address, network: Network?, out: MutableSet<String>) {
        LanNetwork.scanSubnetPort(
            local = local,
            network = network,
            port = FireTvProto.ADB_PORT,
            connectTimeoutMs = 260,
            budgetMs = SCAN_MS,
            out = out,
            skipSelf = true,
        )
    }
}
