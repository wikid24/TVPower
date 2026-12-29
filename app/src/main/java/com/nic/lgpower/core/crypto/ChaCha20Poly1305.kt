package com.nic.lgpower.core.crypto

/**
 * Shared zero-dependency RFC 8439 ChaCha20-Poly1305 AEAD used by both Wi-Fi PC (`WifiPcCrypto`)
 * and Apple TV Companion Link (`AppleTvCrypto`).
 *
 * Works identically across Android API 26–36 and pure JVM tests with constant-time Poly1305
 * tag verification and zero external library footprint.
 */
object ChaCha20Poly1305 {

    const val TAG_LEN = 16

    fun constantTimeEquals(a: ByteArray, aOff: Int, b: ByteArray, bOff: Int, len: Int): Boolean {
        if (aOff < 0 || bOff < 0 || len < 0 || aOff + len > a.size || bOff + len > b.size) return false
        var diff = 0
        for (i in 0 until len) {
            diff = diff or ((a[aOff + i].toInt() and 0xFF) xor (b[bOff + i].toInt() and 0xFF))
        }
        return diff == 0
    }

    private fun le32Int(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun putLe32Int(out: ByteArray, off: Int, v: Int) {
        out[off] = (v and 0xFF).toByte()
        out[off + 1] = ((v ushr 8) and 0xFF).toByte()
        out[off + 2] = ((v ushr 16) and 0xFF).toByte()
        out[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun putLe64(out: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) {
            out[off + i] = ((v ushr (i * 8)) and 0xFFL).toByte()
        }
    }

    private fun quarterRound(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]
        s[d] = Integer.rotateLeft(s[d] xor s[a], 16)

        s[c] += s[d]
        s[b] = Integer.rotateLeft(s[b] xor s[c], 12)

        s[a] += s[b]
        s[d] = Integer.rotateLeft(s[d] xor s[a], 8)

        s[c] += s[d]
        s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
    }

    private fun chacha20Block(key: ByteArray, counter: Int, nonce: ByteArray, out: ByteArray) {
        val init = IntArray(16)
        init[0] = 0x61707865 // "expa"
        init[1] = 0x3320646e // "nd 3"
        init[2] = 0x79622d32 // "2-by"
        init[3] = 0x6b206574 // "te k"
        for (i in 0 until 8) {
            init[4 + i] = le32Int(key, i * 4)
        }
        init[12] = counter
        init[13] = le32Int(nonce, 0)
        init[14] = le32Int(nonce, 4)
        init[15] = le32Int(nonce, 8)

        val w = init.copyOf()
        repeat(10) {
            quarterRound(w, 0, 4, 8, 12)
            quarterRound(w, 1, 5, 9, 13)
            quarterRound(w, 2, 6, 10, 14)
            quarterRound(w, 3, 7, 11, 15)
            quarterRound(w, 0, 5, 10, 15)
            quarterRound(w, 1, 6, 11, 12)
            quarterRound(w, 2, 7, 8, 13)
            quarterRound(w, 3, 4, 9, 14)
        }
        for (i in 0 until 16) {
            putLe32Int(out, i * 4, w[i] + init[i])
        }
    }

    private fun chacha20Xor(
        key: ByteArray,
        initialCounter: Int,
        nonce: ByteArray,
        data: ByteArray,
        offset: Int,
        len: Int,
    ) {
        val stream = ByteArray(64)
        var counter = initialCounter
        var pos = 0
        while (pos < len) {
            chacha20Block(key, counter, nonce, stream)
            val take = minOf(64, len - pos)
            for (i in 0 until take) {
                data[offset + pos + i] = (data[offset + pos + i].toInt() xor stream[i].toInt()).toByte()
            }
            pos += take
            counter++
        }
    }

    private class Poly1305(key: ByteArray) {
        private val r0: Long
        private val r1: Long
        private val r2: Long
        private val r3: Long
        private val r4: Long
        private val s0: Long
        private val s1: Long
        private val s2: Long
        private val s3: Long
        private var h0 = 0L
        private var h1 = 0L
        private var h2 = 0L
        private var h3 = 0L
        private var h4 = 0L

        init {
            val t0 = le32Int(key, 0).toLong() and 0xFFFF_FFFFL
            val t1 = le32Int(key, 4).toLong() and 0xFFFF_FFFFL
            val t2 = le32Int(key, 8).toLong() and 0xFFFF_FFFFL
            val t3 = le32Int(key, 12).toLong() and 0xFFFF_FFFFL

            r0 = t0 and 0x03ff_ffffL
            r1 = ((t0 ushr 26) or (t1 shl 6)) and 0x03ff_ff03L
            r2 = ((t1 ushr 20) or (t2 shl 12)) and 0x03ff_c0ffL
            r3 = ((t2 ushr 14) or (t3 shl 18)) and 0x03f0_3fffL
            r4 = (t3 ushr 8) and 0x000f_ffffL

            s0 = le32Int(key, 16).toLong() and 0xFFFF_FFFFL
            s1 = le32Int(key, 20).toLong() and 0xFFFF_FFFFL
            s2 = le32Int(key, 24).toLong() and 0xFFFF_FFFFL
            s3 = le32Int(key, 28).toLong() and 0xFFFF_FFFFL
        }

        fun block(msg: ByteArray, off: Int, len: Int) {
            val buf = ByteArray(17)
            System.arraycopy(msg, off, buf, 0, len)
            buf[len] = 1

            val t0 = le32Int(buf, 0).toLong() and 0xFFFF_FFFFL
            val t1 = le32Int(buf, 4).toLong() and 0xFFFF_FFFFL
            val t2 = le32Int(buf, 8).toLong() and 0xFFFF_FFFFL
            val t3 = le32Int(buf, 12).toLong() and 0xFFFF_FFFFL
            val hibit = (buf[16].toLong() and 0xFFL) shl 24

            val nh0In = h0 + (t0 and 0x03ff_ffffL)
            val nh1In = h1 + (((t0 ushr 26) or (t1 shl 6)) and 0x03ff_ffffL)
            val nh2In = h2 + (((t1 ushr 20) or (t2 shl 12)) and 0x03ff_ffffL)
            val nh3In = h3 + (((t2 ushr 14) or (t3 shl 18)) and 0x03ff_ffffL)
            val nh4In = h4 + (t3 ushr 8) + hibit

            val m1 = r1 * 5L
            val m2 = r2 * 5L
            val m3 = r3 * 5L
            val m4 = r4 * 5L

            val d0 = nh0In * r0 + nh1In * m4 + nh2In * m3 + nh3In * m2 + nh4In * m1
            var d1 = nh0In * r1 + nh1In * r0 + nh2In * m4 + nh3In * m3 + nh4In * m2
            var d2 = nh0In * r2 + nh1In * r1 + nh2In * r0 + nh3In * m4 + nh4In * m3
            var d3 = nh0In * r3 + nh1In * r2 + nh2In * r1 + nh3In * r0 + nh4In * m4
            var d4 = nh0In * r4 + nh1In * r3 + nh2In * r2 + nh3In * r1 + nh4In * r0

            var c = d0 ushr 26
            var o0 = d0 and 0x03ff_ffffL
            d1 += c
            c = d1 ushr 26
            var o1 = d1 and 0x03ff_ffffL
            d2 += c
            c = d2 ushr 26
            val o2 = d2 and 0x03ff_ffffL
            d3 += c
            c = d3 ushr 26
            val o3 = d3 and 0x03ff_ffffL
            d4 += c
            c = d4 ushr 26
            val o4 = d4 and 0x03ff_ffffL
            o0 += c * 5L
            c = o0 ushr 26
            o0 = o0 and 0x03ff_ffffL
            o1 += c

            h0 = o0
            h1 = o1
            h2 = o2
            h3 = o3
            h4 = o4
        }

        fun updatePadded(data: ByteArray, off: Int = 0, len: Int = data.size) {
            var pos = 0
            while (pos < len) {
                val take = minOf(16, len - pos)
                if (take == 16) {
                    block(data, off + pos, 16)
                } else {
                    val padded = ByteArray(16)
                    System.arraycopy(data, off + pos, padded, 0, take)
                    block(padded, 0, 16)
                }
                pos += take
            }
        }

        fun finish(): ByteArray {
            var a0 = h0
            var a1 = h1
            var a2 = h2
            var a3 = h3
            var a4 = h4

            var c = a1 ushr 26
            a1 = a1 and 0x03ff_ffffL
            a2 += c
            c = a2 ushr 26
            a2 = a2 and 0x03ff_ffffL
            a3 += c
            c = a3 ushr 26
            a3 = a3 and 0x03ff_ffffL
            a4 += c
            c = a4 ushr 26
            a4 = a4 and 0x03ff_ffffL
            a0 += c * 5L
            c = a0 ushr 26
            a0 = a0 and 0x03ff_ffffL
            a1 += c

            var g0 = a0 + 5L
            c = g0 ushr 26
            g0 = g0 and 0x03ff_ffffL
            var g1 = a1 + c
            c = g1 ushr 26
            g1 = g1 and 0x03ff_ffffL
            var g2 = a2 + c
            c = g2 ushr 26
            g2 = g2 and 0x03ff_ffffL
            var g3 = a3 + c
            c = g3 ushr 26
            g3 = g3 and 0x03ff_ffffL
            val g4 = a4 + c - (1L shl 26)

            val mask = (g4 ushr 63) - 1L
            val maskInv = mask.inv()
            a0 = (a0 and maskInv) or (g0 and mask)
            a1 = (a1 and maskInv) or (g1 and mask)
            a2 = (a2 and maskInv) or (g2 and mask)
            a3 = (a3 and maskInv) or (g3 and mask)
            a4 = (a4 and maskInv) or (g4 and mask)

            val f0 = (a0 or (a1 shl 26)) and 0xFFFF_FFFFL
            val f1 = ((a1 ushr 6) or (a2 shl 20)) and 0xFFFF_FFFFL
            val f2 = ((a2 ushr 12) or (a3 shl 14)) and 0xFFFF_FFFFL
            val f3 = ((a3 ushr 18) or (a4 shl 8)) and 0xFFFF_FFFFL

            var acc = f0 + s0
            val o0 = acc.toInt()
            acc = f1 + s1 + (acc ushr 32)
            val o1 = acc.toInt()
            acc = f2 + s2 + (acc ushr 32)
            val o2 = acc.toInt()
            acc = f3 + s3 + (acc ushr 32)
            val o3 = acc.toInt()

            val out = ByteArray(16)
            putLe32Int(out, 0, o0)
            putLe32Int(out, 4, o1)
            putLe32Int(out, 8, o2)
            putLe32Int(out, 12, o3)
            return out
        }
    }

    private fun poly1305AeadTag(otk: ByteArray, aad: ByteArray, ct: ByteArray, ctOff: Int, ctLen: Int): ByteArray {
        val poly = Poly1305(otk)
        poly.updatePadded(aad, 0, aad.size)
        poly.updatePadded(ct, ctOff, ctLen)
        val lens = ByteArray(16)
        putLe64(lens, 0, aad.size.toLong())
        putLe64(lens, 8, ctLen.toLong())
        poly.block(lens, 0, 16)
        return poly.finish()
    }

    /**
     * Native JCE/Conscrypt ChaCha20-Poly1305 accelerator (BoringSSL/NEON on Android API 28+ and
     * JDK 11+), probed once at startup; falls back transparently to pure-Kotlin on API 26–27.
     */
    private val nativeCipherSupported: Boolean by lazy {
        runCatching {
            val c = javax.crypto.Cipher.getInstance("ChaCha20-Poly1305")
            val k = javax.crypto.spec.SecretKeySpec(ByteArray(32), "ChaCha20")
            val iv = javax.crypto.spec.IvParameterSpec(ByteArray(12))
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, k, iv)
            c.doFinal(ByteArray(0)).size == TAG_LEN
        }.getOrDefault(false)
    }

    private val threadLocalEncryptCipher: ThreadLocal<javax.crypto.Cipher> =
        ThreadLocal.withInitial { javax.crypto.Cipher.getInstance("ChaCha20-Poly1305") }
    private val threadLocalDecryptCipher: ThreadLocal<javax.crypto.Cipher> =
        ThreadLocal.withInitial { javax.crypto.Cipher.getInstance("ChaCha20-Poly1305") }

    private fun initNativeCipher(
        slot: ThreadLocal<javax.crypto.Cipher>,
        mode: Int,
        keySpec: javax.crypto.spec.SecretKeySpec,
        nonce: ByteArray,
    ): javax.crypto.Cipher {
        val ivSpec = javax.crypto.spec.IvParameterSpec(nonce)
        val cached = slot.get()!!
        return try {
            cached.init(mode, keySpec, ivSpec)
            cached
        } catch (_: java.security.GeneralSecurityException) {
            // SunJCE throws InvalidKeyException and Conscrypt throws InvalidAlgorithmParameterException
            // when re-initializing the same Cipher instance with an identical (key, nonce).
            javax.crypto.Cipher.getInstance("ChaCha20-Poly1305").also { fresh ->
                fresh.init(mode, keySpec, ivSpec)
                slot.set(fresh)
            }
        }
    }

    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        require(key.size == 32) { "ChaCha20-Poly1305 key must be 32 bytes" }
        require(nonce.size == 12) { "ChaCha20-Poly1305 nonce must be 12 bytes" }
        if (nativeCipherSupported) {
            val cipher = initNativeCipher(
                threadLocalEncryptCipher,
                javax.crypto.Cipher.ENCRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(key, "ChaCha20"),
                nonce,
            )
            if (aad.isNotEmpty()) cipher.updateAAD(aad)
            return cipher.doFinal(plaintext)
        }
        return sealPureKotlin(key, nonce, aad, plaintext)
    }

    /**
     * Zero-allocation streaming AEAD seal directly into `dst[dstOff..dstOff + plainLen + TAG_LEN]`.
     * Eliminates per-chunk Large Object Space byte-array churn during bulk file transfers.
     */
    fun sealInto(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray,
        plainOff: Int,
        plainLen: Int,
        dst: ByteArray,
        dstOff: Int,
        cachedKeySpec: javax.crypto.spec.SecretKeySpec? = null,
    ): Int {
        require(key.size == 32) { "ChaCha20-Poly1305 key must be 32 bytes" }
        require(nonce.size == 12) { "ChaCha20-Poly1305 nonce must be 12 bytes" }
        require(dst.size - dstOff >= plainLen + TAG_LEN) { "Destination buffer too small" }
        if (nativeCipherSupported) {
            val cipher = initNativeCipher(
                threadLocalEncryptCipher,
                javax.crypto.Cipher.ENCRYPT_MODE,
                cachedKeySpec ?: javax.crypto.spec.SecretKeySpec(key, "ChaCha20"),
                nonce,
            )
            if (aad.isNotEmpty()) cipher.updateAAD(aad)
            return cipher.doFinal(plaintext, plainOff, plainLen, dst, dstOff)
        }
        return sealPureKotlinInto(key, nonce, aad, plaintext, plainOff, plainLen, dst, dstOff)
    }

    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? {
        require(key.size == 32) { "ChaCha20-Poly1305 key must be 32 bytes" }
        require(nonce.size == 12) { "ChaCha20-Poly1305 nonce must be 12 bytes" }
        if (sealed.size < TAG_LEN) return null
        if (nativeCipherSupported) {
            return try {
                val cipher = initNativeCipher(
                    threadLocalDecryptCipher,
                    javax.crypto.Cipher.DECRYPT_MODE,
                    javax.crypto.spec.SecretKeySpec(key, "ChaCha20"),
                    nonce,
                )
                if (aad.isNotEmpty()) cipher.updateAAD(aad)
                cipher.doFinal(sealed)
            } catch (_: javax.crypto.AEADBadTagException) {
                null
            } catch (_: javax.crypto.BadPaddingException) {
                null
            } catch (_: Exception) {
                null
            }
        }
        return openPureKotlin(key, nonce, aad, sealed)
    }

    internal fun sealPureKotlin(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val out = ByteArray(plaintext.size + TAG_LEN)
        sealPureKotlinInto(key, nonce, aad, plaintext, 0, plaintext.size, out, 0)
        return out
    }

    private fun sealPureKotlinInto(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray,
        plainOff: Int,
        plainLen: Int,
        dst: ByteArray,
        dstOff: Int,
    ): Int {
        val block0 = ByteArray(64)
        var otk: ByteArray? = null
        try {
            chacha20Block(key, 0, nonce, block0)
            otk = block0.copyOfRange(0, 32)

            System.arraycopy(plaintext, plainOff, dst, dstOff, plainLen)
            chacha20Xor(key, 1, nonce, dst, dstOff, plainLen)
            val tag = poly1305AeadTag(otk, aad, dst, dstOff, plainLen)
            System.arraycopy(tag, 0, dst, dstOff + plainLen, TAG_LEN)
            return plainLen + TAG_LEN
        } finally {
            block0.fill(0)
            otk?.fill(0)
        }
    }

    internal fun openPureKotlin(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? {
        if (sealed.size < TAG_LEN) return null
        val ctLen = sealed.size - TAG_LEN
        val block0 = ByteArray(64)
        var otk: ByteArray? = null
        try {
            chacha20Block(key, 0, nonce, block0)
            otk = block0.copyOfRange(0, 32)
            val expectedTag = poly1305AeadTag(otk, aad, sealed, 0, ctLen)
            if (!constantTimeEquals(expectedTag, 0, sealed, ctLen, TAG_LEN)) {
                return null
            }
            val plain = sealed.copyOfRange(0, ctLen)
            chacha20Xor(key, 1, nonce, plain, 0, ctLen)
            return plain
        } finally {
            block0.fill(0)
            otk?.fill(0)
        }
    }
}
