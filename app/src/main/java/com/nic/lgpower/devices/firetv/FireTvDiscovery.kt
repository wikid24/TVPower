package com.nic.lgpower.devices.firetv

import android.content.Context
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.devices.common.LanDiscovery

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
        val candidateIps = LanDiscovery.collectCandidateIps(
            context = context,
            lanOnly = lanOnly,
            scanMs = SCAN_MS,
            tcpPorts = intArrayOf(FireTvProto.ADB_PORT),
            connectTimeoutMs = 260,
        )
        return candidateIps
            .filter { LanHostValidator.isPrivateLanHost(it) }
            .sorted()
            .map { FoundFireTv(ip = it, name = "Fire TV") }
    }
}
