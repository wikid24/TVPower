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
        assertTrue(TvStore.TYPE_FIRE_TV in types)
        assertTrue(TvStore.TYPE_APPLE_TV in types)
        assertTrue(TvStore.TYPE_VIZIO in types)
        assertTrue(TvStore.TYPE_SONY in types)
        assertTrue(TvStore.TYPE_KODI in types)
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
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_FIRE_TV).supportsPointerTouchpad)
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_APPLE_TV).supportsPointerTouchpad)
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_VIZIO).supportsPointerTouchpad)
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_SONY).supportsPointerTouchpad)
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_KODI).supportsPointerTouchpad)
    }

    @Test
    fun autoHdmiTargetsIncludeAllSmartTvBrands() {
        val hdmiTypes = DeviceCapabilities.ALL.filter { it.supportsAutoHdmiTarget }.map { it.type }.toSet()
        assertEquals(
            setOf(
                TvStore.TYPE_WEBOS,
                TvStore.TYPE_SAMSUNG,
                TvStore.TYPE_ANDROID_TV,
                TvStore.TYPE_ROKU,
                TvStore.TYPE_VIZIO,
                TvStore.TYPE_SONY,
            ),
            hdmiTypes,
        )
    }

    @Test
    fun inapplicableButtonsAreDisabledPerNewEcosystem() {
        // Fire TV: no Input, no Numpad, no Colors, no Channel pill, no Screen Off, no Picture/Sound
        val fire = DeviceCapabilities.FIRE_TV
        assertTrue(fire.supportsPower && fire.supportsKeyboard && fire.supportsSwipePad && fire.supportsAppShortcuts)
        assertFalse(fire.supportsInputSwitch || fire.supportsLiveInputPicker || fire.supportsNumpad ||
            fire.supportsColorButtons || fire.supportsChannelPill || fire.supportsScreenOff || fire.supportsPictureSound)

        // Vizio: exact volume, live picture/sound/audio-output, live inputs, numpad, channel; no keyboard/colors/screen-off
        val vizio = DeviceCapabilities.VIZIO
        assertTrue(vizio.supportsPower && vizio.supportsInputSwitch && vizio.supportsLiveInputPicker &&
            vizio.supportsNumpad && vizio.supportsChannelPill && vizio.supportsWakeOnLan &&
            vizio.supportsExactVolumeSlider && vizio.supportsPictureSound && vizio.supportsAudioOutput)
        assertFalse(vizio.supportsKeyboard || vizio.supportsColorButtons || vizio.supportsScreenOff)

        // Sony Bravia: exact volume slider, live inputs, keyboard, colors, numpad, channel, screen off, audio output; no picture/sound mode picker or pointer touchpad
        val sony = DeviceCapabilities.SONY
        assertTrue(sony.supportsPower && sony.supportsInputSwitch && sony.supportsLiveInputPicker &&
            sony.supportsKeyboard && sony.supportsColorButtons && sony.supportsNumpad &&
            sony.supportsChannelPill && sony.supportsExactVolumeSlider && sony.supportsWakeOnLan &&
            sony.supportsScreenOff && sony.supportsAudioOutput)
        assertFalse(sony.supportsPictureSound || sony.supportsPointerTouchpad)

        // Samsung & Roku: protocols do not expose picture/sound or audio-output pickers
        assertFalse(DeviceCapabilities.SAMSUNG.supportsPictureSound || DeviceCapabilities.SAMSUNG.supportsAudioOutput)
        assertFalse(DeviceCapabilities.ROKU.supportsPictureSound || DeviceCapabilities.ROKU.supportsAudioOutput)

        // Kodi: no Power, no Input, no Numpad, no Colors, no Channel pill; has Exact Volume, Keyboard, Media Skip, Add-ons
        val kodi = DeviceCapabilities.KODI
        assertTrue(kodi.supportsTvNav && kodi.supportsKeyboard && kodi.supportsExactVolumeSlider &&
            kodi.supportsMediaSkip && kodi.supportsAppShortcuts)
        assertFalse(kodi.supportsPower || kodi.supportsInputSwitch || kodi.supportsLiveInputPicker ||
            kodi.supportsNumpad || kodi.supportsColorButtons || kodi.supportsChannelPill ||
            kodi.supportsScreenOff || kodi.supportsPictureSound)
        // Shield: streaming box — no Numpad, no Colors, no Channel pill, no voice-only Search, no Stop
        val shield = DeviceCapabilities.SHIELD
        assertTrue(shield.supportsPower && shield.supportsKeyboard && shield.supportsPointerTouchpad && shield.supportsAppShortcuts)
        assertFalse(shield.supportsNumpad || shield.supportsColorButtons || shield.supportsChannelPill ||
            shield.supportsInputSwitch || shield.supportsSearch || shield.supportsStop || shield.supportsDedicatedSettings)
    }

    @Test
    fun smartHomeIsNotControllableRemote() {
        assertFalse(DeviceCapabilities.forType(TvStore.TYPE_SMART_HOME).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_ROKU).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_FIRE_TV).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_APPLE_TV).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_VIZIO).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_SONY).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_KODI).isControllableRemote)
        assertTrue(DeviceCapabilities.forType(TvStore.TYPE_WIFI_PC).isControllableRemote)
    }
}
