package com.nic.lgpower.ui.main

import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.PcExperimental
import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveDeviceModeTest {

    private fun dev(type: String) = TvStore.Tv(
        id = "dev-$type",
        name = "Device $type",
        ip = "192.168.1.40",
        mac = "AA:BB:CC:DD:EE:FF",
        clientKey = "tok",
        type = type,
    )

    @Test
    fun `mutually exclusive flags and capabilities match every device type`() {
        val prefs = InMemorySharedPreferences()

        val webos = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_WEBOS))
        assertEquals(DeviceCapabilities.WEBOS, webos.caps)
        assertFalse(webos.isSamsung || webos.isRoku || webos.isShieldFamily || webos.isPc || webos.isSmartHome)
        assertTrue(webos.hasPointerTouchpad)

        val samsung = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_SAMSUNG))
        assertTrue(samsung.isSamsung)
        assertFalse(samsung.isRoku || samsung.isShieldFamily || samsung.isPc || samsung.isSmartHome || samsung.hasPointerTouchpad)

        val roku = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_ROKU))
        assertTrue(roku.isRoku)
        assertFalse(roku.isSamsung || roku.isShieldFamily || roku.isPc || roku.isSmartHome || roku.hasPointerTouchpad)

        val fireTv = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_FIRE_TV))
        assertTrue(fireTv.isFireTv)
        assertFalse(fireTv.isVizio || fireTv.isSony || fireTv.isKodi || fireTv.hasPointerTouchpad)

        val vizio = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_VIZIO))
        assertTrue(vizio.isVizio)
        assertFalse(vizio.isFireTv || vizio.isSony || vizio.isKodi || vizio.hasPointerTouchpad)

        val sony = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_SONY))
        assertTrue(sony.isSony)
        assertFalse(sony.isFireTv || sony.isVizio || sony.isKodi || sony.hasPointerTouchpad)

        val kodi = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_KODI))
        assertTrue(kodi.isKodi)
        assertFalse(kodi.isFireTv || kodi.isVizio || kodi.isSony || kodi.hasPointerTouchpad)

        val shield = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_SHIELD))
        assertTrue(shield.isShieldFamily)
        assertFalse(shield.isAndroidTv)
        assertTrue(shield.hasPointerTouchpad)

        val androidTv = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_ANDROID_TV))
        assertTrue(androidTv.isShieldFamily)
        assertTrue(androidTv.isAndroidTv)
        assertFalse(androidTv.hasPointerTouchpad)

        val wifiPc = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_WIFI_PC))
        assertTrue(wifiPc.isPc && wifiPc.isWifiPc)
        assertFalse(wifiPc.isCouchMode)

        val btPc = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_BT_PC))
        assertTrue(btPc.isPc && !btPc.isWifiPc)

        val lights = ActiveDeviceMode.from(prefs, dev(TvStore.TYPE_SMART_HOME))
        assertTrue(lights.isSmartHome)
        assertFalse(lights.isPc || lights.isSamsung || lights.isRoku || lights.isShieldFamily ||
            lights.isFireTv || lights.isVizio || lights.isSony || lights.isKodi)
    }

    @Test
    fun `couch mode requires both experimental toggle and couch preference on PC devices only`() {
        val prefs = InMemorySharedPreferences()
        val pc = dev(TvStore.TYPE_WIFI_PC)
        val tv = dev(TvStore.TYPE_WEBOS)

        PcExperimental.setCouchMode(prefs, pc.id, true)
        assertFalse("Couch mode stays off while experimental is off", ActiveDeviceMode.from(prefs, pc).isCouchMode)

        PcExperimental.setExperimentalEnabled(prefs, pc.id, true)
        assertTrue("Couch mode activates once experimental + couch enabled", ActiveDeviceMode.from(prefs, pc).isCouchMode)

        // Never activates on non-PC devices even if flags exist
        PcExperimental.setExperimentalEnabled(prefs, tv.id, true)
        PcExperimental.setCouchMode(prefs, tv.id, true)
        assertFalse(ActiveDeviceMode.from(prefs, tv).isCouchMode)
    }
}
