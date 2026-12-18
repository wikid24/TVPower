package com.nic.lgpower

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
    fun consumerReportEncodesVariableBitmaskForMediaAndMute() {
        val buf = ByteArray(1)
        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_PLAY_PAUSE)
        assertArrayEquals(byteArrayOf(0x01), buf)

        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_MUTE)
        assertArrayEquals(byteArrayOf(0x10), buf)

        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_VOL_UP)
        assertArrayEquals(byteArrayOf(0x20), buf)

        HidProtocol.fillConsumerReport(buf, HidProtocol.CONSUMER_VOL_DOWN)
        assertArrayEquals(byteArrayOf(0x40), buf)

        // Verify descriptor declares Mute (0x09, 0xE2) inside the Variable Consumer Control report
        val desc = HidProtocol.DESCRIPTOR
        assertTrue(desc.indices.any { i -> i + 1 < desc.size && desc[i] == 0x09.toByte() && desc[i + 1] == 0xE2.toByte() })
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
}
