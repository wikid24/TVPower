package com.nic.lgpower.devices.pc

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Zero-dependency RFC 2104 HMAC-SHA256 + RFC 8439 ChaCha20-Poly1305 AEAD matching
 * `pc-server/src/crypto.rs` bit-for-bit (works identically on Android API 26–36 and JVM tests).
 */
object WifiPcCrypto {

    const val AEAD_TAG_LEN = 16
    private val rng = SecureRandom()

    fun randomNonce16(): ByteArray = ByteArray(16).also { rng.nextBytes(it) }

    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) mac.update(p)
        return mac.doFinal()
    }

    fun constantTimeEquals(a: ByteArray, aOff: Int, b: ByteArray, bOff: Int, len: Int): Boolean =
        com.nic.lgpower.core.crypto.ChaCha20Poly1305.constantTimeEquals(a, aOff, b, bOff, len)

    private fun putBe64(out: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) {
            out[off + i] = ((v ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
    }

    fun chacha20Poly1305Seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
        com.nic.lgpower.core.crypto.ChaCha20Poly1305.seal(key, nonce, aad, plaintext)

    fun chacha20Poly1305Open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? =
        com.nic.lgpower.core.crypto.ChaCha20Poly1305.open(key, nonce, aad, sealed)

    // ── Protocol V2 Auth Proof & Direction-Separated Session Cipher ───────────

    private val AUTH_LABEL = "TVPOWER_AUTH_V2".toByteArray(StandardCharsets.US_ASCII)
    private val C2S_LABEL = "TVPOWER_C2S_KEY_V2".toByteArray(StandardCharsets.US_ASCII)
    private val S2C_LABEL = "TVPOWER_S2C_KEY_V2".toByteArray(StandardCharsets.US_ASCII)
    private val UDP_LABEL = "TVPOWER_UDP_KEY_V2".toByteArray(StandardCharsets.US_ASCII)

    fun computeAuthProof(token: String, clientNonce: ByteArray, serverNonce: ByteArray): ByteArray {
        val tok = token.toByteArray(StandardCharsets.UTF_8)
        return try {
            hmacSha256(tok, AUTH_LABEL, clientNonce, serverNonce)
        } finally {
            tok.fill(0)
        }
    }

    /** Short non-secret token fingerprint (16 hex chars) for pinning V2-capable devices in prefs. */
    fun tokenPinId(token: String): String {
        val tok = token.toByteArray(StandardCharsets.UTF_8)
        val digest = try {
            java.security.MessageDigest.getInstance("SHA-256").digest(tok)
        } finally {
            tok.fill(0)
        }
        val hex = "0123456789abcdef"
        val out = CharArray(16)
        for (i in 0 until 8) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    class SessionCipher private constructor(
        private val txKey: ByteArray,
        private val rxKey: ByteArray,
        private val udpMacKey: ByteArray,
    ) {
        private var txCounter: Long = 1L
        private var rxCounter: Long = 1L
        // Pre-allocated per-session crypto helpers (avoid per-packet Mac/KeySpec/nonce GC churn)
        private val txKeySpec = SecretKeySpec(txKey, "ChaCha20")
        private val txNonceScratch = ByteArray(12)
        private val txAadScratch = ByteArray(8)
        private val udpMac: Mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(udpMacKey, "HmacSHA256"))
        }
        private val udpTagScratch = ByteArray(32)

        companion object {
            fun forClient(token: String, clientNonce: ByteArray, serverNonce: ByteArray): SessionCipher {
                val tok = token.toByteArray(StandardCharsets.UTF_8)
                return try {
                    val c2s = hmacSha256(tok, C2S_LABEL, clientNonce, serverNonce)
                    val s2c = hmacSha256(tok, S2C_LABEL, clientNonce, serverNonce)
                    val udp = hmacSha256(tok, UDP_LABEL, clientNonce, serverNonce)
                    SessionCipher(txKey = c2s, rxKey = s2c, udpMacKey = udp)
                } finally {
                    tok.fill(0)
                }
            }

            internal fun forServer(token: String, clientNonce: ByteArray, serverNonce: ByteArray): SessionCipher {
                val tok = token.toByteArray(StandardCharsets.UTF_8)
                return try {
                    val c2s = hmacSha256(tok, C2S_LABEL, clientNonce, serverNonce)
                    val s2c = hmacSha256(tok, S2C_LABEL, clientNonce, serverNonce)
                    val udp = hmacSha256(tok, UDP_LABEL, clientNonce, serverNonce)
                    SessionCipher(txKey = s2c, rxKey = c2s, udpMacKey = udp)
                } finally {
                    tok.fill(0)
                }
            }
        }

        /** Writes an 8-byte truncated HMAC-SHA256 tag over `packet[0 until bodyLen]` into `packet[bodyLen..]`. */
        fun appendUdpTag(packet: ByteArray, bodyLen: Int) {
            synchronized(udpMac) {
                udpMac.update(packet, 0, bodyLen)
                udpMac.doFinal(udpTagScratch, 0)
                System.arraycopy(udpTagScratch, 0, packet, bodyLen, WifiPcProto.UDP_TAG_LEN)
            }
        }

        /** Zeroizes all session key material on disconnect. */
        fun zeroize() {
            txKey.fill(0)
            rxKey.fill(0)
            udpMacKey.fill(0)
            udpTagScratch.fill(0)
        }

        /**
         * Zero-allocation streaming encoder: encrypts `[innerOp][plainWithOp[1..1+payloadLen]]`
         * and writes the complete outer wire frame `[lenHi][lenLo][OP_ENC_FRAME][ciphertext+tag]`
         * directly into [dstFrameBuf]. Caller must hold write lock and place `payload` at offset 1.
         */
        fun encryptFrameInto(
            innerOp: Int,
            plainWithOp: ByteArray,
            payloadLen: Int,
            dstFrameBuf: ByteArray,
        ): Int {
            val ctr = txCounter
            if (ctr == Long.MAX_VALUE) error("Session nonce counter exhausted")
            txCounter = ctr + 1L
            putBe64(txAadScratch, 0, ctr)
            txNonceScratch[0] = 0
            txNonceScratch[1] = 0
            txNonceScratch[2] = 0
            txNonceScratch[3] = 0
            System.arraycopy(txAadScratch, 0, txNonceScratch, 4, 8)
            plainWithOp[0] = (innerOp and 0xFF).toByte()
            val sealedLen = com.nic.lgpower.core.crypto.ChaCha20Poly1305.sealInto(
                key = txKey,
                nonce = txNonceScratch,
                aad = txAadScratch,
                plaintext = plainWithOp,
                plainOff = 0,
                plainLen = 1 + payloadLen,
                dst = dstFrameBuf,
                dstOff = 3,
                cachedKeySpec = txKeySpec,
            )
            val frameLen = 1 + sealedLen
            require(frameLen <= WifiPcProto.MAX_AUTH_FRAME_LEN) { "Frame too large: $frameLen" }
            dstFrameBuf[0] = ((frameLen ushr 8) and 0xFF).toByte()
            dstFrameBuf[1] = (frameLen and 0xFF).toByte()
            dstFrameBuf[2] = (WifiPcProto.OP_ENC_FRAME and 0xFF).toByte()
            return 3 + sealedLen
        }

        /** Encrypts `[innerOp][innerPayload]` with the monotonic TX counter. Caller must hold write lock. */
        fun encryptFrame(innerOp: Int, innerPayload: ByteArray): ByteArray {
            val ctr = txCounter
            if (ctr == Long.MAX_VALUE) error("Session nonce counter exhausted")
            txCounter = ctr + 1L
            val nonce = ByteArray(12)
            val aad = ByteArray(8)
            putBe64(aad, 0, ctr)
            System.arraycopy(aad, 0, nonce, 4, 8)
            val plain = ByteArray(1 + innerPayload.size)
            plain[0] = (innerOp and 0xFF).toByte()
            if (innerPayload.isNotEmpty()) {
                System.arraycopy(innerPayload, 0, plain, 1, innerPayload.size)
            }
            return try {
                chacha20Poly1305Seal(txKey, nonce, aad, plain)
            } finally {
                plain.fill(0)
            }
        }

        /** Decrypts and authenticates an `OP_ENC_FRAME` payload. Caller runs on single reader thread. */
        fun decryptFrame(sealedPayload: ByteArray): WifiPcProto.Frame? {
            val ctr = rxCounter
            if (ctr == Long.MAX_VALUE) return null
            val nonce = ByteArray(12)
            val aad = ByteArray(8)
            putBe64(aad, 0, ctr)
            System.arraycopy(aad, 0, nonce, 4, 8)
            val plain = chacha20Poly1305Open(rxKey, nonce, aad, sealedPayload) ?: return null
            try {
                if (plain.isEmpty()) return null
                rxCounter = ctr + 1L
                val op = plain[0].toInt() and 0xFF
                val body = if (plain.size > 1) plain.copyOfRange(1, plain.size) else WifiPcProto.EMPTY
                return WifiPcProto.Frame(op, body)
            } finally {
                plain.fill(0)
            }
        }
    }
}
