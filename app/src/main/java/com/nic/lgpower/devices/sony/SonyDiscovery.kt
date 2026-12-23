package com.nic.lgpower.devices.sony

import android.content.Context
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.devices.common.LanDiscovery
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Discovers Sony Bravia TVs on the local LAN using SSDP M-SEARCH for
 * `urn:schemas-sony-com:service:IRCC:1`, verified via `POST http://<ip>/sony/system`.
 */
internal object SonyDiscovery {

    data class FoundSony(
        val ip: String,
        val name: String,
        val mac: String = "",
    )

    private const val SCAN_MS = 2200L
    private const val SSDP_ST = "urn:schemas-sony-com:service:IRCC:1"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    /** Blocking — call on a background thread. */
    fun discover(context: Context, lanOnly: Boolean = false): List<FoundSony> {
        val candidateIps = LanDiscovery.collectCandidateIps(
            context = context,
            lanOnly = lanOnly,
            scanMs = SCAN_MS,
            ssdpQueries = listOf(
                LanDiscovery.SsdpQuery(
                    searchTarget = SSDP_ST,
                    lockTag = "tvpower_sony_ssdp",
                ) { text, senderIp ->
                    if (!text.contains("sony", ignoreCase = true) && !text.contains("IRCC", ignoreCase = true)) {
                        null
                    } else {
                        SonyProto.parseSsdpLocationHost(text) ?: senderIp
                    }
                }
            ),
        )
        return LanDiscovery.probeCandidates(candidateIps, timeoutMs = 2_500L) { ip -> probe(context, ip) }
            .distinctBy { it.ip }
            .sortedBy { it.name.lowercase() }
    }

    fun probe(context: Context, ip: String): FoundSony? {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null
        val client = AppHttp.lanClientFor(
            context = context,
            targetIp = ip,
            trustAll = false,
            connectTimeoutMs = 1_500L,
            readTimeoutMs = 1_800L,
        )
        return runCatching {
            val req = Request.Builder()
                .url(SonyProto.serviceUrl(ip, "system"))
                .post(SonyProto.getSystemInformationJson().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code == 403 || resp.code == 401) {
                    // Protected by PSK — confirms a Sony Bravia endpoint is listening here
                    return FoundSony(ip = ip, name = "Sony Bravia")
                }
                if (!resp.isSuccessful) return null
                val body = AppHttp.readBoundedUtf8(resp.body, 64 * 1024) ?: return null
                val info = SonyProto.parseSystemInfo(body) ?: return null
                FoundSony(ip = ip, name = info.name, mac = info.mac)
            }
        }.getOrNull()
    }
}
