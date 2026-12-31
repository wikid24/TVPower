package com.nic.lgpower.devices.androidtv

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import com.nic.lgpower.ui.main.MainActivity

class ShieldProtoTest {

    @Test
    fun selfSignedCertAndSslContextWorkOnJvm() {
        val id = ShieldCert.generateSelfSigned()
        val parts = ShieldCert.rsaParts(id.certificate)
        assertNotNull(parts)
        assertEquals(256, parts!!.first.size)
        assertTrue(parts.second.isNotEmpty())
        assertEquals(64, ShieldCert.certFingerprint(id.certificate).length)
        assertTrue(ShieldCert.isLegacySharedCert(id.certificate))
        val uniqueA = ShieldCert.generateSelfSigned("tvpower-a1b2c3d4")
        val uniqueB = ShieldCert.generateSelfSigned("tvpower-e5f60718")
        assertFalse(ShieldCert.isLegacySharedCert(uniqueA.certificate))
        assertEquals("CN=tvpower-a1b2c3d4", uniqueA.certificate.subjectX500Principal.name)
        assertTrue(
            uniqueA.certificate.subjectX500Principal.name != uniqueB.certificate.subjectX500Principal.name,
        )
        val ctx = ShieldCert.sslContext(id)
        assertEquals("TLSv1.2", ctx.protocol)
    }

    @Test
    fun minimalUnsignedBytesStripsLeadingZero() {
        val v = BigInteger(1, ByteArray(256) { if (it == 0) 0x80.toByte() else 0x01 })
        val raw = with(ShieldCert) { v.toMinimalUnsignedBytes() }
        assertEquals(256, raw.size)
        assertEquals(0x80.toByte(), raw[0])
    }

    @Test
    fun frameRoundTrip() {
        val payload = ShieldProto.remoteKeyInject(ShieldProto.KEYCODE_DPAD_UP)
        val out = ByteArrayOutputStream()
        ShieldProto.writeFrame(out, payload)
        val decoded = ShieldProto.readFrame(ByteArrayInputStream(out.toByteArray()))
        assertArrayEquals(payload, decoded)
    }

    @Test
    fun pairingMessagesParseCleanly() {
        val reqAck = ShieldProto.Writer().apply {
            int32(1, 2)
            int32(2, ShieldProto.STATUS_OK)
            msg(11) { string(1, "SHIELD") }
        }.toByteArray()
        val parsed = ShieldProto.parsePairing(reqAck)
        assertEquals(ShieldProto.STATUS_OK, parsed.status)
        assertTrue(parsed.isRequestAck)
        assertFalse(parsed.isOption)
    }

    @Test
    fun pairingSecretValidatesCheckByte() {
        val cMod = byteArrayOf(1, 2, 3)
        val cExp = byteArrayOf(1, 0, 1)
        val sMod = byteArrayOf(4, 5, 6)
        val sExp = byteArrayOf(1, 0, 1)
        val tail = byteArrayOf(0xAB.toByte(), 0xCD.toByte())

        val md = MessageDigest.getInstance("SHA-256")
        md.update(cMod); md.update(cExp); md.update(sMod); md.update(sExp); md.update(tail)
        val expected = md.digest()
        val validPin = "%02X%02X%02X".format(expected[0], tail[0], tail[1])

        val computed = ShieldProto.computePairingSecret(cMod, cExp, sMod, sExp, validPin)
        assertNotNull(computed)
        assertArrayEquals(expected, computed)

        val wrongPin = "%02X%02X%02X".format((expected[0].toInt() xor 0xFF) and 0xFF, tail[0], tail[1])
        assertNull(ShieldProto.computePairingSecret(cMod, cExp, sMod, sExp, wrongPin))
        assertNull(ShieldProto.computePairingSecret(cMod, cExp, sMod, sExp, "12345"))
        assertNull(ShieldProto.computePairingSecret(cMod, cExp, sMod, sExp, "ZZZZZZ"))
    }

    @Test
    fun parseIncomingRemoteMessages() {
        val ping = ShieldProto.Writer().apply {
            msg(8) { int32(1, 42) }
        }.toByteArray()
        assertEquals(ShieldProto.IncomingRemote.PingRequest(42), ShieldProto.parseRemote(ping))

        val start = ShieldProto.Writer().apply {
            msg(40) { bool(1, true) }
        }.toByteArray()
        assertEquals(ShieldProto.IncomingRemote.Start(true), ShieldProto.parseRemote(start))

        val vol = ShieldProto.Writer().apply {
            msg(50) {
                int32(6, 25)
                int32(7, 10)
                bool(8, true)
            }
        }.toByteArray()
        assertEquals(ShieldProto.IncomingRemote.VolumeLevel(25, 10, true), ShieldProto.parseRemote(vol))

        val ime = ShieldProto.Writer().apply {
            msg(22) {
                msg(2) {
                    int32(1, 7)
                    string(2, "hello")
                    int32(3, 0)
                    int32(4, 5)
                }
            }
        }.toByteArray()
        assertEquals(ShieldProto.IncomingRemote.ImeState(7, "hello", 0, 5), ShieldProto.parseRemote(ime))

        val cfg = ShieldProto.remoteConfigure("Pixel", "Google", "com.nic.lgpower", "1.43.0", 623)
        assertEquals(ShieldProto.IncomingRemote.Configure(623), ShieldProto.parseRemote(cfg))

        val imeInject = ShieldProto.Writer().apply {
            msg(20) {
                msg(1) {
                    int32(1, 14)
                    string(12, "com.google.android.youtube.tv")
                }
                msg(2) {
                    int32(1, 3)
                    string(2, "")
                }
            }
        }.toByteArray()
        assertEquals(
            ShieldProto.IncomingRemote.ImeKeyInject(
                imeCounter = 14,
                currentApp = "com.google.android.youtube.tv",
                fieldCounter = 3,
                value = "",
                start = 0,
                end = 0,
            ),
            ShieldProto.parseRemote(imeInject)
        )

        val batchEdit = ShieldProto.remoteImeBatchEdit(14, 3, 5, 5, "hello")
        assertEquals(ShieldProto.IncomingRemote.ImeBatchEdit(14, 3), ShieldProto.parseRemote(batchEdit))

        // First IME field on Android TV / Shield often omits proto3 default fieldCounter=0 while setting imeCounter
        val imeFirstField = ShieldProto.Writer().apply {
            msg(20) {
                msg(1) {
                    int32(1, 5)
                    string(12, "com.google.android.youtube.tv")
                }
                msg(2) {
                    string(2, "")
                }
            }
        }.toByteArray()
        assertEquals(
            ShieldProto.IncomingRemote.ImeKeyInject(
                imeCounter = 5,
                currentApp = "com.google.android.youtube.tv",
                fieldCounter = null,
                value = "",
                start = 0,
                end = 0,
            ),
            ShieldProto.parseRemote(imeFirstField),
        )

        val voiceBegin = ShieldProto.Writer().apply {
            msg(30) {
                int32(1, 99)
                string(2, "com.google.android.katniss")
            }
        }.toByteArray()
        assertEquals(
            ShieldProto.IncomingRemote.VoiceBegin(99, "com.google.android.katniss"),
            ShieldProto.parseRemote(voiceBegin)
        )

        val voiceEnd = ShieldProto.remoteVoiceEnd(99)
        assertEquals(ShieldProto.IncomingRemote.VoiceEnd(99), ShieldProto.parseRemote(voiceEnd))
    }

    @Test
    fun voicePayloadAndKeycodeMappingEncodeCorrectly() {
        val pcm = ByteArray(8192) { 0x12 }
        val payload = ShieldProto.remoteVoicePayload(7, pcm)
        val top = ShieldProto.parseFields(payload)
        assertEquals(1, top.size)
        assertEquals(31, top[0].number)
        assertEquals(2, top[0].wireType)
        assertArrayEquals(pcm, top[0].bytes)

        assertEquals(ShieldProto.KEYCODE_A, ShieldProto.keyCodeForChar('a'))
        assertEquals(ShieldProto.KEYCODE_A + 25, ShieldProto.keyCodeForChar('Z'))
        assertEquals(ShieldProto.KEYCODE_0 + 5, ShieldProto.keyCodeForChar('5'))
        assertEquals(ShieldProto.KEYCODE_SPACE, ShieldProto.keyCodeForChar(' '))
        assertEquals(ShieldProto.KEYCODE_ENTER, ShieldProto.keyCodeForChar('\n'))
        assertEquals(ShieldProto.KEYCODE_PERIOD, ShieldProto.keyCodeForChar('.'))
        assertNull(ShieldProto.keyCodeForChar('\u2603'))
    }

    @Test
    fun adbPacketAndKeyEncodingRoundTrip() {
        val id = ShieldCert.generateSelfSigned()
        val pub = id.certificate.publicKey as java.security.interfaces.RSAPublicKey
        val adbPub = ShieldAdbClient.encodeAdbPublicKey(pub)
        assertEquals(524, adbPub.size)

        val token = ByteArray(20) { (it + 1).toByte() }
        val sig = ShieldAdbClient.signToken(id.privateKey, token)
        assertEquals(256, sig.size)

        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(javax.crypto.Cipher.DECRYPT_MODE, pub)
        }
        val decrypted = cipher.doFinal(sig)
        assertEquals(35, decrypted.size)
        assertArrayEquals(token, decrypted.copyOfRange(15, 35))

        val out = ByteArrayOutputStream()
        ShieldAdbClient.writePacket(out, 0x4E584E43, 0x01000000, 4096, "host::\u0000".toByteArray())
        val pkt = ShieldAdbClient.readPacket(ByteArrayInputStream(out.toByteArray()))
        assertEquals(0x4E584E43, pkt.command)
        assertEquals(0x01000000, pkt.arg0)
        assertEquals(4096, pkt.arg1)
        assertEquals("host::\u0000", pkt.data.toString(Charsets.UTF_8))
    }

    @Test
    fun parseInstalledShieldAppsReturnsOnlyDeviceApps() {
        val sample = """
            Activity #0:
              ResolveInfo{1234 com.google.android.tvlauncher/.MainActivity}
                packageName=com.google.android.tvlauncher
            Activity #1:
              ResolveInfo{2345 com.netflix.ninja/.MainActivity}
                packageName=com.netflix.ninja
            Activity #2:
              ResolveInfo{3456 com.teamsmart.videomanager.tv/.MainActivity}
                nonLocalizedLabel=SmartTube
                packageName=com.teamsmart.videomanager.tv
            ===LAUNCHER===
            Activity #0:
              ResolveInfo{4567 com.android.systemui/.MainActivity}
                packageName=com.android.systemui
            Activity #1:
              ResolveInfo{5678 com.example.myplayer/.PlayerActivity}
                nonLocalizedLabel=My Custom Player
                packageName=com.example.myplayer
            ===PKGS3===
            package:com.netflix.ninja
            package:com.teamsmart.videomanager.tv
            package:com.example.myplayer
            package:ar.tvplayer.tv
        """.trimIndent()

        val apps = ShieldAdbClient.parseInstalledApps(sample)
        val ids = apps.map { it.id }.toSet()
        assertFalse(ids.contains("com.google.android.tvlauncher"))
        assertFalse(ids.contains("com.android.systemui"))
        assertFalse(ids.contains("com.disney.disneyplus")) // not installed in sample
        assertTrue(ids.contains("com.netflix.ninja"))
        assertTrue(ids.contains("com.teamsmart.videomanager.tv"))
        assertTrue(ids.contains("com.example.myplayer"))
        assertTrue(ids.contains("ar.tvplayer.tv"))
        assertEquals("My Custom Player", apps.first { it.id == "com.example.myplayer" }.title)
        assertEquals("Netflix", apps.first { it.id == "com.netflix.ninja" }.title)
        assertEquals("TiviMate", apps.first { it.id == "ar.tvplayer.tv" }.title)
    }

    @Test
    fun shieldMouseProtoExtractsNativeLocalLanIconUrlsFromAppDb() {
        fun encodeLenField(fieldNum: Int, bytes: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write((fieldNum shl 3) or 2)
            var len = bytes.size
            while (len >= 0x80) {
                out.write((len and 0x7F) or 0x80)
                len = len ushr 7
            }
            out.write(len)
            out.write(bytes)
            return out.toByteArray()
        }

        fun appEntry(pkg: String, title: String, iconUrl: String?): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(encodeLenField(1, pkg.toByteArray(Charsets.UTF_8)))
            out.write(encodeLenField(2, title.toByteArray(Charsets.UTF_8)))
            if (iconUrl != null) {
                out.write(encodeLenField(4, iconUrl.toByteArray(Charsets.UTF_8)))
            }
            return out.toByteArray()
        }

        val listBytes = ByteArrayOutputStream().apply {
            write(encodeLenField(1, appEntry("com.netflix.ninja", "Netflix", "http://192.168.1.42:41723/com.netflix.ninja")))
            write(encodeLenField(1, appEntry("com.wolf.firelauncher", "Wolf Launcher", "http://192.168.1.42:41723/com.wolf.firelauncher")))
            // Non-LAN URLs must be rejected so we never hit external hosts
            write(encodeLenField(1, appEntry("com.example.ext", "External", "https://play-lh.googleusercontent.com/abc")))
        }.toByteArray()

        val body = ByteArrayOutputStream().apply {
            write(0x08); write(ShieldMouseProto.APP_RESPONSE_DB)
            write(encodeLenField(2, listBytes))
        }.toByteArray()

        val parsed = ShieldMouseProto.parseAppResponse(body) as ShieldMouseProto.AppResponse.AppList
        val byId = parsed.apps.associateBy { it.id }
        assertEquals("http://192.168.1.42:41723/com.netflix.ninja", byId["com.netflix.ninja"]?.iconUrl)
        assertEquals("http://192.168.1.42:41723/com.wolf.firelauncher", byId["com.wolf.firelauncher"]?.iconUrl)
        assertNull(byId["com.example.ext"]?.iconUrl)
    }

    @Test
    fun shieldExcludesSystemStubsAndMediashell() {
        val raw = """
            Activity #0:
              ResolveInfo{1 com.google.android.apps.mediashell/.MediaShellActivity}
                packageName=com.google.android.apps.mediashell
            Activity #1:
              ResolveInfo{2 com.nvidia.shield.welcome/.WelcomeActivity}
                packageName=com.nvidia.shield.welcome
            Activity #2:
              ResolveInfo{3 com.plexapp.android/.MainActivity}
                packageName=com.plexapp.android
        """.trimIndent()
        val apps = ShieldAdbClient.parseInstalledApps(raw)
        assertEquals(listOf("com.plexapp.android"), apps.map { it.id })
    }

    @Test
    fun shieldMouseEnvelopeAndZigzagPacketsRoundTrip() {
        val hello = ShieldMouseProto.helloPacket("TV Power")
        val (helloSvc, helloBody) = ShieldMouseProto.readPacket(ByteArrayInputStream(hello))
        assertEquals(ShieldMouseProto.SERVICE_HANDSHAKE, helloSvc)
        val hf = ShieldProto.parseFields(helloBody)
        assertEquals(1L, hf.first { it.number == 1 }.varint)
        assertEquals("TV Power", hf.first { it.number == 2 }.bytes.toString(Charsets.UTF_8))

        val rel = ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_RELATIVE, -12, 34)
        val (relSvc, relBody) = ShieldMouseProto.readPacket(ByteArrayInputStream(rel))
        assertEquals(ShieldMouseProto.SERVICE_VIRTUAL_INPUT, relSvc)
        val mf = ShieldProto.parseFields(relBody)
        assertEquals(ShieldMouseProto.MOUSE_COMMAND.toLong(), mf.first { it.number == 1 }.varint)
        assertEquals(ShieldMouseProto.ACCESSORY_MOUSE.toLong(), mf.first { it.number == 2 }.varint)
        assertEquals(ShieldMouseProto.INPUT_RELATIVE.toLong(), mf.first { it.number == 4 }.varint)
        // Packed zigzag sint32: -12 -> 23 (0x17), 34 -> 68 (0x44)
        assertArrayEquals(byteArrayOf(0x17, 0x44), mf.first { it.number == 6 }.bytes)

        val btn = ShieldMouseProto.mousePacket(
            ShieldMouseProto.INPUT_BUTTON,
            ShieldMouseProto.BTN_RIGHT,
            state = ShieldMouseProto.STATE_DOWN,
        )
        val (btnSvc, btnBody) = ShieldMouseProto.readPacket(ByteArrayInputStream(btn))
        assertEquals(ShieldMouseProto.SERVICE_VIRTUAL_INPUT, btnSvc)
        val bf = ShieldProto.parseFields(btnBody)
        assertEquals(ShieldMouseProto.INPUT_BUTTON.toLong(), bf.first { it.number == 4 }.varint)
        assertEquals(ShieldMouseProto.STATE_DOWN.toLong(), bf.first { it.number == 5 }.varint)
    }

    @Test
    fun shieldCompanionAppAndMenuPacketsEncodeExactWireBytes() {
        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

        assertEquals("08f10712020800", ShieldMouseProto.listAppsPacket().toHex())
        assertEquals(
            "08e907120c08141001200a280132029602",
            ShieldMouseProto.keyPacket(ShieldMouseProto.KEY_EVDEV_MENU, ShieldMouseProto.STATE_DOWN).toHex(),
        )
        val start = ShieldMouseProto.startAppPacket("com.netflix.ninja")
        val (startSvc, startBody) = ShieldMouseProto.readPacket(ByteArrayInputStream(start))
        assertEquals(ShieldMouseProto.SERVICE_APP, startSvc)
        val sf = ShieldProto.parseFields(startBody)
        assertEquals(ShieldMouseProto.APP_CMD_START.toLong(), sf.first { it.number == 1 }.varint)
        val inner = ShieldProto.parseFields(sf.first { it.number == 2 }.bytes)
        assertEquals("com.netflix.ninja", inner.first { it.number == 1 }.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun shieldCompanionAppDbParsesOnlyInstalledAppsAndStartResult() {
        val dbBody = ShieldProto.Writer().apply {
            int32(1, ShieldMouseProto.APP_RESPONSE_DB)
            msg(2) {
                msg(1) {
                    string(1, "com.google.android.tvlauncher")
                    string(2, "Android TV Home")
                }
                msg(1) {
                    string(1, "com.teamsmart.videomanager.tv")
                    string(2, "SmartTube")
                    string(4, "https://smarttube.example")
                }
                msg(1) {
                    msg(1) {
                        string(1, "com.plexapp.android")
                        string(2, "Plex")
                    }
                }
            }
        }.toByteArray()

        // Include trailing envelope field 3 (18 f1 07) followed by a start result packet
        val startOkBody = ShieldProto.Writer().apply {
            int32(1, ShieldMouseProto.APP_RESPONSE_START)
        }.toByteArray()
        val startFailBody = ShieldProto.Writer().apply {
            int32(1, ShieldMouseProto.APP_RESPONSE_START)
            msg(2) { int32(1, 1) }
        }.toByteArray()

        val wire = ByteArrayOutputStream().apply {
            write(ShieldMouseProto.packet(ShieldMouseProto.SERVICE_APP, dbBody))
            write(byteArrayOf(0x18, 0xF1.toByte(), 0x07)) // trailing envelope field 3
            write(ShieldMouseProto.packet(ShieldMouseProto.SERVICE_APP, startOkBody))
            write(ShieldMouseProto.packet(ShieldMouseProto.SERVICE_APP, startFailBody))
        }.toByteArray()

        val inp = ByteArrayInputStream(wire)
        val (s1, b1) = ShieldMouseProto.readPacket(inp)
        assertEquals(ShieldMouseProto.SERVICE_APP, s1)
        val listResp = ShieldMouseProto.parseAppResponse(b1) as ShieldMouseProto.AppResponse.AppList
        assertEquals(listOf("com.plexapp.android", "com.teamsmart.videomanager.tv"), listResp.apps.map { it.id })
        assertEquals("Plex", listResp.apps[0].title)
        assertEquals("SmartTube", listResp.apps[1].title)

        val (s2, b2) = ShieldMouseProto.readPacket(inp)
        assertEquals(ShieldMouseProto.SERVICE_APP, s2)
        assertEquals(ShieldMouseProto.AppResponse.StartResult(true), ShieldMouseProto.parseAppResponse(b2))

        val (s3, b3) = ShieldMouseProto.readPacket(inp)
        assertEquals(ShieldMouseProto.SERVICE_APP, s3)
        assertEquals(ShieldMouseProto.AppResponse.StartResult(false), ShieldMouseProto.parseAppResponse(b3))
    }

    @Test
    fun remoteKeyInjectHoldAndReleaseDirectionsEncodeProperly() {
        val start = ShieldProto.remoteKeyInject(ShieldProto.KEYCODE_DPAD_CENTER, ShieldProto.DIR_START_LONG)
        val startOuter = ShieldProto.parseFields(start).first { it.number == 10 }.bytes
        val startInner = ShieldProto.parseFields(startOuter)
        assertEquals(ShieldProto.KEYCODE_DPAD_CENTER.toLong(), startInner.first { it.number == 1 }.varint)
        assertEquals(ShieldProto.DIR_START_LONG.toLong(), startInner.first { it.number == 2 }.varint)

        val end = ShieldProto.remoteKeyInject(ShieldProto.KEYCODE_DPAD_CENTER, ShieldProto.DIR_END_LONG)
        val endOuter = ShieldProto.parseFields(end).first { it.number == 10 }.bytes
        val endInner = ShieldProto.parseFields(endOuter)
        assertEquals(ShieldProto.KEYCODE_DPAD_CENTER.toLong(), endInner.first { it.number == 1 }.varint)
        assertEquals(ShieldProto.DIR_END_LONG.toLong(), endInner.first { it.number == 2 }.varint)
    }

    @Test
    fun shieldNative8987KeyPacketsMatchCapturedWireBytes() {
        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

        val cases = listOf(
            ShieldProto.KEYCODE_DPAD_UP to "08e907120c08141001200a28013202ce01",
            ShieldProto.KEYCODE_DPAD_DOWN to "08e907120c08141001200a28013202d801",
            ShieldProto.KEYCODE_DPAD_LEFT to "08e907120c08141001200a28013202d201",
            ShieldProto.KEYCODE_DPAD_RIGHT to "08e907120c08141001200a28013202d401",
            ShieldProto.KEYCODE_DPAD_CENTER to "08e907120c08141001200a28013202c205",
            ShieldProto.KEYCODE_HOME to "08e907120c08141001200a28013202d802",
            ShieldProto.KEYCODE_BACK to "08e907120c08141001200a28013202bc02",
            ShieldProto.KEYCODE_MENU to "08e907120c08141001200a280132029602",
            ShieldProto.KEYCODE_MEDIA_PLAY_PAUSE to "08e907120c08141001200a28013202f604",
            ShieldProto.KEYCODE_MEDIA_REWIND to "08e907120c08141001200a28013202d002",
            ShieldProto.KEYCODE_MEDIA_FAST_FORWARD to "08e907120c08141001200a28013202a003",
        )
        for ((androidKey, expectedDownHex) in cases) {
            val evdev = ShieldMouseProto.evdevForAndroidKeyCode(androidKey)
            assertNotNull("Missing evdev mapping for $androidKey", evdev)
            assertEquals(expectedDownHex, ShieldMouseProto.keyPacket(evdev!!, ShieldMouseProto.STATE_DOWN).toHex())
            val expectedUpHex = expectedDownHex.replace("200a280132", "200a280232")
            assertEquals(expectedUpHex, ShieldMouseProto.keyPacket(evdev, ShieldMouseProto.STATE_UP).toHex())
        }
    }

    @Test
    fun shieldKeepAlivePacketMatchesCapturedWireBytes() {
        val hex = ShieldMouseProto.keepAlivePacket().joinToString("") { "%02x".format(it) }
        assertEquals("080028fae0a6c0d130", hex)
    }

    @Test
    fun shieldMouseReadPacketSurvivesManyKeepalivesAndTrailingEnvelopeFields() {
        // Real Shield BeyonderServer streams bodyless keepalive frames (08 00 28 <ts>) and
        // trailing field-3 tags (18 0a) between service packets; readPacket must reset its
        // per-envelope unknown-field guard on every new service header (tag 0x08).
        val stream = ByteArrayOutputStream()
        val authBody = ShieldProto.Writer().apply {
            int32(1, ShieldMouseProto.AUTH_ACCESS)
            msg(2) { int32(1, ShieldMouseProto.ACCESS_GRANTED) }
        }.toByteArray()
        stream.write(ShieldMouseProto.packet(ShieldMouseProto.SERVICE_AUTH, authBody))
        // Trailing envelope field 3 = 10 observed on live Shield port 8987
        stream.write(byteArrayOf(0x18, 0x0A))
        repeat(100) {
            stream.write(ShieldMouseProto.keepAlivePacket())
        }
        val ackBody = ShieldProto.Writer().apply { int32(1, ShieldMouseProto.IME_CMD_ACK) }.toByteArray()
        stream.write(ShieldMouseProto.packet(ShieldMouseProto.SERVICE_IME, ackBody))

        val inp = ByteArrayInputStream(stream.toByteArray())
        val (s1, b1) = ShieldMouseProto.readPacket(inp)
        assertEquals(ShieldMouseProto.SERVICE_AUTH, s1)
        val auth = ShieldMouseProto.parseAuth(b1)
        assertEquals(ShieldMouseProto.AUTH_ACCESS, auth.command)
        assertEquals(ShieldMouseProto.ACCESS_GRANTED, ShieldMouseProto.parseAccessLevel(auth.detail))

        val (s2, b2) = ShieldMouseProto.readPacket(inp)
        assertEquals(ShieldMouseProto.SERVICE_IME, s2)
        assertEquals(ShieldMouseProto.ImeEvent.Ack, ShieldMouseProto.parseImeMessage(b2))

        // Expired deadline must break out of empty keepalive loops instead of hanging handshake
        var timedOut = false
        try {
            ShieldMouseProto.readPacket(
                ByteArrayInputStream(ShieldMouseProto.keepAlivePacket()),
                deadlineMs = System.currentTimeMillis() - 1L,
            )
        } catch (_: IllegalStateException) {
            timedOut = true
        }
        assertTrue(timedOut)

        // 64-bit varint tag aliasing 8 (0x1_0000_0008L) must be rejected instead of truncated
        val badTag = byteArrayOf(0x88.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10, 0x01)
        var rejectedTag = false
        try {
            ShieldMouseProto.readPacket(ByteArrayInputStream(badTag))
        } catch (_: IllegalStateException) {
            rejectedTag = true
        }
        assertTrue(rejectedTag)
    }

    @Test
    fun shieldMousePacketsEncodeRangeMoveClickAndWheel() {
        val rangePkt = ShieldMouseProto.mousePacket(
            ShieldMouseProto.INPUT_RELATIVE,
            -127,
            127,
            request = ShieldMouseProto.MOUSE_SET_RANGE,
        )
        val (rangeSvc, rangeBody) = ShieldMouseProto.readPacket(ByteArrayInputStream(rangePkt))
        assertEquals(ShieldMouseProto.SERVICE_VIRTUAL_INPUT, rangeSvc)
        val rf = ShieldProto.parseFields(rangeBody)
        assertEquals(ShieldMouseProto.MOUSE_SET_RANGE.toLong(), rf.first { it.number == 1 }.varint)
        assertEquals(ShieldMouseProto.ACCESSORY_MOUSE.toLong(), rf.first { it.number == 2 }.varint)
        assertEquals(ShieldMouseProto.INPUT_RELATIVE.toLong(), rf.first { it.number == 4 }.varint)
        // ZigZag(-127)=253 -> fd 01; ZigZag(127)=254 -> fe 01
        assertArrayEquals(
            byteArrayOf(0xFD.toByte(), 0x01, 0xFE.toByte(), 0x01),
            rf.first { it.number == 6 }.bytes,
        )

        val movePkt = ShieldMouseProto.mousePacket(ShieldMouseProto.INPUT_RELATIVE, 12, -5)
        val (moveSvc, moveBody) = ShieldMouseProto.readPacket(ByteArrayInputStream(movePkt))
        assertEquals(ShieldMouseProto.SERVICE_VIRTUAL_INPUT, moveSvc)
        val mf = ShieldProto.parseFields(moveBody)
        assertEquals(ShieldMouseProto.MOUSE_COMMAND.toLong(), mf.first { it.number == 1 }.varint)
        assertEquals(ShieldMouseProto.ACCESSORY_MOUSE.toLong(), mf.first { it.number == 2 }.varint)
        assertEquals(ShieldMouseProto.INPUT_RELATIVE.toLong(), mf.first { it.number == 4 }.varint)
        // ZigZag(12)=24 (0x18), ZigZag(-5)=9 (0x09)
        assertArrayEquals(byteArrayOf(0x18, 0x09), mf.first { it.number == 6 }.bytes)

        val clickPkt = ShieldMouseProto.mousePacket(
            ShieldMouseProto.INPUT_BUTTON,
            ShieldMouseProto.BTN_LEFT,
            state = ShieldMouseProto.STATE_DOWN,
        )
        val (_, clickBody) = ShieldMouseProto.readPacket(ByteArrayInputStream(clickPkt))
        val cf = ShieldProto.parseFields(clickBody)
        assertEquals(ShieldMouseProto.INPUT_BUTTON.toLong(), cf.first { it.number == 4 }.varint)
        assertEquals(ShieldMouseProto.STATE_DOWN.toLong(), cf.first { it.number == 5 }.varint)
    }

    @Test
    fun discoveryClassifiesShieldVsGenericAndroidTv() {
        assertTrue(ShieldDiscovery.classifyAsShield("SHIELD", "SHIELD", hasShieldPort = false))
        assertTrue(ShieldDiscovery.classifyAsShield("Living Room TV", "Living Room TV", hasShieldPort = true))
        assertFalse(ShieldDiscovery.classifyAsShield("Google TV Streamer", "Google TV Streamer", hasShieldPort = false))
        assertFalse(ShieldDiscovery.classifyAsShield("BRAVIA 4K UR3", "BRAVIA 4K UR3", hasShieldPort = false))
        assertFalse(ShieldDiscovery.classifyAsShield("onn. 4K Pro", "onn. 4K Pro", hasShieldPort = false))
    }

    @Test
    fun genericAndroidTvCatalogHasValidAppLinksAndNoNvidiaApps() {
        val apps = ShieldAdbClient.ANDROID_TV_APPLINK_APPS
        assertTrue(apps.isNotEmpty())
        for (app in apps) {
            assertFalse("Generic Android TV catalog must not include NVIDIA-only app ${app.id}", app.id.startsWith("com.nvidia."))
            assertNotNull("Missing native app link for ${app.id}", ShieldAdbClient.PACKAGE_TO_APPLINK[app.id])
        }
        val inputFrame = ShieldProto.remoteKeyInject(ShieldProto.KEYCODE_TV_INPUT)
        val inner = ShieldProto.parseFields(ShieldProto.parseFields(inputFrame).first { it.number == 10 }.bytes)
        assertEquals(178L, inner.first { it.number == 1 }.varint)
    }

    @Test
    fun shieldKeyboardLogicStreamsEndsImmediatelyAndCoalescesMidSentenceEdits() {
        val append = ShieldKeyboardLogic.computeEdit("hello", "hello ")
        assertEquals(ShieldKeyboardLogic.TextEdit(deletes = 0, inserts = " ", shouldCoalesce = false), append)

        val bksp = ShieldKeyboardLogic.computeEdit("hello", "hell")
        assertEquals(ShieldKeyboardLogic.TextEdit(deletes = 1, inserts = "", shouldCoalesce = false), bksp)

        val midInsert = ShieldKeyboardLogic.computeEdit("hello world", "hello my world")
        assertEquals(ShieldKeyboardLogic.TextEdit(deletes = 5, inserts = "my world", shouldCoalesce = true), midInsert)

        val midDelete = ShieldKeyboardLogic.computeEdit("hello world", "helo world")
        assertEquals(ShieldKeyboardLogic.TextEdit(deletes = 8, inserts = "o world", shouldCoalesce = true), midDelete)

        assertTrue(ShieldKeyboardLogic.computeEdit("same", "same").isNoOp)

        // Reconciling against the TV's actual echoed text heals prior drift instead of corrupting
        val healed = ShieldKeyboardLogic.reconcileWithServer(
            serverText = "hello worldd",
            targetText = "hello big world",
            fallbackDeletes = 5,
            fallbackInserts = "big world",
        )
        assertEquals(ShieldKeyboardLogic.TextEdit(deletes = 6, inserts = "big world", shouldCoalesce = true), healed)

        // When serverText is unavailable (e.g. non-echoing YouTube), falls back cleanly to local diff
        val fallback = ShieldKeyboardLogic.reconcileWithServer(
            serverText = null,
            targetText = "hello big world",
            fallbackDeletes = 5,
            fallbackInserts = "big world",
        )
        assertEquals(ShieldKeyboardLogic.TextEdit(deletes = 5, inserts = "big world", shouldCoalesce = true), fallback)
    }

    @Test
    fun parseImeShowRequestExtractsImeCounterAndHandlesEmptyStatusAndAppSwitch() {
        // msg 22 with RemoteAppInfo (field 1) + RemoteTextFieldStatus (field 2)
        val showWithAppInfo = ShieldProto.Writer().apply {
            msg(22) {
                msg(1) { int32(1, 9) }
                msg(2) {
                    int32(1, 2)
                    string(2, "matrix")
                    int32(3, 6)
                    int32(4, 6)
                }
            }
        }.toByteArray()
        assertEquals(
            ShieldProto.IncomingRemote.ImeState(fieldCounter = 2, value = "matrix", start = 6, end = 6, imeCounter = 9),
            ShieldProto.parseRemote(showWithAppInfo),
        )

        // msg 22 with omitted/default proto3 RemoteTextFieldStatus is STILL an active show request
        val emptyShow = ShieldProto.Writer().apply {
            msg(22) {
                msg(1) { int32(1, 9) }
            }
        }.toByteArray()
        assertEquals(
            ShieldProto.IncomingRemote.ImeState(fieldCounter = 0, value = "", start = 0, end = 0, imeCounter = 9),
            ShieldProto.parseRemote(emptyShow),
        )

        // msg 20 without field 2 (app switch / bare keypress ping) -> hasStatus = false
        val appSwitch = ShieldProto.Writer().apply {
            msg(20) {
                msg(1) {
                    int32(1, 12)
                    string(12, "org.xbmc.kodi")
                }
            }
        }.toByteArray()
        val parsed = ShieldProto.parseRemote(appSwitch) as ShieldProto.IncomingRemote.ImeKeyInject
        assertEquals(12, parsed.imeCounter)
        assertEquals("org.xbmc.kodi", parsed.currentApp)
        assertFalse(parsed.hasStatus)

        // Real NVIDIA Shield field 22 wire frame: field 1 is a varint flag `08 01` (wire type 0),
        // NOT a RemoteAppInfo submessage; imeCounter MUST remain null so the real counter is never
        // overwritten with 1.
        val shieldCapturedField22 = byteArrayOf(
            0xb2.toByte(), 0x01, 0x17, 0x08, 0x01, 0x12, 0x13, 0x08, 0x4a, 0x12, 0x01, 0x68,
            0x18, 0x01, 0x20, 0x01, 0x28, 0x01, 0x32, 0x06, 0x53, 0x65, 0x61, 0x72, 0x63, 0x68,
        )
        assertEquals(
            ShieldProto.IncomingRemote.ImeState(
                fieldCounter = 74,
                value = "h",
                start = 1,
                end = 1,
                imeCounter = null,
            ),
            ShieldProto.parseRemote(shieldCapturedField22),
        )

        // RemoteImeBatchEdit omits proto3 default zero counters and empty value on range deletes
        val batchZero = ShieldProto.remoteImeBatchEdit(0, 0, 1, 1, "h")
        val batchFields = ShieldProto.parseFields(ShieldProto.parseFields(batchZero).first { it.number == 21 }.bytes)
        assertFalse(batchFields.any { it.number == 1 })
        assertFalse(batchFields.any { it.number == 2 })
        assertTrue(batchFields.any { it.number == 3 })

        val rangeDelete = ShieldProto.remoteImeBatchEdit(imeCounter = 21, fieldCounter = 95, start = 2, end = 5, value = "")
        val delOuter = ShieldProto.parseFields(ShieldProto.parseFields(rangeDelete).first { it.number == 21 }.bytes)
        assertEquals(21L, delOuter.first { it.number == 1 }.varint)
        assertEquals(95L, delOuter.first { it.number == 2 }.varint)
        val editInfo = ShieldProto.parseFields(delOuter.first { it.number == 3 }.bytes)
        val imeObj = ShieldProto.parseFields(editInfo.first { it.number == 2 }.bytes)
        assertEquals(2L, imeObj.first { it.number == 1 }.varint)
        assertEquals(5L, imeObj.first { it.number == 2 }.varint)
        assertFalse(imeObj.any { it.number == 3 })
    }

    @Test
    fun shieldCompanionServiceImePacketsMatchCapturedWireBytes() {
        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

        assertEquals("08ec07120708011201611801", ShieldMouseProto.imeCommitTextPacket("a").toHex())
        assertEquals("08ec07120d08081205616263646532020a0a", ShieldMouseProto.imeSetTextPacket("abcde", 5, 5).toHex())
        assertEquals("08ec0712020806", ShieldMouseProto.imeQueryStatePacket().toHex())
        assertEquals("08e9071209081410012001320138", ShieldMouseProto.submitKeyPacket().toHex())

        // Idle Home screen SERVICE_IME cmd=7 carries only locale (field 4) + packageName (field 8)
        val idleBody = ShieldProto.Writer().apply {
            int32(1, ShieldMouseProto.IME_CMD_STATE)
            msg(4) {
                string(4, "en_US")
                string(8, "com.google.android.tvlauncher")
            }
        }.toByteArray()
        assertEquals(
            ShieldMouseProto.ImeEvent.Inactive("com.google.android.tvlauncher"),
            ShieldMouseProto.parseImeMessage(idleBody),
        )

        // Focused text box SERVICE_IME cmd=7 includes active EditorInfo inputType (field 1 != 0)
        val activeBody = ShieldProto.Writer().apply {
            int32(1, ShieldMouseProto.IME_CMD_STATE)
            string(2, "dune")
            msg(4) {
                int32(1, 1) // TYPE_CLASS_TEXT
                string(4, "en_US")
                string(8, "com.google.android.youtube.tv")
            }
        }.toByteArray()
        assertEquals(
            ShieldMouseProto.ImeEvent.Show(text = "dune", packageName = "com.google.android.youtube.tv"),
            ShieldMouseProto.parseImeMessage(activeBody),
        )

        // Ack cmd=3
        val ackBody = ShieldProto.Writer().apply { int32(1, ShieldMouseProto.IME_CMD_ACK) }.toByteArray()
        assertEquals(ShieldMouseProto.ImeEvent.Ack, ShieldMouseProto.parseImeMessage(ackBody))

        // Text sync cmd=8
        val syncBody = ShieldProto.Writer().apply {
            int32(1, ShieldMouseProto.IME_CMD_SET_TEXT)
            string(2, "interstellar")
        }.toByteArray()
        assertEquals(
            ShieldMouseProto.ImeEvent.TextUpdate("interstellar"),
            ShieldMouseProto.parseImeMessage(syncBody),
        )
    }

    @Test
    fun featuresNoImeOmitsImeBitWhilePreservingAllControlFeatures() {
        val frame = ShieldProto.remoteConfigure(
            model = "Pixel",
            vendor = "Google",
            packageName = "com.nic.lgpower",
            appVersion = "1.0",
            features = ShieldProto.FEATURES_NO_IME,
        )
        val parsed = ShieldProto.parseRemote(frame) as ShieldProto.IncomingRemote.Configure
        assertEquals(0, parsed.features and ShieldProto.FEATURE_IME)
        assertEquals(
            ShieldProto.FEATURE_PING or
                ShieldProto.FEATURE_KEY or
                ShieldProto.FEATURE_VOICE or
                ShieldProto.FEATURE_POWER or
                ShieldProto.FEATURE_VOLUME or
                ShieldProto.FEATURE_APP_LINK,
            parsed.features,
        )
    }

    @Test
    fun remoteVoicePayloadEncodesRawPcmBytesDirectlyInField31() {
        val pcm = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)
        val frame = ShieldProto.remoteVoicePayload(sessionId = 1, samples = pcm)
        val fields = ShieldProto.parseFields(frame)
        assertEquals(1, fields.size)
        assertEquals(31, fields[0].number)
        assertEquals(2, fields[0].wireType)
        assertArrayEquals(pcm, fields[0].bytes)

        val begin = ShieldProto.parseRemote(ShieldProto.remoteVoiceBegin(7)) as ShieldProto.IncomingRemote.VoiceBegin
        assertEquals(7, begin.sessionId)
        val end = ShieldProto.parseRemote(ShieldProto.remoteVoiceEnd(7)) as ShieldProto.IncomingRemote.VoiceEnd
        assertEquals(7, end.sessionId)

        // Server -> Client sends RemoteVoiceEnd in field 31 when the TV finishes listening.
        val serverVoiceEnd = ShieldProto.Writer().apply {
            msg(31) { int32(1, 7) }
        }.toByteArray()
        val parsedServerEnd = ShieldProto.parseRemote(serverVoiceEnd) as ShieldProto.IncomingRemote.VoiceEnd
        assertEquals(7, parsedServerEnd.sessionId)
    }

    @Test
    fun kodiForegroundTranslationBypassesVirtualRemoteGamepadMap() {
        // When Kodi is in foreground, OK -> ENTER (OSD/Select) and Back -> DEL (Back/Fullscreen/hold-Stop)
        assertEquals(
            ShieldProto.KEYCODE_ENTER,
            ShieldProto.translateKeyCodeForForegroundApp(ShieldProto.KEYCODE_DPAD_CENTER, "org.xbmc.kodi"),
        )
        assertEquals(
            ShieldProto.KEYCODE_DEL,
            ShieldProto.translateKeyCodeForForegroundApp(ShieldProto.KEYCODE_BACK, "org.xbmc.kodi", imeFieldActive = false),
        )
        // If Android's IME overlay is open over Kodi, Back stays KEYCODE_BACK so it dismisses the keyboard
        assertEquals(
            ShieldProto.KEYCODE_BACK,
            ShieldProto.translateKeyCodeForForegroundApp(ShieldProto.KEYCODE_BACK, "org.xbmc.kodi", imeFieldActive = true),
        )
        // Kodi forks are matched too; D-pad directions remain untouched
        assertEquals(
            ShieldProto.KEYCODE_ENTER,
            ShieldProto.translateKeyCodeForForegroundApp(ShieldProto.KEYCODE_DPAD_CENTER, "net.kodinerds.maven.kodi"),
        )
        assertEquals(
            ShieldProto.KEYCODE_DPAD_UP,
            ShieldProto.translateKeyCodeForForegroundApp(ShieldProto.KEYCODE_DPAD_UP, "org.xbmc.kodi"),
        )
        // Non-Kodi Android TV apps keep standard DPAD_CENTER and BACK
        assertEquals(
            ShieldProto.KEYCODE_DPAD_CENTER,
            ShieldProto.translateKeyCodeForForegroundApp(ShieldProto.KEYCODE_DPAD_CENTER, "com.google.android.youtube.tv"),
        )
        assertEquals(
            ShieldProto.KEYCODE_BACK,
            ShieldProto.translateKeyCodeForForegroundApp(ShieldProto.KEYCODE_BACK, "com.google.android.tvlauncher"),
        )
    }
}
