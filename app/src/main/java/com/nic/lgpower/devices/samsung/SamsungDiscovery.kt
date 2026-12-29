package com.nic.lgpower.devices.samsung

import android.content.Context
import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import com.nic.lgpower.devices.common.LanDiscovery
import java.net.HttpURLConnection
import java.net.URL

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
        return try {
            val url = URL("http://${LanHostValidator.formatUrlHost(ip)}:${SamsungProto.PORT_WS}/api/v2/")
            val lan = LanNetwork.networkForTarget(context, ip)
            val conn = (lan?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            try {
                val bytes = conn.inputStream.use { AppIconCache.readBounded(it, 64 * 1024) } ?: return null
                val body = String(bytes, Charsets.UTF_8)
                SamsungProto.parseDeviceInfo(body)?.let { FoundSamsung(ip, it) }
            } finally {
                runCatching { conn.disconnect() }
            }
        } catch (_: Exception) {
            null
        }
    }
}
