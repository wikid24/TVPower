package com.nic.lgpower.ui.widgets

import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.quickaccess.BluetoothWidgetService
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetCommandRoutingTest {

    private val lgTv = TvStore.Tv("lg1", "LG OLED", "192.168.1.10", "AA:BB:CC:DD:EE:01", "key-lg", type = TvStore.TYPE_WEBOS)
    private val samsungTv = TvStore.Tv("sam1", "Samsung", "192.168.1.11", "AA:BB:CC:DD:EE:02", "key-sam", type = TvStore.TYPE_SAMSUNG)
    private val rokuTv = TvStore.Tv("roku1", "Roku", "192.168.1.12", "AA:BB:CC:DD:EE:03", "", type = TvStore.TYPE_ROKU)
    private val shield = TvStore.Tv("sh1", "Shield", "192.168.1.13", "AA:BB:CC:DD:EE:04", "", type = TvStore.TYPE_SHIELD)
    private val androidTv = TvStore.Tv("atv1", "Android TV", "192.168.1.14", "AA:BB:CC:DD:EE:05", "", type = TvStore.TYPE_ANDROID_TV)
    private val wifiPc = TvStore.Tv("wpc1", "Gaming PC", "192.168.1.20", "AA:BB:CC:DD:EE:06", "tok", type = TvStore.TYPE_WIFI_PC)
    private val btPc = TvStore.Tv("bt1", "Office PC", "11:22:33:44:55:66", "", "", type = TvStore.TYPE_BT_PC)

    private val allDevices = listOf(lgTv, samsungTv, rokuTv, shield, androidTv, wifiPc, btPc)

    @Test
    fun everyDiscreteWidgetCommandMapsToMiniAction() {
        for (cmd in WidgetCommand.entries) {
            val mapped = WidgetActionReceiver.toMiniAction(cmd)
            if (cmd.opensQuickPad || cmd == WidgetCommand.SCREEN_OFF) {
                assertNull("Overlay/LG-only command $cmd should not map to MiniAction", mapped)
            } else {
                assertNotNull("Discrete command $cmd must map to a MiniAction", mapped)
            }
        }
        assertEquals(QuickAccessPrefs.MiniAction.MUTE, WidgetActionReceiver.toMiniAction(WidgetCommand.MUTE))
        assertEquals(QuickAccessPrefs.MiniAction.VOL_UP, WidgetActionReceiver.toMiniAction(WidgetCommand.VOL_UP))
        assertEquals(QuickAccessPrefs.MiniAction.VOL_DOWN, WidgetActionReceiver.toMiniAction(WidgetCommand.VOL_DOWN))
        assertEquals(QuickAccessPrefs.MiniAction.PLAY_PAUSE, WidgetActionReceiver.toMiniAction(WidgetCommand.PLAY_PAUSE))
        assertEquals(QuickAccessPrefs.MiniAction.PREV_TRACK, WidgetActionReceiver.toMiniAction(WidgetCommand.PREV_TRACK))
        assertEquals(QuickAccessPrefs.MiniAction.NEXT_TRACK, WidgetActionReceiver.toMiniAction(WidgetCommand.NEXT_TRACK))
    }

    @Test
    fun bluetoothPcDefaultAndSupportedWidgetButtonsExcludeUnsupportedCommands() {
        val caps = DeviceCapabilities.forDevice(btPc)
        assertTrue(WidgetCommand.MUTE.isSupportedBy(caps))
        assertTrue(WidgetCommand.VOL_DOWN.isSupportedBy(caps))
        assertTrue(WidgetCommand.VOL_UP.isSupportedBy(caps))
        assertTrue(WidgetCommand.PLAY_PAUSE.isSupportedBy(caps))
        assertTrue(WidgetCommand.PREV_TRACK.isSupportedBy(caps))
        assertTrue(WidgetCommand.NEXT_TRACK.isSupportedBy(caps))
        assertTrue(WidgetCommand.OPEN_PAD.isSupportedBy(caps))
        assertTrue(WidgetCommand.KEYBOARD.isSupportedBy(caps))
        assertTrue(WidgetCommand.KEY_SHORTCUTS.isSupportedBy(caps))

        assertFalse(WidgetCommand.POWER.isSupportedBy(caps))
        assertFalse(WidgetCommand.HOME.isSupportedBy(caps))
        assertFalse(WidgetCommand.BACK.isSupportedBy(caps))
        assertFalse(WidgetCommand.INPUT.isSupportedBy(caps))
        assertFalse(WidgetCommand.SCREEN_OFF.isSupportedBy(caps))
        assertFalse(WidgetCommand.APP_SHORTCUTS.isSupportedBy(caps))

        val mini = WidgetCommand.effectiveMiniButtonsFor(emptyList(), btPc)
        assertTrue("BT PC mini remote defaults should include Mute", WidgetCommand.MUTE in mini)
        assertTrue("All BT PC mini remote defaults must be supported", mini.all { it.isSupportedBy(caps) })
    }

    @Test
    fun allDeviceTypesProduceOnlySupportedWidgetDefaults() {
        for (dev in allDevices) {
            val caps = DeviceCapabilities.forDevice(dev)
            val mini = WidgetCommand.effectiveMiniButtonsFor(emptyList(), dev)
            assertTrue("${dev.name} mini buttons non-empty", mini.isNotEmpty())
            assertTrue("${dev.name} mini buttons all supported", mini.all { it.isSupportedBy(caps) })

            val dpadSlots = WidgetCommand.effectiveDpadSlotsFor(emptyList(), dev)
            assertEquals(WidgetCommand.DPAD_GRID_SIZE, dpadSlots.size)
            if (caps.supportsTvNav) {
                assertTrue("${dev.name} dpad slots all supported", dpadSlots.all { it.isSupportedBy(caps) })
            } else {
                // Non-TV PC D-Pad fallback intentionally uses arrow keys + Enter + media controls
                assertTrue(
                    "${dev.name} PC dpad slots are all executable via PcInputSink",
                    dpadSlots.all { WidgetActionReceiver.toMiniAction(it) != null },
                )
            }

            val dpadBottom = WidgetCommand.effectiveDpadBottomFor(emptyList(), dev, dpadSlots)
            assertTrue("${dev.name} dpad bottom all supported", dpadBottom.all { it.isSupportedBy(caps) })
        }
    }

    @Test
    fun wifiAndBluetoothPcSupportDpadWidgetGridCustomizationAndNoDuplicateBottomBar() {
        for (pc in listOf(wifiPc, btPc)) {
            val options = WidgetCommand.dpadSlotOptionsFor(pc, allDevices)
            assertTrue("${pc.name} D-Pad slot picker includes UP", WidgetCommand.UP in options)
            assertTrue("${pc.name} D-Pad slot picker includes DOWN", WidgetCommand.DOWN in options)
            assertTrue("${pc.name} D-Pad slot picker includes LEFT", WidgetCommand.LEFT in options)
            assertTrue("${pc.name} D-Pad slot picker includes RIGHT", WidgetCommand.RIGHT in options)
            assertTrue("${pc.name} D-Pad slot picker includes OK", WidgetCommand.OK in options)
            assertFalse("${pc.name} D-Pad slot picker excludes TV-only INPUT", WidgetCommand.INPUT in options)

            val customGrid = listOf(
                WidgetCommand.MUTE, WidgetCommand.UP, WidgetCommand.OPEN_PAD,
                WidgetCommand.LEFT, WidgetCommand.OK, WidgetCommand.RIGHT,
                WidgetCommand.PREV_TRACK, WidgetCommand.DOWN, WidgetCommand.NEXT_TRACK,
            )
            assertEquals(customGrid, WidgetCommand.effectiveDpadSlotsFor(customGrid, pc))

            val defaultGrid = WidgetCommand.defaultDpadSlotsFor(pc)
            val defaultBottom = WidgetCommand.defaultDpadBottomFor(pc, defaultGrid)
            assertTrue(
                "${pc.name} default D-Pad bottom bar has no duplicates with default grid",
                defaultBottom.none { it in defaultGrid },
            )
        }
    }

    @Test
    fun inputOverlayAppliesOnlyToLgAndRoku() {
        assertTrue(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, lgTv))
        assertTrue(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, rokuTv))
        assertFalse(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, samsungTv))
        assertFalse(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, shield))
        assertFalse(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, androidTv))
        assertFalse(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, wifiPc))
        assertFalse(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, btPc))
        assertFalse(WidgetCommand.requiresInputOverlay(WidgetCommand.MUTE, lgTv))
    }

    @Test
    fun bluetoothWidgetServiceStaysWithinDeferredNotificationWindow() {
        val t0 = 10_000L
        // Immediately after first cold tap (~800 ms): stays warm for 6.5 s and stops at 7.3 s (< 10 s)
        val firstDelay = BluetoothWidgetService.computeIdleStopDelayMs(t0, t0 + 800L)
        assertEquals(BluetoothWidgetService.IDLE_KEEPALIVE_MS, firstDelay)
        assertTrue("Must stop before 10s deferred window", (800L + firstDelay) < 10_000L)

        // After rapid taps up to 5.0 s: trims keepalive so total stays at 8.6 s (< 10 s)
        val midDelay = BluetoothWidgetService.computeIdleStopDelayMs(t0, t0 + 5_000L)
        assertEquals(3_600L, midDelay)
        assertTrue("Trimmed stop must stay before 10s deferred window", (5_000L + midDelay) < 10_000L)

        // After continuous tapping past the 8.6 s deferred budget: uses compact post-burst idle stop
        val lateDelay = BluetoothWidgetService.computeIdleStopDelayMs(t0, t0 + 9_500L)
        assertEquals(BluetoothWidgetService.POST_BURST_IDLE_MS, lateDelay)
    }

    @Test
    fun wakeOnLanSystemActionIdentifiedForDirectUdpBypass() {
        assertEquals(
            PcShortcutStore.SystemAction.WAKE_ON_LAN,
            PcShortcutStore.SystemAction.fromSpec("action:wol"),
        )
        assertEquals(
            PcShortcutStore.SystemAction.LOCK,
            PcShortcutStore.SystemAction.fromSpec("action:lock"),
        )
    }

    @Test
    fun widgetConnectionStatusColorsMatchInAppHeaderDot() {
        assertEquals(0xFF4CAF50.toInt(), WidgetConnectionStatus.COLOR_CONNECTED)
        assertEquals(0xFFF44336.toInt(), WidgetConnectionStatus.COLOR_DISCONNECTED)
        assertEquals(0xFF888888.toInt(), WidgetConnectionStatus.COLOR_CONNECTING)
        assertEquals(0xFFFF9800.toInt(), WidgetConnectionStatus.COLOR_PAIRING)
    }

    @Test
    fun widgetConnectionStatusProbePortsCoverAllDeviceTypes() {
        assertEquals(listOf(3001), WidgetConnectionStatus.probePortsFor(lgTv).toList())
        assertEquals(listOf(8002, 8001), WidgetConnectionStatus.probePortsFor(samsungTv).toList())
        val samsungLegacy = samsungTv.copy(clientKey = "")
        assertEquals(listOf(8001, 8002), WidgetConnectionStatus.probePortsFor(samsungLegacy).toList())
        assertEquals(listOf(8060), WidgetConnectionStatus.probePortsFor(rokuTv).toList())
        assertEquals(listOf(6466, 8987), WidgetConnectionStatus.probePortsFor(shield).toList())
        assertEquals(listOf(6466), WidgetConnectionStatus.probePortsFor(androidTv).toList())
        assertEquals(listOf(com.nic.lgpower.devices.pc.WifiPcProto.TCP_PORT), WidgetConnectionStatus.probePortsFor(wifiPc).toList())
        val lights = TvStore.Tv("l1", "Lights", "", "", "", type = TvStore.TYPE_SMART_HOME)
        assertEquals(listOf(55443), WidgetConnectionStatus.probePortsFor(lights).toList())
        assertTrue(WidgetConnectionStatus.probePortsFor(btPc).isEmpty())
    }

    @Test
    fun keepBtWidgetConnectedDefaultsOnPersistsAndIsIncludedInBackup() {
        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()
        assertTrue("Keep Bluetooth connected should default ON", QuickAccessPrefs.isKeepBtWidgetConnected(prefs))
        QuickAccessPrefs.setKeepBtWidgetConnected(prefs, false)
        assertFalse(QuickAccessPrefs.isKeepBtWidgetConnected(prefs))
        QuickAccessPrefs.setKeepBtWidgetConnected(prefs, true)
        assertTrue(QuickAccessPrefs.isKeepBtWidgetConnected(prefs))
        assertFalse(
            "Keep Bluetooth connected preference must be included in SettingsBackup",
            com.nic.lgpower.core.SettingsBackup.isExcludedKey(QuickAccessPrefs.KEY_KEEP_BT_WIDGET_CONNECTED),
        )
    }

    @Test
    fun widgetConnectionStatusRefreshesWhenRenderedDotDisagreesWithCache() {
        // Exact regression scenario: cache held true, launcher redrew dot as red (lastRendered = false),
        // then BT tap succeeded (connected = true) -> MUST trigger widget refresh to flip dot green!
        assertTrue(
            WidgetConnectionStatus.shouldTriggerWidgetRefresh(
                prevCached = true,
                lastRendered = false,
                connected = true,
            )
        )
        // Only skip refresh when BOTH cached and last rendered already agree with new verdict
        assertFalse(
            WidgetConnectionStatus.shouldTriggerWidgetRefresh(
                prevCached = true,
                lastRendered = true,
                connected = true,
            )
        )
        assertTrue(
            WidgetConnectionStatus.shouldTriggerWidgetRefresh(
                prevCached = false,
                lastRendered = true,
                connected = false,
            )
        )
        // Cold-start disconnected verdict before any widget rendered should not trigger a refresh storm
        assertFalse(
            WidgetConnectionStatus.shouldTriggerWidgetRefresh(
                prevCached = null,
                lastRendered = null,
                connected = false,
            )
        )
        // Cold-start connected verdict SHOULD refresh so dot flips green
        assertTrue(
            WidgetConnectionStatus.shouldTriggerWidgetRefresh(
                prevCached = null,
                lastRendered = null,
                connected = true,
            )
        )
    }

    @Test
    fun deletedSmartLightGroupReturnsEmptyInsteadOfControllingAllBulbs() {
        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()
        val profile = com.nic.lgpower.devices.smarthome.SmartHomeStore.ensureLightsProfile(prefs)
        val bulb = com.nic.lgpower.devices.smarthome.SmartDevice(
            id = "b1",
            name = "Desk Lamp",
            host = "192.168.1.77",
            port = 55443,
            driverId = "yeelight",
        )
        com.nic.lgpower.devices.smarthome.SmartHomeStore.saveDevices(prefs, profile.id, listOf(bulb))
        // Empty groupId resolves all bulbs in the profile
        val (_, allBulbs) = com.nic.lgpower.quickaccess.QuickActionExecutor.resolveLightBulbs(prefs, profile.id, "")
        assertEquals(1, allBulbs.size)
        // Deleted non-blank groupId must NOT fall back to controlling every bulb
        val (_, deletedGroupBulbs) = com.nic.lgpower.quickaccess.QuickActionExecutor.resolveLightBulbs(prefs, profile.id, "deleted-group-id")
        assertTrue(deletedGroupBulbs.isEmpty())
    }

    @Test
    fun widgetCommandsStrictlyExcludeInapplicableButtonsForFireTvVizioSonyAndKodi() {
        val fireTv = TvStore.Tv("ft1", "Fire TV", "192.168.1.30", "", "adb", type = TvStore.TYPE_FIRE_TV)
        val vizio = TvStore.Tv("vz1", "Vizio TV", "192.168.1.31", "", "tok", type = TvStore.TYPE_VIZIO)
        val sony = TvStore.Tv("sn1", "Sony TV", "192.168.1.32", "", "0000", type = TvStore.TYPE_SONY)
        val kodi = TvStore.Tv("kd1", "Kodi", "192.168.1.33:8080", "", "", type = TvStore.TYPE_KODI)

        // Fire TV: no Input, no Screen Off, no Prev/Next Track, no Ch+/-, no Stop, no Search; HAS Settings, Rew/FF, Keyboard
        val fireOpts = WidgetCommand.miniPickerOptionsFor(fireTv)
        assertTrue(
            WidgetCommand.POWER in fireOpts &&
                WidgetCommand.APP_SHORTCUTS in fireOpts &&
                WidgetCommand.DEVICE_SETTINGS in fireOpts &&
                WidgetCommand.CH_UP in fireOpts &&
                WidgetCommand.REWIND in fireOpts &&
                WidgetCommand.FAST_FORWARD in fireOpts &&
                WidgetCommand.KEYBOARD in fireOpts
        )
        assertFalse(
            WidgetCommand.INPUT in fireOpts ||
                WidgetCommand.SCREEN_OFF in fireOpts ||
                WidgetCommand.PREV_TRACK in fireOpts ||
                WidgetCommand.STOP in fireOpts ||
                WidgetCommand.SEARCH in fireOpts ||
                WidgetCommand.AMBIENT in fireOpts ||
                WidgetCommand.FIND_REMOTE in fireOpts
        )
        assertEquals(WidgetCommand.MUTE, WidgetCommand.dpadTopRightFor(fireTv))
        assertFalse(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, fireTv))

        // Vizio: Input + Live Input overlay + Ch+/- + Captions; NO Keyboard, NO Screen Off, NO Ambient, NO Find Remote
        val vizioOpts = WidgetCommand.miniPickerOptionsFor(vizio)
        assertTrue(
            WidgetCommand.INPUT in vizioOpts &&
                WidgetCommand.POWER in vizioOpts &&
                WidgetCommand.CH_UP in vizioOpts &&
                WidgetCommand.CAPTIONS in vizioOpts
        )
        assertFalse(
            WidgetCommand.SCREEN_OFF in vizioOpts ||
                WidgetCommand.PREV_TRACK in vizioOpts ||
                WidgetCommand.KEYBOARD in vizioOpts ||
                WidgetCommand.AMBIENT in vizioOpts
        )
        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(vizio))
        assertTrue(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, vizio))

        // Sony: Input + Live Input overlay + Ch+/- + Captions + TV Guide + Stop + Keyboard + Screen Off; NO Ambient/Find Remote
        val sonyOpts = WidgetCommand.miniPickerOptionsFor(sony)
        assertTrue(
            WidgetCommand.INPUT in sonyOpts &&
                WidgetCommand.POWER in sonyOpts &&
                WidgetCommand.CH_UP in sonyOpts &&
                WidgetCommand.CAPTIONS in sonyOpts &&
                WidgetCommand.TV_GUIDE in sonyOpts &&
                WidgetCommand.STOP in sonyOpts &&
                WidgetCommand.KEYBOARD in sonyOpts &&
                WidgetCommand.SCREEN_OFF in sonyOpts
        )
        assertFalse(
            WidgetCommand.PREV_TRACK in sonyOpts ||
                WidgetCommand.AMBIENT in sonyOpts ||
                WidgetCommand.FIND_REMOTE in sonyOpts
        )
        assertEquals(WidgetCommand.INPUT, WidgetCommand.dpadTopRightFor(sony))
        assertTrue(WidgetCommand.requiresInputOverlay(WidgetCommand.INPUT, sony))

        // Kodi: NO Power, NO Input, NO Screen Off, NO Ch+/-; HAS Stop, Subtitles (CAPTIONS), Prev/Next, Rew/FF, Keyboard, Add-ons
        val kodiOpts = WidgetCommand.miniPickerOptionsFor(kodi)
        assertFalse(
            WidgetCommand.POWER in kodiOpts ||
                WidgetCommand.INPUT in kodiOpts ||
                WidgetCommand.SCREEN_OFF in kodiOpts ||
                WidgetCommand.CH_UP in kodiOpts
        )
        assertTrue(
            WidgetCommand.PREV_TRACK in kodiOpts &&
                WidgetCommand.NEXT_TRACK in kodiOpts &&
                WidgetCommand.STOP in kodiOpts &&
                WidgetCommand.CAPTIONS in kodiOpts &&
                WidgetCommand.KEYBOARD in kodiOpts &&
                WidgetCommand.APP_SHORTCUTS in kodiOpts
        )
        assertEquals(com.nic.lgpower.R.string.action_subtitles, WidgetCommand.CAPTIONS.labelResFor(DeviceCapabilities.KODI))
        assertEquals(WidgetCommand.MUTE, WidgetCommand.dpadTopRightFor(kodi))
        assertFalse(WidgetCommand.POWER in WidgetCommand.defaultMiniButtonsFor(kodi))

        // Brand-exclusive widget commands stay strictly scoped to their own brands
        assertTrue(WidgetCommand.AMBIENT in WidgetCommand.miniPickerOptionsFor(samsungTv))
        assertFalse(WidgetCommand.AMBIENT in WidgetCommand.miniPickerOptionsFor(lgTv))
        assertTrue(WidgetCommand.INSTANT_REPLAY in WidgetCommand.miniPickerOptionsFor(rokuTv))
        assertTrue(WidgetCommand.FIND_REMOTE in WidgetCommand.miniPickerOptionsFor(rokuTv))
        assertTrue(WidgetCommand.SEARCH in WidgetCommand.miniPickerOptionsFor(rokuTv))
        assertFalse(WidgetCommand.FIND_REMOTE in WidgetCommand.miniPickerOptionsFor(samsungTv))
        // Shield & Android TV exclude voice-only Search, non-stock Stop, and redundant Device Settings,
        // while allowing optional Ch+/- for Live TV / IPTV apps
        val shieldOpts = WidgetCommand.miniPickerOptionsFor(shield)
        assertTrue(WidgetCommand.CH_UP in shieldOpts && WidgetCommand.CH_DOWN in shieldOpts)
        assertFalse(
            WidgetCommand.DEVICE_SETTINGS in shieldOpts ||
                WidgetCommand.SEARCH in shieldOpts ||
                WidgetCommand.STOP in shieldOpts
        )
        assertFalse(WidgetCommand.DEVICE_SETTINGS in WidgetCommand.miniPickerOptionsFor(androidTv))
        assertFalse(WidgetCommand.SEARCH in WidgetCommand.miniPickerOptionsFor(androidTv))
    }
}
