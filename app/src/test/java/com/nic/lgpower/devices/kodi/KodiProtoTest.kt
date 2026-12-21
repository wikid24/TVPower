package com.nic.lgpower.devices.kodi

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KodiProtoTest {

    @Test
    fun `parseEndpoint supports host and host colon port and rejects public IPs`() {
        val defaultPort = KodiProto.parseEndpoint("192.168.1.50")
        assertNotNull(defaultPort)
        assertEquals("192.168.1.50", defaultPort!!.host)
        assertEquals(8080, defaultPort.port)
        assertEquals("http://192.168.1.50:8080/jsonrpc", KodiProto.jsonRpcUrl(defaultPort))

        val customPort = KodiProto.parseEndpoint(" 10.0.0.15:8088 ")
        assertNotNull(customPort)
        assertEquals("10.0.0.15", customPort!!.host)
        assertEquals(8088, customPort.port)

        // Reject invalid ports and non-LAN public hosts
        assertNull(KodiProto.parseEndpoint("192.168.1.50:99999"))
        assertNull(KodiProto.parseEndpoint("8.8.8.8:8080"))
        assertNull(KodiProto.parseEndpoint(""))
    }

    @Test
    fun `basicAuthHeader encodes credentials and skips blank credentials`() {
        assertNull(KodiProto.basicAuthHeader(""))
        assertNull(KodiProto.basicAuthHeader("   "))
        assertEquals("Basic a29kaTpzZWNyZXQ=", KodiProto.basicAuthHeader("kodi:secret"))
        assertEquals("Basic a29kaTo=", KodiProto.basicAuthHeader("kodi"))
    }

    @Test
    fun `JSON-RPC 2_0 builders and response parsers handle ping, volume, player, and add-ons`() {
        assertTrue(KodiProto.isPong("""{"id":1,"jsonrpc":"2.0","result":"pong"}"""))
        assertFalse(KodiProto.isPong("""{"id":1,"jsonrpc":"2.0","error":{"code":-32600}}"""))

        val volReq = JSONObject(KodiProto.setVolumeJson(150))
        assertEquals("Application.SetVolume", volReq.getString("method"))
        assertEquals(100, volReq.getJSONObject("params").getInt("volume"))

        val audio = KodiProto.parseAudioState("""{"id":1,"jsonrpc":"2.0","result":{"volume":64,"muted":true}}""")
        assertNotNull(audio)
        assertEquals(64, audio!!.volume)
        assertTrue(audio.muted)

        assertEquals(1, KodiProto.parseActivePlayerId("""{"id":1,"jsonrpc":"2.0","result":[{"playerid":1,"type":"video"}]}"""))
        assertNull(KodiProto.parseActivePlayerId("""{"id":1,"jsonrpc":"2.0","result":[]}"""))

        val ep = KodiProto.Endpoint("192.168.1.50", 8080)
        val addons = KodiProto.parseAddons(
            """{"id":1,"jsonrpc":"2.0","result":{"addons":[{"addonid":"plugin.video.youtube","name":"YouTube","thumbnail":"image://%2faddons%2fyt%2ficon.png/"},{"addonid":"plugin.audio.radio","name":"Radio"}]}}""",
            endpoint = ep,
        )
        assertEquals(2, addons.size)
        assertEquals("Radio", addons[0].title)
        assertNull(addons[0].iconUrl)
        assertEquals("YouTube", addons[1].title)
        assertEquals("plugin.video.youtube", addons[1].id)
        assertTrue(addons[1].iconUrl!!.startsWith("http://192.168.1.50:8080/image/"))
        assertTrue(addons[1].iconUrl!!.contains("icon.png"))
    }

    @Test
    fun `discovery helpers parse SSDP Kodi headers, Basic Auth realms, and formatted addresses`() {
        assertEquals("192.168.1.50", KodiProto.formatAddress("192.168.1.50", 8080))
        assertEquals("192.168.1.50:8081", KodiProto.formatAddress("192.168.1.50", 8081))

        assertEquals("Kodi", KodiProto.parseBasicAuthRealm("""Basic realm="Kodi""""))
        assertEquals("Living Room", KodiProto.parseBasicAuthRealm("""Basic realm="Living Room""""))
        assertNull(KodiProto.parseBasicAuthRealm("""Digest realm="Router""""))
        assertNull(KodiProto.parseBasicAuthRealm(null))

        val ssdp = "HTTP/1.1 200 OK\r\nSERVER: Linux/5.15 UPnP/1.0 Kodi/21.0\r\nLOCATION: http://192.168.1.60:1650/desc.xml\r\n"
        assertEquals("192.168.1.60", KodiProto.parseSsdpKodiHost(ssdp))
        assertNull(KodiProto.parseSsdpKodiHost("HTTP/1.1 200 OK\r\nSERVER: Roku/12.0\r\nLOCATION: http://192.168.1.61:8060/\r\n"))
    }

    @Test
    fun `stop and executeAction JSON-RPC builders encode player stop, subtitles, and audio track`() {
        val stop = JSONObject(KodiProto.playerStopJson(1))
        assertEquals("Player.Stop", stop.getString("method"))
        assertEquals(1, stop.getJSONObject("params").getInt("playerid"))

        val subs = JSONObject(KodiProto.executeActionJson("nextsubtitle"))
        assertEquals("Input.ExecuteAction", subs.getString("method"))
        assertEquals("nextsubtitle", subs.getJSONObject("params").getString("action"))
    }
}
