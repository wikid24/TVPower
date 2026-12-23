//! Persistent always-on-top PIN dialog, live connection logs viewer, and Windows self-updater.

#![allow(non_snake_case, non_camel_case_types)]

use super::ffi::*;
use super::service::*;
use super::tray::*;
use super::{service_tokens_path, user_tokens_path};
use crate::auth::generate_secret_hex;
use crate::updater;
use core::ffi::c_void;
use std::os::windows::process::CommandExt;
use std::path::PathBuf;
use std::process::Command;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::Duration;

// ── Persistent Always-On-Top PIN Dialog (Dark OLED Theme) ────────────────────

pub(super) const PIN_WND_CLASS: &str = "TVPowerPinDialog";

pub(super) fn format_pin_spaced(pin: &str) -> String {
    if pin.is_ascii() && pin.len() == 6 {
        format!("{}  {}", &pin[..3], &pin[3..])
    } else {
        pin.to_string()
    }
}

pub(super) unsafe fn register_window_class(
    hinst: HINSTANCE,
    name: &str,
    style: u32,
    wnd_proc: unsafe extern "system" fn(HWND, u32, WPARAM, LPARAM) -> LRESULT,
    bg: HBRUSH,
) {
    let cls = to_wide(name);
    let wc = WNDCLASSW {
        style,
        lpfnWndProc: Some(wnd_proc),
        cbClsExtra: 0,
        cbWndExtra: 0,
        hInstance: hinst,
        hIcon: null_mut(),
        hCursor: null_mut(),
        hbrBackground: bg,
        lpszMenuName: null(),
        lpszClassName: cls.as_ptr(),
    };
    RegisterClassW(&wc);
}

/// Returns true when a fullscreen game/video/presentation or Busy/DND state is active,
/// so automatic pairing popups never Alt-Tab or steal focus over the user's app.
fn is_fullscreen_or_busy() -> bool {
    const QUNS_BUSY: u32 = 2;
    const QUNS_RUNNING_D3D_FULL_SCREEN: u32 = 3;
    const QUNS_PRESENTATION_MODE: u32 = 4;
    let mut state: u32 = 0;
    let hr = unsafe { SHQueryUserNotificationState(&mut state) };
    hr == 0 && matches!(state, QUNS_BUSY | QUNS_RUNNING_D3D_FULL_SCREEN | QUNS_PRESENTATION_MODE)
}

pub(super) fn show_or_update_pin_window(user_initiated: bool) {
    let (hwnd_tray, existing, icon, pin, who) = {
        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref st) = *guard else { return };
        (
            st.hwnd,
            st.pin_hwnd,
            st.icon_running,
            st.active_pin.clone(),
            st.active_pin_who.clone(),
        )
    };
    if pin.is_empty() {
        if !existing.is_null() {
            close_pin_window();
        }
        return;
    }
    // Never steal focus over a fullscreen game or video on an unsolicited pairing request;
    // keep the PIN accessible via the tray menu and send a quiet taskbar notification instead.
    if !user_initiated && existing.is_null() && is_fullscreen_or_busy() {
        let body = if who.is_empty() {
            format!("PIN: {} — click the tray icon to view or decline.", format_pin_spaced(&pin))
        } else {
            format!("{} requested pairing (PIN: {}). Click the tray icon to view or decline.", who, format_pin_spaced(&pin))
        };
        add_or_update_tray_icon(
            hwnd_tray,
            icon,
            "TV Power Server · Pairing PIN waiting",
            Some(("TV Power — Pairing Request", &body)),
            true,
        );
        schedule_tray_trim();
        return;
    }
    unsafe {
        if !existing.is_null() {
            InvalidateRect(existing, null(), 1);
            if user_initiated {
                ShowWindow(existing, SW_RESTORE);
                SetForegroundWindow(existing);
            }
            FlashWindow(existing, 1);
            return;
        }
        let hinst = GetModuleHandleW(null());
        let w = 390;
        let h = 265;
        let sx = GetSystemMetrics(SM_CXSCREEN);
        let sy = GetSystemMetrics(SM_CYSCREEN);
        let x = ((sx - w) / 2).max(40);
        let y = ((sy - h) / 2).max(40);

        let hwnd = CreateWindowExW(
            WS_EX_TOPMOST,
            to_wide(PIN_WND_CLASS).as_ptr(),
            to_wide("TV Power — Pairing PIN").as_ptr(),
            WS_POPUP | WS_CAPTION | WS_SYSMENU | WS_VISIBLE,
            x,
            y,
            w,
            h,
            null_mut(),
            null_mut(),
            hinst,
            null_mut(),
        );
        if hwnd.is_null() {
            return;
        }
        SendMessageW(hwnd, WM_SETICON, 0, icon as LPARAM);
        SendMessageW(hwnd, WM_SETICON, 1, icon as LPARAM);

        let btn_dismiss = CreateWindowExW(
            0,
            to_wide("BUTTON").as_ptr(),
            to_wide("Dismiss").as_ptr(),
            WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_DEFPUSHBUTTON,
            46,
            175,
            132,
            36,
            hwnd,
            IDC_PIN_DISMISS as HMENU,
            hinst,
            null_mut(),
        );
        let btn_decline = CreateWindowExW(
            0,
            to_wide("BUTTON").as_ptr(),
            to_wide("Decline (15m)").as_ptr(),
            WS_CHILD | WS_VISIBLE | WS_TABSTOP,
            194,
            175,
            136,
            36,
            hwnd,
            IDC_PIN_DECLINE as HMENU,
            hinst,
            null_mut(),
        );
        let btn_font = create_ui_font(15, 600, "Segoe UI");
        if !btn_font.is_null() {
            SendMessageW(btn_dismiss, WM_SETFONT, btn_font as WPARAM, 1);
            SendMessageW(btn_decline, WM_SETFONT, btn_font as WPARAM, 1);
        }

        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
            if !st.pin_btn_font.is_null() {
                DeleteObject(st.pin_btn_font);
            }
            st.pin_hwnd = hwnd;
            st.pin_btn_font = btn_font;
        } else if !btn_font.is_null() {
            DeleteObject(btn_font);
        }
        ShowWindow(hwnd, SW_SHOW);
        UpdateWindow(hwnd);
        SetForegroundWindow(hwnd);
        FlashWindow(hwnd, 1);
    }
}

pub(super) fn close_pin_window() {
    let (hwnd, font) = {
        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref mut st) = *guard {
            let h = st.pin_hwnd;
            let f = st.pin_btn_font;
            st.pin_hwnd = null_mut();
            st.pin_btn_font = null_mut();
            (h, f)
        } else {
            (null_mut(), null_mut())
        }
    };
    if !hwnd.is_null() {
        unsafe {
            DestroyWindow(hwnd);
        }
    }
    if !font.is_null() {
        unsafe {
            DeleteObject(font);
        }
    }
    trim_working_set();
    schedule_tray_trim();
}

pub(super) unsafe extern "system" fn pin_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wParam: WPARAM,
    lParam: LPARAM,
) -> LRESULT {
    match msg {
        WM_PAINT => {
            let (pin, who, ip) = {
                let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                if let Some(ref st) = *guard {
                    (st.active_pin.clone(), st.active_pin_who.clone(), st.lan_ip.clone())
                } else {
                    (String::new(), String::new(), String::new())
                }
            };
            let mut ps: PAINTSTRUCT = core::mem::zeroed();
            let hdc = BeginPaint(hwnd, &mut ps);
            let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
            GetClientRect(hwnd, &mut rc);

            // Dark OLED background (#121212)
            let bg_brush = CreateSolidBrush(0x0012_1212);
            FillRect(hdc, &rc, bg_brush);
            DeleteObject(bg_brush);

            SetBkMode(hdc, TRANSPARENT);

            // Header subtitle
            let header_font = create_ui_font(17, 600, "Segoe UI");
            let old_font = SelectObject(hdc, header_font);
            SetTextColor(hdc, 0x00E5_E5EA);
            let mut rc_hdr = RECT { left: 16, top: 16, right: rc.right - 16, bottom: 44 };
            let hdr_text = if who.is_empty() {
                "Pairing Request".to_string()
            } else {
                format!("Pairing request from {}", who)
            };
            let hdr_w = to_wide(&hdr_text);
            DrawTextW(hdc, hdr_w.as_ptr(), -1, &mut rc_hdr, DT_CENTER | DT_SINGLELINE | DT_VCENTER);

            // Rounded PIN surface box (#1E1E22 with subtle border #34343A)
            let card_brush = CreateSolidBrush(0x0022_1E1E);
            let card_pen = CreatePen(0, 1, 0x003A_3434);
            let old_brush = SelectObject(hdc, card_brush);
            let old_pen = SelectObject(hdc, card_pen);
            RoundRect(hdc, 28, 52, rc.right - 28, 126, 16, 16);
            SelectObject(hdc, old_brush);
            SelectObject(hdc, old_pen);
            DeleteObject(card_brush);
            DeleteObject(card_pen);

            // Huge crisp spaced 6-digit PIN
            let pin_font = create_ui_font(48, 700, "Segoe UI");
            SelectObject(hdc, pin_font);
            SetTextColor(hdc, 0x00FF_FFFF);
            let mut rc_pin = RECT { left: 28, top: 52, right: rc.right - 28, bottom: 126 };
            let pin_display = to_wide(&format_pin_spaced(&pin));
            DrawTextW(hdc, pin_display.as_ptr(), -1, &mut rc_pin, DT_CENTER | DT_SINGLELINE | DT_VCENTER);

            // Helper caption
            let sub_font = create_ui_font(14, 400, "Segoe UI");
            SelectObject(hdc, sub_font);
            SetTextColor(hdc, 0x00A0_9A96);
            let mut rc_sub = RECT { left: 20, top: 134, right: rc.right - 20, bottom: 168 };
            let sub_text = format!(
                "Enter this code in TV Power on your phone (PC IP: {}).\nCloses automatically once paired.",
                ip
            );
            let sub_w = to_wide(&sub_text);
            DrawTextW(hdc, sub_w.as_ptr(), -1, &mut rc_sub, DT_CENTER | DT_WORDBREAK);

            SelectObject(hdc, old_font);
            DeleteObject(header_font);
            DeleteObject(pin_font);
            DeleteObject(sub_font);

            EndPaint(hwnd, &ps);
            0
        }
        WM_COMMAND => {
            match wParam & 0xFFFF {
                IDC_PIN_DISMISS => close_pin_window(),
                IDC_PIN_DECLINE => decline_active_pairing(),
                _ => {}
            }
            0
        }
        WM_KEYDOWN => {
            if wParam == VK_ESCAPE || wParam == VK_RETURN {
                close_pin_window();
            }
            0
        }
        WM_CLOSE => {
            close_pin_window();
            0
        }
        WM_DESTROY => {
            if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
                if st.pin_hwnd == hwnd {
                    st.pin_hwnd = null_mut();
                    if !st.pin_btn_font.is_null() {
                        DeleteObject(st.pin_btn_font);
                        st.pin_btn_font = null_mut();
                    }
                }
            }
            0
        }
        _ => DefWindowProcW(hwnd, msg, wParam, lParam),
    }
}

// ── Live Connection Logs Viewer Window ───────────────────────────────────────

pub(super) const LOG_WND_CLASS: &str = "TVPowerLogWindow";

fn fetch_current_logs_text() -> String {
    let (svc_mode, local_log) = {
        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref st) = *guard else {
            return String::new();
        };
        (st.service_mode, st.log.clone())
    };
    if svc_mode {
        if let Some(text) = query_service_logs() {
            return text;
        }
    }
    local_log.dump_crlf()
}

pub(super) fn refresh_log_edit_box(force: bool) {
    let text = fetch_current_logs_text();
    let edit = {
        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref mut st) = *guard else { return };
        if st.log_edit_hwnd.is_null() {
            return;
        }
        if !force && st.log_last_text == text {
            return;
        }
        st.log_last_text = text.clone();
        st.log_edit_hwnd
    };
    unsafe {
        let wide = to_wide(&text);
        SetWindowTextW(edit, wide.as_ptr());
        let len = wide.len().saturating_sub(1);
        SendMessageW(edit, EM_SETSEL, len, len as LPARAM);
        SendMessageW(edit, EM_SCROLLCARET, 0, 0);
    }
}

pub(super) fn open_or_focus_log_window() {
    let (existing, icon) = {
        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref st) = *guard else { return };
        (st.log_hwnd, st.icon_running)
    };
    unsafe {
        if !existing.is_null() {
            refresh_log_edit_box(true);
            ShowWindow(existing, SW_RESTORE);
            SetForegroundWindow(existing);
            return;
        }
        let hinst = GetModuleHandleW(null());
        let w = 680;
        let h = 440;
        let sx = GetSystemMetrics(SM_CXSCREEN);
        let sy = GetSystemMetrics(SM_CYSCREEN);
        let x = ((sx - w) / 2).max(40);
        let y = ((sy - h) / 2).max(40);

        let hwnd = CreateWindowExW(
            0,
            to_wide(LOG_WND_CLASS).as_ptr(),
            to_wide("TV Power PC Server — Connection Logs").as_ptr(),
            WS_OVERLAPPEDWINDOW | WS_VISIBLE,
            x,
            y,
            w,
            h,
            null_mut(),
            null_mut(),
            hinst,
            null_mut(),
        );
        if hwnd.is_null() {
            return;
        }
        SendMessageW(hwnd, WM_SETICON, 0, icon as LPARAM);
        SendMessageW(hwnd, WM_SETICON, 1, icon as LPARAM);

        let edit = CreateWindowExW(
            WS_EX_CLIENTEDGE,
            to_wide("EDIT").as_ptr(),
            to_wide("").as_ptr(),
            WS_CHILD | WS_VISIBLE | WS_VSCROLL | WS_HSCROLL | ES_MULTILINE | ES_AUTOVSCROLL | ES_AUTOHSCROLL | ES_READONLY,
            12,
            12,
            640,
            340,
            hwnd,
            IDC_LOG_EDIT as HMENU,
            hinst,
            null_mut(),
        );
        let mono_font = create_ui_font(15, 400, "Consolas");
        if !mono_font.is_null() {
            SendMessageW(edit, WM_SETFONT, mono_font as WPARAM, 1);
        }

        let ui_font = create_ui_font(15, 400, "Segoe UI");
        for (id, label, bx) in [
            (IDC_LOG_REFRESH, "Refresh", 12),
            (IDC_LOG_COPY, "Copy All", 112),
            (IDC_LOG_CLEAR, "Clear", 212),
            (IDC_LOG_CLOSE, "Close", 552),
        ] {
            let b = CreateWindowExW(
                0,
                to_wide("BUTTON").as_ptr(),
                to_wide(label).as_ptr(),
                WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_PUSHBUTTON,
                bx,
                362,
                92,
                30,
                hwnd,
                id as HMENU,
                hinst,
                null_mut(),
            );
            if !ui_font.is_null() {
                SendMessageW(b, WM_SETFONT, ui_font as WPARAM, 1);
            }
        }

        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
            if !st.log_mono_font.is_null() {
                DeleteObject(st.log_mono_font);
            }
            if !st.log_ui_font.is_null() {
                DeleteObject(st.log_ui_font);
            }
            st.log_hwnd = hwnd;
            st.log_edit_hwnd = edit;
            st.log_mono_font = mono_font;
            st.log_ui_font = ui_font;
            st.log_last_text.clear();
        } else {
            if !mono_font.is_null() {
                DeleteObject(mono_font);
            }
            if !ui_font.is_null() {
                DeleteObject(ui_font);
            }
        }
        layout_log_window(hwnd);
        refresh_log_edit_box(true);
        SetTimer(hwnd, LOG_TIMER_ID, 1000, None);
        ShowWindow(hwnd, SW_SHOW);
        UpdateWindow(hwnd);
        SetForegroundWindow(hwnd);
    }
}

unsafe fn layout_log_window(hwnd: HWND) {
    let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
    GetClientRect(hwnd, &mut rc);
    let w = (rc.right - rc.left).max(280);
    let h = (rc.bottom - rc.top).max(160);
    let edit_h = (h - 58).max(80);
    let btn_y = h - 38;
    let edit = {
        TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()).as_ref().map(|s| s.log_edit_hwnd).unwrap_or(null_mut())
    };
    if !edit.is_null() {
        MoveWindow(edit, 10, 10, w - 20, edit_h, 1);
    }
    let btn_specs = [
        (IDC_LOG_REFRESH, 10),
        (IDC_LOG_COPY, 110),
        (IDC_LOG_CLEAR, 210),
        (IDC_LOG_CLOSE, (w - 102).max(310)),
    ];
    for (id, bx) in btn_specs {
        let child = GetDlgItem(hwnd, id as i32);
        if !child.is_null() {
            MoveWindow(child, bx, btn_y, 92, 28, 1);
        }
    }
}

unsafe fn copy_text_to_clipboard(hwnd: HWND, text: &str) {
    if OpenClipboard(hwnd) == 0 {
        return;
    }
    EmptyClipboard();
    let wide = to_wide(text);
    let byte_len = wide.len() * 2;
    let hmem = GlobalAlloc(GMEM_MOVEABLE, byte_len);
    if !hmem.is_null() {
        let ptr = GlobalLock(hmem) as *mut u16;
        if !ptr.is_null() {
            core::ptr::copy_nonoverlapping(wide.as_ptr(), ptr, wide.len());
            GlobalUnlock(hmem);
            if SetClipboardData(CF_UNICODETEXT, hmem).is_null() {
                GlobalFree(hmem);
            }
        } else {
            GlobalFree(hmem);
        }
    }
    CloseClipboard();
}

pub(super) unsafe extern "system" fn log_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wParam: WPARAM,
    lParam: LPARAM,
) -> LRESULT {
    match msg {
        WM_SIZE => {
            layout_log_window(hwnd);
            0
        }
        WM_TIMER => {
            if wParam == LOG_TIMER_ID {
                refresh_log_edit_box(false);
            }
            0
        }
        WM_COMMAND => {
            match wParam & 0xFFFF {
                IDC_LOG_REFRESH => refresh_log_edit_box(true),
                IDC_LOG_COPY => {
                    let txt = fetch_current_logs_text();
                    copy_text_to_clipboard(hwnd, &txt);
                }
                IDC_LOG_CLEAR => {
                    let svc_mode = {
                        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                        if let Some(ref st) = *guard {
                            if !st.service_mode {
                                st.log.clear();
                            }
                            st.service_mode
                        } else {
                            false
                        }
                    };
                    if svc_mode {
                        let _ = query_service_ipc("CLEAR_LOGS");
                    }
                    refresh_log_edit_box(true);
                }
                IDC_LOG_CLOSE => {
                    DestroyWindow(hwnd);
                }
                _ => {}
            }
            0
        }
        WM_CLOSE => {
            DestroyWindow(hwnd);
            0
        }
        WM_DESTROY => {
            KillTimer(hwnd, LOG_TIMER_ID);
            if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
                if st.log_hwnd == hwnd {
                    st.log_hwnd = null_mut();
                    st.log_edit_hwnd = null_mut();
                    if !st.log_mono_font.is_null() {
                        DeleteObject(st.log_mono_font);
                        st.log_mono_font = null_mut();
                    }
                    if !st.log_ui_font.is_null() {
                        DeleteObject(st.log_ui_font);
                        st.log_ui_font = null_mut();
                    }
                    st.log_last_text.clear();
                    st.log_last_text.shrink_to_fit();
                }
            }
            trim_working_set();
            schedule_tray_trim();
            0
        }
        _ => DefWindowProcW(hwnd, msg, wParam, lParam),
    }
}

pub(super) unsafe fn create_ui_font(height: i32, weight: i32, face: &str) -> *mut c_void {
    CreateFontW(
        -height,
        0,
        0,
        0,
        weight,
        0,
        0,
        0,
        1, // DEFAULT_CHARSET
        0,
        0,
        5, // CLEARTYPE_QUALITY
        0,
        to_wide(face).as_ptr(),
    )
}


// ── Windows Self-Updater (GitHub Releases via WinHTTP) ──────────────────────

static UPDATE_IN_FLIGHT: AtomicBool = AtomicBool::new(false);

fn first_run_marker_path() -> PathBuf {
    user_tokens_path()
        .parent()
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir)
        .join("first_run_prompted")
}

/// On the very first launch in User Mode, briefly offers the optional one-time Windows Service
/// setup so the user knows how to control apps requiring admin rights, UAC prompts, and the login screen.
pub(super) fn maybe_prompt_first_run_service(hwnd_raw: usize, service_active: bool) {
    let marker = first_run_marker_path();
    if marker.exists() {
        return;
    }
    if let Some(parent) = marker.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = std::fs::write(&marker, b"1");
    if service_active {
        return;
    }
    let _ = thread::spawn(move || {
        thread::sleep(Duration::from_millis(350));
        let msg = "TV Power PC Server is now running in your taskbar tray.\n\n\
                   Would you like to install the optional Windows Service?\n\
                   • One-time setup — never asks for admin rights again, even after reboots\n\
                   • Lets your phone control apps that require administrator rights, UAC prompts, and the Windows login screen\n\
                   • Can be uninstalled anytime in 1 click from the tray icon\n\n\
                   Click \"No\" to stay in standard User Mode without admin rights.";
        if ask_yes_no_box("TV Power PC Server — One-Time Setup", msg) {
            install_service_keeping_tray(hwnd_raw);
        }
    });
}

pub(super) fn msg_box(title: &str, text: &str, flags: u32) -> i32 {
    unsafe { MessageBoxW(null_mut(), to_wide(text).as_ptr(), to_wide(title).as_ptr(), flags) }
}

pub(super) fn ask_yes_no_box(title: &str, text: &str) -> bool {
    const MB_YESNO_INFO: u32 = 0x0000_0004 | 0x0000_0040 | 0x0001_0000;
    msg_box(title, text, MB_YESNO_INFO) == 6
}

pub(super) fn ask_warning_yes_no_box(title: &str, text: &str) -> bool {
    // MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2 | MB_SETFOREGROUND
    const MB_YESNO_WARN_DEFAULT_NO: u32 = 0x0000_0004 | 0x0000_0030 | 0x0000_0100 | 0x0001_0000;
    msg_box(title, text, MB_YESNO_WARN_DEFAULT_NO) == 6
}

pub fn run_standalone_update_check() {
    perform_windows_update_check(None);
}

pub(super) fn check_for_updates_async(tray_hwnd: Option<usize>) {
    if UPDATE_IN_FLIGHT.swap(true, Ordering::SeqCst) {
        return;
    }
    let _ = thread::spawn(move || {
        perform_windows_update_check(tray_hwnd);
        UPDATE_IN_FLIGHT.store(false, Ordering::SeqCst);
    });
}

pub(super) fn log_tray_msg(msg: &str) {
    if let Ok(guard) = TRAY_STATE.lock() {
        if let Some(ref st) = *guard {
            st.log.push(msg);
        }
    }
}

fn perform_windows_update_check(tray_hwnd: Option<usize>) {
    log_tray_msg("Checking GitHub for TV Power PC Server updates...");
    let info = match updater::fetch_latest_release() {
        Ok(i) => i,
        Err(e) => {
            log_tray_msg(&format!("Update check failed: {}", e));
            show_info_box(
                "TV Power PC Server — Update Check",
                &format!("Could not check for updates:\n{}", e),
            );
            return;
        }
    };

    if !updater::is_newer(&info.version, updater::CURRENT_VERSION) {
        log_tray_msg(&format!(
            "Up to date (installed v{}, latest v{}).",
            updater::CURRENT_VERSION, info.version
        ));
        show_info_box(
            "TV Power PC Server — Up to Date",
            &format!(
                "You are already running the latest version (v{}).",
                updater::CURRENT_VERSION
            ),
        );
        return;
    }

    let Some((_, exe_url)) = info.find_asset(|name| {
        let lower = name.to_ascii_lowercase();
        lower.ends_with(".exe") && lower.contains("tvpower-server")
    }) else {
        show_info_box(
            "TV Power PC Server — Update Available",
            &format!(
                "TV Power v{} is available (installed: v{}).\n\n\
                 Download it from:\n{}",
                info.version, updater::CURRENT_VERSION, info.html_url
            ),
        );
        return;
    };

    let prompt = format!(
        "A new version of TV Power PC Server is available!\n\n\
         Installed: v{}\n\
         Available: v{}\n\n\
         Download and install the update now?",
        updater::CURRENT_VERSION, info.version
    );
    if !ask_yes_no_box("TV Power PC Server — Update Available", &prompt) {
        return;
    }

    // Download into a private per-user randomized staging directory (not shared %TEMP%)
    let staging_dir = std::env::var("LOCALAPPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(|_| std::env::temp_dir())
        .join("TVPowerServer")
        .join("updates")
        .join(&generate_secret_hex()[..16]);
    if let Err(e) = std::fs::create_dir_all(&staging_dir) {
        show_info_box("TV Power PC Server — Update Failed", &e.to_string());
        return;
    }
    let tmp_exe = staging_dir.join("tvpower-server-update.exe");
    log_tray_msg(&format!("Downloading v{} from GitHub...", info.version));
    if let Err(e) = updater::download_to_file(exe_url, &tmp_exe) {
        log_tray_msg(&format!("Update download failed: {}", e));
        show_info_box(
            "TV Power PC Server — Update Failed",
            &format!("Download failed:\n{}", e),
        );
        return;
    }

    // Validate Windows PE magic header ('MZ') before executing
    let valid_pe = std::fs::read(&tmp_exe)
        .ok()
        .map(|b| b.len() > 50_000 && b[0] == b'M' && b[1] == b'Z')
        .unwrap_or(false);
    if !valid_pe {
        let _ = std::fs::remove_file(&tmp_exe);
        show_info_box(
            "TV Power PC Server — Update Failed",
            "Downloaded file did not verify as a valid Windows executable.",
        );
        return;
    }

    let cur_exe = match std::env::current_exe() {
        Ok(p) => p,
        Err(e) => {
            show_info_box("TV Power PC Server — Update Failed", &e.to_string());
            return;
        }
    };

    // Stop user-mode local server first so ports are released immediately
    if let Ok(mut guard) = TRAY_STATE.lock() {
        if let Some(ref mut st) = *guard {
            if let Some(srv) = st.local_server.take() {
                srv.stop();
            }
        }
    }

    if is_service_installed() {
        // Run the NEW downloaded binary elevated with --install-service so it replaces
        // C:\ProgramData\TVPowerServer\tvpower-server.exe and restarts TVPowerPcService.
        let verb = to_wide("runas");
        let file = to_wide(&tmp_exe.display().to_string());
        let params = to_wide("--install-service --quiet");
        unsafe {
            ShellExecuteW(
                null_mut(),
                verb.as_ptr(),
                file.as_ptr(),
                params.as_ptr(),
                null(),
                SW_HIDE,
            );
        }
        let svc_exe = service_tokens_path()
            .parent()
            .unwrap()
            .join("tvpower-server.exe");
        // Spawn the new binary directly (no cmd.exe shell interpolation) to replace/relaunch tray
        if cur_exe == svc_exe {
            let _ = Command::new(&tmp_exe)
                .creation_flags(CREATE_NO_WINDOW)
                .args(["--apply-update", "4500", &svc_exe.to_string_lossy()])
                .spawn();
        } else {
            let _ = Command::new(&tmp_exe)
                .creation_flags(CREATE_NO_WINDOW)
                .args(["--apply-update", "3500", &cur_exe.to_string_lossy(), "--copy"])
                .spawn();
        }
    } else {
        // User Mode: spawn the new binary directly (no cmd.exe) to wait, replace exe, and relaunch
        let _ = Command::new(&tmp_exe)
            .creation_flags(CREATE_NO_WINDOW)
            .args(["--apply-update", "1500", &cur_exe.to_string_lossy(), "--copy"])
            .spawn();
    }

    if let Some(h) = tray_hwnd {
        unsafe {
            PostMessageW(h as HWND, WM_QUIT_FOR_UPDATE, 0, 0);
        }
    }
}

/// Safe shell-free self-update helper invoked by the newly downloaded binary (`--apply-update`).
/// Waits briefly for the previous tray process to exit, replaces `target_exe` if requested,
/// and relaunches `target_exe` directly via `Command::new` (zero cmd.exe interpolation).
pub fn apply_self_update(delay_ms: u64, target_exe: &str, copy_self: bool) {
    thread::sleep(Duration::from_millis(delay_ms));
    let dst = PathBuf::from(target_exe);
    if copy_self {
        if let Ok(self_exe) = std::env::current_exe() {
            if self_exe != dst {
                for _ in 0..8 {
                    if replace_exe_safe(&self_exe, &dst).is_ok() {
                        break;
                    }
                    thread::sleep(Duration::from_millis(350));
                }
            }
        }
    }
    if dst.exists() {
        let _ = Command::new(&dst).spawn();
    }
}

