package com.nic.lgpower.devices.pc

/**
 * Pure diff & modifier-state helpers for the inline PC keyboard.
 */
object PcKeyboardLogic {

    data class TextDiff(val backspaces: Int, val textToType: String)

    /**
     * Minimal cursor-aware edit needed to transform [previous] (with PC caret at [previousCursor])
     * into [current] without deleting or re-typing the unchanged suffix after the edit point.
     *
     * - [cursorDelta]: negative = press LEFT `|cursorDelta|` times, positive = press RIGHT `cursorDelta` times
     * - [backspaces]: number of BACKSPACE presses after moving the caret
     * - [textToType]: exact substring to type after backspaces
     * - [newCursor]: resulting UTF-16 caret offset in [current]
     */
    data class CursorEdit(
        val cursorDelta: Int,
        val backspaces: Int,
        val textToType: String,
        val newCursor: Int,
    ) {
        val isNoOp: Boolean get() = cursorDelta == 0 && backspaces == 0 && textToType.isEmpty()

        /**
         * Typing, single backspaces, and Gboard autocorrect replacements right at the current PC
         * caret (`cursorDelta == 0`) flush immediately (0 ms). Only mid-string cursor jumps
         * (`cursorDelta != 0`) coalesce briefly so rapid mid-sentence edits move the PC caret ONCE.
         */
        val shouldCoalesce: Boolean get() = cursorDelta != 0
    }

    /**
     * Computes minimal backspaces + appended text needed to transform [previous] into [current]
     * from the end of the buffer (kept for simple append-only callers).
     */
    fun computeTextDiff(previous: String, current: String): TextDiff {
        val minLen = minOf(previous.length, current.length)
        var common = 0
        while (common < minLen && previous[common] == current[common]) {
            common++
        }
        return TextDiff(
            backspaces = previous.length - common,
            textToType = current.substring(common),
        )
    }

    /**
     * Computes the minimal cursor-aware edit transforming [previous] (with PC caret at
     * [previousCursor]) into [current] without touching the unchanged suffix.
     *
     * Passing Android's [currentSelectionEnd] disambiguates edits inside repeated characters
     * (e.g. `"boook"` -> `"book"`) so the PC caret lands at the exact Android caret position.
     */
    fun computeCursorEdit(
        previous: String,
        current: String,
        previousCursor: Int = previous.length,
        currentSelectionEnd: Int = -1,
    ): CursorEdit {
        val prevCursor = previousCursor.coerceIn(0, previous.length)
        if (previous == current) {
            return CursorEdit(0, 0, "", prevCursor)
        }

        val minLen = minOf(previous.length, current.length)
        var prefix = 0
        while (prefix < minLen && previous[prefix] == current[prefix]) {
            prefix++
        }

        // Disambiguate repeated-character insertions/deletions (e.g. "book" <-> "boook") using
        // Android's caret, ONLY when the surrounding text around selectionEnd actually matches so
        // a stray cursor tap elsewhere in the sentence never clobbers `prefix`.
        if (currentSelectionEnd in 0..current.length) {
            val delta = current.length - previous.length
            if (delta > 0) {
                val selBound = currentSelectionEnd - delta
                if (selBound in 0 until prefix &&
                    previous.substring(selBound) == current.substring(currentSelectionEnd)
                ) {
                    prefix = selBound
                }
            } else if (delta < 0) {
                val selBound = currentSelectionEnd
                val prevResume = selBound - delta
                if (selBound in 0 until prefix &&
                    prevResume <= previous.length &&
                    previous.substring(prevResume) == current.substring(selBound)
                ) {
                    prefix = selBound
                }
            }
        }

        // Never split a UTF-16 surrogate pair
        if (prefix > 0 && Character.isHighSurrogate(previous[prefix - 1])) {
            prefix--
        }

        var suffix = 0
        val maxSuffix = minLen - prefix
        while (suffix < maxSuffix &&
            previous[previous.length - 1 - suffix] == current[current.length - 1 - suffix]
        ) {
            suffix++
        }
        if (suffix > 0 && Character.isLowSurrogate(previous[previous.length - suffix])) {
            suffix--
        }

        val editEndInPrev = previous.length - suffix
        val editEndInCurr = current.length - suffix
        val cursorDelta = when {
            editEndInPrev < prevCursor -> -previous.codePointCount(editEndInPrev, prevCursor)
            editEndInPrev > prevCursor -> previous.codePointCount(prevCursor, editEndInPrev)
            else -> 0
        }
        val backspaces = previous.codePointCount(prefix, editEndInPrev)
        val insertText = current.substring(prefix, editEndInCurr)
        return CursorEdit(
            cursorDelta = cursorDelta,
            backspaces = backspaces,
            textToType = insertText,
            newCursor = editEndInCurr,
        )
    }

    data class ModState(val oneShot: Int, val locked: Int) {
        fun isActive(modBit: Int): Boolean = ((oneShot or locked) and modBit) != 0
    }

    /**
     * Modifier state transition:
     * - Short tap: Off -> One-Shot -> Off (so 2 taps cleanly sends Down then Up, e.g. Win key).
     * - Short tap when Locked: Locked -> Off.
     * - Long press: toggles Locked on/off (holds modifier across multiple keys/clicks).
     */
    fun nextModifierState(state: ModState, modBit: Int, longPress: Boolean): ModState {
        val isOneShot = (state.oneShot and modBit) != 0
        val isLocked = (state.locked and modBit) != 0
        return when {
            longPress -> {
                if (isLocked) {
                    ModState(state.oneShot, state.locked and modBit.inv())
                } else {
                    ModState(state.oneShot and modBit.inv(), state.locked or modBit)
                }
            }
            isLocked -> ModState(state.oneShot, state.locked and modBit.inv())
            isOneShot -> ModState(state.oneShot and modBit.inv(), state.locked)
            else -> ModState(state.oneShot or modBit, state.locked)
        }
    }
}
