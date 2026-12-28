package com.nic.lgpower.devices.smarthome

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAssistantProtoTest {

    @Test
    fun parseEndpoint_acceptsLanFormatsAndRejectsPublicHosts() {
        val ep1 = HomeAssistantProto.parseEndpoint("192.168.1.50")
        assertNotNull(ep1)
        assertEquals("http", ep1!!.scheme)
        assertEquals("192.168.1.50", ep1.host)
        assertEquals(8123, ep1.port)
        assertEquals("http://192.168.1.50:8123", ep1.baseUrl)

        val ep2 = HomeAssistantProto.parseEndpoint("https://homeassistant.local:8443/")
        assertNotNull(ep2)
        assertEquals("https", ep2!!.scheme)
        assertEquals("homeassistant.local", ep2.host)
        assertEquals(8443, ep2.port)
        assertEquals("https://homeassistant.local:8443", ep2.baseUrl)

        val ep3 = HomeAssistantProto.parseEndpoint("10.0.0.15:8123")
        assertNotNull(ep3)
        assertEquals("10.0.0.15:8123", ep3!!.hostPort)

        val epV6 = HomeAssistantProto.parseEndpoint("[fd00::1]:8123")
        assertNotNull(epV6)
        assertEquals("http://[fd00::1]:8123", epV6!!.baseUrl)

        // Public hosts must be strictly rejected
        assertNull(HomeAssistantProto.parseEndpoint("https://example.com:8123"))
        assertNull(HomeAssistantProto.parseEndpoint("8.8.8.8:8123"))
        assertNull(HomeAssistantProto.parseEndpoint("ftp://192.168.1.50:8123"))
        assertNull(HomeAssistantProto.parseEndpoint(""))
    }

    @Test
    fun parseStatesArray_mapsLightsSwitchesPlugsCoversScenesAndSkipsSensors() {
        val ep = HomeAssistantProto.parseEndpoint("192.168.1.50:8123")!!
        val json = """
        [
          {
            "entity_id": "sensor.living_room_temperature",
            "state": "21.5",
            "attributes": { "friendly_name": "Living Room Temp" }
          },
          {
            "entity_id": "light.living_room_lamp",
            "state": "on",
            "attributes": {
              "friendly_name": "Living Room Lamp",
              "brightness": 128,
              "color_temp_kelvin": 3200,
              "min_color_temp_kelvin": 2200,
              "max_color_temp_kelvin": 6500,
              "rgb_color": [255, 160, 80],
              "color_mode": "color_temp",
              "supported_color_modes": ["color_temp", "rgb"]
            }
          },
          {
            "entity_id": "light.legacy_mired_bulb",
            "state": "off",
            "attributes": {
              "friendly_name": "Hallway Bulb",
              "min_mireds": 153,
              "max_mireds": 500,
              "supported_features": 3
            }
          },
          {
            "entity_id": "switch.tv_outlet",
            "state": "on",
            "attributes": {
              "friendly_name": "TV Plug",
              "device_class": "outlet"
            }
          },
          {
            "entity_id": "switch.porch_switch",
            "state": "unavailable",
            "attributes": {
              "friendly_name": "Porch Switch"
            }
          },
          {
            "entity_id": "cover.living_blinds",
            "state": "open",
            "attributes": {
              "friendly_name": "Living Blinds"
            }
          },
          {
            "entity_id": "scene.movie_time",
            "state": "2026-12-28T01:00:00+00:00",
            "attributes": {
              "friendly_name": "Movie Time"
            }
          }
        ]
        """.trimIndent()

        val parsed = HomeAssistantProto.parseStatesArray(json, ep, nowMs = 5000L)
        // Sensor skipped; 6 supported entities parsed and sorted by kind (lights -> blind -> plug -> switch -> scene)
        assertEquals(6, parsed.size)
        assertEquals("ha:light.legacy_mired_bulb", parsed[0].device.id)
        assertEquals("ha:light.living_room_lamp", parsed[1].device.id)
        assertEquals("ha:cover.living_blinds", parsed[2].device.id)
        assertEquals("ha:switch.tv_outlet", parsed[3].device.id)
        assertEquals("ha:switch.porch_switch", parsed[4].device.id)
        assertEquals("ha:scene.movie_time", parsed[5].device.id)

        // Verify full-featured light
        val lamp = parsed[1]
        assertEquals(SmartDeviceKind.LIGHT, lamp.device.kind)
        assertTrue(lamp.device.supports(SmartCapability.BRIGHTNESS))
        assertTrue(lamp.device.supports(SmartCapability.COLOR_TEMP))
        assertTrue(lamp.device.supports(SmartCapability.COLOR_RGB))
        assertEquals(2200, lamp.device.minColorTemp)
        assertEquals(6500, lamp.device.maxColorTemp)
        assertEquals("light.living_room_lamp", lamp.device.extra[HomeAssistantProto.EXTRA_ENTITY_ID])
        assertTrue(lamp.initialState!!.online)
        assertTrue(lamp.initialState.isOn)
        assertEquals(50, lamp.initialState.brightness)
        assertEquals(3200, lamp.initialState.colorTemp)
        assertEquals(0xFFA050, lamp.initialState.rgb)
        assertEquals(SmartDeviceState.COLOR_MODE_CT, lamp.initialState.colorMode)

        // Verify legacy mireds fallback
        val legacy = parsed[0]
        assertTrue(legacy.device.supports(SmartCapability.BRIGHTNESS))
        assertTrue(legacy.device.supports(SmartCapability.COLOR_TEMP))
        assertEquals(2000, legacy.device.minColorTemp)
        assertEquals(6535, legacy.device.maxColorTemp)
        assertTrue(legacy.initialState!!.online)
        assertFalse(legacy.initialState.isOn)

        // Verify blind, outlet -> PLUG, unavailable switch -> offline, scene -> SCENE
        assertEquals(SmartDeviceKind.BLIND, parsed[2].device.kind)
        assertTrue(parsed[2].initialState!!.isOn)
        assertEquals(SmartDeviceKind.PLUG, parsed[3].device.kind)
        assertFalse(parsed[4].initialState!!.online)
        assertEquals(SmartDeviceKind.SCENE, parsed[5].device.kind)
    }

    @Test
    fun parseEntityState_andServiceCalls_supportClimateCoverPositionAndFanSpeed() {
        val ep = HomeAssistantProto.parseEndpoint("192.168.1.50:8123")!!
        val json = """
        [
          {
            "entity_id": "climate.living_room",
            "state": "heat",
            "attributes": {
              "friendly_name": "Living Room Thermostat",
              "current_temperature": 68.5,
              "temperature": 71.0,
              "min_temp": 55,
              "max_temp": 85,
              "target_temp_step": 1.0,
              "hvac_modes": ["off", "heat", "cool", "auto"]
            }
          },
          {
            "entity_id": "cover.bedroom_shades",
            "state": "open",
            "attributes": {
              "friendly_name": "Bedroom Shades",
              "current_position": 65,
              "supported_features": 15
            }
          },
          {
            "entity_id": "fan.ceiling_fan",
            "state": "on",
            "attributes": {
              "friendly_name": "Ceiling Fan",
              "percentage": 50,
              "supported_features": 1
            }
          }
        ]
        """.trimIndent()

        val items = HomeAssistantProto.parseStatesArray(json, ep, nowMs = 9000L)
        assertEquals(3, items.size)

        // Climate (Fahrenheit auto-detected)
        val climate = items[0]
        assertEquals(SmartDeviceKind.CLIMATE, climate.device.kind)
        assertTrue(climate.device.supports(SmartCapability.CLIMATE))
        assertEquals("heat", climate.initialState!!.hvacMode)
        assertEquals(listOf("off", "heat", "cool", "auto"), climate.initialState.hvacModes)
        assertEquals(68.5f, climate.initialState.currentTemp!!, 0.01f)
        assertEquals(71.0f, climate.initialState.targetTemp!!, 0.01f)
        assertEquals("°F", climate.initialState.tempUnit)
        assertTrue(climate.initialState.isOn)

        val tempCall = HomeAssistantProto.buildServiceCall(climate.device, SmartCommand.SetClimateTemp(72.0f))!!
        assertEquals("climate", tempCall.domain)
        assertEquals("set_temperature", tempCall.service)
        assertEquals(72.0, JSONObject(tempCall.bodyJson).getDouble("temperature"), 0.01)

        val modeCall = HomeAssistantProto.buildServiceCall(climate.device, SmartCommand.SetHvacMode("cool"))!!
        assertEquals("set_hvac_mode", modeCall.service)
        assertEquals("cool", JSONObject(modeCall.bodyJson).getString("hvac_mode"))

        // Fan speed
        val fan = items[1]
        assertEquals(SmartDeviceKind.FAN, fan.device.kind)
        assertTrue(fan.device.supports(SmartCapability.FAN_SPEED))
        assertEquals(50, fan.initialState!!.position)
        val fanCall = HomeAssistantProto.buildServiceCall(fan.device, SmartCommand.SetPosition(75))!!
        assertEquals("fan", fanCall.domain)
        assertEquals("set_percentage", fanCall.service)
        assertEquals(75, JSONObject(fanCall.bodyJson).getInt("percentage"))

        // Cover position & stop
        val blind = items[2]
        assertEquals(SmartDeviceKind.BLIND, blind.device.kind)
        assertTrue(blind.device.supports(SmartCapability.POSITION))
        assertEquals(65, blind.initialState!!.position)
        val posCall = HomeAssistantProto.buildServiceCall(blind.device, SmartCommand.SetPosition(40))!!
        assertEquals("cover", posCall.domain)
        assertEquals("set_cover_position", posCall.service)
        assertEquals(40, JSONObject(posCall.bodyJson).getInt("position"))
        val stopCall = HomeAssistantProto.buildServiceCall(blind.device, SmartCommand.StopCover)!!
        assertEquals("stop_cover", stopCall.service)
    }

    @Test
    fun buildServiceCall_generatesValidHaPayloadsAcrossDomains() {
        val light = SmartDevice(
            id = "ha:light.desk",
            name = "Desk",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.LIGHT,
            host = "192.168.1.50",
            port = 8123,
            model = "light",
            capabilities = setOf(
                SmartCapability.POWER,
                SmartCapability.BRIGHTNESS,
                SmartCapability.COLOR_TEMP,
                SmartCapability.COLOR_RGB,
            ),
            minColorTemp = 2000,
            maxColorTemp = 6500,
            extra = mapOf(HomeAssistantProto.EXTRA_ENTITY_ID to "light.desk"),
        )

        val brightCall = HomeAssistantProto.buildServiceCall(light, SmartCommand.SetBrightness(75, 200))!!
        assertEquals("light", brightCall.domain)
        assertEquals("turn_on", brightCall.service)
        val brightJson = JSONObject(brightCall.bodyJson)
        assertEquals("light.desk", brightJson.getString("entity_id"))
        assertEquals(75, brightJson.getInt("brightness_pct"))

        // ApplyScene with both rgb and colorTemp must send rgb_color only (HA rejects both together)
        val rgbScene = SmartScene("s1", "Neon", powerOn = true, brightness = 60, colorTemp = 3000, rgb = 0x10B981)
        val sceneCall = HomeAssistantProto.buildServiceCall(light, SmartCommand.ApplyScene(rgbScene, 300))!!
        val sceneJson = JSONObject(sceneCall.bodyJson)
        assertEquals(60, sceneJson.getInt("brightness_pct"))
        assertTrue(sceneJson.has("rgb_color"))
        assertFalse(sceneJson.has("color_temp_kelvin"))
        val rgbArr = sceneJson.getJSONArray("rgb_color")
        assertEquals(0x10, rgbArr.getInt(0))
        assertEquals(0xB9, rgbArr.getInt(1))
        assertEquals(0x81, rgbArr.getInt(2))

        // Cover open/close
        val blind = light.copy(
            id = "ha:cover.shades",
            kind = SmartDeviceKind.BLIND,
            model = "cover",
            capabilities = setOf(SmartCapability.POWER),
            extra = mapOf(HomeAssistantProto.EXTRA_ENTITY_ID to "cover.shades"),
        )
        assertEquals("open_cover", HomeAssistantProto.buildServiceCall(blind, SmartCommand.SetPower(true))!!.service)
        assertEquals("close_cover", HomeAssistantProto.buildServiceCall(blind, SmartCommand.SetPower(false))!!.service)

        // Stateless scene: turn_on works, SetPower(false) is a clean null no-op
        val sceneDev = light.copy(
            id = "ha:scene.relax",
            kind = SmartDeviceKind.SCENE,
            model = "scene",
            capabilities = setOf(SmartCapability.POWER),
            extra = mapOf(HomeAssistantProto.EXTRA_ENTITY_ID to "scene.relax"),
        )
        assertEquals("turn_on", HomeAssistantProto.buildServiceCall(sceneDev, SmartCommand.SetPower(true))!!.service)
        assertNull(HomeAssistantProto.buildServiceCall(sceneDev, SmartCommand.SetPower(false)))
    }

    @Test
    fun hsToRgb24_andConfigParsingAndRegistryWork() {
        assertEquals(0xFF0000, HomeAssistantProto.hsToRgb24(0.0, 100.0))
        assertEquals(0x00FF00, HomeAssistantProto.hsToRgb24(120.0, 100.0))
        assertEquals(0x0000FF, HomeAssistantProto.hsToRgb24(240.0, 100.0))
        assertEquals(0xFFFFFF, HomeAssistantProto.hsToRgb24(180.0, 0.0))

        val ep = HomeAssistantProto.parseEndpoint("192.168.1.50:8123")!!
        val info = HomeAssistantProto.parseConfigInfo("""{"location_name":"My House","version":"2026.12.1"}""", ep)
        assertNotNull(info)
        assertEquals("My House", info!!.name)
        assertEquals("2026.12.1", info.version)

        // HomeAssistantDriver must be registered automatically alongside YeelightDriver
        assertEquals(HomeAssistantDriver, SmartDriverRegistry.byId(HomeAssistantProto.DRIVER_ID))
    }
}
