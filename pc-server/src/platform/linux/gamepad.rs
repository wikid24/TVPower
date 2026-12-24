//! Zero-dependency native virtual Xbox 360 gamepad backend for Linux via `/dev/uinput`.
//!
//! Lazily registers an Xbox 360 Wired Controller (`VID 0x045E`, `PID 0x028E`) only while
//! Gamepad Mode is active, and destroys it immediately on exit or disconnect.

use crate::protocol::{
    GamepadReport, GAMEPAD_STATUS_DRIVER_MISSING, GAMEPAD_STATUS_INACTIVE,
    GAMEPAD_STATUS_NATIVE_ACTIVE,
};
use std::ffi::{c_int, c_long, c_ulong};
use std::fs::{File, OpenOptions};
use std::io::Write;
use std::os::unix::io::AsRawFd;
use std::sync::Mutex;

extern "C" {
    fn ioctl(fd: c_int, request: c_ulong, ...) -> c_int;
}

const EV_SYN: u16 = 0x00;
const EV_KEY: u16 = 0x01;
const EV_ABS: u16 = 0x03;
const SYN_REPORT: u16 = 0x00;

const UI_DEV_CREATE: c_ulong = 0x5501;
const UI_DEV_DESTROY: c_ulong = 0x5502;
const UI_SET_EVBIT: c_ulong = 0x4004_5564;
const UI_SET_KEYBIT: c_ulong = 0x4004_5565;
const UI_SET_ABSBIT: c_ulong = 0x4004_5567;
const UI_DEV_SETUP: c_ulong = 0x405C_5503;
const UI_ABS_SETUP: c_ulong = 0x401C_5504;

// Linux gamepad button codes (Xbox 360 standard mapping)
const BTN_SOUTH: u16 = 0x130;  // A
const BTN_EAST: u16 = 0x131;   // B
const BTN_NORTH: u16 = 0x133;  // Y
const BTN_WEST: u16 = 0x134;   // X
const BTN_TL: u16 = 0x136;     // LB
const BTN_TR: u16 = 0x137;     // RB
const BTN_SELECT: u16 = 0x13A; // Back
const BTN_START: u16 = 0x13B;  // Start
const BTN_MODE: u16 = 0x13C;   // Guide
const BTN_THUMBL: u16 = 0x13D; // L3
const BTN_THUMBR: u16 = 0x13E; // R3

// Linux gamepad axis codes
const ABS_X: u16 = 0x00;
const ABS_Y: u16 = 0x01;
const ABS_Z: u16 = 0x02;     // LT
const ABS_RX: u16 = 0x03;
const ABS_RY: u16 = 0x04;
const ABS_RZ: u16 = 0x05;    // RT
const ABS_HAT0X: u16 = 0x10; // D-Pad X
const ABS_HAT0Y: u16 = 0x11; // D-Pad Y

// XInput wButtons bitmask
const XINPUT_DPAD_UP: u16 = 0x0001;
const XINPUT_DPAD_DOWN: u16 = 0x0002;
const XINPUT_DPAD_LEFT: u16 = 0x0004;
const XINPUT_DPAD_RIGHT: u16 = 0x0008;
const XINPUT_START: u16 = 0x0010;
const XINPUT_BACK: u16 = 0x0020;
const XINPUT_LEFT_THUMB: u16 = 0x0040;
const XINPUT_RIGHT_THUMB: u16 = 0x0080;
const XINPUT_LEFT_SHOULDER: u16 = 0x0100;
const XINPUT_RIGHT_SHOULDER: u16 = 0x0200;
const XINPUT_GUIDE: u16 = 0x0400;
const XINPUT_A: u16 = 0x1000;
const XINPUT_B: u16 = 0x2000;
const XINPUT_X: u16 = 0x4000;
const XINPUT_Y: u16 = 0x8000;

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

#[repr(C)]
struct InputAbsInfo {
    value: i32,
    minimum: i32,
    maximum: i32,
    fuzz: i32,
    flat: i32,
    resolution: i32,
}

#[repr(C)]
struct UinputAbsSetup {
    code: u16,
    _pad: u16,
    absinfo: InputAbsInfo,
}

struct ActiveUinputPad {
    file: File,
}

impl ActiveUinputPad {
    fn open() -> std::io::Result<Self> {
        let file = OpenOptions::new().read(true).write(true).open("/dev/uinput")?;
        let fd = file.as_raw_fd();
        unsafe {
            if ioctl(fd, UI_SET_EVBIT, EV_KEY as c_int) < 0
                || ioctl(fd, UI_SET_EVBIT, EV_ABS as c_int) < 0
                || ioctl(fd, UI_SET_EVBIT, EV_SYN as c_int) < 0
            {
                return Err(std::io::Error::last_os_error());
            }
            for btn in [
                BTN_SOUTH, BTN_EAST, BTN_NORTH, BTN_WEST, BTN_TL, BTN_TR, BTN_SELECT, BTN_START,
                BTN_MODE, BTN_THUMBL, BTN_THUMBR,
            ] {
                ioctl(fd, UI_SET_KEYBIT, btn as c_int);
            }
            let axes = [
                (ABS_X, -32768, 32767, 16, 128),
                (ABS_Y, -32768, 32767, 16, 128),
                (ABS_RX, -32768, 32767, 16, 128),
                (ABS_RY, -32768, 32767, 16, 128),
                (ABS_Z, 0, 255, 0, 0),
                (ABS_RZ, 0, 255, 0, 0),
                (ABS_HAT0X, -1, 1, 0, 0),
                (ABS_HAT0Y, -1, 1, 0, 0),
            ];
            for (code, min, max, fuzz, flat) in axes {
                ioctl(fd, UI_SET_ABSBIT, code as c_int);
                let abs_setup = UinputAbsSetup {
                    code,
                    _pad: 0,
                    absinfo: InputAbsInfo {
                        value: 0,
                        minimum: min,
                        maximum: max,
                        fuzz,
                        flat,
                        resolution: 0,
                    },
                };
                if ioctl(fd, UI_ABS_SETUP, &abs_setup as *const UinputAbsSetup) < 0 {
                    return Err(std::io::Error::last_os_error());
                }
            }
            let mut setup = UinputSetup {
                id: InputId {
                    bustype: 0x03, // BUS_USB
                    vendor: 0x045E,
                    product: 0x028E,
                    version: 0x0114,
                },
                name: [0u8; 80],
                ff_effects_max: 0,
            };
            let label = b"Microsoft X-Box 360 pad";
            setup.name[..label.len()].copy_from_slice(label);
            if ioctl(fd, UI_DEV_SETUP, &setup as *const UinputSetup) < 0 {
                return Err(std::io::Error::last_os_error());
            }
            if ioctl(fd, UI_DEV_CREATE) < 0 {
                return Err(std::io::Error::last_os_error());
            }
        }
        Ok(Self { file })
    }

    fn submit(&mut self, r: &GamepadReport) {
        let ev = |ev_type: u16, code: u16, value: i32| LinuxInputEvent {
            time: TimeVal {
                tv_sec: 0,
                tv_usec: 0,
            },
            ev_type,
            code,
            value,
        };
        let b = r.buttons;
        let hat_x = if (b & XINPUT_DPAD_RIGHT) != 0 {
            1
        } else if (b & XINPUT_DPAD_LEFT) != 0 {
            -1
        } else {
            0
        };
        let hat_y = if (b & XINPUT_DPAD_DOWN) != 0 {
            1
        } else if (b & XINPUT_DPAD_UP) != 0 {
            -1
        } else {
            0
        };
        // Linux evdev Y axes are negative-up; XInput Y axes are positive-up.
        let ly = (-(r.ly as i32)).clamp(-32768, 32767);
        let ry = (-(r.ry as i32)).clamp(-32768, 32767);

        let batch = [
            ev(EV_KEY, BTN_SOUTH, ((b & XINPUT_A) != 0) as i32),
            ev(EV_KEY, BTN_EAST, ((b & XINPUT_B) != 0) as i32),
            ev(EV_KEY, BTN_WEST, ((b & XINPUT_X) != 0) as i32),
            ev(EV_KEY, BTN_NORTH, ((b & XINPUT_Y) != 0) as i32),
            ev(EV_KEY, BTN_TL, ((b & XINPUT_LEFT_SHOULDER) != 0) as i32),
            ev(EV_KEY, BTN_TR, ((b & XINPUT_RIGHT_SHOULDER) != 0) as i32),
            ev(EV_KEY, BTN_SELECT, ((b & XINPUT_BACK) != 0) as i32),
            ev(EV_KEY, BTN_START, ((b & XINPUT_START) != 0) as i32),
            ev(EV_KEY, BTN_MODE, ((b & XINPUT_GUIDE) != 0) as i32),
            ev(EV_KEY, BTN_THUMBL, ((b & XINPUT_LEFT_THUMB) != 0) as i32),
            ev(EV_KEY, BTN_THUMBR, ((b & XINPUT_RIGHT_THUMB) != 0) as i32),
            ev(EV_ABS, ABS_X, r.lx as i32),
            ev(EV_ABS, ABS_Y, ly),
            ev(EV_ABS, ABS_RX, r.rx as i32),
            ev(EV_ABS, ABS_RY, ry),
            ev(EV_ABS, ABS_Z, r.lt as i32),
            ev(EV_ABS, ABS_RZ, r.rt as i32),
            ev(EV_ABS, ABS_HAT0X, hat_x),
            ev(EV_ABS, ABS_HAT0Y, hat_y),
            ev(EV_SYN, SYN_REPORT, 0),
        ];
        let bytes = unsafe {
            std::slice::from_raw_parts(
                batch.as_ptr() as *const u8,
                std::mem::size_of_val(&batch),
            )
        };
        let _ = self.file.write_all(bytes);
    }
}

impl Drop for ActiveUinputPad {
    fn drop(&mut self) {
        self.submit(&GamepadReport::default());
        unsafe {
            ioctl(self.file.as_raw_fd(), UI_DEV_DESTROY);
        }
    }
}

pub struct LinuxGamepad {
    active: Mutex<Option<ActiveUinputPad>>,
}

impl LinuxGamepad {
    pub fn new() -> Self {
        Self {
            active: Mutex::new(None),
        }
    }

    pub fn is_uinput_available() -> bool {
        OpenOptions::new().read(true).write(true).open("/dev/uinput").is_ok()
    }

    pub fn set_enabled(&self, enabled: bool) -> u8 {
        let mut guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        if !enabled {
            *guard = None;
            return GAMEPAD_STATUS_INACTIVE;
        }
        if guard.is_some() {
            return GAMEPAD_STATUS_NATIVE_ACTIVE;
        }
        match ActiveUinputPad::open() {
            Ok(pad) => {
                *guard = Some(pad);
                GAMEPAD_STATUS_NATIVE_ACTIVE
            }
            Err(_) => GAMEPAD_STATUS_DRIVER_MISSING,
        }
    }

    pub fn submit_report(&self, r: &GamepadReport) {
        let mut guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref mut pad) = *guard {
            pad.submit(r);
        }
    }
}
