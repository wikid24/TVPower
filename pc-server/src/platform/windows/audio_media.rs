//! Zero-dependency Windows Core Audio (output switching + volume/mute) and
//! WinRT Global System Media Transport Controls ("Now Playing") backend.

#![allow(non_snake_case, non_camel_case_types)]

use super::ffi::*;
use crate::protocol::{AUDIO_MUTE_KEEP, AUDIO_MUTE_SET, AUDIO_MUTE_TOGGLE, AUDIO_MUTE_UNSET};
use core::ffi::c_void;
use std::cell::Cell;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant};

/// Fresh Now Playing JSON pushed from the Session-1 desktop user tray app to the Session-0
/// Windows Service over localhost IPC (WinRT GSMTC is per-user-session and unavailable in Session 0).
static SERVICE_NOW_PLAYING: Mutex<Option<(String, Instant)>> = Mutex::new(None);
static MEDIA_HINT_GEN: AtomicU64 = AtomicU64::new(0);

pub fn bump_media_hint() {
    MEDIA_HINT_GEN.fetch_add(1, Ordering::Relaxed);
    super::service::wake_tray_poller();
}

pub fn media_hint_gen() -> u64 {
    MEDIA_HINT_GEN.load(Ordering::Relaxed)
}

pub fn update_service_now_playing(json: &str) {
    let trimmed = json.trim();
    if !trimmed.starts_with('{') || !trimmed.ends_with('}') || trimmed.len() > 900 {
        return;
    }
    let mut guard = SERVICE_NOW_PLAYING.lock().unwrap_or_else(|e| e.into_inner());
    *guard = Some((trimmed.to_string(), Instant::now()));
}

pub fn get_fresh_service_now_playing() -> Option<String> {
    let guard = SERVICE_NOW_PLAYING.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .as_ref()
        .filter(|(_, ts)| ts.elapsed() < Duration::from_secs(16))
        .map(|(json, _)| json.clone())
}

const CLSCTX_ALL: u32 = 0x17;
const COINIT_MULTITHREADED: u32 = 0x0;
const E_RENDER: u32 = 0;
const DEVICE_STATE_ACTIVE: u32 = 0x0000_0001;
const E_CONSOLE: u32 = 0;
const E_MULTIMEDIA: u32 = 1;
const E_COMMUNICATIONS: u32 = 2;
const STGM_READ: u32 = 0;
const VT_LPWSTR: u16 = 31;

#[repr(C)]
#[derive(Clone, Copy)]
struct GUID {
    data1: u32,
    data2: u16,
    data3: u16,
    data4: [u8; 8],
}

#[repr(C)]
#[derive(Clone, Copy)]
struct PROPERTYKEY {
    fmtid: GUID,
    pid: u32,
}

#[repr(C)]
struct PROPVARIANT {
    vt: u16,
    wReserved1: u16,
    wReserved2: u16,
    wReserved3: u16,
    val: *mut u16,
    pad: usize,
}

const CLSID_MM_DEVICE_ENUMERATOR: GUID = GUID {
    data1: 0xBCDE0395,
    data2: 0xE52F,
    data3: 0x467C,
    data4: [0x8E, 0x3D, 0xC4, 0x57, 0x92, 0x91, 0x69, 0x2E],
};

const IID_IMM_DEVICE_ENUMERATOR: GUID = GUID {
    data1: 0xA95664D2,
    data2: 0x9614,
    data3: 0x4F35,
    data4: [0xA7, 0x46, 0xDE, 0x8D, 0xB6, 0x36, 0x17, 0xE6],
};

const IID_IAUDIO_ENDPOINT_VOLUME: GUID = GUID {
    data1: 0x5CDF2C82,
    data2: 0x841E,
    data3: 0x4546,
    data4: [0x97, 0x22, 0x0C, 0xF7, 0x40, 0x78, 0x22, 0x9A],
};

const CLSID_POLICY_CONFIG_CLIENT: GUID = GUID {
    data1: 0x870AF99C,
    data2: 0x171D,
    data3: 0x4F9E,
    data4: [0xAF, 0x0D, 0xE6, 0x3D, 0xF4, 0x0C, 0x2B, 0xC9],
};

const IID_IPOLICY_CONFIG: GUID = GUID {
    data1: 0xF8679F50,
    data2: 0x850A,
    data3: 0x41CF,
    data4: [0x9C, 0x72, 0x43, 0x0F, 0x29, 0x02, 0x90, 0xC8],
};

const PKEY_DEVICE_FRIENDLY_NAME: PROPERTYKEY = PROPERTYKEY {
    fmtid: GUID {
        data1: 0xA45C254E,
        data2: 0xDF1C,
        data3: 0x4EFD,
        data4: [0x80, 0x20, 0x67, 0xD1, 0x46, 0xA8, 0x50, 0xE0],
    },
    pid: 14,
};

const IID_IASYNC_INFO: GUID = GUID {
    data1: 0x00000036,
    data2: 0x0000,
    data3: 0x0000,
    data4: [0xC0, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x46],
};

const IID_GSMTC_MANAGER_STATICS: GUID = GUID {
    data1: 0x2050C4EE,
    data2: 0x11A0,
    data3: 0x57DE,
    data4: [0xAE, 0xD7, 0xC9, 0x7C, 0x70, 0x33, 0x82, 0x45],
};

#[link(name = "ole32")]
extern "system" {
    fn CoCreateInstance(
        rclsid: *const GUID,
        pUnkOuter: *mut c_void,
        dwClsContext: u32,
        riid: *const GUID,
        ppv: *mut *mut c_void,
    ) -> i32;
    fn CoTaskMemFree(pv: *mut c_void);
    fn PropVariantClear(pvar: *mut PROPVARIANT) -> i32;
}

#[link(name = "kernel32")]
extern "system" {
    fn LoadLibraryW(lpLibFileName: *const u16) -> *mut c_void;
    fn GetProcAddress(hModule: *mut c_void, lpProcName: *const u8) -> *mut c_void;
}

// ── COM Helpers ──────────────────────────────────────────────────────────────

struct CachedGsmtcMgr(Cell<*mut c_void>);

impl CachedGsmtcMgr {
    const fn new() -> Self {
        Self(Cell::new(null_mut()))
    }

    fn get(&self) -> *mut c_void {
        self.0.get()
    }

    fn set(&self, ptr: *mut c_void) {
        let old = self.0.replace(ptr);
        if !old.is_null() {
            unsafe { com_release(old) };
        }
    }

    fn clear(&self) {
        self.set(null_mut());
    }
}

impl Drop for CachedGsmtcMgr {
    fn drop(&mut self) {
        self.clear();
    }
}

struct ThreadComState {
    com_initialized: Cell<bool>,
    com_needs_uninit: Cell<bool>,
    ro_initialized: Cell<bool>,
    ro_uninit: Cell<Option<RoUninitializeFn>>,
    gsmtc_mgr: CachedGsmtcMgr,
}

impl ThreadComState {
    const fn new() -> Self {
        Self {
            com_initialized: Cell::new(false),
            com_needs_uninit: Cell::new(false),
            ro_initialized: Cell::new(false),
            ro_uninit: Cell::new(None),
            gsmtc_mgr: CachedGsmtcMgr::new(),
        }
    }
}

impl Drop for ThreadComState {
    fn drop(&mut self) {
        // Release cached WinRT COM pointer BEFORE tearing down WinRT / COM apartments.
        self.gsmtc_mgr.clear();
        if let Some(ro_uninit) = self.ro_uninit.take() {
            unsafe { ro_uninit() };
        }
        if self.com_needs_uninit.replace(false) {
            unsafe { CoUninitialize() };
        }
    }
}

thread_local! {
    static THREAD_COM_STATE: ThreadComState = const { ThreadComState::new() };
}

/// Releases any per-thread cached WinRT GSMTC SessionManager COM pointer (e.g. when the last
/// phone disconnects so the tray process holds zero WinRT media references while idle).
pub fn release_cached_gsmtc_manager() {
    THREAD_COM_STATE.with(|st| st.gsmtc_mgr.clear());
}

fn ensure_thread_com_mta() {
    THREAD_COM_STATE.with(|st| {
        if !st.com_initialized.get() {
            let hr = unsafe { CoInitializeEx(null_mut(), COINIT_MULTITHREADED) };
            // Mark initialized on S_OK (0), S_FALSE (1), or RPC_E_CHANGED_MODE (-2147417850).
            // Only pair CoUninitialize on S_OK / S_FALSE per Win32 contract.
            if hr == 0 || hr == 1 {
                st.com_initialized.set(true);
                st.com_needs_uninit.set(true);
            } else if hr == -2147417850i32 {
                st.com_initialized.set(true);
            }
        }
    });
}

fn ensure_thread_winrt_mta(api: &CombaseApi) {
    THREAD_COM_STATE.with(|st| {
        if !st.ro_initialized.get() {
            let hr = unsafe { (api.ro_init)(1) };
            if hr == 0 || hr == 1 {
                st.ro_initialized.set(true);
                st.ro_uninit.set(Some(api.ro_uninit));
            } else if hr == -2147417850i32 {
                st.ro_initialized.set(true);
            }
        }
    });
}

struct ImpersonationGuard(bool);
impl ImpersonationGuard {
    fn enter_if_service() -> Self {
        if !super::service::SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
            return Self(false);
        }
        Self::enter_console_user()
    }

    fn enter_console_user() -> Self {
        unsafe {
            let sess = WTSGetActiveConsoleSessionId();
            if sess == 0xFFFF_FFFF {
                return Self(false);
            }
            let mut token: HANDLE = null_mut();
            if WTSQueryUserToken(sess, &mut token) == 0 || token.is_null() {
                return Self(false);
            }
            let ok = ImpersonateLoggedOnUser(token) != 0;
            CloseHandle(token);
            Self(ok)
        }
    }
}
impl Drop for ImpersonationGuard {
    fn drop(&mut self) {
        if self.0 {
            unsafe {
                RevertToSelf();
            }
        }
    }
}

unsafe fn com_vtable(obj: *mut c_void) -> *const *const c_void {
    *(obj as *const *const *const c_void)
}

unsafe fn com_release(obj: *mut c_void) {
    if !obj.is_null() {
        let vt = com_vtable(obj);
        let release: unsafe extern "system" fn(*mut c_void) -> u32 =
            core::mem::transmute(*vt.add(2));
        release(obj);
    }
}

unsafe fn com_query_interface(obj: *mut c_void, iid: &GUID) -> *mut c_void {
    if obj.is_null() {
        return null_mut();
    }
    let vt = com_vtable(obj);
    let qi: unsafe extern "system" fn(*mut c_void, *const GUID, *mut *mut c_void) -> i32 =
        core::mem::transmute(*vt.add(0));
    let mut out = null_mut();
    if qi(obj, iid, &mut out) >= 0 {
        out
    } else {
        null_mut()
    }
}

unsafe fn wide_ptr_to_string(ptr: *const u16) -> String {
    if ptr.is_null() {
        return String::new();
    }
    let mut len = 0usize;
    while len < 512 && *ptr.add(len) != 0 {
        len += 1;
    }
    String::from_utf16_lossy(core::slice::from_raw_parts(ptr, len))
}

// ── Audio Endpoint Helpers ───────────────────────────────────────────────────

unsafe fn get_device_id(dev: *mut c_void) -> Option<String> {
    let vt = com_vtable(dev);
    let get_id: unsafe extern "system" fn(*mut c_void, *mut *mut u16) -> i32 =
        core::mem::transmute(*vt.add(5));
    let mut ptr: *mut u16 = null_mut();
    if get_id(dev, &mut ptr) < 0 || ptr.is_null() {
        return None;
    }
    let id = wide_ptr_to_string(ptr);
    CoTaskMemFree(ptr as *mut c_void);
    if id.is_empty() { None } else { Some(id) }
}

unsafe fn get_device_friendly_name(dev: *mut c_void) -> Option<String> {
    let vt = com_vtable(dev);
    let open_props: unsafe extern "system" fn(*mut c_void, u32, *mut *mut c_void) -> i32 =
        core::mem::transmute(*vt.add(4));
    let mut store: *mut c_void = null_mut();
    if open_props(dev, STGM_READ, &mut store) < 0 || store.is_null() {
        return None;
    }
    let svt = com_vtable(store);
    let get_val: unsafe extern "system" fn(
        *mut c_void,
        *const PROPERTYKEY,
        *mut PROPVARIANT,
    ) -> i32 = core::mem::transmute(*svt.add(5));
    let mut pv: PROPVARIANT = core::mem::zeroed();
    let name = if get_val(store, &PKEY_DEVICE_FRIENDLY_NAME, &mut pv) >= 0 && pv.vt == VT_LPWSTR {
        let s = wide_ptr_to_string(pv.val);
        PropVariantClear(&mut pv);
        if s.is_empty() { None } else { Some(s) }
    } else {
        PropVariantClear(&mut pv);
        None
    };
    com_release(store);
    name
}

unsafe fn activate_endpoint_volume(dev: *mut c_void) -> *mut c_void {
    let vt = com_vtable(dev);
    let activate: unsafe extern "system" fn(
        *mut c_void,
        *const GUID,
        u32,
        *mut c_void,
        *mut *mut c_void,
    ) -> i32 = core::mem::transmute(*vt.add(3));
    let mut vol: *mut c_void = null_mut();
    if activate(dev, &IID_IAUDIO_ENDPOINT_VOLUME, CLSCTX_ALL, null_mut(), &mut vol) >= 0 {
        vol
    } else {
        null_mut()
    }
}

pub(crate) fn classify_audio_output_type(name: &str) -> &'static str {
    let lower = name.to_ascii_lowercase();
    if lower.contains("bluetooth") || lower.contains("hands-free") || lower.contains("airpods")
        || lower.contains("buds") || lower.contains("wh-1000") || lower.contains("bose")
    {
        "bt"
    } else if lower.contains("headphone") || lower.contains("headset") || lower.contains("earphone")
        || lower.contains("earbud") || lower.contains("arctis") || lower.contains("hyperx")
        || lower.contains("astro") || lower.contains("steelseries")
    {
        "headphones"
    } else if lower.contains("hdmi") || lower.contains("displayport") || lower.contains("nvidia")
        || lower.contains("amd high definition") || lower.contains("tv") || lower.contains("monitor")
        || lower.contains("lg ") || lower.contains("samsung") || lower.contains("sony")
    {
        "hdmi"
    } else if lower.contains("speaker") || lower.contains("realtek") || lower.contains("soundbar")
        || lower.contains("line out") || lower.contains("optical") || lower.contains("spdif")
    {
        "speakers"
    } else {
        "other"
    }
}

pub(crate) fn escape_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {}
            c => out.push(c),
        }
    }
    out
}

pub fn query_audio_state_json() -> Option<String> {
    let _imp = ImpersonationGuard::enter_if_service();
    ensure_thread_com_mta();

    unsafe {
        let mut enumerator: *mut c_void = null_mut();
        if CoCreateInstance(
            &CLSID_MM_DEVICE_ENUMERATOR,
            null_mut(),
            CLSCTX_ALL,
            &IID_IMM_DEVICE_ENUMERATOR,
            &mut enumerator,
        ) < 0
            || enumerator.is_null()
        {
            return None;
        }

        let evt = com_vtable(enumerator);
        let enum_endpoints: unsafe extern "system" fn(
            *mut c_void,
            u32,
            u32,
            *mut *mut c_void,
        ) -> i32 = core::mem::transmute(*evt.add(3));
        let get_default: unsafe extern "system" fn(
            *mut c_void,
            u32,
            u32,
            *mut *mut c_void,
        ) -> i32 = core::mem::transmute(*evt.add(4));

        // 1. Default endpoint ID + master volume & mute
        let mut active_id = String::new();
        let mut vol_pct: u8 = 0;
        let mut muted = false;

        let mut def_dev: *mut c_void = null_mut();
        if get_default(enumerator, E_RENDER, E_CONSOLE, &mut def_dev) >= 0 && !def_dev.is_null() {
            if let Some(id) = get_device_id(def_dev) {
                active_id = id;
            }
            let vol_if = activate_endpoint_volume(def_dev);
            if !vol_if.is_null() {
                let vvt = com_vtable(vol_if);
                let get_scalar: unsafe extern "system" fn(*mut c_void, *mut f32) -> i32 =
                    core::mem::transmute(*vvt.add(9));
                let get_mute: unsafe extern "system" fn(*mut c_void, *mut BOOL) -> i32 =
                    core::mem::transmute(*vvt.add(15));
                let mut level: f32 = 0.0;
                if get_scalar(vol_if, &mut level) >= 0 {
                    vol_pct = (level.clamp(0.0, 1.0) * 100.0).round() as u8;
                }
                let mut m: BOOL = 0;
                if get_mute(vol_if, &mut m) >= 0 {
                    muted = m != 0;
                }
                com_release(vol_if);
            }
            com_release(def_dev);
        }

        // 2. Enumerate active playback endpoints
        let mut devices: Vec<(String, String)> = Vec::new();
        let mut collection: *mut c_void = null_mut();
        if enum_endpoints(enumerator, E_RENDER, DEVICE_STATE_ACTIVE, &mut collection) >= 0
            && !collection.is_null()
        {
            let cvt = com_vtable(collection);
            let get_count: unsafe extern "system" fn(*mut c_void, *mut u32) -> i32 =
                core::mem::transmute(*cvt.add(3));
            let get_item: unsafe extern "system" fn(*mut c_void, u32, *mut *mut c_void) -> i32 =
                core::mem::transmute(*cvt.add(4));
            let mut count: u32 = 0;
            if get_count(collection, &mut count) >= 0 {
                for i in 0..count.min(24) {
                    let mut dev: *mut c_void = null_mut();
                    if get_item(collection, i, &mut dev) >= 0 && !dev.is_null() {
                        if let (Some(id), Some(name)) =
                            (get_device_id(dev), get_device_friendly_name(dev))
                        {
                            devices.push((id, name));
                        }
                        com_release(dev);
                    }
                }
            }
            com_release(collection);
        }
        com_release(enumerator);

        let mut json = String::with_capacity(128 + devices.len() * 64);
        json.push_str("{\"v\":");
        json.push_str(&vol_pct.to_string());
        json.push_str(",\"m\":");
        json.push_str(if muted { "true" } else { "false" });
        json.push_str(",\"a\":\"");
        json.push_str(&escape_json(&active_id));
        json.push_str("\",\"d\":[");
        for (idx, (id, name)) in devices.iter().enumerate() {
            if idx > 0 {
                json.push(',');
            }
            let kind = classify_audio_output_type(name);
            json.push_str("{\"i\":\"");
            json.push_str(&escape_json(id));
            json.push_str("\",\"n\":\"");
            json.push_str(&escape_json(name));
            json.push_str("\",\"t\":\"");
            json.push_str(kind);
            json.push_str("\"}");
        }
        json.push_str("]}");
        Some(json)
    }
}

pub fn set_audio_device(device_id: &str) -> bool {
    if device_id.is_empty() {
        return false;
    }
    let _imp = ImpersonationGuard::enter_if_service();
    ensure_thread_com_mta();
    let wide = to_wide(device_id);

    unsafe {
        let mut policy: *mut c_void = null_mut();
        if CoCreateInstance(
            &CLSID_POLICY_CONFIG_CLIENT,
            null_mut(),
            CLSCTX_ALL,
            &IID_IPOLICY_CONFIG,
            &mut policy,
        ) < 0
            || policy.is_null()
        {
            return false;
        }
        let vt = com_vtable(policy);
        // IPolicyConfig::SetDefaultEndpoint is vtable slot 13
        let set_default: unsafe extern "system" fn(*mut c_void, *const u16, u32) -> i32 =
            core::mem::transmute(*vt.add(13));
        let ok1 = set_default(policy, wide.as_ptr(), E_CONSOLE) >= 0;
        let ok2 = set_default(policy, wide.as_ptr(), E_MULTIMEDIA) >= 0;
        let _ = set_default(policy, wide.as_ptr(), E_COMMUNICATIONS);
        com_release(policy);
        ok1 || ok2
    }
}

pub fn set_audio_volume(volume_pct: u8, mute_mode: u8) -> bool {
    let _imp = ImpersonationGuard::enter_if_service();
    ensure_thread_com_mta();

    unsafe {
        let mut enumerator: *mut c_void = null_mut();
        if CoCreateInstance(
            &CLSID_MM_DEVICE_ENUMERATOR,
            null_mut(),
            CLSCTX_ALL,
            &IID_IMM_DEVICE_ENUMERATOR,
            &mut enumerator,
        ) < 0
            || enumerator.is_null()
        {
            return false;
        }
        let evt = com_vtable(enumerator);
        let get_default: unsafe extern "system" fn(
            *mut c_void,
            u32,
            u32,
            *mut *mut c_void,
        ) -> i32 = core::mem::transmute(*evt.add(4));

        let mut def_dev: *mut c_void = null_mut();
        let mut ok = false;
        if get_default(enumerator, E_RENDER, E_CONSOLE, &mut def_dev) >= 0 && !def_dev.is_null() {
            let vol_if = activate_endpoint_volume(def_dev);
            if !vol_if.is_null() {
                let vvt = com_vtable(vol_if);
                let set_scalar: unsafe extern "system" fn(*mut c_void, f32, *const GUID) -> i32 =
                    core::mem::transmute(*vvt.add(7));
                let set_mute: unsafe extern "system" fn(*mut c_void, BOOL, *const GUID) -> i32 =
                    core::mem::transmute(*vvt.add(14));
                let get_mute: unsafe extern "system" fn(*mut c_void, *mut BOOL) -> i32 =
                    core::mem::transmute(*vvt.add(15));

                if volume_pct <= 100 {
                    let level = (volume_pct as f32) / 100.0;
                    if set_scalar(vol_if, level, null()) >= 0 {
                        ok = true;
                    }
                    // Unmute automatically when raising volume above 0 if mute_mode == keep
                    if volume_pct > 0 && mute_mode == AUDIO_MUTE_KEEP {
                        let mut cur_m: BOOL = 0;
                        if get_mute(vol_if, &mut cur_m) >= 0 && cur_m != 0 {
                            let _ = set_mute(vol_if, 0, null());
                        }
                    }
                }
                match mute_mode {
                    AUDIO_MUTE_SET => {
                        ok |= set_mute(vol_if, 1, null()) >= 0;
                    }
                    AUDIO_MUTE_UNSET => {
                        ok |= set_mute(vol_if, 0, null()) >= 0;
                    }
                    AUDIO_MUTE_TOGGLE => {
                        let mut cur_m: BOOL = 0;
                        if get_mute(vol_if, &mut cur_m) >= 0 {
                            ok |= set_mute(vol_if, if cur_m != 0 { 0 } else { 1 }, null()) >= 0;
                        }
                    }
                    _ => {}
                }
                com_release(vol_if);
            }
            com_release(def_dev);
        }
        com_release(enumerator);
        ok
    }
}

// ── WinRT Global System Media Transport Controls ("Now Playing") ─────────────

type HSTRING = *mut c_void;

#[repr(C)]
struct HSTRING_HEADER {
    reserved: [u8; 24],
}

type RoInitializeFn = unsafe extern "system" fn(u32) -> i32;
type RoUninitializeFn = unsafe extern "system" fn();
type RoGetActivationFactoryFn =
    unsafe extern "system" fn(HSTRING, *const GUID, *mut *mut c_void) -> i32;
type WindowsCreateStringReferenceFn =
    unsafe extern "system" fn(*const u16, u32, *mut HSTRING_HEADER, *mut HSTRING) -> i32;
type WindowsGetStringRawBufferFn = unsafe extern "system" fn(HSTRING, *mut u32) -> *const u16;
type WindowsDeleteStringFn = unsafe extern "system" fn(HSTRING) -> i32;

#[derive(Clone, Copy)]
struct CombaseApi {
    ro_init: RoInitializeFn,
    ro_uninit: RoUninitializeFn,
    ro_get_factory: RoGetActivationFactoryFn,
    create_str_ref: WindowsCreateStringReferenceFn,
    get_str_buf: WindowsGetStringRawBufferFn,
    delete_str: WindowsDeleteStringFn,
}

static COMBASE_API: OnceLock<Option<CombaseApi>> = OnceLock::new();

fn load_combase() -> Option<CombaseApi> {
    *COMBASE_API.get_or_init(|| unsafe {
        let dll = to_wide(&super::ffi::system32_exe("combase.dll").to_string_lossy());
        let h = LoadLibraryW(dll.as_ptr());
        if h.is_null() {
            return None;
        }
        let p_init = GetProcAddress(h, c"RoInitialize".as_ptr().cast::<u8>());
        let p_uninit = GetProcAddress(h, c"RoUninitialize".as_ptr().cast::<u8>());
        let p_factory = GetProcAddress(h, c"RoGetActivationFactory".as_ptr().cast::<u8>());
        let p_create = GetProcAddress(h, c"WindowsCreateStringReference".as_ptr().cast::<u8>());
        let p_buf = GetProcAddress(h, c"WindowsGetStringRawBuffer".as_ptr().cast::<u8>());
        let p_del = GetProcAddress(h, c"WindowsDeleteString".as_ptr().cast::<u8>());
        if p_init.is_null()
            || p_uninit.is_null()
            || p_factory.is_null()
            || p_create.is_null()
            || p_buf.is_null()
            || p_del.is_null()
        {
            return None;
        }
        Some(CombaseApi {
            ro_init: core::mem::transmute(p_init),
            ro_uninit: core::mem::transmute(p_uninit),
            ro_get_factory: core::mem::transmute(p_factory),
            create_str_ref: core::mem::transmute(p_create),
            get_str_buf: core::mem::transmute(p_buf),
            delete_str: core::mem::transmute(p_del),
        })
    })
}

unsafe fn await_winrt_async_op(op: *mut c_void) -> *mut c_void {
    if op.is_null() {
        return null_mut();
    }
    let async_info = com_query_interface(op, &IID_IASYNC_INFO);
    if async_info.is_null() {
        return null_mut();
    }
    let aivt = com_vtable(async_info);
    let get_status: unsafe extern "system" fn(*mut c_void, *mut i32) -> i32 =
        core::mem::transmute(*aivt.add(7));
    let close_op: unsafe extern "system" fn(*mut c_void) -> i32 =
        core::mem::transmute(*aivt.add(10));

    let mut status: i32 = 0;
    const BACKOFF_MS: [u64; 6] = [1, 2, 4, 5, 8, 10];
    for step in 0..45 {
        if get_status(async_info, &mut status) < 0 {
            status = 3;
            break;
        }
        if status != 0 {
            break;
        }
        let sleep_ms = BACKOFF_MS[step.min(BACKOFF_MS.len() - 1)];
        thread::sleep(Duration::from_millis(sleep_ms));
    }

    let mut result: *mut c_void = null_mut();
    if status == 1 {
        let op_vt = com_vtable(op);
        let get_results: unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32 =
            core::mem::transmute(*op_vt.add(8));
        if get_results(op, &mut result) < 0 {
            result = null_mut();
        }
    }
    let _ = close_op(async_info);
    com_release(async_info);
    result
}

unsafe fn take_hstring(api: &CombaseApi, hs: HSTRING) -> String {
    if hs.is_null() {
        return String::new();
    }
    let mut len: u32 = 0;
    let ptr = (api.get_str_buf)(hs, &mut len);
    let out = if !ptr.is_null() && len > 0 {
        String::from_utf16_lossy(core::slice::from_raw_parts(ptr, (len as usize).min(512)))
    } else {
        String::new()
    };
    (api.delete_str)(hs);
    out
}

pub(crate) fn format_source_app_name(raw_aumid: &str) -> String {
    let trimmed = raw_aumid.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    // Strip UWP "!App" suffix or path prefix / ".exe"
    let base = trimmed
        .rsplit(['\\', '/'])
        .next()
        .unwrap_or(trimmed);
    let no_bang = base.split('!').next().unwrap_or(base);
    let no_pkg = if let Some((prefix, _)) = no_bang.split_once('_') {
        prefix
    } else {
        no_bang
    };
    let clean = no_pkg
        .strip_suffix(".exe")
        .or_else(|| no_pkg.strip_suffix(".EXE"))
        .unwrap_or(no_pkg);
    // Friendly names for common Windows media apps
    let lower = clean.to_ascii_lowercase();
    if lower.contains("spotify") {
        "Spotify".into()
    } else if lower.contains("chrome") {
        "Chrome".into()
    } else if lower.contains("msedge") || lower.contains("edge") {
        "Edge".into()
    } else if lower.contains("firefox") {
        "Firefox".into()
    } else if lower.contains("brave") {
        "Brave".into()
    } else if lower.contains("vlc") {
        "VLC".into()
    } else if lower.contains("music.ui") || lower.contains("zunemusic") || lower.contains("mediaplayer") {
        "Media Player".into()
    } else if lower.contains("applemusic") || lower.contains("itunes") {
        "Apple Music".into()
    } else if lower.contains("tidal") {
        "TIDAL".into()
    } else if lower.contains("foobar") {
        "foobar2000".into()
    } else {
        clean.chars().take(32).collect()
    }
}

struct GsmtcSnapshot {
    playing: bool,
    title: String,
    artist: String,
    source: String,
    can_prev: bool,
    can_next: bool,
}

impl Default for GsmtcSnapshot {
    fn default() -> Self {
        Self {
            playing: false,
            title: String::new(),
            artist: String::new(),
            source: String::new(),
            can_prev: true,
            can_next: true,
        }
    }
}

/// Fast synchronous check of playback status and prev/next button availability (zero async RPCs).
unsafe fn read_gsmtc_playback_info(session: *mut c_void) -> (bool, bool, bool) {
    let mut playing = false;
    let mut can_prev = true;
    let mut can_next = true;
    let svt = com_vtable(session);

    // Slot 9: GetPlaybackInfo
    let get_pb: unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32 =
        core::mem::transmute(*svt.add(9));
    let mut pb_info: *mut c_void = null_mut();
    if get_pb(session, &mut pb_info) >= 0 && !pb_info.is_null() {
        let pvt = com_vtable(pb_info);
        // Slot 6: get_Controls -> IGlobalSystemMediaTransportControlsSessionPlaybackControls
        let get_controls: unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32 =
            core::mem::transmute(*pvt.add(6));
        let mut controls: *mut c_void = null_mut();
        if get_controls(pb_info, &mut controls) >= 0 && !controls.is_null() {
            let cvt = com_vtable(controls);
            // Slot 12: get_IsNextEnabled(bool*), Slot 13: get_IsPreviousEnabled(bool*)
            let get_next: unsafe extern "system" fn(*mut c_void, *mut u8) -> i32 =
                core::mem::transmute(*cvt.add(12));
            let get_prev: unsafe extern "system" fn(*mut c_void, *mut u8) -> i32 =
                core::mem::transmute(*cvt.add(13));
            let mut next_en: u8 = 1;
            let mut prev_en: u8 = 1;
            if get_next(controls, &mut next_en) >= 0 {
                can_next = next_en != 0;
            }
            if get_prev(controls, &mut prev_en) >= 0 {
                can_prev = prev_en != 0;
            }
            com_release(controls);
        }
        // Slot 7: get_PlaybackStatus
        let get_status: unsafe extern "system" fn(*mut c_void, *mut i32) -> i32 =
            core::mem::transmute(*pvt.add(7));
        let mut pb_status: i32 = 0;
        if get_status(pb_info, &mut pb_status) >= 0 {
            playing = pb_status == 4; // Playing == 4
        }
        com_release(pb_info);
    }
    (playing, can_prev, can_next)
}

unsafe fn populate_gsmtc_metadata(
    api: &CombaseApi,
    session: *mut c_void,
    snap: &mut GsmtcSnapshot,
) {
    let svt = com_vtable(session);

    // Slot 6: get_SourceAppUserModelId
    let get_aumid: unsafe extern "system" fn(*mut c_void, *mut HSTRING) -> i32 =
        core::mem::transmute(*svt.add(6));
    let mut h_aumid: HSTRING = null_mut();
    if get_aumid(session, &mut h_aumid) >= 0 {
        snap.source = format_source_app_name(&take_hstring(api, h_aumid));
    }

    // Slot 7: TryGetMediaPropertiesAsync
    let get_props_async: unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32 =
        core::mem::transmute(*svt.add(7));
    let mut props_op: *mut c_void = null_mut();
    if get_props_async(session, &mut props_op) >= 0 && !props_op.is_null() {
        let props = await_winrt_async_op(props_op);
        com_release(props_op);
        if !props.is_null() {
            let prvt = com_vtable(props);
            let get_title: unsafe extern "system" fn(*mut c_void, *mut HSTRING) -> i32 =
                core::mem::transmute(*prvt.add(6));
            let get_artist: unsafe extern "system" fn(*mut c_void, *mut HSTRING) -> i32 =
                core::mem::transmute(*prvt.add(9));
            let mut h_title: HSTRING = null_mut();
            if get_title(props, &mut h_title) >= 0 {
                snap.title = take_hstring(api, h_title);
            }
            let mut h_artist: HSTRING = null_mut();
            if get_artist(props, &mut h_artist) >= 0 {
                snap.artist = take_hstring(api, h_artist);
            }
            com_release(props);
        }
    }
}

unsafe fn acquire_gsmtc_manager(api: &CombaseApi) -> *mut c_void {
    let class_name =
        to_wide("Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager");
    let mut hdr: HSTRING_HEADER = core::mem::zeroed();
    let mut hclass: HSTRING = null_mut();
    let class_len = (class_name.len() - 1) as u32;
    if (api.create_str_ref)(class_name.as_ptr(), class_len, &mut hdr, &mut hclass) < 0 {
        return null_mut();
    }
    let mut factory: *mut c_void = null_mut();
    if (api.ro_get_factory)(hclass, &IID_GSMTC_MANAGER_STATICS, &mut factory) < 0
        || factory.is_null()
    {
        return null_mut();
    }
    let fvt = com_vtable(factory);
    let req_async: unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32 =
        core::mem::transmute(*fvt.add(6));
    let mut req_op: *mut c_void = null_mut();
    let mut mgr: *mut c_void = null_mut();
    if req_async(factory, &mut req_op) >= 0 && !req_op.is_null() {
        mgr = await_winrt_async_op(req_op);
        com_release(req_op);
    }
    com_release(factory);
    mgr
}

pub fn query_now_playing_json() -> Option<String> {
    let api = load_combase()?;
    let _imp = ImpersonationGuard::enter_if_service();
    ensure_thread_winrt_mta(&api);

    let can_cache = !super::service::SERVICE_RUNNING_FLAG.load(Ordering::Relaxed);

    unsafe {
        let mut best = GsmtcSnapshot::default();
        let mut mgr = if can_cache {
            let cached = THREAD_COM_STATE.with(|st| st.gsmtc_mgr.get());
            if !cached.is_null() {
                cached
            } else {
                let fresh = acquire_gsmtc_manager(&api);
                if !fresh.is_null() {
                    THREAD_COM_STATE.with(|st| st.gsmtc_mgr.set(fresh));
                }
                fresh
            }
        } else {
            acquire_gsmtc_manager(&api)
        };

        if !mgr.is_null() {
            let mut mvt = com_vtable(mgr);
            let mut get_cur: unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32 =
                core::mem::transmute(*mvt.add(6));
            let mut session: *mut c_void = null_mut();
            let mut hr = get_cur(mgr, &mut session);
            // If a cached SessionManager became stale (e.g. Explorer/media broker restart),
            // drop the cache and re-acquire once.
            if hr < 0 && can_cache {
                THREAD_COM_STATE.with(|st| st.gsmtc_mgr.clear());
                mgr = acquire_gsmtc_manager(&api);
                if !mgr.is_null() {
                    THREAD_COM_STATE.with(|st| st.gsmtc_mgr.set(mgr));
                    mvt = com_vtable(mgr);
                    get_cur = core::mem::transmute(*mvt.add(6));
                    session = null_mut();
                    hr = get_cur(mgr, &mut session);
                }
            }

            if !mgr.is_null() {
                if hr >= 0 && !session.is_null() {
                    let (playing, can_prev, can_next) = read_gsmtc_playback_info(session);
                    best.playing = playing;
                    best.can_prev = can_prev;
                    best.can_next = can_next;
                    populate_gsmtc_metadata(&api, session, &mut best);
                    com_release(session);
                }

                // Fallback: inspect other sessions ONLY when current session is paused or lacks metadata.
                // Check synchronous GetPlaybackInfo FIRST so paused background browser tabs never
                // trigger unnecessary async TryGetMediaPropertiesAsync WinRT RPCs.
                let mut best_has_meta =
                    !best.title.trim().is_empty() || !best.artist.trim().is_empty();
                if !best.playing || !best_has_meta {
                    let get_all: unsafe extern "system" fn(*mut c_void, *mut *mut c_void) -> i32 =
                        core::mem::transmute(*mvt.add(7));
                    let mut vec_view: *mut c_void = null_mut();
                    if get_all(mgr, &mut vec_view) >= 0 && !vec_view.is_null() {
                        let vvt = com_vtable(vec_view);
                        // IVectorView<T>: slot 6 = GetAt(u32, *mut *mut c_void), slot 7 = get_Size(*mut u32)
                        let get_at: unsafe extern "system" fn(
                            *mut c_void,
                            u32,
                            *mut *mut c_void,
                        ) -> i32 = core::mem::transmute(*vvt.add(6));
                        let get_size: unsafe extern "system" fn(*mut c_void, *mut u32) -> i32 =
                            core::mem::transmute(*vvt.add(7));
                        let mut count: u32 = 0;
                        if get_size(vec_view, &mut count) >= 0 {
                            for i in 0..count.min(8) {
                                let mut s_item: *mut c_void = null_mut();
                                if get_at(vec_view, i, &mut s_item) >= 0 && !s_item.is_null() {
                                    let (cand_playing, cand_prev, cand_next) =
                                        read_gsmtc_playback_info(s_item);
                                    if cand_playing || !best_has_meta {
                                        let mut cand = GsmtcSnapshot {
                                            playing: cand_playing,
                                            can_prev: cand_prev,
                                            can_next: cand_next,
                                            ..Default::default()
                                        };
                                        populate_gsmtc_metadata(&api, s_item, &mut cand);
                                        let cand_has_meta = !cand.title.trim().is_empty()
                                            || !cand.artist.trim().is_empty();
                                        if cand.playing && cand_has_meta {
                                            best = cand;
                                            com_release(s_item);
                                            break;
                                        } else if !best_has_meta && cand_has_meta {
                                            best = cand;
                                            best_has_meta = true;
                                        }
                                    }
                                    com_release(s_item);
                                }
                            }
                        }
                        com_release(vec_view);
                    }
                }
                if !can_cache {
                    com_release(mgr);
                }
            }
        }

        let title_trim: String = best.title.trim().chars().take(120).collect();
        let artist_trim: String = best.artist.trim().chars().take(100).collect();
        let source_trim: String = best.source.trim().chars().take(40).collect();
        Some(format!(
            "{{\"p\":{},\"t\":\"{}\",\"a\":\"{}\",\"s\":\"{}\",\"pv\":{},\"nx\":{}}}",
            if best.playing { "true" } else { "false" },
            escape_json(&title_trim),
            escape_json(&artist_trim),
            escape_json(&source_trim),
            if best.can_prev { "true" } else { "false" },
            if best.can_next { "true" } else { "false" },
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn audio_type_classification() {
        assert_eq!(classify_audio_output_type("Headphones (Sony WH-1000XM5)"), "bt");
        assert_eq!(classify_audio_output_type("HyperX Cloud II Headset"), "headphones");
        assert_eq!(classify_audio_output_type("LG TV (NVIDIA High Definition Audio)"), "hdmi");
        assert_eq!(classify_audio_output_type("Speakers (Realtek(R) Audio)"), "speakers");
        assert_eq!(classify_audio_output_type("Virtual Cable"), "other");
    }

    #[test]
    fn source_app_name_formatting() {
        assert_eq!(format_source_app_name("SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify"), "Spotify");
        assert_eq!(format_source_app_name("chrome.exe"), "Chrome");
        assert_eq!(format_source_app_name(r"C:\Program Files\VideoLAN\VLC\vlc.exe"), "VLC");
    }

    #[test]
    fn live_audio_and_now_playing_smoke_test() {
        // Should never panic or crash on Windows host, including repeated cached GSMTC calls
        // and clean COM release + re-acquisition.
        let audio = query_audio_state_json();
        assert!(audio.is_some());
        let np1 = query_now_playing_json();
        assert!(np1.is_some());
        let np2 = query_now_playing_json();
        assert!(np2.is_some());
        release_cached_gsmtc_manager();
        let np3 = query_now_playing_json();
        assert!(np3.is_some());
        release_cached_gsmtc_manager();
    }
}
