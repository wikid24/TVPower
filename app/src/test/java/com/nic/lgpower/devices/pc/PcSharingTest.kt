package com.nic.lgpower.devices.pc

import com.nic.lgpower.core.DevicePrefKeys
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.charset.StandardCharsets

class PcSharingTest {

    @Before
    fun resetTransferState() {
        PcFileTransferManager.resetForTest()
    }

    @Test
    fun `encodeFileBegin and parseFileAck handle 64-bit file sizes above 4GB, clamping, and UTF-8 boundary truncation`() {
        val fiveGb = 5L * 1024L * 1024L * 1024L + 12345L
        val payload = WifiPcProto.encodeFileBegin(
            batchIndex = 2,
            batchTotal = 7,
            fileSize = fiveGb,
            filename = "vacances_été_2026.mp4",
        )
        assertTrue(payload.size > 14)
        // Verify big-endian batchIndex=2, batchTotal=7
        assertEquals(0, payload[0].toInt())
        assertEquals(2, payload[1].toInt())
        assertEquals(0, payload[2].toInt())
        assertEquals(7, payload[3].toInt())

        // Verify multi-byte UTF-8 filename > 512 bytes truncates on a valid UTF-8 codepoint boundary
        val longEmojiName = "🎬".repeat(140) + ".mp4" // 564 UTF-8 bytes
        val clampedPayload = WifiPcProto.encodeFileBegin(0, 70_000, -5L, longEmojiName)
        // batchIndex clamped to >= 1, batchTotal clamped to <= 65535
        val idx = ((clampedPayload[0].toInt() and 0xFF) shl 8) or (clampedPayload[1].toInt() and 0xFF)
        val tot = ((clampedPayload[2].toInt() and 0xFF) shl 8) or (clampedPayload[3].toInt() and 0xFF)
        val nameLen = ((clampedPayload[12].toInt() and 0xFF) shl 8) or (clampedPayload[13].toInt() and 0xFF)
        assertEquals(1, idx)
        assertEquals(65535, tot)
        assertTrue(nameLen <= 512)
        val decoded = String(clampedPayload, 14, nameLen, StandardCharsets.UTF_8)
        assertFalse("Truncated UTF-8 must never contain replacement char", decoded.contains('\uFFFD'))
        assertEquals(nameLen, decoded.toByteArray(StandardCharsets.UTF_8).size)

        // Verify parseFileAck roundtrip with 64-bit byte count
        val ackBytes = ByteArray(9 + "saved (1).mp4".length)
        ackBytes[0] = WifiPcProto.SHARING_OK.toByte()
        for (i in 0 until 8) {
            ackBytes[1 + i] = ((fiveGb ushr ((7 - i) * 8)) and 0xFF).toByte()
        }
        System.arraycopy("saved (1).mp4".toByteArray(StandardCharsets.UTF_8), 0, ackBytes, 9, "saved (1).mp4".length)
        val parsed = WifiPcProto.parseFileAck(ackBytes)
        assertNotNull(parsed)
        assertTrue(parsed!!.ok)
        assertEquals(fiveGb, parsed.bytesReceived)
        assertEquals("saved (1).mp4", parsed.message)
    }

    @Test
    fun `extractHttpUrl strictly allows http and https and rejects dangerous schemes, metachars, and hostless authorities`() {
        assertEquals("https://example.com/a?b=1", WifiPcProto.extractHttpUrl("  https://example.com/a?b=1 "))
        assertEquals("http://192.168.1.5:8080", WifiPcProto.extractHttpUrl("http://192.168.1.5:8080"))
        assertNull(WifiPcProto.extractHttpUrl("file:///etc/passwd"))
        assertNull(WifiPcProto.extractHttpUrl("javascript:alert(1)"))
        assertNull(WifiPcProto.extractHttpUrl("ms-msdt:/id"))
        assertNull(WifiPcProto.extractHttpUrl("https://example.com/has space"))
        assertNull(WifiPcProto.extractHttpUrl("https://example.com/\"quoted\""))
        assertNull(WifiPcProto.extractHttpUrl("https://example.com/a<b"))
        assertNull(WifiPcProto.extractHttpUrl("https://example.com/a|b"))
        assertNull(WifiPcProto.extractHttpUrl("https://@evil.com"))
        assertNull(WifiPcProto.extractHttpUrl("https://?query=1"))
        assertNull(WifiPcProto.extractHttpUrl("https://:8080"))
        assertNull(WifiPcProto.extractHttpUrl("https://.hidden"))
        assertNull(WifiPcProto.extractHttpUrl("https://"))
        assertNull(WifiPcProto.extractHttpUrl("not a url"))
    }

    @Test
    fun `PcFileTransferManager isolates concurrent PCs, appends same PC, retries only failed, and guards dismiss`() {
        val f1 = PcFileTransferManager.FileItem(id = "1", uriString = "content://a", displayName = "a.jpg", sizeBytes = 1000L)
        val f2 = PcFileTransferManager.FileItem(id = "2", uriString = "content://b", displayName = "b.mp4", sizeBytes = 2000L)
        val f3 = PcFileTransferManager.FileItem(id = "3", uriString = "content://c", displayName = "c.pdf", sizeBytes = 3000L)
        val otherPcFile = PcFileTransferManager.FileItem(id = "4", uriString = "content://d", displayName = "secret.pdf", sizeBytes = 500L)

        assertTrue(PcFileTransferManager.enqueueItems("pc-1", "Gaming PC", "192.168.1.10", "", "tok1", listOf(f1, f2)))
        val s1 = PcFileTransferManager.currentState()
        assertTrue(s1.running)
        assertEquals(2, s1.totalCount)
        assertTrue(s1.hasMultipleRemaining)
        assertTrue(s1.hasVisibleBanner)
        val gen1 = s1.batchGen
        assertTrue(gen1 > 0L)

        // Cross-PC upload MUST be rejected while pc-1 is actively transferring!
        assertFalse(PcFileTransferManager.canEnqueueFor("pc-2"))
        assertTrue(PcFileTransferManager.canEnqueueFor("pc-1"))
        assertFalse(PcFileTransferManager.enqueueItems("pc-2", "Work PC", "192.168.1.20", "", "tok2", listOf(otherPcFile)))
        assertEquals("pc-1", PcFileTransferManager.currentState().deviceId)
        assertEquals(2, PcFileTransferManager.currentState().totalCount)

        // Appending another file to the SAME PC extends the active queue without bumping batchGen
        assertTrue(PcFileTransferManager.enqueueItems("pc-1", "Gaming PC", "192.168.1.10", "", "tok1", listOf(f3)))
        assertEquals(3, PcFileTransferManager.currentState().totalCount)
        assertEquals(gen1, PcFileTransferManager.currentState().batchGen)

        // dismiss() must not clear an actively running transfer
        PcFileTransferManager.dismiss()
        assertTrue(PcFileTransferManager.currentState().running)

        // Simulate file 1 sent, file 2 failed (Wi-Fi lost), file 3 still queued
        PcFileTransferManager.updateState { cur ->
            cur.copy(
                running = false,
                fatalError = "Wi-Fi lost",
                fatalRetryable = true,
                items = cur.items.map {
                    when (it.id) {
                        "1" -> it.copy(status = PcFileTransferManager.FileStatus.SENT, bytesSent = 1000L)
                        "2" -> it.copy(status = PcFileTransferManager.FileStatus.FAILED, errorMessage = "Wi-Fi lost", retryable = true)
                        else -> it
                    }
                },
            )
        }
        val failed = PcFileTransferManager.currentState()
        assertEquals(1, failed.sentCount)
        assertEquals(1, failed.failedCount)
        assertEquals(2, failed.remainingRetryableCount)
        assertTrue(failed.hasVisibleBanner)

        // Retry skips SENT file 1, re-queues only failed file 2, and increments batchGen
        val retried = PcFileTransferManager.prepareRetryState()
        assertNotNull(retried)
        assertTrue(retried!!.running)
        assertTrue(retried.batchGen > gen1)
        assertNull(retried.fatalError)
        assertEquals(PcFileTransferManager.FileStatus.SENT, retried.items[0].status)
        assertEquals(PcFileTransferManager.FileStatus.QUEUED, retried.items[1].status)
        assertEquals(PcFileTransferManager.FileStatus.QUEUED, retried.items[2].status)

        // Cancel All sets both cancel flags
        PcFileTransferManager.cancelAll()
        assertTrue(PcFileTransferManager.cancelAllRequested.get())
        assertTrue(PcFileTransferManager.cancelCurrentRequested.get())
    }

    @Test
    fun `PcShortcutStore seeds unified Share only for Wi-Fi PCs, consolidates legacy Misc Send Files, and handles BT`() {
        val prefs = InMemorySharedPreferences()
        TvStore.writeLiveCredentials(prefs, ip = "192.168.1.20", mac = "", clientKey = "tok", type = TvStore.TYPE_WIFI_PC)
        val wifiPc = TvStore.addFromLive(prefs, "Work PC", "", TvStore.TYPE_WIFI_PC, id = "wifi-1")
        TvStore.switchTo(prefs, wifiPc.id)

        // Fresh Wi-Fi PC includes unified Share in Top Bar and keeps Misc clean (no Send Files)
        val fresh = PcShortcutStore.list(prefs)
        assertTrue(fresh.any { it.spec == PcShortcutStore.SystemAction.SHARE.spec && it.category == PcShortcutStore.Category.CUSTOM })
        assertFalse(fresh.any { it.spec == PcShortcutStore.SystemAction.SEND_FILES.spec })

        // Existing pre-v3 Wi-Fi PC receives Share and consolidates any legacy Misc Send Files out
        PcShortcutStore.save(
            prefs,
            listOf(
                PcShortcutStore.Shortcut("custom-1", "My Macro", "Ctrl+Shift+P", PcShortcutStore.Category.CUSTOM),
                PcShortcutStore.Shortcut("legacy-sf", "Send Files", PcShortcutStore.SystemAction.SEND_FILES.spec, PcShortcutStore.Category.MISC),
            ),
        )
        prefs.edit()
            .putBoolean("pc_sharing_seeded_v3_${wifiPc.id}", false)
            .putBoolean("pc_send_files_in_share_v4_${wifiPc.id}", false)
            .apply()
        val migrated = PcShortcutStore.list(prefs)
        assertTrue(migrated.any { it.id == "custom-1" })
        assertTrue(migrated.any { it.spec == PcShortcutStore.SystemAction.SHARE.spec && it.category == PcShortcutStore.Category.CUSTOM })
        assertFalse(migrated.any { it.spec == PcShortcutStore.SystemAction.SEND_FILES.spec })

        // Fresh Bluetooth PC does NOT seed Share or Send Files
        TvStore.writeLiveCredentials(prefs, ip = "AA:BB:CC:DD:EE:FF", mac = "", clientKey = "", type = TvStore.TYPE_BT_PC)
        val btPc = TvStore.addFromLive(prefs, "BT Laptop", "", TvStore.TYPE_BT_PC, id = "bt-1")
        TvStore.switchTo(prefs, btPc.id)
        val btFresh = PcShortcutStore.list(prefs)
        assertFalse(btFresh.any { it.spec == PcShortcutStore.SystemAction.SHARE.spec })
        assertFalse(btFresh.any { it.spec == PcShortcutStore.SystemAction.SEND_FILES.spec })

        // Resetting default categories on Bluetooth PC also omits Share and Send Files
        PcShortcutStore.resetDefaultCategories(prefs)
        val btReset = PcShortcutStore.list(prefs)
        assertFalse(btReset.any { it.spec == PcShortcutStore.SystemAction.SHARE.spec })
        assertFalse(btReset.any { it.spec == PcShortcutStore.SystemAction.SEND_FILES.spec })

        // Corrupt JSON in listForDevice falls back cleanly to defaults instead of returning emptyList
        prefs.edit().putString("pc_shortcuts_${wifiPc.id}", "{not-valid-json").apply()
        val recovered = PcShortcutStore.listForDevice(prefs, wifiPc.id)
        assertTrue(recovered.any { it.spec == PcShortcutStore.SystemAction.SHARE.spec })
    }

    @Test
    fun `DevicePrefKeys excludes wifi_pc_v2_pin keys from backup`() {
        assertTrue(DevicePrefKeys.isExcludedFromBackup("wifi_pc_v2_pin_0123456789abcdef"))
        assertFalse(DevicePrefKeys.isExcludedFromBackup("pc_shortcuts_wifi-1"))
    }

    @Test
    fun `native JCE ChaCha20Poly1305 matches pure-Kotlin RFC 8439 bit-for-bit on 60KB chunks`() {
        val key = ByteArray(32) { (it * 7 + 3).toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val aad = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 42)
        val plain = ByteArray(WifiPcProto.FILE_CHUNK_SIZE) { ((it * 31) and 0xFF).toByte() }

        val sealedNative = com.nic.lgpower.core.crypto.ChaCha20Poly1305.seal(key, nonce, aad, plain)
        val sealedPure = com.nic.lgpower.core.crypto.ChaCha20Poly1305.sealPureKotlin(key, nonce, aad, plain)
        assertTrue("Native & pure-Kotlin ciphertext+tag must be identical", sealedNative.contentEquals(sealedPure))

        val openedNative = com.nic.lgpower.core.crypto.ChaCha20Poly1305.open(key, nonce, aad, sealedPure)
        val openedPure = com.nic.lgpower.core.crypto.ChaCha20Poly1305.openPureKotlin(key, nonce, aad, sealedNative)
        assertNotNull(openedNative)
        assertNotNull(openedPure)
        assertTrue(openedNative!!.contentEquals(plain))
        assertTrue(openedPure!!.contentEquals(plain))

        // Corrupted tag must fail cleanly in both implementations
        val tampered = sealedNative.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0x01).toByte()
        assertNull(com.nic.lgpower.core.crypto.ChaCha20Poly1305.open(key, nonce, aad, tampered))
        assertNull(com.nic.lgpower.core.crypto.ChaCha20Poly1305.openPureKotlin(key, nonce, aad, tampered))
    }

    @Test
    fun `zero-allocation encryptFrameInto matches encryptFrame wire bytes and cached UDP MAC matches HMAC`() {
        val token = "0123456789abcdef0123456789abcdef"
        val cNonce = ByteArray(16) { (it + 1).toByte() }
        val sNonce = ByteArray(16) { (it + 17).toByte() }
        val clientA = WifiPcCrypto.SessionCipher.forClient(token, cNonce, sNonce)
        val clientB = WifiPcCrypto.SessionCipher.forClient(token, cNonce, sNonce)
        val server = WifiPcCrypto.SessionCipher.forServer(token, cNonce, sNonce)

        val plainScratch = ByteArray(1 + WifiPcProto.FILE_CHUNK_SIZE)
        val frameScratch = ByteArray(3 + 1 + WifiPcProto.FILE_CHUNK_SIZE + WifiPcCrypto.AEAD_TAG_LEN)

        for (round in 0 until 4) {
            val payloadLen = if (round == 3) 1234 else WifiPcProto.FILE_CHUNK_SIZE
            for (i in 0 until payloadLen) {
                plainScratch[1 + i] = ((i * 13 + round) and 0xFF).toByte()
            }
            val payloadCopy = plainScratch.copyOfRange(1, 1 + payloadLen)
            val expectedSealed = clientA.encryptFrame(WifiPcProto.OP_FILE_CHUNK, payloadCopy)
            val expectedWire = WifiPcProto.encodeFrame(WifiPcProto.OP_ENC_FRAME, expectedSealed)

            val actualLen = clientB.encryptFrameInto(WifiPcProto.OP_FILE_CHUNK, plainScratch, payloadLen, frameScratch)
            assertEquals(expectedWire.size, actualLen)
            assertTrue(
                "Zero-alloc wire frame must match reference frame bit-for-bit",
                expectedWire.contentEquals(frameScratch.copyOfRange(0, actualLen)),
            )

            // Verify server decrypts the wire payload cleanly
            val rawFrame = WifiPcProto.readFrame(java.io.ByteArrayInputStream(frameScratch, 0, actualLen))
            assertNotNull(rawFrame)
            assertEquals(WifiPcProto.OP_ENC_FRAME, rawFrame!!.op)
            val dec = server.decryptFrame(rawFrame.payload)
            assertNotNull(dec)
            assertEquals(WifiPcProto.OP_FILE_CHUNK, dec!!.op)
            assertTrue(dec.payload.contentEquals(payloadCopy))
        }

        // Verify cached UDP Mac produces identical tags across consecutive packets
        val pkt1 = ByteArray(WifiPcProto.UDP_AUTH_PACKET_LEN) { it.toByte() }
        val pkt2 = pkt1.copyOf()
        clientA.appendUdpTag(pkt1, WifiPcProto.UDP_PACKET_LEN)
        clientB.appendUdpTag(pkt2, WifiPcProto.UDP_PACKET_LEN)
        assertTrue(pkt1.contentEquals(pkt2))
    }
}
