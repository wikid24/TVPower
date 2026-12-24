package com.nic.lgpower.devices.pc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class WifiPcProtoTest {

    @Test
    fun discoveryReplyParsesHostOsAndPorts() {
        val parsed = WifiPcProto.parseDiscoveryReply(
            "TVPOWER_PC_HERE|DESKTOP-42|windows|47891|47892|1\n",
            "192.168.1.50",
        )
        assertNotNull(parsed)
        assertEquals("192.168.1.50", parsed!!.ip)
        assertEquals("DESKTOP-42", parsed.hostname)
        assertEquals("windows", parsed.os)
        assertEquals(47891, parsed.tcpPort)
        assertEquals(47892, parsed.udpPort)
        assertEquals(1, parsed.version)

        assertNull(WifiPcProto.parseDiscoveryReply("OTHER_PROTO|foo|bar", "192.168.1.50"))
    }

    @Test
    fun udpMotionPacketRoundtripsAndMatchesRustWireFormat() {
        val key = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val raw = WifiPcProto.encodeUdpMotion(
            udpKey = key,
            seq = 0x01020304,
            dx = -120,
            dy = 450,
            wheel = -3,
            pan = 2,
        )
        assertEquals(WifiPcProto.UDP_PACKET_LEN, raw.size)
        assertEquals('T'.code.toByte(), raw[0])
        assertEquals('P'.code.toByte(), raw[1])
        assertArrayEquals(key, raw.copyOfRange(2, 10))
        // Big-endian seq
        assertEquals(0x01.toByte(), raw[10])
        assertEquals(0x02.toByte(), raw[11])
        assertEquals(0x03.toByte(), raw[12])
        assertEquals(0x04.toByte(), raw[13])

        val decoded = WifiPcProto.parseUdpMotion(raw)
        assertNotNull(decoded)
        assertArrayEquals(key, decoded!!.udpKey)
        assertEquals(0x01020304, decoded.seq)
        assertEquals(-120, decoded.dx)
        assertEquals(450, decoded.dy)
        assertEquals(-3, decoded.wheel)
        assertEquals(2, decoded.pan)
    }

    @Test
    fun tcpFramesAndPayloadsRoundtripCleanly() {
        val baos = ByteArrayOutputStream()
        WifiPcProto.writeFrame(baos, WifiPcProto.OP_KEY_COMBO, WifiPcProto.keyComboPayload(0x04, intArrayOf(0x3D)))
        WifiPcProto.writeFrame(baos, WifiPcProto.OP_TEXT_UTF8, WifiPcProto.textPayload("Hello TV Power!"))
        WifiPcProto.writeFrame(baos, WifiPcProto.OP_CONSUMER_TAP, WifiPcProto.consumerTapPayload(HidProtocol.CONSUMER_VOL_UP))
        WifiPcProto.writeFrame(baos, WifiPcProto.OP_RELEASE_ALL, WifiPcProto.EMPTY)

        val bais = ByteArrayInputStream(baos.toByteArray())

        val f1 = WifiPcProto.readFrame(bais)!!
        assertEquals(WifiPcProto.OP_KEY_COMBO, f1.op)
        assertArrayEquals(byteArrayOf(0x04, 0x01, 0x3D), f1.payload)

        val f2 = WifiPcProto.readFrame(bais)!!
        assertEquals(WifiPcProto.OP_TEXT_UTF8, f2.op)
        assertEquals("Hello TV Power!", String(f2.payload, Charsets.UTF_8))

        val f3 = WifiPcProto.readFrame(bais)!!
        assertEquals(WifiPcProto.OP_CONSUMER_TAP, f3.op)
        assertArrayEquals(byteArrayOf(0x00, 0xE9.toByte()), f3.payload)

        val f4 = WifiPcProto.readFrame(bais)!!
        assertEquals(WifiPcProto.OP_RELEASE_ALL, f4.op)
        assertEquals(0, f4.payload.size)

        assertNull(WifiPcProto.readFrame(bais))
    }

    @Test
    fun keyTapPayloadOrderMatchesRustProtocolModsFirstThenHidCode() {
        // pc-server/src/protocol.rs OP_KEY_TAP decodes payload[0] = mods, payload[1] = hid_code
        val leftArrow = WifiPcProto.keyTapPayload(hidCode = HidProtocol.KEY_LEFT, modifiers = 0)
        assertArrayEquals(byteArrayOf(0x00, HidProtocol.KEY_LEFT.toByte()), leftArrow)

        val ctrlTab = WifiPcProto.keyTapPayload(
            hidCode = HidProtocol.KEY_TAB,
            modifiers = HidProtocol.MOD_LEFT_CTRL,
        )
        assertArrayEquals(
            byteArrayOf(HidProtocol.MOD_LEFT_CTRL.toByte(), HidProtocol.KEY_TAB.toByte()),
            ctrlTab,
        )
    }

    @Test
    fun discoveryReplyParsesOptionalMacAndSysActionPayloadMatchesProtocol() {
        val withMac = WifiPcProto.parseDiscoveryReply(
            "TVPOWER_PC_HERE|DEREK-PC3|windows|47891|47892|1|AA:BB:CC:DD:EE:FF",
            "192.168.1.128",
        )
        assertNotNull(withMac)
        assertEquals("AA:BB:CC:DD:EE:FF", withMac!!.mac)

        assertArrayEquals(
            byteArrayOf(WifiPcProto.SYS_DISPLAY_EXTEND.toByte()),
            WifiPcProto.sysActionPayload(WifiPcProto.SYS_DISPLAY_EXTEND),
        )
        assertEquals(
            PcShortcutStore.Category.MEDIA,
            PcShortcutStore.defaultCategoryFor("Next"),
        )
        assertEquals(
            PcShortcutStore.Category.MEDIA,
            PcShortcutStore.defaultCategoryFor("Prev"),
        )
        assertEquals(
            PcShortcutStore.Category.DISPLAY,
            PcShortcutStore.defaultCategoryFor(PcShortcutStore.SystemAction.DISPLAY_CLONE.spec),
        )
        assertEquals(
            PcShortcutStore.Category.POWER,
            PcShortcutStore.defaultCategoryFor(PcShortcutStore.SystemAction.WAKE_ON_LAN.spec),
        )
    }

    @Test
    fun categoryOrderParsingNormalizesDuplicatesAndMissingCategories() {
        assertEquals(
            listOf(
                PcShortcutStore.Category.CUSTOM,
                PcShortcutStore.Category.MEDIA,
                PcShortcutStore.Category.MISC,
                PcShortcutStore.Category.DISPLAY,
                PcShortcutStore.Category.POWER,
            ),
            PcShortcutStore.parseCategoryOrder(""),
        )
        assertEquals(
            listOf(
                PcShortcutStore.Category.POWER,
                PcShortcutStore.Category.MEDIA,
                PcShortcutStore.Category.CUSTOM,
                PcShortcutStore.Category.MISC,
                PcShortcutStore.Category.DISPLAY,
            ),
            PcShortcutStore.parseCategoryOrder("power, media, unknown, power"),
        )
    }

    @Test
    fun applyCategoryShortcutOrderPreservesOtherCategoriesAndUpdatesTargetOrder() {
        val c1 = PcShortcutStore.Shortcut("1", "Copy", "Ctrl+C", PcShortcutStore.Category.CUSTOM)
        val c2 = PcShortcutStore.Shortcut("2", "Paste", "Ctrl+V", PcShortcutStore.Category.CUSTOM)
        val m1 = PcShortcutStore.Shortcut("3", "Prev", "Prev", PcShortcutStore.Category.MEDIA)
        val m2 = PcShortcutStore.Shortcut("4", "Next", "Next", PcShortcutStore.Category.MEDIA)

        val reordered = PcShortcutStore.applyCategoryShortcutOrder(
            all = listOf(c1, c2, m1, m2),
            category = PcShortcutStore.Category.MEDIA,
            orderedCategoryItems = listOf(m2, m1),
        )
        assertEquals(listOf("1", "2"), reordered.filter { it.category == PcShortcutStore.Category.CUSTOM }.map { it.id })
        assertEquals(listOf("4", "3"), reordered.filter { it.category == PcShortcutStore.Category.MEDIA }.map { it.id })
        assertEquals("Ctrl+C", PcShortcutStore.displaySubtitleFor("Ctrl+C"))
        assertEquals("Display · Extend", PcShortcutStore.displaySubtitleFor(PcShortcutStore.SystemAction.DISPLAY_EXTEND.spec))
    }

    @Test
    fun customCategoryOrderingAndCrossCategoryDragPreserveCollapsedItems() {
        val gaming = PcShortcutStore.CategoryInfo("user_gaming", "Gaming", isBuiltIn = false)
        val all = PcShortcutStore.builtInCategories() + gaming
        val ordered = PcShortcutStore.parseCategoryOrderKeys("user_gaming,media,custom", all)
        assertEquals(
            listOf("user_gaming", "media", "custom", "misc", "display", "power"),
            ordered.map { it.key },
        )

        val copy = PcShortcutStore.Shortcut("1", "Copy", "Ctrl+C", "custom")
        val paste = PcShortcutStore.Shortcut("2", "Paste", "Ctrl+V", "custom")
        val undo = PcShortcutStore.Shortcut("3", "Undo", "Ctrl+Z", "custom")
        val prev = PcShortcutStore.Shortcut("4", "Prev", "Prev", "media")
        val lock = PcShortcutStore.Shortcut("5", "Lock", PcShortcutStore.SystemAction.LOCK.spec, "power")
        val initial = listOf(copy, paste, undo, prev, lock)

        // Same-category forward drag: Copy onto Undo -> [Paste, Undo, Copy]
        val forward = PcShortcutStore.moveShortcut(initial, draggedId = "1", targetCategoryKey = "custom", targetShortcutId = "3")
        assertEquals(listOf("2", "3", "1"), forward.filter { it.categoryKey == "custom" }.map { it.id })

        // Same-category backward drag: Undo onto Copy -> [Undo, Copy, Paste]
        val backward = PcShortcutStore.moveShortcut(initial, draggedId = "3", targetCategoryKey = "custom", targetShortcutId = "1")
        assertEquals(listOf("3", "1", "2"), backward.filter { it.categoryKey == "custom" }.map { it.id })

        // Cross-category drop onto empty custom category card ("user_gaming")
        val movedToCustom = PcShortcutStore.moveShortcut(initial, draggedId = "1", targetCategoryKey = "user_gaming", targetShortcutId = null)
        assertEquals("user_gaming", movedToCustom.first { it.id == "1" }.categoryKey)
        assertEquals("media", movedToCustom.first { it.id == "4" }.categoryKey)
        assertEquals("power", movedToCustom.first { it.id == "5" }.categoryKey)
    }

    @Test
    fun liveDragMovesBetweenTopBarAndMoreCategoriesAndReordersCategories() {
        val copy = PcShortcutStore.Shortcut("c1", "Copy", "Ctrl+C", "custom")
        val paste = PcShortcutStore.Shortcut("c2", "Paste", "Ctrl+V", "custom")
        val extend = PcShortcutStore.Shortcut("e1", "Extend", PcShortcutStore.SystemAction.DISPLAY_EXTEND.spec, "display")
        val lock = PcShortcutStore.Shortcut("p1", "Lock", PcShortcutStore.SystemAction.LOCK.spec, "power")
        val all = listOf(copy, paste, extend, lock)

        // Drag "Extend" from Display onto "Paste" in Top Bar -> lands right before Paste in Top Bar
        val promoted = PcShortcutStore.moveShortcut(all, draggedId = "e1", targetCategoryKey = "custom", targetShortcutId = "c2")
        assertEquals(listOf("c1", "e1", "c2"), promoted.filter { it.categoryKey == "custom" }.map { it.id })

        // Drag "Copy" from Top Bar onto Power category card -> moves to end of Power
        val demoted = PcShortcutStore.moveShortcut(promoted, draggedId = "c1", targetCategoryKey = "power", targetShortcutId = null)
        assertEquals(listOf("p1", "c1"), demoted.filter { it.categoryKey == "power" }.map { it.id })

        // Insertion-caret index moves: exact 0..N slot placement within & across categories
        val caretFirst = PcShortcutStore.moveShortcutToIndex(all, draggedId = "e1", targetCategoryKey = "custom", targetIndexInCategory = 0)
        assertEquals(listOf("e1", "c1", "c2"), caretFirst.filter { it.categoryKey == "custom" }.map { it.id })
        val caretMiddle = PcShortcutStore.moveShortcutToIndex(caretFirst, draggedId = "e1", targetCategoryKey = "custom", targetIndexInCategory = 1)
        assertEquals(listOf("c1", "e1", "c2"), caretMiddle.filter { it.categoryKey == "custom" }.map { it.id })
        val caretEnd = PcShortcutStore.moveShortcutToIndex(caretMiddle, draggedId = "c1", targetCategoryKey = "custom", targetIndexInCategory = 99)
        assertEquals(listOf("e1", "c2", "c1"), caretEnd.filter { it.categoryKey == "custom" }.map { it.id })

        // Category relative reordering keeps Top Bar anchored first and shifts secondary categories
        val baseOrder = listOf("custom", "pc_apps", "media", "misc", "display", "power")
        assertEquals(
            listOf("custom", "media", "pc_apps", "misc", "display", "power"),
            PcShortcutStore.moveCategoryRelative(baseOrder, "pc_apps", +1),
        )
        assertEquals(
            baseOrder,
            PcShortcutStore.moveCategoryRelative(baseOrder, "custom", +1),
        )

        // PC Apps & Games in-category reordering helper
        val apps = listOf("spotify", "steam", "chrome")
        assertEquals(
            listOf("steam", "chrome", "spotify"),
            PcShortcutStore.moveItemByIdToIndex(apps, "spotify", 2) { it },
        )
        assertEquals(
            listOf("chrome", "spotify", "steam"),
            PcShortcutStore.moveItemByIdToIndex(apps, "chrome", 0) { it },
        )
    }

    @Test
    fun resetDefaultCategoriesRestoresBuiltInsWhileKeepingCustomCategories() {
        val customShortcut = PcShortcutStore.Shortcut("g1", "Steam", "Alt+Tab", "user_gaming")
        val modifiedBuiltin = PcShortcutStore.Shortcut("c1", "Customised", "Ctrl+Z", "custom")

        val reset = PcShortcutStore.buildResetDefaultShortcuts(
            existing = listOf(modifiedBuiltin, customShortcut),
            customCategoryKeys = setOf("user_gaming"),
        )
        val kept = reset.firstOrNull { it.id == "g1" }
        assertNotNull(kept)
        assertEquals("user_gaming", kept!!.categoryKey)

        assertTrue(reset.none { it.id == "c1" })
        val builtIns = reset.filter { it.categoryKey != "user_gaming" }
        assertTrue(builtIns.any { it.categoryKey == "custom" })
        assertTrue(builtIns.any { it.categoryKey == "media" })
        assertTrue(builtIns.any { it.categoryKey == "misc" })
        assertTrue(builtIns.any { it.categoryKey == "display" })
        assertTrue(builtIns.any { it.categoryKey == "power" })
    }

    @Test
    fun pcModifierTwoTapTriggersDownThenUpAndLongPressLocks() {
        val win = HidProtocol.MOD_LEFT_GUI
        val off = PcKeyboardLogic.ModState(0, 0)

        // Tap 1: Off -> One-Shot (active = true -> sends Win DOWN)
        val afterTap1 = PcKeyboardLogic.nextModifierState(off, win, longPress = false)
        assertTrue(afterTap1.isActive(win))
        assertEquals(win, afterTap1.oneShot)
        assertEquals(0, afterTap1.locked)

        // Tap 2: One-Shot -> Off (active = false -> sends Win UP, triggering Start Menu in 2 taps!)
        val afterTap2 = PcKeyboardLogic.nextModifierState(afterTap1, win, longPress = false)
        assertEquals(0, afterTap2.oneShot)
        assertEquals(0, afterTap2.locked)
        assertTrue(!afterTap2.isActive(win))

        // Long-press: locks modifier until tapped or long-pressed again
        val locked = PcKeyboardLogic.nextModifierState(off, win, longPress = true)
        assertTrue(locked.isActive(win))
        assertEquals(win, locked.locked)
        val unlocked = PcKeyboardLogic.nextModifierState(locked, win, longPress = false)
        assertTrue(!unlocked.isActive(win))
    }

    @Test
    fun pcKeyboardTextDiffHandlesSwipeTypingAndAutocorrect() {
        // Swiping a whole word at once
        assertEquals(
            PcKeyboardLogic.TextDiff(backspaces = 0, textToType = "hello"),
            PcKeyboardLogic.computeTextDiff("", "hello"),
        )
        // Swiping a second word (IME adds space + word)
        assertEquals(
            PcKeyboardLogic.TextDiff(backspaces = 0, textToType = " world"),
            PcKeyboardLogic.computeTextDiff("hello", "hello world"),
        )
        // Autocorrect replacing suffix ("helo" -> "hello ")
        assertEquals(
            PcKeyboardLogic.TextDiff(backspaces = 1, textToType = "lo "),
            PcKeyboardLogic.computeTextDiff("helo", "hello "),
        )
        // Backspace deletion
        assertEquals(
            PcKeyboardLogic.TextDiff(backspaces = 1, textToType = ""),
            PcKeyboardLogic.computeTextDiff("hello", "hell"),
        )
    }

    @Test
    fun parseAppListJson_parsesSteamAndDesktopAppsSafely() {
        val raw = """
            [
              {"id":"steam:bigpicture","n":"Steam Big Picture","k":"steam"},
              {"id":"steam:1091500","n":"Cyberpunk 2077","k":"steam","s":"1091500"},
              {"id":"app:0123456789abcdef","n":"Spotify","k":"app"},
              {"id":"","n":"Broken","k":"app"}
            ]
        """.trimIndent()
        val parsed = WifiPcProto.parseAppListJson(raw)
        assertEquals(3, parsed.size)
        assertEquals("steam:bigpicture", parsed[0].id)
        assertEquals("Steam Big Picture", parsed[0].title)
        assertEquals(null, parsed[0].iconUrl)
        assertEquals("steam:1091500", parsed[1].id)
        assertEquals("Cyberpunk 2077", parsed[1].title)
        assertEquals(null, parsed[1].iconUrl)
        assertEquals("app:0123456789abcdef", parsed[2].id)
        assertEquals("Spotify", parsed[2].title)
        assertEquals(null, parsed[2].iconUrl)

        val payload = WifiPcProto.launchAppPayload("  steam:1091500  ")
        assertEquals("steam:1091500", String(payload))
    }

    @Test
    fun parseAudioStateAndNowPlayingJson_roundtripsCleanly() {
        val audioRaw = """
            {"v":68,"m":true,"a":"dev-2","d":[
              {"i":"dev-1","n":"Speakers (Realtek)","t":"speakers"},
              {"i":"dev-2","n":"Sony WH-1000XM5","t":"bt"}
            ]}
        """.trimIndent()
        val audio = WifiPcProto.parseAudioStateJson(audioRaw)!!
        assertEquals(68, audio.volume)
        assertTrue(audio.muted)
        assertEquals("dev-2", audio.activeId)
        assertEquals(2, audio.devices.size)
        assertEquals("bt", audio.devices[1].type)

        val npRaw = """{"p":true,"t":"Midnight City","a":"M83","s":"Spotify","pv":false,"nx":true}"""
        val np = WifiPcProto.parseNowPlayingJson(npRaw)!!
        assertTrue(np.playing)
        assertTrue(np.hasTrack)
        assertEquals("Midnight City", np.title)
        assertEquals("M83", np.artist)
        assertEquals("Spotify", np.source)
        assertTrue(!np.canPrev)
        assertTrue(np.canNext)

        val emptyNp = WifiPcProto.parseNowPlayingJson("""{"p":false,"t":"","a":"","s":""}""")!!
        assertTrue(!emptyNp.hasTrack)
    }

    @Test
    fun encodeUdpGamepadAndDeadzone_matchWireSpec() {
        val key = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val pkt = WifiPcProto.encodeUdpGamepad(
            udpKey = key,
            seq = 42,
            buttons = GamepadXInput.A or GamepadXInput.START,
            lt = 128,
            rt = 255,
            lx = -32768,
            ly = 32767,
            rx = 1000,
            ry = -1000,
        )
        assertEquals(WifiPcProto.UDP_GAMEPAD_PACKET_LEN, pkt.size)
        assertEquals(WifiPcProto.UDP_GAMEPAD_MAGIC_0, pkt[0])
        assertEquals(WifiPcProto.UDP_GAMEPAD_MAGIC_1, pkt[1])
        assertEquals(42, pkt[13].toInt() and 0xFF)
        assertEquals(128, pkt[16].toInt() and 0xFF)
        assertEquals(255, pkt[17].toInt() and 0xFF)

        val (dzX, dzY) = GamepadXInput.applyDeadzone(0.05f, -0.05f)
        assertEquals(0f, dzX, 0.0001f)
        assertEquals(0f, dzY, 0.0001f)
        assertEquals(32767, GamepadXInput.axisToShort(1f))
        assertEquals(-32767, GamepadXInput.axisToShort(-1f))

        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()
        val custom = GamepadPreset.FPS.defaultBindings().toMutableMap()
        custom[GamepadButton.A] = GamepadBinding.letter('J')
        GamepadPrefs.saveCustomBindings(prefs, custom)
        assertEquals(GamepadPreset.CUSTOM, GamepadPrefs.getPreset(prefs))
        val loaded = GamepadPrefs.loadBindings(prefs, GamepadPreset.CUSTOM)
        assertEquals(GamepadBinding.letter('J'), loaded[GamepadButton.A])
    }
}
