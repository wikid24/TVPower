//! Zero-dependency macOS CoreGraphics + IOKit input injector, Accessibility permission check,
//! multi-monitor cursor clamping with delta accumulation, Caps Lock toggle/read, and system actions.

use super::audio_media;
use crate::hid_map::{
    consumer_to_macos_nx, hid_to_macos_vk, modifier_bit_to_macos_vk, CONSUMER_MUTE,
    CONSUMER_VOL_DOWN, CONSUMER_VOL_UP, MOD_LEFT_ALT, MOD_LEFT_CTRL, MOD_LEFT_GUI,
    MOD_LEFT_SHIFT, MOD_RIGHT_ALT, MOD_RIGHT_CTRL, MOD_RIGHT_GUI, MOD_RIGHT_SHIFT, MOUSE_LEFT,
    MOUSE_MIDDLE, MOUSE_RIGHT,
};
use crate::protocol::{
    AUDIO_MUTE_TOGGLE, CAP_AUDIO_CONTROL, InputEvent, LED_CAPS_LOCK, SYS_LOCK, SYS_MONITOR_OFF,
    SYS_REBOOT, SYS_SHUTDOWN, SYS_SLEEP,
};
use crate::server::InputBackend;
use std::ffi::{c_char, c_int, c_void, CStr};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::ptr;
use std::sync::Mutex;
use std::thread;
use std::time::{Duration, Instant};

// ── CoreGraphics / CoreFoundation / ApplicationServices / IOKit FFI ──────────

type CGEventRef = *mut c_void;
type CGEventSourceRef = *mut c_void;
type CGDirectDisplayID = u32;
type CGEventType = u32;
type CGMouseButton = u32;
type CGEventFlags = u64;
type CGEventTapLocation = u32;
type CGScrollEventUnit = u32;
type CGEventField = u32;
type CGKeyCode = u16;
type CGEventSourceStateID = i32;

#[repr(C)]
#[derive(Clone, Copy, Debug)]
struct CGPoint {
    x: f64,
    y: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Debug)]
struct CGSize {
    width: f64,
    height: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Debug)]
struct CGRect {
    origin: CGPoint,
    size: CGSize,
}

const K_CG_HID_EVENT_TAP: CGEventTapLocation = 0;
const K_CG_EVENT_SOURCE_STATE_HID_SYSTEM_STATE: CGEventSourceStateID = 1;
const K_CG_SCROLL_EVENT_UNIT_LINE: CGScrollEventUnit = 1;

const K_CG_EVENT_LEFT_MOUSE_DOWN: CGEventType = 1;
const K_CG_EVENT_LEFT_MOUSE_UP: CGEventType = 2;
const K_CG_EVENT_RIGHT_MOUSE_DOWN: CGEventType = 3;
const K_CG_EVENT_RIGHT_MOUSE_UP: CGEventType = 4;
const K_CG_EVENT_MOUSE_MOVED: CGEventType = 5;
const K_CG_EVENT_LEFT_MOUSE_DRAGGED: CGEventType = 6;
const K_CG_EVENT_RIGHT_MOUSE_DRAGGED: CGEventType = 7;
const K_CG_EVENT_FLAGS_CHANGED: CGEventType = 12;
const K_CG_EVENT_OTHER_MOUSE_DOWN: CGEventType = 25;
const K_CG_EVENT_OTHER_MOUSE_UP: CGEventType = 26;
const K_CG_EVENT_OTHER_MOUSE_DRAGGED: CGEventType = 27;

const K_CG_MOUSE_BUTTON_LEFT: CGMouseButton = 0;
const K_CG_MOUSE_BUTTON_RIGHT: CGMouseButton = 1;
const K_CG_MOUSE_BUTTON_CENTER: CGMouseButton = 2;

const K_CG_MOUSE_EVENT_CLICK_STATE: CGEventField = 1;
const K_CG_MOUSE_EVENT_DELTA_X: CGEventField = 4;
const K_CG_MOUSE_EVENT_DELTA_Y: CGEventField = 5;

const K_CG_EVENT_FLAG_MASK_ALPHA_SHIFT: CGEventFlags = 0x0001_0000;
const K_CG_EVENT_FLAG_MASK_SHIFT: CGEventFlags = 0x0002_0000;
const K_CG_EVENT_FLAG_MASK_CONTROL: CGEventFlags = 0x0004_0000;
const K_CG_EVENT_FLAG_MASK_ALTERNATE: CGEventFlags = 0x0008_0000;
const K_CG_EVENT_FLAG_MASK_COMMAND: CGEventFlags = 0x0010_0000;
const K_CG_EVENT_FLAG_MASK_NUMERIC_PAD: CGEventFlags = 0x0020_0000;
const K_CG_EVENT_FLAG_MASK_SECONDARY_FN: CGEventFlags = 0x0080_0000;

const K_VK_ANSI_Q: CGKeyCode = 0x0C;
const K_VK_RETURN: CGKeyCode = 0x24;
const K_VK_TAB: CGKeyCode = 0x30;
const HID_CAPS_LOCK: u8 = 0x39;

#[link(name = "CoreGraphics", kind = "framework")]
extern "C" {
    fn CGEventCreate(source: CGEventSourceRef) -> CGEventRef;
    fn CGEventGetLocation(event: CGEventRef) -> CGPoint;
    fn CGEventCreateMouseEvent(
        source: CGEventSourceRef,
        mouse_type: CGEventType,
        mouse_cursor_position: CGPoint,
        mouse_button: CGMouseButton,
    ) -> CGEventRef;
    fn CGEventCreateScrollWheelEvent2(
        source: CGEventSourceRef,
        units: CGScrollEventUnit,
        wheel_count: u32,
        wheel1: i32,
        wheel2: i32,
        wheel3: i32,
    ) -> CGEventRef;
    fn CGEventCreateKeyboardEvent(
        source: CGEventSourceRef,
        virtual_key: CGKeyCode,
        key_down: bool,
    ) -> CGEventRef;
    fn CGEventKeyboardSetUnicodeString(
        event: CGEventRef,
        string_length: usize,
        unicode_string: *const u16,
    );
    fn CGEventSetType(event: CGEventRef, r#type: CGEventType);
    fn CGEventSetFlags(event: CGEventRef, flags: CGEventFlags);
    fn CGEventSetIntegerValueField(event: CGEventRef, field: CGEventField, value: i64);
    fn CGEventPost(tap: CGEventTapLocation, event: CGEventRef);
    fn CGEventSourceFlagsState(state_id: CGEventSourceStateID) -> CGEventFlags;
    fn CGGetActiveDisplayList(
        max_displays: u32,
        active_displays: *mut CGDirectDisplayID,
        display_count: *mut u32,
    ) -> i32;
    fn CGDisplayBounds(display: CGDirectDisplayID) -> CGRect;
    fn CGMainDisplayID() -> CGDirectDisplayID;
}

#[link(name = "CoreFoundation", kind = "framework")]
extern "C" {
    fn CFRelease(cf: *const c_void);
}

#[link(name = "ApplicationServices", kind = "framework")]
extern "C" {
    fn AXIsProcessTrusted() -> u8;
}

// IOKit HID system event posting for macOS media keys & Caps Lock toggle
type MachPortT = u32;
type IoObjectT = u32;
type IoConnectT = u32;
type KernReturnT = i32;

const K_IO_HID_PARAM_CONNECT_TYPE: u32 = 1;
const K_IO_HID_CAPS_LOCK_STATE: c_int = 1;
const NX_SYSDEFINED: u32 = 14;
const NX_SUBTYPE_AUX_CONTROL_BUTTONS: i16 = 8;

#[repr(C)]
#[derive(Clone, Copy)]
#[allow(clippy::upper_case_acronyms)]
struct IOGPoint {
    x: i16,
    y: i16,
}

/// 64-byte, 8-byte aligned zero-padded `NXEventData` compound payload (covers the full
/// 56-byte `NXEventData` union in `<IOKit/hidsystem/IOLLEvent.h>` on both arm64 & x86_64).
#[repr(C, align(8))]
#[derive(Clone, Copy)]
struct NXEventDataBuf {
    reserved: i16,
    sub_type: i16,
    misc_l: [i32; 15],
}

#[link(name = "IOKit", kind = "framework")]
extern "C" {
    fn IOServiceMatching(name: *const c_char) -> *mut c_void;
    fn IOServiceGetMatchingService(main_port: MachPortT, matching: *mut c_void) -> IoObjectT;
    fn IOServiceOpen(
        service: IoObjectT,
        owning_task: MachPortT,
        r#type: u32,
        connect: *mut IoConnectT,
    ) -> KernReturnT;
    fn IOServiceClose(connect: IoConnectT) -> KernReturnT;
    fn IOObjectRelease(object: IoObjectT) -> KernReturnT;
    fn IOHIDPostEvent(
        connect: IoConnectT,
        event_type: u32,
        location: IOGPoint,
        event_data: *const NXEventDataBuf,
        event_data_version: u32,
        event_flags: u32,
        options: u32,
    ) -> KernReturnT;
    fn IOHIDGetModifierLockState(
        handle: IoConnectT,
        selector: c_int,
        state: *mut u8,
    ) -> KernReturnT;
    fn IOHIDSetModifierLockState(
        handle: IoConnectT,
        selector: c_int,
        state: u8,
    ) -> KernReturnT;
}

extern "C" {
    static mach_task_self_: MachPortT;
    fn gethostname(name: *mut c_char, len: usize) -> c_int;
    pub(super) fn geteuid() -> u32;
}

pub(super) fn is_accessibility_trusted() -> bool {
    unsafe { AXIsProcessTrusted() != 0 }
}

pub(super) fn open_accessibility_settings() {
    let mut cmd = Command::new("/usr/bin/open");
    cmd.arg("x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility");
    spawn_and_reap(cmd);
}

pub(super) fn hostname() -> String {
    let mut buf = [0u8; 256];
    let rc = unsafe { gethostname(buf.as_mut_ptr() as *mut c_char, buf.len() - 1) };
    if rc == 0 {
        if let Ok(s) = unsafe { CStr::from_ptr(buf.as_ptr() as *const c_char) }.to_str() {
            let trimmed = s.trim();
            let clean = trimmed.strip_suffix(".local").unwrap_or(trimmed);
            if !clean.is_empty() {
                return clean.to_string();
            }
        }
    }
    "Mac".to_string()
}

pub(super) fn home_dir() -> Option<PathBuf> {
    std::env::var_os("HOME")
        .filter(|h| !h.is_empty())
        .map(PathBuf::from)
}

pub(super) fn token_store_path() -> PathBuf {
    let base = home_dir().unwrap_or_else(|| {
        std::env::temp_dir().join(format!("tvpower-u{}", unsafe { geteuid() }))
    });
    base.join("Library")
        .join("Application Support")
        .join("TVPower")
        .join("paired_tokens.txt")
}

pub(super) fn spawn_and_reap(mut cmd: Command) {
    cmd.stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    if let Ok(mut child) = cmd.spawn() {
        let _ = thread::Builder::new()
            .name("tvp-reap".into())
            .spawn(move || {
                let _ = child.wait();
            });
    }
}

fn modifier_bits_to_cg_flags(mods: u8) -> CGEventFlags {
    let mut flags: CGEventFlags = 0;
    if mods & (MOD_LEFT_CTRL | MOD_RIGHT_CTRL) != 0 {
        flags |= K_CG_EVENT_FLAG_MASK_CONTROL;
    }
    if mods & (MOD_LEFT_SHIFT | MOD_RIGHT_SHIFT) != 0 {
        flags |= K_CG_EVENT_FLAG_MASK_SHIFT;
    }
    if mods & (MOD_LEFT_ALT | MOD_RIGHT_ALT) != 0 {
        flags |= K_CG_EVENT_FLAG_MASK_ALTERNATE;
    }
    if mods & (MOD_LEFT_GUI | MOD_RIGHT_GUI) != 0 {
        flags |= K_CG_EVENT_FLAG_MASK_COMMAND;
    }
    flags
}

fn live_alpha_shift_flag() -> CGEventFlags {
    let live = unsafe { CGEventSourceFlagsState(K_CG_EVENT_SOURCE_STATE_HID_SYSTEM_STATE) };
    live & K_CG_EVENT_FLAG_MASK_ALPHA_SHIFT
}

fn extra_flags_for_hid(hid: u8) -> CGEventFlags {
    match hid {
        0x4F..=0x52 => K_CG_EVENT_FLAG_MASK_NUMERIC_PAD | K_CG_EVENT_FLAG_MASK_SECONDARY_FN,
        0x3A..=0x45 | 0x49..=0x4E | 0x68..=0x6F => K_CG_EVENT_FLAG_MASK_SECONDARY_FN,
        _ => 0,
    }
}

fn current_cursor_point() -> Option<CGPoint> {
    unsafe {
        let ev = CGEventCreate(ptr::null_mut());
        if ev.is_null() {
            return None;
        }
        let pt = CGEventGetLocation(ev);
        CFRelease(ev);
        if pt.x.is_finite() && pt.y.is_finite() {
            Some(pt)
        } else {
            None
        }
    }
}

fn is_valid_display_rect(r: &CGRect) -> bool {
    r.origin.x.is_finite()
        && r.origin.y.is_finite()
        && r.size.width.is_finite()
        && r.size.height.is_finite()
        && r.size.width >= 1.0
        && r.size.height >= 1.0
}

fn query_display_bounds() -> Vec<CGRect> {
    let mut ids = [0 as CGDirectDisplayID; 16];
    let mut count: u32 = 0;
    let rc = unsafe { CGGetActiveDisplayList(ids.len() as u32, ids.as_mut_ptr(), &mut count) };
    if rc == 0 && count > 0 {
        ids[..(count as usize).min(ids.len())]
            .iter()
            .map(|&id| unsafe { CGDisplayBounds(id) })
            .filter(is_valid_display_rect)
            .collect()
    } else {
        let main = unsafe { CGDisplayBounds(CGMainDisplayID()) };
        if is_valid_display_rect(&main) {
            vec![main]
        } else {
            Vec::new()
        }
    }
}

fn clamp_to_bounds(pt: CGPoint, bounds: &[CGRect]) -> CGPoint {
    if bounds.is_empty() || !pt.x.is_finite() || !pt.y.is_finite() {
        return pt;
    }
    for r in bounds {
        let max_x = (r.origin.x + r.size.width - 1.0).max(r.origin.x);
        let max_y = (r.origin.y + r.size.height - 1.0).max(r.origin.y);
        if pt.x >= r.origin.x && pt.x <= max_x && pt.y >= r.origin.y && pt.y <= max_y {
            return pt;
        }
    }
    let mut best = pt;
    let mut best_dist_sq = f64::INFINITY;
    for r in bounds {
        let max_x = (r.origin.x + r.size.width - 1.0).max(r.origin.x);
        let max_y = (r.origin.y + r.size.height - 1.0).max(r.origin.y);
        let cx = pt.x.clamp(r.origin.x, max_x);
        let cy = pt.y.clamp(r.origin.y, max_y);
        let dx = pt.x - cx;
        let dy = pt.y - cy;
        let dist_sq = dx * dx + dy * dy;
        if dist_sq < best_dist_sq {
            best_dist_sq = dist_sq;
            best = CGPoint { x: cx, y: cy };
        }
    }
    best
}

fn with_hid_connect(f: impl FnOnce(IoConnectT)) {
    unsafe {
        let matching = IOServiceMatching(b"IOHIDSystem\0".as_ptr() as *const c_char);
        if matching.is_null() {
            return;
        }
        let service = IOServiceGetMatchingService(0, matching);
        if service == 0 {
            return;
        }
        let mut connect: IoConnectT = 0;
        let rc = IOServiceOpen(
            service,
            mach_task_self_,
            K_IO_HID_PARAM_CONNECT_TYPE,
            &mut connect,
        );
        IOObjectRelease(service);
        if rc != 0 || connect == 0 {
            return;
        }
        f(connect);
        let _ = IOServiceClose(connect);
    }
}

fn post_nx_media_key(nx_key: u32) {
    with_hid_connect(|connect| unsafe {
        let loc = IOGPoint { x: 0, y: 0 };
        for state in [0x0Au32, 0x0Bu32] {
            let mut data = NXEventDataBuf {
                reserved: 0,
                sub_type: NX_SUBTYPE_AUX_CONTROL_BUTTONS,
                misc_l: [0; 15],
            };
            data.misc_l[0] = ((nx_key << 16) | (state << 8)) as i32;
            let _ = IOHIDPostEvent(connect, NX_SYSDEFINED, loc, &data, 2, 0, 0);
        }
    });
}

fn toggle_caps_lock() {
    with_hid_connect(|connect| unsafe {
        let mut cur: u8 = 0;
        if IOHIDGetModifierLockState(connect, K_IO_HID_CAPS_LOCK_STATE, &mut cur) == 0 {
            let next: u8 = if cur == 0 { 1 } else { 0 };
            let _ = IOHIDSetModifierLockState(connect, K_IO_HID_CAPS_LOCK_STATE, next);
        }
    });
}

struct MacInputState {
    held_buttons: u8,
    held_mods: u8,
    held_keys: Vec<u16>,
    last_click_btn: u8,
    last_click_at: Option<Instant>,
    last_click_pt: CGPoint,
    click_count: i64,
    // High-rate UDP mouse delta coalescing & display-bounds cache
    last_base_pt: Option<CGPoint>,
    last_posted_pt: Option<CGPoint>,
    last_posted_at: Option<Instant>,
    cached_displays: Vec<CGRect>,
    displays_cached_at: Option<Instant>,
}

impl MacInputState {
    fn new() -> Self {
        Self {
            held_buttons: 0,
            held_mods: 0,
            held_keys: Vec::new(),
            last_click_btn: 0,
            last_click_at: None,
            last_click_pt: CGPoint { x: 0.0, y: 0.0 },
            click_count: 0,
            last_base_pt: None,
            last_posted_pt: None,
            last_posted_at: None,
            cached_displays: Vec::new(),
            displays_cached_at: None,
        }
    }

    fn display_bounds(&mut self) -> &[CGRect] {
        let stale = self
            .displays_cached_at
            .map(|t| t.elapsed() >= Duration::from_secs(2))
            .unwrap_or(true);
        if stale || self.cached_displays.is_empty() {
            self.cached_displays = query_display_bounds();
            self.displays_cached_at = Some(Instant::now());
        }
        &self.cached_displays
    }

    fn post_mouse(
        &self,
        ev_type: CGEventType,
        pt: CGPoint,
        button: CGMouseButton,
        click_state: i64,
        dx: i64,
        dy: i64,
    ) {
        unsafe {
            let ev = CGEventCreateMouseEvent(ptr::null_mut(), ev_type, pt, button);
            if ev.is_null() {
                return;
            }
            if click_state > 0 {
                CGEventSetIntegerValueField(ev, K_CG_MOUSE_EVENT_CLICK_STATE, click_state);
            }
            if dx != 0 {
                CGEventSetIntegerValueField(ev, K_CG_MOUSE_EVENT_DELTA_X, dx);
            }
            if dy != 0 {
                CGEventSetIntegerValueField(ev, K_CG_MOUSE_EVENT_DELTA_Y, dy);
            }
            if self.held_mods != 0 {
                CGEventSetFlags(ev, modifier_bits_to_cg_flags(self.held_mods));
            }
            CGEventPost(K_CG_HID_EVENT_TAP, ev);
            CFRelease(ev);
        }
    }

    fn post_scroll(&self, wheel: i8, pan: i8) {
        if wheel == 0 && pan == 0 {
            return;
        }
        unsafe {
            let ev = CGEventCreateScrollWheelEvent2(
                ptr::null_mut(),
                K_CG_SCROLL_EVENT_UNIT_LINE,
                2,
                (wheel as i32) * 3,
                -(pan as i32) * 3,
                0,
            );
            if ev.is_null() {
                return;
            }
            if self.held_mods != 0 {
                CGEventSetFlags(ev, modifier_bits_to_cg_flags(self.held_mods));
            }
            CGEventPost(K_CG_HID_EVENT_TAP, ev);
            CFRelease(ev);
        }
    }

    fn post_key(&self, vk: CGKeyCode, down: bool, flags: CGEventFlags) {
        unsafe {
            let ev = CGEventCreateKeyboardEvent(ptr::null_mut(), vk, down);
            if ev.is_null() {
                return;
            }
            CGEventSetFlags(ev, flags);
            CGEventPost(K_CG_HID_EVENT_TAP, ev);
            CFRelease(ev);
        }
    }

    /// Standalone macOS modifier keys must emit `kCGEventFlagsChanged` with updated modifier flags.
    fn post_modifier_flags_changed(&self, vk: CGKeyCode, flags: CGEventFlags) {
        unsafe {
            let ev = CGEventCreateKeyboardEvent(ptr::null_mut(), vk, false);
            if ev.is_null() {
                return;
            }
            CGEventSetType(ev, K_CG_EVENT_FLAGS_CHANGED);
            CGEventSetFlags(ev, flags);
            CGEventPost(K_CG_HID_EVENT_TAP, ev);
            CFRelease(ev);
        }
    }

    fn flush_unicode_units(&self, utf16: &[u16]) {
        if utf16.is_empty() {
            return;
        }
        unsafe {
            let down = CGEventCreateKeyboardEvent(ptr::null_mut(), 0, true);
            if !down.is_null() {
                // Force flags = 0 so virtual key 0 (kVK_ANSI_A) never triggers Cmd+A / Ctrl+A
                CGEventSetFlags(down, 0);
                CGEventKeyboardSetUnicodeString(down, utf16.len(), utf16.as_ptr());
                CGEventPost(K_CG_HID_EVENT_TAP, down);
                CFRelease(down);
            }
            let up = CGEventCreateKeyboardEvent(ptr::null_mut(), 0, false);
            if !up.is_null() {
                CGEventSetFlags(up, 0);
                CGEventKeyboardSetUnicodeString(up, utf16.len(), utf16.as_ptr());
                CGEventPost(K_CG_HID_EVENT_TAP, up);
                CFRelease(up);
            }
        }
    }

    /// Emits 1 Unicode scalar (1 BMP `u16` or 2 surrogate `u16`s) per `CGEvent` so Chrome,
    /// Electron, Firefox, and JetBrains apps never drop characters 2..N; maps `\n`/`\r`/`\t` to real keys.
    fn post_unicode(&self, text: &str) {
        let mut chars = text.chars().peekable();
        while let Some(ch) = chars.next() {
            match ch {
                '\r' => {
                    if chars.peek() == Some(&'\n') {
                        chars.next();
                    }
                    self.post_key(K_VK_RETURN, true, 0);
                    self.post_key(K_VK_RETURN, false, 0);
                }
                '\n' => {
                    self.post_key(K_VK_RETURN, true, 0);
                    self.post_key(K_VK_RETURN, false, 0);
                }
                '\t' => {
                    self.post_key(K_VK_TAB, true, 0);
                    self.post_key(K_VK_TAB, false, 0);
                }
                c => {
                    let mut tmp = [0u16; 2];
                    let encoded = c.encode_utf16(&mut tmp);
                    self.flush_unicode_units(encoded);
                }
            }
        }
    }

    /// Resolves the live cursor position, coalescing against `last_posted_pt` when WindowServer
    /// has not yet processed a recent async `CGEventPost` so fast swipes & clicks never snap back.
    fn resolved_cursor_point(&mut self) -> Option<CGPoint> {
        let cur = current_cursor_point()?;
        let recent = self
            .last_posted_at
            .map(|t| t.elapsed() <= Duration::from_millis(40))
            .unwrap_or(false);
        match (recent, self.last_base_pt, self.last_posted_pt) {
            (true, Some(base), Some(posted))
                if (cur.x - base.x).abs() < 0.5 && (cur.y - base.y).abs() < 0.5 =>
            {
                Some(posted)
            }
            _ => {
                self.last_base_pt = Some(cur);
                Some(cur)
            }
        }
    }

    fn next_click_count(&mut self, btn_bit: u8, pt: CGPoint) -> i64 {
        let now = Instant::now();
        let is_multi = self.last_click_btn == btn_bit
            && self
                .last_click_at
                .map(|t| now.duration_since(t) <= Duration::from_millis(500))
                .unwrap_or(false)
            && (pt.x - self.last_click_pt.x).abs() <= 6.0
            && (pt.y - self.last_click_pt.y).abs() <= 6.0;
        self.click_count = if is_multi {
            (self.click_count + 1).min(3)
        } else {
            1
        };
        self.last_click_btn = btn_bit;
        self.last_click_at = Some(now);
        self.last_click_pt = pt;
        self.click_count
    }

    fn mouse_button(&mut self, button_bit: u8, down: bool) {
        let Some(pt) = self.resolved_cursor_point() else {
            return;
        };
        let (down_type, up_type, cg_btn) = match button_bit {
            MOUSE_LEFT => (
                K_CG_EVENT_LEFT_MOUSE_DOWN,
                K_CG_EVENT_LEFT_MOUSE_UP,
                K_CG_MOUSE_BUTTON_LEFT,
            ),
            MOUSE_RIGHT => (
                K_CG_EVENT_RIGHT_MOUSE_DOWN,
                K_CG_EVENT_RIGHT_MOUSE_UP,
                K_CG_MOUSE_BUTTON_RIGHT,
            ),
            MOUSE_MIDDLE => (
                K_CG_EVENT_OTHER_MOUSE_DOWN,
                K_CG_EVENT_OTHER_MOUSE_UP,
                K_CG_MOUSE_BUTTON_CENTER,
            ),
            _ => return,
        };
        if down {
            self.held_buttons |= button_bit;
            let count = self.next_click_count(button_bit, pt);
            self.post_mouse(down_type, pt, cg_btn, count, 0, 0);
        } else {
            self.held_buttons &= !button_bit;
            let count = if self.last_click_btn == button_bit {
                self.click_count.max(1)
            } else {
                1
            };
            self.post_mouse(up_type, pt, cg_btn, count, 0, 0);
        }
    }

    fn set_modifier_bit(&mut self, bit: u8, down: bool) {
        if down {
            self.held_mods |= bit;
        } else {
            self.held_mods &= !bit;
        }
        if let Some(vk) = modifier_bit_to_macos_vk(bit) {
            let flags = modifier_bits_to_cg_flags(self.held_mods) | live_alpha_shift_flag();
            self.post_modifier_flags_changed(vk, flags);
        }
    }

    fn press_temp_mods(&self, mods: u8) -> CGEventFlags {
        let alpha = live_alpha_shift_flag();
        let mut running = self.held_mods;
        for bit in [
            MOD_LEFT_CTRL,
            MOD_LEFT_SHIFT,
            MOD_LEFT_ALT,
            MOD_LEFT_GUI,
            MOD_RIGHT_CTRL,
            MOD_RIGHT_SHIFT,
            MOD_RIGHT_ALT,
            MOD_RIGHT_GUI,
        ] {
            if mods & bit != 0 && self.held_mods & bit == 0 {
                running |= bit;
                if let Some(vk) = modifier_bit_to_macos_vk(bit) {
                    self.post_modifier_flags_changed(vk, modifier_bits_to_cg_flags(running) | alpha);
                }
            }
        }
        modifier_bits_to_cg_flags(running) | alpha
    }

    fn release_temp_mods(&self, mods: u8) {
        let alpha = live_alpha_shift_flag();
        let mut running = self.held_mods | mods;
        for bit in [
            MOD_RIGHT_GUI,
            MOD_RIGHT_ALT,
            MOD_RIGHT_SHIFT,
            MOD_RIGHT_CTRL,
            MOD_LEFT_GUI,
            MOD_LEFT_ALT,
            MOD_LEFT_SHIFT,
            MOD_LEFT_CTRL,
        ] {
            if mods & bit != 0 && self.held_mods & bit == 0 {
                running &= !bit;
                if let Some(vk) = modifier_bit_to_macos_vk(bit) {
                    self.post_modifier_flags_changed(vk, modifier_bits_to_cg_flags(running) | alpha);
                }
            }
        }
    }

    fn release_all(&mut self) {
        let held_btns = self.held_buttons;
        for b in [MOUSE_LEFT, MOUSE_RIGHT, MOUSE_MIDDLE] {
            if held_btns & b != 0 {
                self.mouse_button(b, false);
            }
        }
        let keys: Vec<u16> = self.held_keys.drain(..).collect();
        let alpha = live_alpha_shift_flag();
        for vk in keys {
            self.post_key(vk, false, alpha);
        }
        let mut running = self.held_mods;
        self.held_mods = 0;
        for bit in [
            MOD_LEFT_CTRL,
            MOD_LEFT_SHIFT,
            MOD_LEFT_ALT,
            MOD_LEFT_GUI,
            MOD_RIGHT_CTRL,
            MOD_RIGHT_SHIFT,
            MOD_RIGHT_ALT,
            MOD_RIGHT_GUI,
        ] {
            if running & bit != 0 {
                running &= !bit;
                if let Some(vk) = modifier_bit_to_macos_vk(bit) {
                    self.post_modifier_flags_changed(vk, modifier_bits_to_cg_flags(running) | alpha);
                }
            }
        }
    }

    fn handle_system_action(&self, action: u8) {
        match action {
            SYS_LOCK => {
                // macOS Lock Screen shortcut: Control + Command + Q (with proper FlagsChanged transitions)
                let lock_mods = MOD_LEFT_CTRL | MOD_LEFT_GUI;
                let flags = self.press_temp_mods(lock_mods);
                self.post_key(K_VK_ANSI_Q, true, flags);
                self.post_key(K_VK_ANSI_Q, false, flags);
                self.release_temp_mods(lock_mods);
            }
            SYS_SLEEP => {
                let mut cmd = Command::new("/usr/bin/pmset");
                cmd.arg("sleepnow");
                spawn_and_reap(cmd);
            }
            SYS_MONITOR_OFF => {
                let mut cmd = Command::new("/usr/bin/pmset");
                cmd.arg("displaysleepnow");
                spawn_and_reap(cmd);
            }
            SYS_SHUTDOWN => {
                let mut cmd = Command::new("/usr/bin/osascript");
                cmd.args(["-e", "tell application \"System Events\" to shut down"]);
                spawn_and_reap(cmd);
            }
            SYS_REBOOT => {
                let mut cmd = Command::new("/usr/bin/osascript");
                cmd.args(["-e", "tell application \"System Events\" to restart"]);
                spawn_and_reap(cmd);
            }
            _ => {}
        }
    }

    fn inject(&mut self, ev: &InputEvent) {
        match ev {
            InputEvent::MouseMove { dx, dy, wheel, pan } => {
                if *dx != 0 || *dy != 0 {
                    if let Some(origin) = self.resolved_cursor_point() {
                        let raw_next = CGPoint {
                            x: origin.x + *dx as f64,
                            y: origin.y + *dy as f64,
                        };
                        let next = clamp_to_bounds(raw_next, self.display_bounds());
                        self.last_posted_pt = Some(next);
                        self.last_posted_at = Some(Instant::now());

                        let (ev_type, btn) = if self.held_buttons & MOUSE_LEFT != 0 {
                            (K_CG_EVENT_LEFT_MOUSE_DRAGGED, K_CG_MOUSE_BUTTON_LEFT)
                        } else if self.held_buttons & MOUSE_RIGHT != 0 {
                            (K_CG_EVENT_RIGHT_MOUSE_DRAGGED, K_CG_MOUSE_BUTTON_RIGHT)
                        } else if self.held_buttons & MOUSE_MIDDLE != 0 {
                            (K_CG_EVENT_OTHER_MOUSE_DRAGGED, K_CG_MOUSE_BUTTON_CENTER)
                        } else {
                            (K_CG_EVENT_MOUSE_MOVED, K_CG_MOUSE_BUTTON_LEFT)
                        };
                        self.post_mouse(ev_type, next, btn, 0, *dx as i64, *dy as i64);
                    }
                }
                if *wheel != 0 || *pan != 0 {
                    self.post_scroll(*wheel, *pan);
                }
            }
            InputEvent::MouseButton { button_bit, down } => {
                self.mouse_button(*button_bit, *down);
            }
            InputEvent::MouseClick { button_bit } => {
                self.mouse_button(*button_bit, true);
                self.mouse_button(*button_bit, false);
            }
            InputEvent::KeyModifier { mod_bit, down } => {
                self.set_modifier_bit(*mod_bit, *down);
            }
            InputEvent::KeyState { hid_code, down } => {
                if *hid_code == HID_CAPS_LOCK {
                    if *down {
                        toggle_caps_lock();
                    }
                    return;
                }
                if let Some(vk) = hid_to_macos_vk(*hid_code) {
                    if *down {
                        if !self.held_keys.contains(&vk) {
                            self.held_keys.push(vk);
                        }
                    } else {
                        self.held_keys.retain(|&k| k != vk);
                    }
                    let flags = modifier_bits_to_cg_flags(self.held_mods)
                        | live_alpha_shift_flag()
                        | extra_flags_for_hid(*hid_code);
                    self.post_key(vk, *down, flags);
                }
            }
            InputEvent::KeyTap { mods, hid_code } => {
                if *hid_code == HID_CAPS_LOCK && *mods == 0 {
                    toggle_caps_lock();
                    return;
                }
                if let Some(vk) = hid_to_macos_vk(*hid_code) {
                    let flags = self.press_temp_mods(*mods) | extra_flags_for_hid(*hid_code);
                    self.post_key(vk, true, flags);
                    self.post_key(vk, false, flags);
                    self.release_temp_mods(*mods);
                }
            }
            InputEvent::KeyRepeat {
                mods,
                hid_code,
                count,
            } => {
                if let Some(vk) = hid_to_macos_vk(*hid_code) {
                    let flags = self.press_temp_mods(*mods) | extra_flags_for_hid(*hid_code);
                    let reps = (*count).min(1024);
                    for i in 0..reps {
                        self.post_key(vk, true, flags);
                        self.post_key(vk, false, flags);
                        if reps > 16 && (i + 1) % 8 == 0 {
                            thread::sleep(Duration::from_millis(2));
                        }
                    }
                    self.release_temp_mods(*mods);
                }
            }
            InputEvent::KeyCombo { mods, hid_codes } => {
                let pairs: Vec<(u8, u16)> = hid_codes
                    .iter()
                    .filter_map(|&c| hid_to_macos_vk(c).map(|vk| (c, vk)))
                    .collect();
                if !pairs.is_empty() {
                    let base = self.press_temp_mods(*mods);
                    for &(hid, vk) in &pairs {
                        self.post_key(vk, true, base | extra_flags_for_hid(hid));
                    }
                    for &(hid, vk) in pairs.iter().rev() {
                        self.post_key(vk, false, base | extra_flags_for_hid(hid));
                    }
                    self.release_temp_mods(*mods);
                }
            }
            InputEvent::TextUtf8(text) => {
                self.post_unicode(text);
            }
            InputEvent::ConsumerTap { usage } => match *usage {
                CONSUMER_VOL_UP => {
                    if !audio_media::step_volume(5) {
                        if let Some(nx) = consumer_to_macos_nx(*usage) {
                            post_nx_media_key(nx);
                        }
                    }
                }
                CONSUMER_VOL_DOWN => {
                    if !audio_media::step_volume(-5) {
                        if let Some(nx) = consumer_to_macos_nx(*usage) {
                            post_nx_media_key(nx);
                        }
                    }
                }
                CONSUMER_MUTE => {
                    if !audio_media::set_audio_volume(255, AUDIO_MUTE_TOGGLE) {
                        if let Some(nx) = consumer_to_macos_nx(*usage) {
                            post_nx_media_key(nx);
                        }
                    }
                }
                other => {
                    if let Some(nx) = consumer_to_macos_nx(other) {
                        post_nx_media_key(nx);
                    }
                }
            },
            InputEvent::ReleaseAll => {
                self.release_all();
            }
            InputEvent::SystemAction { action } => {
                self.handle_system_action(*action);
            }
        }
    }
}

pub struct MacInputBackend {
    state: Mutex<MacInputState>,
    pub backend_label: &'static str,
}

impl MacInputBackend {
    pub fn open() -> Self {
        Self {
            state: Mutex::new(MacInputState::new()),
            backend_label: "CoreGraphics + CoreAudio (macOS)",
        }
    }
}

impl InputBackend for MacInputBackend {
    fn inject(&self, ev: &InputEvent) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.inject(ev);
    }

    fn lock_led_mask(&self) -> Option<u8> {
        let flags = unsafe { CGEventSourceFlagsState(K_CG_EVENT_SOURCE_STATE_HID_SYSTEM_STATE) };
        let mask = if flags & K_CG_EVENT_FLAG_MASK_ALPHA_SHIFT != 0 {
            LED_CAPS_LOCK
        } else {
            0
        };
        Some(mask)
    }

    fn capabilities(&self) -> u8 {
        let mut caps = 0u8;
        if audio_media::has_audio_control() {
            caps |= CAP_AUDIO_CONTROL;
        }
        caps
    }

    fn query_audio_state_json(&self) -> Option<String> {
        audio_media::query_audio_state_json()
    }

    fn set_audio_device(&self, device_id: &str) -> bool {
        audio_media::set_audio_device(device_id)
    }

    fn set_audio_volume(&self, volume_pct: u8, mute_mode: u8) -> bool {
        audio_media::set_audio_volume(volume_pct, mute_mode)
    }

    fn read_clipboard(&self) -> Result<Option<String>, (u8, String)> {
        use crate::protocol::{MAX_CLIPBOARD_BYTES, SHARING_ERR_DISABLED, SHARING_ERR_IO};
        use crate::sharing::run_command_bounded_stdout;
        if is_running_as_root() {
            return Err((SHARING_ERR_DISABLED, "Clipboard sharing is disabled when running as root".to_string()));
        }
        let mut cmd = std::process::Command::new("/usr/bin/pbpaste");
        cmd.env("LC_CTYPE", "UTF-8").env_remove("LC_ALL");
        let (ok, bytes, truncated) = run_command_bounded_stdout(
            cmd,
            MAX_CLIPBOARD_BYTES + 1,
            Duration::from_secs(2),
        )
        .map_err(|e| (SHARING_ERR_IO, format!("pbpaste failed: {}", e)))?;
        if truncated {
            // Return > MAX_CLIPBOARD_BYTES so server responds with CLIPBOARD_STATUS_TOO_LARGE
            return Ok(Some(" ".repeat(MAX_CLIPBOARD_BYTES + 1)));
        }
        if !ok {
            return Ok(None);
        }
        let s = String::from_utf8_lossy(&bytes).to_string();
        Ok(if s.is_empty() { None } else { Some(s) })
    }

    fn write_clipboard(&self, text: &str) -> Result<(), (u8, String)> {
        use crate::protocol::{SHARING_ERR_DISABLED, SHARING_ERR_IO};
        use crate::sharing::run_command_write_clipboard;
        if is_running_as_root() {
            return Err((SHARING_ERR_DISABLED, "Clipboard sharing is disabled when running as root".to_string()));
        }
        let mut cmd = std::process::Command::new("/usr/bin/pbcopy");
        cmd.env("LC_CTYPE", "UTF-8").env_remove("LC_ALL");
        match run_command_write_clipboard(cmd, text.as_bytes(), Duration::from_millis(500)) {
            Ok(true) => Ok(()),
            Ok(false) => Err((SHARING_ERR_IO, "pbcopy exited with an error".to_string())),
            Err(e) => Err((SHARING_ERR_IO, format!("pbcopy failed: {}", e))),
        }
    }

    fn open_url(&self, url: &str) -> Result<(), (u8, String)> {
        use crate::protocol::{SHARING_ERR_DISABLED, SHARING_ERR_IO};
        if is_running_as_root() {
            return Err((SHARING_ERR_DISABLED, "Opening URLs is disabled when running as root".to_string()));
        }
        let status = std::process::Command::new("/usr/bin/open")
            .arg("--")
            .arg(url)
            .status()
            .map_err(|e| (SHARING_ERR_IO, format!("Failed to open URL: {}", e)))?;
        if status.success() {
            Ok(())
        } else {
            Err((SHARING_ERR_IO, "macOS could not open URL".to_string()))
        }
    }

    fn notify_transfer_event(&self, title: &str, body: &str) {
        super::tray::send_desktop_notification(title, body);
    }
}

fn is_running_as_root() -> bool {
    extern "C" {
        fn geteuid() -> u32;
    }
    unsafe { geteuid() == 0 }
}
