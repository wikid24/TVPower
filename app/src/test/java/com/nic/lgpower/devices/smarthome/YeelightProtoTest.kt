package com.nic.lgpower.devices.smarthome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class YeelightProtoTest {

    @Test
    fun parseDiscoveryPacket_parsesFullColorBulbWithBase64Name() {
        val encodedName = Base64.getEncoder().encodeToString("Living Room Lamp".toByteArray(StandardCharsets.UTF_8))
        val packet = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Cache-Control: max-age=3600\r\n")
            append("Location: yeelight://192.168.1.42:55443\r\n")
            append("id: 0x0000000007e3c4a1\r\n")
            append("model: color\r\n")
            append("fw_ver: 65\r\n")
            append("support: get_prop set_default set_power toggle set_bright set_ct_abx set_rgb set_scene\r\n")
            append("power: on\r\n")
            append("bright: 72\r\n")
            append("color_mode: 2\r\n")
            append("ct: 3200\r\n")
            append("rgb: 16744192\r\n")
            append("name: $encodedName\r\n")
        }

        val discovered = YeelightProto.parseDiscoveryPacket(packet)
        assertNotNull(discovered)
        val dev = discovered!!.device
        assertEquals("yeelight:0x0000000007e3c4a1", dev.id)
        assertEquals("Living Room Lamp", dev.name)
        assertEquals(YeelightProto.DRIVER_ID, dev.driverId)
        assertEquals(SmartDeviceKind.LIGHT, dev.kind)
        assertEquals("192.168.1.42", dev.host)
        assertEquals(55443, dev.port)
        assertEquals("color", dev.model)
        assertTrue(dev.supports(SmartCapability.POWER))
        assertTrue(dev.supports(SmartCapability.BRIGHTNESS))
        assertTrue(dev.supports(SmartCapability.COLOR_TEMP))
        assertTrue(dev.supports(SmartCapability.COLOR_RGB))

        val state = discovered.initialState!!
        assertTrue(state.online)
        assertTrue(state.isOn)
        assertEquals(72, state.brightness)
        assertEquals(3200, state.colorTemp)
        assertEquals(16744192, state.rgb)
        assertEquals(SmartDeviceState.COLOR_MODE_CT, state.colorMode)
    }

    @Test
    fun parseDiscoveryPacket_fallsBackToFriendlyModelNameAndCapabilities() {
        val packet =
            "HTTP/1.1 200 OK\r\n" +
                "Location: yeelight://10.0.0.15:55443\r\n" +
                "id: 0xabc123\r\n" +
                "model: strip1\r\n" +
                "support: get_prop set_power toggle set_bright\r\n" +
                "power: off\r\n" +
                "bright: 50\r\n" +
                "name: \r\n"

        val discovered = YeelightProto.parseDiscoveryPacket(packet)
        assertNotNull(discovered)
        assertEquals("Yeelight Strip (15)", discovered!!.device.name)
        assertTrue(discovered.device.supports(SmartCapability.POWER))
        assertTrue(discovered.device.supports(SmartCapability.BRIGHTNESS))
        assertFalse(discovered.device.supports(SmartCapability.COLOR_TEMP))
        assertFalse(discovered.device.supports(SmartCapability.COLOR_RGB))
        assertFalse(discovered.initialState!!.isOn)
    }

    @Test
    fun parseDiscoveryPacket_rejectsPublicWanHost() {
        val packet =
            "HTTP/1.1 200 OK\r\n" +
                "Location: yeelight://8.8.8.8:55443\r\n" +
                "id: 0xbad\r\n" +
                "model: color\r\n"
        assertNull(YeelightProto.parseDiscoveryPacket(packet))
        assertFalse(YeelightProto.isPrivateIpv4("8.8.8.8"))
        assertTrue(YeelightProto.isPrivateIpv4("192.168.1.55"))
        assertTrue(YeelightProto.isPrivateIpv4("10.12.0.5"))
        assertTrue(YeelightProto.isPrivateIpv4("172.16.0.8"))
        assertFalse(YeelightProto.isPrivateIpv4("172.32.0.8"))
    }

    @Test
    fun buildCommandJson_formatsAndClampsParameters() {
        val powerLines = YeelightProto.buildCommandJson(1, SmartCommand.SetPower(true, 250))
        assertEquals(1, powerLines.size)
        assertTrue(powerLines[0].endsWith("\r\n"))
        val powerJson = JSONObject(powerLines[0].trim())
        assertEquals("set_power", powerJson.getString("method"))
        assertEquals("on", powerJson.getJSONArray("params").getString(0))

        // Brightness clamps 0 -> 1 and 150 -> 100
        val minBright = JSONObject(YeelightProto.buildCommandJson(2, SmartCommand.SetBrightness(0))[0].trim())
        assertEquals(1, minBright.getJSONArray("params").getInt(0))
        val maxBright = JSONObject(YeelightProto.buildCommandJson(3, SmartCommand.SetBrightness(150))[0].trim())
        assertEquals(100, maxBright.getJSONArray("params").getInt(0))

        // Color temp clamps to 1700..6500
        val lowCt = JSONObject(YeelightProto.buildCommandJson(4, SmartCommand.SetColorTemp(900))[0].trim())
        assertEquals(1700, lowCt.getJSONArray("params").getInt(0))
        val highCt = JSONObject(YeelightProto.buildCommandJson(5, SmartCommand.SetColorTemp(9000))[0].trim())
        assertEquals(6500, highCt.getJSONArray("params").getInt(0))

        // Scene uses single atomic set_scene for CT-capable bulbs
        val ctBulb = SmartDevice(
            id = "yeelight:1",
            name = "Desk",
            driverId = YeelightProto.DRIVER_ID,
            host = "192.168.1.20",
            port = 55443,
            capabilities = setOf(SmartCapability.POWER, SmartCapability.BRIGHTNESS, SmartCapability.COLOR_TEMP),
        )
        val sceneLines = YeelightProto.buildCommandJson(6, SmartCommand.ApplyScene(SmartScene.QUICK_PRESETS[2]), ctBulb)
        assertEquals(1, sceneLines.size)
        val sceneJson = JSONObject(sceneLines[0].trim())
        assertEquals("set_scene", sceneJson.getString("method"))
        assertEquals("ct", sceneJson.getJSONArray("params").getString(0))
        assertEquals(2200, sceneJson.getJSONArray("params").getInt(1))
        assertEquals(15, sceneJson.getJSONArray("params").getInt(2))

        // Mono bulb without CT falls back to set_power + set_bright
        val monoBulb = ctBulb.copy(capabilities = setOf(SmartCapability.POWER, SmartCapability.BRIGHTNESS))
        val monoLines = YeelightProto.buildCommandJson(7, SmartCommand.ApplyScene(SmartScene.QUICK_PRESETS[2]), monoBulb)
        assertEquals(2, monoLines.size)
        assertEquals("set_power", JSONObject(monoLines[0].trim()).getString("method"))
        assertEquals("set_bright", JSONObject(monoLines[1].trim()).getString("method"))
    }

    @Test
    fun parseGetPropResponse_andSuccessDetection() {
        val line = """{"id":10,"result":["on","65","4100","16711680","1",""]}"""
        val state = YeelightProto.parseGetPropResponse(line)
        assertNotNull(state)
        assertTrue(state!!.online)
        assertTrue(state.isOn)
        assertEquals(65, state.brightness)
        assertEquals(4100, state.colorTemp)
        assertEquals(0xFF0000, state.rgb)
        assertEquals(SmartDeviceState.COLOR_MODE_RGB, state.colorMode)

        assertTrue(YeelightProto.isSuccessResponse("""{"id":1,"result":["ok"]}"""))
        assertFalse(YeelightProto.isSuccessResponse("""{"id":1,"error":{"code":-5000,"message":"general error"}}"""))
        assertFalse(YeelightProto.isSuccessResponse("not json"))
    }
}
