package com.nic.lgpower.devices.pc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidProtocolTest {

    @Test
    fun descriptorContainsKeyboardMouseAndConsumerReports() {
        val desc = HidProtocol.DESCRIPTOR
        assertTrue("Descriptor should be compact", desc.size in 100..220)
        // Verify Report ID tags (0x85 <id>) for Keyboard (1), Mouse (2), Consumer (3)
        fun hasReportId(id: Int): Boolean {
            for (i in 0 until desc.size - 1) {
                if (desc[i] == 0x85.toByte() && desc[i + 1] == id.toByte()) return true
            }
            return false
        }
        assertTrue(hasReportId(HidProtocol.REPORT_ID_KEYBOARD))
        assertTrue(hasReportId(HidProtocol.REPORT_ID_MOUSE))
        assertTrue(hasReportId(HidProtocol.REPORT_ID_CONSUMER))
        // Boot Keyboard Logical Max (0x25, 0x65) and Usage Max (0x29, 0x65) for Windows 10 hidparse.sys
        assertTrue(desc.indices.any { i -> i + 1 < desc.size && desc[i] == 0x25.toByte() && desc[i + 1] == 0x65.toByte() })
        assertTrue(desc.indices.any { i -> i + 1 < desc.size && desc[i] == 0x29.toByte() && desc[i + 1] == 0x65.toByte() })
        assertEquals(0xC0.toByte(), desc.last())
    }

    @Test
    fun mouseReportPacksButtonsAndClampsDeltas() {
        val buf = ByteArray(5)
        HidProtocol.fillMouseReport(
            buf,
            buttons = HidProtocol.MOUSE_LEFT or HidProtocol.MOUSE_RIGHT,
            dx = 250,
            dy = -300,
            wheel = 5,
            pan = -3,
        )
        assertArrayEquals(
            byteArrayOf(0x03, 127, (-127).toByte(), 5, (-3).toByte()),
            buf,
        )
    }

    @Test
    fun keyboardReportPacksModifiersAndSixKeySlots() {
        val buf = ByteArray(8)
        HidProtocol.fillKeyboardReport(
            buf,
            modifiers = HidProtocol.MOD_LEFT_ALT,
            keyCodes = intArrayOf(0x3D), // F4
        )
        assertArrayEquals(
            byteArrayOf(HidProtocol.MOD_LEFT_ALT.toByte(), 0, 0x3D, 0, 0, 0, 0, 0),
            buf,
        )
    }

    @Test
    fun consumerReportEncodesLittleEndianUsageForMediaAndVolume() {
        val buf = ByteArray(2)
        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_PLAY_PAUSE)
        assertArrayEquals(byteArrayOf(0xCD.toByte(), 0x00), buf)

        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_MUTE)
        assertArrayEquals(byteArrayOf(0xE2.toByte(), 0x00), buf)

        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_VOL_UP)
        assertArrayEquals(byteArrayOf(0xE9.toByte(), 0x00), buf)

        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_VOL_DOWN)
        assertArrayEquals(byteArrayOf(0xEA.toByte(), 0x00), buf)
    }

    @Test
    fun charToHidMapsLettersDigitsSymbolsAndControlChars() {
        assertEquals(HidProtocol.MOD_NONE to 0x04, HidProtocol.charToHid('a'))
        assertEquals(HidProtocol.MOD_LEFT_SHIFT to 0x04, HidProtocol.charToHid('A'))
        assertEquals(HidProtocol.MOD_NONE to 0x1D, HidProtocol.charToHid('z'))
        assertEquals(HidProtocol.MOD_NONE to 0x1E, HidProtocol.charToHid('1'))
        assertEquals(HidProtocol.MOD_NONE to 0x27, HidProtocol.charToHid('0'))
        assertEquals(HidProtocol.MOD_LEFT_SHIFT to 0x1F, HidProtocol.charToHid('@'))
        assertEquals(HidProtocol.MOD_NONE to HidProtocol.KEY_ENTER, HidProtocol.charToHid('\n'))
        assertEquals(HidProtocol.MOD_NONE to HidProtocol.KEY_BACKSPACE, HidProtocol.charToHid('\b'))
        assertEquals(HidProtocol.MOD_NONE to HidProtocol.KEY_SPACE, HidProtocol.charToHid(' '))
    }

    @Test
    fun parseShortcutHandlesCommonAndComplexCombos() {
        val altF4 = HidProtocol.parseShortcut("Alt+F4") as HidProtocol.ParsedShortcut.KeyCombo
        assertEquals(HidProtocol.MOD_LEFT_ALT, altF4.modifiers)
        assertArrayEquals(intArrayOf(0x3D), altF4.keyCodes)

        val winShiftLeft = HidProtocol.parseShortcut("Win+Shift+Left") as HidProtocol.ParsedShortcut.KeyCombo
        assertEquals(HidProtocol.MOD_LEFT_GUI or HidProtocol.MOD_LEFT_SHIFT, winShiftLeft.modifiers)
        assertArrayEquals(intArrayOf(HidProtocol.KEY_LEFT), winShiftLeft.keyCodes)

        val ctrlShiftEsc = HidProtocol.parseShortcut("Ctrl+Shift+Esc") as HidProtocol.ParsedShortcut.KeyCombo
        assertEquals(HidProtocol.MOD_LEFT_CTRL or HidProtocol.MOD_LEFT_SHIFT, ctrlShiftEsc.modifiers)
        assertArrayEquals(intArrayOf(HidProtocol.KEY_ESC), ctrlShiftEsc.keyCodes)

        val ctrlPlus = HidProtocol.parseShortcut("Ctrl++") as HidProtocol.ParsedShortcut.KeyCombo
        assertEquals(HidProtocol.MOD_LEFT_CTRL, ctrlPlus.modifiers)
        assertArrayEquals(intArrayOf(0x2E), ctrlPlus.keyCodes)

        val ctrlSpacePlus = HidProtocol.parseShortcut("Ctrl + +") as HidProtocol.ParsedShortcut.KeyCombo
        assertEquals(HidProtocol.MOD_LEFT_CTRL, ctrlSpacePlus.modifiers)
        assertArrayEquals(intArrayOf(0x2E), ctrlSpacePlus.keyCodes)

        val cmdSpace = HidProtocol.parseShortcut("Cmd+Space") as HidProtocol.ParsedShortcut.KeyCombo
        assertEquals(HidProtocol.MOD_LEFT_GUI, cmdSpace.modifiers)
        assertArrayEquals(intArrayOf(HidProtocol.KEY_SPACE), cmdSpace.keyCodes)

        val play = HidProtocol.parseShortcut("Play/Pause") as HidProtocol.ParsedShortcut.ConsumerKey
        assertEquals(HidProtocol.CONSUMER_PLAY_PAUSE, play.usage)

        val volUp = HidProtocol.parseShortcut("Vol+") as HidProtocol.ParsedShortcut.ConsumerKey
        assertEquals(HidProtocol.CONSUMER_VOL_UP, volUp.usage)

        val volDown = HidProtocol.parseShortcut("Vol-") as HidProtocol.ParsedShortcut.ConsumerKey
        assertEquals(HidProtocol.CONSUMER_VOL_DOWN, volDown.usage)

        assertNotNull(HidProtocol.parseShortcut("F12"))
        assertNull(HidProtocol.parseShortcut(""))
        assertNull(HidProtocol.parseShortcut("   "))
        assertNull(HidProtocol.parseShortcut("Alt+NotARealKey"))
    }

    @Test
    fun compactLabelFormatsShortReadableButtonText() {
        assertEquals("Alt+F4", HidProtocol.compactLabel("alt+f4"))
        assertEquals("Win+Shift+←", HidProtocol.compactLabel("win+shift+left"))
        assertEquals("Ctrl+Shift+Esc", HidProtocol.compactLabel("control + shift + escape"))
        assertEquals("Vol+", HidProtocol.compactLabel("volup"))
        assertEquals("Win+PrtSc", HidProtocol.compactLabel("win+printscreen"))
        assertEquals("ScrLk", HidProtocol.compactLabel("scrlk"))
    }

    @Test
    fun allNavAndFunctionSpecialKeysParseToMatchingHidCodes() {
        for (key in HidProtocol.NAV_SPECIAL_KEYS + HidProtocol.FUNCTION_KEYS) {
            val parsed = HidProtocol.parseShortcut(key.token) as? HidProtocol.ParsedShortcut.KeyCombo
            assertNotNull("Failed to parse ${key.token}", parsed)
            assertEquals(0, parsed!!.modifiers)
            assertArrayEquals(intArrayOf(key.keyCode), parsed.keyCodes)

            val withMod = HidProtocol.parseShortcut("Alt+${key.token}") as? HidProtocol.ParsedShortcut.KeyCombo
            assertNotNull("Failed to parse Alt+${key.token}", withMod)
            assertEquals(HidProtocol.MOD_LEFT_ALT, withMod!!.modifiers)
            assertArrayEquals(intArrayOf(key.keyCode), withMod.keyCodes)
        }
    }

    @Test
    fun bluetoothNameUsesPhoneOsPreferredNameDirectly() {
        assertEquals(
            "Pixel 8",
            BluetoothHidClient.resolveOsDeviceName(adapterName = "Pixel 8", deviceName = "Pixel 8", manufacturer = "Google", model = "Pixel 8")
        )
        assertEquals(
            "Nick's Phone",
            BluetoothHidClient.resolveOsDeviceName(adapterName = null, deviceName = "Nick's Phone", manufacturer = "Google", model = "Pixel 8")
        )
        assertEquals(
            "Samsung SM-S928U",
            BluetoothHidClient.resolveOsDeviceName(adapterName = null, deviceName = null, manufacturer = "samsung", model = "SM-S928U")
        )
        assertEquals(
            "OnePlus 13",
            BluetoothHidClient.resolveOsDeviceName(adapterName = null, deviceName = null, manufacturer = "OnePlus", model = "OnePlus 13")
        )
    }

    @Test
    fun deduplicateNearbyHostsPrefersClassicComputerMacOverDuplicateBleEntries() {
        val rpaEntry = BluetoothHidClient.NearbyHost(
            address = "4E:11:22:33:44:55",
            name = "DEREK-PC3",
            deviceType = 0, // DEVICE_TYPE_UNKNOWN
            majorClass = 0x1F00, // UNCATEGORIZED
        )
        val leEntry = BluetoothHidClient.NearbyHost(
            address = "62:AA:BB:CC:DD:EE",
            name = "DEREK-PC3",
            deviceType = 2, // DEVICE_TYPE_LE
            majorClass = 0x0100,
        )
        val classicPc = BluetoothHidClient.NearbyHost(
            address = "AA:BB:CC:11:22:33",
            name = "DEREK-PC3",
            deviceType = 1, // DEVICE_TYPE_CLASSIC
            majorClass = 0x0100, // COMPUTER
        )
        val otherHost = BluetoothHidClient.NearbyHost(
            address = "11:22:33:44:55:66",
            name = "Living Room HTPC",
            deviceType = 3, // DEVICE_TYPE_DUAL
            majorClass = 0x0100,
        )

        val result = BluetoothHidClient.deduplicateNearbyHosts(listOf(rpaEntry, leEntry, classicPc, otherHost))
        assertEquals(2, result.size)
        assertEquals("AA:BB:CC:11:22:33", result[0].address)
        assertEquals("11:22:33:44:55:66", result[1].address)
    }

    @Test
    fun normalizeBluetoothAddressTrimsAndUppercasesMac() {
        assertEquals("AA:BB:CC:11:22:33", BluetoothHidClient.normalizeAddress("  aa:bb:cc:11:22:33 \n"))
        assertEquals("", BluetoothHidClient.normalizeAddress("   "))
    }
}
