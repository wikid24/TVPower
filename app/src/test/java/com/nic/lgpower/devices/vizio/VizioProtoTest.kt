package com.nic.lgpower.devices.vizio

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VizioProtoTest {

    @Test
    fun `pairing start and complete JSON builders and parsers round-trip cleanly`() {
        val startReq = JSONObject(VizioProto.pairingStartJson("tvpower-abc", "TV Power"))
        assertEquals("tvpower-abc", startReq.getString("DEVICE_ID"))
        assertEquals("TV Power", startReq.getString("DEVICE_NAME"))

        val startResp = """{"STATUS":{"RESULT":"SUCCESS"},"ITEM":{"CHALLENGE_TYPE":1,"PAIRING_REQ_TOKEN":987654}}"""
        val challenge = VizioProto.parsePairingStart(startResp)
        assertNotNull(challenge)
        assertEquals(1, challenge!!.challengeType)
        assertEquals(987654L, challenge.reqToken)

        val completeReq = JSONObject(VizioProto.pairingCompleteJson("tvpower-abc", 1, 987654L, " 4829 "))
        assertEquals("4829", completeReq.getString("RESPONSE_VALUE"))
        assertEquals(987654L, completeReq.getLong("PAIRING_REQ_TOKEN"))

        val completeResp = """{"STATUS":{"RESULT":"SUCCESS"},"ITEM":{"AUTH_TOKEN":"Z2token=="}}"""
        assertEquals("Z2token==", VizioProto.parsePairingComplete(completeResp))

        val failResp = """{"STATUS":{"RESULT":"INVALID_PARAMETER"}}"""
        assertNull(VizioProto.parsePairingComplete(failResp))
    }

    @Test
    fun `key command, power mode, inputs, and app launch JSON behave accurately`() {
        val keyJson = JSONObject(VizioProto.keyCommandJson(VizioProto.KEY_VOL_UP))
        val firstKey = keyJson.getJSONArray("KEYLIST").getJSONObject(0)
        assertEquals(5, firstKey.getInt("CODESET"))
        assertEquals(1, firstKey.getInt("CODE"))
        assertEquals("KEYPRESS", firstKey.getString("ACTION"))

        assertEquals(48, VizioProto.digitKey(0)!!.code)
        assertEquals(57, VizioProto.digitKey(9)!!.code)
        assertNull(VizioProto.digitKey(10))

        assertEquals(true, VizioProto.parsePowerMode("""{"ITEMS":[{"VALUE":1}]}"""))
        assertEquals(false, VizioProto.parsePowerMode("""{"ITEMS":[{"VALUE":0}]}"""))
        assertNull(VizioProto.parsePowerMode("""{"ITEMS":[]}"""))

        val inputsJson = """
            {"ITEMS":[
                {"NAME":"HDMI-1","VALUE":{"NAME":"PS5"}},
                {"NAME":"HDMI-2","VALUE":{"NAME":"HDMI-2"}}
            ]}
        """
        val inputs = VizioProto.parseInputs(inputsJson)
        assertEquals(2, inputs.size)
        assertEquals("HDMI-1", inputs[0].id)
        assertEquals("HDMI-1 (PS5)", inputs[0].label)
        assertEquals("HDMI-2", inputs[1].label)

        val launch = JSONObject(VizioProto.launchAppJson("4:75")).getJSONObject("VALUE")
        assertEquals(4, launch.getInt("NAME_SPACE"))
        assertEquals("75", launch.getString("APP_ID"))
        assertTrue(launch.isNull("MESSAGE"))

        val switchJson = JSONObject(VizioProto.switchInputJson("HDMI-1", 12345L))
        assertEquals("MODIFY", switchJson.getString("REQUEST"))
        assertEquals("HDMI-1", switchJson.getString("VALUE"))
        assertEquals(12345L, switchJson.getLong("HASHVAL"))
        assertFalse(VizioProto.isStatusSuccess("""{"STATUS":{"RESULT":"BLOCKED"}}"""))
    }

    @Test
    fun `audio volume and dynamic picture or sound setting lists parse both element formats`() {
        val audioJson = """
            {"ITEMS":[
                {"CNAME":"volume","VALUE":32,"HASHVAL":111222},
                {"CNAME":"mute","VALUE":"On","HASHVAL":333444},
                {"CNAME":"speakers","VALUE":"Auto","HASHVAL":555666,"ELEMENTS":["Auto","On","Off"]}
            ]}
        """
        val vol = VizioProto.parseVolumeState(audioJson)
        assertNotNull(vol)
        assertEquals(32, vol!!.volume)
        assertTrue(vol.muted)
        assertEquals(111222L, vol.volumeHashVal)

        val speakers = VizioProto.parseSettingList(audioJson, targetCname = "speakers")
        assertNotNull(speakers)
        assertEquals("Auto", speakers!!.currentValue)
        assertEquals(555666L, speakers.hashVal)
        assertEquals(listOf("Auto", "On", "Off"), speakers.options.map { it.first })

        val picJson = """
            {"ITEMS":[{
                "CNAME":"picture_mode",
                "VALUE":"Calibrated Dark",
                "HASHVAL":777888,
                "ELEMENTS":[
                    {"CNAME":"vivid","NAME":"Vivid","VALUE":"Vivid"},
                    {"CNAME":"calibrated_dark","NAME":"Calibrated Dark","VALUE":"Calibrated Dark"},
                    {"CNAME":"game","NAME":"Game","VALUE":"Game"}
                ]
            }]}
        """
        val pic = VizioProto.parseSettingList(picJson, targetCname = "picture_mode")
        assertNotNull(pic)
        assertEquals("Calibrated Dark", pic!!.currentValue)
        assertEquals(777888L, pic.hashVal)
        assertEquals(listOf("Vivid", "Calibrated Dark", "Game"), pic.options.map { it.first })

        val modInt = JSONObject(VizioProto.modifyIntSettingJson(45, 111222L))
        assertEquals("MODIFY", modInt.getString("REQUEST"))
        assertEquals(45, modInt.getInt("VALUE"))
        assertEquals(111222L, modInt.getLong("HASHVAL"))
    }
}
