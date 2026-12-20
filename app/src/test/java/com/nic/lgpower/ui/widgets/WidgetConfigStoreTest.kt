package com.nic.lgpower.ui.widgets

import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetConfigStoreTest {

    @Test
    fun parseJson_returnsCleanDefaultsOnNullOrInvalid() {
        val defQuick = WidgetConfigStore.parseJson(null, widgetId = 7, defaultKind = WidgetKind.QUICK_ACTION)
        assertEquals(7, defQuick.widgetId)
        assertEquals(WidgetKind.QUICK_ACTION, defQuick.kind)
        assertEquals(WidgetAction.DeviceCmd(WidgetCommand.POWER), defQuick.action)

        val defMini = WidgetConfigStore.parseJson("{bad json", widgetId = 9, defaultKind = WidgetKind.MINI_REMOTE)
        assertEquals(WidgetKind.MINI_REMOTE, defMini.kind)
        assertEquals(WidgetCommand.DEFAULT_MINI_BUTTONS, defMini.buttons)
    }

    @Test
    fun roundTrip_allActionTypes() {
        val samples = listOf(
            WidgetConfig(
                widgetId = 1,
                kind = WidgetKind.QUICK_ACTION,
                targetDeviceId = "tv_1",
                customLabel = "OLED Off",
                action = WidgetAction.DeviceCmd(WidgetCommand.SCREEN_OFF),
            ),
            WidgetConfig(
                widgetId = 2,
                kind = WidgetKind.QUICK_ACTION,
                targetDeviceId = "roku_1",
                action = WidgetAction.LaunchApp(appId = "12", appTitle = "Netflix"),
            ),
            WidgetConfig(
                widgetId = 3,
                kind = WidgetKind.QUICK_ACTION,
                action = WidgetAction.LightsPower(profileId = "home_1", groupId = "grp_living", mode = LightsPowerMode.TOGGLE),
            ),
            WidgetConfig(
                widgetId = 4,
                kind = WidgetKind.QUICK_ACTION,
                action = WidgetAction.LightsScene(profileId = "home_1", groupId = "", sceneId = "movie", sceneName = "Movie"),
            ),
            WidgetConfig(
                widgetId = 5,
                kind = WidgetKind.QUICK_ACTION,
                targetDeviceId = "pc_1",
                action = WidgetAction.OpenRemote,
            ),
        )
        for (cfg in samples) {
            val json = WidgetConfigStore.toJson(cfg)
            val parsed = WidgetConfigStore.parseJson(json, cfg.widgetId, cfg.kind)
            assertEquals(cfg, parsed)
        }
    }

    @Test
    fun miniRemote_dedupesAndCapsAtFiveButtons() {
        val cfg = WidgetConfig(
            widgetId = 10,
            kind = WidgetKind.MINI_REMOTE,
            targetDeviceId = "lg_1",
            buttons = listOf(
                WidgetCommand.POWER,
                WidgetCommand.MUTE,
                WidgetCommand.POWER,
                WidgetCommand.VOL_DOWN,
                WidgetCommand.VOL_UP,
                WidgetCommand.OK,
                WidgetCommand.HOME,
            ),
        )
        val parsed = WidgetConfigStore.parseJson(WidgetConfigStore.toJson(cfg), 10, WidgetKind.MINI_REMOTE)
        assertEquals(
            listOf(
                WidgetCommand.POWER,
                WidgetCommand.MUTE,
                WidgetCommand.VOL_DOWN,
                WidgetCommand.VOL_UP,
                WidgetCommand.OK,
            ),
            parsed.buttons,
        )
    }

    @Test
    fun widgetCommandsAlignWithDeviceCapabilities() {
        val lg = com.nic.lgpower.core.TvStore.Tv(id = "lg", name = "LG", ip = "192.168.1.10", clientKey = "", mac = "", type = com.nic.lgpower.core.TvStore.TYPE_WEBOS)
        val samsung = com.nic.lgpower.core.TvStore.Tv(id = "s", name = "Samsung", ip = "192.168.1.11", clientKey = "", mac = "", type = com.nic.lgpower.core.TvStore.TYPE_SAMSUNG)
        val wifiPc = com.nic.lgpower.core.TvStore.Tv(id = "p1", name = "PC", ip = "192.168.1.12", clientKey = "", mac = "", type = com.nic.lgpower.core.TvStore.TYPE_WIFI_PC)
        val btPc = com.nic.lgpower.core.TvStore.Tv(id = "p2", name = "BT PC", ip = "", clientKey = "", mac = "", type = com.nic.lgpower.core.TvStore.TYPE_BT_PC)

        // Screen Off is LG-only
        assertTrue(WidgetCommand.SCREEN_OFF in WidgetCommand.miniPickerOptionsFor(lg))
        assertTrue(WidgetCommand.SCREEN_OFF !in WidgetCommand.miniPickerOptionsFor(samsung))
        assertTrue(WidgetCommand.SCREEN_OFF !in WidgetCommand.miniPickerOptionsFor(wifiPc))

        // PC hides Home, Back, OK, D-Pad arrows; exposes Prev/Next Track, Keyboard, Key Shortcuts, and Apps (Wi-Fi PC)
        val pcQuick = WidgetCommand.quickActionOptionsFor(wifiPc)
        assertTrue(WidgetCommand.HOME !in pcQuick)
        assertTrue(WidgetCommand.BACK !in pcQuick)
        assertTrue(WidgetCommand.OK !in pcQuick)
        assertTrue(WidgetCommand.UP !in pcQuick)
        assertTrue(WidgetCommand.PREV_TRACK in pcQuick)
        assertTrue(WidgetCommand.NEXT_TRACK in pcQuick)
        assertTrue(WidgetCommand.KEYBOARD in pcQuick)
        assertTrue(WidgetCommand.KEY_SHORTCUTS in pcQuick)
        assertTrue(WidgetCommand.APP_SHORTCUTS in pcQuick)

        // Bluetooth PC excludes Power & App Shortcuts, keeps Keyboard & Key Shortcuts
        val btOpts = WidgetCommand.miniPickerOptionsFor(btPc)
        assertTrue(WidgetCommand.KEYBOARD in btOpts)
        assertTrue(WidgetCommand.KEY_SHORTCUTS in btOpts)
        assertTrue(WidgetCommand.APP_SHORTCUTS !in btOpts)
        val btMini = WidgetCommand.effectiveMiniButtonsFor(
            listOf(WidgetCommand.POWER, WidgetCommand.HOME, WidgetCommand.BACK, WidgetCommand.MUTE, WidgetCommand.VOL_UP),
            btPc,
        )
        assertEquals(listOf(WidgetCommand.MUTE, WidgetCommand.VOL_UP), btMini)

        // PcKeyShortcut action round-trips cleanly through JSON
        val keyShortcutCfg = WidgetConfig(
            widgetId = 42,
            kind = WidgetKind.QUICK_ACTION,
            targetDeviceId = "p1",
            action = WidgetAction.PcKeyShortcut(spec = "Alt+Tab", shortcutLabel = "Switch App"),
        )
        val parsed = WidgetConfigStore.parseJson(WidgetConfigStore.toJson(keyShortcutCfg), 42)
        assertEquals(WidgetAction.PcKeyShortcut("Alt+Tab", "Switch App"), parsed.action)
    }

    @Test
    fun dpadTopRightAndMenuAlignWithDeviceCapabilities() {
        val lg = TvStore.Tv("l1", "LG", "192.168.1.2", "", "", type = TvStore.TYPE_WEBOS)
        val samsung = TvStore.Tv("s1", "Samsung", "192.168.1.3", "", "", type = TvStore.TYPE_SAMSUNG)
        val androidTv = TvStore.Tv("a1", "Sony", "192.168.1.4", "", "", type = TvStore.TYPE_ANDROID_TV)
        val shield = TvStore.Tv("sh1", "Shield", "192.168.1.5", "", "", type = TvStore.TYPE_SHIELD)
        val roku = TvStore.Tv("r1", "Roku", "192.168.1.6", "", "", type = TvStore.TYPE_ROKU)

        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(samsung))
        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(androidTv))
        assertEquals(WidgetCommand.MUTE, WidgetCommand.dpadTopRightFor(shield))
        assertEquals(WidgetCommand.MUTE, WidgetCommand.dpadTopRightFor(lg))
        assertEquals(WidgetCommand.MUTE, WidgetCommand.dpadTopRightFor(roku))

        assertEquals("Source", WidgetCommand.INPUT.labelFor(DeviceCapabilities.forDevice(samsung)))
        assertEquals("Input", WidgetCommand.INPUT.labelFor(DeviceCapabilities.forDevice(androidTv)))
        assertEquals("Options (*)", WidgetCommand.MENU.labelFor(DeviceCapabilities.forDevice(roku)))
        assertEquals("Menu", WidgetCommand.MENU.labelFor(DeviceCapabilities.forDevice(lg)))
    }
}
