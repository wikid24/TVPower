package com.nic.lgpower.devices.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcKeyboardLogicTest {

    /** Simulates applying [edit] onto a remote PC text buffer to verify exact final text & caret. */
    private fun applyOnRemotePc(text: String, cursor: Int, edit: PcKeyboardLogic.CursorEdit): Pair<String, Int> {
        var pos = cursor
        if (edit.cursorDelta < 0) {
            pos = Character.offsetByCodePoints(text, pos, edit.cursorDelta)
        } else if (edit.cursorDelta > 0) {
            pos = Character.offsetByCodePoints(text, pos, edit.cursorDelta)
        }
        var buf = text
        if (edit.backspaces > 0) {
            val delStart = Character.offsetByCodePoints(buf, pos, -edit.backspaces)
            buf = buf.removeRange(delStart, pos)
            pos = delStart
        }
        if (edit.textToType.isNotEmpty()) {
            buf = buf.substring(0, pos) + edit.textToType + buf.substring(pos)
            pos += edit.textToType.length
        }
        return buf to pos
    }

    @Test
    fun normalAppendAndSingleBackspace_flushImmediatelyWithZeroArrows() {
        val e1 = PcKeyboardLogic.computeCursorEdit("hello", "hello!", previousCursor = 5, currentSelectionEnd = 6)
        assertEquals(0, e1.cursorDelta)
        assertEquals(0, e1.backspaces)
        assertEquals("!", e1.textToType)
        assertEquals(6, e1.newCursor)
        assertFalse(e1.shouldCoalesce)

        val e2 = PcKeyboardLogic.computeCursorEdit("hello!", "hello", previousCursor = 6, currentSelectionEnd = 5)
        assertEquals(0, e2.cursorDelta)
        assertEquals(1, e2.backspaces)
        assertEquals("", e2.textToType)
        assertEquals(5, e2.newCursor)
        assertFalse(e2.shouldCoalesce)
    }

    @Test
    fun midSentenceEdit_movesCursorOnceAndNeverRetypesTail() {
        val original = "The quick brwon fox jumps over the lazy dog and runs across the entire wide green meadow."
        val fixed    = "The quick brown fox jumps over the lazy dog and runs across the entire wide green meadow."

        val edit = PcKeyboardLogic.computeCursorEdit(
            previous = original,
            current = fixed,
            previousCursor = original.length,
            currentSelectionEnd = 15,
        )
        // Must NOT backspace the entire 75+ char tail; only replaces "wo" -> "ow"!
        assertEquals(2, edit.backspaces)
        assertEquals("ow", edit.textToType)
        assertTrue(edit.cursorDelta < 0)
        assertTrue(edit.shouldCoalesce)

        val (remoteText, remoteCursor) = applyOnRemotePc(original, original.length, edit)
        assertEquals(fixed, remoteText)
        assertEquals(edit.newCursor, remoteCursor)

        // Follow-up edit right at the new caret needs ZERO cursor arrows and ZERO tail re-typing!
        val nextText = "The quick brownish fox jumps over the lazy dog and runs across the entire wide green meadow."
        val e2 = PcKeyboardLogic.computeCursorEdit(
            previous = fixed,
            current = nextText,
            previousCursor = remoteCursor,
            currentSelectionEnd = 18,
        )
        assertEquals(1, e2.cursorDelta) // only moves 1 char past 'n'
        assertEquals(0, e2.backspaces)
        assertEquals("ish", e2.textToType)
        val (remoteText2, remoteCursor2) = applyOnRemotePc(remoteText, remoteCursor, e2)
        assertEquals(nextText, remoteText2)
        assertEquals(e2.newCursor, remoteCursor2)
    }

    @Test
    fun repeatedCharacters_usesSelectionEndToLandAtExactCaret() {
        val edit = PcKeyboardLogic.computeCursorEdit(
            previous = "book",
            current = "boook",
            previousCursor = 4,
            currentSelectionEnd = 2,
        )
        assertEquals(-3, edit.cursorDelta)
        assertEquals(0, edit.backspaces)
        assertEquals("o", edit.textToType)
        assertEquals(2, edit.newCursor)
        val (text, pos) = applyOnRemotePc("book", 4, edit)
        assertEquals("boook", text)
        assertEquals(2, pos)

        // Repeated-character deletion also disambiguates cleanly
        val delEdit = PcKeyboardLogic.computeCursorEdit(
            previous = "boook",
            current = "book",
            previousCursor = 5,
            currentSelectionEnd = 1,
        )
        assertEquals(-3, delEdit.cursorDelta)
        assertEquals(1, delEdit.backspaces)
        assertEquals("", delEdit.textToType)
        assertEquals(1, delEdit.newCursor)
        assertEquals("book" to 1, applyOnRemotePc("boook", 5, delEdit))
    }

    @Test
    fun gboardAutocorrectAtCaret_flushesImmediatelyAndStraySelectionDoesNotClobberPrefix() {
        val autocorrect = PcKeyboardLogic.computeCursorEdit(
            previous = "outpuling",
            current = "outputting ",
            previousCursor = 9,
            currentSelectionEnd = 11,
        )
        assertEquals(0, autocorrect.cursorDelta)
        assertEquals(4, autocorrect.backspaces)
        assertEquals("tting ", autocorrect.textToType)
        assertFalse("Autocorrect at current caret should flush immediately", autocorrect.shouldCoalesce)
        assertEquals("outputting " to 11, applyOnRemotePc("outpuling", 9, autocorrect))

        // If cursor moved elsewhere before flush, stray selectionEnd must NOT turn a 2-char fix into a full retype
        val straySel = PcKeyboardLogic.computeCursorEdit(
            previous = "hello wrold",
            current = "hello world",
            previousCursor = 11,
            currentSelectionEnd = 2,
        )
        assertEquals(2, straySel.backspaces)
        assertEquals("or", straySel.textToType)
        assertEquals("hello world" to 9, applyOnRemotePc("hello wrold", 11, straySel))
    }

    @Test
    fun jumpingBackToEndAfterMidSentenceEdit_usesRightArrowsOnly() {
        val s1 = "Hello big world"
        val s2 = "Hello big world!"
        val edit = PcKeyboardLogic.computeCursorEdit(
            previous = s1,
            current = s2,
            previousCursor = 10, // after "Hello big "
            currentSelectionEnd = 16,
        )
        assertEquals(5, edit.cursorDelta) // moves right over "world"
        assertEquals(0, edit.backspaces)
        assertEquals("!", edit.textToType)
        val (text, pos) = applyOnRemotePc(s1, 10, edit)
        assertEquals(s2, text)
        assertEquals(16, pos)
    }

    @Test
    fun emojiSurrogatePairs_countSingleCodePointSteps() {
        val s1 = "Hi 😀 world"
        val s2 = "Hi 😀 there world"
        val edit = PcKeyboardLogic.computeCursorEdit(
            previous = s1,
            current = s2,
            previousCursor = s1.length,
            currentSelectionEnd = 12,
        )
        assertEquals(-5, edit.cursorDelta) // "world" = 5 code points
        assertEquals(0, edit.backspaces)
        assertEquals("there ", edit.textToType)
        val (text, pos) = applyOnRemotePc(s1, s1.length, edit)
        assertEquals(s2, text)
        assertEquals(edit.newCursor, pos)
    }

    @Test
    fun wifiPcProtoKeyRepeatPayload_encodesModsCodeAndCount() {
        val p = WifiPcProto.keyRepeatPayload(HidProtocol.KEY_LEFT, count = 84, modifiers = 0)
        assertEquals(4, p.size)
        assertEquals(0, p[0].toInt() and 0xFF)
        assertEquals(HidProtocol.KEY_LEFT, p[1].toInt() and 0xFF)
        assertEquals(0, p[2].toInt() and 0xFF)
        assertEquals(84, p[3].toInt() and 0xFF)
    }
}
