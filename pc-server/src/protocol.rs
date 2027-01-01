//! Compact binary LAN protocol shared between TV Power Android and `tvpower-server`.

use std::io::{self, Read, Write};

pub const DISCOVERY_PORT: u16 = 47890;
pub const TCP_PORT: u16 = 47891;
pub const UDP_PORT: u16 = 47892;
pub const PROTOCOL_VERSION: u8 = 1;

pub const DISCOVERY_MAGIC: &str = "TVPOWER_PC_DISCOVER";
pub const DISCOVERY_REPLY_PREFIX: &str = "TVPOWER_PC_HERE";

pub const UDP_MAGIC: [u8; 2] = [0x54, 0x50]; // "TP"
pub const UDP_PACKET_LEN: usize = 20;
pub const UDP_TAG_LEN: usize = 8;
pub const UDP_AUTH_PACKET_LEN: usize = UDP_PACKET_LEN + UDP_TAG_LEN;
pub const UDP_GAMEPAD_MAGIC: [u8; 2] = [0x54, 0x47]; // "TG"
pub const UDP_GAMEPAD_PACKET_LEN: usize = 26;
pub const UDP_AUTH_GAMEPAD_PACKET_LEN: usize = UDP_GAMEPAD_PACKET_LEN + UDP_TAG_LEN;
pub const GAMEPAD_REPORT_LEN: usize = 12;

// Client -> Server TCP opcodes
pub const OP_PAIR_REQ: u8 = 0x01;
pub const OP_PAIR_VERIFY: u8 = 0x02;
pub const OP_AUTH: u8 = 0x03;
pub const OP_AUTH_INIT: u8 = 0x04;       // [client_nonce: 16] -> OP_AUTH_CHALLENGE
pub const OP_AUTH_PROOF: u8 = 0x05;      // [hmac_sha256: 32] -> encrypted OP_AUTH_OK
pub const OP_ENC_FRAME: u8 = 0x7E;       // [chacha20_poly1305([inner_op][inner_payload])]
pub const OP_MOUSE_MOVE: u8 = 0x10;
pub const OP_MOUSE_BTN: u8 = 0x11;
pub const OP_MOUSE_CLICK: u8 = 0x12;
pub const OP_KEY_MOD: u8 = 0x20;
pub const OP_KEY_TAP: u8 = 0x21;
pub const OP_KEY_COMBO: u8 = 0x22;
pub const OP_TEXT_UTF8: u8 = 0x23;
pub const OP_CONSUMER_TAP: u8 = 0x24;
pub const OP_RELEASE_ALL: u8 = 0x25;
pub const OP_SYS_ACTION: u8 = 0x26;
pub const OP_KEY_REPEAT: u8 = 0x27;
pub const OP_LIST_APPS: u8 = 0x28;
pub const OP_LAUNCH_APP: u8 = 0x29;
pub const OP_GET_APP_ICON: u8 = 0x2A;
pub const OP_KEY_STATE: u8 = 0x2B;       // [hid_code: u8][down: u8 (0/1)]
pub const OP_GET_AUDIO: u8 = 0x2C;       // [] -> OP_AUDIO_STATE
pub const OP_SET_AUDIO_DEVICE: u8 = 0x2D;// [utf8 device_id] -> OP_AUDIO_STATE
pub const OP_SET_AUDIO_VOLUME: u8 = 0x2E;// [volume_pct: u8 (0..=100 or 255=keep)][mute_mode: u8]
pub const OP_GET_NOW_PLAYING: u8 = 0x2F; // [] -> OP_NOW_PLAYING_STATE
pub const OP_PING: u8 = 0x30;
pub const OP_GAMEPAD_ENABLE: u8 = 0x31;  // [enabled: u8 (0/1)] -> OP_GAMEPAD_STATUS
pub const OP_GAMEPAD_STATE: u8 = 0x32;   // [12-byte GamepadReport]
pub const OP_GET_CLIPBOARD: u8 = 0x33;   // [] -> OP_CLIPBOARD_STATE
pub const OP_SET_CLIPBOARD: u8 = 0x34;   // [flags: u8 (0x01=paste_now)][utf8 text] -> OP_SHARING_RESULT
pub const OP_OPEN_URL: u8 = 0x35;        // [utf8 http/https url] -> OP_SHARING_RESULT
pub const OP_FILE_BEGIN: u8 = 0x36;      // [batch_idx: u16][batch_total: u16][size: u64][name_len: u16][utf8 name]
pub const OP_FILE_CHUNK: u8 = 0x37;      // [raw chunk bytes]
pub const OP_FILE_FINISH: u8 = 0x38;     // [optional sha256: 32 bytes] -> OP_FILE_ACK
pub const OP_FILE_CANCEL: u8 = 0x39;     // [cancel_all: u8 (0/1)]

// Optional capability bitmask appended as byte 8 of OP_AUTH_OK
pub const CAP_KEY_REPEAT: u8 = 0x01;
pub const CAP_APP_LAUNCHER: u8 = 0x02;
pub const CAP_AUDIO_CONTROL: u8 = 0x04;
#[allow(dead_code)]
pub const CAP_NOW_PLAYING: u8 = 0x08;
#[allow(dead_code)]
pub const CAP_GAMEPAD_XINPUT: u8 = 0x10;
pub const CAP_KEY_HOLD: u8 = 0x20;
pub const CAP_ENCRYPTED: u8 = 0x40;
pub const CAP_SHARING: u8 = 0x80;

// OP_AUTH_INIT optional 17th byte mode marker
#[allow(dead_code)]
pub const AUTH_MODE_CONTROL: u8 = 0x00;
pub const AUTH_MODE_TRANSFER: u8 = 0x01;

// Clipboard flags / status codes
pub const CLIPBOARD_FLAG_PASTE_NOW: u8 = 0x01;
pub const CLIPBOARD_STATUS_OK: u8 = 0;
pub const CLIPBOARD_STATUS_EMPTY: u8 = 1;
pub const CLIPBOARD_STATUS_DISABLED: u8 = 2;
pub const CLIPBOARD_STATUS_TOO_LARGE: u8 = 3;
pub const CLIPBOARD_STATUS_ERROR: u8 = 4;

// Sharing & file transfer result codes (OP_SHARING_RESULT / OP_FILE_ACK)
pub const SHARING_OK: u8 = 0;
pub const SHARING_ERR_DISABLED: u8 = 1;
pub const SHARING_ERR_NO_SPACE: u8 = 2;
pub const SHARING_ERR_PERMISSION: u8 = 3;
pub const SHARING_ERR_DIR_UNAVAILABLE: u8 = 4;
pub const SHARING_ERR_INVALID: u8 = 5;
pub const SHARING_ERR_CANCELLED_BY_PC: u8 = 6;
pub const SHARING_ERR_CANCELLED_ALL_BY_PC: u8 = 7;
pub const SHARING_ERR_INTEGRITY: u8 = 8;
pub const SHARING_ERR_IO: u8 = 9;
pub const SHARING_ERR_BUSY: u8 = 10;

pub const MAX_CLIPBOARD_BYTES: usize = 60 * 1024; // Fits cleanly in one encrypted u16 frame (<65535)
pub const MAX_URL_BYTES: usize = 2048;
#[allow(dead_code)]
pub const FILE_CHUNK_SIZE: usize = 60 * 1024;
pub const FILE_PROGRESS_ACK_INTERVAL: u64 = 2 * 1024 * 1024; // ACK every 2 MiB written to disk

// Audio volume mute modes for OP_SET_AUDIO_VOLUME
pub const AUDIO_MUTE_KEEP: u8 = 0;
pub const AUDIO_MUTE_SET: u8 = 1;
pub const AUDIO_MUTE_UNSET: u8 = 2;
pub const AUDIO_MUTE_TOGGLE: u8 = 3;

// Gamepad status codes for OP_GAMEPAD_STATUS
pub const GAMEPAD_STATUS_INACTIVE: u8 = 0;
pub const GAMEPAD_STATUS_NATIVE_ACTIVE: u8 = 1;
pub const GAMEPAD_STATUS_DRIVER_MISSING: u8 = 2;

// System action IDs for OP_SYS_ACTION
#[allow(dead_code)]
pub const SYS_DISPLAY_INTERNAL: u8 = 0x01; // PC Screen Only
#[allow(dead_code)]
pub const SYS_DISPLAY_CLONE: u8 = 0x02;    // Duplicate
#[allow(dead_code)]
pub const SYS_DISPLAY_EXTEND: u8 = 0x03;   // Extend
#[allow(dead_code)]
pub const SYS_DISPLAY_EXTERNAL: u8 = 0x04; // Second Screen Only
pub const SYS_LOCK: u8 = 0x10;             // Lock Screen
pub const SYS_SLEEP: u8 = 0x11;            // Sleep
pub const SYS_SHUTDOWN: u8 = 0x12;         // Power Off
pub const SYS_REBOOT: u8 = 0x13;           // Reboot
pub const SYS_MONITOR_OFF: u8 = 0x14;      // Turn Display Off

// Server -> Client TCP opcodes
pub const OP_PAIR_CHALLENGE: u8 = 0x81;
pub const OP_PAIR_OK: u8 = 0x82;
pub const OP_AUTH_ERR: u8 = 0x83;
pub const OP_AUTH_OK: u8 = 0x84;
pub const OP_AUTH_CHALLENGE: u8 = 0x85; // [server_nonce: 16]
pub const OP_LED_STATE: u8 = 0x90; // 1-byte USB HID LED bitmask (0x01 Num, 0x02 Caps, 0x04 Scroll)
pub const OP_APP_LIST_CHUNK: u8 = 0x91; // [flags: u8 (0x01 = final)][utf8 json chunk]
pub const OP_LAUNCH_RESULT: u8 = 0x92;  // [status: u8 (0 = ok, 1 = err)][utf8 msg]
pub const OP_APP_ICON_CHUNK: u8 = 0x93; // [flags: u8 (0x01 = final)][png/jpg icon bytes]
pub const OP_AUDIO_STATE: u8 = 0x94;    // [utf8 json: {"v":72,"m":false,"a":"id","d":[...]}]
pub const OP_NOW_PLAYING_STATE: u8 = 0x95; // [utf8 json: {"p":true,"t":"...","a":"...","s":"..."}]
pub const OP_GAMEPAD_STATUS: u8 = 0x96; // [status: u8 (0=inactive,1=native,2=driver_missing)]
pub const OP_SHARING_STATE: u8 = 0x97;  // [enabled: u8 (0=disabled,1=enabled)]
pub const OP_CLIPBOARD_STATE: u8 = 0x98;// [status: u8][utf8 text or error]
pub const OP_SHARING_RESULT: u8 = 0x99; // [status: u8][utf8 message]
pub const OP_FILE_ACK: u8 = 0x9A;       // [status: u8][bytes_received: u64 BE][utf8 optional msg/filename]
pub const OP_PONG: u8 = 0xB0;

#[allow(dead_code)]
pub const LED_NUM_LOCK: u8 = 0x01;
pub const LED_CAPS_LOCK: u8 = 0x02;
#[allow(dead_code)]
pub const LED_SCROLL_LOCK: u8 = 0x04;

pub const MAX_FRAME_LEN: usize = 4096;
pub const MAX_AUTH_FRAME_LEN: usize = 65_535;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InputEvent {
    MouseMove { dx: i16, dy: i16, wheel: i8, pan: i8 },
    MouseButton { button_bit: u8, down: bool },
    MouseClick { button_bit: u8 },
    KeyModifier { mod_bit: u8, down: bool },
    KeyState { hid_code: u8, down: bool },
    KeyTap { mods: u8, hid_code: u8 },
    KeyRepeat { mods: u8, hid_code: u8, count: u16 },
    KeyCombo { mods: u8, hid_codes: Vec<u8> },
    TextUtf8(String),
    ConsumerTap { usage: u16 },
    ReleaseAll,
    SystemAction { action: u8 },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct UdpMotionPacket {
    pub udp_key: [u8; 8],
    pub seq: u32,
    pub dx: i16,
    pub dy: i16,
    pub wheel: i8,
    pub pan: i8,
}

#[allow(dead_code)]
pub fn encode_udp_motion(pkt: &UdpMotionPacket) -> [u8; UDP_PACKET_LEN] {
    let mut out = [0u8; UDP_PACKET_LEN];
    out[0] = UDP_MAGIC[0];
    out[1] = UDP_MAGIC[1];
    out[2..10].copy_from_slice(&pkt.udp_key);
    out[10..14].copy_from_slice(&pkt.seq.to_be_bytes());
    out[14..16].copy_from_slice(&pkt.dx.to_be_bytes());
    out[16..18].copy_from_slice(&pkt.dy.to_be_bytes());
    out[18] = pkt.wheel as u8;
    out[19] = pkt.pan as u8;
    out
}

pub fn parse_udp_motion(buf: &[u8]) -> Option<UdpMotionPacket> {
    if buf.len() != UDP_PACKET_LEN || buf[0] != UDP_MAGIC[0] || buf[1] != UDP_MAGIC[1] {
        return None;
    }
    let mut udp_key = [0u8; 8];
    udp_key.copy_from_slice(&buf[2..10]);
    let seq = u32::from_be_bytes([buf[10], buf[11], buf[12], buf[13]]);
    let dx = i16::from_be_bytes([buf[14], buf[15]]);
    let dy = i16::from_be_bytes([buf[16], buf[17]]);
    let wheel = buf[18] as i8;
    let pan = buf[19] as i8;
    Some(UdpMotionPacket { udp_key, seq, dx, dy, wheel, pan })
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct GamepadReport {
    pub buttons: u16,
    pub lt: u8,
    pub rt: u8,
    pub lx: i16,
    pub ly: i16,
    pub rx: i16,
    pub ry: i16,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct UdpGamepadPacket {
    pub udp_key: [u8; 8],
    pub seq: u32,
    pub report: GamepadReport,
}

#[allow(dead_code)]
pub fn encode_gamepad_report(r: &GamepadReport) -> [u8; GAMEPAD_REPORT_LEN] {
    let mut out = [0u8; GAMEPAD_REPORT_LEN];
    out[0..2].copy_from_slice(&r.buttons.to_be_bytes());
    out[2] = r.lt;
    out[3] = r.rt;
    out[4..6].copy_from_slice(&r.lx.to_be_bytes());
    out[6..8].copy_from_slice(&r.ly.to_be_bytes());
    out[8..10].copy_from_slice(&r.rx.to_be_bytes());
    out[10..12].copy_from_slice(&r.ry.to_be_bytes());
    out
}

pub fn decode_gamepad_report(buf: &[u8]) -> Option<GamepadReport> {
    if buf.len() < GAMEPAD_REPORT_LEN {
        return None;
    }
    Some(GamepadReport {
        buttons: u16::from_be_bytes([buf[0], buf[1]]),
        lt: buf[2],
        rt: buf[3],
        lx: i16::from_be_bytes([buf[4], buf[5]]),
        ly: i16::from_be_bytes([buf[6], buf[7]]),
        rx: i16::from_be_bytes([buf[8], buf[9]]),
        ry: i16::from_be_bytes([buf[10], buf[11]]),
    })
}

#[allow(dead_code)]
pub fn encode_udp_gamepad(pkt: &UdpGamepadPacket) -> [u8; UDP_GAMEPAD_PACKET_LEN] {
    let mut out = [0u8; UDP_GAMEPAD_PACKET_LEN];
    out[0] = UDP_GAMEPAD_MAGIC[0];
    out[1] = UDP_GAMEPAD_MAGIC[1];
    out[2..10].copy_from_slice(&pkt.udp_key);
    out[10..14].copy_from_slice(&pkt.seq.to_be_bytes());
    out[14..26].copy_from_slice(&encode_gamepad_report(&pkt.report));
    out
}

pub fn parse_udp_gamepad(buf: &[u8]) -> Option<UdpGamepadPacket> {
    if buf.len() != UDP_GAMEPAD_PACKET_LEN
        || buf[0] != UDP_GAMEPAD_MAGIC[0]
        || buf[1] != UDP_GAMEPAD_MAGIC[1]
    {
        return None;
    }
    let mut udp_key = [0u8; 8];
    udp_key.copy_from_slice(&buf[2..10]);
    let seq = u32::from_be_bytes([buf[10], buf[11], buf[12], buf[13]]);
    let report = decode_gamepad_report(&buf[14..26])?;
    Some(UdpGamepadPacket { udp_key, seq, report })
}

#[allow(dead_code)]
pub fn read_frame<R: Read>(r: &mut R) -> io::Result<(u8, Vec<u8>)> {
    let mut hdr = [0u8; 2];
    r.read_exact(&mut hdr)?;
    let len = u16::from_be_bytes(hdr) as usize;
    if len == 0 || len > MAX_FRAME_LEN {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid frame length"));
    }
    let mut body = vec![0u8; len];
    r.read_exact(&mut body)?;
    let op = body[0];
    let payload = body[1..].to_vec();
    Ok((op, payload))
}

/// Incremental, timeout-safe TCP frame reader.
///
/// Unlike `read_frame` (which uses `read_exact` and can lose partial bytes if a 200 ms read
/// timeout fires mid-frame), `FrameReader` buffers partial reads across `WouldBlock`/`TimedOut`
/// boundaries and returns `Ok(None)` until a full frame is assembled.
pub struct FrameReader {
    buf: Vec<u8>,
    pos: usize,
    read_scratch: Vec<u8>,
    max_frame_len: usize,
}

impl FrameReader {
    pub fn new() -> Self {
        Self {
            buf: Vec::with_capacity(512),
            pos: 0,
            read_scratch: Vec::new(),
            max_frame_len: MAX_FRAME_LEN,
        }
    }

    pub fn set_max_frame_len(&mut self, max_len: usize) {
        self.max_frame_len = max_len.clamp(MAX_FRAME_LEN, MAX_AUTH_FRAME_LEN);
    }

    /// Reads the next complete `(op, payload)` frame.
    /// - Returns `Ok(Some((op, payload)))` when a full frame is available.
    /// - Returns `Ok(None)` when the underlying stream timed out / would block before a full
    ///   frame arrived; buffered partial bytes are preserved for the next call.
    /// - Returns `Err(...)` on EOF (`UnexpectedEof`), invalid frame length (`InvalidData`),
    ///   or fatal socket I/O errors.
    pub fn next_frame<R: Read>(&mut self, r: &mut R) -> io::Result<Option<(u8, Vec<u8>)>> {
        let desired_scratch = if self.max_frame_len > MAX_FRAME_LEN {
            64 * 1024
        } else {
            8 * 1024
        };
        if self.read_scratch.len() < desired_scratch {
            self.read_scratch.resize(desired_scratch, 0);
        }
        loop {
            if let Some(frame) = self.try_pop_frame()? {
                return Ok(Some(frame));
            }
            match r.read(&mut self.read_scratch) {
                Ok(0) => {
                    return Err(io::Error::new(
                        io::ErrorKind::UnexpectedEof,
                        "connection closed",
                    ));
                }
                Ok(n) => {
                    self.buf.extend_from_slice(&self.read_scratch[..n]);
                }
                Err(e)
                    if e.kind() == io::ErrorKind::WouldBlock
                        || e.kind() == io::ErrorKind::TimedOut =>
                {
                    return Ok(None);
                }
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(e) => return Err(e),
            }
        }
    }

    fn try_pop_frame(&mut self) -> io::Result<Option<(u8, Vec<u8>)>> {
        let avail = self.buf.len().saturating_sub(self.pos);
        if avail < 2 {
            return Ok(None);
        }
        let len = u16::from_be_bytes([self.buf[self.pos], self.buf[self.pos + 1]]) as usize;
        if len == 0 || len > self.max_frame_len {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "invalid frame length",
            ));
        }
        let needed = 2 + len;
        if avail < needed {
            return Ok(None);
        }
        let op = self.buf[self.pos + 2];
        let payload = self.buf[self.pos + 3..self.pos + needed].to_vec();
        self.pos += needed;
        if self.pos >= self.buf.len() {
            self.buf.clear();
            self.pos = 0;
        } else if self.pos >= 65_536 {
            let rem = self.buf.len() - self.pos;
            self.buf.copy_within(self.pos.., 0);
            self.buf.truncate(rem);
            self.pos = 0;
        }
        Ok(Some((op, payload)))
    }
}

pub fn write_frame<W: Write>(w: &mut W, op: u8, payload: &[u8]) -> io::Result<()> {
    let total = 1 + payload.len();
    if total > MAX_AUTH_FRAME_LEN {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "frame too large"));
    }
    // Zero-allocation fast path for small control/mouse/key/LED frames (<= 128 bytes).
    if total <= 128 {
        let mut stack = [0u8; 130];
        let len_bytes = (total as u16).to_be_bytes();
        stack[0] = len_bytes[0];
        stack[1] = len_bytes[1];
        stack[2] = op;
        stack[3..3 + payload.len()].copy_from_slice(payload);
        w.write_all(&stack[..2 + total])?;
        return w.flush();
    }
    let mut buf = Vec::with_capacity(2 + total);
    buf.extend_from_slice(&(total as u16).to_be_bytes());
    buf.push(op);
    buf.extend_from_slice(payload);
    w.write_all(&buf)?;
    w.flush()
}

pub fn decode_input_event(op: u8, payload: &[u8]) -> Option<InputEvent> {
    match op {
        OP_MOUSE_MOVE if payload.len() >= 6 => Some(InputEvent::MouseMove {
            dx: i16::from_be_bytes([payload[0], payload[1]]),
            dy: i16::from_be_bytes([payload[2], payload[3]]),
            wheel: payload[4] as i8,
            pan: payload[5] as i8,
        }),
        OP_MOUSE_BTN if payload.len() >= 2 => Some(InputEvent::MouseButton {
            button_bit: payload[0],
            down: payload[1] != 0,
        }),
        OP_MOUSE_CLICK if !payload.is_empty() => Some(InputEvent::MouseClick {
            button_bit: payload[0],
        }),
        OP_KEY_MOD if payload.len() >= 2 => Some(InputEvent::KeyModifier {
            mod_bit: payload[0],
            down: payload[1] != 0,
        }),
        OP_KEY_STATE if payload.len() >= 2 => Some(InputEvent::KeyState {
            hid_code: payload[0],
            down: payload[1] != 0,
        }),
        OP_KEY_TAP if payload.len() >= 2 => Some(InputEvent::KeyTap {
            mods: payload[0],
            hid_code: payload[1],
        }),
        OP_KEY_REPEAT if payload.len() >= 4 => Some(InputEvent::KeyRepeat {
            mods: payload[0],
            hid_code: payload[1],
            count: u16::from_be_bytes([payload[2], payload[3]]).min(1024),
        }),
        OP_KEY_COMBO if payload.len() >= 2 => {
            let mods = payload[0];
            let count = (payload[1] as usize).min(6);
            if payload.len() < 2 + count {
                return None;
            }
            Some(InputEvent::KeyCombo {
                mods,
                hid_codes: payload[2..2 + count].to_vec(),
            })
        }
        OP_TEXT_UTF8 => {
            let s = String::from_utf8(payload.to_vec()).ok()?;
            Some(InputEvent::TextUtf8(s))
        }
        OP_CONSUMER_TAP if payload.len() >= 2 => Some(InputEvent::ConsumerTap {
            usage: u16::from_be_bytes([payload[0], payload[1]]),
        }),
        OP_RELEASE_ALL => Some(InputEvent::ReleaseAll),
        OP_SYS_ACTION if !payload.is_empty() => Some(InputEvent::SystemAction {
            action: payload[0],
        }),
        _ => None,
    }
}

/// Zero-allocation 6-byte wire encoder for `InputEvent::MouseMove` shared by `encode_input_event`
/// and the high-frequency Windows Session-0 input agent pipe.
#[allow(dead_code)]
pub fn encode_mouse_move(dx: i16, dy: i16, wheel: i8, pan: i8) -> [u8; 6] {
    let [dx_hi, dx_lo] = dx.to_be_bytes();
    let [dy_hi, dy_lo] = dy.to_be_bytes();
    [dx_hi, dx_lo, dy_hi, dy_lo, wheel as u8, pan as u8]
}

#[allow(dead_code)]
pub fn encode_input_event(ev: &InputEvent) -> (u8, Vec<u8>) {
    match ev {
        InputEvent::MouseMove { dx, dy, wheel, pan } => {
            (OP_MOUSE_MOVE, encode_mouse_move(*dx, *dy, *wheel, *pan).to_vec())
        }
        InputEvent::MouseButton { button_bit, down } => {
            (OP_MOUSE_BTN, vec![*button_bit, if *down { 1 } else { 0 }])
        }
        InputEvent::MouseClick { button_bit } => (OP_MOUSE_CLICK, vec![*button_bit]),
        InputEvent::KeyModifier { mod_bit, down } => {
            (OP_KEY_MOD, vec![*mod_bit, if *down { 1 } else { 0 }])
        }
        InputEvent::KeyState { hid_code, down } => {
            (OP_KEY_STATE, vec![*hid_code, if *down { 1 } else { 0 }])
        }
        InputEvent::KeyTap { mods, hid_code } => (OP_KEY_TAP, vec![*mods, *hid_code]),
        InputEvent::KeyRepeat { mods, hid_code, count } => {
            let c = (*count).min(1024).to_be_bytes();
            (OP_KEY_REPEAT, vec![*mods, *hid_code, c[0], c[1]])
        }
        InputEvent::KeyCombo { mods, hid_codes } => {
            let n = hid_codes.len().min(6);
            let mut p = Vec::with_capacity(2 + n);
            p.push(*mods);
            p.push(n as u8);
            p.extend_from_slice(&hid_codes[..n]);
            (OP_KEY_COMBO, p)
        }
        InputEvent::TextUtf8(s) => (OP_TEXT_UTF8, s.as_bytes().to_vec()),
        InputEvent::ConsumerTap { usage } => (OP_CONSUMER_TAP, usage.to_be_bytes().to_vec()),
        InputEvent::ReleaseAll => (OP_RELEASE_ALL, Vec::new()),
        InputEvent::SystemAction { action } => (OP_SYS_ACTION, vec![*action]),
    }
}

pub fn format_discovery_reply(hostname: &str, os_name: &str, mac: Option<&str>) -> String {
    let clean_host = hostname.replace('|', "-").trim().to_string();
    let host = if clean_host.is_empty() { "PC" } else { &clean_host };
    let clean_mac = mac.unwrap_or("").trim();
    if clean_mac.is_empty() {
        format!(
            "{}|{}|{}|{}|{}|{}",
            DISCOVERY_REPLY_PREFIX, host, os_name, TCP_PORT, UDP_PORT, PROTOCOL_VERSION
        )
    } else {
        format!(
            "{}|{}|{}|{}|{}|{}|{}",
            DISCOVERY_REPLY_PREFIX, host, os_name, TCP_PORT, UDP_PORT, PROTOCOL_VERSION, clean_mac
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn udp_motion_packet_roundtrips() {
        let pkt = UdpMotionPacket {
            udp_key: [1, 2, 3, 4, 5, 6, 7, 8],
            seq: 42,
            dx: -120,
            dy: 340,
            wheel: -3,
            pan: 2,
        };
        let bytes = encode_udp_motion(&pkt);
        assert_eq!(bytes.len(), UDP_PACKET_LEN);
        assert_eq!(parse_udp_motion(&bytes), Some(pkt));
    }

    #[test]
    fn tcp_frame_and_input_events_roundtrip() {
        let events = vec![
            InputEvent::MouseMove { dx: 12, dy: -8, wheel: 1, pan: -1 },
            InputEvent::MouseButton { button_bit: 1, down: true },
            InputEvent::MouseClick { button_bit: 2 },
            InputEvent::KeyModifier { mod_bit: 0x01, down: true },
            InputEvent::KeyState { hid_code: 0x1A, down: true },
            InputEvent::KeyState { hid_code: 0x1A, down: false },
            InputEvent::KeyTap { mods: 0x04, hid_code: 0x3D },
            InputEvent::KeyRepeat { mods: 0x00, hid_code: 0x50, count: 84 },
            InputEvent::KeyCombo { mods: 0x0A, hid_codes: vec![0x50] },
            InputEvent::TextUtf8("Hello PC!".into()),
            InputEvent::ConsumerTap { usage: 0x00CD },
            InputEvent::ReleaseAll,
            InputEvent::SystemAction { action: SYS_DISPLAY_EXTEND },
            InputEvent::SystemAction { action: SYS_LOCK },
        ];
        for ev in events {
            let (op, payload) = encode_input_event(&ev);
            let mut wire = Vec::new();
            write_frame(&mut wire, op, &payload).unwrap();
            let mut cursor = std::io::Cursor::new(wire);
            let (op2, payload2) = read_frame(&mut cursor).unwrap();
            assert_eq!(op, op2);
            assert_eq!(decode_input_event(op2, &payload2), Some(ev));
        }
    }

    #[test]
    fn frame_reader_preserves_partial_bytes_across_timeouts_and_handles_pipelined_frames() {
        struct ChunkedTimeoutReader {
            chunks: Vec<io::Result<Vec<u8>>>,
            idx: usize,
        }
        impl Read for ChunkedTimeoutReader {
            fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
                if self.idx >= self.chunks.len() {
                    return Ok(0);
                }
                let item = std::mem::replace(&mut self.chunks[self.idx], Ok(Vec::new()));
                self.idx += 1;
                match item {
                    Ok(bytes) => {
                        let n = bytes.len().min(buf.len());
                        buf[..n].copy_from_slice(&bytes[..n]);
                        Ok(n)
                    }
                    Err(e) => Err(e),
                }
            }
        }

        let mut wire1 = Vec::new();
        write_frame(&mut wire1, OP_TEXT_UTF8, b"Hello split!").unwrap();
        let mut wire2 = Vec::new();
        write_frame(&mut wire2, OP_PING, b"42").unwrap();

        // Split frame 1 across 1-byte header, TimedOut, 2nd header byte + partial body, WouldBlock, rest + frame 2
        let mut rest_and_two = wire1[5..].to_vec();
        rest_and_two.extend_from_slice(&wire2);

        let mut src = ChunkedTimeoutReader {
            chunks: vec![
                Ok(wire1[..1].to_vec()),
                Err(io::Error::new(io::ErrorKind::TimedOut, "timeout 1")),
                Ok(wire1[1..5].to_vec()),
                Err(io::Error::new(io::ErrorKind::WouldBlock, "would block")),
                Ok(rest_and_two),
            ],
            idx: 0,
        };

        let mut reader = FrameReader::new();
        assert_eq!(reader.next_frame(&mut src).unwrap(), None);
        assert_eq!(reader.next_frame(&mut src).unwrap(), None);
        assert_eq!(
            reader.next_frame(&mut src).unwrap(),
            Some((OP_TEXT_UTF8, b"Hello split!".to_vec()))
        );
        // Frame 2 is already buffered in FrameReader and pops immediately without reading EOF
        assert_eq!(
            reader.next_frame(&mut src).unwrap(),
            Some((OP_PING, b"42".to_vec()))
        );
        assert_eq!(
            reader.next_frame(&mut src).unwrap_err().kind(),
            io::ErrorKind::UnexpectedEof
        );
    }

    #[test]
    fn frame_reader_rejects_zero_and_oversized_lengths() {
        let mut reader = FrameReader::new();
        let mut bad_zero = std::io::Cursor::new(vec![0x00, 0x00]);
        assert_eq!(
            reader.next_frame(&mut bad_zero).unwrap_err().kind(),
            io::ErrorKind::InvalidData
        );

        let mut reader2 = FrameReader::new();
        let too_big = ((MAX_FRAME_LEN + 1) as u16).to_be_bytes();
        let mut bad_big = std::io::Cursor::new(too_big.to_vec());
        assert_eq!(
            reader2.next_frame(&mut bad_big).unwrap_err().kind(),
            io::ErrorKind::InvalidData
        );
    }

    #[test]
    fn accepted_stream_from_nonblocking_listener_blocks_until_read_timeout() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        listener.set_nonblocking(true).unwrap();
        let _client = std::net::TcpStream::connect(addr).unwrap();
        let mut accepted = loop {
            match listener.accept() {
                Ok((s, _)) => break s,
                Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                    std::thread::sleep(std::time::Duration::from_millis(5));
                }
                Err(e) => panic!("accept failed: {}", e),
            }
        };
        // Critical on Windows Winsock: clear inherited non-blocking flag before relying on read_timeout.
        accepted.set_nonblocking(false).unwrap();
        accepted
            .set_read_timeout(Some(std::time::Duration::from_millis(80)))
            .unwrap();
        let mut fr = FrameReader::new();
        let start = std::time::Instant::now();
        assert_eq!(fr.next_frame(&mut accepted).unwrap(), None);
        assert!(
            start.elapsed() >= std::time::Duration::from_millis(50),
            "FrameReader returned immediately instead of blocking for read_timeout (elapsed={:?})",
            start.elapsed()
        );
    }

    #[test]
    fn encode_mouse_move_matches_input_event_wire_format() {
        let ev = InputEvent::MouseMove {
            dx: -320,
            dy: 145,
            wheel: -3,
            pan: 2,
        };
        let payload = encode_mouse_move(-320, 145, -3, 2);
        let (op, vec_payload) = encode_input_event(&ev);
        assert_eq!(op, OP_MOUSE_MOVE);
        assert_eq!(payload.as_slice(), vec_payload.as_slice());
        assert_eq!(decode_input_event(OP_MOUSE_MOVE, &payload), Some(ev));
    }

    #[test]
    fn udp_gamepad_roundtrip() {
        let pkt = UdpGamepadPacket {
            udp_key: [1, 2, 3, 4, 5, 6, 7, 8],
            seq: 999,
            report: GamepadReport {
                buttons: 0xF30F,
                lt: 200,
                rt: 255,
                lx: -32768,
                ly: 32767,
                rx: 1234,
                ry: -5678,
            },
        };
        let bytes = encode_udp_gamepad(&pkt);
        assert_eq!(bytes.len(), UDP_GAMEPAD_PACKET_LEN);
        assert_eq!(parse_udp_gamepad(&bytes), Some(pkt));
        assert_eq!(parse_udp_motion(&bytes), None);
    }
}
