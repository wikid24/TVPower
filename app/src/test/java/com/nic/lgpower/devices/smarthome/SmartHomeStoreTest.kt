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

    private fun fakePrefs(): SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        return object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = HashMap(map)
            override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
            @Suppress("UNCHECKED_CAST")
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
                map[key] as? MutableSet<String> ?: defValues
            override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
            override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
            override fun contains(key: String?): Boolean = map.containsKey(key)
            override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                private val ops = ArrayList<() -> Unit>()
                override fun putString(k: String?, v: String?) = apply { ops += { if (k != null) map[k] = v } }
                override fun putStringSet(k: String?, v: MutableSet<String>?) = apply { ops += { if (k != null) map[k] = v } }
                override fun putInt(k: String?, v: Int) = apply { ops += { if (k != null) map[k] = v } }
                override fun putLong(k: String?, v: Long) = apply { ops += { if (k != null) map[k] = v } }
                override fun putFloat(k: String?, v: Float) = apply { ops += { if (k != null) map[k] = v } }
                override fun putBoolean(k: String?, v: Boolean) = apply { ops += { if (k != null) map[k] = v } }
                override fun remove(k: String?) = apply { ops += { map.remove(k) } }
                override fun clear() = apply { ops += { map.clear() } }
                override fun commit(): Boolean { ops.forEach { it() }; return true }
                override fun apply() { ops.forEach { it() } }
            }
        }
    }
}
