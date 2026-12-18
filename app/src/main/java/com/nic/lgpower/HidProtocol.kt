package com.nic.lgpower

/**
 * Compact USB HID report descriptor and keycode codec for Bluetooth HID Device Profile
 * (combo Keyboard + Mouse with vertical wheel & horizontal pan + Consumer media keys).
 *
 * Pure Kotlin with zero external dependencies so APK size overhead is negligible.
 */
object HidProtocol {

    const val REPORT_ID_KEYBOARD = 1
    const val REPORT_ID_MOUSE = 2
    const val REPORT_ID_CONSUMER = 3

    // Mouse button bitmask (Report ID 2, byte 0)
    const val MOUSE_LEFT = 0x01
    const val MOUSE_RIGHT = 0x02
    const val MOUSE_MIDDLE = 0x04

    // Keyboard LED Output Report bitmask (USB HID Usage Page 0x08)
    const val LED_NUM_LOCK = 0x01
    const val LED_CAPS_LOCK = 0x02
    const val LED_SCROLL_LOCK = 0x04

    // Keyboard modifier bitmask (Report ID 1, byte 0)
    const val MOD_NONE = 0x00
    const val MOD_LEFT_CTRL = 0x01
    const val MOD_LEFT_SHIFT = 0x02
    const val MOD_LEFT_ALT = 0x04
    const val MOD_LEFT_GUI = 0x08
    const val MOD_RIGHT_CTRL = 0x10
    const val MOD_RIGHT_SHIFT = 0x20
    const val MOD_RIGHT_ALT = 0x40
    const val MOD_RIGHT_GUI = 0x80

    // Common USB HID Usage Page 0x07 keycodes
    const val KEY_ENTER = 0x28
    const val KEY_ESC = 0x29
    const val KEY_BACKSPACE = 0x2A
    const val KEY_TAB = 0x2B
    const val KEY_SPACE = 0x2C
    const val KEY_CAPS_LOCK = 0x39
    const val KEY_PRINT_SCREEN = 0x46
    const val KEY_SCROLL_LOCK = 0x47
    const val KEY_PAUSE = 0x48
    const val KEY_INSERT = 0x49
    const val KEY_HOME = 0x4A
    const val KEY_PAGE_UP = 0x4B
    const val KEY_DELETE = 0x4C
    const val KEY_END = 0x4D
    const val KEY_PAGE_DOWN = 0x4E
    const val KEY_RIGHT = 0x4F
    const val KEY_LEFT = 0x50
    const val KEY_DOWN = 0x51
    const val KEY_UP = 0x52
    const val KEY_MENU = 0x65

    data class SpecialKey(
        val label: String,
        val token: String,
        val keyCode: Int,
        val repeatable: Boolean = false,
    )

    val NAV_SPECIAL_KEYS: List<SpecialKey> = listOf(
        SpecialKey("Home", "Home", KEY_HOME, repeatable = true),
        SpecialKey("End", "End", KEY_END, repeatable = true),
        SpecialKey("PgUp", "PgUp", KEY_PAGE_UP, repeatable = true),
        SpecialKey("PgDn", "PgDn", KEY_PAGE_DOWN, repeatable = true),
        SpecialKey("Ins", "Ins", KEY_INSERT),
        SpecialKey("PrtSc", "PrtSc", KEY_PRINT_SCREEN),
        SpecialKey("ScrLk", "ScrLk", KEY_SCROLL_LOCK),
        SpecialKey("Pause", "Pause", KEY_PAUSE),
        SpecialKey("Caps", "Caps", KEY_CAPS_LOCK),
        SpecialKey("Menu", "Menu", KEY_MENU),
    )

    val FUNCTION_KEYS: List<SpecialKey> = (1..12).map { n ->
        SpecialKey("F$n", "F$n", 0x3A + (n - 1))
    }

    // Consumer Control Usage Page 0x0C usages (16-bit)
    const val CONSUMER_PLAY_PAUSE = 0x00CD
    const val CONSUMER_NEXT_TRACK = 0x00B5
    const val CONSUMER_PREV_TRACK = 0x00B6
    const val CONSUMER_STOP = 0x00B7
    const val CONSUMER_MUTE = 0x00E2
    const val CONSUMER_VOL_UP = 0x00E9
    const val CONSUMER_VOL_DOWN = 0x00EA

    /**
     * Standard USB HID 1.11 combo descriptor:
     * - Report 1: 8-byte Keyboard (1 modifier + 1 reserved + 6 keycodes, plus 5-bit LED output)
     * - Report 2: 5-byte Mouse (3 buttons + X + Y + Wheel + AC Pan)
     * - Report 3: 1-byte Variable Consumer Control bitmask (7 media keys + 1 padding bit)
     */
    val DESCRIPTOR: ByteArray = byteArrayOf(
        // ── Keyboard (Report ID 1) ──
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x06,       // Usage (Keyboard)
        0xA1.toByte(), 0x01, // Collection (Application)
        0x85.toByte(), REPORT_ID_KEYBOARD.toByte(),
        0x05, 0x07,       //   Usage Page (Keyboard/Keypad)
        0x19, 0xE0.toByte(), // Usage Minimum (Left Control)
        0x29, 0xE7.toByte(), // Usage Maximum (Right GUI)
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x01,       //   Logical Maximum (1)
        0x75, 0x01,       //   Report Size (1)
        0x95.toByte(), 0x08, // Report Count (8)
        0x81.toByte(), 0x02, // Input (Data, Var, Abs) - Modifiers
        0x95.toByte(), 0x01, // Report Count (1)
        0x75, 0x08,       //   Report Size (8)
        0x81.toByte(), 0x01, // Input (Const) - Reserved
        0x95.toByte(), 0x05, // Report Count (5)
        0x75, 0x01,       //   Report Size (1)
        0x05, 0x08,       //   Usage Page (LEDs)
        0x19, 0x01,       //   Usage Minimum (Num Lock)
        0x29, 0x05,       //   Usage Maximum (Kana)
        0x91.toByte(), 0x02, // Output (Data, Var, Abs) - LEDs
        0x95.toByte(), 0x01, // Report Count (1)
        0x75, 0x03,       //   Report Size (3)
        0x91.toByte(), 0x01, // Output (Const) - LED Padding
        0x95.toByte(), 0x06, // Report Count (6)
        0x75, 0x08,       //   Report Size (8)
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x65,       //   Logical Maximum (101 - standard USB Boot Keyboard, avoids 0xE0..0xE7 overlap)
        0x05, 0x07,       //   Usage Page (Keyboard/Keypad)
        0x19, 0x00,       //   Usage Minimum (0)
        0x29, 0x65,       //   Usage Maximum (101)
        0x81.toByte(), 0x00, // Input (Data, Array, Abs) - 6 key slots
        0xC0.toByte(),    // End Collection

        // ── Mouse (Report ID 2) ──
        0x05, 0x01,       // Usage Page (Generic Desktop)
        0x09, 0x02,       // Usage (Mouse)
        0xA1.toByte(), 0x01, // Collection (Application)
        0x85.toByte(), REPORT_ID_MOUSE.toByte(),
        0x09, 0x01,       //   Usage (Pointer)
        0xA1.toByte(), 0x00, // Collection (Physical)
        0x05, 0x09,       //     Usage Page (Button)
        0x19, 0x01,       //     Usage Minimum (Button 1)
        0x29, 0x03,       //     Usage Maximum (Button 3)
        0x15, 0x00,       //     Logical Minimum (0)
        0x25, 0x01,       //     Logical Maximum (1)
        0x95.toByte(), 0x03, //   Report Count (3)
        0x75, 0x01,       //     Report Size (1)
        0x81.toByte(), 0x02, //   Input (Data, Var, Abs)
        0x95.toByte(), 0x01, //   Report Count (1)
        0x75, 0x05,       //     Report Size (5)
        0x81.toByte(), 0x01, //   Input (Const) - Padding
        0x05, 0x01,       //     Usage Page (Generic Desktop)
        0x09, 0x30,       //     Usage (X)
        0x09, 0x31,       //     Usage (Y)
        0x09, 0x38,       //     Usage (Wheel)
        0x15, 0x81.toByte(), //   Logical Minimum (-127)
        0x25, 0x7F,       //     Logical Maximum (127)
        0x75, 0x08,       //     Report Size (8)
        0x95.toByte(), 0x03, //   Report Count (3)
        0x81.toByte(), 0x06, //   Input (Data, Var, Rel)
        0x05, 0x0C,       //     Usage Page (Consumer)
        0x0A, 0x38, 0x02, //     Usage (AC Pan - horizontal scroll)
        0x15, 0x81.toByte(), //   Logical Minimum (-127)
        0x25, 0x7F,       //     Logical Maximum (127)
        0x75, 0x08,       //     Report Size (8)
        0x95.toByte(), 0x01, //   Report Count (1)
        0x81.toByte(), 0x06, //   Input (Data, Var, Rel)
        0xC0.toByte(),    //   End Collection (Physical)
        0xC0.toByte(),    // End Collection (Application)

        // ── Consumer Control (Report ID 3) ──
        // 1-bit Variable flags (0x81, 0x02) with explicit usages so Windows HID maps Mute (0xE2 OOC)
        // and all media/volume keys reliably (Array consumer reports drop Mute on Windows).
        0x05, 0x0C,       // Usage Page (Consumer)
        0x09, 0x01,       // Usage (Consumer Control)
        0xA1.toByte(), 0x01, // Collection (Application)
        0x85.toByte(), REPORT_ID_CONSUMER.toByte(),
        0x15, 0x00,       //   Logical Minimum (0)
        0x25, 0x01,       //   Logical Maximum (1)
        0x75, 0x01,       //   Report Size (1)
        0x95.toByte(), 0x07, // Report Count (7)
        0x09, 0xCD.toByte(), //   Usage (Play/Pause)        - bit 0 (0x01)
        0x09, 0xB5.toByte(), //   Usage (Scan Next Track)   - bit 1 (0x02)
        0x09, 0xB6.toByte(), //   Usage (Scan Prev Track)   - bit 2 (0x04)
        0x09, 0xB7.toByte(), //   Usage (Stop)              - bit 3 (0x08)
        0x09, 0xE2.toByte(), //   Usage (Mute)              - bit 4 (0x10)
        0x09, 0xE9.toByte(), //   Usage (Volume Increment)  - bit 5 (0x20)
        0x09, 0xEA.toByte(), //   Usage (Volume Decrement)  - bit 6 (0x40)
        0x81.toByte(), 0x02, // Input (Data, Var, Abs)
        0x95.toByte(), 0x01, // Report Count (1)
        0x75, 0x01,       //   Report Size (1)
        0x81.toByte(), 0x01, // Input (Const) - 1-bit padding
        0xC0.toByte(),    // End Collection
    )

    sealed class ParsedShortcut {
        data class KeyCombo(val modifiers: Int, val keyCodes: IntArray) : ParsedShortcut() {
            override fun equals(other: Any?): Boolean =
                other is KeyCombo && modifiers == other.modifiers && keyCodes.contentEquals(other.keyCodes)
            override fun hashCode(): Int = 31 * modifiers + keyCodes.contentHashCode()
        }

        data class ConsumerKey(val usage: Int) : ParsedShortcut()
    }

    /** Packs a 5-byte relative mouse report into [out] without allocating. */
    fun fillMouseReport(out: ByteArray, buttons: Int, dx: Int, dy: Int, wheel: Int = 0, pan: Int = 0) {
        out[0] = (buttons and 0x07).toByte()
        out[1] = dx.coerceIn(-127, 127).toByte()
        out[2] = dy.coerceIn(-127, 127).toByte()
        out[3] = wheel.coerceIn(-127, 127).toByte()
        out[4] = pan.coerceIn(-127, 127).toByte()
    }

    /** Packs an 8-byte keyboard report into [out] without allocating. */
    fun fillKeyboardReport(out: ByteArray, modifiers: Int, keyCodes: IntArray = EMPTY_KEYS) {
        out[0] = (modifiers and 0xFF).toByte()
        out[1] = 0
        val n = minOf(keyCodes.size, 6)
        for (i in 0 until 6) {
            out[2 + i] = if (i < n) (keyCodes[i] and 0xFF).toByte() else 0
        }
    }

    /** Packs a 1-byte Variable Consumer Control bitmask report into [out]. */
    fun fillConsumerReport(out: ByteArray, usage: Int) {
        val bit = when (usage) {
            CONSUMER_PLAY_PAUSE -> 0x01
            CONSUMER_NEXT_TRACK -> 0x02
            CONSUMER_PREV_TRACK -> 0x04
            CONSUMER_STOP -> 0x08
            CONSUMER_MUTE -> 0x10
            CONSUMER_VOL_UP -> 0x20
            CONSUMER_VOL_DOWN -> 0x40
            else -> 0x00
        }
        out[0] = bit.toByte()
    }

    /** Maps a printable US-QWERTY character (or '\n' / '\t' / '\b') to (modifierBitmask, hidKeyCode). */
    fun charToHid(ch: Char): Pair<Int, Int>? = when (ch) {
        in 'a'..'z' -> MOD_NONE to (0x04 + (ch - 'a'))
        in 'A'..'Z' -> MOD_LEFT_SHIFT to (0x04 + (ch - 'A'))
        in '1'..'9' -> MOD_NONE to (0x1E + (ch - '1'))
        '0' -> MOD_NONE to 0x27
        '\n', '\r' -> MOD_NONE to KEY_ENTER
        '\t' -> MOD_NONE to KEY_TAB
        '\b' -> MOD_NONE to KEY_BACKSPACE
        ' ' -> MOD_NONE to KEY_SPACE
        '-' -> MOD_NONE to 0x2D
        '_' -> MOD_LEFT_SHIFT to 0x2D
        '=' -> MOD_NONE to 0x2E
        '+' -> MOD_LEFT_SHIFT to 0x2E
        '[' -> MOD_NONE to 0x2F
        '{' -> MOD_LEFT_SHIFT to 0x2F
        ']' -> MOD_NONE to 0x30
        '}' -> MOD_LEFT_SHIFT to 0x30
        '\\' -> MOD_NONE to 0x31
        '|' -> MOD_LEFT_SHIFT to 0x31
        ';' -> MOD_NONE to 0x33
        ':' -> MOD_LEFT_SHIFT to 0x33
        '\'' -> MOD_NONE to 0x34
        '"' -> MOD_LEFT_SHIFT to 0x34
        '`' -> MOD_NONE to 0x35
        '~' -> MOD_LEFT_SHIFT to 0x35
        ',' -> MOD_NONE to 0x36
        '<' -> MOD_LEFT_SHIFT to 0x36
        '.' -> MOD_NONE to 0x37
        '>' -> MOD_LEFT_SHIFT to 0x37
        '/' -> MOD_NONE to 0x38
        '?' -> MOD_LEFT_SHIFT to 0x38
        '!' -> MOD_LEFT_SHIFT to 0x1E
        '@' -> MOD_LEFT_SHIFT to 0x1F
        '#' -> MOD_LEFT_SHIFT to 0x20
        '$' -> MOD_LEFT_SHIFT to 0x21
        '%' -> MOD_LEFT_SHIFT to 0x22
        '^' -> MOD_LEFT_SHIFT to 0x23
        '&' -> MOD_LEFT_SHIFT to 0x24
        '*' -> MOD_LEFT_SHIFT to 0x25
        '(' -> MOD_LEFT_SHIFT to 0x26
        ')' -> MOD_LEFT_SHIFT to 0x27
        else -> null
    }

    /**
     * Parses a user shortcut expression like `"Alt+F4"`, `"Win+Shift+Left"`, `"Ctrl+Alt+Del"`,
     * `"Ctrl+Shift+Esc"`, `"Win+D"`, `"Ctrl++"`, or `"Play/Pause"`.
     * Returns null if any token is unrecognized or the expression is empty.
     */
    fun parseShortcut(spec: String): ParsedShortcut? {
        val trimmed = spec.trim()
        if (trimmed.isEmpty()) return null

        consumerForToken(trimmed)?.let { return ParsedShortcut.ConsumerKey(it) }

        // Allow trailing '+' key like "Ctrl++" or "Win++"
        val tokens = splitTokens(trimmed)
        if (tokens.isEmpty()) return null

        if (tokens.size == 1) {
            consumerForToken(tokens[0])?.let { return ParsedShortcut.ConsumerKey(it) }
        }

        var mods = 0
        val keys = ArrayList<Int>(4)
        for (raw in tokens) {
            val mod = modifierForToken(raw)
            if (mod != 0) {
                mods = mods or mod
                continue
            }
            val key = keyCodeForToken(raw) ?: return null
            if (keys.size >= 6) return null
            if (key !in keys) keys.add(key)
        }
        if (mods == 0 && keys.isEmpty()) return null
        return ParsedShortcut.KeyCombo(mods, keys.toIntArray())
    }

    /** Formats a shortcut spec into a compact display label if the user leaves label blank. */
    fun compactLabel(spec: String): String =
        splitTokens(spec.trim()).joinToString("+") { tok ->
            when (tok.lowercase()) {
                "ctrl", "control", "lctrl" -> "Ctrl"
                "rctrl" -> "RCtrl"
                "shift", "lshift" -> "Shift"
                "rshift" -> "RShift"
                "alt", "opt", "option", "lalt" -> "Alt"
                "ralt", "altgr" -> "AltGr"
                "win", "windows", "super", "meta", "cmd", "command", "gui", "lwin", "lgui" -> "Win"
                "rwin", "rgui" -> "RWin"
                "left", "arrowleft" -> "←"
                "right", "arrowright" -> "→"
                "up", "arrowup" -> "↑"
                "down", "arrowdown" -> "↓"
                "esc", "escape" -> "Esc"
                "del", "delete" -> "Del"
                "backspace", "bksp", "bs" -> "Bksp"
                "enter", "return", "ret" -> "Enter"
                "tab" -> "Tab"
                "space", "spc" -> "Space"
                "pgup", "pageup", "page_up" -> "PgUp"
                "pgdn", "pagedown", "page_down" -> "PgDn"
                "prtsc", "printscreen", "prtscr", "print" -> "PrtSc"
                "scrlk", "scr_lk", "scrolllock", "scroll_lock" -> "ScrLk"
                "ins", "insert" -> "Ins"
                "capslock", "caps" -> "Caps"
                "playpause", "play/pause", "play" -> "Play"
                "volup", "volumeup" -> "Vol+"
                "voldown", "volumedown" -> "Vol-"
                "mute" -> "Mute"
                "next", "nexttrack" -> "Next"
                "prev", "prevtrack" -> "Prev"
                else -> if (tok.length == 1) tok.uppercase() else tok.replaceFirstChar { it.uppercase() }
            }
        }

    private fun splitTokens(spec: String): List<String> {
        val compact = spec.filterNot { it.isWhitespace() }
        if (compact.isEmpty()) return emptyList()
        if (compact == "+") return listOf("+")
        val trailingPlus = compact.endsWith("++")
        val body = if (trailingPlus) compact.dropLast(1) else compact
        val out = body.split('+').filter { it.isNotEmpty() }.toMutableList()
        if (trailingPlus) out.add("+")
        return out
    }

    private fun modifierForToken(token: String): Int = when (token.lowercase()) {
        "ctrl", "control", "lctrl" -> MOD_LEFT_CTRL
        "shift", "lshift" -> MOD_LEFT_SHIFT
        "alt", "opt", "option", "lalt" -> MOD_LEFT_ALT
        "win", "windows", "super", "meta", "cmd", "command", "gui", "lwin", "lgui" -> MOD_LEFT_GUI
        "rctrl" -> MOD_RIGHT_CTRL
        "rshift" -> MOD_RIGHT_SHIFT
        "ralt", "altgr" -> MOD_RIGHT_ALT
        "rwin", "rgui" -> MOD_RIGHT_GUI
        else -> 0
    }

    private fun consumerForToken(token: String): Int? = when (token.lowercase()) {
        "play", "playpause", "play/pause", "play_pause" -> CONSUMER_PLAY_PAUSE
        "next", "nexttrack", "next_track" -> CONSUMER_NEXT_TRACK
        "prev", "previous", "prevtrack", "prev_track" -> CONSUMER_PREV_TRACK
        "stop" -> CONSUMER_STOP
        "mute" -> CONSUMER_MUTE
        "volup", "vol+", "volumeup", "volume_up" -> CONSUMER_VOL_UP
        "voldown", "vol-", "volumedown", "volume_down" -> CONSUMER_VOL_DOWN
        else -> null
    }

    private fun keyCodeForToken(token: String): Int? {
        val low = token.lowercase()
        if (low.length == 1) {
            val ch = low[0]
            return when (ch) {
                in 'a'..'z' -> 0x04 + (ch - 'a')
                in '1'..'9' -> 0x1E + (ch - '1')
                '0' -> 0x27
                '-' -> 0x2D
                '=', '+' -> 0x2E
                '[' -> 0x2F
                ']' -> 0x30
                '\\' -> 0x31
                ';' -> 0x33
                '\'' -> 0x34
                '`' -> 0x35
                ',' -> 0x36
                '.' -> 0x37
                '/' -> 0x38
                '←' -> KEY_LEFT
                '→' -> KEY_RIGHT
                '↑' -> KEY_UP
                '↓' -> KEY_DOWN
                else -> null
            }
        }
        // Function keys F1..F12 (0x3A..0x45) and F13..F24 (0x68..0x73)
        if (low.startsWith("f") && low.length in 2..3) {
            val num = low.substring(1).toIntOrNull()
            if (num != null) {
                if (num in 1..12) return 0x3A + (num - 1)
                if (num in 13..24) return 0x68 + (num - 13)
            }
        }
        return when (low) {
            "enter", "return", "ret" -> KEY_ENTER
            "esc", "escape" -> KEY_ESC
            "backspace", "bksp", "bs" -> KEY_BACKSPACE
            "tab" -> KEY_TAB
            "space", "spc" -> KEY_SPACE
            "plus" -> 0x2E
            "minus" -> 0x2D
            "capslock", "caps" -> KEY_CAPS_LOCK
            "prtsc", "prtscr", "printscreen", "print" -> KEY_PRINT_SCREEN
            "scrolllock", "scroll_lock", "scrlk", "scr_lk" -> KEY_SCROLL_LOCK
            "pause", "break" -> KEY_PAUSE
            "ins", "insert" -> KEY_INSERT
            "home" -> KEY_HOME
            "pgup", "pageup", "page_up" -> KEY_PAGE_UP
            "del", "delete" -> KEY_DELETE
            "end" -> KEY_END
            "pgdn", "pagedown", "page_down" -> KEY_PAGE_DOWN
            "right", "arrowright", "arrow_right" -> KEY_RIGHT
            "left", "arrowleft", "arrow_left" -> KEY_LEFT
            "down", "arrowdown", "arrow_down" -> KEY_DOWN
            "up", "arrowup", "arrow_up" -> KEY_UP
            "menu", "apps", "context" -> KEY_MENU
            else -> null
        }
    }

    private val EMPTY_KEYS = IntArray(0)
}
