package com.nic.lgpower.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCapabilitiesTest {

    @Test
    fun allKnownDeviceTypesAreRegistered() {
        val types = DeviceCapabilities.ALL.map { it.type }.toSet()
        assertTrue(TvStore.TYPE_WEBOS in types)
        assertTrue(TvStore.TYPE_SAMSUNG in types)
        assertTrue(TvStore.TYPE_ROKU in types)
        assertTrue(TvStore.TYPE_SHIELD in types)
        assertTrue(TvStore.TYPE_ANDROID_TV in types)
        assertTrue(TvStore.TYPE_BT_PC in types)
        assertTrue(TvStore.TYPE_WIFI_PC in types)
        assertTrue(TvStore.TYPE_SMART_HOME in types)
    }

    @Test
    fun pointerTouchpadCapabilitiesMatchDeviceEcosystems() {
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_WEBOS).supportsPointerTouchpad)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_SHIELD).supportsPointerTouchpad)
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_SAMSUNG).supportsPointerTouchpad)
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_ANDROID_TV).supportsPointerTouchpad)
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_ROKU).supportsPointerTouchpad)
    }

    @Test
    fun autoHdmiTargetsIncludeAllSmartTvBrands() {
        val hdmiTypes = DeviceCapabilities.ALL.filter { it.supportsAutoHdmiTarget }.map { it.type }.toSet()
        assertEquals(
            setOf(TvStore.TYPE_WEBOS, TvStore.TYPE_SAMSUNG, TvStore.TYPE_ANDROID_TV, TvStore.TYPE_ROKU),
            hdmiTypes,
        )
    }

    @Test
    fun smartHomeIsNotControllableRemote() {
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_SMART_HOME).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_ROKU).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_WIFI_PC).isControllableRemote)
    }
}
