package com.nic.lgpower.devices.androidtv

import android.content.SharedPreferences
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.net.Socket
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * Generates, persists, and loads the client's self-signed 2048-bit RSA certificate
 * required for mutual-TLS pairing (port 6467) and remote sessions (port 6466).
 */
internal object ShieldCert {

    private const val PREF_PRIV = "shield_client_priv_b64"
    private const val PREF_CERT = "shield_client_cert_b64"
    private const val PREF_INSTALL_ID = "shield_client_install_id"
    internal const val LEGACY_COMMON_NAME = "tvpower"

    data class Identity(val privateKey: PrivateKey, val certificate: X509Certificate)

    /**
     * Returns a persistent per-install 8-hex-char identifier so multiple phones running TV Power
     * never share the same X.509 Subject CN or pairing name on an Android TV / NVIDIA Shield.
     */
    @Synchronized
    fun installId(prefs: SharedPreferences): String {
        val existing = prefs.getString(PREF_INSTALL_ID, null)?.trim()
        if (!existing.isNullOrEmpty() && existing.length >= 8 && existing.all { it.isLetterOrDigit() }) {
            return existing
        }
        val fresh = ByteArray(4).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        prefs.edit().putString(PREF_INSTALL_ID, fresh).apply()
        return fresh
    }

    fun clientCommonName(prefs: SharedPreferences): String = "tvpower-${installId(prefs)}"

    fun clientDisplayName(prefs: SharedPreferences, model: String? = android.os.Build.MODEL): String {
        val base = model?.trim()?.takeIf { it.isNotEmpty() } ?: "TV Power"
        return "$base (${installId(prefs).take(4)})"
    }

    /**
     * Returns true when [cert] uses the legacy hardcoded `CN=tvpower` subject that collided across
     * multiple phones paired to the same Android TV / Shield TrustStore.
     */
    fun isLegacySharedCert(cert: X509Certificate): Boolean {
        val dn = cert.subjectX500Principal?.name?.trim().orEmpty()
        return dn.equals("CN=$LEGACY_COMMON_NAME", ignoreCase = true)
    }

    @Synchronized
    fun getOrCreate(prefs: SharedPreferences): Identity {
        loadSaved(prefs)?.let { return it }
        return createAndPersist(prefs, clientCommonName(prefs))
    }

    /**
     * Loads the persistent client identity for a new pairing handshake on port 6467.
     * If this device still holds a legacy shared `CN=tvpower` certificate, automatically rotates
     * it to a unique `CN=tvpower-<installId>` certificate so pairing a second phone never
     * overwrites another phone's trusted certificate on the Shield / Android TV.
     */
    @Synchronized
    fun ensureUniqueForPairing(prefs: SharedPreferences): Identity {
        val existing = loadSaved(prefs)
        if (existing != null && !isLegacySharedCert(existing.certificate)) {
            return existing
        }
        return createAndPersist(prefs, clientCommonName(prefs))
    }

    private fun loadSaved(prefs: SharedPreferences): Identity? {
        val privB64 = prefs.getString(PREF_PRIV, null)
        val certB64 = prefs.getString(PREF_CERT, null)
        if (privB64.isNullOrBlank() || certB64.isNullOrBlank()) return null
        return runCatching {
            val privBytes = Base64.decode(privB64, Base64.NO_WRAP)
            val certBytes = Base64.decode(certB64, Base64.NO_WRAP)
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privBytes))
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
            Identity(key, cert)
        }.getOrNull()
    }

    private fun createAndPersist(prefs: SharedPreferences, commonName: String): Identity {
        val fresh = generateSelfSigned(commonName)
        prefs.edit()
            .putString(PREF_PRIV, Base64.encodeToString(fresh.privateKey.encoded, Base64.NO_WRAP))
            .putString(PREF_CERT, Base64.encodeToString(fresh.certificate.encoded, Base64.NO_WRAP))
            .apply()
        return fresh
    }

    /** Pure-Java self-signed X.509 v3 DER certificate generator (works on Android and JVM tests). */
    fun generateSelfSigned(commonName: String = LEGACY_COMMON_NAME): Identity {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val kp = kpg.generateKeyPair()

        val serial = BigInteger(63, SecureRandom()).abs().max(BigInteger.ONE)
        val sigAlgId = derSeq(
            // sha256WithRSAEncryption: 1.2.840.113549.1.1.11
            derTag(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)),
            derTag(0x05, ByteArray(0)),
        )
        val name = derSeq(
            derTag(
                0x31,
                derSeq(
                    // commonName: 2.5.4.3
                    derTag(0x06, byteArrayOf(0x55, 0x04, 0x03)),
                    derTag(0x0C, commonName.toByteArray(Charsets.UTF_8)),
                )
            )
        )
        val validity = derSeq(
            derTag(0x17, "200101000000Z".toByteArray(Charsets.US_ASCII)),
            derTag(0x17, "491231235959Z".toByteArray(Charsets.US_ASCII)),
        )
        val tbs = derSeq(
            derTag(0xA0, derInt(BigInteger.valueOf(2))), // v3
            derInt(serial),
            sigAlgId,
            name,
            validity,
            name,
            kp.public.encoded, // SubjectPublicKeyInfo
        )
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(kp.private)
        signer.update(tbs)
        val sigBytes = signer.sign()

        val certDer = derSeq(
            tbs,
            sigAlgId,
            derTag(0x03, byteArrayOf(0x00) + sigBytes),
        )
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        return Identity(kp.private, cert)
    }

    fun sslContext(identity: Identity, onServerCert: ((X509Certificate) -> Unit)? = null): SSLContext {
        val km: KeyManager = object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = arrayOf("client")
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: Socket?) = "client"
            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?) = null
            override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: Socket?) = null
            override fun getCertificateChain(alias: String?) = arrayOf(identity.certificate)
            override fun getPrivateKey(alias: String?) = identity.privateKey
        }
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                if (leaf != null) onServerCert?.invoke(leaf)
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLSv1.2").apply {
            init(arrayOf(km), arrayOf<TrustManager>(tm), SecureRandom())
        }
    }

    fun certFingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun rsaParts(cert: X509Certificate): Pair<ByteArray, ByteArray>? {
        val pub = cert.publicKey as? RSAPublicKey ?: return null
        return pub.modulus.toMinimalUnsignedBytes() to pub.publicExponent.toMinimalUnsignedBytes()
    }

    internal fun BigInteger.toMinimalUnsignedBytes(): ByteArray {
        val raw = toByteArray()
        var i = 0
        while (i < raw.size - 1 && raw[i] == 0.toByte()) i++
        return if (i == 0) raw else raw.copyOfRange(i, raw.size)
    }

    private fun derInt(v: BigInteger): ByteArray = derTag(0x02, v.toByteArray())

    private fun derSeq(vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        parts.forEach { body.write(it) }
        return derTag(0x30, body.toByteArray())
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            else -> {
                out.write(0x82)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}
