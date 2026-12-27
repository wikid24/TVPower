package com.nic.lgpower.devices.jellyfin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinProtoTest {

    @Test
    fun parseEndpoint_supportsHttpHttpsAndDefaultPorts_rejectsPublic() {
        val plain = JellyfinProto.parseEndpoint("192.168.1.50")
        assertNotNull(plain)
        assertEquals("http://192.168.1.50:8096", plain!!.baseUrl())
        assertEquals("192.168.1.50", plain.formatted())

        val https = JellyfinProto.parseEndpoint("https://10.0.0.8:8920")
        assertNotNull(https)
        assertEquals("https://10.0.0.8:8920", https!!.baseUrl())
        assertEquals("https://10.0.0.8:8920", https.formatted())

        assertNull(JellyfinProto.parseEndpoint("https://example.com:8920"))
        assertNull(JellyfinProto.parseEndpoint("8.8.4.4:8096"))
    }

    @Test
    fun encodeDecodeAuth_roundTripsAndHandlesRawApiKey() {
        val cfg = JellyfinProto.AuthConfig(
            token = "abc123token",
            sessionId = "sess-9",
            clientLabel = "Living Room Shield (Android TV)",
            username = "alice",
        )
        val encoded = JellyfinProto.encodeAuth(cfg)
        assertEquals(cfg, JellyfinProto.decodeAuth(encoded))

        val rawKey = JellyfinProto.decodeAuth("0123456789abcdef0123456789abcdef")
        assertEquals("0123456789abcdef0123456789abcdef", rawKey.token)
        assertEquals("", rawKey.sessionId)
    }

    @Test
    fun authHeader_includesMediaBrowserFieldsAndTokenAndStripsInjectionChars() {
        val header = JellyfinProto.authHeader("tok-42")
        assertTrue(header.startsWith("MediaBrowser "))
        assertTrue(header.contains("""Client="TV Power""""))
        assertTrue(header.contains("""Token="tok-42""""))

        val injected = JellyfinProto.authHeader("tok\"evil\\r\nX-Injected: 1")
        assertTrue(injected.contains("""Token="tokevilrX-Injected:1""""))
    }

    @Test
    fun isValidSessionId_blocksPathTraversalAndControlChars() {
        assertTrue(JellyfinProto.isValidSessionId("a1b2c3d4_ef-99"))
        assertEquals(false, JellyfinProto.isValidSessionId(""))
        assertEquals(false, JellyfinProto.isValidSessionId("../System/Shutdown"))
        assertEquals(false, JellyfinProto.isValidSessionId("sess/../../admin"))
        assertEquals(false, JellyfinProto.isValidSessionId("sess?api_key=1"))
        assertEquals(false, JellyfinProto.isValidSessionId("sess#frag"))
    }

    @Test
    fun parseDiscoveryResponse_parsesUdpJsonAndPrefersSenderIpOverDockerBridge() {
        val json = """{"Address":"http://192.168.1.25:8096","Id":"srv-1","Name":"Home Jellyfin"}"""
        val srv = JellyfinProto.parseDiscoveryResponse(json, "192.168.1.25")
        assertNotNull(srv)
        assertEquals("Home Jellyfin", srv!!.name)
        assertEquals("192.168.1.25", srv.address)
        assertEquals("srv-1", srv.serverId)

        // Docker bridge mode reports 172.17.0.2:8096 in JSON, but senderIp is the reachable LAN host
        val dockerJson = """{"Address":"http://172.17.0.2:8096","Id":"srv-2","Name":"Docker Jellyfin"}"""
        val dockerSrv = JellyfinProto.parseDiscoveryResponse(dockerJson, "192.168.1.90")
        assertNotNull(dockerSrv)
        assertEquals("192.168.1.90", dockerSrv!!.address)
    }

    @Test
    fun parseSessions_filtersToControllableNonSelfSessions() {
        val json = """
            [
              {
                "Id": "self-1",
                "DeviceName": "Pixel 8",
                "Client": "TV Power",
                "SupportsRemoteControl": true
              },
              {
                "Id": "non-remote",
                "DeviceName": "Background Sync",
                "Client": "Webhook",
                "SupportsRemoteControl": false
              },
              {
                "Id": "shield-1",
                "DeviceName": "Living Room Shield",
                "Client": "Android TV",
                "UserName": "alice",
                "SupportsRemoteControl": true,
                "PlayState": { "VolumeLevel": 55, "IsMuted": false, "IsPaused": true },
                "NowPlayingItem": { "Name": "Interstellar" }
              }
            ]
        """.trimIndent()
        val sessions = JellyfinProto.parseSessions(json)
        assertEquals(1, sessions.size)
        val s = sessions.first()
        assertEquals("shield-1", s.id)
        assertEquals("Living Room Shield (Android TV)", s.displayLabel)
        assertEquals(55, s.volumeLevel)
        assertEquals(false, s.isMuted)
        assertEquals(true, s.isPaused)
        assertEquals("Interstellar", s.nowPlayingTitle)
    }

    @Test
    fun authHeader_supportsPerInstallDeviceIdAndSanitizesInjection() {
        val h = JellyfinProto.authHeader(
            token = "tok123",
            deviceId = "tvpower-android-1a2b3c4d",
            deviceName = "Pixel \"8\"\r\nEvil",
        )
        assertTrue(h.contains("DeviceId=\"tvpower-android-1a2b3c4d\""))
        assertTrue(h.contains("Device=\"Pixel 8Evil\""))
        assertTrue(h.contains("Token=\"tok123\""))
        assertTrue(!h.contains("\r"))
        assertTrue(!h.contains("\n"))
    }
}
