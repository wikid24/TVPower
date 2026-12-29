package com.nic.lgpower.devices.appletv

import com.nic.lgpower.core.crypto.ChaCha20Poly1305
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519

/**
 * Cryptographic primitives for Apple TV Companion Link HAP pairing and session encryption.
 *
 * Reuses TV Power's shared zero-dependency [ChaCha20Poly1305] AEAD and Android's built-in JCA
 * `SHA-512` / `HmacSHA512` (RFC 5869 HKDF), keeping BouncyCastle strictly for audited `Ed25519`
 * and `X25519` curve math so R8 strips all other BouncyCastle classes.
 */
internal object AppleTvCrypto {

    private val secureRandom = SecureRandom()
    private val EMPTY_BYTES = ByteArray(0)

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also(secureRandom::nextBytes)

    fun sha512(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-512")
        for (part in parts) digest.update(part)
        return digest.digest()
    }

    private fun hmacSha512(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val effectiveKey = if (key.isEmpty()) ByteArray(64) else key
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(effectiveKey, "HmacSHA512"))
        for (part in parts) mac.update(part)
        return mac.doFinal()
    }

    /** RFC 5869 HKDF-SHA512 (Extract + Expand) over built-in JCA `HmacSHA512`. */
    fun hkdfSha512(
        salt: ByteArray,
        info: ByteArray,
        inputKeyMaterial: ByteArray,
        length: Int = 32,
    ): ByteArray {
        val prk = hmacSha512(salt, inputKeyMaterial)
        val out = ByteArray(length)
        var t = EMPTY_BYTES
        var offset = 0
        var counter = 1
        while (offset < length) {
            t = hmacSha512(prk, t, info, byteArrayOf(counter.toByte()))
            val take = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, take)
            offset += take
            counter++
        }
        return out
    }

    fun hkdfSha512(
        salt: String,
        info: String,
        inputKeyMaterial: ByteArray,
        length: Int = 32,
    ): ByteArray = hkdfSha512(
        salt.toByteArray(Charsets.UTF_8),
        info.toByteArray(Charsets.UTF_8),
        inputKeyMaterial,
        length,
    )

    /** ChaCha20-Poly1305 AEAD encrypt (appends 16-byte Poly1305 tag). */
    fun chaChaEncrypt(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray = ChaCha20Poly1305.seal(key, padNonce(nonce), aad ?: EMPTY_BYTES, plaintext)

    /** ChaCha20-Poly1305 AEAD decrypt of ciphertext + 16-byte tag. */
    fun chaChaDecrypt(
        key: ByteArray,
        nonce: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray = ChaCha20Poly1305.open(key, padNonce(nonce), aad ?: EMPTY_BYTES, ciphertext)
        ?: throw GeneralSecurityException("ChaCha20-Poly1305 authentication tag mismatch")

    /** Left-pads short HAP ASCII nonces (e.g. "PS-Msg05") with zeros to 12 bytes. */
    fun padNonce(nonce: ByteArray): ByteArray =
        if (nonce.size >= 12) nonce else ByteArray(12 - nonce.size) + nonce

    fun padNonce(nonce: String): ByteArray = padNonce(nonce.toByteArray(Charsets.US_ASCII))

    /** 12-byte little-endian message counter nonce used by Companion Link encrypted frames. */
    fun counterNonce(counter: Long): ByteArray = ByteArray(12) { i ->
        if (i < 8) ((counter ushr (8 * i)) and 0xFF).toByte() else 0
    }

    // Ed25519 (RFC 8032 direct — avoids BC CryptoServicesRegistrar & parameter wrappers)

    fun ed25519PublicKey(seed: ByteArray): ByteArray {
        val pub = ByteArray(Ed25519.PUBLIC_KEY_SIZE)
        Ed25519.generatePublicKey(seed, 0, pub, 0)
        return pub
    }

    fun ed25519Sign(seed: ByteArray, message: ByteArray): ByteArray {
        val sig = ByteArray(Ed25519.SIGNATURE_SIZE)
        Ed25519.sign(seed, 0, message, 0, message.size, sig, 0)
        return sig
    }

    fun ed25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = try {
        if (publicKey.size != Ed25519.PUBLIC_KEY_SIZE || signature.size != Ed25519.SIGNATURE_SIZE) {
            false
        } else {
            Ed25519.verify(signature, 0, publicKey, 0, message, 0, message.size)
        }
    } catch (_: Exception) {
        false
    }

    // X25519 (RFC 7748 direct — avoids BC Agreement/KeyParameter wrappers)

    fun x25519PublicKey(privateKey: ByteArray): ByteArray {
        require(privateKey.size == X25519.SCALAR_SIZE) { "X25519 private key must be 32 bytes" }
        val pub = ByteArray(X25519.POINT_SIZE)
        X25519.scalarMultBase(privateKey, 0, pub, 0)
        return pub
    }

    fun x25519SharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        if (privateKey.size != X25519.SCALAR_SIZE || peerPublicKey.size != X25519.POINT_SIZE) {
            throw PairingException("Invalid X25519 key length")
        }
        val secret = ByteArray(X25519.POINT_SIZE)
        if (!X25519.calculateAgreement(privateKey, 0, peerPublicKey, 0, secret, 0)) {
            throw PairingException("Invalid X25519 peer public key (low-order point)")
        }
        return secret
    }
}

/**
 * HAP SRP-6a client (RFC 5054 3072-bit prime, g = 5, SHA-512, username "Pair-Setup").
 *
 * Matches `pyatv` / `srptools` byte-for-byte:
 * - K = SHA-512(S) is the 64-byte session key passed into Pair-Setup HKDFs.
 * - Integer terms in proof hashes use minimal-length big-endian encoding (leading zeros stripped).
 * - x = H(salt | H(username ":" pin)).
 */
internal class HapSrpClient(
    private val username: String,
    private val pin: String,
    privateKey: ByteArray = AppleTvCrypto.randomBytes(32),
) {
    private val a = BigInteger(1, privateKey)
    private val bigA: BigInteger = G.modPow(a, N)

    /** Client public key A = g^a mod N. */
    val publicKey: ByteArray get() = minimalBytes(bigA)

    private var sessionKeyInternal: ByteArray? = null
    private var clientProofInternal: ByteArray? = null

    /** K = H(S): 64-byte session key fed into Pair-Setup HKDF derivations. */
    val sessionKey: ByteArray
        get() = sessionKeyInternal ?: error("processServerParams must be called first")

    /** Client proof M1 sent in Pair-Setup M3. */
    val clientProof: ByteArray
        get() = clientProofInternal ?: error("processServerParams must be called first")

    fun processServerParams(serverPublicKey: ByteArray, salt: ByteArray) {
        if (serverPublicKey.isEmpty() || serverPublicKey.size > GROUP_LENGTH) {
            throw IllegalArgumentException("Invalid SRP server public key length")
        }
        val b = BigInteger(1, serverPublicKey)
        if (b.mod(N) == BigInteger.ZERO) throw IllegalArgumentException("Invalid SRP server public key")

        val x = BigInteger(
            1,
            AppleTvCrypto.sha512(
                salt,
                AppleTvCrypto.sha512("$username:$pin".toByteArray(Charsets.UTF_8)),
            ),
        )
        val u = BigInteger(1, AppleTvCrypto.sha512(pad(bigA), pad(b)))
        if (u == BigInteger.ZERO) throw IllegalArgumentException("Invalid SRP scrambling parameter")
        val k = BigInteger(1, AppleTvCrypto.sha512(minimalBytes(N), pad(G)))

        val v = G.modPow(x, N)
        val base = b.subtract(k.multiply(v)).mod(N)
        val s = base.modPow(a.add(u.multiply(x)), N)
        if (s == BigInteger.ZERO) throw IllegalArgumentException("Invalid SRP shared secret")
        val key = AppleTvCrypto.sha512(minimalBytes(s))
        sessionKeyInternal = key

        val hN = BigInteger(1, AppleTvCrypto.sha512(minimalBytes(N)))
        val hG = BigInteger(1, AppleTvCrypto.sha512(minimalBytes(G)))
        val hI = BigInteger(1, AppleTvCrypto.sha512(username.toByteArray(Charsets.UTF_8)))
        clientProofInternal = AppleTvCrypto.sha512(
            minimalBytes(hN.xor(hG)),
            minimalBytes(hI),
            salt,
            minimalBytes(bigA),
            minimalBytes(b),
            key,
        )
    }

    /** Verifies the server proof M2 = H(A | M1 | K) in constant time. */
    fun verifyServerProof(serverProof: ByteArray): Boolean {
        val expected = AppleTvCrypto.sha512(minimalBytes(bigA), clientProof, sessionKey)
        return expected.size == serverProof.size &&
            ChaCha20Poly1305.constantTimeEquals(expected, 0, serverProof, 0, expected.size)
    }

    private fun pad(value: BigInteger): ByteArray {
        val bytes = minimalBytes(value)
        return if (bytes.size >= GROUP_LENGTH) bytes else ByteArray(GROUP_LENGTH - bytes.size) + bytes
    }

    companion object {
        /** RFC 5054 3072-bit prime. */
        internal val N = BigInteger(
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74" +
                "020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F1437" +
                "4FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED" +
                "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF05" +
                "98DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB" +
                "9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B" +
                "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718" +
                "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33" +
                "A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7" +
                "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864" +
                "D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E2" +
                "08E24FA074E5AB3143DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF",
            16,
        )

        internal val G: BigInteger = BigInteger.valueOf(5)
        private const val GROUP_LENGTH = 384

        internal fun minimalBytes(value: BigInteger): ByteArray {
            val bytes = value.toByteArray()
            var start = 0
            while (start < bytes.size - 1 && bytes[start] == 0.toByte()) start++
            return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
        }
    }
}
