//! Linux backend (zero third-party Rust crates):
//! - Input injection:
//!   1. `/dev/uinput` kernel virtual Mouse + Keyboard (works on Wayland, X11, GDM/SDDM/LightDM
//!      login screens, polkit prompts, and TTYs).
//!   2. Zero-admin fallback via runtime `dlopen("libX11.so.6")` + `dlopen("libXtst.so.6")` on X11
//!      desktops when `/dev/uinput` isn't accessible without root.
//! - Tray icon:
//!   - Runtime `dlopen` of GTK3 + Ayatana/AppIndicator3 when a desktop session is active,
//!     plus `notify-send` balloon for 6-digit pairing PINs, falling back cleanly to headless mode
//!     under systemd / login screens.
//! - Optional 1-command systemd + udev installer (`--install-service` / `--uninstall-service`).

#![cfg(target_os = "linux")]

use crate::auth::AuthStore;
use crate::hid_map::{
    ascii_to_hid, consumer_to_evdev, hid_to_evdev, MOD_LEFT_ALT, MOD_LEFT_CTRL, MOD_LEFT_GUI,
    MOD_LEFT_SHIFT, MOD_RIGHT_ALT, MOD_RIGHT_CTRL, MOD_RIGHT_GUI, MOD_RIGHT_SHIFT, MOUSE_LEFT,
    MOUSE_MIDDLE, MOUSE_RIGHT,
};
use crate::protocol::{
    InputEvent, LED_CAPS_LOCK, LED_NUM_LOCK, LED_SCROLL_LOCK, SYS_DISPLAY_CLONE,
    SYS_DISPLAY_EXTEND, SYS_DISPLAY_EXTERNAL, SYS_DISPLAY_INTERNAL, SYS_LOCK, SYS_MONITOR_OFF,
    SYS_REBOOT, SYS_SHUTDOWN, SYS_SLEEP,
};
use crate::server::{local_lan_ip, start_server, InputBackend, ServerNotice};
use crate::updater;
use std::ffi::{c_char, c_int, c_long, c_uint, c_ulong, c_void, CString};
use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::os::unix::io::AsRawFd;
use std::path::PathBuf;
use std::process::Command;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

// ---- Linux libc / ioctl FFI ----

extern "C" {
    fn ioctl(fd: c_int, request: c_ulong, ...) -> c_int;
    fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    fn gethostname(name: *mut c_char, len: usize) -> c_int;
    fn geteuid() -> c_uint;
}

const RTLD_LAZY: c_int = 1;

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
        })
    }

    fn emit(&mut self, ev_type: u16, code: u16, value: i32) {
        let ev = LinuxInputEvent {
            time: TimeVal {
                tv_sec: 0,
                tv_usec: 0,
            },
            ev_type,
            code,
            value,
        };
        let bytes = unsafe {
            std::slice::from_raw_parts(
                (&ev as *const LinuxInputEvent) as *const u8,
                std::mem::size_of::<LinuxInputEvent>(),
            )
        };
        let _ = self.file.write_all(bytes);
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
                let mut any = false;
                if *dx != 0 {
                    self.emit(EV_REL, REL_X, *dx as i32);
                    any = true;
                }
                if *dy != 0 {
                    self.emit(EV_REL, REL_Y, *dy as i32);
                    any = true;
                }
                if *wheel != 0 {
                    self.emit(EV_REL, REL_WHEEL, *wheel as i32);
                    any = true;
                }
                if *pan != 0 {
                    self.emit(EV_REL, REL_HWHEEL, *pan as i32);
                    any = true;
                }
                if any {
                    self.sync();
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
}

unsafe impl Send for XTestState {}

impl XTestState {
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
                    (self.flush)(self.display);
                }
                InputEvent::SystemAction { action } => {
                    execute_linux_system_action(*action);
                }
            }
        }
    }
}

fn spawn_and_reap(mut cmd: Command) {
    if let Ok(mut child) = cmd.spawn() {
        let _ = thread::Builder::new().name("tvp-reap".into()).spawn(move || {
            let _ = child.wait();
        });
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
    pub backend_label: &'static str,
}

impl LinuxInputBackend {
    pub fn open() -> Result<Self, String> {
        if let Ok(ui) = UinputState::open() {
            return Ok(Self {
                inner: Mutex::new(LinuxInjector::Uinput(ui)),
                backend_label: "/dev/uinput (Wayland + X11 + Login Screen)",
            });
        }
        if let Some(xt) = XTestState::open() {
            return Ok(Self {
                inner: Mutex::new(LinuxInjector::XTest(xt)),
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
}

/// Reads live NumLock / CapsLock / ScrollLock state from kernel `/sys/class/leds/*::*lock/brightness`
/// (works with zero admin privileges on both Wayland and X11, reflecting physical keyboard toggles).
fn read_linux_lock_leds() -> Option<u8> {
    let entries = fs::read_dir("/sys/class/leds").ok()?;
    let mut found_any = false;
    let mut mask = 0u8;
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
        found_any = true;
        if let Ok(val) = fs::read_to_string(entry.path().join("brightness")) {
            if val.trim().parse::<u32>().unwrap_or(0) > 0 {
                mask |= bit;
            }
        }
    }
    if found_any { Some(mask) } else { None }
}

// ============================================================================
// 3. Optional GTK3 + AppIndicator3 System Tray (runtime dlopen)
// ============================================================================

fn send_desktop_notification(title: &str, body: &str) {
    let mut cmd = Command::new("notify-send");
    cmd.args(["-a", "TV Power PC Server", title, body]);
    spawn_and_reap(cmd);
}

unsafe fn try_run_appindicator_tray(ip: &str, backend_label: &str) -> bool {
    if std::env::var("DISPLAY").is_err() && std::env::var("WAYLAND_DISPLAY").is_err() {
        return false;
    }
    let gtk = dlopen(b"libgtk-3.so.0\0".as_ptr() as *const c_char, RTLD_LAZY);
    if gtk.is_null() {
        return false;
    }
    let ind_lib = {
        let a = dlopen(
            b"libayatana-appindicator3.so.1\0".as_ptr() as *const c_char,
            RTLD_LAZY,
        );
        if !a.is_null() {
            a
        } else {
            dlopen(
                b"libappindicator3.so.1\0".as_ptr() as *const c_char,
                RTLD_LAZY,
            )
        }
    };
    if ind_lib.is_null() {
        return false;
    }

    type GtkInitCheckFn = unsafe extern "C" fn(*mut c_int, *mut *mut *mut c_char) -> c_int;
    type GtkMainFn = unsafe extern "C" fn();
    type GtkMainQuitFn = unsafe extern "C" fn();
    type GtkMenuNewFn = unsafe extern "C" fn() -> *mut c_void;
    type GtkMenuItemNewLabelFn = unsafe extern "C" fn(*const c_char) -> *mut c_void;
    type GtkMenuShellAppendFn = unsafe extern "C" fn(*mut c_void, *mut c_void);
    type GtkWidgetShowAllFn = unsafe extern "C" fn(*mut c_void);
    type GtkWidgetSetSensitiveFn = unsafe extern "C" fn(*mut c_void, c_int);
    type GSignalConnectDataFn = unsafe extern "C" fn(
        *mut c_void,
        *const c_char,
        *const c_void,
        *mut c_void,
        *const c_void,
        c_int,
    ) -> c_ulong;
    type AppIndNewFn = unsafe extern "C" fn(*const c_char, *const c_char, c_int) -> *mut c_void;
    type AppIndSetStatusFn = unsafe extern "C" fn(*mut c_void, c_int);
    type AppIndSetMenuFn = unsafe extern "C" fn(*mut c_void, *mut c_void);

    let sym = |lib: *mut c_void, name: &[u8]| dlsym(lib, name.as_ptr() as *const c_char);
    let (
        s_init,
        s_main,
        s_quit,
        s_menu,
        s_item,
        s_append,
        s_show,
        s_sens,
        s_sig,
        s_ind_new,
        s_ind_status,
        s_ind_menu,
    ) = (
        sym(gtk, b"gtk_init_check\0"),
        sym(gtk, b"gtk_main\0"),
        sym(gtk, b"gtk_main_quit\0"),
        sym(gtk, b"gtk_menu_new\0"),
        sym(gtk, b"gtk_menu_item_new_with_label\0"),
        sym(gtk, b"gtk_menu_shell_append\0"),
        sym(gtk, b"gtk_widget_show_all\0"),
        sym(gtk, b"gtk_widget_set_sensitive\0"),
        sym(gtk, b"g_signal_connect_data\0"),
        sym(ind_lib, b"app_indicator_new\0"),
        sym(ind_lib, b"app_indicator_set_status\0"),
        sym(ind_lib, b"app_indicator_set_menu\0"),
    );

    if [
        s_init,
        s_main,
        s_quit,
        s_menu,
        s_item,
        s_append,
        s_show,
        s_sens,
        s_sig,
        s_ind_new,
        s_ind_status,
        s_ind_menu,
    ]
    .iter()
    .any(|p| p.is_null())
    {
        return false;
    }

    let gtk_init_check: GtkInitCheckFn = std::mem::transmute(s_init);
    let gtk_main: GtkMainFn = std::mem::transmute(s_main);
    let gtk_menu_new: GtkMenuNewFn = std::mem::transmute(s_menu);
    let gtk_item: GtkMenuItemNewLabelFn = std::mem::transmute(s_item);
    let gtk_append: GtkMenuShellAppendFn = std::mem::transmute(s_append);
    let gtk_show_all: GtkWidgetShowAllFn = std::mem::transmute(s_show);
    let gtk_sens: GtkWidgetSetSensitiveFn = std::mem::transmute(s_sens);
    let g_sig: GSignalConnectDataFn = std::mem::transmute(s_sig);
    let ind_new: AppIndNewFn = std::mem::transmute(s_ind_new);
    let ind_status: AppIndSetStatusFn = std::mem::transmute(s_ind_status);
    let ind_menu: AppIndSetMenuFn = std::mem::transmute(s_ind_menu);

    let mut argc: c_int = 0;
    let mut argv: *mut *mut c_char = std::ptr::null_mut();
    if gtk_init_check(&mut argc, &mut argv) == 0 {
        return false;
    }

    let id = CString::new("tvpower-pc-server").unwrap();
    let icon_name = if std::path::Path::new("/usr/share/icons/hicolor/scalable/apps/tvpower-server.svg").exists() {
        "tvpower-server"
    } else {
        "input-mouse"
    };
    let icon = CString::new(icon_name).unwrap();
    // Category 0 = APPLICATION_STATUS, Status 1 = ACTIVE
    let ind = ind_new(id.as_ptr(), icon.as_ptr(), 0);
    if ind.is_null() {
        return false;
    }
    ind_status(ind, 1);

    let menu = gtk_menu_new();
    let lbl_title = CString::new(format!(
        "TV Power PC Server v{} ({})",
        updater::CURRENT_VERSION, ip
    ))
    .unwrap();
    let lbl_backend = CString::new(format!("Backend: {}", backend_label)).unwrap();
    let lbl_update = CString::new("Check for Updates").unwrap();
    let lbl_quit = CString::new("Quit TV Power Server").unwrap();

    let item_title = gtk_item(lbl_title.as_ptr());
    gtk_sens(item_title, 0);
    gtk_append(menu, item_title);

    let item_backend = gtk_item(lbl_backend.as_ptr());
    gtk_sens(item_backend, 0);
    gtk_append(menu, item_backend);

    extern "C" fn on_tray_check_update(_widget: *mut c_void, _data: *mut c_void) {
        let _ = thread::spawn(|| {
            if let Err(e) = check_for_updates(false) {
                send_desktop_notification("TV Power Update Check Failed", &e);
            }
        });
    }
    let item_update = gtk_item(lbl_update.as_ptr());
    g_sig(
        item_update,
        b"activate\0".as_ptr() as *const c_char,
        on_tray_check_update as *const c_void,
        std::ptr::null_mut(),
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_update);

    let item_quit = gtk_item(lbl_quit.as_ptr());
    g_sig(
        item_quit,
        b"activate\0".as_ptr() as *const c_char,
        s_quit,
        std::ptr::null_mut(),
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_quit);

    gtk_show_all(menu);
    ind_menu(ind, menu);

    let _: GtkMainQuitFn = std::mem::transmute(s_quit);
    gtk_main();
    true
}

// ============================================================================
// 4. Main Linux Entry + Systemd Service Installer
// ============================================================================

pub fn run_app(headless: bool) {
    let backend = match LinuxInputBackend::open() {
        Ok(b) => Arc::new(b),
        Err(e) => {
            eprintln!("TV Power PC Server error: {}", e);
            std::process::exit(1);
        }
    };

    let is_root = fs::read_to_string("/proc/self/status")
        .ok()
        .map(|s| s.lines().any(|l| l.starts_with("Uid:\t0\t")))
        .unwrap_or(false);
    let auth = Arc::new(AuthStore::new(token_store_path(headless && is_root)));
    let ip = local_lan_ip();
    let backend_label = backend.backend_label;

    let notice_cb = Arc::new(move |n: ServerNotice| match n {
        ServerNotice::PairingPin { pin, client_name } => {
            println!(
                "[TVPower] Pairing request from '{}' — Enter PIN on phone: {}",
                client_name, pin
            );
            if !headless {
                send_desktop_notification(
                    "TV Power Pairing PIN",
                    &format!("{} wants to connect.\nPIN: {}", client_name, pin),
                );
            }
        }
        ServerNotice::ClientConnected { client_name } => {
            println!("[TVPower] Connected: {}", client_name);
        }
        ServerNotice::ClientDisconnected => {
            println!("[TVPower] Client disconnected");
        }
    });

    let log = Arc::new(crate::server::LogBuffer::new());
    let handle = match start_server(auth, backend, hostname(), "linux", log, notice_cb) {
        Ok(h) => h,
        Err(e) => {
            eprintln!("TV Power PC Server failed to bind ports: {}", e);
            std::process::exit(1);
        }
    };

    println!(
        "TV Power PC Server listening on {} (TCP 47891 / UDP 47892) via {}",
        ip, backend_label
    );

    if !headless {
        let ran_tray = unsafe { try_run_appindicator_tray(&ip, backend_label) };
        if ran_tray {
            handle.stop();
            return;
        }
    }

    // Headless / no tray fallback: sleep until terminated by signal
    loop {
        thread::sleep(Duration::from_secs(60));
    }
}

pub fn install_systemd_service() -> Result<(), String> {
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let target = PathBuf::from("/usr/local/bin/tvpower-server");
    if exe != target {
        fs::copy(&exe, &target)
            .map_err(|e| format!("Failed copying binary to {} (run with sudo): {}", target.display(), e))?;
    }

    // udev rule so local desktop users in `input` group can also use /dev/uinput
    let udev = "KERNEL==\"uinput\", MODE=\"0660\", GROUP=\"input\", OPTIONS+=\"static_node=uinput\"\n";
    let _ = fs::write("/etc/udev/rules.d/99-tvpower-uinput.rules", udev);
    let _ = Command::new("udevadm").args(["control", "--reload-rules"]).status();
    let _ = Command::new("udevadm").args(["trigger", "/dev/uinput"]).status();

    let unit = "\
[Unit]
Description=TV Power Wi-Fi PC Mouse & Keyboard Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=/usr/local/bin/tvpower-server --headless
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
";
    fs::write("/etc/systemd/system/tvpower-server.service", unit)
        .map_err(|e| format!("Failed writing systemd unit (run with sudo): {}", e))?;

    let st = Command::new("systemctl")
        .args(["daemon-reload"])
        .status()
        .map_err(|e| e.to_string())?;
    if !st.success() {
        return Err("systemctl daemon-reload failed".into());
    }
    let st = Command::new("systemctl")
        .args(["enable", "--now", "tvpower-server.service"])
        .status()
        .map_err(|e| e.to_string())?;
    if !st.success() {
        return Err("systemctl enable --now failed".into());
    }
    println!("Installed & started tvpower-server.service (Wayland, X11, and Login Screen ready).");
    Ok(())
}

pub fn uninstall_systemd_service() -> Result<(), String> {
    let _ = Command::new("systemctl")
        .args(["disable", "--now", "tvpower-server.service"])
        .status();
    let _ = fs::remove_file("/etc/systemd/system/tvpower-server.service");
    let _ = fs::remove_file("/etc/udev/rules.d/99-tvpower-uinput.rules");
    let _ = Command::new("systemctl").args(["daemon-reload"]).status();
    println!("Removed tvpower-server.service.");
    Ok(())
}

/// Checks GitHub Releases for a newer Linux package; when `apply` is true, updates the
/// running AppImage in-place or installs the matching `.deb`, Arch `.pkg.tar.zst`, or `.rpm`.
pub fn check_for_updates(apply: bool) -> Result<(), String> {
    let info = updater::fetch_latest_release()?;
    if !updater::is_newer(&info.version, updater::CURRENT_VERSION) {
        let msg = format!(
            "TV Power PC Server v{} is up to date.",
            updater::CURRENT_VERSION
        );
        println!("{}", msg);
        send_desktop_notification("TV Power PC Server", &msg);
        return Ok(());
    }

    let avail_msg = format!(
        "TV Power PC Server v{} is available (installed: v{}). Run `tvpower-server --update` to install.",
        info.version, updater::CURRENT_VERSION
    );
    println!("{}", avail_msg);
    if !apply {
        send_desktop_notification("TV Power Update Available", &avail_msg);
        return Ok(());
    }

    // 1. Portable AppImage (zero-admin in-place replacement)
    if let Ok(appimage_path) = std::env::var("APPIMAGE") {
        if let Some((_, url)) = info.find_asset(|n| n.ends_with(".AppImage")) {
            use std::os::unix::fs::PermissionsExt;
            let tmp = PathBuf::from(format!("{}.new", appimage_path));
            println!("Downloading {}...", url);
            updater::download_to_file(url, &tmp)?;
            fs::set_permissions(&tmp, fs::Permissions::from_mode(0o755))
                .map_err(|e| format!("Failed setting permissions on AppImage: {}", e))?;
            fs::rename(&tmp, &appimage_path)
                .map_err(|e| format!("Failed replacing AppImage: {}", e))?;
            println!("Updated {} to v{}. Restart TV Power Server to use the new version.", appimage_path, info.version);
            return Ok(());
        }
    }

    let make_private_download_path = |asset_name: &str| -> Result<PathBuf, String> {
        use std::os::unix::fs::PermissionsExt;
        let safe_name = std::path::Path::new(asset_name)
            .file_name()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty() && !s.contains(".."))
            .ok_or_else(|| "Invalid update asset filename".to_string())?;
        let dir = std::env::temp_dir().join(format!(
            "tvpower-upd-{}-{}",
            std::process::id(),
            &crate::auth::generate_secret_hex()[..12]
        ));
        fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        fs::set_permissions(&dir, fs::Permissions::from_mode(0o700))
            .map_err(|e| e.to_string())?;
        Ok(dir.join(safe_name))
    };

    // 2. Distro package managers: Debian/Ubuntu (.deb), Arch (.pkg.tar.zst), Fedora/RHEL (.rpm)
    let managers: &[(&str, &[&str], &str, &[&str], &str)] = &[
        ("dpkg", &["-s", "tvpower-server"], ".deb", &["apt", "install", "-y"], "apt"),
        ("pacman", &["-Q", "tvpower-server"], ".pkg.tar.zst", &["pacman", "-U", "--noconfirm"], "pacman"),
        ("rpm", &["-q", "tvpower-server"], ".rpm", &["rpm", "-Uvh"], "rpm"),
    ];
    for &(probe_bin, probe_args, ext, install_args, mgr_name) in managers {
        let installed = Command::new(probe_bin)
            .args(probe_args)
            .status()
            .map(|s| s.success())
            .unwrap_or(false);
        if !installed {
            continue;
        }
        if let Some((name, url)) = info.find_asset(|n| n.ends_with(ext)) {
            let dest = make_private_download_path(name)?;
            println!("Downloading {}...", name);
            updater::download_to_file(url, &dest)?;
            let mut cmd = Command::new("sudo");
            cmd.args(install_args).arg(&dest);
            let st = cmd.status().map_err(|e| e.to_string())?;
            if st.success() {
                let _ = fs::remove_file(&dest);
                println!("Updated tvpower-server to v{} via {}.", info.version, mgr_name);
                return Ok(());
            }
            return Err(format!(
                "Downloaded {} — install manually with: sudo {} {}",
                dest.display(),
                install_args.join(" "),
                dest.display()
            ));
        }
    }

    println!("Download the latest package from: {}", info.html_url);
    Ok(())
}
