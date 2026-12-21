package com.nic.lgpower.devices.sony

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SonyProtoTest {

    @Test
    fun `IRCC SOAP envelope wraps command code cleanly`() {
        val env = SonyProto.buildIrccEnvelope(SonyProto.IRCC_HOME)
        assertTrue(env.contains("<IRCCCode>${SonyProto.IRCC_HOME}</IRCCCode>"))
        assertTrue(env.contains("urn:schemas-sony-com:service:IRCC:1"))
        assertNotNull(SonyProto.digitIrcc(0))
        assertNotNull(SonyProto.digitIrcc(9))
        assertNull(SonyProto.digitIrcc(-1))
        assertNull(SonyProto.digitIrcc(10))
    }

    @Test
    fun `JSON-RPC builders and parsers handle power, volume, inputs, apps, and system info`() {
        val volReq = JSONObject(SonyProto.setAudioVolumeJson("35"))
        assertEquals("setAudioVolume", volReq.getString("method"))
        assertEquals("35", volReq.getJSONArray("params").getJSONObject(0).getString("volume"))

        assertEquals(true, SonyProto.parsePowerStatus("""{"result":[{"status":"active"}],"id":1}"""))
        assertEquals(false, SonyProto.parsePowerStatus("""{"result":[{"status":"standby"}],"id":1}"""))
        assertNull(SonyProto.parsePowerStatus("""{"error":[40005,"Display Is Turned off"],"id":1}"""))
        assertTrue(SonyProto.hasRpcError("""{"error":[7,"Illegal Argument"]}"""))
        assertFalse(SonyProto.hasRpcError("""{"result":[]}"""))

        val volState = SonyProto.parseVolumeState(
            """{"result":[[{"target":"headphone","volume":10,"mute":false},{"target":"speaker","volume":42,"mute":true}]]}"""
        )
        assertNotNull(volState)
        assertEquals(42, volState!!.volume)
        assertTrue(volState.muted)

        val inputs = SonyProto.parseExternalInputs(
            """{"result":[[{"uri":"extInput:hdmi?port=1","title":"HDMI 1","label":"Apple TV"},{"uri":"extInput:hdmi?port=2","title":"HDMI 2","label":""}]]}"""
        )
        assertEquals(2, inputs.size)
        assertEquals("extInput:hdmi?port=1", inputs[0].id)
        assertEquals("HDMI 1 (Apple TV)", inputs[0].label)
        assertEquals("HDMI 2", inputs[1].label)

        val apps = SonyProto.parseApplications(
            """{"result":[[{"title":"YouTube","uri":"com.sony.dtv.yt","icon":"http://192.168.1.20/icon.png"},{"title":"Netflix","uri":"com.sony.dtv.nf"}]]}"""
        )
        assertEquals(2, apps.size)
        assertEquals("Netflix", apps[0].title)
        assertEquals("YouTube", apps[1].title)
        assertEquals("http://192.168.1.20/icon.png", apps[1].iconUrl)

        val sys = SonyProto.parseSystemInfo("""{"result":[{"model":"XR-65A80L","macAddr":"AA:BB:CC:DD:EE:FF","name":"Living Room Bravia"}]}""")
        assertNotNull(sys)
        assertEquals("Living Room Bravia", sys!!.name)
        assertEquals("AA:BB:CC:DD:EE:FF", sys.mac)

        assertEquals("192.168.1.44", SonyProto.parseSsdpLocationHost("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.44:52323/dmr.xml\r\n"))
    }
}
