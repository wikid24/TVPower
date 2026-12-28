package com.nic.lgpower.devices.smarthome

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.nic.lgpower.core.TvStore

class SmartHomeStoreTest {

    private fun bulb(id: String, name: String, host: String) = SmartDevice(
        id = id,
        name = name,
        driverId = YeelightProto.DRIVER_ID,
        kind = SmartDeviceKind.LIGHT,
        host = host,
        port = 55443,
        model = "color",
        capabilities = setOf(
            SmartCapability.POWER,
            SmartCapability.BRIGHTNESS,
            SmartCapability.COLOR_TEMP,
            SmartCapability.COLOR_RGB,
        ),
    )

    @Test
    fun upsertDevices_preservesUserCustomNameWhenIpChanges() {
        val prefs = fakePrefs()
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
        val b1 = bulb("yeelight:0x1", "Yeelight Color (10)", "192.168.1.10")
        SmartHomeStore.upsertDevice(prefs, profile.id, b1)
        SmartHomeStore.renameDevice(prefs, profile.id, b1.id, "TV Backlight")

        // Rediscovered at a new DHCP IP
        val rediscovered = b1.copy(name = "Yeelight Color (99)", host = "192.168.1.99")
        SmartHomeStore.upsertDevice(prefs, profile.id, rediscovered)

        val loaded = SmartHomeStore.loadDevices(prefs, profile.id)
        assertEquals(1, loaded.size)
        assertEquals("TV Backlight", loaded[0].name)
        assertEquals("192.168.1.99", loaded[0].host)
    }

    @Test
    fun groups_createSummaryAndPruneRemovedDevices() {
        val prefs = fakePrefs()
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
        val d1 = bulb("yeelight:1", "Lamp Left", "192.168.1.11")
        val d2 = bulb("yeelight:2", "Lamp Right", "192.168.1.12")
        val d3 = bulb("yeelight:3", "Ceiling", "192.168.1.13")
        SmartHomeStore.upsertDevices(prefs, profile.id, listOf(d1, d2, d3))

        val groups = SmartHomeStore.upsertGroup(
            prefs,
            profile.id,
            SmartGroup(id = "grp1", name = "Living Room", deviceIds = listOf(d1.id, d2.id, "nonexistent", d1.id)),
        )
        assertEquals(1, groups.size)
        assertEquals(listOf(d1.id, d2.id), groups[0].deviceIds)

        val byId = SmartHomeStore.loadDevices(prefs, profile.id).associateBy { it.id }
        val states = mapOf(
            d1.id to SmartDeviceState(online = true, isOn = true, brightness = 80),
            d2.id to SmartDeviceState(online = true, isOn = false, brightness = 40),
        )
        val summary = SmartHomeStore.computeGroupSummary(groups[0], byId, states)
        assertEquals(2, summary.totalCount)
        assertEquals(2, summary.onlineCount)
        assertEquals(1, summary.onCount)
        assertEquals(80, summary.avgBrightness)
        assertTrue(summary.anyOn)

        // Removing d1 prunes it from Living Room group automatically
        SmartHomeStore.removeDevice(prefs, profile.id, d1.id)
        val updatedGroups = SmartHomeStore.loadGroups(prefs, profile.id)
        assertEquals(listOf(d2.id), updatedGroups[0].deviceIds)
    }

    @Test
    fun removingSmartHomeProfile_cleansUpStoreData() {
        val prefs = fakePrefs()
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
        SmartHomeStore.upsertDevice(prefs, profile.id, bulb("yeelight:1", "Lamp", "192.168.1.11"))
        SmartHomeStore.upsertGroup(prefs, profile.id, SmartGroup("g1", "Room", listOf("yeelight:1")))

        // ensureLightsProfile reuses the existing profile instead of duplicating
        val reused = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
        assertEquals(profile.id, reused.id)
        assertEquals(1, TvStore.list(prefs).size)

        TvStore.remove(prefs, profile.id)
        assertTrue(SmartHomeStore.loadDevices(prefs, profile.id).isEmpty())
        assertTrue(SmartHomeStore.loadGroups(prefs, profile.id).isEmpty())
        assertFalse(TvStore.activeIsSmartHome(prefs))
    }

    @Test
    fun defaultGroupNaming_andDragDropMembershipOperations() {
        val prefs = fakePrefs()
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
        val d1 = bulb("yeelight:1", "Lamp 1", "192.168.1.11")
        val d2 = bulb("yeelight:2", "Lamp 2", "192.168.1.12")
        SmartHomeStore.upsertDevices(prefs, profile.id, listOf(d1, d2))

        val g1 = SmartHomeStore.createDefaultGroup(prefs, profile.id)
        val g2 = SmartHomeStore.createDefaultGroup(prefs, profile.id)
        assertEquals("Group 1", g1.name)
        assertEquals("Group 2", g2.name)
        assertTrue(g1.deviceIds.isEmpty())

        // Drag d1 into Group 1
        assertTrue(SmartHomeStore.addDeviceToGroup(prefs, profile.id, g1.id, d1.id))
        assertFalse(SmartHomeStore.addDeviceToGroup(prefs, profile.id, g1.id, d1.id)) // idempotent
        assertEquals(listOf(d1.id), SmartHomeStore.loadGroups(prefs, profile.id).first { it.id == g1.id }.deviceIds)

        // Move d1 from Group 1 to Group 2
        assertTrue(SmartHomeStore.moveDeviceBetweenGroups(prefs, profile.id, g1.id, g2.id, d1.id))
        val afterMove = SmartHomeStore.loadGroups(prefs, profile.id).associateBy { it.id }
        assertTrue(afterMove[g1.id]!!.deviceIds.isEmpty())
        assertEquals(listOf(d1.id), afterMove[g2.id]!!.deviceIds)

        // Pull d1 out of Group 2
        assertTrue(SmartHomeStore.removeDeviceFromGroup(prefs, profile.id, g2.id, d1.id))
        assertTrue(SmartHomeStore.loadGroups(prefs, profile.id).first { it.id == g2.id }.deviceIds.isEmpty())

        // Inline rename Group 1
        SmartHomeStore.renameGroup(prefs, profile.id, g1.id, "Bedroom")
        assertEquals("Bedroom", SmartHomeStore.loadGroups(prefs, profile.id).first { it.id == g1.id }.name)
        // Next default name reuses the now-free "Group 1"
        assertEquals("Group 1", SmartHomeStore.nextDefaultGroupName(prefs, profile.id))
    }

    @Test
    fun customLightPresets_collapseState_andGroupAvgColorTemp() {
        val prefs = fakePrefs()
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")

        // Defaults start with 4 presets
        assertEquals(listOf("Bright", "Relax", "Movie", "Night"), SmartHomeStore.loadScenes(prefs, profile.id).map { it.name })

        // Edit an existing preset's color temperature & brightness
        val relax = SmartHomeStore.loadScenes(prefs, profile.id).first { it.id == "relax" }
        SmartHomeStore.upsertScene(prefs, profile.id, relax.copy(name = "Cozy", brightness = 35, colorTemp = 2400))
        val updated = SmartHomeStore.loadScenes(prefs, profile.id).first { it.id == "relax" }
        assertEquals("Cozy", updated.name)
        assertEquals(35, updated.brightness)
        assertEquals(2400, updated.colorTemp)

        // Add a custom RGB preset and delete Night
        SmartHomeStore.upsertScene(
            prefs,
            profile.id,
            SmartScene(id = "", name = "Gaming", powerOn = true, brightness = 60, colorTemp = null, rgb = 0x8B5CF6),
        )
        SmartHomeStore.removeScene(prefs, profile.id, "night")
        val after = SmartHomeStore.loadScenes(prefs, profile.id)
        assertEquals(4, after.size)
        assertTrue(after.any { it.name == "Gaming" && it.rgb == 0x8B5CF6 && it.colorTemp == null })
        assertFalse(after.any { it.id == "night" })

        // Reset restores defaults
        SmartHomeStore.resetDefaultScenes(prefs, profile.id)
        assertEquals(listOf("Bright", "Relax", "Movie", "Night"), SmartHomeStore.loadScenes(prefs, profile.id).map { it.name })

        // Collapsible Lights list state persists per profile
        assertFalse(SmartHomeStore.isLightsListCollapsed(prefs, profile.id))
        SmartHomeStore.setLightsListCollapsed(prefs, profile.id, true)
        assertTrue(SmartHomeStore.isLightsListCollapsed(prefs, profile.id))

        // Group summary computes average color temp across on lights
        val d1 = bulb("yeelight:1", "Lamp 1", "192.168.1.11")
        val d2 = bulb("yeelight:2", "Lamp 2", "192.168.1.12")
        val g = SmartGroup("g1", "Room", listOf(d1.id, d2.id))
        val summary = SmartHomeStore.computeGroupSummary(
            g,
            mapOf(d1.id to d1, d2.id to d2),
            mapOf(
                d1.id to SmartDeviceState(online = true, isOn = true, brightness = 80, colorTemp = 3000),
                d2.id to SmartDeviceState(online = true, isOn = true, brightness = 60, colorTemp = 5000),
            ),
        )
        assertEquals(70, summary.avgBrightness)
        assertEquals(4000, summary.avgColorTemp)

        // When all lights in the group are turned OFF, brightness & color temp stay at their last values (not 100%)
        val offSummary = SmartHomeStore.computeGroupSummary(
            g,
            mapOf(d1.id to d1, d2.id to d2),
            mapOf(
                d1.id to SmartDeviceState(online = true, isOn = false, brightness = 30, colorTemp = 2700),
                d2.id to SmartDeviceState(online = true, isOn = false, brightness = 50, colorTemp = 3300),
            ),
        )
        assertFalse(offSummary.anyOn)
        assertEquals(40, offSummary.avgBrightness)
        assertEquals(3000, offSummary.avgColorTemp)
    }

    @Test
    fun upsertDevices_preservesMultipleBridgeEntitiesSharingSameHostAndPort() {
        val prefs = fakePrefs()
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Lights")
        val haLamp = SmartDevice(
            id = "ha:light.living_room",
            name = "Living Room",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.LIGHT,
            host = "192.168.1.50",
            port = 8123,
            extra = mapOf(HomeAssistantProto.EXTRA_ENTITY_ID to "light.living_room"),
        )
        val haSwitch = SmartDevice(
            id = "ha:switch.tv_plug",
            name = "TV Plug",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.PLUG,
            host = "192.168.1.50",
            port = 8123,
            extra = mapOf(HomeAssistantProto.EXTRA_ENTITY_ID to "switch.tv_plug"),
        )

        SmartHomeStore.upsertDevices(prefs, profile.id, listOf(haLamp, haSwitch))
        val saved = SmartHomeStore.loadDevices(prefs, profile.id)
        assertEquals(2, saved.size)
        assertEquals(setOf("ha:light.living_room", "ha:switch.tv_plug"), saved.map { it.id }.toSet())
    }

    @Test
    fun groups_rejectThermostatsAndScenes() {
        val prefs = fakePrefs()
        val profile = SmartHomeStore.ensureLightsProfile(prefs, "Smart Home")
        val lamp = bulb("yeelight:1", "Lamp", "192.168.1.11")
        val thermostat = SmartDevice(
            id = "ha:climate.living",
            name = "Thermostat",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.CLIMATE,
            host = "192.168.1.50",
            port = 8123,
            extra = mapOf(HomeAssistantProto.EXTRA_ENTITY_ID to "climate.living"),
        )
        val scene = SmartDevice(
            id = "ha:scene.goodnight",
            name = "Goodnight",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.SCENE,
            host = "192.168.1.50",
            port = 8123,
            extra = mapOf(HomeAssistantProto.EXTRA_ENTITY_ID to "scene.goodnight"),
        )
        SmartHomeStore.upsertDevices(prefs, profile.id, listOf(lamp, thermostat, scene))
        val g = SmartHomeStore.createDefaultGroup(prefs, profile.id, listOf(lamp.id, thermostat.id, scene.id))
        assertEquals(listOf(lamp.id), g.deviceIds)
        assertFalse(SmartHomeStore.addDeviceToGroup(prefs, profile.id, g.id, thermostat.id))
        assertFalse(SmartHomeStore.addDeviceToGroup(prefs, profile.id, g.id, scene.id))
    }

    @Test
    fun computeGroupSummary_ignoresNonDimmableMembersForBrightness() {
        val lamp = bulb("yeelight:1", "Lamp", "192.168.1.11")
        val plug = SmartDevice(
            id = "ha:switch.plug",
            name = "Plug",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.PLUG,
            host = "192.168.1.50",
            port = 8123,
            capabilities = setOf(SmartCapability.POWER),
        )
        val g = SmartGroup("g1", "Living Room", listOf(lamp.id, plug.id))
        val summary = SmartHomeStore.computeGroupSummary(
            g,
            mapOf(lamp.id to lamp, plug.id to plug),
            mapOf(
                lamp.id to SmartDeviceState(online = true, isOn = true, brightness = 40),
                plug.id to SmartDeviceState(online = true, isOn = true, brightness = 100),
            ),
        )
        assertEquals(2, summary.onCount)
        assertEquals(40, summary.avgBrightness)
    }

    @Test
    fun computeGroupSummary_tracksBlindsAndFansIndependently() {
        val lamp = bulb("yeelight:1", "Lamp", "192.168.1.11")
        val blind1 = SmartDevice(
            id = "ha:cover.b1",
            name = "Blind 1",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.BLIND,
            host = "192.168.1.50",
            port = 8123,
            capabilities = setOf(SmartCapability.POWER, SmartCapability.POSITION),
        )
        val blind2 = SmartDevice(
            id = "ha:cover.b2",
            name = "Blind 2",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.BLIND,
            host = "192.168.1.50",
            port = 8123,
            capabilities = setOf(SmartCapability.POWER, SmartCapability.POSITION),
        )
        val fan = SmartDevice(
            id = "ha:fan.ceiling",
            name = "Ceiling Fan",
            driverId = HomeAssistantProto.DRIVER_ID,
            kind = SmartDeviceKind.FAN,
            host = "192.168.1.50",
            port = 8123,
            capabilities = setOf(SmartCapability.POWER, SmartCapability.FAN_SPEED),
        )
        val g = SmartGroup("g1", "Mixed", listOf(lamp.id, blind1.id, blind2.id, fan.id))
        val summary = SmartHomeStore.computeGroupSummary(
            g,
            mapOf(lamp.id to lamp, blind1.id to blind1, blind2.id to blind2, fan.id to fan),
            mapOf(
                lamp.id to SmartDeviceState(online = true, isOn = true, brightness = 60),
                blind1.id to SmartDeviceState(online = true, isOn = true, position = 80),
                blind2.id to SmartDeviceState(online = true, isOn = false, position = 0),
                fan.id to SmartDeviceState(online = true, isOn = true, position = 50),
            ),
        )
        assertEquals(60, summary.avgBrightness)
        assertEquals(2, summary.blindCount)
        assertEquals(1, summary.blindOnCount)
        assertEquals(40, summary.avgBlindPosition)
        assertFalse(summary.allBlindsClosed)
        assertFalse(summary.allBlindsOpen)
        assertTrue(summary.anyBlindOpen)
        assertEquals(1, summary.fanCount)
        assertEquals(1, summary.fanOnCount)
        assertEquals(50, summary.avgFanSpeed)
        assertTrue(summary.anyFanOn)
    }

    private fun fakePrefs(): SharedPreferences = com.nic.lgpower.testutil.InMemorySharedPreferences()
}
