package com.nic.lgpower.core

import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Shared base [OkHttpClient] so every HTTP/WebSocket client in the app shares a single
 * dispatcher thread pool and connection pool instead of spinning up separate pools per client.
 */
internal object AppHttp {

    val base: OkHttpClient by lazy { OkHttpClient() }

    /** Standard verified-TLS builder sharing [base]'s dispatcher and connection pool. */
    fun newBuilder(): OkHttpClient.Builder = base.newBuilder()

    /**
     * Reads at most [maxBytes] from [body] into a UTF-8 string to prevent OOM crashes from
     * malicious or malfunctioning LAN devices / servers returning unbounded payloads.
     */
    fun readBoundedUtf8(body: ResponseBody?, maxBytes: Int = 512 * 1024): String? {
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
            out.toString(StandardCharsets.UTF_8.name())
        }
    }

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
     * Builder for strictly private-LAN TV endpoints (LG webOS port 3001, Samsung Tizen port 8002)
     * that serve local self-signed certificates. Never use for public internet hosts.
     */
    fun newLanTrustAllBuilder(): OkHttpClient.Builder =
        base.newBuilder()
            .sslSocketFactory(lanSslContext.socketFactory, lanTrustAllManager)
            .hostnameVerifier { _, _ -> true }
}
