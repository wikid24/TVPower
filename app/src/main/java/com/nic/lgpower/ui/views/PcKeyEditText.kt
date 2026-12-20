package com.nic.lgpower.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.appcompat.widget.AppCompatEditText
import com.nic.lgpower.R

/**
 * EditText for the inline PC keyboard dock that supports full Android IME features
 * (swipe/glide typing, autocorrect, predictions, and visible live text) while still
 * forwarding Backspace to the PC when the field is already empty.
 */
class PcKeyEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle,
) : AppCompatEditText(context, attrs, defStyleAttr) {

    var onEmptyBackspace: (() -> Unit)? = null
    var onImeBack: (() -> Unit)? = null

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event?.action == KeyEvent.ACTION_UP) {
            onImeBack?.let { callback ->
                callback.invoke()
                return true
            }
        }
        return super.onKeyPreIme(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && text.isNullOrEmpty()) {
                    repeat(beforeLength) { onEmptyBackspace?.invoke() }
                    return true
                }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_DEL &&
                    text.isNullOrEmpty()
                ) {
                    onEmptyBackspace?.invoke()
                    return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }
}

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
         * Normal single-character typing or single-character backspace right at the current PC
         * caret flushes immediately (0 ms). Cursor jumps or multi-char replacements coalesce briefly
         * so rapid mid-sentence corrections send ONE concise edit instead of cascading repeatedly.
         */
        val shouldCoalesce: Boolean get() = cursorDelta != 0 || backspaces > 1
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

        // Disambiguate repeated-character edits using the Android EditText's caret when valid
        if (currentSelectionEnd in 0..current.length) {
            val delta = current.length - previous.length
            val selBound = if (delta > 0) (currentSelectionEnd - delta).coerceAtLeast(0) else currentSelectionEnd
            if (selBound < prefix) prefix = selBound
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
