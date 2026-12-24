package com.nic.lgpower.devices.androidtv

/**
 * Pure, JVM-testable text-diff helper shared by the in-app Shield/Android TV keyboard dialog,
 * the QuickPad widget keyboard panel, and [ShieldClient]'s port-6466 `RemoteImeBatchEdit` sync.
 *
 * Two edit representations are provided:
 * - [computeRangeEdit]: Computes an atomic `[start, end) -> value` range replacement for
 *   Android TV Remote Protocol v2 (`RemoteImeBatchEdit`). Verified on NVIDIA Shield:
 *   - Any non-empty range (`start < end`) selects `[start, end)` and replaces it in place with
 *     [RangeEdit.value] (including `""` for atomic in-place delete or clear).
 *   - A zero-width range (`start == end`) appends at the TV's current cursor position.
 *   - Therefore, any pure insert in the middle of the text (or at the end when the TV cursor is
 *     not at the end) is expanded by 1 anchor character (surrogate-pair safe) so `start < end`
 *     forces the TV to place the edit at the exact target index in a single atomic packet.
 * - [computeEdit]: Fallback trailing backspace + insert diff used only for non-echoing TV apps
 *   that do not report `RemoteTextFieldStatus`.
 */
object ShieldKeyboardLogic {

    data class TextEdit(
        val deletes: Int,
        val inserts: String,
        val shouldCoalesce: Boolean,
    ) {
        val isNoOp: Boolean get() = deletes == 0 && inserts.isEmpty()
    }

    data class RangeEdit(
        val start: Int,
        val end: Int,
        val value: String,
    )

    /**
     * Computes a single atomic `[start, end) -> value` edit transforming [serverText] into
     * [targetText] for Android TV Remote Protocol v2 (`RemoteImeBatchEdit`).
     *
     * Returns `null` when [serverText] already equals [targetText].
     */
    fun computeRangeEdit(
        serverText: String,
        targetText: String,
        serverCursorStart: Int = serverText.length,
        serverCursorEnd: Int = serverText.length,
    ): RangeEdit? {
        if (serverText == targetText) return null
        val oldLen = serverText.length
        val newLen = targetText.length

        var prefix = 0
        val minLen = minOf(oldLen, newLen)
        while (prefix < minLen && serverText[prefix] == targetText[prefix]) prefix++

        var suffix = 0
        val maxSuffix = minLen - prefix
        while (
            suffix < maxSuffix &&
            serverText[oldLen - 1 - suffix] == targetText[newLen - 1 - suffix]
        ) {
            suffix++
        }

        var start = prefix
        var end = oldLen - suffix
        var replacement = targetText.substring(prefix, newLen - suffix)

        // Android TV's AtvRemote ignores start/end when start == end and inserts at the TV's
        // current cursor position. Whenever we are doing a pure insert into non-empty text
        // either before the end OR while the TV cursor is not parked cleanly at `start`, expand
        // by 1 anchor character (without splitting a UTF-16 surrogate pair) so start < end forces
        // an exact in-place replacement.
        val cursorAtInsertPoint = serverCursorStart == start && serverCursorEnd == start
        if (start == end && oldLen > 0 && (start < oldLen || !cursorAtInsertPoint)) {
            if (start > 0) {
                start -= 1
                if (start > 0 && Character.isLowSurrogate(serverText[start]) &&
                    Character.isHighSurrogate(serverText[start - 1])
                ) {
                    start -= 1
                }
                replacement = serverText.substring(start, end) + replacement
            } else {
                end = 1
                if (end < oldLen && Character.isHighSurrogate(serverText[0]) &&
                    Character.isLowSurrogate(serverText[1])
                ) {
                    end = 2
                }
                replacement += serverText.substring(0, end)
            }
        }

        return RangeEdit(start = start, end = end, value = replacement)
    }

    fun computeEdit(previous: String, current: String): TextEdit {
        if (previous == current) return TextEdit(0, "", shouldCoalesce = false)
        var prefix = 0
        val minLen = minOf(previous.length, current.length)
        while (prefix < minLen && previous[prefix] == current[prefix]) prefix++
        val deletes = previous.length - prefix
        val inserts = current.substring(prefix)
        val shouldCoalesce = deletes > 0 && inserts.isNotEmpty()
        return TextEdit(deletes = deletes, inserts = inserts, shouldCoalesce = shouldCoalesce)
    }

    /**
     * Reconciles a pending edit against the TV's actual reported text ([serverText]) when known.
     */
    fun reconcileWithServer(
        serverText: String?,
        targetText: String?,
        fallbackDeletes: Int,
        fallbackInserts: String,
    ): TextEdit {
        if (serverText == null || targetText == null) {
            return TextEdit(
                deletes = fallbackDeletes.coerceAtLeast(0),
                inserts = fallbackInserts,
                shouldCoalesce = fallbackDeletes > 0 && fallbackInserts.isNotEmpty(),
            )
        }
        return computeEdit(serverText, targetText)
    }
}
