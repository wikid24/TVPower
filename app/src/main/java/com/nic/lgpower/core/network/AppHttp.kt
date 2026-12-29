package com.nic.lgpower.core.network

import android.content.Context
import android.net.Network
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Shared base [OkHttpClient] and cached LAN-bound client factory so every HTTP/WebSocket client
 * in the app shares a single dispatcher thread pool and connection pool instead of spinning up
 * separate pools or allocating a fresh `NoDelaySocketFactory` client on every request.
 */
internal object AppHttp {

    private val blockNonLanCleartext = okhttp3.Interceptor { chain ->
        val url = chain.request().url
        if (!url.isHttps && !LanHostValidator.isPrivateLanHost(url.host)) {
            throw java.io.IOException("Blocked cleartext HTTP request to non-LAN host: ${url.host}")
        }
        chain.proceed(chain.request())
    }

    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(blockNonLanCleartext)
            .addNetworkInterceptor(blockNonLanCleartext)
            .build()
    }

    /** Standard verified-TLS builder sharing [base]'s dispatcher and connection pool. */
    fun newBuilder(): OkHttpClient.Builder = base.newBuilder()

    /**
     * DNS wrapper for LAN clients that resolves through [network] when bound (so `.local` mDNS
     * works even when cellular/VPN is default) and verifies every resolved IP is private/local.
     */
    private fun privateLanDnsFor(network: Network?): okhttp3.Dns = object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            val resolved = if (network != null) {
                runCatching { network.getAllByName(hostname).toList() }
                    .getOrElse { okhttp3.Dns.SYSTEM.lookup(hostname) }
            } else {
                okhttp3.Dns.SYSTEM.lookup(hostname)
            }
            val privateOnly = resolved.filter { addr ->
                val raw = addr.hostAddress?.substringBefore('%') ?: return@filter false
                // Delegate directly to LanHostValidator so deprecated IPv6 site-local fec0::/10
                // (which InetAddress.isSiteLocalAddress permits) is consistently rejected.
                LanHostValidator.isPrivateLanHost(raw)
            }
            if (privateOnly.isEmpty()) {
                throw java.net.UnknownHostException("Blocked non-LAN DNS resolution for host: $hostname")
            }
            return privateOnly
        }
    }

    private val defaultPrivateLanDns = privateLanDnsFor(null)

    private data class LanClientKey(
        val networkHandle: Long,
        val trustAll: Boolean,
        val connectTimeoutMs: Long,
        val readTimeoutMs: Long,
        val pingIntervalSecs: Long,
    )

    private val lanCacheLock = Any()
    private val lanClientCache = LinkedHashMap<LanClientKey, OkHttpClient>(8, 0.75f, true)
    private const val MAX_CACHED_LAN_CLIENTS = 8

    /**
     * Returns a cached [OkHttpClient] bound to the current active LAN [Network] (or default
     * routing when [targetIp] is on a USB/Wi-Fi tethered interface) with `TCP_NODELAY` enabled.
     * Redirects are always disabled and both hostname and resolved IP are constrained to private
     * LAN ranges so custom headers (`X-Plex-Token`, `X-Auth-PSK`, `Authorization`) can never be
     * redirected off-LAN.
     */
    fun lanClientFor(
        context: Context,
        targetIp: String,
        trustAll: Boolean = false,
        connectTimeoutMs: Long = 3_000L,
        readTimeoutMs: Long = 5_000L,
        pingIntervalSecs: Long = 0L,
    ): OkHttpClient {
        val net: Network? = LanNetwork.networkForTarget(context, targetIp)
        val handle = net?.networkHandle ?: 0L
        val key = LanClientKey(handle, trustAll, connectTimeoutMs, readTimeoutMs, pingIntervalSecs)
        synchronized(lanCacheLock) {
            lanClientCache[key]?.let { return it }
            val builder = newLanBuilder(trustAll)
            val sf = NoDelaySocketFactory(net?.socketFactory ?: SocketFactory.getDefault())
            val built = builder
                .dns(if (net != null) privateLanDnsFor(net) else defaultPrivateLanDns)
                .socketFactory(sf)
                .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .apply {
                    if (pingIntervalSecs > 0L) pingInterval(pingIntervalSecs, TimeUnit.SECONDS)
                }
                .build()
            lanClientCache[key] = built
            while (lanClientCache.size > MAX_CACHED_LAN_CLIENTS) {
                val eldest = lanClientCache.entries.iterator().next().key
                lanClientCache.remove(eldest)
            }
            return built
        }
    }

    /**
     * Reads at most [maxBytes] from [body] into a [ByteArray] to prevent OOM crashes from
     * malicious or malfunctioning LAN devices / servers returning unbounded payloads.
     */
    fun readBoundedBytes(body: ResponseBody?, maxBytes: Int = 512 * 1024): ByteArray? {
        if (body == null) return null
        val contentLen = body.contentLength()
        if (contentLen > maxBytes) return null
        return body.byteStream().use { input ->
            val out = ByteArrayOutputStream(contentLen.takeIf { it in 1..maxBytes }?.toInt() ?: 4096)
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    /**
     * Reads at most [maxBytes] from [body] into a UTF-8 string to prevent OOM crashes from
     * malicious or malfunctioning LAN devices / servers returning unbounded payloads.
     */
    fun readBoundedUtf8(body: ResponseBody?, maxBytes: Int = 512 * 1024): String? =
        readBoundedBytes(body, maxBytes)?.toString(StandardCharsets.UTF_8)

    private val lanTrustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val lanSslContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(lanTrustAllManager), SecureRandom())
        }
    }

    /**
     * Shared builder for private-LAN endpoints. Always disables HTTP/SSL redirects and enforces
     * private-LAN host + DNS resolution validation; enables trust-all TLS only when [trustAll]
     * is true (for local TVs serving self-signed certs).
     */
    fun newLanBuilder(trustAll: Boolean = false): OkHttpClient.Builder =
        base.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(defaultPrivateLanDns)
            .addInterceptor { chain ->
                val host = chain.request().url.host
                if (!LanHostValidator.isPrivateLanHost(host)) {
                    throw java.io.IOException("Blocked LAN request to non-LAN host: $host")
                }
                chain.proceed(chain.request())
            }
            .apply {
                if (trustAll) {
                    sslSocketFactory(lanSslContext.socketFactory, lanTrustAllManager)
                    hostnameVerifier { _, _ -> true }
                }
            }
}
