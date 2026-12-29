//! Direct Win32 SendInput injection, Session-0 console input agent, app launching, and icon extraction.

#![allow(non_snake_case, non_camel_case_types)]

use super::audio_media;
use super::ffi::*;
use super::gamepad::WinGamepad;
use super::service::SERVICE_RUNNING_FLAG;
use crate::auth::{constant_time_eq, generate_secret_hex};
use crate::hid_map::{
    ascii_to_hid, consumer_to_vk, hid_to_scancode, hid_to_vk, MOD_LEFT_ALT, MOD_LEFT_CTRL,
    MOD_LEFT_GUI, MOD_LEFT_SHIFT, MOD_RIGHT_ALT, MOD_RIGHT_CTRL, MOD_RIGHT_GUI, MOD_RIGHT_SHIFT,
    MOUSE_LEFT, MOUSE_MIDDLE, MOUSE_RIGHT,
};
use crate::protocol::{
    decode_input_event, encode_input_event, read_frame, write_frame, GamepadReport, InputEvent,
    CAP_AUDIO_CONTROL, CAP_GAMEPAD_XINPUT, CAP_NOW_PLAYING, LED_CAPS_LOCK, LED_NUM_LOCK,
    LED_SCROLL_LOCK, OP_LED_STATE, SYS_DISPLAY_CLONE, SYS_DISPLAY_EXTEND, SYS_DISPLAY_EXTERNAL,
    SYS_DISPLAY_INTERNAL, SYS_LOCK, SYS_MONITOR_OFF, SYS_REBOOT, SYS_SHUTDOWN, SYS_SLEEP,
};
use crate::server::InputBackend;
use core::ffi::c_void;
use std::net::{TcpListener, TcpStream};
use std::os::windows::process::CommandExt;
use std::process::Command;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicBool, AtomicPtr, AtomicU64, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

// ── Direct Win32 Input Injector ──────────────────────────────────────────────

pub struct WinDirectInjector {
    switch_desktop: bool,
    started_at: Instant,
    last_desktop_check_ms: AtomicU64,
    active_desk: AtomicPtr<c_void>,
    state: Mutex<HeldState>,
    gamepad: WinGamepad,
}

impl Drop for WinDirectInjector {
    fn drop(&mut self) {
        let desk = self.active_desk.swap(null_mut(), Ordering::AcqRel);
        if !desk.is_null() {
            unsafe {
                CloseDesktop(desk);
            }
        }
    }
}

#[derive(Default)]
struct HeldState {
    mouse_buttons: u8,
    key_mods: u8,
    held_keys: Vec<u8>,
}

impl WinDirectInjector {
    pub fn new(switch_desktop: bool) -> Self {
        Self {
            switch_desktop,
            started_at: Instant::now(),
            last_desktop_check_ms: AtomicU64::new(0),
            active_desk: AtomicPtr::new(null_mut()),
            state: Mutex::new(HeldState::default()),
            gamepad: WinGamepad::new(),
        }
    }

    fn ensure_input_desktop(&self, force: bool) {
        if !self.switch_desktop {
            return;
        }
        let now_ms = self.started_at.elapsed().as_millis() as u64;
        if !force {
            let prev = self.last_desktop_check_ms.load(Ordering::Relaxed);
            if prev != 0 && now_ms.saturating_sub(prev) < 250 {
                return;
            }
        }
        self.last_desktop_check_ms.store(now_ms.max(1), Ordering::Relaxed);
        unsafe {
            let desk = OpenInputDesktop(0, 0, MAXIMUM_ALLOWED);
            if !desk.is_null() {
                // CloseDesktop fails while a handle is still assigned to the calling thread,
                // so keep the current handle and close the previous one after switching away.
                if SetThreadDesktop(desk) != 0 {
                    let prev = self.active_desk.swap(desk, Ordering::AcqRel);
                    if !prev.is_null() && prev != desk {
                        CloseDesktop(prev);
                    }
                } else {
                    CloseDesktop(desk);
                }
            }
        }
    }

    fn dispatch_inputs(&self, inputs: &[INPUT]) {
        if send_inputs(inputs) == 0 && self.switch_desktop && !inputs.is_empty() {
            // Desktop likely transitioned (e.g. UAC prompt or lock screen) — switch immediately and retry once.
            self.ensure_input_desktop(true);
            let _ = send_inputs(inputs);
        }
    }
}

impl InputBackend for WinDirectInjector {
    fn inject(&self, ev: &InputEvent) {
        self.ensure_input_desktop(false);
        match ev {
            InputEvent::MouseMove { dx, dy, wheel, pan } => {
                let mut buf = [mouse_input(0, 0, 0, 0); 3];
                let mut len = 0usize;
                if *dx != 0 || *dy != 0 {
                    buf[len] = mouse_input(*dx as i32, *dy as i32, 0, MOUSEEVENTF_MOVE);
                    len += 1;
                }
                if *wheel != 0 {
                    buf[len] = mouse_input(0, 0, (*wheel as i32 * WHEEL_DELTA) as u32, MOUSEEVENTF_WHEEL);
                    len += 1;
                }
                if *pan != 0 {
                    buf[len] = mouse_input(0, 0, (*pan as i32 * WHEEL_DELTA) as u32, MOUSEEVENTF_HWHEEL);
                    len += 1;
                }
                self.dispatch_inputs(&buf[..len]);
            }
            InputEvent::MouseButton { button_bit, down } => {
                {
                    let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                    if *down {
                        st.mouse_buttons |= *button_bit;
                    } else {
                        st.mouse_buttons &= !*button_bit;
                    }
                }
                if let Some(flag) = mouse_btn_flag(*button_bit, *down) {
                    self.dispatch_inputs(&[mouse_input(0, 0, 0, flag)]);
                }
            }
            InputEvent::MouseClick { button_bit } => {
                if let (Some(d), Some(u)) = (
                    mouse_btn_flag(*button_bit, true),
                    mouse_btn_flag(*button_bit, false),
                ) {
                    self.dispatch_inputs(&[mouse_input(0, 0, 0, d)]);
                    thread::sleep(Duration::from_millis(MOUSE_CLICK_HOLD_MS));
                    self.dispatch_inputs(&[mouse_input(0, 0, 0, u)]);
                }
            }
            InputEvent::KeyModifier { mod_bit, down } => {
                {
                    let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                    if *down {
                        st.key_mods |= *mod_bit;
                    } else {
                        st.key_mods &= !*mod_bit;
                    }
                }
                let mut inputs = Vec::new();
                push_mod_inputs(&mut inputs, *mod_bit, *down);
                self.dispatch_inputs(&inputs);
            }
            InputEvent::KeyState { hid_code, down } => {
                {
                    let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                    if *down {
                        if !st.held_keys.contains(hid_code) && st.held_keys.len() < 16 {
                            st.held_keys.push(*hid_code);
                        }
                    } else {
                        st.held_keys.retain(|k| k != hid_code);
                    }
                }
                if let Some(ev) = hid_key_input(*hid_code, !*down) {
                    self.dispatch_inputs(&[ev]);
                }
            }
            InputEvent::KeyTap { mods, hid_code } => {
                let (Some(down), Some(up)) = (
                    hid_key_input(*hid_code, false),
                    hid_key_input(*hid_code, true),
                ) else {
                    return;
                };
                let held = self.state.lock().unwrap_or_else(|e| e.into_inner()).key_mods;
                let extra = *mods & !held;
                if extra != 0 {
                    let mut mod_down = Vec::new();
                    push_mod_inputs(&mut mod_down, extra, true);
                    self.dispatch_inputs(&mod_down);
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                }
                self.dispatch_inputs(&[down]);
                thread::sleep(Duration::from_millis(KEY_HOLD_MS));
                self.dispatch_inputs(&[up]);
                if extra != 0 {
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                    let mut mod_up = Vec::new();
                    push_mod_inputs(&mut mod_up, extra, false);
                    self.dispatch_inputs(&mod_up);
                }
            }
            InputEvent::KeyRepeat { mods, hid_code, count } => {
                let n = (*count as usize).min(1024);
                if n == 0 {
                    return;
                }
                let (Some(down), Some(up)) = (
                    hid_key_input(*hid_code, false),
                    hid_key_input(*hid_code, true),
                ) else {
                    return;
                };
                let held = self.state.lock().unwrap_or_else(|e| e.into_inner()).key_mods;
                let extra = *mods & !held;
                if extra != 0 {
                    let mut mod_down = Vec::new();
                    push_mod_inputs(&mut mod_down, extra, true);
                    self.dispatch_inputs(&mod_down);
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                }
                // Pace SendInput in small 4-key chunks with 3ms gaps + 6ms post-settle so
                // browsers, Electron, and IDEs never drop a LEFT/RIGHT/BACKSPACE before text arrives.
                const CHUNK: usize = 4;
                let mut remaining = n;
                let mut batch = Vec::with_capacity(CHUNK * 2);
                while remaining > 0 {
                    let step = remaining.min(CHUNK);
                    batch.clear();
                    for _ in 0..step {
                        batch.push(down);
                        batch.push(up);
                    }
                    self.dispatch_inputs(&batch);
                    remaining -= step;
                    if remaining > 0 {
                        thread::sleep(Duration::from_millis(3));
                    }
                }
                thread::sleep(Duration::from_millis(6));
                if extra != 0 {
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                    let mut mod_up = Vec::new();
                    push_mod_inputs(&mut mod_up, extra, false);
                    self.dispatch_inputs(&mod_up);
                }
            }
            InputEvent::KeyCombo { mods, hid_codes } => {
                let held = self.state.lock().unwrap_or_else(|e| e.into_inner()).key_mods;
                let extra = *mods & !held;
                if extra != 0 {
                    let mut mod_down = Vec::new();
                    push_mod_inputs(&mut mod_down, extra, true);
                    self.dispatch_inputs(&mod_down);
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                }
                let mut downs = Vec::with_capacity(hid_codes.len());
                let mut ups = Vec::with_capacity(hid_codes.len());
                for &code in hid_codes {
                    if let Some(ev) = hid_key_input(code, false) {
                        downs.push(ev);
                    }
                }
                for &code in hid_codes.iter().rev() {
                    if let Some(ev) = hid_key_input(code, true) {
                        ups.push(ev);
                    }
                }
                if !downs.is_empty() {
                    self.dispatch_inputs(&downs);
                    thread::sleep(Duration::from_millis(KEY_HOLD_MS));
                    self.dispatch_inputs(&ups);
                }
                if extra != 0 {
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                    let mut mod_up = Vec::new();
                    push_mod_inputs(&mut mod_up, extra, false);
                    self.dispatch_inputs(&mod_up);
                }
            }
            InputEvent::TextUtf8(text) => {
                let held = self.state.lock().unwrap_or_else(|e| e.into_inner()).key_mods;
                let hold_ms = if text.chars().count() == 1 { KEY_HOLD_MS } else { 10 };
                let caps_on = unsafe { (GetKeyState(VK_CAPITAL as i32) & 1) != 0 };
                let shift_held = (held & (MOD_LEFT_SHIFT | MOD_RIGHT_SHIFT)) != 0;

                for ch in text.chars() {
                    if let Some((hid, want_shift)) = ascii_to_hid(ch) {
                        if let (Some(down), Some(up)) =
                            (hid_key_input(hid, false), hid_key_input(hid, true))
                        {
                            let effective_shift = if ch.is_ascii_alphabetic() {
                                want_shift ^ caps_on
                            } else {
                                want_shift
                            };
                            let need_shift = effective_shift && !shift_held;
                            if need_shift {
                                self.dispatch_inputs(&[scancode_input(0x2A, false, false)]);
                            }
                            self.dispatch_inputs(&[down]);
                            thread::sleep(Duration::from_millis(hold_ms));
                            self.dispatch_inputs(&[up]);
                            if need_shift {
                                self.dispatch_inputs(&[scancode_input(0x2A, false, true)]);
                            }
                            continue;
                        }
                    }
                    let mut buf = [0u16; 2];
                    let mut inputs = Vec::with_capacity(4);
                    for &u in ch.encode_utf16(&mut buf).iter() {
                        inputs.push(unicode_input(u, false));
                        inputs.push(unicode_input(u, true));
                    }
                    self.dispatch_inputs(&inputs);
                }
            }
            InputEvent::ConsumerTap { usage } => {
                if let Some(vk) = consumer_to_vk(*usage) {
                    self.dispatch_inputs(&[vk_only_input(vk, true, false)]);
                    thread::sleep(Duration::from_millis(MOUSE_CLICK_HOLD_MS));
                    self.dispatch_inputs(&[vk_only_input(vk, true, true)]);
                }
            }
            InputEvent::ReleaseAll => {
                let (btns, mods, keys) = {
                    let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                    let out = (
                        st.mouse_buttons,
                        st.key_mods,
                        std::mem::take(&mut st.held_keys),
                    );
                    st.mouse_buttons = 0;
                    st.key_mods = 0;
                    out
                };
                let mut inputs = Vec::new();
                for bit in [MOUSE_LEFT, MOUSE_RIGHT, MOUSE_MIDDLE] {
                    if (btns & bit) != 0 {
                        if let Some(flag) = mouse_btn_flag(bit, false) {
                            inputs.push(mouse_input(0, 0, 0, flag));
                        }
                    }
                }
                for code in keys {
                    if let Some(ev) = hid_key_input(code, true) {
                        inputs.push(ev);
                    }
                }
                push_mod_inputs(&mut inputs, mods, false);
                self.dispatch_inputs(&inputs);
            }
            InputEvent::SystemAction { action } => {
                execute_windows_system_action(*action);
            }
        }
    }

    fn lock_led_mask(&self) -> Option<u8> {
        self.ensure_input_desktop(false);
        Some(read_windows_lock_leds())
    }

    fn capabilities(&self) -> u8 {
        let mut caps = CAP_AUDIO_CONTROL | CAP_NOW_PLAYING;
        if WinGamepad::is_driver_available() {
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
        super::sharing_win::default_windows_share_dir()
    }

    fn read_clipboard(&self) -> Result<Option<String>, (u8, String)> {
        super::sharing_win::read_clipboard_windows()
    }

    fn write_clipboard(&self, text: &str) -> Result<(), (u8, String)> {
        super::sharing_win::write_clipboard_windows(text)
    }

    fn open_url(&self, url: &str) -> Result<(), (u8, String)> {
        super::sharing_win::open_url_windows(url)
    }

    fn notify_transfer_event(&self, title: &str, body: &str) {
        super::tray::show_transfer_balloon(title, body);
    }
}

/// Reads the live OS toggle state for Num Lock, Caps Lock, and Scroll Lock (reflects physical
/// keyboards as well as remote keystrokes).
fn read_windows_lock_leds() -> u8 {
    const VK_CAPITAL: i32 = 0x14;
    const VK_NUMLOCK: i32 = 0x90;
    const VK_SCROLL: i32 = 0x91;
    let mut mask = 0u8;
    unsafe {
        if (GetKeyState(VK_NUMLOCK) & 1) != 0 {
            mask |= LED_NUM_LOCK;
        }
        if (GetKeyState(VK_CAPITAL) & 1) != 0 {
            mask |= LED_CAPS_LOCK;
        }
        if (GetKeyState(VK_SCROLL) & 1) != 0 {
            mask |= LED_SCROLL_LOCK;
        }
    }
    mask
}

fn execute_windows_system_action(action: u8) {
    let display_switch = system32_exe("DisplaySwitch.exe");
    let shutdown_exe = system32_exe("shutdown.exe");
    match action {
        SYS_DISPLAY_INTERNAL => {
            let _ = Command::new(&display_switch)
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/internal")
                .spawn();
        }
        SYS_DISPLAY_CLONE => {
            let _ = Command::new(&display_switch)
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/clone")
                .spawn();
        }
        SYS_DISPLAY_EXTEND => {
            let _ = Command::new(&display_switch)
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/extend")
                .spawn();
        }
        SYS_DISPLAY_EXTERNAL => {
            let _ = Command::new(&display_switch)
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/external")
                .spawn();
        }
        SYS_LOCK => unsafe {
            LockWorkStation();
        },
        SYS_SLEEP => {
            let _ = thread::spawn(|| unsafe {
                SetSuspendState(0, 0, 0);
            });
        }
        SYS_SHUTDOWN => {
            let _ = Command::new(&shutdown_exe)
                .creation_flags(CREATE_NO_WINDOW)
                .args(["/s", "/t", "0"])
                .spawn();
        }
        SYS_REBOOT => {
            let _ = Command::new(&shutdown_exe)
                .creation_flags(CREATE_NO_WINDOW)
                .args(["/r", "/t", "0"])
                .spawn();
        }
        SYS_MONITOR_OFF => {
            // WM_SYSCOMMAND = 0x0112, SC_MONITORPOWER = 0xF170, power off = 2, HWND_BROADCAST = 0xFFFF
            let _ = thread::spawn(|| unsafe {
                thread::sleep(Duration::from_millis(120));
                PostMessageW(0xFFFF as HWND, 0x0112, 0xF170, 2);
            });
        }
        _ => {}
    }
}

fn send_inputs(inputs: &[INPUT]) -> u32 {
    if inputs.is_empty() {
        return 0;
    }
    unsafe {
        SendInput(
            inputs.len() as u32,
            inputs.as_ptr(),
            core::mem::size_of::<INPUT>() as i32,
        )
    }
}

fn mouse_input(dx: i32, dy: i32, data: u32, flags: u32) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        u: INPUT_UNION {
            mi: MOUSEINPUT {
                dx,
                dy,
                mouseData: data,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn kbd_input(w_vk: u16, w_scan: u16, flags: u32) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        u: INPUT_UNION {
            ki: KEYBDINPUT {
                wVk: w_vk,
                wScan: w_scan,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

/// Synthesizes a uniform PS/2 Set-1 hardware scan code event (`KEYEVENTF_SCANCODE`),
/// identical to a physical USB/Bluetooth keyboard regardless of the foreground app.
fn scancode_input(scan: u16, extended: bool, key_up: bool) -> INPUT {
    let flags = KEYEVENTF_SCANCODE
        | if extended { KEYEVENTF_EXTENDEDKEY } else { 0 }
        | if key_up { KEYEVENTF_KEYUP } else { 0 };
    kbd_input(0, scan, flags)
}

/// Virtual-key fallback for keys without a single Set-1 scan code (Pause, PrintScreen, Media).
fn vk_only_input(vk: u16, extended: bool, key_up: bool) -> INPUT {
    let flags = if extended { KEYEVENTF_EXTENDEDKEY } else { 0 }
        | if key_up { KEYEVENTF_KEYUP } else { 0 };
    kbd_input(vk, 0, flags)
}

fn hid_key_input(hid: u8, key_up: bool) -> Option<INPUT> {
    if let Some((scan, ext)) = hid_to_scancode(hid) {
        return Some(scancode_input(scan, ext, key_up));
    }
    hid_to_vk(hid).map(|(vk, ext)| vk_only_input(vk, ext, key_up))
}

fn unicode_input(unit: u16, key_up: bool) -> INPUT {
    kbd_input(0, unit, KEYEVENTF_UNICODE | if key_up { KEYEVENTF_KEYUP } else { 0 })
}

fn mouse_btn_flag(bit: u8, down: bool) -> Option<u32> {
    match (bit, down) {
        (MOUSE_LEFT, true) => Some(MOUSEEVENTF_LEFTDOWN),
        (MOUSE_LEFT, false) => Some(MOUSEEVENTF_LEFTUP),
        (MOUSE_RIGHT, true) => Some(MOUSEEVENTF_RIGHTDOWN),
        (MOUSE_RIGHT, false) => Some(MOUSEEVENTF_RIGHTUP),
        (MOUSE_MIDDLE, true) => Some(MOUSEEVENTF_MIDDLEDOWN),
        (MOUSE_MIDDLE, false) => Some(MOUSEEVENTF_MIDDLEUP),
        _ => None,
    }
}

fn push_mod_inputs(out: &mut Vec<INPUT>, mods: u8, down: bool) {
    // Direct IBM PC AT Set-1 hardware scan codes for all 8 modifier keys
    let table: [(u8, u16, bool); 8] = [
        (MOD_LEFT_CTRL, 0x1D, false),
        (MOD_LEFT_SHIFT, 0x2A, false),
        (MOD_LEFT_ALT, 0x38, false),
        (MOD_LEFT_GUI, 0x5B, true),
        (MOD_RIGHT_CTRL, 0x1D, true),
        (MOD_RIGHT_SHIFT, 0x36, false),
        (MOD_RIGHT_ALT, 0x38, true),
        (MOD_RIGHT_GUI, 0x5C, true),
    ];
    for (bit, scan, ext) in table {
        if (mods & bit) != 0 {
            out.push(scancode_input(scan, ext, !down));
        }
    }
}

// ── Session-0 Service <-> Active Console Session Input Agent ─────────────────

pub(super) struct SessionAgentBackend {
    conn: Mutex<Option<TcpStream>>,
    led_mask: Arc<AtomicU8>,
    gamepad: WinGamepad,
}

impl SessionAgentBackend {
    pub(super) fn new(running: Arc<AtomicBool>) -> Arc<Self> {
        let backend = Arc::new(Self {
            conn: Mutex::new(None),
            led_mask: Arc::new(AtomicU8::new(0)),
            gamepad: WinGamepad::new(),
        });
        let listener = match TcpListener::bind("127.0.0.1:0") {
            Ok(l) => l,
            Err(_) => return backend,
        };
        let port = listener.local_addr().map(|a| a.port()).unwrap_or(0);
        let _ = listener.set_nonblocking(true);
        let secret = generate_secret_hex();

        // Accept authenticated --input-agent connection
        let b_accept = backend.clone();
        let r_accept = running.clone();
        let secret_accept = secret.clone();
        let _ = thread::Builder::new()
            .name("tvp-agent-accept".into())
            .stack_size(128 * 1024)
            .spawn(move || {
            while r_accept.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((mut s, _)) => {
                        // Winsock inherits non-blocking mode from the non-blocking TcpListener;
                        // reset to blocking so read_timeout actually sleeps instead of spinning 100% CPU.
                        let _ = s.set_nonblocking(false);
                        let _ = s.set_nodelay(true);
                        let _ = s.set_read_timeout(Some(Duration::from_secs(2)));
                        if let Ok((0xFE, payload)) = read_frame(&mut s) {
                            if constant_time_eq(&payload, secret_accept.as_bytes()) {
                                let _ = s.set_write_timeout(Some(Duration::from_millis(1500)));
                                if let Ok(mut reader) = s.try_clone() {
                                    let _ = reader.set_nonblocking(false);
                                    let _ = reader.set_read_timeout(Some(Duration::from_millis(1000)));
                                    let led_ref = b_accept.led_mask.clone();
                                    let r_led = r_accept.clone();
                                    let _ = thread::Builder::new()
                                        .name("tvp-agent-leds".into())
                                        .stack_size(128 * 1024)
                                        .spawn(move || {
                                        let mut fr = crate::protocol::FrameReader::new();
                                        while r_led.load(Ordering::Relaxed) {
                                            match fr.next_frame(&mut reader) {
                                                Ok(Some((OP_LED_STATE, p))) if !p.is_empty() => {
                                                    led_ref.store(p[0], Ordering::Relaxed);
                                                }
                                                Ok(Some(_)) | Ok(None) => {}
                                                Err(e)
                                                    if e.kind() == std::io::ErrorKind::WouldBlock
                                                        || e.kind() == std::io::ErrorKind::TimedOut =>
                                                {
                                                    continue;
                                                }
                                                Err(_) => break,
                                            }
                                        }
                                    });
                                }
                                let prev = b_accept.conn.lock().unwrap_or_else(|e| e.into_inner()).replace(s);
                                if let Some(old) = prev {
                                    let _ = old.shutdown(std::net::Shutdown::Both);
                                }
                            }
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(100));
                    }
                    Err(_) => thread::sleep(Duration::from_millis(100)),
                }
            }
        });

        // Monitor WTSGetActiveConsoleSessionId() and keep --input-agent alive in that session
        let b_mon = backend.clone();
        let r_mon = running.clone();
        let _ = thread::Builder::new()
            .name("tvp-agent-mon".into())
            .stack_size(128 * 1024)
            .spawn(move || {
            let mut active_proc: HANDLE = null_mut();
            let mut active_session: u32 = u32::MAX;
            let mut spawned_at = std::time::Instant::now();
            while r_mon.load(Ordering::Relaxed) {
                let cur_session = unsafe { WTSGetActiveConsoleSessionId() };
                let proc_dead = if active_proc.is_null() {
                    true
                } else {
                    unsafe { WaitForSingleObject(active_proc, 0) == 0 }
                };
                // Also recover if the agent's IPC socket was dropped after a write error
                let conn_lost = !active_proc.is_null()
                    && spawned_at.elapsed() >= Duration::from_secs(3)
                    && b_mon.conn.lock().unwrap_or_else(|e| e.into_inner()).is_none();
                if cur_session != 0xFFFF_FFFF && (cur_session != active_session || proc_dead || conn_lost) {
                    if !active_proc.is_null() {
                        if let Some(old) = b_mon.conn.lock().unwrap_or_else(|e| e.into_inner()).take() {
                            let _ = old.shutdown(std::net::Shutdown::Both);
                        }
                        unsafe {
                            TerminateProcess(active_proc, 0);
                            CloseHandle(active_proc);
                        }
                        active_proc = null_mut();
                    }
                    if let Some(h) = spawn_input_agent_in_session(cur_session, port, &secret) {
                        active_proc = h;
                        active_session = cur_session;
                        spawned_at = std::time::Instant::now();
                    }
                }
                thread::sleep(Duration::from_millis(1000));
            }
            if let Some(old) = b_mon.conn.lock().unwrap_or_else(|e| e.into_inner()).take() {
                let _ = old.shutdown(std::net::Shutdown::Both);
            }
            if !active_proc.is_null() {
                unsafe {
                    TerminateProcess(active_proc, 0);
                    CloseHandle(active_proc);
                }
            }
        });

        backend
    }
}

impl InputBackend for SessionAgentBackend {
    fn inject(&self, ev: &InputEvent) {
        // Fast stack-allocated path for high-frequency MouseMove events (zero heap allocs at 250 Hz)
        if let InputEvent::MouseMove { dx, dy, wheel, pan } = ev {
            let payload = crate::protocol::encode_mouse_move(*dx, *dy, *wheel, *pan);
            let mut guard = self.conn.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(ref mut s) = *guard {
                if let Err(e) = write_frame(s, crate::protocol::OP_MOUSE_MOVE, &payload) {
                    // Don't tear down the agent pipe if it's transiently back-pressured during a
                    // paced TextUtf8/KeyRepeat burst; only close on a real broken socket error.
                    if e.kind() != std::io::ErrorKind::WouldBlock
                        && e.kind() != std::io::ErrorKind::TimedOut
                    {
                        let _ = s.shutdown(std::net::Shutdown::Both);
                        *guard = None;
                    }
                }
            }
            return;
        }
        let (op, payload) = encode_input_event(ev);
        let mut guard = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref mut s) = *guard {
            if write_frame(s, op, &payload).is_err() {
                // Explicitly shutdown so both run_input_agent and tvp-agent-leds (which holds a
                // cloned socket handle) immediately see EOF, release keys, and trigger respawn.
                let _ = s.shutdown(std::net::Shutdown::Both);
                *guard = None;
            }
        }
    }

    fn lock_led_mask(&self) -> Option<u8> {
        Some(self.led_mask.load(Ordering::Relaxed))
    }

    fn capabilities(&self) -> u8 {
        let mut caps = CAP_AUDIO_CONTROL | CAP_NOW_PLAYING;
        if WinGamepad::is_driver_available() {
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
        // In Windows Service Mode (Session 0), WinRT GSMTC lives in Session 1 and is pushed
        // over localhost IPC by the desktop tray monitor ONLY while a phone is connected.
        // Never invoke WinRT in Session 0 (it cannot see Session-1 media and bloats Service RAM).
        audio_media::get_fresh_service_now_playing()
    }

    fn notify_media_changed(&self) {
        audio_media::bump_media_hint();
    }

    fn set_gamepad_enabled(&self, enabled: bool) -> u8 {
        self.gamepad.set_enabled(enabled)
    }

    fn submit_gamepad_report(&self, report: &GamepadReport) {
        self.gamepad.submit_report(report);
    }

    fn default_share_dir(&self) -> Option<std::path::PathBuf> {
        super::sharing_win::default_windows_share_dir()
    }

    fn enter_share_fs_context(&self) -> Result<Option<Box<dyn std::any::Any>>, (u8, String)> {
        super::sharing_win::UserImpersonationGuard::enter_active_console_user()
            .map(|opt| opt.map(|g| Box::new(g) as Box<dyn std::any::Any>))
    }

    fn read_clipboard(&self) -> Result<Option<String>, (u8, String)> {
        super::sharing_win::read_clipboard_windows()
    }

    fn write_clipboard(&self, text: &str) -> Result<(), (u8, String)> {
        super::sharing_win::write_clipboard_windows(text)
    }

    fn open_url(&self, url: &str) -> Result<(), (u8, String)> {
        super::sharing_win::open_url_windows(url)
    }
}

fn spawn_input_agent_in_session(session_id: u32, port: u16, secret: &str) -> Option<HANDLE> {
    let exe = std::env::current_exe().ok()?;
    // Store the ephemeral IPC secret in a SYSTEM+Administrators-only file rather than passing it
    // on the process command line (where it would appear in Event ID 4688 / process listings).
    let key_path = super::service::service_agent_key_path();
    super::service::write_secret_file_with_acls(&key_path, secret, false).ok()?;
    let cmd = format!("\"{}\" --input-agent {}", exe.display(), port);
    let mut cmd_w = to_wide(&cmd);
    let mut desktop_w = to_wide("winsta0\\default");

    unsafe {
        let mut cur_token: HANDLE = null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_ALL_ACCESS, &mut cur_token) == 0 {
            return None;
        }
        let mut dup_token: HANDLE = null_mut();
        let ok_dup = DuplicateTokenEx(
            cur_token,
            TOKEN_ALL_ACCESS,
            null(),
            SECURITY_IMPERSONATION,
            TOKEN_PRIMARY,
            &mut dup_token,
        );
        CloseHandle(cur_token);
        if ok_dup == 0 {
            return None;
        }
        let ok_sess = SetTokenInformation(
            dup_token,
            TOKEN_SESSION_ID,
            (&session_id as *const u32) as *const c_void,
            core::mem::size_of::<u32>() as u32,
        );
        if ok_sess == 0 {
            CloseHandle(dup_token);
            return None;
        }
        let mut si: STARTUPINFOW = core::mem::zeroed();
        si.cb = core::mem::size_of::<STARTUPINFOW>() as u32;
        si.lpDesktop = desktop_w.as_mut_ptr();
        let mut pi: PROCESS_INFORMATION = core::mem::zeroed();
        let ok_proc = CreateProcessAsUserW(
            dup_token,
            null(),
            cmd_w.as_mut_ptr(),
            null(),
            null(),
            0,
            CREATE_NO_WINDOW,
            null(),
            null(),
            &si,
            &mut pi,
        );
        CloseHandle(dup_token);
        if ok_proc == 0 {
            return None;
        }
        CloseHandle(pi.hThread);
        Some(pi.hProcess)
    }
}

/// Launches a validated local `.lnk` shortcut or `steam://` URI strictly in the active
/// interactive user's standard desktop session (never elevated as LocalSystem in Service mode).
pub fn launch_target_as_user(target: &str) -> Result<(), String> {
    if target.is_empty() || target.contains('\0') || target.contains('"') {
        return Err("Unsafe launch target".into());
    }
    let running_as_service = SERVICE_RUNNING_FLAG.load(Ordering::Relaxed);
    if running_as_service {
        let session_id = unsafe { WTSGetActiveConsoleSessionId() };
        if session_id == 0xFFFF_FFFF {
            return Err("No active desktop session".into());
        }
        unsafe {
            let mut user_token: HANDLE = null_mut();
            if WTSQueryUserToken(session_id, &mut user_token) == 0 || user_token.is_null() {
                return Err("Could not query active desktop user token".into());
            }
            let mut primary_token: HANDLE = null_mut();
            let ok_dup = DuplicateTokenEx(
                user_token,
                TOKEN_ALL_ACCESS,
                null(),
                SECURITY_IMPERSONATION,
                TOKEN_PRIMARY,
                &mut primary_token,
            );
            CloseHandle(user_token);
            if ok_dup == 0 || primary_token.is_null() {
                return Err("Could not duplicate user token".into());
            }
            let explorer_path = windows_root().join("explorer.exe");
            let explorer_str = explorer_path.to_string_lossy();
            let mut desktop_w = to_wide("winsta0\\default");
            let explorer_app = to_wide(&explorer_str);
            // Strip trailing backslashes on non-root paths (or double on drive roots like `C:\`)
            // so `\"` never escapes the closing quote in Win32 command-line parsing.
            let safe_target = if target.ends_with('\\') {
                let stripped = target.trim_end_matches('\\');
                if stripped.len() == 2 && stripped.as_bytes()[1] == b':' {
                    format!("{}\\\\", stripped)
                } else {
                    stripped.to_string()
                }
            } else {
                target.to_string()
            };
            let mut cmd_w = to_wide(&format!("\"{}\" \"{}\"", explorer_str, safe_target));
            let mut si: STARTUPINFOW = core::mem::zeroed();
            si.cb = core::mem::size_of::<STARTUPINFOW>() as u32;
            si.lpDesktop = desktop_w.as_mut_ptr();
            let mut env_block: *mut c_void = null_mut();
            let has_env = CreateEnvironmentBlock(&mut env_block, primary_token, 0) != 0 && !env_block.is_null();
            let mut pi: PROCESS_INFORMATION = core::mem::zeroed();
            let ok = CreateProcessAsUserW(
                primary_token,
                explorer_app.as_ptr(),
                cmd_w.as_mut_ptr(),
                null(),
                null(),
                0,
                if has_env { CREATE_UNICODE_ENVIRONMENT } else { 0 },
                if has_env { env_block } else { null() },
                null(),
                &si,
                &mut pi,
            );
            if has_env {
                DestroyEnvironmentBlock(env_block);
            }
            CloseHandle(primary_token);
            if ok == 0 {
                return Err("CreateProcessAsUserW failed".into());
            }
            CloseHandle(pi.hThread);
            CloseHandle(pi.hProcess);
            return Ok(());
        }
    }

    // Standard desktop tray mode: open via ShellExecuteW directly under current user
    let verb = to_wide("open");
    let file = to_wide(target);
    let rc = unsafe { ShellExecuteW(null_mut(), verb.as_ptr(), file.as_ptr(), null(), null(), 5 /* SW_SHOW */) };
    if rc > 32 {
        Ok(())
    } else {
        Err(format!("ShellExecuteW failed ({})", rc))
    }
}

/// Spawns the taskbar tray companion as the currently logged-in (non-elevated) desktop user in
/// the active console session. Returns `false` when no interactive user is logged in (e.g. Lock/Login Screen).
pub(super) fn spawn_tray_for_console_user() -> bool {
    let Ok(exe) = std::env::current_exe() else {
        return false;
    };
    let session_id = unsafe { WTSGetActiveConsoleSessionId() };
    if session_id == 0xFFFF_FFFF {
        return false;
    }
    unsafe {
        let mut user_token: HANDLE = null_mut();
        if WTSQueryUserToken(session_id, &mut user_token) == 0 || user_token.is_null() {
            return false;
        }
        let mut primary_token: HANDLE = null_mut();
        let ok_dup = DuplicateTokenEx(
            user_token,
            TOKEN_ALL_ACCESS,
            null(),
            SECURITY_IMPERSONATION,
            TOKEN_PRIMARY,
            &mut primary_token,
        );
        CloseHandle(user_token);
        if ok_dup == 0 || primary_token.is_null() {
            return false;
        }
        let exe_str = exe.to_string_lossy();
        let app_w = to_wide(&exe_str);
        let mut cmd_w = to_wide(&format!("\"{}\"", exe_str));
        let mut desktop_w = to_wide("winsta0\\default");
        let mut si: STARTUPINFOW = core::mem::zeroed();
        si.cb = core::mem::size_of::<STARTUPINFOW>() as u32;
        si.lpDesktop = desktop_w.as_mut_ptr();
        let mut env_block: *mut c_void = null_mut();
        let has_env = CreateEnvironmentBlock(&mut env_block, primary_token, 0) != 0 && !env_block.is_null();
        let mut pi: PROCESS_INFORMATION = core::mem::zeroed();
        let ok = CreateProcessAsUserW(
            primary_token,
            app_w.as_ptr(),
            cmd_w.as_mut_ptr(),
            null(),
            null(),
            0,
            if has_env { CREATE_UNICODE_ENVIRONMENT } else { 0 },
            if has_env { env_block } else { null() },
            null(),
            &si,
            &mut pi,
        );
        if has_env {
            DestroyEnvironmentBlock(env_block);
        }
        CloseHandle(primary_token);
        if ok == 0 {
            return false;
        }
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
        true
    }
}

/// Extracts the native Windows Shell icon for a `.lnk` shortcut or `.exe` file as a 32-bit RGBA PNG.
pub fn extract_file_icon_png(path: &str) -> Option<Vec<u8>> {
    use std::os::windows::fs::MetadataExt;
    const SHGFI_ICON: u32 = 0x0000_0100;
    const SHGFI_LARGEICON: u32 = 0x0000_0000;
    const COINIT_APARTMENTTHREADED: u32 = 0x2;
    const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0400;

    // Never pass UNC/network paths or reparse points to Shell icon extraction (prevents NTLM/symlink abuse)
    if path.starts_with(r"\\") || path.starts_with("//") {
        return None;
    }
    let meta = std::fs::symlink_metadata(path).ok()?;
    if meta.file_type().is_symlink() || (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
        return None;
    }

    let path_w = to_wide(path);
    unsafe {
        // In LocalSystem Windows Service mode, never invoke SHGetFileInfoW as SYSTEM on
        // standard-user-writable paths; impersonate the active console desktop user instead.
        let mut impersonated = false;
        if super::service::SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
            let sess = WTSGetActiveConsoleSessionId();
            if sess == 0xFFFF_FFFF {
                return None;
            }
            let mut user_token: HANDLE = null_mut();
            if WTSQueryUserToken(sess, &mut user_token) == 0 || user_token.is_null() {
                return None;
            }
            let ok = ImpersonateLoggedOnUser(user_token) != 0;
            CloseHandle(user_token);
            if !ok {
                return None;
            }
            impersonated = true;
        }

        let hr = CoInitializeEx(null_mut(), COINIT_APARTMENTTHREADED);
        let did_init = hr == 0 || hr == 1;

        let mut shfi: SHFILEINFOW = core::mem::zeroed();
        let res = SHGetFileInfoW(
            path_w.as_ptr(),
            0,
            &mut shfi,
            core::mem::size_of::<SHFILEINFOW>() as u32,
            SHGFI_ICON | SHGFI_LARGEICON,
        );
        if impersonated {
            RevertToSelf();
        }
        if res == 0 || shfi.hIcon.is_null() {
            if did_init {
                CoUninitialize();
            }
            return None;
        }

        let mut ii: ICONINFO = core::mem::zeroed();
        let got_info = GetIconInfo(shfi.hIcon, &mut ii) != 0;
        DestroyIcon(shfi.hIcon);
        if !got_info || ii.hbmColor.is_null() {
            if !ii.hbmColor.is_null() {
                DeleteObject(ii.hbmColor);
            }
            if !ii.hbmMask.is_null() {
                DeleteObject(ii.hbmMask);
            }
            if did_init {
                CoUninitialize();
            }
            return None;
        }

        let mut bmp: BITMAP = core::mem::zeroed();
        let got_obj = GetObjectW(
            ii.hbmColor,
            core::mem::size_of::<BITMAP>() as i32,
            &mut bmp as *mut _ as *mut c_void,
        );
        let w = bmp.bmWidth;
        let h = bmp.bmHeight;
        let png = if got_obj != 0 && w > 0 && h > 0 && w <= 128 && h <= 128 {
            let screen_dc = GetDC(null_mut());
            let mem_dc = if !screen_dc.is_null() {
                CreateCompatibleDC(screen_dc)
            } else {
                null_mut()
            };
            let out = if !mem_dc.is_null() {
                let mut bmi = BITMAPINFOHEADER {
                    biSize: core::mem::size_of::<BITMAPINFOHEADER>() as u32,
                    biWidth: w,
                    biHeight: -h, // top-down
                    biPlanes: 1,
                    biBitCount: 32,
                    biCompression: 0, // BI_RGB
                    biSizeImage: 0,
                    biXPelsPerMeter: 0,
                    biYPelsPerMeter: 0,
                    biClrUsed: 0,
                    biClrImportant: 0,
                };
                let pixel_count = (w as usize) * (h as usize);
                let mut bgra = vec![0u8; pixel_count * 4];
                let rows = GetDIBits(
                    mem_dc,
                    ii.hbmColor,
                    0,
                    h as u32,
                    bgra.as_mut_ptr() as *mut c_void,
                    &mut bmi,
                    0, // DIB_RGB_COLORS
                );

                if rows > 0 {
                    let any_alpha = bgra.as_chunks::<4>().0.iter().any(|px| px[3] != 0);
                    let mask_bgra = if !any_alpha && !ii.hbmMask.is_null() {
                        let mut m = vec![0u8; pixel_count * 4];
                        let mut mbmi = bmi;
                        let mrows = GetDIBits(
                            mem_dc,
                            ii.hbmMask,
                            0,
                            h as u32,
                            m.as_mut_ptr() as *mut c_void,
                            &mut mbmi,
                            0,
                        );
                        if mrows > 0 { Some(m) } else { None }
                    } else {
                        None
                    };
                    // Swizzle BGRA -> RGBA in place (zero second pixel buffer allocation)
                    for i in 0..pixel_count {
                        let off = i * 4;
                        bgra.swap(off, off + 2);
                        if !any_alpha {
                            bgra[off + 3] = if let Some(ref m) = mask_bgra {
                                if m[off] == 0 && m[off + 1] == 0 && m[off + 2] == 0 { 255 } else { 0 }
                            } else {
                                255
                            };
                        }
                    }
                    crate::apps::encode_rgba_png(w as u32, h as u32, &bgra)
                } else {
                    None
                }
            } else {
                None
            };
            if !mem_dc.is_null() {
                DeleteDC(mem_dc);
            }
            if !screen_dc.is_null() {
                ReleaseDC(null_mut(), screen_dc);
            }
            out
        } else {
            None
        };

        DeleteObject(ii.hbmColor);
        if !ii.hbmMask.is_null() {
            DeleteObject(ii.hbmMask);
        }
        if did_init {
            CoUninitialize();
        }
        png
    }
}

/// Worker spawned by `TVPowerPcService` inside the active console session as LocalSystem.
/// Attaches to `OpenInputDesktop` (Default OR Winlogon for Login Screen & UAC prompts).
pub fn run_input_agent(port: u16, cli_secret: Option<&str>) {
    let mut secret_owned = match cli_secret {
        Some(s) if !s.is_empty() => s.to_string(),
        _ => match std::fs::read_to_string(super::service::service_agent_key_path()) {
            Ok(s) => s.trim().to_string(),
            Err(_) => return,
        },
    };
    if secret_owned.is_empty() {
        return;
    }
    unsafe {
        SetPriorityClass(GetCurrentProcess(), 0x0000_0080); // HIGH_PRIORITY_CLASS
    }
    let injector = WinDirectInjector::new(true);
    let mut stream = match TcpStream::connect(("127.0.0.1", port)) {
        Ok(s) => s,
        Err(_) => {
            unsafe { crate::crypto::zeroize_bytes(secret_owned.as_bytes_mut()) };
            return;
        }
    };
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_millis(500)));
    let auth_res = write_frame(&mut stream, 0xFE, secret_owned.as_bytes());
    unsafe { crate::crypto::zeroize_bytes(secret_owned.as_bytes_mut()) };
    if auth_res.is_err() {
        return;
    }
    let mut last_led: Option<u8> = None;
    let push_agent_leds = |stream: &mut TcpStream, injector: &WinDirectInjector, last: &mut Option<u8>| -> bool {
        if let Some(m) = injector.lock_led_mask() {
            if *last != Some(m) {
                *last = Some(m);
                if write_frame(stream, OP_LED_STATE, &[m]).is_err() {
                    return false;
                }
            }
        }
        true
    };
    let _ = push_agent_leds(&mut stream, &injector, &mut last_led);
    trim_working_set();
    let mut frame_reader = crate::protocol::FrameReader::new();
    loop {
        match frame_reader.next_frame(&mut stream) {
            Ok(Some((op, payload))) => {
                if let Some(ev) = decode_input_event(op, &payload) {
                    let is_lock_key = matches!(
                        ev,
                        InputEvent::KeyTap { hid_code: 0x39 | 0x47 | 0x53, .. }
                    );
                    let is_release = matches!(ev, InputEvent::ReleaseAll);
                    injector.inject(&ev);
                    if is_lock_key {
                        thread::sleep(Duration::from_millis(20));
                        if !push_agent_leds(&mut stream, &injector, &mut last_led) {
                            break;
                        }
                    }
                    if is_release {
                        trim_working_set();
                    }
                }
            }
            Ok(None) => {
                if !push_agent_leds(&mut stream, &injector, &mut last_led) {
                    break;
                }
            }
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut =>
            {
                if !push_agent_leds(&mut stream, &injector, &mut last_led) {
                    break;
                }
            }
            Err(_) => break,
        }
    }
    injector.inject(&InputEvent::ReleaseAll);
}


#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn session_agent_backend_encodes_mouse_move_without_panicking() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let client = TcpStream::connect(addr).unwrap();
        let (mut server, _) = listener.accept().unwrap();
        let _ = server.set_read_timeout(Some(Duration::from_secs(2)));

        let backend = SessionAgentBackend {
            conn: Mutex::new(Some(client)),
            led_mask: Arc::new(AtomicU8::new(0)),
            gamepad: WinGamepad::new(),
        };
        let ev = InputEvent::MouseMove {
            dx: 42,
            dy: -17,
            wheel: -1,
            pan: 3,
        };
        backend.inject(&ev);

        let (op, payload) = read_frame(&mut server).unwrap();
        assert_eq!(decode_input_event(op, &payload), Some(ev));
    }

    #[test]
    fn function_keys_use_hardware_scancodes() {
        let expected_scans: &[(u8, u16)] = &[
            (0x3A, 0x3B), // F1
            (0x3B, 0x3C), // F2
            (0x3C, 0x3D), // F3
            (0x3D, 0x3E), // F4
            (0x3E, 0x3F), // F5
            (0x3F, 0x40), // F6
            (0x40, 0x41), // F7
            (0x41, 0x42), // F8
            (0x42, 0x43), // F9
            (0x43, 0x44), // F10
            (0x44, 0x57), // F11
            (0x45, 0x58), // F12
        ];
        for &(hid, expected_scan) in expected_scans {
            let down = hid_key_input(hid, false).expect("F-key must map");
            let up = hid_key_input(hid, true).expect("F-key must map");
            unsafe {
                assert_eq!(down.u.ki.wVk, 0, "F-key down should synthesize via scancode");
                assert_eq!(down.u.ki.wScan, expected_scan);
                assert_eq!(down.u.ki.dwFlags, KEYEVENTF_SCANCODE);
                assert_eq!(up.u.ki.wVk, 0);
                assert_eq!(up.u.ki.wScan, expected_scan);
                assert_eq!(up.u.ki.dwFlags, KEYEVENTF_SCANCODE | KEYEVENTF_KEYUP);
            }
        }
    }

    #[test]
    fn extended_keys_and_modifiers_emit_correct_flags() {
        // Up Arrow (HID 0x52 -> scan 0x48, extended)
        let ev_up = hid_key_input(0x52, false).unwrap();
        unsafe {
            assert_eq!(ev_up.u.ki.wVk, 0);
            assert_eq!(ev_up.u.ki.wScan, 0x48);
            assert_eq!(ev_up.u.ki.dwFlags, KEYEVENTF_SCANCODE | KEYEVENTF_EXTENDEDKEY);
        }

        // Right Shift must NOT carry KEYEVENTF_EXTENDEDKEY (PS/2 Set-1 make code is 0x36)
        let mut rshift = Vec::new();
        push_mod_inputs(&mut rshift, MOD_RIGHT_SHIFT, true);
        assert_eq!(rshift.len(), 1);
        unsafe {
            assert_eq!(rshift[0].u.ki.wVk, 0);
            assert_eq!(rshift[0].u.ki.wScan, 0x36);
            assert_eq!(rshift[0].u.ki.dwFlags, KEYEVENTF_SCANCODE);
        }

        // Left Control -> scan 0x1D without extended flag
        let mut lctrl = Vec::new();
        push_mod_inputs(&mut lctrl, MOD_LEFT_CTRL, true);
        unsafe {
            assert_eq!(lctrl[0].u.ki.wVk, 0);
            assert_eq!(lctrl[0].u.ki.wScan, 0x1D);
            assert_eq!(lctrl[0].u.ki.dwFlags, KEYEVENTF_SCANCODE);
        }

        // Pause (HID 0x48) and PrintScreen (HID 0x46) fall back to virtual-key mode
        let pause = hid_key_input(0x48, false).unwrap();
        let prtsc = hid_key_input(0x46, false).unwrap();
        unsafe {
            assert_eq!(pause.u.ki.wVk, 0x13);
            assert_eq!(pause.u.ki.dwFlags & KEYEVENTF_SCANCODE, 0);
            assert_eq!(prtsc.u.ki.wVk, 0x2C);
            assert_eq!(prtsc.u.ki.dwFlags & KEYEVENTF_SCANCODE, 0);
        }
    }
}

