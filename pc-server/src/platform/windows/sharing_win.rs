//! Windows-specific sharing helpers:
//! - Active desktop user's `Downloads\TVPower` resolution (works in both User Mode and Session-0 Service Mode)
//! - Session-0 RAII user impersonation guard (`ImpersonateLoggedOnUser` / `RevertToSelf`) for safe file ACLs
//! - Native Win32 UTF-16 clipboard read/write (with deadlock-free Session-1 helper relay in Service Mode)
//! - Native Win32 folder picker (`SHBrowseForFolderW`) and URL / folder opening (`ShellExecuteW`)

#![allow(non_snake_case, non_camel_case_types)]

use super::ffi::*;
use super::input::launch_target_as_user;
use super::service::SERVICE_RUNNING_FLAG;
use crate::protocol::{
    MAX_CLIPBOARD_BYTES, SHARING_ERR_DIR_UNAVAILABLE, SHARING_ERR_IO, SHARING_ERR_PERMISSION,
};
use crate::sharing::{ensure_share_dir, fallback_default_share_dir};
use core::ffi::c_void;
use std::io::{Read, Write};
use std::os::windows::ffi::OsStringExt;
use std::path::{Path, PathBuf};
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::thread;
use std::time::Duration;

// FOLDERID_Downloads = {374DE290-123F-4565-9164-39C4925E467B}
#[repr(C)]
struct Guid {
    data1: u32,
    data2: u16,
    data3: u16,
    data4: [u8; 8],
}

const FOLDERID_DOWNLOADS: Guid = Guid {
    data1: 0x374D_E290,
    data2: 0x123F,
    data3: 0x4565,
    data4: [0x91, 0x64, 0x39, 0xC4, 0x92, 0x5E, 0x46, 0x7B],
};

#[repr(C)]
struct BrowseInfoW {
    hwnd_owner: HWND,
    pidl_root: *const c_void,
    psz_display_name: *mut u16,
    lpsz_title: *const u16,
    ul_flags: u32,
    lpfn: *const c_void,
    l_param: isize,
    i_image: i32,
}

#[repr(C)]
struct SecurityAttributes {
    n_length: u32,
    lp_security_descriptor: *mut c_void,
    b_inherit_handle: i32,
}

const BIF_RETURNONLYFSDIRS: u32 = 0x0000_0001;
const BIF_NEWDIALOGSTYLE: u32 = 0x0000_0040;
const BIF_EDITBOX: u32 = 0x0000_0010;
const STARTF_USESTDHANDLES: u32 = 0x0000_0100;
const HANDLE_FLAG_INHERIT: u32 = 0x0000_0001;
const WAIT_OBJECT_0: u32 = 0;

static CLIP_HELPER_LOCK: Mutex<()> = Mutex::new(());
static FOLDER_PICKER_OPEN: AtomicBool = AtomicBool::new(false);

#[link(name = "shell32")]
extern "system" {
    fn SHGetKnownFolderPath(
        rfid: *const Guid,
        dw_flags: u32,
        h_token: HANDLE,
        ppsz_path: *mut *mut u16,
    ) -> i32;
    fn SHBrowseForFolderW(lpbi: *mut BrowseInfoW) -> *mut c_void;
    fn SHGetPathFromIDListW(pidl: *const c_void, psz_path: *mut u16) -> i32;
}

#[link(name = "ole32")]
extern "system" {
    fn CoInitializeEx(pv_reserved: *mut c_void, dw_coinit: u32) -> i32;
    fn CoUninitialize();
    fn CoTaskMemFree(pv: *mut c_void);
}

#[link(name = "user32")]
extern "system" {
    fn GetClipboardData(u_format: u32) -> HANDLE;
    fn IsClipboardFormatAvailable(u_format: u32) -> i32;
}

#[link(name = "advapi32")]
extern "system" {
    fn ImpersonateLoggedOnUser(h_token: HANDLE) -> i32;
    fn RevertToSelf() -> i32;
}

#[link(name = "kernel32")]
extern "system" {
    fn GlobalSize(h_mem: HANDLE) -> usize;
    fn GetExitCodeProcess(h_process: HANDLE, lp_exit_code: *mut u32) -> i32;
    fn CreatePipe(
        h_read_pipe: *mut HANDLE,
        h_write_pipe: *mut HANDLE,
        lp_pipe_attributes: *const SecurityAttributes,
        n_size: u32,
    ) -> i32;
    fn SetHandleInformation(h_object: HANDLE, dw_mask: u32, dw_flags: u32) -> i32;
    fn ReadFile(
        h_file: HANDLE,
        lp_buffer: *mut u8,
        n_number_of_bytes_to_read: u32,
        lp_number_of_bytes_read: *mut u32,
        lp_overlapped: *mut c_void,
    ) -> i32;
    fn WriteFile(
        h_file: HANDLE,
        lp_buffer: *const u8,
        n_number_of_bytes_to_write: u32,
        lp_number_of_bytes_written: *mut u32,
        lp_overlapped: *mut c_void,
    ) -> i32;
}

/// RAII guard that impersonates the active interactive console user on the current thread while
/// running as LocalSystem in Session-0 Service Mode, ensuring all share-directory checks, file
/// creations, and renames run with the logged-in desktop user's permissions and ACLs.
pub struct UserImpersonationGuard {
    impersonated: bool,
}

impl UserImpersonationGuard {
    /// Enters the active console desktop user's security context when running as `LocalSystem`
    /// in Session-0 Service Mode. Fails closed with `Err` if Service Mode is active and no
    /// interactive desktop user can be impersonated so file writes/renames never run as `SYSTEM`.
    pub fn enter_active_console_user() -> Result<Option<Self>, (u8, String)> {
        if !SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
            return Ok(None);
        }
        unsafe {
            let sess = WTSGetActiveConsoleSessionId();
            if sess == 0xFFFF_FFFF {
                return Err((
                    SHARING_ERR_DIR_UNAVAILABLE,
                    "Sign in to the Windows desktop to receive shared files".to_string(),
                ));
            }
            let mut user_token: HANDLE = null_mut();
            if WTSQueryUserToken(sess, &mut user_token) == 0 || user_token.is_null() {
                return Err((
                    SHARING_ERR_DIR_UNAVAILABLE,
                    "Sign in to the Windows desktop to receive shared files".to_string(),
                ));
            }
            let ok = ImpersonateLoggedOnUser(user_token) != 0;
            CloseHandle(user_token);
            if ok {
                Ok(Some(Self { impersonated: true }))
            } else {
                Err((
                    SHARING_ERR_PERMISSION,
                    "Unable to impersonate the active Windows desktop user for file sharing".to_string(),
                ))
            }
        }
    }
}

impl Drop for UserImpersonationGuard {
    fn drop(&mut self) {
        if self.impersonated {
            unsafe {
                let _ = RevertToSelf();
            }
        }
    }
}

unsafe fn known_downloads_for_token(token: HANDLE) -> Option<PathBuf> {
    let mut ptr_w: *mut u16 = null_mut();
    let hr = SHGetKnownFolderPath(&FOLDERID_DOWNLOADS, 0, token, &mut ptr_w);
    if hr != 0 || ptr_w.is_null() {
        return None;
    }
    let mut len = 0usize;
    while *ptr_w.add(len) != 0 && len < 4096 {
        len += 1;
    }
    let slice = std::slice::from_raw_parts(ptr_w, len);
    let os = std::ffi::OsString::from_wide(slice);
    CoTaskMemFree(ptr_w as *mut c_void);
    let p = PathBuf::from(os);
    if p.as_os_str().is_empty() {
        None
    } else {
        Some(p)
    }
}

/// Resolves the active user's `Downloads\TVPower` folder.
/// In Session-0 Service Mode, returns `None` when no interactive desktop user is logged in
/// (never falls back to `C:\Windows\System32\config\systemprofile\Downloads`).
pub fn default_windows_share_dir() -> Option<PathBuf> {
    unsafe {
        if SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
            let sess = WTSGetActiveConsoleSessionId();
            if sess == 0xFFFF_FFFF {
                return None;
            }
            let mut user_token: HANDLE = null_mut();
            if WTSQueryUserToken(sess, &mut user_token) != 0 && !user_token.is_null() {
                let resolved = known_downloads_for_token(user_token);
                CloseHandle(user_token);
                return resolved.map(|dl| dl.join("TVPower"));
            }
            return None;
        }
        if let Some(dl) = known_downloads_for_token(null_mut()) {
            return Some(dl.join("TVPower"));
        }
    }
    Some(fallback_default_share_dir())
}

/// Opens a validated URL (`http://` / `https://`) in the desktop user's default browser.
pub fn open_url_windows(url: &str) -> Result<(), (u8, String)> {
    if SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
        return launch_target_as_user(url).map_err(|e| (SHARING_ERR_IO, e));
    }
    unsafe {
        let op = to_wide("open");
        let target = to_wide(url);
        let rc = ShellExecuteW(null_mut(), op.as_ptr(), target.as_ptr(), null(), null(), 1);
        if rc > 32 {
            Ok(())
        } else {
            Err((SHARING_ERR_IO, format!("Windows could not open URL (code {})", rc)))
        }
    }
}

/// Opens the received-files folder in Windows Explorer (creating it safely first if missing).
pub fn open_folder_windows(dir: &Path, is_custom: bool) {
    {
        let Ok(_impersonate) = UserImpersonationGuard::enter_active_console_user() else {
            return;
        };
        if ensure_share_dir(dir, is_custom).is_err() {
            return;
        }
    }
    let path_str = dir.to_string_lossy().to_string();
    if SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
        let _ = launch_target_as_user(&path_str);
        return;
    }
    unsafe {
        let op = to_wide("explore");
        let target = to_wide(&path_str);
        let _ = ShellExecuteW(null_mut(), op.as_ptr(), target.as_ptr(), null(), null(), 1);
    }
}

/// Shows a native Windows folder picker dialog on a background thread (STA COM initialized).
/// Guards against overlapping picker instances and passes `null_mut()` as owner so the hidden
/// tray message window is never disabled/blocked across threads.
pub fn pick_folder_windows(title: &str) -> Option<PathBuf> {
    if FOLDER_PICKER_OPEN
        .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
        .is_err()
    {
        return None;
    }
    struct PickerReset;
    impl Drop for PickerReset {
        fn drop(&mut self) {
            FOLDER_PICKER_OPEN.store(false, Ordering::Release);
        }
    }
    let _reset = PickerReset;

    unsafe {
        // COINIT_APARTMENTTHREADED = 0x2. Only call CoUninitialize on S_OK (0) or S_FALSE (1).
        let hr = CoInitializeEx(null_mut(), 0x2);
        let should_uninit = hr == 0 || hr == 1;
        let title_w = to_wide(title);
        let mut display_buf = [0u16; 260];
        let mut bi = BrowseInfoW {
            hwnd_owner: null_mut(),
            pidl_root: null(),
            psz_display_name: display_buf.as_mut_ptr(),
            lpsz_title: title_w.as_ptr(),
            ul_flags: BIF_RETURNONLYFSDIRS | BIF_NEWDIALOGSTYLE | BIF_EDITBOX,
            lpfn: null(),
            l_param: 0,
            i_image: 0,
        };
        let pidl = SHBrowseForFolderW(&mut bi);
        let result = if !pidl.is_null() {
            let mut path_buf = [0u16; 1024];
            let ok = SHGetPathFromIDListW(pidl, path_buf.as_mut_ptr());
            CoTaskMemFree(pidl);
            if ok != 0 {
                let len = path_buf.iter().position(|&c| c == 0).unwrap_or(path_buf.len());
                let os = std::ffi::OsString::from_wide(&path_buf[..len]);
                let p = PathBuf::from(os);
                if p.as_os_str().is_empty() { None } else { Some(p) }
            } else {
                None
            }
        } else {
            None
        };
        if should_uninit {
            CoUninitialize();
        }
        result
    }
}

/// Reads plain UTF-8 text from the active desktop user's clipboard.
pub fn read_clipboard_windows() -> Result<Option<String>, (u8, String)> {
    if SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
        let bytes = run_session_clipboard_helper("--win-clip-get", None)?;
        if bytes.is_empty() {
            return Ok(None);
        }
        let s = String::from_utf8_lossy(&bytes).to_string();
        return Ok(if s.is_empty() { None } else { Some(s) });
    }
    read_clipboard_direct()
}

/// Writes plain UTF-8 text to the active desktop user's clipboard.
pub fn write_clipboard_windows(text: &str) -> Result<(), (u8, String)> {
    if SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
        let _ = run_session_clipboard_helper("--win-clip-set", Some(text.as_bytes()))?;
        return Ok(());
    }
    write_clipboard_direct(text)
}

fn read_clipboard_direct() -> Result<Option<String>, (u8, String)> {
    unsafe {
        if IsClipboardFormatAvailable(CF_UNICODETEXT) == 0 {
            return Ok(None);
        }
        // Retry briefly if another app momentarily holds the clipboard open
        let mut opened = false;
        for _ in 0..8 {
            if OpenClipboard(null_mut()) != 0 {
                opened = true;
                break;
            }
            thread::sleep(Duration::from_millis(12));
        }
        if !opened {
            return Err((SHARING_ERR_IO, "Windows clipboard is busy".to_string()));
        }
        let h = GetClipboardData(CF_UNICODETEXT);
        if h.is_null() {
            CloseClipboard();
            return Ok(None);
        }
        let alloc_bytes = GlobalSize(h);
        let max_units = (alloc_bytes / 2).min(MAX_CLIPBOARD_BYTES + 2048);
        let ptr = GlobalLock(h) as *const u16;
        if ptr.is_null() || max_units == 0 {
            if !ptr.is_null() {
                GlobalUnlock(h);
            }
            CloseClipboard();
            return Ok(None);
        }
        let mut len = 0usize;
        while len < max_units && *ptr.add(len) != 0 {
            len += 1;
        }
        let wide = std::slice::from_raw_parts(ptr, len).to_vec();
        GlobalUnlock(h);
        CloseClipboard();
        let text = String::from_utf16_lossy(&wide);
        Ok(if text.is_empty() { None } else { Some(text) })
    }
}

fn write_clipboard_direct(text: &str) -> Result<(), (u8, String)> {
    let clean: String = text.chars().filter(|&c| c != '\0').collect();
    let wide = to_wide(&clean);
    let byte_len = wide.len() * 2;
    unsafe {
        let mut opened = false;
        for _ in 0..8 {
            if OpenClipboard(null_mut()) != 0 {
                opened = true;
                break;
            }
            thread::sleep(Duration::from_millis(12));
        }
        if !opened {
            return Err((SHARING_ERR_IO, "Windows clipboard is busy".to_string()));
        }
        EmptyClipboard();
        let hmem = GlobalAlloc(GMEM_MOVEABLE, byte_len);
        if hmem.is_null() {
            CloseClipboard();
            return Err((SHARING_ERR_IO, "Out of memory allocating clipboard buffer".to_string()));
        }
        let ptr = GlobalLock(hmem) as *mut u16;
        if ptr.is_null() {
            GlobalFree(hmem);
            CloseClipboard();
            return Err((SHARING_ERR_IO, "Failed to lock clipboard buffer".to_string()));
        }
        std::ptr::copy_nonoverlapping(wide.as_ptr(), ptr, wide.len());
        GlobalUnlock(hmem);
        if SetClipboardData(CF_UNICODETEXT, hmem).is_null() {
            GlobalFree(hmem);
            CloseClipboard();
            return Err((SHARING_ERR_IO, "SetClipboardData failed".to_string()));
        }
        CloseClipboard();
        Ok(())
    }
}

/// Entry point invoked in Session 1 by the Windows Service via `--win-clip-get` / `--win-clip-set`.
/// Exits non-zero on failure so the parent Session-0 service surfaces clipboard errors accurately.
pub fn run_win_clipboard_cli(is_set: bool) {
    if is_set {
        let mut buf = Vec::new();
        if std::io::stdin()
            .take((MAX_CLIPBOARD_BYTES + 16) as u64)
            .read_to_end(&mut buf)
            .is_err()
        {
            std::process::exit(1);
        }
        let Ok(text) = std::str::from_utf8(&buf) else {
            std::process::exit(1);
        };
        if write_clipboard_direct(text).is_err() {
            std::process::exit(2);
        }
    } else {
        match read_clipboard_direct() {
            Ok(Some(text)) => {
                // Cap emitted bytes to MAX_CLIPBOARD_BYTES + 1 so large UTF-8 clipboards never
                // overflow the 64 KiB pipe and trigger BrokenPipe / exit(1) (masking TOO_LARGE).
                let out_bytes: &[u8] = if text.len() > MAX_CLIPBOARD_BYTES {
                    let mut end = MAX_CLIPBOARD_BYTES + 1;
                    while end < text.len() && !text.is_char_boundary(end) {
                        end += 1;
                    }
                    &text.as_bytes()[..end.min(MAX_CLIPBOARD_BYTES + 4)]
                } else {
                    text.as_bytes()
                };
                if std::io::stdout().write_all(out_bytes).is_err() {
                    std::process::exit(1);
                }
                let _ = std::io::stdout().flush();
            }
            Ok(None) => {}
            Err(_) => std::process::exit(2),
        }
    }
}

fn run_session_clipboard_helper(
    flag: &str,
    stdin_bytes: Option<&[u8]>,
) -> Result<Vec<u8>, (u8, String)> {
    let _serial = CLIP_HELPER_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let exe = std::env::current_exe().map_err(|e| (SHARING_ERR_IO, e.to_string()))?;
    let sess = unsafe { WTSGetActiveConsoleSessionId() };
    if sess == 0xFFFF_FFFF {
        return Err((
            SHARING_ERR_IO,
            "No active desktop session for clipboard".to_string(),
        ));
    }
    unsafe {
        let mut user_token: HANDLE = null_mut();
        if WTSQueryUserToken(sess, &mut user_token) == 0 || user_token.is_null() {
            return Err((
                SHARING_ERR_IO,
                "Could not access desktop user session".to_string(),
            ));
        }
        let mut primary: HANDLE = null_mut();
        let dup_ok = DuplicateTokenEx(
            user_token,
            MAXIMUM_ALLOWED,
            null_mut(),
            SECURITY_IMPERSONATION,
            TOKEN_PRIMARY,
            &mut primary,
        );
        CloseHandle(user_token);
        if dup_ok == 0 || primary.is_null() {
            return Err((SHARING_ERR_IO, "Could not duplicate user token".to_string()));
        }

        let sa = SecurityAttributes {
            n_length: std::mem::size_of::<SecurityAttributes>() as u32,
            lp_security_descriptor: null_mut(),
            b_inherit_handle: 1,
        };
        let (mut in_r, mut in_w) = (null_mut(), null_mut());
        let (mut out_r, mut out_w) = (null_mut(), null_mut());
        // Allocate 65536-byte pipe buffers so 60 KB clipboards never deadlock WriteFile before ReadFile
        if CreatePipe(&mut in_r, &mut in_w, &sa, 65_536) == 0
            || CreatePipe(&mut out_r, &mut out_w, &sa, 65_536) == 0
        {
            if !in_r.is_null() {
                CloseHandle(in_r);
            }
            if !in_w.is_null() {
                CloseHandle(in_w);
            }
            if !out_r.is_null() {
                CloseHandle(out_r);
            }
            if !out_w.is_null() {
                CloseHandle(out_w);
            }
            CloseHandle(primary);
            return Err((SHARING_ERR_IO, "Pipe creation failed".to_string()));
        }
        // Parent ends must NOT be inherited by child
        SetHandleInformation(in_w, HANDLE_FLAG_INHERIT, 0);
        SetHandleInformation(out_r, HANDLE_FLAG_INHERIT, 0);

        let cmd = format!("\"{}\" {}", exe.display(), flag);
        let mut cmd_w = to_wide(&cmd);
        let mut desktop_w = to_wide("winsta0\\default");
        let mut si: STARTUPINFOW = std::mem::zeroed();
        si.cb = std::mem::size_of::<STARTUPINFOW>() as u32;
        si.lpDesktop = desktop_w.as_mut_ptr();
        si.dwFlags = STARTF_USESTDHANDLES;
        si.hStdInput = in_r;
        si.hStdOutput = out_w;
        si.hStdError = null_mut();
        let mut pi: PROCESS_INFORMATION = std::mem::zeroed();

        let ok = CreateProcessAsUserW(
            primary,
            null(),
            cmd_w.as_mut_ptr(),
            null_mut(),
            null_mut(),
            1, // inherit pipe ends
            CREATE_NO_WINDOW,
            null_mut(),
            null(),
            &si,
            &mut pi,
        );
        CloseHandle(primary);
        CloseHandle(in_r);
        CloseHandle(out_w);
        if ok == 0 {
            CloseHandle(in_w);
            CloseHandle(out_r);
            return Err((
                SHARING_ERR_IO,
                "Failed to launch desktop clipboard helper".to_string(),
            ));
        }

        // Write stdin on a short helper thread so large writes can never deadlock against stdout reads
        let stdin_payload = stdin_bytes.map(|b| b.to_vec());
        let in_w_raw = in_w as usize;
        let writer_handle = thread::spawn(move || {
            let h = in_w_raw as HANDLE;
            if let Some(data) = stdin_payload {
                let mut offset = 0usize;
                while offset < data.len() {
                    let mut written: u32 = 0;
                    let chunk = (data.len() - offset).min(16_384) as u32;
                    if WriteFile(
                        h,
                        data.as_ptr().add(offset),
                        chunk,
                        &mut written,
                        null_mut(),
                    ) == 0
                        || written == 0
                    {
                        break;
                    }
                    offset += written as usize;
                }
            }
            CloseHandle(h);
        });

        // Bounded read + watchdog termination if child hangs > 3 s
        let proc_raw = pi.hProcess as usize;
        let done_flag = std::sync::Arc::new(AtomicBool::new(false));
        let done_wd = done_flag.clone();
        let watchdog = thread::spawn(move || {
            for _ in 0..60 {
                if done_wd.load(Ordering::Acquire) {
                    return;
                }
                thread::sleep(Duration::from_millis(50));
            }
            if !done_wd.load(Ordering::Acquire) {
                TerminateProcess(proc_raw as HANDLE, 1);
            }
        });

        let mut out = Vec::new();
        let mut tmp = [0u8; 4096];
        loop {
            let mut read_n: u32 = 0;
            if ReadFile(
                out_r,
                tmp.as_mut_ptr(),
                tmp.len() as u32,
                &mut read_n,
                null_mut(),
            ) == 0
                || read_n == 0
            {
                break;
            }
            if out.len() + read_n as usize > MAX_CLIPBOARD_BYTES + 2048 {
                let remain = (MAX_CLIPBOARD_BYTES + 2048).saturating_sub(out.len());
                out.extend_from_slice(&tmp[..remain]);
                break;
            }
            out.extend_from_slice(&tmp[..read_n as usize]);
        }
        CloseHandle(out_r);
        let _ = writer_handle.join();

        let waited = WaitForSingleObject(pi.hProcess, 3000);
        if waited != WAIT_OBJECT_0 {
            TerminateProcess(pi.hProcess, 1);
            WaitForSingleObject(pi.hProcess, 500);
        }
        done_flag.store(true, Ordering::Release);
        let _ = watchdog.join();

        let mut exit_code: u32 = 1;
        let got_code = GetExitCodeProcess(pi.hProcess, &mut exit_code) != 0;
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);

        if !got_code || exit_code != 0 {
            return Err((
                SHARING_ERR_IO,
                "Windows clipboard is unavailable or busy".to_string(),
            ));
        }
        Ok(out)
    }
}
