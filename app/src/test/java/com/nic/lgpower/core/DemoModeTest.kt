package com.nic.lgpower.core

import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoModeTest {

    @Test
    fun enablingAndDisablingDemoModeSeedsAllEcosystemsAndPreservesRealDevices() {
        val prefs = InMemorySharedPreferences()
        // Seed one real device first
        prefs.edit()
            .putString("tv_ip", "192.168.1.10")
            .putString("tv_mac", "AA:BB:CC:DD:EE:FF")
            .putString("client_key", "real-key")
            .putString("device_type", TvStore.TYPE_WEBOS)
            .apply()
        val realTv = TvStore.addFromLive(prefs, "Living Room LG", "udn-real", TvStore.TYPE_WEBOS)
        assertEquals(realTv.id, TvStore.activeId(prefs))
        assertFalse(DemoMode.isDemoDevice(realTv))

        // Turn ON Developer Preview Mode -> seeds all 15 ecosystems alongside the real TV
        val seeded = DemoMode.setEnabled(prefs, true)
        assertEquals(15, seeded)
        assertTrue(DemoMode.isEnabled(prefs))
        val listWithDemos = TvStore.list(prefs)
        assertEquals(16, listWithDemos.size)
        assertTrue(listWithDemos.any { it.id == realTv.id })
        assertTrue(listWithDemos.any { it.type == TvStore.TYPE_FIRE_TV && DemoMode.isDemoDevice(it) })
        assertTrue(listWithDemos.any { it.type == TvStore.TYPE_APPLE_TV && DemoMode.isDemoDevice(it) })
        assertTrue(listWithDemos.any { it.type == TvStore.TYPE_VIZIO && DemoMode.isDemoDevice(it) })
        assertTrue(listWithDemos.any { it.type == TvStore.TYPE_SONY && DemoMode.isDemoDevice(it) })
        assertTrue(listWithDemos.any { it.type == TvStore.TYPE_KODI && DemoMode.isDemoDevice(it) })
        assertTrue(listWithDemos.any { it.type == TvStore.TYPE_PLEX && DemoMode.isDemoDevice(it) })
        assertTrue(listWithDemos.any { it.type == TvStore.TYPE_JELLYFIN && DemoMode.isDemoDevice(it) })
        // Sample shortcuts & smart lights seeded
        val kodiDemoId = DemoMode.demoIdFor(TvStore.TYPE_KODI)
        assertTrue(DeviceShortcutCodec.parse(prefs.getString(TvStore.shortcutsKeyFor(kodiDemoId), "").orEmpty()).isNotEmpty())
        val smartDemoId = DemoMode.demoIdFor(TvStore.TYPE_SMART_HOME)
        val demoSmartDevices = SmartHomeStore.loadDevices(prefs, smartDemoId)
        assertEquals(7, demoSmartDevices.size)
        // Demo bulbs must only carry light capabilities (never climate/blind/fan)
        val demoLamp = demoSmartDevices.first { it.id == "demo_bulb_1" }
        assertFalse(demoLamp.supports(com.nic.lgpower.devices.smarthome.SmartCapability.CLIMATE))
        assertFalse(demoLamp.supports(com.nic.lgpower.devices.smarthome.SmartCapability.POSITION))
        assertTrue(demoSmartDevices.any { it.kind == com.nic.lgpower.devices.smarthome.SmartDeviceKind.CLIMATE })
        assertTrue(demoSmartDevices.any { it.kind == com.nic.lgpower.devices.smarthome.SmartDeviceKind.BLIND })
        assertTrue(demoSmartDevices.any { it.kind == com.nic.lgpower.devices.smarthome.SmartDeviceKind.FAN })
        assertTrue(demoSmartDevices.any { it.kind == com.nic.lgpower.devices.smarthome.SmartDeviceKind.PLUG })
        assertTrue(demoSmartDevices.any { it.kind == com.nic.lgpower.devices.smarthome.SmartDeviceKind.SCENE })

        // Switching active device to a demo device and re-enabling is idempotent
        TvStore.switchTo(prefs, DemoMode.demoIdFor(TvStore.TYPE_FIRE_TV))
        assertEquals(0, DemoMode.setEnabled(prefs, true))
        assertEquals(16, TvStore.list(prefs).size)

        // Turn OFF Developer Preview Mode -> removes ONLY demo devices and restores the real active device
        val removed = DemoMode.setEnabled(prefs, false)
        assertEquals(15, removed)
        assertFalse(DemoMode.isEnabled(prefs))
        val remaining = TvStore.list(prefs)
        assertEquals(1, remaining.size)
        assertEquals(realTv.id, remaining.first().id)
        assertEquals(realTv.id, TvStore.activeId(prefs))
        assertTrue(SmartHomeStore.loadDevices(prefs, smartDemoId).isEmpty())
    }
}
