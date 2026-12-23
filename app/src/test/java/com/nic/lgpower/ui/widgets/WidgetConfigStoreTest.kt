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

        // All TVs default top-right to Input Source; Shield streaming box defaults to Mute
        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(lg))
        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(samsung))
        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(roku))
        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(androidTv))
        assertEquals(WidgetCommand.MUTE, WidgetCommand.dpadTopRightFor(shield))

        // LG and Roku use floating Inputs overlay; Samsung & Android TV send native headless key
        assertTrue(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, lg))
        assertTrue(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, roku))
        assertEquals(false, WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, samsung))
        assertEquals(false, WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, androidTv))

        assertEquals(com.nic.lgpower.R.string.common_source, WidgetCommand.INPUT.labelResFor(DeviceCapabilities.forDevice(samsung)))
        assertEquals(com.nic.lgpower.R.string.remote_input, WidgetCommand.INPUT.labelResFor(DeviceCapabilities.forDevice(androidTv)))
        assertEquals(com.nic.lgpower.R.string.remote_options_star, WidgetCommand.MENU.labelResFor(DeviceCapabilities.forDevice(roku)))
        assertEquals(com.nic.lgpower.R.string.remote_menu, WidgetCommand.MENU.labelResFor(DeviceCapabilities.forDevice(lg)))

        // Custom 9-slot D-Pad grid and bottom-bar buttons round-trip cleanly in exact user order
        val customSlots = listOf(
            WidgetCommand.HOME, WidgetCommand.UP, WidgetCommand.SCREEN_OFF,
            WidgetCommand.LEFT, WidgetCommand.OK, WidgetCommand.RIGHT,
            WidgetCommand.BACK, WidgetCommand.DOWN, WidgetCommand.MENU,
        )
        val customBottom = listOf(WidgetCommand.PLAY_PAUSE, WidgetCommand.VOL_UP, WidgetCommand.VOL_DOWN, WidgetCommand.POWER)
        val cfg = WidgetConfig(
            widgetId = 99,
            kind = WidgetKind.DPAD_REMOTE,
            targetDeviceId = "l1",
            dpadSlots = customSlots,
            dpadBottomButtons = customBottom,
        )
        val parsed = WidgetConfigStore.parseJson(WidgetConfigStore.toJson(cfg), 99, WidgetKind.DPAD_REMOTE)
        assertEquals(customSlots, parsed.dpadSlots)
        assertEquals(customBottom, parsed.dpadBottomButtons)

        // Unsupported slot (Screen Off) falls back cleanly to device default on Shield
        val shieldEffective = WidgetCommand.effectiveDpadSlotsFor(parsed.dpadSlots, shield)
        assertEquals(WidgetCommand.MUTE, shieldEffective[2])
        assertEquals(WidgetCommand.HOME, shieldEffective[0])
        assertEquals(WidgetCommand.BACK, shieldEffective[6])
        assertEquals(WidgetCommand.MENU, shieldEffective[8])
    }

    @Test
    fun widgetLayoutFitShowsTextOnlyWhenButtonsHaveSpace() {
        // Quick Action: normal 1×1 portrait shows title + subtitle; compact hides subtitle; tiny hides both
        val qaNormal = WidgetLayoutFit.forQuickAction(widthDp = 60, heightDp = 74, hasSubtitle = true)
        assertTrue(qaNormal.showTitle)
        assertTrue(qaNormal.showSubtitle)

        val qaCompact = WidgetLayoutFit.forQuickAction(widthDp = 50, heightDp = 56, hasSubtitle = true)
        assertTrue(qaCompact.showTitle)
        assertEquals(false, qaCompact.showSubtitle)

        val qaTiny = WidgetLayoutFit.forQuickAction(widthDp = 120, heightDp = 44, hasSubtitle = true)
        assertEquals(false, qaTiny.showTitle)
        assertEquals(false, qaTiny.showSubtitle)

        // Mini Remote Bar: standard 4×1 (even compact 48dp tall) fits 5 labels; very narrow 160dp or short 44dp hides them
        assertTrue(WidgetLayoutFit.forMiniRemote(widthDp = 240, heightDp = 50, buttonCount = 5).showLabels)
        assertTrue(WidgetLayoutFit.forMiniRemote(widthDp = 185, heightDp = 48, buttonCount = 5).showLabels)
        assertEquals(false, WidgetLayoutFit.forMiniRemote(widthDp = 160, heightDp = 74, buttonCount = 5).showLabels)
        assertTrue(WidgetLayoutFit.forMiniRemote(widthDp = 160, heightDp = 74, buttonCount = 4).showLabels)
        assertEquals(false, WidgetLayoutFit.forMiniRemote(widthDp = 554, heightDp = 44, buttonCount = 5).showLabels)

        // D-Pad Remote: standard 3×3 shows 3×3 labels, hides 5-button bottom labels (too narrow), shows 4-button bottom labels
        val dpad3x3Five = WidgetLayoutFit.forDpadRemote(widthDp = 200, heightDp = 240, bottomButtonCount = 5)
        assertTrue(dpad3x3Five.showPadLabel)
        assertTrue(dpad3x3Five.showGridLabels)
        assertTrue(dpad3x3Five.showBottomRow)
        assertEquals(false, dpad3x3Five.showBottomLabels)

        val dpad3x3Four = WidgetLayoutFit.forDpadRemote(widthDp = 200, heightDp = 240, bottomButtonCount = 4)
        assertTrue(dpad3x3Four.showGridLabels)
        assertTrue(dpad3x3Four.showBottomLabels)

        // D-Pad Remote: 4×3 shows both 3×3 labels AND 5-button bottom labels
        val dpad4x3 = WidgetLayoutFit.forDpadRemote(widthDp = 268, heightDp = 240, bottomButtonCount = 5)
        assertTrue(dpad4x3.showGridLabels)
        assertTrue(dpad4x3.showBottomLabels)

        // D-Pad Remote: squished 3×2 hides grid labels cleanly
        val dpadSquished = WidgetLayoutFit.forDpadRemote(widthDp = 200, heightDp = 156, bottomButtonCount = 5)
        assertEquals(false, dpadSquished.showBottomRow)
        assertEquals(false, dpadSquished.showGridLabels)
        assertEquals(false, dpadSquished.showBottomLabels)

        // Accessibility fontScale raises thresholds so enlarged text never clips
        assertEquals(false, WidgetLayoutFit.forMiniRemote(widthDp = 185, heightDp = 48, buttonCount = 5, fontScale = 1.3f).showLabels)

        // Responsive breakpoint map always starts at (0, 0) so AOSP never falls back to a landscape entry
        val dpadBps = WidgetLayoutFit.dpadResponsiveBreakpoints(bottomButtonCount = 5)
        assertTrue(dpadBps.contains(0 to 0))
        assertTrue(dpadBps.any { (w, h) -> WidgetLayoutFit.forDpadRemote(w, h, 5).showBottomLabels })
    }

    @Test
    fun emptyDpadBottomBarPersistsWhenExplicitlyCustomized() {
        val lg = TvStore.Tv(id = "lg1", name = "LG", ip = "192.168.1.10", clientKey = "k", mac = "", type = TvStore.TYPE_WEBOS)
        val cfg = WidgetConfig(
            widgetId = 42,
            kind = WidgetKind.DPAD_REMOTE,
            targetDeviceId = "lg1",
            dpadSlots = WidgetCommand.defaultDpadSlotsFor(lg),
            dpadBottomButtons = emptyList(),
            dpadBottomCustom = true,
        )
        val parsed = WidgetConfigStore.parseJson(WidgetConfigStore.toJson(cfg), 42, WidgetKind.DPAD_REMOTE)
        assertTrue(parsed.dpadBottomCustom)
        assertTrue(parsed.dpadBottomButtons.isEmpty())
        assertEquals(
            emptyList<WidgetCommand>(),
            WidgetCommand.effectiveDpadBottomFor(parsed.dpadBottomButtons, lg, parsed.dpadSlots, allowEmpty = parsed.dpadBottomCustom),
        )
    }

    @Test
    fun parseJson_handlesExplicitNullsAndPreservesDefaultKindOnUnknownKind() {
        val raw = """{"kind":"corrupted_kind","targetDeviceId":null,"customLabel":null}"""
        val parsed = WidgetConfigStore.parseJson(raw, widgetId = 77, defaultKind = WidgetKind.DPAD_REMOTE)
        assertEquals(WidgetKind.DPAD_REMOTE, parsed.kind)
        assertEquals("", parsed.targetDeviceId)
        assertEquals("", parsed.customLabel)
    }
}

