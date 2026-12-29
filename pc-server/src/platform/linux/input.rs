//! Linux input backends (/dev/uinput + X11 XTest fallback), sysfs lock LEDs, and system actions.

use super::audio_media;
use super::gamepad::LinuxGamepad;
use crate::hid_map::{
    ascii_to_hid, consumer_to_evdev, hid_to_evdev, MOD_LEFT_ALT, MOD_LEFT_CTRL, MOD_LEFT_GUI,
    MOD_LEFT_SHIFT, MOD_RIGHT_ALT, MOD_RIGHT_CTRL, MOD_RIGHT_GUI, MOD_RIGHT_SHIFT, MOUSE_LEFT,
    MOUSE_MIDDLE, MOUSE_RIGHT,
};
use crate::protocol::{
    GamepadReport, InputEvent, CAP_AUDIO_CONTROL, CAP_GAMEPAD_XINPUT, CAP_NOW_PLAYING,
    LED_CAPS_LOCK, LED_NUM_LOCK, LED_SCROLL_LOCK, SYS_DISPLAY_CLONE, SYS_DISPLAY_EXTEND,
    SYS_DISPLAY_EXTERNAL, SYS_DISPLAY_INTERNAL, SYS_LOCK, SYS_MONITOR_OFF, SYS_REBOOT,
    SYS_SHUTDOWN, SYS_SLEEP,
};
use crate::server::InputBackend;
use std::ffi::{c_char, c_int, c_long, c_uint, c_ulong, c_void};
use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::os::unix::io::AsRawFd;
use std::path::PathBuf;
use std::process::Command;
use std::sync::Mutex;
use std::thread;
use std::time::Duration;

// ---- Linux libc / ioctl FFI ----

extern "C" {
    fn ioctl(fd: c_int, request: c_ulong, ...) -> c_int;
    pub(super) fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
    pub(super) fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    fn gethostname(name: *mut c_char, len: usize) -> c_int;
    pub(super) fn geteuid() -> c_uint;
}

pub(super) const RTLD_LAZY: c_int = 1;

// evdev event types & codes
const EV_SYN: u16 = 0x00;
const EV_KEY: u16 = 0x01;
const EV_REL: u16 = 0x02;
const SYN_REPORT: u16 = 0x00;

const REL_X: u16 = 0x00;
const REL_Y: u16 = 0x01;
const REL_HWHEEL: u16 = 0x06;
const REL_WHEEL: u16 = 0x08;

const BTN_LEFT: u16 = 0x110;
const BTN_RIGHT: u16 = 0x111;
const BTN_MIDDLE: u16 = 0x112;

const KEY_LEFTCTRL: u16 = 29;
const KEY_LEFTSHIFT: u16 = 42;
const KEY_RIGHTSHIFT: u16 = 54;
const KEY_LEFTALT: u16 = 56;
const KEY_RIGHTCTRL: u16 = 97;
const KEY_RIGHTALT: u16 = 100;
const KEY_LEFTMETA: u16 = 125;
const KEY_RIGHTMETA: u16 = 126;

// uinput ioctl numbers (Linux asm-generic)
const UI_DEV_CREATE: c_ulong = 0x5501;
const UI_DEV_DESTROY: c_ulong = 0x5502;
const UI_SET_EVBIT: c_ulong = 0x4004_5564;
const UI_SET_KEYBIT: c_ulong = 0x4004_5565;
const UI_SET_RELBIT: c_ulong = 0x4004_5566;
// _IOW('U', 3, struct uinput_setup) where sizeof(uinput_setup) == 92
const UI_DEV_SETUP: c_ulong = 0x405C_5503;

#[repr(C)]
#[derive(Clone, Copy)]
struct TimeVal {
    tv_sec: c_long,
    tv_usec: c_long,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct LinuxInputEvent {
    time: TimeVal,
    ev_type: u16,
    code: u16,
    value: i32,
}

#[repr(C)]
struct InputId {
    bustype: u16,
    vendor: u16,
    product: u16,
    version: u16,
}

#[repr(C)]
struct UinputSetup {
    id: InputId,
    name: [u8; 80],
    ff_effects_max: u32,
}

pub fn hostname() -> String {
    let mut buf = [0u8; 256];
    let ok = unsafe { gethostname(buf.as_mut_ptr() as *mut c_char, buf.len()) } == 0;
    if ok {
        let len = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
        let s = String::from_utf8_lossy(&buf[..len]).trim().to_string();
        if !s.is_empty() {
            return s;
        }
    }
    "Linux-PC".to_string()
}

pub fn token_store_path(service_mode: bool) -> PathBuf {
    if service_mode {
        return PathBuf::from("/var/lib/tvpower-server/tokens.txt");
    }
    if let Ok(xdg) = std::env::var("XDG_CONFIG_HOME") {
        if !xdg.is_empty() {
            return PathBuf::from(xdg).join("tvpower-server").join("tokens.txt");
        }
    }
    if let Ok(home) = std::env::var("HOME") {
        if !home.is_empty() {
            return PathBuf::from(home)
                .join(".config")
                .join("tvpower-server")
                .join("tokens.txt");
        }
    }
    if let Ok(runtime) = std::env::var("XDG_RUNTIME_DIR") {
        if !runtime.is_empty() {
            return PathBuf::from(runtime).join("tvpower-server").join("tokens.txt");
        }
    }
    // Last-resort per-UID private directory (0o700 set by AuthStore::save_locked) instead of
    // a shared predictable file directly in world-writable /tmp.
    let uid = unsafe { geteuid() };
    PathBuf::from(format!("/tmp/tvpower-server-{}", uid)).join("tokens.txt")
}

// ============================================================================
// 1. /dev/uinput Kernel Input Backend
// ============================================================================

struct UinputState {
    file: File,
    held_buttons: u8,
    held_mods: u8,
    held_keys: Vec<u16>,
}

impl UinputState {
    fn open() -> std::io::Result<Self> {
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .open("/dev/uinput")?;
        let fd = file.as_raw_fd();
        unsafe {
            if ioctl(fd, UI_SET_EVBIT, EV_KEY as c_int) < 0
                || ioctl(fd, UI_SET_EVBIT, EV_REL as c_int) < 0
                || ioctl(fd, UI_SET_EVBIT, EV_SYN as c_int) < 0
            {
                return Err(std::io::Error::last_os_error());
            }
            for rel in [REL_X, REL_Y, REL_WHEEL, REL_HWHEEL] {
                ioctl(fd, UI_SET_RELBIT, rel as c_int);
            }
            for btn in [BTN_LEFT, BTN_RIGHT, BTN_MIDDLE] {
                ioctl(fd, UI_SET_KEYBIT, btn as c_int);
            }
            for key in 1u16..=248u16 {
                ioctl(fd, UI_SET_KEYBIT, key as c_int);
            }

            let mut setup = UinputSetup {
                id: InputId {
                    bustype: 0x03, // BUS_USB
                    vendor: 0x1D6B,
                    product: 0x0104,
                    version: 1,
                },
                name: [0u8; 80],
                ff_effects_max: 0,
            };
            let label = b"TV Power Virtual Mouse & Keyboard";
            setup.name[..label.len()].copy_from_slice(label);

            if ioctl(fd, UI_DEV_SETUP, &setup as *const UinputSetup) < 0 {
                return Err(std::io::Error::last_os_error());
            }
            if ioctl(fd, UI_DEV_CREATE) < 0 {
                return Err(std::io::Error::last_os_error());
            }
        }
        Ok(Self {
            file,
            held_buttons: 0,
            held_mods: 0,
            held_keys: Vec::new(),
        })
    }

    fn make_event(ev_type: u16, code: u16, value: i32) -> LinuxInputEvent {
        LinuxInputEvent {
            time: TimeVal {
                tv_sec: 0,
                tv_usec: 0,
            },
            ev_type,
            code,
            value,
        }
    }

    fn emit_batch(&mut self, events: &[LinuxInputEvent]) {
        if events.is_empty() {
            return;
        }
        let bytes = unsafe {
            std::slice::from_raw_parts(
                events.as_ptr() as *const u8,
                std::mem::size_of_val(events),
            )
        };
        let _ = self.file.write_all(bytes);
    }

    fn emit(&mut self, ev_type: u16, code: u16, value: i32) {
        let ev = Self::make_event(ev_type, code, value);
        self.emit_batch(&[ev]);
    }

    fn sync(&mut self) {
        self.emit(EV_SYN, SYN_REPORT, 0);
    }

    fn set_mod_bit(&mut self, bit: u8, down: bool) {
        let code = match bit {
            MOD_LEFT_CTRL => KEY_LEFTCTRL,
            MOD_LEFT_SHIFT => KEY_LEFTSHIFT,
            MOD_LEFT_ALT => KEY_LEFTALT,
            MOD_LEFT_GUI => KEY_LEFTMETA,
            MOD_RIGHT_CTRL => KEY_RIGHTCTRL,
            MOD_RIGHT_SHIFT => KEY_RIGHTSHIFT,
            MOD_RIGHT_ALT => KEY_RIGHTALT,
            MOD_RIGHT_GUI => KEY_RIGHTMETA,
            _ => return,
        };
        if down {
            self.held_mods |= bit;
        } else {
            self.held_mods &= !bit;
        }
        self.emit(EV_KEY, code, if down { 1 } else { 0 });
    }

    fn apply_mod_mask(&mut self, mask: u8, down: bool) {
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
            if (mask & bit) != 0 {
                self.set_mod_bit(bit, down);
            }
        }
    }

    fn mouse_btn_code(bit: u8) -> Option<u16> {
        match bit {
            MOUSE_LEFT => Some(BTN_LEFT),
            MOUSE_RIGHT => Some(BTN_RIGHT),
            MOUSE_MIDDLE => Some(BTN_MIDDLE),
            _ => None,
        }
    }

    fn inject(&mut self, ev: &InputEvent) {
        match ev {
            InputEvent::MouseMove {
                dx,
                dy,
                wheel,
                pan,
            } => {
                let mut batch = [Self::make_event(EV_SYN, SYN_REPORT, 0); 5];
                let mut n = 0usize;
                if *dx != 0 {
                    batch[n] = Self::make_event(EV_REL, REL_X, *dx as i32);
                    n += 1;
                }
                if *dy != 0 {
                    batch[n] = Self::make_event(EV_REL, REL_Y, *dy as i32);
                    n += 1;
                }
                if *wheel != 0 {
                    batch[n] = Self::make_event(EV_REL, REL_WHEEL, *wheel as i32);
                    n += 1;
                }
                if *pan != 0 {
                    batch[n] = Self::make_event(EV_REL, REL_HWHEEL, *pan as i32);
                    n += 1;
                }
                if n > 0 {
                    batch[n] = Self::make_event(EV_SYN, SYN_REPORT, 0);
                    n += 1;
                    self.emit_batch(&batch[..n]);
                }
            }
            InputEvent::MouseButton { button_bit, down } => {
                if let Some(code) = Self::mouse_btn_code(*button_bit) {
                    if *down {
                        self.held_buttons |= *button_bit;
                    } else {
                        self.held_buttons &= !*button_bit;
                    }
                    self.emit(EV_KEY, code, if *down { 1 } else { 0 });
                    self.sync();
                }
            }
            InputEvent::MouseClick { button_bit } => {
                if let Some(code) = Self::mouse_btn_code(*button_bit) {
                    self.emit(EV_KEY, code, 1);
                    self.sync();
                    thread::sleep(Duration::from_millis(25));
                    self.emit(EV_KEY, code, 0);
                    self.sync();
                }
            }
            InputEvent::KeyModifier { mod_bit, down } => {
                self.set_mod_bit(*mod_bit, *down);
                self.sync();
            }
            InputEvent::KeyState { hid_code, down } => {
                if let Some(code) = hid_to_evdev(*hid_code) {
                    if *down {
                        if !self.held_keys.contains(&code) && self.held_keys.len() < 16 {
                            self.held_keys.push(code);
                        }
                    } else {
                        self.held_keys.retain(|&k| k != code);
                    }
                    self.emit(EV_KEY, code, if *down { 1 } else { 0 });
                    self.sync();
                }
            }
            InputEvent::KeyTap { hid_code, mods } => {
                let Some(code) = hid_to_evdev(*hid_code) else {
                    return;
                };
                let extra = *mods & !self.held_mods;
                if extra != 0 {
                    self.apply_mod_mask(extra, true);
                    self.sync();
                    thread::sleep(Duration::from_millis(12));
                }
                self.emit(EV_KEY, code, 1);
                self.sync();
                thread::sleep(Duration::from_millis(40));
                self.emit(EV_KEY, code, 0);
                self.sync();
                if extra != 0 {
                    thread::sleep(Duration::from_millis(12));
                    self.apply_mod_mask(extra, false);
                    self.sync();
                }
            }
            InputEvent::KeyRepeat { hid_code, mods, count } => {
                let n = (*count as usize).min(1024);
                if n == 0 {
                    return;
                }
                let Some(code) = hid_to_evdev(*hid_code) else {
                    return;
                };
                let extra = *mods & !self.held_mods;
                if extra != 0 {
                    self.apply_mod_mask(extra, true);
                    self.sync();
                    thread::sleep(Duration::from_millis(12));
                }
                for i in 0..n {
                    self.emit(EV_KEY, code, 1);
                    self.sync();
                    self.emit(EV_KEY, code, 0);
                    self.sync();
                    if i + 1 < n {
                        thread::sleep(Duration::from_millis(2));
                    }
                }
                if extra != 0 {
                    thread::sleep(Duration::from_millis(12));
                    self.apply_mod_mask(extra, false);
                    self.sync();
                }
            }
            InputEvent::KeyCombo { mods, hid_codes } => {
                let extra = *mods & !self.held_mods;
                if extra != 0 {
                    self.apply_mod_mask(extra, true);
                    self.sync();
                    thread::sleep(Duration::from_millis(12));
                }
                for &k in hid_codes {
                    if let Some(code) = hid_to_evdev(k) {
                        self.emit(EV_KEY, code, 1);
                    }
                }
                self.sync();
                thread::sleep(Duration::from_millis(40));
                for &k in hid_codes.iter().rev() {
                    if let Some(code) = hid_to_evdev(k) {
                        self.emit(EV_KEY, code, 0);
                    }
                }
                self.sync();
                if extra != 0 {
                    thread::sleep(Duration::from_millis(12));
                    self.apply_mod_mask(extra, false);
                    self.sync();
                }
            }
            InputEvent::TextUtf8(text) => {
                let hold_ms = if text.chars().count() == 1 { 40 } else { 10 };
                for ch in text.chars() {
                    if let Some((hid, shift)) = ascii_to_hid(ch) {
                        let Some(code) = hid_to_evdev(hid) else {
                            continue;
                        };
                        let extra = if shift { MOD_LEFT_SHIFT & !self.held_mods } else { 0 };
                        if extra != 0 {
                            self.apply_mod_mask(extra, true);
                            self.sync();
                        }
                        self.emit(EV_KEY, code, 1);
                        self.sync();
                        thread::sleep(Duration::from_millis(hold_ms));
                        self.emit(EV_KEY, code, 0);
                        self.sync();
                        if extra != 0 {
                            self.apply_mod_mask(extra, false);
                            self.sync();
                        }
                    }
                }
            }
            InputEvent::ConsumerTap { usage } => {
                if let Some(code) = consumer_to_evdev(*usage) {
                    self.emit(EV_KEY, code, 1);
                    self.sync();
                    thread::sleep(Duration::from_millis(25));
                    self.emit(EV_KEY, code, 0);
                    self.sync();
                }
            }
            InputEvent::ReleaseAll => {
                let btns = self.held_buttons;
                self.held_buttons = 0;
                for b in [MOUSE_LEFT, MOUSE_RIGHT, MOUSE_MIDDLE] {
                    if (btns & b) != 0 {
                        if let Some(code) = Self::mouse_btn_code(b) {
                            self.emit(EV_KEY, code, 0);
                        }
                    }
                }
                let mods = self.held_mods;
                self.held_mods = 0;
                if mods != 0 {
                    self.apply_mod_mask(mods, false);
                }
                for code in std::mem::take(&mut self.held_keys) {
                    self.emit(EV_KEY, code, 0);
                }
                self.sync();
            }
            InputEvent::SystemAction { action } => {
                execute_linux_system_action(*action);
            }
        }
    }
}

impl Drop for UinputState {
    fn drop(&mut self) {
        unsafe {
            ioctl(self.file.as_raw_fd(), UI_DEV_DESTROY);
        }
    }
}

// ============================================================================
// 2. X11 XTest Zero-Admin Fallback (via runtime dlopen, no link dependency)
// ============================================================================

type XOpenDisplayFn = unsafe extern "C" fn(*const c_char) -> *mut c_void;
type XCloseDisplayFn = unsafe extern "C" fn(*mut c_void) -> c_int;
type XFlushFn = unsafe extern "C" fn(*mut c_void) -> c_int;
type XTestFakeRelMotionFn = unsafe extern "C" fn(*mut c_void, c_int, c_int, c_ulong) -> c_int;
type XTestFakeButtonFn = unsafe extern "C" fn(*mut c_void, c_uint, c_int, c_ulong) -> c_int;
type XTestFakeKeyFn = unsafe extern "C" fn(*mut c_void, c_uint, c_int, c_ulong) -> c_int;

struct XTestState {
    display: *mut c_void,
    close_display: XCloseDisplayFn,
    flush: XFlushFn,
    fake_motion: XTestFakeRelMotionFn,
    fake_button: XTestFakeButtonFn,
    fake_key: XTestFakeKeyFn,
    held_buttons: u8,
    held_mods: u8,
    held_keys: Vec<u16>,
}

unsafe impl Send for XTestState {}

impl XTestState {
    #[allow(clippy::missing_transmute_annotations)]
    fn open() -> Option<Self> {
        unsafe {
            let x11 = dlopen(b"libX11.so.6\0".as_ptr() as *const c_char, RTLD_LAZY);
            let xtst = dlopen(b"libXtst.so.6\0".as_ptr() as *const c_char, RTLD_LAZY);
            if x11.is_null() || xtst.is_null() {
                return None;
            }
            let open_sym = dlsym(x11, b"XOpenDisplay\0".as_ptr() as *const c_char);
            let close_sym = dlsym(x11, b"XCloseDisplay\0".as_ptr() as *const c_char);
            let flush_sym = dlsym(x11, b"XFlush\0".as_ptr() as *const c_char);
            let motion_sym = dlsym(
                xtst,
                b"XTestFakeRelativeMotionEvent\0".as_ptr() as *const c_char,
            );
            let btn_sym = dlsym(xtst, b"XTestFakeButtonEvent\0".as_ptr() as *const c_char);
            let key_sym = dlsym(xtst, b"XTestFakeKeyEvent\0".as_ptr() as *const c_char);
            if open_sym.is_null()
                || close_sym.is_null()
                || flush_sym.is_null()
                || motion_sym.is_null()
                || btn_sym.is_null()
                || key_sym.is_null()
            {
                return None;
            }
            let open_display: XOpenDisplayFn = std::mem::transmute(open_sym);
            let display = open_display(std::ptr::null());
            if display.is_null() {
                return None;
            }
            Some(Self {
                display,
                close_display: std::mem::transmute(close_sym),
                flush: std::mem::transmute(flush_sym),
                fake_motion: std::mem::transmute(motion_sym),
                fake_button: std::mem::transmute(btn_sym),
                fake_key: std::mem::transmute(key_sym),
                held_buttons: 0,
                held_mods: 0,
                held_keys: Vec::new(),
            })
        }
    }

    /// X11 evdev XKB keycodes are Linux evdev keycode + 8.
    fn evdev_to_x11(evdev: u16) -> c_uint {
        (evdev as c_uint) + 8
    }

    fn x_btn(bit: u8) -> Option<c_uint> {
        match bit {
            MOUSE_LEFT => Some(1),
            MOUSE_MIDDLE => Some(2),
            MOUSE_RIGHT => Some(3),
            _ => None,
        }
    }

    fn mod_evdev(bit: u8) -> Option<u16> {
        match bit {
            MOD_LEFT_CTRL => Some(KEY_LEFTCTRL),
            MOD_LEFT_SHIFT => Some(KEY_LEFTSHIFT),
            MOD_LEFT_ALT => Some(KEY_LEFTALT),
            MOD_LEFT_GUI => Some(KEY_LEFTMETA),
            MOD_RIGHT_CTRL => Some(KEY_RIGHTCTRL),
            MOD_RIGHT_SHIFT => Some(KEY_RIGHTSHIFT),
            MOD_RIGHT_ALT => Some(KEY_RIGHTALT),
            MOD_RIGHT_GUI => Some(KEY_RIGHTMETA),
            _ => None,
        }
    }

    fn set_mod(&mut self, bit: u8, down: bool) {
        if let Some(ev) = Self::mod_evdev(bit) {
            if down {
                self.held_mods |= bit;
            } else {
                self.held_mods &= !bit;
            }
            unsafe {
                (self.fake_key)(self.display, Self::evdev_to_x11(ev), if down { 1 } else { 0 }, 0);
            }
        }
    }

    fn apply_mods(&mut self, mask: u8, down: bool) {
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
            if (mask & bit) != 0 {
                self.set_mod(bit, down);
            }
        }
    }

    fn inject(&mut self, ev: &InputEvent) {
        unsafe {
            match ev {
                InputEvent::MouseMove {
                    dx,
                    dy,
                    wheel,
                    pan,
                } => {
                    if *dx != 0 || *dy != 0 {
                        (self.fake_motion)(self.display, *dx as c_int, *dy as c_int, 0);
                    }
                    if *wheel != 0 {
                        let btn: c_uint = if *wheel > 0 { 4 } else { 5 };
                        for _ in 0..wheel.unsigned_abs() {
                            (self.fake_button)(self.display, btn, 1, 0);
                            (self.fake_button)(self.display, btn, 0, 0);
                        }
                    }
                    if *pan != 0 {
                        let btn: c_uint = if *pan > 0 { 7 } else { 6 };
                        for _ in 0..pan.unsigned_abs() {
                            (self.fake_button)(self.display, btn, 1, 0);
                            (self.fake_button)(self.display, btn, 0, 0);
                        }
                    }
                    (self.flush)(self.display);
                }
                InputEvent::MouseButton { button_bit, down } => {
                    if let Some(b) = Self::x_btn(*button_bit) {
                        if *down {
                            self.held_buttons |= *button_bit;
                        } else {
                            self.held_buttons &= !*button_bit;
                        }
                        (self.fake_button)(self.display, b, if *down { 1 } else { 0 }, 0);
                        (self.flush)(self.display);
                    }
                }
                InputEvent::MouseClick { button_bit } => {
                    if let Some(b) = Self::x_btn(*button_bit) {
                        (self.fake_button)(self.display, b, 1, 0);
                        (self.flush)(self.display);
                        thread::sleep(Duration::from_millis(25));
                        (self.fake_button)(self.display, b, 0, 0);
                        (self.flush)(self.display);
                    }
                }
                InputEvent::KeyModifier { mod_bit, down } => {
                    self.set_mod(*mod_bit, *down);
                    (self.flush)(self.display);
                }
                InputEvent::KeyState { hid_code, down } => {
                    if let Some(evdev) = hid_to_evdev(*hid_code) {
                        if *down {
                            if !self.held_keys.contains(&evdev) && self.held_keys.len() < 16 {
                                self.held_keys.push(evdev);
                            }
                        } else {
                            self.held_keys.retain(|&k| k != evdev);
                        }
                        (self.fake_key)(
                            self.display,
                            Self::evdev_to_x11(evdev),
                            if *down { 1 } else { 0 },
                            0,
                        );
                        (self.flush)(self.display);
                    }
                }
                InputEvent::KeyTap { hid_code, mods } => {
                    let Some(evdev) = hid_to_evdev(*hid_code) else {
                        return;
                    };
                    let extra = *mods & !self.held_mods;
                    if extra != 0 {
                        self.apply_mods(extra, true);
                        (self.flush)(self.display);
                        thread::sleep(Duration::from_millis(12));
                    }
                    let kc = Self::evdev_to_x11(evdev);
                    (self.fake_key)(self.display, kc, 1, 0);
                    (self.flush)(self.display);
                    thread::sleep(Duration::from_millis(40));
                    (self.fake_key)(self.display, kc, 0, 0);
                    (self.flush)(self.display);
                    if extra != 0 {
                        thread::sleep(Duration::from_millis(12));
                        self.apply_mods(extra, false);
                        (self.flush)(self.display);
                    }
                }
                InputEvent::KeyRepeat { hid_code, mods, count } => {
                    let n = (*count as usize).min(1024);
                    if n == 0 {
                        return;
                    }
                    let Some(evdev) = hid_to_evdev(*hid_code) else {
                        return;
                    };
                    let extra = *mods & !self.held_mods;
                    if extra != 0 {
                        self.apply_mods(extra, true);
                        (self.flush)(self.display);
                        thread::sleep(Duration::from_millis(12));
                    }
                    let kc = Self::evdev_to_x11(evdev);
                    for i in 0..n {
                        (self.fake_key)(self.display, kc, 1, 0);
                        (self.fake_key)(self.display, kc, 0, 0);
                        (self.flush)(self.display);
                        if i + 1 < n {
                            thread::sleep(Duration::from_millis(2));
                        }
                    }
                    if extra != 0 {
                        thread::sleep(Duration::from_millis(12));
                        self.apply_mods(extra, false);
                        (self.flush)(self.display);
                    }
                }
                InputEvent::KeyCombo { mods, hid_codes } => {
                    let extra = *mods & !self.held_mods;
                    if extra != 0 {
                        self.apply_mods(extra, true);
                        (self.flush)(self.display);
                        thread::sleep(Duration::from_millis(12));
                    }
                    for &k in hid_codes {
                        if let Some(evdev) = hid_to_evdev(k) {
                            (self.fake_key)(self.display, Self::evdev_to_x11(evdev), 1, 0);
                        }
                    }
                    (self.flush)(self.display);
                    thread::sleep(Duration::from_millis(40));
                    for &k in hid_codes.iter().rev() {
                        if let Some(evdev) = hid_to_evdev(k) {
                            (self.fake_key)(self.display, Self::evdev_to_x11(evdev), 0, 0);
                        }
                    }
                    (self.flush)(self.display);
                    if extra != 0 {
                        thread::sleep(Duration::from_millis(12));
                        self.apply_mods(extra, false);
                        (self.flush)(self.display);
                    }
                }
                InputEvent::TextUtf8(text) => {
                    let hold_ms = if text.chars().count() == 1 { 40 } else { 10 };
                    for ch in text.chars() {
                        if let Some((hid, shift)) = ascii_to_hid(ch) {
                            let Some(evdev) = hid_to_evdev(hid) else {
                                continue;
                            };
                            let extra = if shift { MOD_LEFT_SHIFT & !self.held_mods } else { 0 };
                            if extra != 0 {
                                self.apply_mods(extra, true);
                                (self.flush)(self.display);
                            }
                            let kc = Self::evdev_to_x11(evdev);
                            (self.fake_key)(self.display, kc, 1, 0);
                            (self.flush)(self.display);
                            thread::sleep(Duration::from_millis(hold_ms));
                            (self.fake_key)(self.display, kc, 0, 0);
                            (self.flush)(self.display);
                            if extra != 0 {
                                self.apply_mods(extra, false);
                                (self.flush)(self.display);
                            }
                        }
                    }
                }
                InputEvent::ConsumerTap { usage } => {
                    if let Some(evdev) = consumer_to_evdev(*usage) {
                        let kc = Self::evdev_to_x11(evdev);
                        (self.fake_key)(self.display, kc, 1, 0);
                        (self.flush)(self.display);
                        thread::sleep(Duration::from_millis(25));
                        (self.fake_key)(self.display, kc, 0, 0);
                        (self.flush)(self.display);
                    }
                }
                InputEvent::ReleaseAll => {
                    let btns = self.held_buttons;
                    self.held_buttons = 0;
                    for b in [MOUSE_LEFT, MOUSE_RIGHT, MOUSE_MIDDLE] {
                        if (btns & b) != 0 {
                            if let Some(xb) = Self::x_btn(b) {
                                (self.fake_button)(self.display, xb, 0, 0);
                            }
                        }
                    }
                    let mods = self.held_mods;
                    self.held_mods = 0;
                    if mods != 0 {
                        self.apply_mods(mods, false);
                    }
                    for evdev in std::mem::take(&mut self.held_keys) {
                        (self.fake_key)(self.display, Self::evdev_to_x11(evdev), 0, 0);
                    }
                    (self.flush)(self.display);
                }
                InputEvent::SystemAction { action } => {
                    execute_linux_system_action(*action);
                }
            }
        }
    }
}

pub(super) fn spawn_and_reap(mut cmd: Command) -> bool {
    use std::process::Stdio;
    cmd.stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    if let Ok(mut child) = cmd.spawn() {
        let _ = thread::Builder::new().name("tvp-reap".into()).spawn(move || {
            let _ = child.wait();
        });
        true
    } else {
        false
    }
}

fn execute_linux_system_action(action: u8) {
    match action {
        SYS_LOCK => {
            let mut cmd = Command::new("loginctl");
            cmd.arg("lock-session");
            spawn_and_reap(cmd);
        }
        SYS_SLEEP => {
            let mut cmd = Command::new("systemctl");
            cmd.arg("suspend");
            spawn_and_reap(cmd);
        }
        SYS_SHUTDOWN => {
            let mut cmd = Command::new("systemctl");
            cmd.arg("poweroff");
            spawn_and_reap(cmd);
        }
        SYS_REBOOT => {
            let mut cmd = Command::new("systemctl");
            cmd.arg("reboot");
            spawn_and_reap(cmd);
        }
        SYS_MONITOR_OFF => {
            let mut cmd = Command::new("xset");
            cmd.args(["dpms", "force", "off"]);
            spawn_and_reap(cmd);
        }
        SYS_DISPLAY_INTERNAL | SYS_DISPLAY_CLONE | SYS_DISPLAY_EXTEND | SYS_DISPLAY_EXTERNAL => {
            // Best-effort X11 xrandr multi-display preset switcher
            let _ = thread::spawn(move || {
                let Ok(out) = Command::new("xrandr").arg("--query").output() else { return };
                let connected: Vec<String> = String::from_utf8_lossy(&out.stdout)
                    .lines()
                    .filter(|l| l.contains(" connected"))
                    .filter_map(|l| l.split_whitespace().next().map(|s| s.to_string()))
                    .collect();
                if connected.len() < 2 {
                    return;
                }
                let (a, b) = (&connected[0], &connected[1]);
                let _ = match action {
                    SYS_DISPLAY_INTERNAL => Command::new("xrandr")
                        .args(["--output", a, "--auto", "--output", b, "--off"])
                        .status(),
                    SYS_DISPLAY_EXTERNAL => Command::new("xrandr")
                        .args(["--output", b, "--auto", "--output", a, "--off"])
                        .status(),
                    SYS_DISPLAY_CLONE => Command::new("xrandr")
                        .args(["--output", a, "--auto", "--output", b, "--auto", "--same-as", a])
                        .status(),
                    SYS_DISPLAY_EXTEND => Command::new("xrandr")
                        .args(["--output", a, "--auto", "--output", b, "--auto", "--right-of", a])
                        .status(),
                    _ => return,
                };
            });
        }
        _ => {}
    }
}

impl Drop for XTestState {
    fn drop(&mut self) {
        unsafe {
            (self.close_display)(self.display);
        }
    }
}

enum LinuxInjector {
    Uinput(UinputState),
    XTest(XTestState),
}

pub struct LinuxInputBackend {
    inner: Mutex<LinuxInjector>,
    gamepad: LinuxGamepad,
    pub backend_label: &'static str,
}

impl LinuxInputBackend {
    pub fn open() -> Result<Self, String> {
        if let Ok(ui) = UinputState::open() {
            return Ok(Self {
                inner: Mutex::new(LinuxInjector::Uinput(ui)),
                gamepad: LinuxGamepad::new(),
                backend_label: "/dev/uinput (Wayland + X11 + Login Screen)",
            });
        }
        if let Some(xt) = XTestState::open() {
            return Ok(Self {
                inner: Mutex::new(LinuxInjector::XTest(xt)),
                gamepad: LinuxGamepad::new(),
                backend_label: "X11 XTest (no admin needed)",
            });
        }
        Err(
            "Unable to open /dev/uinput or X11 display.\n\
             Run `sudo tvpower-server --install-service` (or add yourself to the `input` group) \
             for Wayland & Login Screen support."
                .to_string(),
        )
    }
}

impl InputBackend for LinuxInputBackend {
    fn inject(&self, ev: &InputEvent) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        match &mut *guard {
            LinuxInjector::Uinput(u) => u.inject(ev),
            LinuxInjector::XTest(x) => x.inject(ev),
        }
    }

    fn lock_led_mask(&self) -> Option<u8> {
        read_linux_lock_leds()
    }

    fn capabilities(&self) -> u8 {
        let mut caps = 0u8;
        if audio_media::has_audio_control() {
            caps |= CAP_AUDIO_CONTROL;
        }
        if audio_media::has_playerctl() {
            caps |= CAP_NOW_PLAYING;
        }
        if LinuxGamepad::is_uinput_available() {
            caps |= CAP_GAMEPAD_XINPUT;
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

    fn query_now_playing_json(&self) -> Option<String> {
        audio_media::query_now_playing_json()
    }

    fn set_gamepad_enabled(&self, enabled: bool) -> u8 {
        self.gamepad.set_enabled(enabled)
    }

    fn submit_gamepad_report(&self, report: &GamepadReport) {
        self.gamepad.submit_report(report);
    }

    fn default_share_dir(&self) -> Option<std::path::PathBuf> {
        // Never fall back to /tmp/TVPower or /root/Downloads when running as root (systemd service)
        if is_running_as_root() {
            return None;
        }
        Some(crate::sharing::fallback_default_share_dir())
    }

    fn read_clipboard(&self) -> Result<Option<String>, (u8, String)> {
        if is_running_as_root() {
            return Err((
                crate::protocol::SHARING_ERR_DISABLED,
                "Clipboard sharing is disabled when running as root".to_string(),
            ));
        }
        read_linux_clipboard()
    }

    fn write_clipboard(&self, text: &str) -> Result<(), (u8, String)> {
        if is_running_as_root() {
            return Err((
                crate::protocol::SHARING_ERR_DISABLED,
                "Clipboard sharing is disabled when running as root".to_string(),
            ));
        }
        write_linux_clipboard(text)
    }

    fn open_url(&self, url: &str) -> Result<(), (u8, String)> {
        use crate::protocol::{SHARING_ERR_DISABLED, SHARING_ERR_IO};
        if is_running_as_root() {
            return Err((
                SHARING_ERR_DISABLED,
                "Opening URLs is disabled when running as root".to_string(),
            ));
        }
        let mut cmd = Command::new("xdg-open");
        // `validate_http_url` already enforces an `http://` or `https://` prefix, so `--` is
        // unnecessary and breaks older/minimal `xdg-open` wrappers that treat `--` as a filename.
        cmd.arg(url);
        if spawn_and_reap(cmd) {
            Ok(())
        } else {
            Err((SHARING_ERR_IO, "xdg-open is not available on this Linux PC".to_string()))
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

fn is_wayland_session() -> bool {
    std::env::var("WAYLAND_DISPLAY")
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false)
}

fn read_linux_clipboard() -> Result<Option<String>, (u8, String)> {
    use crate::protocol::{MAX_CLIPBOARD_BYTES, SHARING_ERR_IO};
    use crate::sharing::run_command_bounded_stdout;
    let candidates: &[(&str, &[&str])] = if is_wayland_session() {
        &[
            ("wl-paste", &["--no-newline", "--type", "text/plain;charset=utf-8"]),
            ("wl-paste", &["--no-newline", "--type", "text/plain"]),
            ("xclip", &["-o", "-selection", "clipboard", "-t", "UTF8_STRING"]),
            ("xsel", &["-ob"]),
        ]
    } else {
        &[
            ("xclip", &["-o", "-selection", "clipboard", "-t", "UTF8_STRING"]),
            ("xsel", &["-ob"]),
            ("wl-paste", &["--no-newline", "--type", "text/plain;charset=utf-8"]),
            ("wl-paste", &["--no-newline", "--type", "text/plain"]),
        ]
    };
    let mut any_tool = false;
    for &(bin, args) in candidates {
        let mut cmd = Command::new(bin);
        cmd.args(args);
        match run_command_bounded_stdout(cmd, MAX_CLIPBOARD_BYTES + 1, Duration::from_secs(2)) {
            Ok((_, _, true)) => {
                // Exceeded MAX_CLIPBOARD_BYTES — signal CLIPBOARD_STATUS_TOO_LARGE cleanly
                return Ok(Some(" ".repeat(MAX_CLIPBOARD_BYTES + 1)));
            }
            Ok((true, bytes, false)) => {
                any_tool = true;
                let s = String::from_utf8_lossy(&bytes).to_string();
                return Ok(if s.is_empty() { None } else { Some(s) });
            }
            Ok((false, _, false)) => {
                any_tool = true;
            }
            Err(_) => continue,
        }
    }
    if any_tool {
        Ok(None)
    } else {
        Err((
            SHARING_ERR_IO,
            "Install wl-clipboard (Wayland) or xclip/xsel (X11) for clipboard sync".to_string(),
        ))
    }
}

fn write_linux_clipboard(text: &str) -> Result<(), (u8, String)> {
    use crate::protocol::SHARING_ERR_IO;
    use crate::sharing::run_command_write_clipboard;
    let candidates: &[(&str, &[&str])] = if is_wayland_session() {
        &[
            ("wl-copy", &["--type", "text/plain;charset=utf-8"]),
            ("xclip", &["-i", "-selection", "clipboard"]),
            ("xsel", &["-ib"]),
        ]
    } else {
        &[
            ("xclip", &["-i", "-selection", "clipboard"]),
            ("xsel", &["-ib"]),
            ("wl-copy", &["--type", "text/plain;charset=utf-8"]),
        ]
    };
    for &(bin, args) in candidates {
        let mut cmd = Command::new(bin);
        cmd.args(args);
        if matches!(
            run_command_write_clipboard(cmd, text.as_bytes(), Duration::from_millis(80)),
            Ok(true)
        ) {
            return Ok(());
        }
    }
    Err((
        SHARING_ERR_IO,
        "Install wl-clipboard (Wayland) or xclip/xsel (X11) for clipboard sync".to_string(),
    ))
}

/// Reads live NumLock / CapsLock / ScrollLock state from kernel `/sys/class/leds/*::*lock/brightness`
/// (works with zero admin privileges on both Wayland and X11, reflecting physical keyboard toggles).
/// Caches the discovered sysfs LED paths after the first scan so 500 ms polls avoid `read_dir`.
fn read_linux_lock_leds() -> Option<u8> {
    static LED_PATHS: std::sync::OnceLock<Vec<(PathBuf, u8)>> = std::sync::OnceLock::new();
    let paths = LED_PATHS.get_or_init(|| {
        let mut found = Vec::new();
        if let Ok(entries) = fs::read_dir("/sys/class/leds") {
            for entry in entries.flatten() {
                let name = entry.file_name();
                let Some(name_str) = name.to_str() else { continue };
                let bit = if name_str.ends_with("::numlock") {
                    LED_NUM_LOCK
                } else if name_str.ends_with("::capslock") {
                    LED_CAPS_LOCK
                } else if name_str.ends_with("::scrolllock") {
                    LED_SCROLL_LOCK
                } else {
                    continue;
                };
                found.push((entry.path().join("brightness"), bit));
            }
        }
        found
    });
    if paths.is_empty() {
        return None;
    }
    let mut mask = 0u8;
    for (path, bit) in paths {
        if let Ok(val) = fs::read_to_string(path) {
            if val.trim().parse::<u32>().unwrap_or(0) > 0 {
                mask |= *bit;
            }
        }
    }
    Some(mask)
}

