package com.nic.lgpower.devices.sony

import android.content.Context
import android.net.Network
import android.net.wifi.WifiManager
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.network.LanNetwork
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.Collections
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
        val candidateIps = Collections.synchronizedSet(LinkedHashSet<String>())
        val network = LanNetwork.get(context)
        if (network != null || !lanOnly) {
            ssdpScan(context, network, candidateIps)
        }
        if (candidateIps.isEmpty()) return emptyList()

        val found = Collections.synchronizedList(mutableListOf<FoundSony>())
        AppExecutors.runParallel(candidateIps, timeoutMs = 2_500L) { ip ->
            probe(context, ip)?.let { found.add(it) }
        }
        return found.distinctBy { it.ip }.sortedBy { it.name.lowercase() }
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

    private fun ssdpScan(context: Context, network: Network?, out: MutableSet<String>) {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wm?.createMulticastLock("tvpower_sony_ssdp")?.apply { acquire() } }.getOrNull()
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket().apply { soTimeout = 450 }
            network?.bindSocket(sock)
            val mSearch = (
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "ST: $SSDP_ST\r\n" +
                    "MX: 2\r\n\r\n"
                ).toByteArray()
            val group = InetAddress.getByName("239.255.255.250")
            val sendPkt = DatagramPacket(mSearch, mSearch.size, group, 1900)
            repeat(2) { runCatching { sock.send(sendPkt) } }
            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + SCAN_MS
            while (System.currentTimeMillis() < deadline) {
                try {
                    val rx = DatagramPacket(buf, buf.size)
                    sock.receive(rx)
                    val text = String(rx.data, 0, rx.length)
                    if (!text.contains("sony", ignoreCase = true) && !text.contains("IRCC", ignoreCase = true)) {
                        continue
                    }
                    val host = SonyProto.parseSsdpLocationHost(text) ?: rx.address.hostAddress
                    if (!host.isNullOrBlank() && LanHostValidator.isPrivateLanHost(host)) {
                        out.add(host)
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { sock?.close() }
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }
}
