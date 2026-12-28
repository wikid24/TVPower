package com.nic.lgpower.devices.appletv

import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.crypto.ChaCha20Poly1305
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.UUID

/**
 * Pure JVM golden-vector tests for Apple TV Companion Link codecs & cryptography:
 * TLV8, OPACK (`pyatv/tests/support/test_opack.py`), BinaryPlist/RTI (`plistlib` golden vectors),
 * SRP-6a (`srptools` golden vector), ChaCha20-Poly1305/Ed25519/X25519, and Bonjour TXT filtering.
 */
class AppleTvCodecsTest {

    // ── TLV8 ─────────────────────────────────────────────────────────────

    @Test
    fun `tlv8 round-trips small and fragmented values over 255 bytes`() {
        val bigPayload = ByteArray(600) { (it and 0xFF).toByte() }
        val encoded = Tlv8.write(
            linkedMapOf(
                TlvTag.METHOD to byteArrayOf(0x00),
                TlvTag.SEQ_NO to byteArrayOf(0x01),
                TlvTag.PUBLIC_KEY to bigPayload,
            ),
        )
        // 600 bytes fragments into 255 + 255 + 90 (3 TLV items)
        assertEquals(3 + 3 + (2 + 255) + (2 + 255) + (2 + 90), encoded.size)
        val decoded = Tlv8.read(encoded)
        assertArrayEquals(byteArrayOf(0x00), decoded[TlvTag.METHOD])
        assertArrayEquals(byteArrayOf(0x01), decoded[TlvTag.SEQ_NO])
        assertArrayEquals(bigPayload, decoded[TlvTag.PUBLIC_KEY])
    }

    @Test(expected = IllegalArgumentException::class)
    fun `tlv8 rejects truncated length`() {
        Tlv8.read(byteArrayOf(0x01, 0x05, 0xAA.toByte(), 0xBB.toByte()))
    }

    // ── OPACK (pyatv golden vectors) ─────────────────────────────────────

    @Test
    fun `opack matches pyatv golden vectors for primitives, strings, bytes, containers & pointers`() {
        assertEquals("01", Opack.pack(true).toHex())
        assertEquals("02", Opack.pack(false).toHex())
        assertEquals("04", Opack.pack(null).toHex())
        assertEquals(
            "0512345678123456781234567812345678",
            Opack.pack(UUID.fromString("12345678-1234-5678-1234-567812345678")).toHex(),
        )
        assertEquals("08", Opack.pack(0).toHex())
        assertEquals("17", Opack.pack(0xF).toHex())
        assertEquals("2f", Opack.pack(0x27).toHex())
        assertEquals("3028", Opack.pack(0x28).toHex())
        assertEquals("31ff01", Opack.pack(0x1FF).toHex())
        assertEquals("32ffffff01", Opack.pack(0x1FFFFFF).toHex())
        assertEquals("33ffffffffffffff01", Opack.pack(0x1FFFFFFFFFFFFFFL).toHex())
        assertEquals("350000803f", Opack.pack(1.0f).toHex())
        assertEquals("36000000000000f03f", Opack.pack(1.0).toHex())
        assertEquals("43616263", Opack.pack("abc").toHex())
        assertEquals("73123456", Opack.pack("123456".hexToBytes()).toHex())
        assertEquals("d309447465737402", Opack.pack(listOf(1, "test", false)).toHex())
        assertEquals("e24161140204", Opack.pack(linkedMapOf<Any?, Any?>("a" to 12, false to null)).toHex())
        // Endless array (15 items) with pointer reuse
        assertEquals(
            "df4161" + "a0".repeat(14) + "03",
            Opack.pack(List(15) { "a" }).toHex(),
        )
        // Pointer dedup inside nested map
        assertEquals(
            "e3416141624163e14164a0a301",
            Opack.pack(
                linkedMapOf<Any?, Any?>(
                    "a" to "b",
                    "c" to linkedMapOf("d" to "a"),
                    "d" to true,
                ),
            ).toHex(),
        )
    }

    @Test
    fun `opack unpacks all types and handles endless dicts and back-references`() {
        val original = linkedMapOf<Any?, Any?>(
            "_i" to "_hidC",
            "_t" to 2L,
            "_x" to 4242L,
            "_c" to linkedMapOf<Any?, Any?>(
                "_hBtS" to 1L,
                "_hidC" to 6L,
                "repeat1" to "repeated-key",
                "repeat2" to "repeated-key",
                "bytes" to ByteArray(40) { it.toByte() },
                "longStr" to "x".repeat(300),
            ),
        )
        val packed = Opack.pack(original)
        val (unpacked, trailing) = Opack.unpack(packed)
        assertEquals(0, trailing.size)
        @Suppress("UNCHECKED_CAST")
        val map = unpacked as Map<Any?, Any?>
        assertEquals("_hidC", map["_i"])
        assertEquals(2L, map["_t"])
        assertEquals(4242L, map["_x"])
        @Suppress("UNCHECKED_CAST")
        val inner = map["_c"] as Map<Any?, Any?>
        assertEquals("repeated-key", inner["repeat1"])
        assertEquals("repeated-key", inner["repeat2"])
        assertEquals("x".repeat(300), inner["longStr"])
        assertArrayEquals(ByteArray(40) { it.toByte() }, inner["bytes"] as ByteArray)
    }

    @Test(expected = OpackException::class)
    fun `opack rejects negative integers`() {
        Opack.pack(-1L)
    }

    @Test(expected = OpackException::class)
    fun `opack rejects truncated input cleanly`() {
        Opack.unpack("61204142".hexToBytes())
    }

    // ── BinaryPlist & RTI (pyatv plistlib golden vectors) ────────────────

    @Test
    fun `rti payloads match pyatv plistlib golden vectors byte-for-byte`() {
        val uuid = ByteArray(16) { it.toByte() }
        assertEquals(CLEAR_VECTOR, RtiPayloads.clearTextPayload(uuid).toHex())
        assertEquals(INPUT_HELLO_VECTOR, RtiPayloads.inputTextPayload(uuid, "hello").toHex())
        assertEquals(INPUT_CJK_VECTOR, RtiPayloads.inputTextPayload(uuid, "日本語🙂").toHex())
    }

    @Test
    fun `keyed archiver extracts sessionUUID and documentState through UID refs`() {
        val expectedUuid = ByteArray(16) { it.toByte() }
        val props = KeyedArchiver.readArchiveProperties(
            TISTART_VECTOR.hexToBytes(),
            listOf("sessionUUID"),
            listOf("documentState", "docSt", "contextBeforeInput"),
            listOf("missing", "path"),
        )
        assertArrayEquals(expectedUuid, props[0] as ByteArray)
        assertEquals("current text", props[1])
        assertNull(props[2])
    }

    // ── SRP-6a & Crypto Primitives ───────────────────────────────────────

    @Test
    fun `srp6a client matches pyatv srptools golden vector`() {
        val salt = "10dade5f7cbc4b7c95a5ce2b3f9bcbf9".hexToBytes()
        val aPrivate = "60975527035cf2ad1989806f0407210bc81edc04e2762a56afd529ddda2d4393".hexToBytes()
        val client = HapSrpClient("Pair-Setup", "1234", aPrivate)
        assertEquals(EXPECTED_SRP_A, client.publicKey.toHex())

        client.processServerParams(SRP_SERVER_B.hexToBytes(), salt)
        assertEquals(
            "a79f22ee61cb71c92a406af29cc5255c13105c497f5caad22aa435f50de74eca" +
                "5986474f8ece4493b0ced7ccc6c3efb0ec28666ed05c0bdf665489c46c2237ca",
            client.sessionKey.toHex(),
        )
        assertEquals(
            "c904847b9904252289fceb8652e71efb04cf0ed606736ac5610fdfe3e5edd3ca" +
                "b8bd6c39cc28db98bfe3c1fa0a52bb7d9f765aa0cd4c62f17394dd250736d716",
            client.clientProof.toHex(),
        )
        assertTrue(
            client.verifyServerProof(
                ("92ef5ea8357dbef4f553e178230b22b725a54e8383ca0987ca2179af18e05f9b" +
                    "08918e3a6ef60244afe36068899d9012c767e408e8133aa878fef58299f9baeb").hexToBytes(),
            ),
        )
        assertFalse(client.verifyServerProof(ByteArray(64)))
    }

    @Test
    fun `chacha20-poly1305, ed25519, and x25519 primitives work and reject tampering`() {
        val key = AppleTvCrypto.randomBytes(32)
        val nonce = AppleTvCrypto.counterNonce(7L)
        val aad = byteArrayOf(0x08, 0x00, 0x00, 0x20)
        val plain = "hello companion link".toByteArray()
        val sealed = AppleTvCrypto.chaChaEncrypt(key, nonce, plain, aad)
        assertArrayEquals(plain, AppleTvCrypto.chaChaDecrypt(key, nonce, sealed, aad))

        val tampered = sealed.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
        val failed = runCatching { AppleTvCrypto.chaChaDecrypt(key, nonce, tampered, aad) }.isFailure
        assertTrue(failed)

        val seed = AppleTvCrypto.randomBytes(32)
        val pub = AppleTvCrypto.ed25519PublicKey(seed)
        val sig = AppleTvCrypto.ed25519Sign(seed, plain)
        assertTrue(AppleTvCrypto.ed25519Verify(pub, plain, sig))
        assertFalse(AppleTvCrypto.ed25519Verify(pub, plain + 0x01, sig))

        val alicePriv = AppleTvCrypto.randomBytes(32)
        val bobPriv = AppleTvCrypto.randomBytes(32)
        val aliceShared = AppleTvCrypto.x25519SharedSecret(alicePriv, AppleTvCrypto.x25519PublicKey(bobPriv))
        val bobShared = AppleTvCrypto.x25519SharedSecret(bobPriv, AppleTvCrypto.x25519PublicKey(alicePriv))
        assertArrayEquals(aliceShared, bobShared)
    }

    // ── Bonjour Apple TV TXT filtering & Credentials parsing ─────────────

    @Test
    fun `discovery txt filter keeps Apple TVs and excludes Macs and HomePods`() {
        assertTrue(AppleTvDiscovery.isAppleTvTxt("AppleTV14,1", "0x36782"))
        assertTrue(AppleTvDiscovery.isAppleTvTxt("AppleTV6,2", null))
        assertFalse(AppleTvDiscovery.isAppleTvTxt("Mac15,3", "0x36782"))
        assertFalse(AppleTvDiscovery.isAppleTvTxt("AudioAccessory6,1", "0x36782"))
        // Missing rpMd falls back to rpFl bit 0x4000
        assertTrue(AppleTvDiscovery.isAppleTvTxt(null, "0x4000"))
        assertTrue(AppleTvDiscovery.isAppleTvTxt("", "0x36782"))
        assertFalse(AppleTvDiscovery.isAppleTvTxt(null, "0x0082"))
        assertFalse(AppleTvDiscovery.isAppleTvTxt(null, null))
    }

    @Test
    fun `credentials serialize and parse cleanly in pyatv 4-part hex format`() {
        val creds = HapCredentials(
            ltpk = ByteArray(32) { (it + 1).toByte() },
            ltsk = ByteArray(32) { (it + 33).toByte() },
            atvId = "AA:BB:CC:DD:EE:FF".toByteArray(),
            clientId = "11111111-2222-3333-4444-555555555555".toByteArray(),
        )
        val parsed = HapCredentials.parse(creds.serialize())
        assertEquals(creds, parsed)
        assertNull(HapCredentials.parse("invalid"))
        assertNull(HapCredentials.parse(""))
    }

    // ── Regression tests from deep-dive audit ────────────────────────────

    @Test
    fun `opack nested containers and empty atoms keep objectList pointer indices aligned`() {
        val payload = linkedMapOf<Any?, Any?>(
            "nested" to linkedMapOf<Any?, Any?>(
                "list" to listOf("alpha", "", ByteArray(0), "beta"),
                "emptyStr" to "",
                "emptyBytes" to ByteArray(0),
            ),
            "after1" to "alpha",
            "after2" to "beta",
            "after3" to "nested",
            "after4" to "list",
        )
        val packed = Opack.pack(payload)
        val (unpacked, trailing) = Opack.unpack(packed)
        assertEquals(0, trailing.size)
        @Suppress("UNCHECKED_CAST")
        val map = unpacked as Map<Any?, Any?>
        assertEquals("alpha", map["after1"])
        assertEquals("beta", map["after2"])
        assertEquals("nested", map["after3"])
        assertEquals("list", map["after4"])
        @Suppress("UNCHECKED_CAST")
        val nested = map["nested"] as Map<Any?, Any?>
        assertEquals("", nested["emptyStr"])
        assertArrayEquals(ByteArray(0), nested["emptyBytes"] as ByteArray)
        @Suppress("UNCHECKED_CAST")
        val list = nested["list"] as List<Any?>
        assertEquals("alpha", list[0])
        assertEquals("", list[1])
        assertArrayEquals(ByteArray(0), list[2] as ByteArray)
        assertEquals("beta", list[3])
    }

    @Test
    fun `opack encodes unsigned 64-bit OpackUInt64 with bit 63 set and rejects signed negative longs`() {
        val highBit = -0x7FFF_FFFF_FFFF_FFFFL // 0x8000_0000_0000_0001u
        val packed = Opack.pack(OpackUInt64(highBit))
        assertEquals("330100000000000080", packed.toHex())
        val (unpacked, trailing) = Opack.unpack(packed)
        assertEquals(0, trailing.size)
        assertEquals(highBit, unpacked)

        val maxU64 = Opack.pack(OpackUInt64(-1L))
        assertEquals("33ffffffffffffffff", maxU64.toHex())
        assertEquals(-1L, Opack.unpack(maxU64).first)

        val negativeFailed = runCatching { Opack.pack(-1L) }.isFailure
        assertTrue(negativeFailed)
    }

    @Test
    fun `binary plist rejects crafted tableOffset overflow and excessive nesting depth`() {
        // 1. Trailer with tableOffset near Long.MAX_VALUE to test signed overflow check
        val craftedOverflow = ByteArray(40)
        "bplist00".toByteArray().copyInto(craftedOverflow, 0)
        val trailer = 8
        craftedOverflow[trailer + 6] = 1 // offsetSize = 1
        craftedOverflow[trailer + 7] = 1 // refSize = 1
        craftedOverflow[trailer + 15] = 2 // numObjects = 2
        // tableOffset = Long.MAX_VALUE (0x7fff_ffff_ffff_ffff)
        craftedOverflow[trailer + 24] = 0x7F
        for (i in 25..31) craftedOverflow[trailer + i] = 0xFF.toByte()
        assertTrue(runCatching { BinaryPlist.decode(craftedOverflow) }.exceptionOrNull() is PlistException)

        // 2. Deeply nested non-cyclic arrays (70 levels > 64 max depth)
        val depth = 70
        val body = java.io.ByteArrayOutputStream()
        body.write("bplist00".toByteArray())
        val offsets = IntArray(depth)
        for (i in 0 until depth) {
            offsets[i] = body.size()
            if (i < depth - 1) {
                body.write(0xA1) // 1-element array
                body.write(i + 1) // ref to child
            } else {
                body.write(0x00) // null leaf
            }
        }
        val tableOffset = body.size()
        for (off in offsets) body.write(off)
        val tr = ByteArray(32)
        tr[6] = 1 // offsetSize = 1
        tr[7] = 1 // refSize = 1
        tr[15] = depth.toByte()
        tr[31] = tableOffset.toByte()
        body.write(tr)
        val err = runCatching { BinaryPlist.decode(body.toByteArray()) }.exceptionOrNull()
        assertTrue("Expected PlistException for deep nesting, got $err", err is PlistException)
    }

    @Test
    fun `x25519 rejects low-order all-zero peer key and constantTimeEquals rejects negative bounds`() {
        val priv = AppleTvCrypto.randomBytes(32)
        val lowOrderErr = runCatching {
            AppleTvCrypto.x25519SharedSecret(priv, ByteArray(32))
        }.exceptionOrNull()
        assertTrue("Expected PairingException for all-zero X25519 peer key, got $lowOrderErr", lowOrderErr is PairingException)

        val a = byteArrayOf(1, 2, 3, 4)
        assertFalse(ChaCha20Poly1305.constantTimeEquals(a, -1, a, 0, 2))
        assertFalse(ChaCha20Poly1305.constantTimeEquals(a, 0, a, -1, 2))
        assertFalse(ChaCha20Poly1305.constantTimeEquals(a, 0, a, 0, -1))
        assertTrue(ChaCha20Poly1305.constantTimeEquals(a, 0, a, 0, 4))
    }

    @Test
    fun `discovery handles 32-bit flags, IPv4 preference over IPv6, and bracketed IPv6 hostPort`() {
        assertEquals(0x80004000L, AppleTvDiscovery.parseHexFlags("0x80004000"))
        assertTrue(AppleTvDiscovery.isAppleTvTxt(null, "0x80004000"))

        val v6 = InetAddress.getByName("fe80::1")
        val v4 = InetAddress.getByName("192.168.1.42")
        assertEquals("192.168.1.42", AppleTvDiscovery.pickBestLanIp(listOf(v6, v4)))
        assertEquals("fe80:0:0:0:0:0:0:1", AppleTvDiscovery.pickBestLanIp(listOf(v6)))

        val v6Dev = AppleTvDiscovery.FoundAppleTv(
            ip = "fe80::1",
            port = 49152,
            name = "ATV",
            serviceName = "ATV",
            model = "AppleTV14,1",
        )
        assertEquals("[fe80::1]:49152", v6Dev.hostPort)
        assertEquals(Pair("fe80::1", 49152), AppleTvCredentialsStore.parseHostPort(v6Dev.hostPort))
        assertEquals(Pair("192.168.1.42", 49152), AppleTvCredentialsStore.parseHostPort("192.168.1.42:49152"))

        val tv = TvStore.Tv(
            id = "atv1",
            name = "ATV",
            ip = "[fe80::1]:49152",
            mac = "",
            clientKey = "",
            type = TvStore.TYPE_APPLE_TV,
        )
        assertEquals("fe80::1", tv.hostAddress)
    }

    @Test
    fun `hap readPairingData rejects missing SEQ_NO when expectedState is required`() {
        val msg = mapOf<Any?, Any?>(PAIRING_DATA_KEY to Tlv8.write(linkedMapOf(TlvTag.PUBLIC_KEY to ByteArray(32))))
        val err = runCatching { readPairingData(msg, expectedState = 0x02) }.exceptionOrNull()
        assertTrue("Expected PairingException for missing SEQ_NO, got $err", err is PairingException)
    }

    companion object {
        private const val CLEAR_VECTOR =
            "62706c6973743030d4010203040506070a582476657273696f6e592461726368" +
                "697665725424746f7058246f626a6563747312000186a05f10105254494b6579" +
                "65644172636869766572d108095e746578744f7065726174696f6e738001a80b" +
                "0c15171d1e222555246e756c6cd40d0e0f10111213145624636c6173735f1011" +
                "74617267657453657373696f6e555549445e6b6579626f6172644f7574707574" +
                "5c74657874546f4173736572748007800580028004d10d168003d218191a1b5a" +
                "24636c6173736e616d655824636c61737365735f101054494b6579626f617264" +
                "4f7574707574a21a1c584e534f626a65637450d21f0d20215c4e532e75756964" +
                "62797465734f1010000102030405060708090a0b0c0d0e0f8006d21819232456" +
                "4e5355554944a2231cd2181926275f1011525449546578744f7065726174696f" +
                "6e73a2261c00080011001a0024002900320037004a004d005c005e0067006d00" +
                "76007d009100a000ad00af00b100b300b500b800ba00bf00ca00d300e600e900" +
                "f200f300f801050118011a011f01260129012e01420000000000000201000000" +
                "000000002800000000000000000000000000000145"

        private const val INPUT_HELLO_VECTOR =
            "62706c6973743030d4010203040506070a582476657273696f6e592461726368" +
                "697665725424746f7058246f626a6563747312000186a05f10105254494b6579" +
                "65644172636869766572d108095e746578744f7065726174696f6e738001a80b" +
                "0c1317181e222555246e756c6cd30d0e0f1011125e6b6579626f6172644f7574" +
                "7075745624636c6173735f101174617267657453657373696f6e555549448002" +
                "80078005d2140e15165d696e73657274696f6e54657874800380045568656c6c" +
                "6fd2191a1b1c5a24636c6173736e616d655824636c61737365735f101054494b" +
                "6579626f6172644f7574707574a21b1d584e534f626a656374d21f0e20215c4e" +
                "532e7575696462797465734f1010000102030405060708090a0b0c0d0e0f8006" +
                "d2191a2324564e5355554944a2231dd2191a26275f1011525449546578744f70" +
                "65726174696f6e73a2261d00080011001a0024002900320037004a004d005c00" +
                "5e0067006d00740083008a009e00a000a200a400a900b700b900bb00c100c600" +
                "d100da00ed00f000f900fe010b011e01200125012c012f013401480000000000" +
                "00020100000000000000280000000000000000000000000000014b"

        private const val INPUT_CJK_VECTOR =
            "62706c6973743030d4010203040506070a582476657273696f6e592461726368" +
                "697665725424746f7058246f626a6563747312000186a05f10105254494b6579" +
                "65644172636869766572d108095e746578744f7065726174696f6e738001a80b" +
                "0c1317181e222555246e756c6cd30d0e0f1011125e6b6579626f6172644f7574" +
                "7075745624636c6173735f101174617267657453657373696f6e555549448002" +
                "80078005d2140e15165d696e73657274696f6e546578748003800465" +
                "65e5672c8a9ed83dde42" +
                "d2191a1b1c5a24636c6173736e616d655824636c61737365735f101054494b65" +
                "79626f6172644f7574707574a21b1d584e534f626a656374d21f0e20215c4e53" +
                "2e7575696462797465734f1010000102030405060708090a0b0c0d0e0f8006d2" +
                "191a2324564e5355554944a2231dd2191a26275f1011525449546578744f7065" +
                "726174696f6e73a2261d00080011001a0024002900320037004a004d005c005e" +
                "0067006d00740083008a009e00a000a200a400a900b700b900bb00c600cb00d6" +
                "00df00f200f500fe0103011001230125012a013101340139014d000000000000" +
                "0201000000000000002800000000000000000000000000000150"

        internal const val TISTART_VECTOR =
            "62706c6973743030d4010203040506070c582476657273696f6e592461726368" +
                "697665725424746f7058246f626a6563747312000186a05f10105254494b6579" +
                "65644172636869766572d208090a0b5b73657373696f6e555549445d646f6375" +
                "6d656e74537461746580018002a50d0e0f121555246e756c6c4f101000010203" +
                "0405060708090a0b0c0d0e0fd1101155646f6353748003d113145f1012636f6e" +
                "746578744265666f7265496e70757480045c63757272656e7420746578740811" +
                "1a242932374a4f5b696b6d73798c8f95979aafb1000000000000010100000000" +
                "00000016000000000000000000000000000000be"

        private const val EXPECTED_SRP_A =
            "fab6f5d2615d1e323512e7991cc37443f487da604ca8c9230fcb04e541dce628" +
                "0b27ca4680b0374f179dc3bdc7553fe62459798c701ad864a91390a28c93b644" +
                "adbf9c00745b942b79f9012a21b9b78782319d83a1f8362866fbd6f46bfc0ddb" +
                "2e1ab6e4b45a9906b82e37f05d6f97f6a3eb6e182079759c4f6847837b62321a" +
                "c1b4fa68641fcb4bb98dd697a0c73641385f4bab25b793584cc39fc8d48d4bd8" +
                "67a9a3c10f8ea12170268e34fe3bbe6ff89998d60da2f3e4283cbec1393d52af" +
                "724a57230c604e9fbce583d7613e6bffd67596ad121a8707eec4694495703368" +
                "6a155f644d5c5863b48f61bdbf19a53eab6dad0a186b8c152e5f5d8cad4b0ef8" +
                "aa4ea5008834c3cd342e5e0f167ad04592cd8bd279639398ef9e114dfaaab919" +
                "e14e850989224ddd98576d79385d2210902e9f9b1f2d86cfa47ee244635465f7" +
                "1058421a0184be51dd10cc9d079e6f1604e7aa9b7cf7883c7d4ce12b06ebe160" +
                "81e23f27a231d18432d7d1bb55c28ae21ffcf005f57528d15a88881bb3bbb7fe"

        private const val SRP_SERVER_B =
            "5b2817a38ab2450d4bb67c7ec30963bb986f21b0f95bc7077ef80de50c5f0d81" +
                "e819d1defe5b5c1abcebe2a61bc1c0073822c0138d3005dbc6b306b2edf10fb6" +
                "3a749abe6cb3e2e955e28d1e83abbca1edc12538154b2e58c074928cf5e76b03" +
                "57af5e2c6e9b49ce8d6ee0899be685e5a1eb6debd60cea132e7728faf7ad01fd" +
                "f4e53ee17f5e9e823254016b66cac2c3d4a69e224532a4421e5d3762285d0764" +
                "ec6ac63c016bdc16cc173a01e69e1de90bd50c064a0a32e38808c47017a2155d" +
                "b4c512f8bf77927108906c18c0af8fe4339296d3b6c820674c7371052ab3991f" +
                "7c7e2be0e1fb45f725f5f56e3226fa352a78a9d66c1fd8c156555fd380a83e29" +
                "5d6701fc0cf3b9fc4c50376d17b5b2ec8773f974a3569f732bca3b6ea75ff788" +
                "768caa348557927ecc3e3946b696f0b8e024df716051ea2f214c9c377d9e87e3" +
                "e53c439910fb1cdf27ca03a411102ee33d3ecbf8c9bf36c7e56c64e5c1b199f4" +
                "57fafc03584b781f0ce3c13f32b1a825d8a991ac2c4050071948fb279eebb8bc"
    }
}
