package com.nic.lgpower.devices.appletv

import java.math.BigInteger
import java.security.SecureRandom
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

/**
 * Cryptographic primitives for Apple TV Companion Link HAP pairing and session encryption.
 *
 * Uses BouncyCastle's lightweight API (`org.bouncycastle.crypto.*`) directly without registering
 * a JCA provider, keeping behavior identical across API 26+ and letting R8 strip unused classes.
 */
internal object AppleTvCrypto {

    private val secureRandom = SecureRandom()

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also(secureRandom::nextBytes)

    fun sha512(vararg parts: ByteArray): ByteArray {
        val digest = SHA512Digest()
        for (part in parts) digest.update(part, 0, part.size)
        val out = ByteArray(digest.digestSize)
        digest.doFinal(out, 0)
        return out
    }

    fun hkdfSha512(
        salt: ByteArray,
        info: ByteArray,
        inputKeyMaterial: ByteArray,
        length: Int = 32,
    ): ByteArray {
        val generator = HKDFBytesGenerator(SHA512Digest())
        generator.init(HKDFParameters(inputKeyMaterial, salt, info))
        val out = ByteArray(length)
        generator.generateBytes(out, 0, length)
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
    ): ByteArray = aead(true, key, nonce, plaintext, aad)

    /** ChaCha20-Poly1305 AEAD decrypt of ciphertext + 16-byte tag. */
    fun chaChaDecrypt(
        key: ByteArray,
        nonce: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray = aead(false, key, nonce, ciphertext, aad)

    private fun aead(
        forEncryption: Boolean,
        key: ByteArray,
        nonce: ByteArray,
        input: ByteArray,
        aad: ByteArray?,
    ): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(forEncryption, AEADParameters(KeyParameter(key), 128, padNonce(nonce), aad))
        val out = ByteArray(cipher.getOutputSize(input.size))
        val n = cipher.processBytes(input, 0, input.size, out, 0)
        val total = n + cipher.doFinal(out, n)
        return if (total == out.size) out else out.copyOf(total)
    }

    /** Left-pads short HAP ASCII nonces (e.g. "PS-Msg05") with zeros to 12 bytes. */
    fun padNonce(nonce: ByteArray): ByteArray =
        if (nonce.size >= 12) nonce else ByteArray(12 - nonce.size) + nonce

    fun padNonce(nonce: String): ByteArray = padNonce(nonce.toByteArray(Charsets.US_ASCII))

    /** 12-byte little-endian message counter nonce used by Companion Link encrypted frames. */
    fun counterNonce(counter: Long): ByteArray = ByteArray(12) { i ->
        if (i < 8) ((counter ushr (8 * i)) and 0xFF).toByte() else 0
    }

    // Ed25519 (long-term controller/accessory identity keys)

    fun ed25519PublicKey(seed: ByteArray): ByteArray =
        Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    fun ed25519Sign(seed: ByteArray, message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun ed25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = try {
        if (publicKey.size != 32 || signature.size != 64) {
            false
        } else {
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        }
    } catch (_: Exception) {
        false
    }

    // X25519 (Pair-Verify ephemeral Diffie-Hellman)

    fun x25519PublicKey(privateKey: ByteArray): ByteArray =
        X25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded

    fun x25519SharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey, 0))
        return ByteArray(agreement.agreementSize).also {
            agreement.calculateAgreement(X25519PublicKeyParameters(peerPublicKey, 0), it, 0)
        }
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
        val k = BigInteger(1, AppleTvCrypto.sha512(minimalBytes(N), pad(G)))

        val v = G.modPow(x, N)
        val base = b.subtract(k.multiply(v)).mod(N)
        val s = base.modPow(a.add(u.multiply(x)), N)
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

    /** Verifies the server proof M2 = H(A | M1 | K). */
    fun verifyServerProof(serverProof: ByteArray): Boolean {
        val expected = AppleTvCrypto.sha512(minimalBytes(bigA), clientProof, sessionKey)
        return expected.contentEquals(serverProof)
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
