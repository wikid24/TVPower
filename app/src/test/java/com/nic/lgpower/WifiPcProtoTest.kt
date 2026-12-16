package com.nic.lgpower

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
    fun customCategoryOrderingAndCrossCategoryDragPreserveColorsAndCollapsedItems() {
        val gaming = PcShortcutStore.CategoryInfo("user_gaming", "Gaming", isBuiltIn = false)
        val all = PcShortcutStore.builtInCategories() + gaming
        val ordered = PcShortcutStore.parseCategoryOrderKeys("user_gaming,media,custom", all)
        assertEquals(
            listOf("user_gaming", "media", "custom", "display", "power"),
            ordered.map { it.key },
        )

        val copy = PcShortcutStore.Shortcut("1", "Copy", "Ctrl+C", "custom", color = 0xFF34C759.toInt())
        val prev = PcShortcutStore.Shortcut("2", "Prev", "Prev", "media", color = null)
        val lock = PcShortcutStore.Shortcut("3", "Lock", PcShortcutStore.SystemAction.LOCK.spec, "power", color = 0xFFFF9F0A.toInt())

        // Simulate user dragging "Copy" from "custom" into "user_gaming" while "power" is collapsed
        val rowsAfterDrag = listOf(
            PcShortcutSettingsAdapter.Row.CategoryHeader(gaming, count = 0, visible = true, expanded = true),
            PcShortcutSettingsAdapter.Row.ShortcutItem(copy, isLastInCategory = true),
            PcShortcutSettingsAdapter.Row.CategoryHeader(PcShortcutStore.CategoryInfo("media", "Media", true), 1, true, true),
            PcShortcutSettingsAdapter.Row.ShortcutItem(prev, isLastInCategory = true),
            PcShortcutSettingsAdapter.Row.CategoryHeader(PcShortcutStore.CategoryInfo("custom", "Shortcuts", true), 1, true, true),
            PcShortcutSettingsAdapter.Row.EmptyDropZone("custom"),
            PcShortcutSettingsAdapter.Row.CategoryHeader(PcShortcutStore.CategoryInfo("power", "Power", true), 1, true, false),
        )

        assertEquals(
            listOf("user_gaming", "media", "custom", "power"),
            PcShortcutSettingsAdapter.extractCategoryOrder(rowsAfterDrag),
        )

        val extracted = PcShortcutSettingsAdapter.extractShortcutsWithCrossCategoryMoves(
            rows = rowsAfterDrag,
            collapsedShortcutsByCat = mapOf("power" to listOf(lock)),
        )
        val movedCopy = extracted.first { it.id == "1" }
        assertEquals("user_gaming", movedCopy.categoryKey)
        assertEquals(0xFF34C759.toInt(), movedCopy.color)
        assertEquals("media", extracted.first { it.id == "2" }.categoryKey)
        assertEquals("power", extracted.first { it.id == "3" }.categoryKey)
    }

    @Test
    fun resetDefaultCategoriesRestoresBuiltInsWhileKeepingCustomCategories() {
        val customShortcut = PcShortcutStore.Shortcut("g1", "Steam", "Alt+Tab", "user_gaming", color = 0xFF4D96FF.toInt())
        val modifiedBuiltin = PcShortcutStore.Shortcut("c1", "Customised", "Ctrl+Z", "custom", color = 0xFFFF6B6B.toInt())

        val reset = PcShortcutStore.buildResetDefaultShortcuts(
            existing = listOf(modifiedBuiltin, customShortcut),
            customCategoryKeys = setOf("user_gaming"),
        )
        // Custom category shortcut is preserved with its color
        val kept = reset.firstOrNull { it.id == "g1" }
        assertNotNull(kept)
        assertEquals("user_gaming", kept!!.categoryKey)
        assertEquals(0xFF4D96FF.toInt(), kept.color)

        // Modified built-in is replaced by fresh default built-ins with null (default) colors
        assertTrue(reset.none { it.id == "c1" })
        val builtIns = reset.filter { it.categoryKey != "user_gaming" }
        assertTrue(builtIns.any { it.categoryKey == "custom" })
        assertTrue(builtIns.any { it.categoryKey == "media" })
        assertTrue(builtIns.any { it.categoryKey == "display" })
        assertTrue(builtIns.any { it.categoryKey == "power" })
        assertTrue(builtIns.all { it.color == null })
    }
}
