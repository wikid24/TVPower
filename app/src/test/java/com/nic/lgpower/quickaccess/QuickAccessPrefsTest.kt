package com.nic.lgpower.quickaccess

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore

class QuickAccessPrefsTest {

    @Test
    fun parseMiniButtons_defaultsOnNullOrBlank() {
        assertEquals(
            QuickAccessPrefs.MiniAction.DEFAULT_BUTTONS,
            QuickAccessPrefs.parseMiniButtons(null),
        )
        assertEquals(
            QuickAccessPrefs.MiniAction.DEFAULT_BUTTONS,
            QuickAccessPrefs.parseMiniButtons("   "),
        )
    }

    @Test
    fun parseMiniButtons_dedupesFiltersAndCapsAtFive() {
        val parsed = QuickAccessPrefs.parseMiniButtons(
            "home, mute, bogus, home, vol_down, vol_up, back, play_pause, power"
        )
        assertEquals(
            listOf(
                QuickAccessPrefs.MiniAction.HOME,
                QuickAccessPrefs.MiniAction.MUTE,
                QuickAccessPrefs.MiniAction.VOL_DOWN,
                QuickAccessPrefs.MiniAction.VOL_UP,
                QuickAccessPrefs.MiniAction.BACK,
            ),
            parsed,
        )
    }

    @Test
    fun serializeMiniButtons_roundTrips() {
        val chosen = listOf(
            QuickAccessPrefs.MiniAction.POWER,
            QuickAccessPrefs.MiniAction.MUTE,
            QuickAccessPrefs.MiniAction.PLAY_PAUSE,
        )
        val raw = QuickAccessPrefs.serializeMiniButtons(chosen)
        assertEquals("power,mute,play_pause", raw)
        assertEquals(chosen, QuickAccessPrefs.parseMiniButtons(raw))
    }

    @Test
    fun resolveControllableDevice_prefersPinnedThenActiveThenFirstNonLights() {
        val lg = TvStore.Tv(id = "lg1", name = "Living Room", ip = "192.168.1.10", mac = "", clientKey = "", type = TvStore.TYPE_WEBOS)
        val roku = TvStore.Tv(id = "rk1", name = "Bedroom Roku", ip = "192.168.1.20", mac = "", clientKey = "", type = TvStore.TYPE_ROKU)
        val lights = TvStore.Tv(id = "lt1", name = "Smart Lights", ip = "", mac = "", clientKey = "", type = TvStore.TYPE_SMART_HOME)
        val all = listOf(lights, lg, roku)

        // Explicit pinned target wins over active
        assertEquals(roku, QuickAccessPrefs.resolveControllableDevice(all, activeId = "lg1", configuredTargetId = "rk1"))

        // Empty configured target follows active controllable device
        assertEquals(lg, QuickAccessPrefs.resolveControllableDevice(all, activeId = "lg1", configuredTargetId = ""))

        // Active is Smart Lights -> falls back to first controllable device (LG)
        assertEquals(lg, QuickAccessPrefs.resolveControllableDevice(all, activeId = "lt1", configuredTargetId = ""))

        // Deleted pinned target -> falls back to active
        assertEquals(roku, QuickAccessPrefs.resolveControllableDevice(all, activeId = "rk1", configuredTargetId = "missing"))

        // Only Smart Lights -> null
        assertNull(QuickAccessPrefs.resolveControllableDevice(listOf(lights), activeId = "lt1", configuredTargetId = ""))
    }

    @Test
    fun miniActionsAndPadModesAlignWithDeviceCapabilities() {
        val lg = TvStore.Tv(id = "lg1", name = "Living Room", ip = "192.168.1.10", clientKey = "k", mac = "aa", type = TvStore.TYPE_WEBOS)
        val roku = TvStore.Tv(id = "rk1", name = "Bedroom", ip = "192.168.1.20", clientKey = "", mac = "bb", type = TvStore.TYPE_ROKU)
        val wifiPc = TvStore.Tv(id = "pc1", name = "Desk PC", ip = "192.168.1.30", clientKey = "t", mac = "cc", type = TvStore.TYPE_WIFI_PC)
        val btPc = TvStore.Tv(id = "pc2", name = "Laptop", ip = "", clientKey = "", mac = "dd", type = TvStore.TYPE_BT_PC)

        // Wi-Fi PC: no Home/Back/OK; supports Sleep/Power + Prev/Next Track + Keyboard + Key Shortcuts + Apps
        val wifiOpts = QuickAccessPrefs.MiniAction.pickerOptionsFor(wifiPc)
        assertTrue(QuickAccessPrefs.MiniAction.POWER in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.PREV_TRACK in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.NEXT_TRACK in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.KEYBOARD in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.KEY_SHORTCUTS in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.APP_SHORTCUTS in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.HOME !in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.BACK !in wifiOpts)
        assertTrue(QuickAccessPrefs.MiniAction.OK !in wifiOpts)

        // Bluetooth PC: no Power, no App Shortcuts, no Home/Back/OK; supports Keyboard & Key Shortcuts
        val btOpts = QuickAccessPrefs.MiniAction.pickerOptionsFor(btPc)
        assertTrue(QuickAccessPrefs.MiniAction.POWER !in btOpts)
        assertTrue(QuickAccessPrefs.MiniAction.APP_SHORTCUTS !in btOpts)
        assertTrue(QuickAccessPrefs.MiniAction.KEYBOARD in btOpts)
        assertTrue(QuickAccessPrefs.MiniAction.KEY_SHORTCUTS in btOpts)
        assertTrue(QuickAccessPrefs.MiniAction.HOME !in btOpts)
        assertTrue(QuickAccessPrefs.MiniAction.BACK !in btOpts)
        val btEffective = QuickAccessPrefs.MiniAction.effectiveButtonsFor(
            listOf(QuickAccessPrefs.MiniAction.POWER, QuickAccessPrefs.MiniAction.HOME, QuickAccessPrefs.MiniAction.BACK),
            btPc,
        )
        assertEquals(QuickAccessPrefs.MiniAction.DEFAULT_PC_BT_BUTTONS, btEffective)

        // Pad start modes & labels: TVs explicitly mention D-Pad; PCs include Trackpad, Keyboard, Shortcuts, Apps
        assertEquals("D-Pad / Touchpad / Swipe Pad", QuickAccessPrefs.MiniAction.OPEN_PAD.labelFor(DeviceCapabilities.WEBOS))
        assertEquals("D-Pad / Touchpad / Swipe Pad", QuickAccessPrefs.MiniAction.OPEN_PAD.labelFor(DeviceCapabilities.SHIELD))
        assertEquals("D-Pad / Swipe Pad", QuickAccessPrefs.MiniAction.OPEN_PAD.labelFor(DeviceCapabilities.ROKU))
        assertEquals("D-Pad / Swipe Pad", QuickAccessPrefs.MiniAction.OPEN_PAD.labelFor(DeviceCapabilities.SAMSUNG))
        assertEquals("D-Pad / Swipe Pad", QuickAccessPrefs.MiniAction.OPEN_PAD.labelFor(DeviceCapabilities.ANDROID_TV))
        assertEquals("Trackpad & Keyboard", QuickAccessPrefs.MiniAction.OPEN_PAD.labelFor(DeviceCapabilities.PC_WIFI))

        val pcModes = QuickAccessPrefs.PadStartMode.optionsFor(wifiPc)
        assertEquals(
            listOf(
                QuickAccessPrefs.PadStartMode.AUTO,
                QuickAccessPrefs.PadStartMode.TOUCHPAD,
                QuickAccessPrefs.PadStartMode.KEYBOARD,
                QuickAccessPrefs.PadStartMode.SHORTCUTS,
                QuickAccessPrefs.PadStartMode.APPS,
            ),
            pcModes,
        )
        val rokuModes = QuickAccessPrefs.PadStartMode.optionsFor(roku)
        assertTrue(QuickAccessPrefs.PadStartMode.TOUCHPAD !in rokuModes)
        assertTrue(QuickAccessPrefs.PadStartMode.SWIPE in rokuModes)
        assertTrue(QuickAccessPrefs.PadStartMode.DPAD in rokuModes)
        assertTrue(QuickAccessPrefs.PadStartMode.APPS in rokuModes)
        assertTrue(QuickAccessPrefs.PadStartMode.INPUTS in rokuModes)
        val lgModes = QuickAccessPrefs.PadStartMode.optionsFor(lg)
        assertTrue(QuickAccessPrefs.PadStartMode.INPUTS in lgModes)
        assertEquals(6, lgModes.size)
    }

    @Test
    fun inAppPreferredPadMode_syncsPerDeviceAndHonorsLegacyPref() {
        val prefs = fakePrefs()
        val lg = TvStore.Tv(id = "lg1", name = "Living Room", ip = "192.168.1.10", clientKey = "k", mac = "aa", type = TvStore.TYPE_WEBOS)
        val shield = TvStore.Tv(id = "sh1", name = "Shield", ip = "192.168.1.11", clientKey = "", mac = "bb", type = TvStore.TYPE_SHIELD)
        val samsung = TvStore.Tv(id = "sm1", name = "Bedroom", ip = "192.168.1.12", clientKey = "", mac = "cc", type = TvStore.TYPE_SAMSUNG)
        val pc = TvStore.Tv(id = "pc1", name = "Desk PC", ip = "192.168.1.30", clientKey = "t", mac = "dd", type = TvStore.TYPE_WIFI_PC)

        // Fresh defaults: TVs/Shield default to D-Pad, PC defaults to Trackpad (TOUCHPAD)
        assertEquals(QuickAccessPrefs.PadStartMode.DPAD, QuickAccessPrefs.getInAppPreferredPadMode(prefs, lg))
        assertEquals(QuickAccessPrefs.PadStartMode.DPAD, QuickAccessPrefs.getInAppPreferredPadMode(prefs, shield))
        assertEquals(QuickAccessPrefs.PadStartMode.DPAD, QuickAccessPrefs.getInAppPreferredPadMode(prefs, samsung))
        assertEquals(QuickAccessPrefs.PadStartMode.TOUCHPAD, QuickAccessPrefs.getInAppPreferredPadMode(prefs, pc))

        // D-Pad widget secondary overlay pad when in-app default is D-Pad
        assertEquals(QuickAccessPrefs.PadStartMode.TOUCHPAD, QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, lg))
        assertEquals(QuickAccessPrefs.PadStartMode.SWIPE, QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, samsung))

        // Setting Swipe Pad on Shield affects only Shield; LG stays D-Pad
        QuickAccessPrefs.setInAppPreferredPadMode(prefs, shield.id, QuickAccessPrefs.PadStartMode.SWIPE)
        assertEquals(QuickAccessPrefs.PadStartMode.SWIPE, QuickAccessPrefs.getInAppPreferredPadMode(prefs, shield))
        assertEquals(QuickAccessPrefs.PadStartMode.SWIPE, QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, shield))
        assertEquals(QuickAccessPrefs.PadStartMode.DPAD, QuickAccessPrefs.getInAppPreferredPadMode(prefs, lg))

        // Legacy touchpad_instead_of_dpad migrates cleanly for LG, and falls back to D-Pad for Samsung
        prefs.edit()
            .putBoolean("touchpad_instead_of_dpad_${lg.id}", true)
            .putBoolean("touchpad_instead_of_dpad_${samsung.id}", true)
            .apply()
        assertEquals(QuickAccessPrefs.PadStartMode.TOUCHPAD, QuickAccessPrefs.getInAppPreferredPadMode(prefs, lg))
        assertEquals(QuickAccessPrefs.PadStartMode.DPAD, QuickAccessPrefs.getInAppPreferredPadMode(prefs, samsung))

        // Full & short labels match device terminology
        assertEquals("Touchpad", QuickAccessPrefs.padModeFullLabel(QuickAccessPrefs.PadStartMode.TOUCHPAD, DeviceCapabilities.WEBOS))
        assertEquals("Trackpad", QuickAccessPrefs.padModeFullLabel(QuickAccessPrefs.PadStartMode.TOUCHPAD, DeviceCapabilities.PC_WIFI))
        assertEquals("Swipe Pad", QuickAccessPrefs.padModeFullLabel(QuickAccessPrefs.PadStartMode.SWIPE, DeviceCapabilities.SHIELD))
        assertEquals("Swipe", QuickAccessPrefs.padModeShortLabel(QuickAccessPrefs.PadStartMode.SWIPE, DeviceCapabilities.SHIELD))
        assertEquals("D-Pad", QuickAccessPrefs.padModeShortLabel(QuickAccessPrefs.PadStartMode.DPAD, DeviceCapabilities.SHIELD))
    }

    private fun fakePrefs(): SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        return object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = map
            override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
            override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
            override fun contains(key: String?): Boolean = map.containsKey(key)
            override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                override fun putString(k: String?, v: String?) = apply { if (k != null) map[k] = v }
                override fun putStringSet(k: String?, v: MutableSet<String>?) = apply { if (k != null) map[k] = v }
                override fun putInt(k: String?, v: Int) = apply { if (k != null) map[k] = v }
                override fun putLong(k: String?, v: Long) = apply { if (k != null) map[k] = v }
                override fun putFloat(k: String?, v: Float) = apply { if (k != null) map[k] = v }
                override fun putBoolean(k: String?, v: Boolean) = apply { if (k != null) map[k] = v }
                override fun remove(k: String?) = apply { if (k != null) map.remove(k) }
                override fun clear() = apply { map.clear() }
                override fun commit(): Boolean = true
                override fun apply() {}
            }
        }
    }
}
