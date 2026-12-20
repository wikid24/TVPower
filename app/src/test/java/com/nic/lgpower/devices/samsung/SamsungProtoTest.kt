package com.nic.lgpower.devices.samsung

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungProtoTest {

    @Test
    fun remoteUrl_secureWithToken_encodesNameAndIncludesToken() {
        val url = SamsungProto.remoteUrl(
            ip = "192.168.1.55",
            clientName = "TV Power",
            token = "12345678",
            secure = true,
        )
        assertEquals(
            "wss://192.168.1.55:8002/api/v2/channels/samsung.remote.control?name=VFYgUG93ZXI=&token=12345678",
            url,
        )
    }

    @Test
    fun remoteUrl_insecureLegacy_omitsTokenAndUsesPort8001() {
        val url = SamsungProto.remoteUrl(
            ip = "192.168.1.55",
            clientName = "TV Power",
            token = "99999999",
            secure = false,
        )
        assertEquals(
            "ws://192.168.1.55:8001/api/v2/channels/samsung.remote.control?name=VFYgUG93ZXI=",
            url,
        )
    }

    @Test
    fun sendKeyJson_supportsClickPressAndRelease() {
        val click = JSONObject(SamsungProto.sendKeyJson(SamsungProto.KEY_VOLUP))
        assertEquals("ms.remote.control", click.getString("method"))
        val p1 = click.getJSONObject("params")
        assertEquals("Click", p1.getString("Cmd"))
        assertEquals("KEY_VOLUP", p1.getString("DataOfCmd"))
        assertEquals("SendRemoteKey", p1.getString("TypeOfRemote"))

        val press = JSONObject(SamsungProto.sendKeyJson(SamsungProto.KEY_POWER, "Press"))
        assertEquals("Press", press.getJSONObject("params").getString("Cmd"))

        val release = JSONObject(SamsungProto.sendKeyJson(SamsungProto.KEY_POWER, "Release"))
        assertEquals("Release", release.getJSONObject("params").getString("Cmd"))
    }

    @Test
    fun sendInputStringJson_encodesBase64AndEndFrame() {
        val obj = JSONObject(SamsungProto.sendInputStringJson("hello world"))
        assertEquals("ms.remote.control", obj.getString("method"))
        val params = obj.getJSONObject("params")
        assertEquals("aGVsbG8gd29ybGQ=", params.getString("Cmd"))
        assertEquals("base64", params.getString("DataOfCmd"))
        assertEquals("SendInputString", params.getString("TypeOfRemote"))

        val end = JSONObject(SamsungProto.sendInputEndJson())
        assertEquals("SendInputEnd", end.getJSONObject("params").getString("TypeOfRemote"))
    }

    @Test
    fun launchAppJson_andGetInstalledAppsJson() {
        val getApps = JSONObject(SamsungProto.getInstalledAppsJson())
        assertEquals("ms.channel.emit", getApps.getString("method"))
        assertEquals("ed.installedApp.get", getApps.getJSONObject("params").getString("event"))

        val launch = JSONObject(SamsungProto.launchAppJson("111299001912", "DEEP_LINK"))
        val data = launch.getJSONObject("params").getJSONObject("data")
        assertEquals("111299001912", data.getString("appId"))
        assertEquals("DEEP_LINK", data.getString("action_type"))
    }

    @Test
    fun parseDeviceInfo_modernFrameTvJson() {
        val sample = """
            {
              "device": {
                "FrameTVSupport": "true",
                "OS": "Tizen",
                "PowerState": "standby",
                "TokenAuthSupport": "true",
                "duid": "uuid:abc-123",
                "modelName": "QN55LS03BAFXZA",
                "name": "[TV] Living Room Frame",
                "type": "Samsung SmartTV",
                "wifiMac": "AA:BB:CC:DD:EE:FF"
              },
              "id": "uuid:abc-123",
              "isSupport": "{\"TokenAuthSupport\":\"true\",\"FrameTVSupport\":\"true\"}"
            }
        """.trimIndent()

        val info = SamsungProto.parseDeviceInfo(sample)
        assertNotNull(info)
        assertEquals("Living Room Frame", info!!.name)
        assertEquals("abc-123", info.udn)
        assertEquals("AA:BB:CC:DD:EE:FF", info.wifiMac)
        assertEquals("QN55LS03BAFXZA", info.modelName)
        assertTrue(info.tokenAuthSupport)
        assertTrue(info.frameTvSupport)
        assertTrue(info.isStandby)
    }

    @Test
    fun parseDeviceInfo_rejectsNonSamsungJson() {
        val nonSamsung = """{"device": {"name": "Router", "type": "Gateway"}}"""
        assertNull(SamsungProto.parseDeviceInfo(nonSamsung))
    }

    @Test
    fun parseIncomingEvent_handlesConnectAppsUnauthorizedTimeout() {
        val connected = SamsungProto.parseIncomingEvent(
            """{"event":"ms.channel.connect","data":{"token":"87654321"}}"""
        )
        assertEquals(SamsungProto.IncomingEvent.Connected("87654321"), connected)

        val apps = SamsungProto.parseIncomingEvent(
            """{"event":"ed.installedApp.get","data":{"data":[{"appId":"111299001912","name":"YouTube","app_type":2},{"appId":"org.tizen.browser","name":"Internet","app_type":4}]}}"""
        ) as SamsungProto.IncomingEvent.AppsList
        assertEquals(2, apps.apps.size)
        assertEquals("DEEP_LINK", apps.apps[0].actionType)
        assertEquals("NATIVE_LAUNCH", apps.apps[1].actionType)

        assertEquals(
            SamsungProto.IncomingEvent.Unauthorized,
            SamsungProto.parseIncomingEvent("""{"event":"ms.channel.unauthorized"}"""),
        )
        assertEquals(
            SamsungProto.IncomingEvent.Timeout,
            SamsungProto.parseIncomingEvent("""{"event":"ms.channel.timeOut"}"""),
        )
    }

    @Test
    fun mapKey_mapsCommonLogicalKeys() {
        assertEquals(SamsungProto.KEY_RETURN, SamsungProto.mapKey("BACK"))
        assertEquals(SamsungProto.KEY_FF, SamsungProto.mapKey("FASTFORWARD"))
        assertEquals(SamsungProto.KEY_AMBIENT, SamsungProto.mapKey("AMBIENT"))
        assertEquals(SamsungProto.KEY_SOURCE, SamsungProto.mapKey("SOURCE"))
        assertEquals("KEY_RED", SamsungProto.mapKey("RED"))
    }

    @Test
    fun buildSamsungIrPattern_hasSamsung32LeaderAnd68Elements() {
        val pattern = SamsungProto.SAMSUNG_IR_POWER_PATTERN
        assertEquals(68, pattern.size)
        assertEquals(4500, pattern[0])
        assertEquals(4500, pattern[1])
        // First bit of 0xE0E040BF is 1 -> 560us mark + 1690us space
        assertEquals(560, pattern[2])
        assertEquals(1690, pattern[3])
        // Bit 3 (0xE = 1110 -> 4th MSB is 0) -> 560us mark + 560us space
        assertEquals(560, pattern[8])
        assertEquals(560, pattern[9])
        // Check legacy 2016 non-token TV info parsing too
        val legacy = SamsungProto.parseDeviceInfo("""{"device":{"OS":"Tizen","name":"[TV] Bedroom","TokenAuthSupport":"false"}}""")
        assertNotNull(legacy)
        assertFalse(legacy!!.tokenAuthSupport)
    }
}
