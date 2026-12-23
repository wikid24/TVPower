package com.nic.lgpower.devices.roku

import android.content.Context
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import com.nic.lgpower.devices.common.LanDiscovery
import java.util.concurrent.TimeUnit
import okhttp3.Request

/**
 * Discovers Roku TVs and Roku Streaming devices on the local LAN using:
 * 1) SSDP M-SEARCH for `ST: roku:ecp` (`239.255.255.250:1900`), and
 * 2) Parallel TCP port-8060 fallback sweep, verified via `GET /query/device-info`.
 */
internal object RokuDiscovery {

    data class FoundRoku(
        val ip: String,
        val name: String,
        val model: String,
        val udn: String,
        val mac: String,
        val isTv: Boolean,
    )

    private const val SCAN_MS = 2200L

    private val http by lazy {
        AppHttp.newBuilder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(1800, TimeUnit.MILLISECONDS)
            .build()
    }

    /** Blocking — call on a background thread. */
    fun discover(context: Context, lanOnly: Boolean = false): List<FoundRoku> {
        val candidateIps = LanDiscovery.collectCandidateIps(
            context = context,
            lanOnly = lanOnly,
            scanMs = SCAN_MS,
            ssdpQueries = listOf(
                LanDiscovery.SsdpQuery(
                    searchTarget = RokuProto.SSDP_ST,
                    lockTag = "tvpower_roku_ssdp",
                    port = RokuProto.SSDP_PORT,
                ) { text, senderIp ->
                    RokuProto.parseSsdpLocationHost(text)
                        ?: if (text.contains("roku", ignoreCase = true)) senderIp else null
                }
            ),
            tcpPorts = intArrayOf(RokuProto.ECP_PORT),
        )
        return LanDiscovery.probeCandidates(candidateIps) { ip -> probe(context, ip) }
            .distinctBy { it.udn.ifBlank { it.ip } }
            .sortedBy { it.name.lowercase() }
    }

    /** Probes `GET http://<ip>:8060/query/device-info` to verify a Roku device. */
    fun probe(context: Context, ip: String): FoundRoku? {
        if (!LanHostValidator.isPrivateLanHost(ip)) return null
        val net = if (LanNetwork.isTethered(context, ip)) null else LanNetwork.get(context)
        val client = if (net != null) http.newBuilder().socketFactory(net.socketFactory).build() else http
        return runCatching {
            val req = Request.Builder().url(RokuProto.deviceInfoUrl(ip)).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val xml = AppHttp.readBoundedUtf8(resp.body, 256 * 1024) ?: return null
                val info = RokuProto.parseDeviceInfo(xml) ?: return null
                FoundRoku(
                    ip = ip,
                    name = info.displayName,
                    model = info.modelName,
                    udn = info.udn,
                    mac = info.bestMac,
                    isTv = info.isTv,
                )
            }
        }.getOrNull()
    }
}
