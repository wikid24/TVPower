//! Maps USB HID Usage Page 0x07 keycodes & modifiers (sent by TV Power Android) to
//! Windows Virtual-Key codes (VK_*) and Linux evdev keycodes (KEY_*).

pub const MOD_LEFT_CTRL: u8 = 0x01;
pub const MOD_LEFT_SHIFT: u8 = 0x02;
pub const MOD_LEFT_ALT: u8 = 0x04;
pub const MOD_LEFT_GUI: u8 = 0x08;
pub const MOD_RIGHT_CTRL: u8 = 0x10;
pub const MOD_RIGHT_SHIFT: u8 = 0x20;
pub const MOD_RIGHT_ALT: u8 = 0x40;
pub const MOD_RIGHT_GUI: u8 = 0x80;

pub const MOUSE_LEFT: u8 = 0x01;
pub const MOUSE_RIGHT: u8 = 0x02;
pub const MOUSE_MIDDLE: u8 = 0x04;

// Consumer Control usages
pub const CONSUMER_PLAY_PAUSE: u16 = 0x00CD;
pub const CONSUMER_NEXT_TRACK: u16 = 0x00B5;
pub const CONSUMER_PREV_TRACK: u16 = 0x00B6;
pub const CONSUMER_STOP: u16 = 0x00B7;
pub const CONSUMER_MUTE: u16 = 0x00E2;
pub const CONSUMER_VOL_UP: u16 = 0x00E9;
pub const CONSUMER_VOL_DOWN: u16 = 0x00EA;

/// Maps USB HID Usage Page 0x07 code to Windows VK_* code (and whether KEYEVENTF_EXTENDEDKEY applies).
#[cfg(any(windows, test))]
pub fn hid_to_vk(hid: u8) -> Option<(u16, bool)> {
    let (vk, ext): (u16, bool) = match hid {
        0x04..=0x1D => (0x41 + (hid - 0x04) as u16, false), // A..Z
        0x1E..=0x26 => (0x31 + (hid - 0x1E) as u16, false), // 1..9
        0x27 => (0x30, false),                               // 0
        0x28 => (0x0D, false),                               // Enter
        0x29 => (0x1B, false),                               // Escape
        0x2A => (0x08, false),                               // Backspace
        0x2B => (0x09, false),                               // Tab
        0x2C => (0x20, false),                               // Space
        0x2D => (0xBD, false),                               // - / _ (VK_OEM_MINUS)
        0x2E => (0xBB, false),                               // = / + (VK_OEM_PLUS)
        0x2F => (0xDB, false),                               // [ / { (VK_OEM_4)
        0x30 => (0xDD, false),                               // ] / } (VK_OEM_6)
        0x31 => (0xDC, false),                               // \ / | (VK_OEM_5)
        0x33 => (0xBA, false),                               // ; / : (VK_OEM_1)
        0x34 => (0xDE, false),                               // ' / " (VK_OEM_7)
        0x35 => (0xC0, false),                               // ` / ~ (VK_OEM_3)
        0x36 => (0xBC, false),                               // , / < (VK_OEM_COMMA)
        0x37 => (0xBE, false),                               // . / > (VK_OEM_PERIOD)
        0x38 => (0xBF, false),                               // / / ? (VK_OEM_2)
        0x39 => (0x14, false),                               // Caps Lock
        0x3A..=0x45 => (0x70 + (hid - 0x3A) as u16, false),  // F1..F12
        0x46 => (0x2C, true),                                // PrintScreen
        0x47 => (0x91, false),                               // ScrollLock
        0x48 => (0x13, false),                               // Pause
        0x49 => (0x2D, true),                                // Insert
        0x4A => (0x24, true),                                // Home
        0x4B => (0x21, true),                                // PageUp
        0x4C => (0x2E, true),                                // Delete
        0x4D => (0x23, true),                                // End
        0x4E => (0x22, true),                                // PageDown
        0x4F => (0x27, true),                                // Right
        0x50 => (0x25, true),                                // Left
        0x51 => (0x28, true),                                // Down
        0x52 => (0x26, true),                                // Up
        0x53 => (0x90, true),                                // Num Lock (VK_NUMLOCK)
        0x65 => (0x5D, true),                                // Apps / Menu
        0x68..=0x73 => (0x7C + (hid - 0x68) as u16, false),  // F13..F24
        _ => return None,
    };
    Some((vk, ext))
}

/// Maps USB HID Usage Page 0x07 keycode directly to its IBM PC AT Set-1 hardware scan code
/// `(make_code, extended_e0)` — identical to Windows' `kbdhid.sys` driver for USB/Bluetooth keyboards.
/// Returns `None` for Pause/PrintScreen (handled via VK fallback).
#[cfg(any(windows, test))]
pub fn hid_to_scancode(hid: u8) -> Option<(u16, bool)> {
    let pair: (u16, bool) = match hid {
        0x04 => (0x1E, false), // A
        0x05 => (0x30, false), // B
        0x06 => (0x2E, false), // C
        0x07 => (0x20, false), // D
        0x08 => (0x12, false), // E
        0x09 => (0x21, false), // F
        0x0A => (0x22, false), // G
        0x0B => (0x23, false), // H
        0x0C => (0x17, false), // I
        0x0D => (0x24, false), // J
        0x0E => (0x25, false), // K
        0x0F => (0x26, false), // L
        0x10 => (0x32, false), // M
        0x11 => (0x31, false), // N
        0x12 => (0x18, false), // O
        0x13 => (0x19, false), // P
        0x14 => (0x10, false), // Q
        0x15 => (0x13, false), // R
        0x16 => (0x1F, false), // S
        0x17 => (0x14, false), // T
        0x18 => (0x16, false), // U
        0x19 => (0x2F, false), // V
        0x1A => (0x11, false), // W
        0x1B => (0x2D, false), // X
        0x1C => (0x15, false), // Y
        0x1D => (0x2C, false), // Z
        0x1E..=0x26 => (0x02 + (hid - 0x1E) as u16, false), // 1..9
        0x27 => (0x0B, false), // 0
        0x28 => (0x1C, false), // Enter
        0x29 => (0x01, false), // Escape
        0x2A => (0x0E, false), // Backspace
        0x2B => (0x0F, false), // Tab
        0x2C => (0x39, false), // Space
        0x2D => (0x0C, false), // -
        0x2E => (0x0D, false), // =
        0x2F => (0x1A, false), // [
        0x30 => (0x1B, false), // ]
        0x31 => (0x2B, false), // \
        0x33 => (0x27, false), // ;
        0x34 => (0x28, false), // '
        0x35 => (0x29, false), // `
        0x36 => (0x33, false), // ,
        0x37 => (0x34, false), // .
        0x38 => (0x35, false), // /
        0x39 => (0x3A, false), // CapsLock
        0x3A..=0x43 => (0x3B + (hid - 0x3A) as u16, false), // F1..F10
        0x44 => (0x57, false), // F11
        0x45 => (0x58, false), // F12
        0x47 => (0x46, false), // ScrollLock
        0x49 => (0x52, true),  // Insert
        0x4A => (0x47, true),  // Home
        0x4B => (0x49, true),  // PageUp
        0x4C => (0x53, true),  // Delete
        0x4D => (0x4F, true),  // End
        0x4E => (0x51, true),  // PageDown
        0x4F => (0x4D, true),  // Right
        0x50 => (0x4B, true),  // Left
        0x51 => (0x50, true),  // Down
        0x52 => (0x48, true),  // Up
        0x53 => (0x45, true),  // NumLock
        0x65 => (0x5D, true),  // Apps / Menu
        0x68..=0x72 => (0x64 + (hid - 0x68) as u16, false), // F13..F23
        0x73 => (0x76, false), // F24
        _ => return None,
    };
    Some(pair)
}

/// Maps printable ASCII / control characters to `(USB HID code, requires_shift)`.
#[allow(dead_code)]
pub fn ascii_to_hid(ch: char) -> Option<(u8, bool)> {
    let pair: (u8, bool) = match ch {
        'a'..='z' => (0x04 + (ch as u8 - b'a'), false),
        'A'..='Z' => (0x04 + (ch as u8 - b'A'), true),
        '1'..='9' => (0x1E + (ch as u8 - b'1'), false),
        '0' => (0x27, false),
        '\n' | '\r' => (0x28, false),
        '\u{0008}' => (0x2A, false),
        '\t' => (0x2B, false),
        ' ' => (0x2C, false),
        '-' => (0x2D, false),
        '_' => (0x2D, true),
        '=' => (0x2E, false),
        '+' => (0x2E, true),
        '[' => (0x2F, false),
        '{' => (0x2F, true),
        ']' => (0x30, false),
        '}' => (0x30, true),
        '\\' => (0x31, false),
        '|' => (0x31, true),
        ';' => (0x33, false),
        ':' => (0x33, true),
        '\'' => (0x34, false),
        '"' => (0x34, true),
        '`' => (0x35, false),
        '~' => (0x35, true),
        ',' => (0x36, false),
        '<' => (0x36, true),
        '.' => (0x37, false),
        '>' => (0x37, true),
        '/' => (0x38, false),
        '?' => (0x38, true),
        '!' => (0x1E, true),
        '@' => (0x1F, true),
        '#' => (0x20, true),
        '$' => (0x21, true),
        '%' => (0x22, true),
        '^' => (0x23, true),
        '&' => (0x24, true),
        '*' => (0x25, true),
        '(' => (0x26, true),
        ')' => (0x27, true),
        _ => return None,
    };
    Some(pair)
}

#[cfg(any(windows, test))]
pub fn consumer_to_vk(usage: u16) -> Option<u16> {
    match usage {
        CONSUMER_PLAY_PAUSE => Some(0xB3), // VK_MEDIA_PLAY_PAUSE
        CONSUMER_NEXT_TRACK => Some(0xB0), // VK_MEDIA_NEXT_TRACK
        CONSUMER_PREV_TRACK => Some(0xB1), // VK_MEDIA_PREV_TRACK
        CONSUMER_STOP => Some(0xB2),       // VK_MEDIA_STOP
        CONSUMER_MUTE => Some(0xAD),       // VK_VOLUME_MUTE
        CONSUMER_VOL_UP => Some(0xAF),     // VK_VOLUME_UP
        CONSUMER_VOL_DOWN => Some(0xAE),   // VK_VOLUME_DOWN
        _ => None,
    }
}

/// Maps USB HID Usage Page 0x07 code to Linux evdev KEY_* code.
#[cfg(any(target_os = "linux", test))]
pub fn hid_to_evdev(hid: u8) -> Option<u16> {
    let code: u16 = match hid {
        0x04 => 30,  // A
        0x05 => 48,  // B
        0x06 => 46,  // C
        0x07 => 32,  // D
        0x08 => 18,  // E
        0x09 => 33,  // F
        0x0A => 34,  // G
        0x0B => 35,  // H
        0x0C => 23,  // I
        0x0D => 36,  // J
        0x0E => 37,  // K
        0x0F => 38,  // L
        0x10 => 50,  // M
        0x11 => 49,  // N
        0x12 => 24,  // O
        0x13 => 25,  // P
        0x14 => 16,  // Q
        0x15 => 19,  // R
        0x16 => 31,  // S
        0x17 => 20,  // T
        0x18 => 22,  // U
        0x19 => 47,  // V
        0x1A => 17,  // W
        0x1B => 45,  // X
        0x1C => 21,  // Y
        0x1D => 44,  // Z
        0x1E..=0x26 => 2 + (hid - 0x1E) as u16, // 1..9
        0x27 => 11,  // 0
        0x28 => 28,  // Enter
        0x29 => 1,   // Esc
        0x2A => 14,  // Backspace
        0x2B => 15,  // Tab
        0x2C => 57,  // Space
        0x2D => 12,  // Minus
        0x2E => 13,  // Equal
        0x2F => 26,  // LeftBrace
        0x30 => 27,  // RightBrace
        0x31 => 43,  // Backslash
        0x33 => 39,  // Semicolon
        0x34 => 40,  // Apostrophe
        0x35 => 41,  // Grave
        0x36 => 51,  // Comma
        0x37 => 52,  // Dot
        0x38 => 53,  // Slash
        0x39 => 58,  // CapsLock
        0x3A..=0x43 => 59 + (hid - 0x3A) as u16, // F1..F10
        0x44 => 87,  // F11
        0x45 => 88,  // F12
        0x46 => 99,  // SysRq / PrintScreen
        0x47 => 70,  // ScrollLock
        0x48 => 119, // Pause
        0x49 => 110, // Insert
        0x4A => 102, // Home
        0x4B => 104, // PageUp
        0x4C => 111, // Delete
        0x4D => 107, // End
        0x4E => 109, // PageDown
        0x4F => 106, // Right
        0x50 => 105, // Left
        0x51 => 108, // Down
        0x52 => 103, // Up
        0x53 => 69,  // NumLock (KEY_NUMLOCK)
        0x65 => 127, // Compose / Menu
        _ => return None,
    };
    Some(code)
}

#[cfg(any(target_os = "linux", test))]
pub fn consumer_to_evdev(usage: u16) -> Option<u16> {
    match usage {
        CONSUMER_PLAY_PAUSE => Some(164),
        CONSUMER_NEXT_TRACK => Some(163),
        CONSUMER_PREV_TRACK => Some(165),
        CONSUMER_STOP => Some(166),
        CONSUMER_MUTE => Some(113),
        CONSUMER_VOL_UP => Some(115),
        CONSUMER_VOL_DOWN => Some(114),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_letters_fkeys_and_arrows_for_windows_and_linux() {
        assert_eq!(hid_to_vk(0x04), Some((0x41, false))); // A
        assert_eq!(hid_to_vk(0x3D), Some((0x73, false))); // F4
        assert_eq!(hid_to_vk(0x50), Some((0x25, true)));  // Left
        assert_eq!(hid_to_vk(0x53), Some((0x90, true)));  // Num Lock
        assert_eq!(hid_to_scancode(0x53), Some((0x45, true))); // Num Lock scancode
        assert_eq!(hid_to_evdev(0x04), Some(30));         // KEY_A
        assert_eq!(hid_to_evdev(0x3D), Some(62));         // KEY_F4
        assert_eq!(hid_to_evdev(0x50), Some(105));        // KEY_LEFT
        assert_eq!(hid_to_evdev(0x53), Some(69));         // KEY_NUMLOCK
        assert_eq!(consumer_to_vk(CONSUMER_VOL_UP), Some(0xAF));
        assert_eq!(consumer_to_evdev(CONSUMER_PLAY_PAUSE), Some(164));
    }
}
