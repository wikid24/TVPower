//! Zero-dependency virtual Xbox 360 gamepad backend for Windows via raw ViGEmBus IOCTLs.
//!
//! If the user has Nefarius ViGEmBus installed, TV Power lazily plugs in a genuine XInput
//! Xbox 360 controller only while Gamepad Mode is open and cleanly unplugs it on exit or
//! disconnect. When ViGEmBus is not installed, `is_driver_available()` returns `false` and
//! the Android app seamlessly runs in zero-driver Keyboard + Mouse Gamepad Mode.

#![allow(non_snake_case, non_camel_case_types, clippy::upper_case_acronyms)]

use super::ffi::{
    to_wide, BOOL, CloseHandle, HANDLE, HKEY, HKEY_LOCAL_MACHINE, KEY_QUERY_VALUE, RegCloseKey,
    RegOpenKeyExW,
};
use crate::protocol::{
    GamepadReport, GAMEPAD_STATUS_DRIVER_MISSING, GAMEPAD_STATUS_INACTIVE,
    GAMEPAD_STATUS_NATIVE_ACTIVE,
};
use core::ffi::c_void;
use std::ptr::{null, null_mut};
use std::sync::Mutex;

const INVALID_HANDLE_VALUE: HANDLE = (-1isize) as HANDLE;
const GENERIC_READ: u32 = 0x8000_0000;
const GENERIC_WRITE: u32 = 0x4000_0000;
const FILE_SHARE_READ: u32 = 0x0000_0001;
const FILE_SHARE_WRITE: u32 = 0x0000_0002;
const OPEN_EXISTING: u32 = 3;
const FILE_ATTRIBUTE_NORMAL: u32 = 0x0000_0080;
const DIGCF_PRESENT: u32 = 0x0000_0002;
const DIGCF_DEVICEINTERFACE: u32 = 0x0000_0010;

// ViGEmBus CTL_CODE(FILE_DEVICE_BUS_EXTENDER=0x2A, fn, METHOD_BUFFERED=0, FILE_WRITE_ACCESS=2)
const IOCTL_VIGEM_PLUGIN_TARGET: u32 = 0x002A_A004;
const IOCTL_VIGEM_UNPLUG_TARGET: u32 = 0x002A_A008;
const IOCTL_VIGEM_CHECK_VERSION: u32 = 0x002A_A00C;
const IOCTL_VIGEM_WAIT_DEVICE_READY: u32 = 0x002A_A010;
const IOCTL_XUSB_SUBMIT_REPORT: u32 = 0x002A_A808;

const VIGEM_COMMON_VERSION: u32 = 0x0001;
const TARGET_XBOX360_WIRED: u32 = 0;
const XBOX360_VID: u16 = 0x045E;
const XBOX360_PID: u16 = 0x028E;

#[repr(C)]
#[derive(Clone, Copy)]
struct GUID {
    data1: u32,
    data2: u16,
    data3: u16,
    data4: [u8; 8],
}

// {96E42B22-F5E9-42F8-B043-ED0F932F014F}
const GUID_DEVINTERFACE_BUSENUM_VIGEM: GUID = GUID {
    data1: 0x96E4_2B22,
    data2: 0xF5E9,
    data3: 0x42F8,
    data4: [0xB0, 0x43, 0xED, 0x0F, 0x93, 0x2F, 0x01, 0x4F],
};

#[repr(C)]
struct SP_DEVICE_INTERFACE_DATA {
    cbSize: u32,
    InterfaceClassGuid: GUID,
    Flags: u32,
    Reserved: usize,
}

#[repr(C)]
struct VIGEM_CHECK_VERSION {
    Size: u32,
    Version: u32,
}

#[repr(C)]
struct VIGEM_PLUGIN_TARGET {
    Size: u32,
    SerialNo: u32,
    TargetType: u32,
    VendorId: u16,
    ProductId: u16,
}

#[repr(C)]
struct VIGEM_UNPLUG_TARGET {
    Size: u32,
    SerialNo: u32,
}

#[repr(C)]
struct VIGEM_WAIT_DEVICE_READY {
    Size: u32,
    SerialNo: u32,
}

#[repr(C)]
struct XUSB_SUBMIT_REPORT {
    Size: u32,
    SerialNo: u32,
    wButtons: u16,
    bLeftTrigger: u8,
    bRightTrigger: u8,
    sThumbLX: i16,
    sThumbLY: i16,
    sThumbRX: i16,
    sThumbRY: i16,
}

#[link(name = "kernel32")]
extern "system" {
    fn LoadLibraryW(lpLibFileName: *const u16) -> *mut c_void;
    fn FreeLibrary(hLibModule: *mut c_void) -> BOOL;
    fn GetProcAddress(hModule: *mut c_void, lpProcName: *const u8) -> *mut c_void;
    fn CreateFileW(
        lpFileName: *const u16,
        dwDesiredAccess: u32,
        dwShareMode: u32,
        lpSecurityAttributes: *const c_void,
        dwCreationDisposition: u32,
        dwFlagsAndAttributes: u32,
        hTemplateFile: HANDLE,
    ) -> HANDLE;
    fn DeviceIoControl(
        hDevice: HANDLE,
        dwIoControlCode: u32,
        lpInBuffer: *const c_void,
        nInBufferSize: u32,
        lpOutBuffer: *mut c_void,
        nOutBufferSize: u32,
        lpBytesReturned: *mut u32,
        lpOverlapped: *mut c_void,
    ) -> BOOL;
}

type SetupDiGetClassDevsWFn =
    unsafe extern "system" fn(*const GUID, *const u16, *mut c_void, u32) -> HANDLE;
type SetupDiEnumDeviceInterfacesFn = unsafe extern "system" fn(
    HANDLE,
    *mut c_void,
    *const GUID,
    u32,
    *mut SP_DEVICE_INTERFACE_DATA,
) -> BOOL;
type SetupDiGetDeviceInterfaceDetailWFn = unsafe extern "system" fn(
    HANDLE,
    *mut SP_DEVICE_INTERFACE_DATA,
    *mut u8,
    u32,
    *mut u32,
    *mut c_void,
) -> BOOL;
type SetupDiDestroyDeviceInfoListFn = unsafe extern "system" fn(HANDLE) -> BOOL;

fn find_vigem_device_path() -> Option<Vec<u16>> {
    unsafe {
        let dll = to_wide(&super::ffi::system32_exe("setupapi.dll").to_string_lossy());
        let h = LoadLibraryW(dll.as_ptr());
        if h.is_null() {
            return None;
        }
        let p_get = GetProcAddress(h, c"SetupDiGetClassDevsW".as_ptr().cast::<u8>());
        let p_enum = GetProcAddress(h, c"SetupDiEnumDeviceInterfaces".as_ptr().cast::<u8>());
        let p_detail = GetProcAddress(h, c"SetupDiGetDeviceInterfaceDetailW".as_ptr().cast::<u8>());
        let p_destroy = GetProcAddress(h, c"SetupDiDestroyDeviceInfoList".as_ptr().cast::<u8>());
        if p_get.is_null() || p_enum.is_null() || p_detail.is_null() || p_destroy.is_null() {
            FreeLibrary(h);
            return None;
        }
        let get_devs: SetupDiGetClassDevsWFn = core::mem::transmute(p_get);
        let enum_ifaces: SetupDiEnumDeviceInterfacesFn = core::mem::transmute(p_enum);
        let get_detail: SetupDiGetDeviceInterfaceDetailWFn = core::mem::transmute(p_detail);
        let destroy_list: SetupDiDestroyDeviceInfoListFn = core::mem::transmute(p_destroy);

        let dev_info = get_devs(
            &GUID_DEVINTERFACE_BUSENUM_VIGEM,
            null(),
            null_mut(),
            DIGCF_PRESENT | DIGCF_DEVICEINTERFACE,
        );
        if dev_info.is_null() || dev_info == INVALID_HANDLE_VALUE {
            FreeLibrary(h);
            return None;
        }

        let mut iface: SP_DEVICE_INTERFACE_DATA = core::mem::zeroed();
        iface.cbSize = core::mem::size_of::<SP_DEVICE_INTERFACE_DATA>() as u32;
        let mut result_path: Option<Vec<u16>> = None;

        if enum_ifaces(
            dev_info,
            null_mut(),
            &GUID_DEVINTERFACE_BUSENUM_VIGEM,
            0,
            &mut iface,
        ) != 0
        {
            let mut req_size: u32 = 0;
            get_detail(dev_info, &mut iface, null_mut(), 0, &mut req_size, null_mut());
            if req_size > 4 && req_size < 4096 {
                // Allocate as Vec<u32> so SP_DEVICE_INTERFACE_DETAIL_DATA_W is properly 4-byte aligned.
                let words = (req_size as usize).div_ceil(4);
                let mut buf_words = vec![0u32; words];
                // SP_DEVICE_INTERFACE_DETAIL_DATA_W.cbSize is 8 on 64-bit, 6 on 32-bit
                let cb_size: u32 = if core::mem::size_of::<usize>() == 8 { 8 } else { 6 };
                buf_words[0] = cb_size;
                if get_detail(
                    dev_info,
                    &mut iface,
                    buf_words.as_mut_ptr() as *mut u8,
                    req_size,
                    null_mut(),
                    null_mut(),
                ) != 0
                {
                    let byte_len = (req_size as usize).saturating_sub(4);
                    let byte_slice = core::slice::from_raw_parts(
                        (buf_words.as_ptr() as *const u8).add(4),
                        byte_len,
                    );
                    let mut wide = Vec::with_capacity(byte_slice.len() / 2 + 1);
                    for chunk in byte_slice.as_chunks::<2>().0 {
                        let u = u16::from_ne_bytes(*chunk);
                        wide.push(u);
                        if u == 0 {
                            break;
                        }
                    }
                    if wide.last().copied() != Some(0) {
                        wide.push(0);
                    }
                    if wide.len() > 1 {
                        result_path = Some(wide);
                    }
                }
            }
        }
        destroy_list(dev_info);
        FreeLibrary(h);
        result_path
    }
}

unsafe fn ioctl_in<T>(handle: HANDLE, code: u32, payload: &T) -> bool {
    let mut returned: u32 = 0;
    DeviceIoControl(
        handle,
        code,
        (payload as *const T) as *const c_void,
        core::mem::size_of::<T>() as u32,
        null_mut(),
        0,
        &mut returned,
        null_mut(),
    ) != 0
}

struct ActivePad {
    handle: HANDLE,
    serial: u32,
}

unsafe impl Send for ActivePad {}

impl Drop for ActivePad {
    fn drop(&mut self) {
        unsafe {
            let neutral = XUSB_SUBMIT_REPORT {
                Size: core::mem::size_of::<XUSB_SUBMIT_REPORT>() as u32,
                SerialNo: self.serial,
                wButtons: 0,
                bLeftTrigger: 0,
                bRightTrigger: 0,
                sThumbLX: 0,
                sThumbLY: 0,
                sThumbRX: 0,
                sThumbRY: 0,
            };
            let _ = ioctl_in(self.handle, IOCTL_XUSB_SUBMIT_REPORT, &neutral);
            let unplug = VIGEM_UNPLUG_TARGET {
                Size: core::mem::size_of::<VIGEM_UNPLUG_TARGET>() as u32,
                SerialNo: self.serial,
            };
            let _ = ioctl_in(self.handle, IOCTL_VIGEM_UNPLUG_TARGET, &unplug);
            CloseHandle(self.handle);
        }
    }
}

pub struct WinGamepad {
    active: Mutex<Option<ActivePad>>,
}

impl WinGamepad {
    pub fn new() -> Self {
        Self {
            active: Mutex::new(None),
        }
    }

    /// Zero-RAM driver presence check via Windows Registry (avoids loading `setupapi.dll`
    /// during auth or tray menu open; `setupapi.dll` is only loaded lazily on `set_enabled(true)`).
    pub fn is_driver_available() -> bool {
        let subkey = to_wide(r"SYSTEM\CurrentControlSet\Services\ViGEmBus");
        let mut hkey: HKEY = null_mut();
        unsafe {
            if RegOpenKeyExW(HKEY_LOCAL_MACHINE, subkey.as_ptr(), 0, KEY_QUERY_VALUE, &mut hkey)
                == 0
                && !hkey.is_null()
            {
                RegCloseKey(hkey);
                true
            } else {
                false
            }
        }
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
        let Some(path) = find_vigem_device_path() else {
            return GAMEPAD_STATUS_DRIVER_MISSING;
        };
        unsafe {
            let handle = CreateFileW(
                path.as_ptr(),
                GENERIC_READ | GENERIC_WRITE,
                FILE_SHARE_READ | FILE_SHARE_WRITE,
                null(),
                OPEN_EXISTING,
                FILE_ATTRIBUTE_NORMAL,
                null_mut(),
            );
            if handle.is_null() || handle == INVALID_HANDLE_VALUE {
                return GAMEPAD_STATUS_DRIVER_MISSING;
            }
            let ver = VIGEM_CHECK_VERSION {
                Size: core::mem::size_of::<VIGEM_CHECK_VERSION>() as u32,
                Version: VIGEM_COMMON_VERSION,
            };
            if !ioctl_in(handle, IOCTL_VIGEM_CHECK_VERSION, &ver) {
                CloseHandle(handle);
                return GAMEPAD_STATUS_DRIVER_MISSING;
            }
            for serial in 1u32..=8u32 {
                let plugin = VIGEM_PLUGIN_TARGET {
                    Size: core::mem::size_of::<VIGEM_PLUGIN_TARGET>() as u32,
                    SerialNo: serial,
                    TargetType: TARGET_XBOX360_WIRED,
                    VendorId: XBOX360_VID,
                    ProductId: XBOX360_PID,
                };
                if ioctl_in(handle, IOCTL_VIGEM_PLUGIN_TARGET, &plugin) {
                    let ready = VIGEM_WAIT_DEVICE_READY {
                        Size: core::mem::size_of::<VIGEM_WAIT_DEVICE_READY>() as u32,
                        SerialNo: serial,
                    };
                    let _ = ioctl_in(handle, IOCTL_VIGEM_WAIT_DEVICE_READY, &ready);
                    *guard = Some(ActivePad { handle, serial });
                    return GAMEPAD_STATUS_NATIVE_ACTIVE;
                }
            }
            CloseHandle(handle);
            GAMEPAD_STATUS_DRIVER_MISSING
        }
    }

    pub fn submit_report(&self, r: &GamepadReport) {
        let guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref pad) = *guard else {
            return;
        };
        let req = XUSB_SUBMIT_REPORT {
            Size: core::mem::size_of::<XUSB_SUBMIT_REPORT>() as u32,
            SerialNo: pad.serial,
            wButtons: r.buttons,
            bLeftTrigger: r.lt,
            bRightTrigger: r.rt,
            sThumbLX: r.lx,
            sThumbLY: r.ly,
            sThumbRX: r.rx,
            sThumbRY: r.ry,
        };
        unsafe {
            let _ = ioctl_in(pad.handle, IOCTL_XUSB_SUBMIT_REPORT, &req);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vigem_struct_sizes_match_driver_abi() {
        assert_eq!(core::mem::size_of::<VIGEM_CHECK_VERSION>(), 8);
        assert_eq!(core::mem::size_of::<VIGEM_PLUGIN_TARGET>(), 16);
        assert_eq!(core::mem::size_of::<VIGEM_UNPLUG_TARGET>(), 8);
        assert_eq!(core::mem::size_of::<XUSB_SUBMIT_REPORT>(), 20);
    }
}
