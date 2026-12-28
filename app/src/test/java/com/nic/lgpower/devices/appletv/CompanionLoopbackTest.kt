package com.nic.lgpower.devices.appletv

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full end-to-end TCP loopback integration tests against an in-memory simulated Apple TV
 * (`FakeAppleTvServer`) running real SRP-6a 3072-bit Pair-Setup, X25519+Ed25519 Pair-Verify,
 * bidirectional ChaCha20-Poly1305 session encryption, OPACK requests/events, HID/Touch,
 * app listing/launching, attention state, and pushed `_tiStarted`/`_tiStopped` RTI keyboard events.
 */
class CompanionLoopbackTest {

    @Test
    fun `full pair-setup, pair-verify, remote commands, apps, and live RTI text input over loopback TCP`() {
        FakeAppleTvServer(pin = "4821").use { server ->
            // 1. Pair-Setup with wrong PIN fails cleanly with InvalidPin
            val badSession = AppleTvPairingSession.start("127.0.0.1", server.port, "TV Power Test")
            val badRes = badSession.submitPin("0000")
            assertTrue("Expected InvalidPin but got $badRes", badRes is AppleTvPairingSession.PinResult.InvalidPin)
            badSession.close()

            // 2. Pair-Setup with correct 4-digit PIN succeeds and verifies accessory Ed25519 signature
            val session = AppleTvPairingSession.start("127.0.0.1", server.port, "TV Power Test")
            val okRes = session.submitPin("4821")
            assertTrue("Expected Success but got $okRes", okRes is AppleTvPairingSession.PinResult.Success)
            val creds = (okRes as AppleTvPairingSession.PinResult.Success).credentials
            assertArrayEquals(server.atvPublicKey, creds.ltpk)
            assertArrayEquals(server.atvId, creds.atvId)

            // 3. Pair-Verify + encrypted Companion Link connect sequence
            val client = CompanionClient("127.0.0.1", server.port, creds, "TV Power Test")
            val focusOnLatch = CountDownLatch(1)
            val focusOffLatch = CountDownLatch(1)
            client.onKeyboardFocusChanged = { focused ->
                if (focused) focusOnLatch.countDown() else focusOffLatch.countDown()
            }
            try {
                client.connect()
                assertTrue(client.isConnected)
                assertTrue(client.sessionId != 0L)

                // 4. tapSelect sends Select down + Select up + _hidT Click at (1000, 1000)
                client.tapSelect()
                // 5. wake & sleep send single up event (_hBtS = 2)
                client.wake()
                client.sleep()
                // 6. Media skip
                client.skipBy(10.0)
                // 7. Apps list + launch
                val apps = client.appList()
                assertEquals("Netflix", apps["com.netflix.Netflix"])
                assertEquals("YouTube", apps["com.google.ios.youtube"])
                client.launchApp("com.netflix.Netflix")
                // 8. Attention state
                assertEquals(AppleTvSystemStatus.AWAKE, client.fetchAttentionState())

                // 9. RTI keyboard focus driven by pushed _tiStarted / _tiStopped events
                assertFalse(client.isKeyboardFocused)
                server.pushEvent("_tiStarted", mapOf("_tiV" to 1L, "_tiD" to AppleTvCodecsTest.TISTART_VECTOR.hexToBytes()))
                assertTrue("Timed out waiting for _tiStarted", focusOnLatch.await(3, TimeUnit.SECONDS))
                assertTrue(client.isKeyboardFocused)
                assertEquals("current text", client.currentText())

                // Replace/clear text sends clearTextPayload + inputTextPayload
                assertTrue(client.sendText("日本語🙂", clearPrevious = true))
                val deadline = System.currentTimeMillis() + 2_000L
                while (server.receivedTiPayloads.size < 2 && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20)
                }
                assertEquals(2, server.receivedTiPayloads.size)
                val expectedUuid = ByteArray(16) { it.toByte() }
                assertArrayEquals(
                    RtiPayloads.clearTextPayload(expectedUuid),
                    server.receivedTiPayloads[0],
                )
                assertArrayEquals(
                    RtiPayloads.inputTextPayload(expectedUuid, "日本語🙂"),
                    server.receivedTiPayloads[1],
                )

                // Control Center hold Home
                client.holdButton(AppleTvHidCommand.HOME, holdMs = 120L)
                assertTrue(server.receivedHidCommands.contains(1L to AppleTvHidCommand.HOME.code))
                assertTrue(server.receivedHidCommands.contains(2L to AppleTvHidCommand.HOME.code))

                server.pushEvent("_tiStopped", emptyMap())
                assertTrue("Timed out waiting for _tiStopped", focusOffLatch.await(3, TimeUnit.SECONDS))
                assertFalse(client.isKeyboardFocused)
                assertFalse(client.sendText("should no-op when unfocused"))

                // Verify exact wire commands received by server
                assertTrue(server.receivedHidCommands.contains(1L to AppleTvHidCommand.SELECT.code))
                assertTrue(server.receivedHidCommands.contains(2L to AppleTvHidCommand.SELECT.code))
                assertTrue(server.receivedHidCommands.contains(2L to AppleTvHidCommand.WAKE.code))
                assertTrue(server.receivedHidCommands.contains(2L to AppleTvHidCommand.SLEEP.code))
                assertTrue(server.receivedTouchPhases.contains(AppleTvTouchPhase.CLICK.code))
                assertEquals(listOf("com.netflix.Netflix"), server.launchedBundleIds)
            } finally {
                client.disconnectGracefully()
            }
        }
    }

    @Test
    fun `pair-verify rejects tampered accessory signature`() {
        FakeAppleTvServer(pin = "1234", corruptVerifySignature = true).use { server ->
            val session = AppleTvPairingSession.start("127.0.0.1", server.port, "TV Power Test")
            val creds = (session.submitPin("1234") as AppleTvPairingSession.PinResult.Success).credentials
            val client = CompanionClient("127.0.0.1", server.port, creds, "TV Power Test")
            val failed = runCatching { client.connect() }.exceptionOrNull()
            assertTrue("Expected PairingException but got $failed", failed is PairingException)
            client.close()
        }
    }

    @Test
    fun `high-bit remote _sid round-trips through disconnectGracefully and exposes RTI session key`() {
        // Remote _sid with bit 31 set produces a negative signed 64-bit sessionId (bit 63 set)
        FakeAppleTvServer(pin = "2468", remoteSid = 0x8000_1234L).use { server ->
            val session = AppleTvPairingSession.start("127.0.0.1", server.port, "TV Power Test")
            val creds = (session.submitPin("2468") as AppleTvPairingSession.PinResult.Success).credentials
            val client = CompanionClient("127.0.0.1", server.port, creds, "TV Power Test")
            val focusOn = CountDownLatch(1)
            val focusOff = CountDownLatch(1)
            client.onKeyboardFocusChanged = { focused ->
                if (focused) focusOn.countDown() else focusOff.countDown()
            }
            client.connect()
            assertTrue("Expected negative signed 64-bit sessionId (bit 63 set), got ${client.sessionId}", client.sessionId < 0L)
            assertNull(client.currentRtiSessionKey())

            server.pushEvent("_tiStarted", mapOf("_tiV" to 1L, "_tiD" to AppleTvCodecsTest.TISTART_VECTOR.hexToBytes()))
            assertTrue(focusOn.await(3, TimeUnit.SECONDS))
            assertNotNull(client.currentRtiSessionKey())

            server.pushEvent("_tiStopped", emptyMap())
            assertTrue(focusOff.await(3, TimeUnit.SECONDS))
            assertNull(client.currentRtiSessionKey())

            // Must encode _sid via OpackUInt64 without throwing IllegalArgumentException
            client.disconnectGracefully()
            assertTrue("Expected server to receive _sessionStop", server.receivedSessionStop.get())
        }
    }

    @Test
    fun `pairing session closes cleanly after InvalidPin so subsequent submit returns TimedOut`() {
        FakeAppleTvServer(pin = "7777").use { server ->
            val session = AppleTvPairingSession.start("127.0.0.1", server.port, "TV Power Test")
            val first = session.submitPin("0000")
            assertTrue("Expected InvalidPin, got $first", first is AppleTvPairingSession.PinResult.InvalidPin)
            val second = session.submitPin("7777")
            assertTrue("Expected TimedOut after closed session, got $second", second is AppleTvPairingSession.PinResult.TimedOut)
        }
    }

    /** Minimal spec-accurate in-memory Apple TV Companion Link server for JVM tests. */
    private class FakeAppleTvServer(
        private val pin: String,
        private val corruptVerifySignature: Boolean = false,
        private val remoteSid: Long = 0x1234L,
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = serverSocket.localPort
        val atvSecretKey: ByteArray = AppleTvCrypto.randomBytes(32)
        val atvPublicKey: ByteArray = AppleTvCrypto.ed25519PublicKey(atvSecretKey)
        val atvId: ByteArray = "AA:BB:CC:DD:EE:FF".toByteArray()

        private val pairedControllers = mutableMapOf<String, ByteArray>()
        private val running = AtomicBoolean(true)

        val receivedHidCommands = CopyOnWriteArrayList<Pair<Long, Long>>()
        val receivedTouchPhases = CopyOnWriteArrayList<Long>()
        val launchedBundleIds = CopyOnWriteArrayList<String>()
        val receivedTiPayloads = CopyOnWriteArrayList<ByteArray>()
        val receivedSessionStop = AtomicBoolean(false)

        @Volatile private var activeOutput: OutputStream? = null
        @Volatile private var activeServerEncryptKey: ByteArray? = null
        private var serverOutCounter = 0L
        private val sendLock = Any()

        private val acceptThread = Thread({
            while (running.get()) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                Thread({ handleConnection(sock) }, "FakeAppleTV-Conn").apply { isDaemon = true }.start()
            }
        }, "FakeAppleTV-Accept").apply { isDaemon = true }

        init {
            acceptThread.start()
        }

        fun pushEvent(name: String, content: Map<String, Any?>) {
            val out = activeOutput ?: return
            val key = activeServerEncryptKey ?: return
            val plaintext = Opack.pack(
                linkedMapOf<String, Any?>(
                    "_i" to name,
                    "_t" to CompanionMessageType.EVENT,
                    "_c" to content,
                ),
            )
            synchronized(sendLock) {
                val header = encodeHeader(CompanionFrameType.E_OPACK, plaintext.size + 16)
                val nonce = AppleTvCrypto.counterNonce(serverOutCounter++)
                val sealed = AppleTvCrypto.chaChaEncrypt(key, nonce, plaintext, aad = header)
                out.write(header)
                out.write(sealed)
                out.flush()
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun handleConnection(sock: Socket) {
            sock.use {
                val input = DataInputStream(it.getInputStream())
                val output = it.getOutputStream()
                var clientDecryptKey: ByteArray? = null
                var serverEncryptKey: ByteArray? = null
                var clientInCounter = 0L
                serverOutCounter = 0L

                // SRP server state for Pair-Setup
                var srpSalt: ByteArray? = null
                var srpB: BigInteger? = null
                var srpLittleB: BigInteger? = null
                var srpV: BigInteger? = null
                var srpSessionKey: ByteArray? = null

                // Pair-Verify state
                var pvShared: ByteArray? = null
                var pvSessionKey: ByteArray? = null
                var pvClientEphemeralPub: ByteArray? = null
                var pvServerEphemeralPub: ByteArray? = null

                while (running.get()) {
                    val header = ByteArray(4)
                    try {
                        input.readFully(header)
                    } catch (_: Exception) {
                        break
                    }
                    val type = header[0].toInt() and 0xFF
                    val len = ((header[1].toInt() and 0xFF) shl 16) or
                        ((header[2].toInt() and 0xFF) shl 8) or
                        (header[3].toInt() and 0xFF)
                    val body = ByteArray(len)
                    if (len > 0) input.readFully(body)

                    val plain = if (clientDecryptKey != null && len > 0) {
                        AppleTvCrypto.chaChaDecrypt(
                            clientDecryptKey,
                            AppleTvCrypto.counterNonce(clientInCounter++),
                            body,
                            aad = header,
                        )
                    } else {
                        body
                    }

                    val msg = Opack.unpack(plain).first as Map<Any?, Any?>
                    when (type) {
                        CompanionFrameType.PS_START -> {
                            val salt = AppleTvCrypto.randomBytes(16)
                            val bPriv = BigInteger(1, AppleTvCrypto.randomBytes(32))
                            val x = BigInteger(
                                1,
                                AppleTvCrypto.sha512(salt, AppleTvCrypto.sha512("Pair-Setup:$pin".toByteArray())),
                            )
                            val v = HapSrpClient.G.modPow(x, HapSrpClient.N)
                            val k = BigInteger(1, AppleTvCrypto.sha512(HapSrpClient.minimalBytes(HapSrpClient.N), pad384(HapSrpClient.G)))
                            val bigB = k.multiply(v).add(HapSrpClient.G.modPow(bPriv, HapSrpClient.N)).mod(HapSrpClient.N)
                            srpSalt = salt
                            srpLittleB = bPriv
                            srpB = bigB
                            srpV = v
                            writePlain(
                                output,
                                CompanionFrameType.PS_NEXT,
                                mapOf(
                                    "_pd" to Tlv8.write(
                                        linkedMapOf(
                                            TlvTag.SEQ_NO to byteArrayOf(0x02),
                                            TlvTag.PUBLIC_KEY to HapSrpClient.minimalBytes(bigB),
                                            TlvTag.SALT to salt,
                                        ),
                                    ),
                                ),
                            )
                        }
                        CompanionFrameType.PS_NEXT -> {
                            val tlv = Tlv8.read(msg["_pd"] as ByteArray)
                            val seq = tlv[TlvTag.SEQ_NO]?.first()?.toInt() ?: 0
                            if (seq == 0x03) {
                                val bigA = BigInteger(1, tlv[TlvTag.PUBLIC_KEY]!!)
                                val clientProof = tlv[TlvTag.PROOF]!!
                                val bigB = srpB!!
                                val u = BigInteger(1, AppleTvCrypto.sha512(pad384(bigA), pad384(bigB)))
                                val s = bigA.multiply(srpV!!.modPow(u, HapSrpClient.N)).modPow(srpLittleB!!, HapSrpClient.N)
                                val key = AppleTvCrypto.sha512(HapSrpClient.minimalBytes(s))
                                val hN = BigInteger(1, AppleTvCrypto.sha512(HapSrpClient.minimalBytes(HapSrpClient.N)))
                                val hG = BigInteger(1, AppleTvCrypto.sha512(HapSrpClient.minimalBytes(HapSrpClient.G)))
                                val hI = BigInteger(1, AppleTvCrypto.sha512("Pair-Setup".toByteArray()))
                                val expectedM1 = AppleTvCrypto.sha512(
                                    HapSrpClient.minimalBytes(hN.xor(hG)),
                                    HapSrpClient.minimalBytes(hI),
                                    srpSalt!!,
                                    HapSrpClient.minimalBytes(bigA),
                                    HapSrpClient.minimalBytes(bigB),
                                    key,
                                )
                                if (!expectedM1.contentEquals(clientProof)) {
                                    writePlain(
                                        output,
                                        CompanionFrameType.PS_NEXT,
                                        mapOf(
                                            "_pd" to Tlv8.write(
                                                linkedMapOf(
                                                    TlvTag.SEQ_NO to byteArrayOf(0x04),
                                                    TlvTag.ERROR to byteArrayOf(TlvErrorCode.AUTHENTICATION.toByte()),
                                                ),
                                            ),
                                        ),
                                    )
                                } else {
                                    srpSessionKey = key
                                    val serverProof = AppleTvCrypto.sha512(HapSrpClient.minimalBytes(bigA), expectedM1, key)
                                    writePlain(
                                        output,
                                        CompanionFrameType.PS_NEXT,
                                        mapOf(
                                            "_pd" to Tlv8.write(
                                                linkedMapOf(
                                                    TlvTag.SEQ_NO to byteArrayOf(0x04),
                                                    TlvTag.PROOF to serverProof,
                                                ),
                                            ),
                                        ),
                                    )
                                }
                            } else if (seq == 0x05) {
                                val encKey = AppleTvCrypto.hkdfSha512("Pair-Setup-Encrypt-Salt", "Pair-Setup-Encrypt-Info", srpSessionKey!!)
                                val inner = Tlv8.read(
                                    AppleTvCrypto.chaChaDecrypt(encKey, AppleTvCrypto.padNonce("PS-Msg05"), tlv[TlvTag.ENCRYPTED_DATA]!!),
                                )
                                val clientId = inner[TlvTag.IDENTIFIER]!!
                                val clientLtpk = inner[TlvTag.PUBLIC_KEY]!!
                                pairedControllers[clientId.toHex()] = clientLtpk

                                val accessoryX = AppleTvCrypto.hkdfSha512("Pair-Setup-Accessory-Sign-Salt", "Pair-Setup-Accessory-Sign-Info", srpSessionKey)
                                val sig = AppleTvCrypto.ed25519Sign(atvSecretKey, accessoryX + atvId + atvPublicKey)
                                val m6Inner = Tlv8.write(
                                    linkedMapOf(
                                        TlvTag.IDENTIFIER to atvId,
                                        TlvTag.PUBLIC_KEY to atvPublicKey,
                                        TlvTag.SIGNATURE to sig,
                                    ),
                                )
                                val m6Enc = AppleTvCrypto.chaChaEncrypt(encKey, AppleTvCrypto.padNonce("PS-Msg06"), m6Inner)
                                writePlain(
                                    output,
                                    CompanionFrameType.PS_NEXT,
                                    mapOf(
                                        "_pd" to Tlv8.write(
                                            linkedMapOf(
                                                TlvTag.SEQ_NO to byteArrayOf(0x06),
                                                TlvTag.ENCRYPTED_DATA to m6Enc,
                                            ),
                                        ),
                                    ),
                                )
                            }
                        }
                        CompanionFrameType.PV_START -> {
                            val tlv = Tlv8.read(msg["_pd"] as ByteArray)
                            val clientPub = tlv[TlvTag.PUBLIC_KEY]!!
                            val srvPriv = AppleTvCrypto.randomBytes(32)
                            val srvPub = AppleTvCrypto.x25519PublicKey(srvPriv)
                            val shared = AppleTvCrypto.x25519SharedSecret(srvPriv, clientPub)
                            val sessKey = AppleTvCrypto.hkdfSha512("Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info", shared)
                            pvShared = shared
                            pvSessionKey = sessKey
                            pvClientEphemeralPub = clientPub
                            pvServerEphemeralPub = srvPub

                            val sig = AppleTvCrypto.ed25519Sign(atvSecretKey, srvPub + atvId + clientPub).also {
                                if (corruptVerifySignature) it[0] = (it[0].toInt() xor 0xFF).toByte()
                            }
                            val m2Inner = Tlv8.write(linkedMapOf(TlvTag.IDENTIFIER to atvId, TlvTag.SIGNATURE to sig))
                            val m2Enc = AppleTvCrypto.chaChaEncrypt(sessKey, AppleTvCrypto.padNonce("PV-Msg02"), m2Inner)
                            writePlain(
                                output,
                                CompanionFrameType.PV_NEXT,
                                mapOf(
                                    "_pd" to Tlv8.write(
                                        linkedMapOf(
                                            TlvTag.SEQ_NO to byteArrayOf(0x02),
                                            TlvTag.PUBLIC_KEY to srvPub,
                                            TlvTag.ENCRYPTED_DATA to m2Enc,
                                        ),
                                    ),
                                ),
                            )
                        }
                        CompanionFrameType.PV_NEXT -> {
                            val tlv = Tlv8.read(msg["_pd"] as ByteArray)
                            val inner = Tlv8.read(
                                AppleTvCrypto.chaChaDecrypt(pvSessionKey!!, AppleTvCrypto.padNonce("PV-Msg03"), tlv[TlvTag.ENCRYPTED_DATA]!!),
                            )
                            val cid = inner[TlvTag.IDENTIFIER]!!
                            val sig = inner[TlvTag.SIGNATURE]!!
                            val clientLtpk = pairedControllers[cid.toHex()]
                            val ok = clientLtpk != null && AppleTvCrypto.ed25519Verify(
                                clientLtpk,
                                pvClientEphemeralPub!! + cid + pvServerEphemeralPub!!,
                                sig,
                            )
                            if (!ok) {
                                writePlain(
                                    output,
                                    CompanionFrameType.PV_NEXT,
                                    mapOf(
                                        "_pd" to Tlv8.write(
                                            linkedMapOf(
                                                TlvTag.SEQ_NO to byteArrayOf(0x04),
                                                TlvTag.ERROR to byteArrayOf(TlvErrorCode.AUTHENTICATION.toByte()),
                                            ),
                                        ),
                                    ),
                                )
                            } else {
                                writePlain(
                                    output,
                                    CompanionFrameType.PV_NEXT,
                                    mapOf("_pd" to Tlv8.write(linkedMapOf(TlvTag.SEQ_NO to byteArrayOf(0x04)))),
                                )
                                clientDecryptKey = AppleTvCrypto.hkdfSha512("", "ClientEncrypt-main", pvShared!!)
                                serverEncryptKey = AppleTvCrypto.hkdfSha512("", "ServerEncrypt-main", pvShared!!)
                                activeOutput = output
                                activeServerEncryptKey = serverEncryptKey
                            }
                        }
                        CompanionFrameType.E_OPACK -> {
                            val id = msg["_i"] as? String ?: continue
                            val msgType = (msg["_t"] as? Number)?.toLong() ?: continue
                            val xid = (msg["_x"] as? Number)?.toLong()
                            val content = (msg["_c"] as? Map<Any?, Any?>) ?: emptyMap()

                            if (msgType == CompanionMessageType.EVENT) {
                                when (id) {
                                    "_hidT" -> (content["_tPh"] as? Number)?.toLong()?.let { receivedTouchPhases.add(it) }
                                    "_tiC" -> (content["_tiD"] as? ByteArray)?.let { receivedTiPayloads.add(it) }
                                }
                                continue
                            }

                            val replyContent: Map<String, Any?> = when (id) {
                                "_sessionStart" -> mapOf("_sid" to remoteSid)
                                "_sessionStop" -> {
                                    receivedSessionStop.set(true)
                                    emptyMap()
                                }
                                "_hidC" -> {
                                    val state = (content["_hBtS"] as Number).toLong()
                                    val cmd = (content["_hidC"] as Number).toLong()
                                    receivedHidCommands.add(state to cmd)
                                    emptyMap()
                                }
                                "FetchLaunchableApplicationsEvent" -> mapOf(
                                    "com.netflix.Netflix" to "Netflix",
                                    "com.google.ios.youtube" to "YouTube",
                                )
                                "_launchApp" -> {
                                    (content["_bundleID"] as? String)?.let { launchedBundleIds.add(it) }
                                    emptyMap()
                                }
                                "FetchAttentionState" -> mapOf("state" to AppleTvSystemStatus.AWAKE.code)
                                else -> emptyMap()
                            }
                            if (xid != null && serverEncryptKey != null) {
                                val respBytes = Opack.pack(
                                    linkedMapOf<String, Any?>(
                                        "_t" to CompanionMessageType.RESPONSE,
                                        "_x" to xid,
                                        "_c" to replyContent,
                                    ),
                                )
                                synchronized(sendLock) {
                                    val respHeader = encodeHeader(CompanionFrameType.E_OPACK, respBytes.size + 16)
                                    val nonce = AppleTvCrypto.counterNonce(serverOutCounter++)
                                    val sealed = AppleTvCrypto.chaChaEncrypt(serverEncryptKey, nonce, respBytes, aad = respHeader)
                                    output.write(respHeader)
                                    output.write(sealed)
                                    output.flush()
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun writePlain(output: OutputStream, frameType: Int, payload: Map<String, Any?>) {
            val encoded = Opack.pack(payload)
            synchronized(sendLock) {
                output.write(encodeHeader(frameType, encoded.size))
                output.write(encoded)
                output.flush()
            }
        }

        private fun pad384(value: BigInteger): ByteArray {
            val bytes = HapSrpClient.minimalBytes(value)
            return if (bytes.size >= 384) bytes else ByteArray(384 - bytes.size) + bytes
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }
}
