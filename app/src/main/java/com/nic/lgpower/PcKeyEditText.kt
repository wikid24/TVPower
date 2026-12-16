package com.nic.lgpower

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.appcompat.widget.AppCompatEditText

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
     * Computes minimal backspaces + appended text needed to transform [previous] into [current]
     * on the remote PC (supports normal typing, swipe/glide typing, and IME autocorrect).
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
