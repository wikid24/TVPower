package com.nic.lgpower.devices.samsung

import android.content.Context
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.devices.common.LanDiscovery
import okhttp3.Request

/**
 * Discovers Samsung Tizen Smart TVs on the local LAN (or phone hotspot) via SSDP multicast
 * and a parallel port-8001 scan, verifying each candidate via `GET http://<ip>:8001/api/v2/`
 * to obtain friendly name, UDN fingerprint, Wi-Fi MAC (for Wake-on-LAN), and capabilities.
 */
object SamsungDiscovery {

    private const val SCAN_MS = 3000L

    data class FoundSamsung(
        val ip: String,
        val info: SamsungProto.DeviceInfo,
    )

    /** Blocking — call on a background thread. */
    fun discover(
        context: Context,
        lanOnly: Boolean = false,
        includeSubnetScan: Boolean = true,
    ): List<FoundSamsung> {
        val extractSamsung: (String, String?) -> String? = { msg, senderIp ->
            if (msg.contains("Samsung", ignoreCase = true) ||
                msg.contains("RemoteControlReceiver", ignoreCase = true)
            ) {
                senderIp
            } else {
                null
            }
        }
        val candidateIps = LanDiscovery.collectCandidateIps(
            context = context,
            lanOnly = lanOnly,
            scanMs = SCAN_MS,
            ssdpQueries = listOf(
                LanDiscovery.SsdpQuery(
                    searchTarget = "urn:samsung.com:device:RemoteControlReceiver:1",
                    lockTag = "tvpower_samsung_ssdp",
                    extractHost = extractSamsung,
                ),
                LanDiscovery.SsdpQuery(
                    searchTarget = "urn:schemas-upnp-org:device:MediaRenderer:1",
                    lockTag = "tvpower_samsung_ssdp_mr",
                    extractHost = extractSamsung,
                ),
            ),
            tcpPorts = if (includeSubnetScan) intArrayOf(SamsungProto.PORT_WS) else intArrayOf(),
            connectTimeoutMs = 300,
        )
        return LanDiscovery.probeCandidates(candidateIps, timeoutMs = 2_000L) { ip -> probe(context, ip) }
            .sortedBy { it.info.name.lowercase() }
    }

    /** Queries `http://<ip>:8001/api/v2/` to verify a Samsung Tizen TV and fetch its metadata. */
    fun probe(context: Context, ip: String, timeoutMs: Int = 1200): FoundSamsung? {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null
        return runCatching {
            val client = AppHttp.lanClientFor(
                context = context,
                targetIp = ip,
                trustAll = false,
                connectTimeoutMs = timeoutMs.toLong(),
                readTimeoutMs = timeoutMs.toLong(),
            )
            val req = Request.Builder()
                .url("http://${LanHostValidator.formatUrlHost(ip)}:${SamsungProto.PORT_WS}/api/v2/")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = AppHttp.readBoundedUtf8(resp.body, 64 * 1024) ?: return@use null
                SamsungProto.parseDeviceInfo(body)?.let { FoundSamsung(ip, it) }
            }
        }.getOrNull()
    }
}
