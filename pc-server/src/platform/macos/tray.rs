//! Zero-dependency macOS AppKit NSStatusBar menu bar icon, main-thread-safe NSWorkspace PNG icon
//! renderer (supports `.icns` and modern `Assets.car`), AppleScript notifications, and clean
//! self-pipe `SIGINT`/`SIGTERM` shutdown for both GUI menu-bar and headless modes.
//!
//! All `objc_msgSend` invocations are cast to exact non-variadic function pointer types
//! so calling conventions match on both Apple Silicon (`aarch64`) and Intel (`x86_64`).

use super::input::{
    hostname, is_accessibility_trusted, open_accessibility_settings, spawn_and_reap,
    token_store_path, MacInputBackend,
};
use super::service::{
    check_for_updates, install_launch_agent, is_launch_agent_installed, uninstall_launch_agent,
};
use crate::apps::encode_rgba_png;
use crate::auth::AuthStore;
use crate::i18n::{fmt1, fmt2, t, Str};
use crate::server::{local_lan_ip, start_server_with_sharing_overrides, ServerNotice};
use crate::sharing::{ensure_share_dir, SharingCliOverrides};
use crate::updater;
use std::ffi::{c_char, c_int, c_void, CString};
use std::mem::transmute;
use std::process::Command;
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicPtr, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::Duration;

type Id = *mut c_void;
type Class = *mut c_void;
type Sel = *mut c_void;
type CGImageRef = *mut c_void;
type CGContextRef = *mut c_void;
type CGColorSpaceRef = *mut c_void;

#[repr(C)]
#[derive(Clone, Copy)]
struct CGPoint {
    x: f64,
    y: f64,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct CGSize {
    width: f64,
    height: f64,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct CGRect {
    origin: CGPoint,
    size: CGSize,
}

const K_CG_IMAGE_ALPHA_PREMULTIPLIED_LAST: u32 = 1;
const K_CG_INTERPOLATION_HIGH: c_int = 3;
const NS_EVENT_TYPE_APPLICATION_DEFINED: usize = 15;
const SIGINT: c_int = 2;
const SIGTERM: c_int = 15;
const F_GETFL: c_int = 3;
const F_SETFL: c_int = 4;
const O_NONBLOCK: c_int = 0x0004;

static SHUTDOWN_REQUESTED: AtomicBool = AtomicBool::new(false);
static MAIN_RUNLOOP_ACTIVE: AtomicBool = AtomicBool::new(false);
static SIGNAL_PIPE_WRITE_FD: AtomicI32 = AtomicI32::new(-1);
static ACCESSIBILITY_SEP_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static ACCESSIBILITY_WARN_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static ACCESSIBILITY_OPEN_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static XFER_SEP_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static XFER_STATUS_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static XFER_CANCEL_CUR_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static XFER_CANCEL_ALL_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static DISABLE_SHARING_ITEM: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());
static MAC_SHARING: Mutex<Option<Arc<crate::sharing::SharingController>>> = Mutex::new(None);
static MAC_PICKER_OPEN: AtomicBool = AtomicBool::new(false);

#[link(name = "objc", kind = "dylib")]
extern "C" {
    fn objc_getClass(name: *const c_char) -> Class;
    fn sel_registerName(name: *const c_char) -> Sel;
    fn objc_allocateClassPair(superclass: Class, name: *const c_char, extra_bytes: usize) -> Class;
    fn objc_registerClassPair(cls: Class);
    fn class_addMethod(cls: Class, name: Sel, imp: *const c_void, types: *const c_char) -> i8;
    fn objc_msgSend();
}

#[link(name = "CoreGraphics", kind = "framework")]
extern "C" {
    fn CGColorSpaceCreateDeviceRGB() -> CGColorSpaceRef;
    fn CGColorSpaceRelease(space: CGColorSpaceRef);
    fn CGBitmapContextCreate(
        data: *mut c_void,
        width: usize,
        height: usize,
        bits_per_component: usize,
        bytes_per_row: usize,
        space: CGColorSpaceRef,
        bitmap_info: u32,
    ) -> CGContextRef;
    fn CGContextSetInterpolationQuality(c: CGContextRef, quality: c_int);
    fn CGContextDrawImage(c: CGContextRef, rect: CGRect, image: CGImageRef);
    fn CGContextRelease(c: CGContextRef);
    fn CGImageRetain(image: CGImageRef) -> CGImageRef;
    fn CGImageRelease(image: CGImageRef);
}

#[link(name = "AppKit", kind = "framework")]
extern "C" {}

#[link(name = "Foundation", kind = "framework")]
extern "C" {}

extern "C" {
    static _dispatch_main_q: u8;
    fn dispatch_async_f(
        queue: *const c_void,
        context: *mut c_void,
        work: extern "C" fn(*mut c_void),
    );
    fn signal(sig: c_int, handler: extern "C" fn(c_int)) -> usize;
    fn pipe(fds: *mut c_int) -> c_int;
    fn fcntl(fd: c_int, cmd: c_int, ...) -> c_int;
    fn read(fd: c_int, buf: *mut c_void, count: usize) -> isize;
    fn write(fd: c_int, buf: *const c_void, count: usize) -> isize;
    fn close(fd: c_int) -> c_int;
}

extern "C" fn on_unix_signal(_sig: c_int) {
    SHUTDOWN_REQUESTED.store(true, Ordering::SeqCst);
    let fd = SIGNAL_PIPE_WRITE_FD.load(Ordering::Acquire);
    if fd >= 0 {
        let byte: u8 = 1;
        unsafe {
            let _ = write(fd, &byte as *const u8 as *const c_void, 1);
        }
    }
}

fn wake_signal_pipe() {
    let fd = SIGNAL_PIPE_WRITE_FD.load(Ordering::Acquire);
    if fd >= 0 {
        let byte: u8 = 1;
        unsafe {
            let _ = write(fd, &byte as *const u8 as *const c_void, 1);
        }
    }
}

#[inline]
unsafe fn cls(name: &[u8]) -> Class {
    objc_getClass(name.as_ptr() as *const c_char)
}

#[inline]
unsafe fn sel(name: &[u8]) -> Sel {
    sel_registerName(name.as_ptr() as *const c_char)
}

#[inline]
unsafe fn msg_id_0(obj: Id, s: Sel) -> Id {
    let f: unsafe extern "C" fn(Id, Sel) -> Id = transmute(objc_msgSend as *const c_void);
    f(obj, s)
}

#[inline]
unsafe fn msg_void_0(obj: Id, s: Sel) {
    let f: unsafe extern "C" fn(Id, Sel) = transmute(objc_msgSend as *const c_void);
    f(obj, s)
}

#[inline]
unsafe fn msg_void_1_id(obj: Id, s: Sel, a: Id) {
    let f: unsafe extern "C" fn(Id, Sel, Id) = transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_void_1_bool(obj: Id, s: Sel, a: i8) {
    let f: unsafe extern "C" fn(Id, Sel, i8) = transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_void_1_isize(obj: Id, s: Sel, a: isize) {
    let f: unsafe extern "C" fn(Id, Sel, isize) = transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_bool_1_sel(obj: Id, s: Sel, a: Sel) -> i8 {
    let f: unsafe extern "C" fn(Id, Sel, Sel) -> i8 = transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_bool_1_isize(obj: Id, s: Sel, a: isize) -> i8 {
    let f: unsafe extern "C" fn(Id, Sel, isize) -> i8 = transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_id_1_f64(obj: Id, s: Sel, a: f64) -> Id {
    let f: unsafe extern "C" fn(Id, Sel, f64) -> Id = transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_id_1_id(obj: Id, s: Sel, a: Id) -> Id {
    let f: unsafe extern "C" fn(Id, Sel, Id) -> Id = transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_id_1_cstr(obj: Id, s: Sel, a: *const c_char) -> Id {
    let f: unsafe extern "C" fn(Id, Sel, *const c_char) -> Id =
        transmute(objc_msgSend as *const c_void);
    f(obj, s, a)
}

#[inline]
unsafe fn msg_id_2_id(obj: Id, s: Sel, a: Id, b: Id) -> Id {
    let f: unsafe extern "C" fn(Id, Sel, Id, Id) -> Id = transmute(objc_msgSend as *const c_void);
    f(obj, s, a, b)
}

#[inline]
unsafe fn msg_id_3_menu_item(obj: Id, s: Sel, title: Id, action: Sel, key_equiv: Id) -> Id {
    let f: unsafe extern "C" fn(Id, Sel, Id, Sel, Id) -> Id =
        transmute(objc_msgSend as *const c_void);
    f(obj, s, title, action, key_equiv)
}

#[inline]
unsafe fn msg_cgimage_for_rect(
    obj: Id,
    s: Sel,
    rect: *mut CGRect,
    ctx: Id,
    hints: Id,
) -> CGImageRef {
    let f: unsafe extern "C" fn(Id, Sel, *mut CGRect, Id, Id) -> CGImageRef =
        transmute(objc_msgSend as *const c_void);
    f(obj, s, rect, ctx, hints)
}

#[inline]
unsafe fn msg_post_event(obj: Id, s: Sel, ev: Id, at_start: i8) {
    let f: unsafe extern "C" fn(Id, Sel, Id, i8) = transmute(objc_msgSend as *const c_void);
    f(obj, s, ev, at_start)
}

#[inline]
unsafe fn msg_perform_on_main(obj: Id, s: Sel, action: Sel, arg: Id, wait_until_done: i8) {
    let f: unsafe extern "C" fn(Id, Sel, Sel, Id, i8) = transmute(objc_msgSend as *const c_void);
    f(obj, s, action, arg, wait_until_done)
}

#[inline]
#[allow(clippy::too_many_arguments)]
unsafe fn msg_other_event(
    cls_obj: Id,
    s: Sel,
    ev_type: usize,
    loc: CGPoint,
    flags: usize,
    ts: f64,
    win_num: isize,
    ctx: Id,
    subtype: i16,
    data1: isize,
    data2: isize,
) -> Id {
    let f: unsafe extern "C" fn(
        Id,
        Sel,
        usize,
        CGPoint,
        usize,
        f64,
        isize,
        Id,
        i16,
        isize,
        isize,
    ) -> Id = transmute(objc_msgSend as *const c_void);
    f(
        cls_obj, s, ev_type, loc, flags, ts, win_num, ctx, subtype, data1, data2,
    )
}

unsafe fn nsstring(text: &str) -> Id {
    let clean: String = text.chars().filter(|&c| c != '\0').collect();
    let cstr = CString::new(clean).unwrap_or_else(|_| CString::new("").unwrap());
    msg_id_1_cstr(
        cls(b"NSString\0"),
        sel(b"stringWithUTF8String:\0"),
        cstr.as_ptr(),
    )
}

struct IconFetchReq {
    path: String,
    result: Mutex<(bool, usize)>, // (done, retained CGImageRef as usize)
    cv: Condvar,
}

impl Drop for IconFetchReq {
    fn drop(&mut self) {
        if let Ok(mut guard) = self.result.lock() {
            if guard.1 != 0 {
                let ptr = guard.1 as CGImageRef;
                guard.1 = 0;
                unsafe {
                    CGImageRelease(ptr);
                }
            }
        }
    }
}

extern "C" fn fetch_icon_on_main(ctx: *mut c_void) {
    let req = unsafe { Arc::from_raw(ctx as *const IconFetchReq) };
    let cg_ptr: usize = unsafe {
        let pool = msg_id_0(
            msg_id_0(cls(b"NSAutoreleasePool\0"), sel(b"alloc\0")),
            sel(b"init\0"),
        );
        let retained = (|| -> CGImageRef {
            let ws_cls = cls(b"NSWorkspace\0");
            if ws_cls.is_null() {
                return ptr::null_mut();
            }
            let ws = msg_id_0(ws_cls, sel(b"sharedWorkspace\0"));
            if ws.is_null() {
                return ptr::null_mut();
            }
            let ns_path = nsstring(&req.path);
            if ns_path.is_null() {
                return ptr::null_mut();
            }
            let img = msg_id_1_id(ws, sel(b"iconForFile:\0"), ns_path);
            if img.is_null() {
                return ptr::null_mut();
            }
            let mut proposed = CGRect {
                origin: CGPoint { x: 0.0, y: 0.0 },
                size: CGSize {
                    width: 64.0,
                    height: 64.0,
                },
            };
            let cg = msg_cgimage_for_rect(
                img,
                sel(b"CGImageForProposedRect:context:hints:\0"),
                &mut proposed,
                ptr::null_mut(),
                ptr::null_mut(),
            );
            if cg.is_null() {
                return ptr::null_mut();
            }
            // Retain so the CGImage outlives this NSAutoreleasePool until worker finishes drawing
            CGImageRetain(cg)
        })();
        if !pool.is_null() {
            msg_void_0(pool, sel(b"drain\0"));
        }
        retained as usize
    };
    let mut guard = req.result.lock().unwrap_or_else(|e| e.into_inner());
    *guard = (true, cg_ptr);
    req.cv.notify_all();
}

/// Renders any macOS `.app` bundle icon (including modern `Assets.car` and `.icns`) into an
/// in-memory 64×64 PNG. Only runs when the AppKit main runloop is active (`NSWorkspace` requires
/// main-thread dispatch); in `--headless` mode returns `None` so `apps.rs` falls back to `sips`.
pub(crate) fn extract_app_icon_png(app_path: &str, max_bytes: usize) -> Option<Vec<u8>> {
    const ICON_DIM: usize = 64;
    if !MAIN_RUNLOOP_ACTIVE.load(Ordering::Acquire) || SHUTDOWN_REQUESTED.load(Ordering::Acquire) {
        return None;
    }

    let req = Arc::new(IconFetchReq {
        path: app_path.to_string(),
        result: Mutex::new((false, 0)),
        cv: Condvar::new(),
    });
    let raw = Arc::into_raw(req.clone()) as *mut c_void;
    unsafe {
        let main_q = &_dispatch_main_q as *const u8 as *const c_void;
        dispatch_async_f(main_q, raw, fetch_icon_on_main);
    }

    let cg_img: CGImageRef = {
        let mut guard = req.result.lock().unwrap_or_else(|e| e.into_inner());
        let deadline = std::time::Instant::now() + Duration::from_secs(2);
        while !guard.0 {
            if SHUTDOWN_REQUESTED.load(Ordering::Acquire)
                || !MAIN_RUNLOOP_ACTIVE.load(Ordering::Acquire)
            {
                return None;
            }
            let rem = deadline.saturating_duration_since(std::time::Instant::now());
            if rem.is_zero() {
                return None;
            }
            let (g, _) = req
                .cv
                .wait_timeout(guard, rem.min(Duration::from_millis(100)))
                .unwrap_or_else(|e| e.into_inner());
            guard = g;
        }
        let ptr = guard.1 as CGImageRef;
        guard.1 = 0; // Ownership transferred to caller; IconFetchReq::drop won't double-release
        ptr
    };

    if cg_img.is_null() {
        return None;
    }

    unsafe {
        let cs = CGColorSpaceCreateDeviceRGB();
        if cs.is_null() {
            CGImageRelease(cg_img);
            return None;
        }
        let mut rgba = vec![0u8; ICON_DIM * ICON_DIM * 4];
        let ctx = CGBitmapContextCreate(
            rgba.as_mut_ptr() as *mut c_void,
            ICON_DIM,
            ICON_DIM,
            8,
            ICON_DIM * 4,
            cs,
            K_CG_IMAGE_ALPHA_PREMULTIPLIED_LAST,
        );
        CGColorSpaceRelease(cs);
        if ctx.is_null() {
            CGImageRelease(cg_img);
            return None;
        }
        // Always draw into a fresh unmutated 64x64 destination rect so Retina/512px icons scale cleanly
        let draw_rect = CGRect {
            origin: CGPoint { x: 0.0, y: 0.0 },
            size: CGSize {
                width: ICON_DIM as f64,
                height: ICON_DIM as f64,
            },
        };
        CGContextSetInterpolationQuality(ctx, K_CG_INTERPOLATION_HIGH);
        CGContextDrawImage(ctx, draw_rect, cg_img);
        CGContextRelease(ctx);
        CGImageRelease(cg_img);

        // Un-premultiply RGBA for crisp non-premultiplied PNG output
        for px in rgba.chunks_exact_mut(4) {
            let a = px[3] as u32;
            if a > 0 && a < 255 {
                px[0] = ((px[0] as u32 * 255 + a / 2) / a).min(255) as u8;
                px[1] = ((px[1] as u32 * 255 + a / 2) / a).min(255) as u8;
                px[2] = ((px[2] as u32 * 255 + a / 2) / a).min(255) as u8;
            }
        }
        encode_rgba_png(ICON_DIM as u32, ICON_DIM as u32, &rgba)
            .filter(|b| !b.is_empty() && b.len() <= max_bytes)
    }
}

/// Posts a macOS notification safely using `argv` (zero AppleScript quoting/injection risk).
pub(super) fn send_desktop_notification(title: &str, body: &str) {
    let mut cmd = Command::new("/usr/bin/osascript");
    cmd.args([
        "-e",
        "on run argv",
        "-e",
        "display notification (item 2 of argv) with title (item 1 of argv)",
        "-e",
        "end run",
        "--",
        title,
        body,
    ]);
    spawn_and_reap(cmd);
}

extern "C" fn on_open_accessibility(_self: Id, _cmd: Sel, _sender: Id) {
    open_accessibility_settings();
}

extern "C" fn on_menu_will_open(_self: Id, _cmd: Sel, _menu: Id) {
    // Live-update Accessibility warning, active file transfer progress/cancel, and Disable Sharing check
    let hidden: i8 = if is_accessibility_trusted() { 1 } else { 0 };
    unsafe {
        for slot in [
            &ACCESSIBILITY_SEP_ITEM,
            &ACCESSIBILITY_WARN_ITEM,
            &ACCESSIBILITY_OPEN_ITEM,
        ] {
            let item = slot.load(Ordering::Acquire);
            if !item.is_null() {
                msg_void_1_bool(item, sel(b"setHidden:\0"), hidden);
            }
        }
        let ctrl = MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
        if let Some(ctrl) = ctrl {
            let dis_item = DISABLE_SHARING_ITEM.load(Ordering::Acquire);
            if !dis_item.is_null() {
                let state: isize = if ctrl.is_enabled() { 0 } else { 1 };
                msg_void_1_isize(dis_item, sel(b"setState:\0"), state);
            }
            let snap = ctrl.snapshot();
            let xfer_hidden: i8 = if snap.active { 0 } else { 1 };
            let cur_hidden: i8 = if snap.active && snap.batch_total > 1 { 0 } else { 1 };
            for slot in [&XFER_SEP_ITEM, &XFER_STATUS_ITEM, &XFER_CANCEL_ALL_ITEM] {
                let item = slot.load(Ordering::Acquire);
                if !item.is_null() {
                    msg_void_1_bool(item, sel(b"setHidden:\0"), xfer_hidden);
                }
            }
            let cur_item = XFER_CANCEL_CUR_ITEM.load(Ordering::Acquire);
            if !cur_item.is_null() {
                msg_void_1_bool(cur_item, sel(b"setHidden:\0"), cur_hidden);
            }
            if snap.active {
                let status_item = XFER_STATUS_ITEM.load(Ordering::Acquire);
                if !status_item.is_null() {
                    let title = snap.progress_label();
                    msg_void_1_id(status_item, sel(b"setTitle:\0"), nsstring(&title));
                }
            }
        }
    }
}

extern "C" fn on_toggle_disable_sharing(_self: Id, _cmd: Sel, sender: Id) {
    let ctrl = MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(ctrl) = ctrl {
        let next_enabled = !ctrl.is_enabled();
        ctrl.set_enabled(next_enabled);
        unsafe {
            if !sender.is_null() {
                msg_void_1_isize(sender, sel(b"setState:\0"), if next_enabled { 0 } else { 1 });
            }
        }
    }
}

extern "C" fn on_open_share_folder(_self: Id, _cmd: Sel, _sender: Id) {
    let ctrl = MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(ctrl) = ctrl {
        let dir = ctrl.share_dir();
        let is_custom = ctrl.is_custom_dir();
        let _ = thread::spawn(move || {
            if ensure_share_dir(&dir, is_custom).is_ok() {
                let _ = Command::new("/usr/bin/open").arg("--").arg(dir).status();
            }
        });
    }
}

extern "C" fn on_choose_share_folder(_self: Id, _cmd: Sel, _sender: Id) {
    if MAC_PICKER_OPEN
        .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
        .is_err()
    {
        return;
    }
    let ctrl = MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(ctrl) = ctrl {
        let prompt = t(Str::ChooseShareFolderPrompt).to_string();
        let _ = thread::spawn(move || {
            struct PickerReset;
            impl Drop for PickerReset {
                fn drop(&mut self) {
                    MAC_PICKER_OPEN.store(false, Ordering::Release);
                }
            }
            let _reset = PickerReset;
            if let Ok(out) = Command::new("/usr/bin/osascript")
                .args([
                    "-e",
                    "on run argv",
                    "-e",
                    "activate",
                    "-e",
                    "POSIX path of (choose folder with prompt (item 1 of argv))",
                    "-e",
                    "end run",
                    "--",
                    &prompt,
                ])
                .output()
            {
                if out.status.success() {
                    let picked = String::from_utf8_lossy(&out.stdout).trim().to_string();
                    if !picked.is_empty() {
                        match ctrl.set_share_dir(Some(std::path::PathBuf::from(&picked))) {
                            Ok(()) => send_desktop_notification(t(Str::AppName), &picked),
                            Err(msg) => send_desktop_notification(t(Str::AppName), msg),
                        }
                    }
                }
            }
        });
    } else {
        MAC_PICKER_OPEN.store(false, Ordering::Release);
    }
}

extern "C" fn on_cancel_current_transfer(_self: Id, _cmd: Sel, _sender: Id) {
    let ctrl = MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(ctrl) = ctrl {
        ctrl.cancel_current();
    }
}

extern "C" fn on_cancel_all_transfers(_self: Id, _cmd: Sel, _sender: Id) {
    let ctrl = MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(ctrl) = ctrl {
        ctrl.cancel_all();
    }
}

extern "C" fn on_toggle_login_item(_self: Id, _cmd: Sel, sender: Id) {
    let installed = is_launch_agent_installed();
    // Never bootstrap/bootout synchronously from the active tray app (avoids duplicate port bind
    // on install and avoids self-deadlocking via SIGTERM on uninstall).
    let res = if installed {
        uninstall_launch_agent(false)
    } else {
        install_launch_agent(false)
    };
    if let Err(e) = res {
        send_desktop_notification(t(Str::AppName), &e);
    }
    let next_label = if is_launch_agent_installed() {
        t(Str::MacTrayRemoveLoginItem)
    } else {
        t(Str::MacTrayInstallLoginItem)
    };
    unsafe {
        if !sender.is_null() {
            msg_void_1_id(sender, sel(b"setTitle:\0"), nsstring(next_label));
        }
    }
}

extern "C" fn on_check_update(_self: Id, _cmd: Sel, _sender: Id) {
    let _ = thread::spawn(|| {
        if let Err(e) = check_for_updates(false) {
            send_desktop_notification(t(Str::LinuxNotifUpdateCheckFailedTitle), &e);
        }
    });
}

extern "C" fn on_quit(_self: Id, _cmd: Sel, _sender: Id) {
    SHUTDOWN_REQUESTED.store(true, Ordering::SeqCst);
    MAIN_RUNLOOP_ACTIVE.store(false, Ordering::Release);
    wake_signal_pipe();
    unsafe {
        let app = msg_id_0(cls(b"NSApplication\0"), sel(b"sharedApplication\0"));
        if !app.is_null() {
            // Stop runloop cleanly (instead of terminate:, which calls exit(0) and skips handle.stop())
            msg_void_1_id(app, sel(b"stop:\0"), ptr::null_mut());
            let wake_ev = msg_other_event(
                cls(b"NSEvent\0"),
                sel(b"otherEventWithType:location:modifierFlags:timestamp:windowNumber:context:subtype:data1:data2:\0"),
                NS_EVENT_TYPE_APPLICATION_DEFINED,
                CGPoint { x: 0.0, y: 0.0 },
                0,
                0.0,
                0,
                ptr::null_mut(),
                0,
                0,
                0,
            );
            if !wake_ev.is_null() {
                msg_post_event(app, sel(b"postEvent:atStart:\0"), wake_ev, 1);
            }
        }
    }
}

unsafe fn register_menu_target_class() -> Class {
    let existing = cls(b"TVPowerMenuTarget\0");
    if !existing.is_null() {
        return existing;
    }
    let ns_object = cls(b"NSObject\0");
    let target_cls =
        objc_allocateClassPair(ns_object, b"TVPowerMenuTarget\0".as_ptr() as *const c_char, 0);
    if target_cls.is_null() {
        return ptr::null_mut();
    }
    let sig = b"v@:@\0".as_ptr() as *const c_char;
    class_addMethod(
        target_cls,
        sel(b"menuWillOpen:\0"),
        on_menu_will_open as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onOpenAccessibility:\0"),
        on_open_accessibility as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onToggleDisableSharing:\0"),
        on_toggle_disable_sharing as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onOpenShareFolder:\0"),
        on_open_share_folder as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onChooseShareFolder:\0"),
        on_choose_share_folder as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onCancelCurrentTransfer:\0"),
        on_cancel_current_transfer as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onCancelAllTransfers:\0"),
        on_cancel_all_transfers as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onToggleLoginItem:\0"),
        on_toggle_login_item as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onCheckUpdate:\0"),
        on_check_update as *const c_void,
        sig,
    );
    class_addMethod(
        target_cls,
        sel(b"onQuit:\0"),
        on_quit as *const c_void,
        sig,
    );
    objc_registerClassPair(target_cls);
    target_cls
}

unsafe fn add_menu_item(
    menu: Id,
    title: &str,
    target: Id,
    action: Option<Sel>,
    key_equiv: &str,
) -> Id {
    let item = msg_id_0(cls(b"NSMenuItem\0"), sel(b"alloc\0"));
    let item = msg_id_3_menu_item(
        item,
        sel(b"initWithTitle:action:keyEquivalent:\0"),
        nsstring(title),
        action.unwrap_or(ptr::null_mut()),
        nsstring(key_equiv),
    );
    if action.is_some() {
        msg_void_1_id(item, sel(b"setTarget:\0"), target);
    } else {
        msg_void_1_bool(item, sel(b"setEnabled:\0"), 0);
    }
    msg_void_1_id(menu, sel(b"addItem:\0"), item);
    // Menu now owns `item`; release our local +1 alloc ref cleanly
    msg_void_0(item, sel(b"release\0"));
    item
}

unsafe fn run_macos_menu_bar(ip: &str, backend_label: &str) -> bool {
    let pool = msg_id_0(
        msg_id_0(cls(b"NSAutoreleasePool\0"), sel(b"alloc\0")),
        sel(b"init\0"),
    );

    let app = msg_id_0(cls(b"NSApplication\0"), sel(b"sharedApplication\0"));
    if app.is_null() {
        if !pool.is_null() {
            msg_void_0(pool, sel(b"drain\0"));
        }
        return false;
    }
    // NSApplicationActivationPolicyAccessory = 1 (menu bar only, no Dock icon)
    let _ = msg_bool_1_isize(app, sel(b"setActivationPolicy:\0"), 1);

    let target_cls = register_menu_target_class();
    if target_cls.is_null() {
        if !pool.is_null() {
            msg_void_0(pool, sel(b"drain\0"));
        }
        return false;
    }
    // Keep target alive for app lifetime (NSMenuItem.target & NSMenu.delegate are unretained)
    let target = msg_id_0(msg_id_0(target_cls, sel(b"alloc\0")), sel(b"init\0"));

    let bar = msg_id_0(cls(b"NSStatusBar\0"), sel(b"systemStatusBar\0"));
    if bar.is_null() {
        if !pool.is_null() {
            msg_void_0(pool, sel(b"drain\0"));
        }
        return false;
    }
    // NSVariableStatusItemLength = -1.0
    let status_item = msg_id_1_f64(bar, sel(b"statusItemWithLength:\0"), -1.0_f64);
    if status_item.is_null() {
        if !pool.is_null() {
            msg_void_0(pool, sel(b"drain\0"));
        }
        return false;
    }
    let _ = msg_id_0(status_item, sel(b"retain\0"));

    let button = msg_id_0(status_item, sel(b"button\0"));
    if !button.is_null() {
        let mut set_symbol = false;
        let ns_image_cls = cls(b"NSImage\0");
        let sym_sel = sel(b"imageWithSystemSymbolName:accessibilityDescription:\0");
        if msg_bool_1_sel(ns_image_cls, sel(b"respondsToSelector:\0"), sym_sel) != 0 {
            let img = msg_id_2_id(ns_image_cls, sym_sel, nsstring("tv"), nsstring("TV Power"));
            if !img.is_null() {
                msg_void_1_bool(img, sel(b"setTemplate:\0"), 1);
                msg_void_1_id(button, sel(b"setImage:\0"), img);
                set_symbol = true;
            }
        }
        if !set_symbol {
            msg_void_1_id(button, sel(b"setTitle:\0"), nsstring("TVP"));
        }
        msg_void_1_id(
            button,
            sel(b"setToolTip:\0"),
            nsstring(&fmt2(Str::LinuxTrayTitle, updater::CURRENT_VERSION, ip)),
        );
    }

    let menu = msg_id_0(
        msg_id_0(cls(b"NSMenu\0"), sel(b"alloc\0")),
        sel(b"init\0"),
    );
    msg_void_1_bool(menu, sel(b"setAutoenablesItems:\0"), 0);
    msg_void_1_id(menu, sel(b"setDelegate:\0"), target);

    add_menu_item(
        menu,
        &fmt2(Str::LinuxTrayTitle, updater::CURRENT_VERSION, ip),
        target,
        None,
        "",
    );
    add_menu_item(
        menu,
        &fmt1(Str::LinuxTrayBackend, backend_label),
        target,
        None,
        "",
    );

    let sep0 = msg_id_0(cls(b"NSMenuItem\0"), sel(b"separatorItem\0"));
    msg_void_1_id(menu, sel(b"addItem:\0"), sep0);
    let warn_item = add_menu_item(menu, t(Str::MacTrayAccessibilityMissing), target, None, "");
    let open_item = add_menu_item(
        menu,
        t(Str::MacTrayOpenAccessibility),
        target,
        Some(sel(b"onOpenAccessibility:\0")),
        "",
    );
    ACCESSIBILITY_SEP_ITEM.store(sep0, Ordering::Release);
    ACCESSIBILITY_WARN_ITEM.store(warn_item, Ordering::Release);
    ACCESSIBILITY_OPEN_ITEM.store(open_item, Ordering::Release);
    let initially_hidden: i8 = if is_accessibility_trusted() { 1 } else { 0 };
    msg_void_1_bool(sep0, sel(b"setHidden:\0"), initially_hidden);
    msg_void_1_bool(warn_item, sel(b"setHidden:\0"), initially_hidden);
    msg_void_1_bool(open_item, sel(b"setHidden:\0"), initially_hidden);

    let sep1 = msg_id_0(cls(b"NSMenuItem\0"), sel(b"separatorItem\0"));
    msg_void_1_id(menu, sel(b"addItem:\0"), sep1);

    // Live active file transfer progress & cancel controls (shown only while receiving files)
    let xfer_status = add_menu_item(menu, "", target, None, "");
    let xfer_cancel_cur = add_menu_item(
        menu,
        t(Str::MenuCancelCurrentTransfer),
        target,
        Some(sel(b"onCancelCurrentTransfer:\0")),
        "",
    );
    let xfer_cancel_all = add_menu_item(
        menu,
        t(Str::MenuCancelAllTransfers),
        target,
        Some(sel(b"onCancelAllTransfers:\0")),
        "",
    );
    let xfer_sep = msg_id_0(cls(b"NSMenuItem\0"), sel(b"separatorItem\0"));
    msg_void_1_id(menu, sel(b"addItem:\0"), xfer_sep);
    XFER_STATUS_ITEM.store(xfer_status, Ordering::Release);
    XFER_CANCEL_CUR_ITEM.store(xfer_cancel_cur, Ordering::Release);
    XFER_CANCEL_ALL_ITEM.store(xfer_cancel_all, Ordering::Release);
    XFER_SEP_ITEM.store(xfer_sep, Ordering::Release);
    for item in [xfer_status, xfer_cancel_cur, xfer_cancel_all, xfer_sep] {
        msg_void_1_bool(item, sel(b"setHidden:\0"), 1);
    }

    // Sharing section (flat with divider lines for 1-click access)
    add_menu_item(
        menu,
        t(Str::MenuOpenShareFolder),
        target,
        Some(sel(b"onOpenShareFolder:\0")),
        "",
    );
    add_menu_item(
        menu,
        t(Str::MenuChooseShareFolder),
        target,
        Some(sel(b"onChooseShareFolder:\0")),
        "",
    );
    let disable_item = add_menu_item(
        menu,
        t(Str::MenuDisableSharing),
        target,
        Some(sel(b"onToggleDisableSharing:\0")),
        "",
    );
    DISABLE_SHARING_ITEM.store(disable_item, Ordering::Release);

    let sep_share = msg_id_0(cls(b"NSMenuItem\0"), sel(b"separatorItem\0"));
    msg_void_1_id(menu, sel(b"addItem:\0"), sep_share);

    let login_label = if is_launch_agent_installed() {
        t(Str::MacTrayRemoveLoginItem)
    } else {
        t(Str::MacTrayInstallLoginItem)
    };
    add_menu_item(
        menu,
        login_label,
        target,
        Some(sel(b"onToggleLoginItem:\0")),
        "",
    );
    add_menu_item(
        menu,
        t(Str::LinuxTrayCheckUpdates),
        target,
        Some(sel(b"onCheckUpdate:\0")),
        "",
    );

    let sep2 = msg_id_0(cls(b"NSMenuItem\0"), sel(b"separatorItem\0"));
    msg_void_1_id(menu, sel(b"addItem:\0"), sep2);

    add_menu_item(
        menu,
        t(Str::LinuxTrayQuit),
        target,
        Some(sel(b"onQuit:\0")),
        "q",
    );

    msg_void_1_id(status_item, sel(b"setMenu:\0"), menu);
    msg_void_0(menu, sel(b"release\0"));

    // Self-pipe watcher so SIGINT/SIGTERM wakes [NSApp run] cleanly with zero timer polling
    let mut fds: [c_int; 2] = [-1, -1];
    let sig_watcher = if pipe(fds.as_mut_ptr()) == 0 {
        let flags = fcntl(fds[1], F_GETFL);
        if flags >= 0 {
            let _ = fcntl(fds[1], F_SETFL, flags | O_NONBLOCK);
        }
        SIGNAL_PIPE_WRITE_FD.store(fds[1], Ordering::Release);
        let rfd = fds[0];
        let target_addr = target as usize;
        let quit_sel_addr = sel(b"onQuit:\0") as usize;
        let perf_sel_addr = sel(b"performSelectorOnMainThread:withObject:waitUntilDone:\0") as usize;
        thread::Builder::new()
            .name("tvp-sigwait".into())
            .spawn(move || {
                let mut byte: u8 = 0;
                loop {
                    let n = read(rfd, &mut byte as *mut u8 as *mut c_void, 1);
                    if n < 0
                        && std::io::Error::last_os_error().kind()
                            == std::io::ErrorKind::Interrupted
                    {
                        continue;
                    }
                    break;
                }
                if SHUTDOWN_REQUESTED.load(Ordering::Acquire) {
                    let sig_pool = msg_id_0(
                        msg_id_0(cls(b"NSAutoreleasePool\0"), sel(b"alloc\0")),
                        sel(b"init\0"),
                    );
                    msg_perform_on_main(
                        target_addr as Id,
                        perf_sel_addr as Sel,
                        quit_sel_addr as Sel,
                        ptr::null_mut(),
                        0,
                    );
                    if !sig_pool.is_null() {
                        msg_void_0(sig_pool, sel(b"drain\0"));
                    }
                }
                let _ = close(rfd);
            })
            .ok()
    } else {
        None
    };

    MAIN_RUNLOOP_ACTIVE.store(true, Ordering::Release);
    if SHUTDOWN_REQUESTED.load(Ordering::Acquire) {
        wake_signal_pipe();
    }
    msg_void_0(app, sel(b"run\0"));
    MAIN_RUNLOOP_ACTIVE.store(false, Ordering::Release);

    ACCESSIBILITY_SEP_ITEM.store(ptr::null_mut(), Ordering::Release);
    ACCESSIBILITY_WARN_ITEM.store(ptr::null_mut(), Ordering::Release);
    ACCESSIBILITY_OPEN_ITEM.store(ptr::null_mut(), Ordering::Release);
    XFER_SEP_ITEM.store(ptr::null_mut(), Ordering::Release);
    XFER_STATUS_ITEM.store(ptr::null_mut(), Ordering::Release);
    XFER_CANCEL_CUR_ITEM.store(ptr::null_mut(), Ordering::Release);
    XFER_CANCEL_ALL_ITEM.store(ptr::null_mut(), Ordering::Release);
    DISABLE_SHARING_ITEM.store(ptr::null_mut(), Ordering::Release);

    wake_signal_pipe();
    if let Some(j) = sig_watcher {
        let _ = j.join();
    }
    // Detach on_unix_signal before closing the write FD so a late signal can never write to a reused FD
    extern "C" fn noop_signal(_sig: c_int) {}
    signal(SIGINT, noop_signal);
    signal(SIGTERM, noop_signal);
    let wfd = SIGNAL_PIPE_WRITE_FD.swap(-1, Ordering::AcqRel);
    if wfd >= 0 {
        let _ = close(wfd);
    }

    if !pool.is_null() {
        msg_void_0(pool, sel(b"drain\0"));
    }
    true
}

pub fn run_app(headless: bool, sharing_overrides: SharingCliOverrides) {
    SHUTDOWN_REQUESTED.store(false, Ordering::SeqCst);
    unsafe {
        signal(SIGINT, on_unix_signal);
        signal(SIGTERM, on_unix_signal);
    }

    let backend = Arc::new(MacInputBackend::open());
    let auth = Arc::new(AuthStore::new(token_store_path()));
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
                    t(Str::LinuxNotifPinTitle),
                    &fmt2(Str::LinuxNotifPinBody, &client_name, &pin),
                );
            }
        }
        ServerNotice::ClientConnected { client_name } => {
            println!("[TVPower] Connected: {}", client_name);
        }
        ServerNotice::ClientDisconnected => {
            println!("[TVPower] Client disconnected");
        }
        ServerNotice::TransferStateChanged => {}
    });

    let log = Arc::new(crate::server::LogBuffer::new());
    let handle = match start_server_with_sharing_overrides(
        auth,
        backend,
        hostname(),
        "macos",
        log,
        notice_cb,
        sharing_overrides,
    ) {
        Ok(h) => h,
        Err(e) => {
            eprintln!("TV Power PC Server failed to bind ports: {}", e);
            std::process::exit(1);
        }
    };
    *MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()) = Some(handle.sharing.clone());

    println!(
        "TV Power PC Server listening on {} (TCP 47891 / UDP 47892) via {}",
        ip, backend_label
    );

    if !headless && !is_accessibility_trusted() {
        println!(
            "[TVPower] Accessibility permission is not yet granted. \
             Enable TV Power in System Settings -> Privacy & Security -> Accessibility."
        );
        send_desktop_notification(
            t(Str::MacNotifAccessibilityTitle),
            t(Str::MacNotifAccessibilityBody),
        );
    }

    if !headless {
        let ran_tray = unsafe { run_macos_menu_bar(&ip, backend_label) };
        if ran_tray {
            *MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()) = None;
            handle.stop();
            return;
        }
    }

    while !SHUTDOWN_REQUESTED.load(Ordering::Relaxed) {
        thread::sleep(Duration::from_millis(200));
    }
    *MAC_SHARING.lock().unwrap_or_else(|e| e.into_inner()) = None;
    handle.stop();
}
