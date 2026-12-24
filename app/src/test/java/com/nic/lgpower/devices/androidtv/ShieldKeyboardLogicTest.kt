package com.nic.lgpower.devices.androidtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShieldKeyboardLogicTest {

    /**
     * Simulates Android TV's verified `AtvRemote` (`RemoteImeBatchEdit`) semantics:
     * - When `start < end`, replaces `[start, end)` with `value` and moves cursor to `start + value.length`.
     * - When `start == end`, inserts `value` at the TV's current cursor position and advances cursor.
     */
    private fun applySimulatedTvEdit(
        currentText: String,
        cursor: Int,
        edit: ShieldKeyboardLogic.RangeEdit,
    ): Pair<String, Int> {
        return if (edit.start < edit.end) {
            val s = edit.start.coerceIn(0, currentText.length)
            val e = edit.end.coerceIn(s, currentText.length)
            val next = currentText.substring(0, s) + edit.value + currentText.substring(e)
            next to (s + edit.value.length)
        } else {
            val pos = cursor.coerceIn(0, currentText.length)
            val next = currentText.substring(0, pos) + edit.value + currentText.substring(pos)
            next to (pos + edit.value.length)
        }
    }

    @Test
    fun noOpReturnsNull() {
        assertNull(ShieldKeyboardLogic.computeRangeEdit("hello", "hello"))
        assertNull(ShieldKeyboardLogic.computeRangeEdit("", ""))
    }

    @Test
    fun pureAppendAtEndUsesZeroWidthAppendWhenCursorAtEnd() {
        val edit = ShieldKeyboardLogic.computeRangeEdit("hell", "hello", 4, 4)!!
        assertEquals(ShieldKeyboardLogic.RangeEdit(4, 4, "o"), edit)
        assertEquals("hello" to 5, applySimulatedTvEdit("hell", 4, edit))
    }

    @Test
    fun pureAppendFromEmptyStartsAtZero() {
        val edit = ShieldKeyboardLogic.computeRangeEdit("", "matrix", 0, 0)!!
        assertEquals(ShieldKeyboardLogic.RangeEdit(0, 0, "matrix"), edit)
        assertEquals("matrix" to 6, applySimulatedTvEdit("", 0, edit))
    }

    @Test
    fun appendAtEndWhenTvCursorIsMidSentenceUsesAnchorToForceEndPosition() {
        // After a mid-sentence edit, TV cursor may sit at index 5 while user taps end to type '!'
        val edit = ShieldKeyboardLogic.computeRangeEdit("hello world", "hello world!", 5, 5)!!
        assertTrue("start < end required to move TV cursor", edit.start < edit.end)
        assertEquals("hello world!" to 12, applySimulatedTvEdit("hello world", 5, edit))
    }

    @Test
    fun midSentenceInsertUsesAnchorRangeAndPreservesTail() {
        val edit = ShieldKeyboardLogic.computeRangeEdit("hello world", "hello big world", 11, 11)!!
        assertTrue(edit.start < edit.end)
        val (result, cursor) = applySimulatedTvEdit("hello world", 11, edit)
        assertEquals("hello big world", result)
        assertEquals(10, cursor)
    }

    @Test
    fun insertAtStartOfNonEmptyFieldExpandsRightAnchor() {
        val edit = ShieldKeyboardLogic.computeRangeEdit("world", "hello world", 5, 5)!!
        assertEquals(0, edit.start)
        assertEquals(1, edit.end)
        assertEquals("hello w", edit.value)
        val (result, _) = applySimulatedTvEdit("world", 5, edit)
        assertEquals("hello world", result)
    }

    @Test
    fun midSentenceDeleteTrailingBackspaceAndFullClearUseAtomicRangeDeletes() {
        val midDel = ShieldKeyboardLogic.computeRangeEdit("hello big world", "hello world", 15, 15)!!
        assertEquals(ShieldKeyboardLogic.RangeEdit(6, 10, ""), midDel)
        assertEquals("hello world" to 6, applySimulatedTvEdit("hello big world", 15, midDel))

        val backDel = ShieldKeyboardLogic.computeRangeEdit("hello", "hell", 5, 5)!!
        assertEquals(ShieldKeyboardLogic.RangeEdit(4, 5, ""), backDel)
        assertEquals("hell" to 4, applySimulatedTvEdit("hello", 5, backDel))

        val clearAll = ShieldKeyboardLogic.computeRangeEdit("hello", "", 5, 5)!!
        assertEquals(ShieldKeyboardLogic.RangeEdit(0, 5, ""), clearAll)
        assertEquals("" to 0, applySimulatedTvEdit("hello", 5, clearAll))
    }

    @Test
    fun autocorrectAndDuplicateCharEditsConvergeAcrossMultiStepEditingSequence() {
        val steps = listOf(
            "h",
            "he",
            "hel",
            "helo",
            "helo wrld",
            "hello wrld",       // mid-sentence duplicate-char insert
            "hello world",      // mid-sentence insert
            "hello big world",  // mid-sentence word insert
            "hello big world!", // append at end while TV cursor was in middle
            "hey big world!",   // mid-sentence replacement at start
            "hey world!",       // mid-sentence deletion
            "world!",           // prefix deletion
            "",                 // full clear
        )
        var tvText = ""
        var tvCursor = 0
        for (target in steps) {
            val edit = ShieldKeyboardLogic.computeRangeEdit(tvText, target, tvCursor, tvCursor)!!
            val (nextText, nextCursor) = applySimulatedTvEdit(tvText, tvCursor, edit)
            assertEquals("Failed step -> '$target'", target, nextText)
            tvText = nextText
            tvCursor = nextCursor
        }
    }

    @Test
    fun surrogatePairEmojiIsNotSplitByAnchorExpansion() {
        val initial = "hi \uD83D\uDE00 world" // "hi 😀 world"
        val target = "hi \uD83D\uDE00! world"
        val edit = ShieldKeyboardLogic.computeRangeEdit(initial, target, initial.length, initial.length)!!
        assertTrue(edit.start < edit.end)
        val (result, _) = applySimulatedTvEdit(initial, initial.length, edit)
        assertEquals(target, result)
    }
}
