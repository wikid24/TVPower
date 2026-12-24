package com.nic.lgpower.devices.pc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.StandardCharsets

class WifiPcCryptoTest {

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun rfc4231_hmacSha256_testVector() {
        val mac = WifiPcCrypto.hmacSha256(
            "Jefe".toByteArray(StandardCharsets.US_ASCII),
            "what do ya want for nothing?".toByteArray(StandardCharsets.US_ASCII),
        )
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            bytesToHex(mac),
        )
    }

    @Test
    fun rfc8439_chacha20Poly1305_officialTestVector() {
        val key = hexToBytes("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val nonce = hexToBytes("070000004041424344454647")
        val aad = hexToBytes("50515253c0c1c2c3c4c5c6c7")
        val plaintext =
            "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
                .toByteArray(StandardCharsets.US_ASCII)

        val expectedCt = hexToBytes(
            "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6" +
                "3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36" +
                "92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
                "3ff4def08e4b7a9de576d26586cec64b6116",
        )
        val expectedTag = hexToBytes("1ae10b594f09e26a7e902ecbd0600691")

        val sealed = WifiPcCrypto.chacha20Poly1305Seal(key, nonce, aad, plaintext)
        assertArrayEquals(expectedCt, sealed.copyOfRange(0, plaintext.size))
        assertArrayEquals(expectedTag, sealed.copyOfRange(plaintext.size, sealed.size))

        val opened = WifiPcCrypto.chacha20Poly1305Open(key, nonce, aad, sealed)
        assertNotNull(opened)
        assertArrayEquals(plaintext, opened)

        // Tampered ciphertext or AAD must fail AEAD authentication
        val tampered = sealed.copyOf().also { it[5] = (it[5].toInt() xor 0x01).toByte() }
        assertNull(WifiPcCrypto.chacha20Poly1305Open(key, nonce, aad, tampered))
        assertNull(WifiPcCrypto.chacha20Poly1305Open(key, nonce, "wrong".toByteArray(), sealed))
    }

    @Test
    fun sessionCipher_roundtrip_replayAndReflectionRejected() {
        val token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val cn = ByteArray(16) { 0x11 }
        val sn = ByteArray(16) { 0x22 }
        val client = WifiPcCrypto.SessionCipher.forClient(token, cn, sn)
        val server = WifiPcCrypto.SessionCipher.forServer(token, cn, sn)

        val secret = "hunter2-password!".toByteArray(StandardCharsets.UTF_8)
        val sealed1 = client.encryptFrame(WifiPcProto.OP_TEXT_UTF8, secret)
        val dec1 = server.decryptFrame(sealed1)
        assertNotNull(dec1)
        assertEquals(WifiPcProto.OP_TEXT_UTF8, dec1!!.op)
        assertArrayEquals(secret, dec1.payload)

        // Replay must fail (monotonic counter)
        assertNull(server.decryptFrame(sealed1))

        // Server -> Client direction uses independent key
        val authOkPayload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 0x7F)
        val sealedSrv = server.encryptFrame(WifiPcProto.OP_AUTH_OK, authOkPayload)
        val decSrv = client.decryptFrame(sealedSrv)
        assertNotNull(decSrv)
        assertEquals(WifiPcProto.OP_AUTH_OK, decSrv!!.op)
        assertArrayEquals(authOkPayload, decSrv.payload)

        // Reflection back to server must fail
        assertNull(server.decryptFrame(sealedSrv))

        // Authenticated UDP motion datagram tag matches across client & server
        val udpBuf = ByteArray(WifiPcProto.UDP_AUTH_PACKET_LEN)
        WifiPcProto.encodeUdpMotion(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), 42, 10, -5, 1, 0, udpBuf)
        client.appendUdpTag(udpBuf, WifiPcProto.UDP_PACKET_LEN)
        val serverBuf = udpBuf.copyOf()
        server.appendUdpTag(serverBuf, WifiPcProto.UDP_PACKET_LEN)
        assertArrayEquals(
            udpBuf.copyOfRange(WifiPcProto.UDP_PACKET_LEN, WifiPcProto.UDP_AUTH_PACKET_LEN),
            serverBuf.copyOfRange(WifiPcProto.UDP_PACKET_LEN, WifiPcProto.UDP_AUTH_PACKET_LEN),
        )

        // Zeroize wipes session keys so subsequent decryption fails
        val nextSealed = client.encryptFrame(WifiPcProto.OP_PING, WifiPcProto.EMPTY)
        server.zeroize()
        assertNull(server.decryptFrame(nextSealed))
    }

    @Test
    fun aead_emptyPlaintext_truncatedCiphertext_andPinId() {
        val key = ByteArray(32) { it.toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val sealedEmpty = WifiPcCrypto.chacha20Poly1305Seal(key, nonce, ByteArray(0), ByteArray(0))
        assertEquals(WifiPcCrypto.AEAD_TAG_LEN, sealedEmpty.size)
        val openedEmpty = WifiPcCrypto.chacha20Poly1305Open(key, nonce, ByteArray(0), sealedEmpty)
        assertNotNull(openedEmpty)
        assertEquals(0, openedEmpty!!.size)
        assertNull(WifiPcCrypto.chacha20Poly1305Open(key, nonce, ByteArray(0), ByteArray(8)))
        assertEquals(16, WifiPcCrypto.tokenPinId("abcdef0123456789").length)
    }
}
