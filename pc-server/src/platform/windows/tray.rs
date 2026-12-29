//! Native Win32 taskbar tray icon, context menu, and tray app lifecycle.

#![allow(non_snake_case, non_camel_case_types)]

use super::dialogs::*;
use super::ffi::*;
use super::input::WinDirectInjector;
use super::service::*;
use super::{hostname, service_tokens_path, user_tokens_path};
use crate::auth::AuthStore;
use crate::i18n::{fmt1, fmt2, fmt4, t, Str};
use crate::server::{
    local_lan_ip, start_server_with_sharing_overrides, LogBuffer, ServerHandle, ServerNotice,
};
use crate::sharing::{fallback_default_share_dir, SharingCliOverrides, SharingController};
use crate::updater;
use core::ffi::c_void;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicU32, AtomicU64, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// Countdown (in 500 ms poller ticks) to trim the tray process's working set after any popup
/// menu, MessageBox, or ShellExecuteW call pulls Windows Shell/UXTheme pages into RAM.
static PENDING_TRIM_TICKS: AtomicU8 = AtomicU8::new(0);
/// Epoch seconds of the last passive Windows Firewall status check (rate-limited to 60 s).
static LAST_FW_CHECK_SECS: AtomicU64 = AtomicU64::new(0);
/// Dynamic Win32 message ID for `"TaskbarCreated"` so the tray icon re-registers if Explorer restarts.
static TASKBAR_CREATED_MSG: AtomicU32 = AtomicU32::new(0);

pub(super) fn schedule_tray_trim() {
    PENDING_TRIM_TICKS.store(4, Ordering::Relaxed);
}

// ── Native Win32 Taskbar Tray Icon, Persistent PIN Dialog & Log Viewer ───────

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum IconBadge {
    Running,
    Stopped,
    Blocked,
}

pub(super) struct TrayAppState {
    pub(super) hwnd: HWND,
    pub(super) icon_running: HICON,
    pub(super) icon_stopped: HICON,
    pub(super) icon_blocked: HICON,
    pub(super) auth: Arc<AuthStore>,
    pub(super) log: Arc<LogBuffer>,
    pub(super) sharing_overrides: SharingCliOverrides,
    pub(super) local_server: Option<ServerHandle>,
    pub(super) service_mode: bool,
    pub(super) user_stopped: bool,
    pub(super) fw_blocked: bool,
    pub(super) fw_has_rules: bool,
    pub(super) pairing_locked: bool,
    pub(super) sharing_disabled: bool,
    pub(super) xfer_active: bool,
    pub(super) xfer_idx: u16,
    pub(super) xfer_total: u16,
    pub(super) xfer_pct: u8,
    pub(super) xfer_filename: String,
    pub(super) last_svc_notif_seq: u64,
    pub(super) paired_count: usize,
    pub(super) connected_name: String,
    pub(super) active_pin: String,
    pub(super) active_pin_who: String,
    pub(super) lan_ip: String,
    pub(super) pin_hwnd: HWND,
    pub(super) pin_btn_font: *mut c_void,
    pub(super) log_hwnd: HWND,
    pub(super) log_edit_hwnd: HWND,
    pub(super) log_mono_font: *mut c_void,
    pub(super) log_ui_font: *mut c_void,
    pub(super) log_last_text: String,
}

pub(super) static TRAY_STATE: Mutex<Option<TrayAppState>> = Mutex::new(None);
unsafe impl Send for TrayAppState {}

pub fn show_info_box(title: &str, text: &str) {
    msg_box(title, text, 0x0000_0040 | 0x0001_0000);
}

fn spawn_local_server(
    hwnd_raw: usize,
    auth: Arc<AuthStore>,
    log: Arc<LogBuffer>,
    sharing_overrides: SharingCliOverrides,
) -> std::io::Result<ServerHandle> {
    let backend = Arc::new(WinDirectInjector::new(false));
    start_server_with_sharing_overrides(
        auth,
        backend,
        hostname(),
        "windows",
        log,
        Arc::new(move |notice| {
            let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(ref mut st) = *guard {
                match notice {
                    ServerNotice::PairingPin { pin, client_name } => {
                        st.active_pin = pin;
                        st.active_pin_who = client_name;
                        unsafe {
                            PostMessageW(hwnd_raw as HWND, WM_NOTIFY_PIN, 0, 0);
                        }
                    }
                    ServerNotice::ClientConnected { client_name } => {
                        st.connected_name = client_name;
                        st.active_pin.clear();
                        unsafe {
                            PostMessageW(hwnd_raw as HWND, WM_CLIENT_CONNECTED, 0, 0);
                        }
                    }
                    ServerNotice::ClientDisconnected => {
                        st.connected_name.clear();
                        unsafe {
                            PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0);
                        }
                    }
                    ServerNotice::TransferStateChanged => {
                        unsafe {
                            PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0);
                        }
                    }
                }
            }
        }),
        sharing_overrides,
    )
}

/// Queries Windows Firewall status off the Win32 UI thread so tray clicks & refreshes never stall
/// on synchronous `netsh.exe` subprocesses. Passive menu checks are rate-limited to once per 60 s.
pub(super) fn refresh_firewall_status_async(hwnd_raw: usize, log_startup_hints: bool) {
    let now_secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    if !log_startup_hints {
        let prev = LAST_FW_CHECK_SECS.load(Ordering::Relaxed);
        if prev != 0 && now_secs.saturating_sub(prev) < 60 {
            return;
        }
    }
    LAST_FW_CHECK_SECS.store(now_secs, Ordering::Relaxed);
    let _ = thread::Builder::new()
        .name("tvp-fw-check".into())
        .stack_size(128 * 1024)
        .spawn(move || {
        let blocked = is_firewall_blocking_exe();
        let has_rules = has_tvpower_firewall_rules();
        let mut changed = false;
        {
            let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(ref mut st) = *guard {
                if st.fw_blocked != blocked || st.fw_has_rules != has_rules {
                    st.fw_blocked = blocked;
                    st.fw_has_rules = has_rules;
                    changed = true;
                }
                if log_startup_hints {
                    if blocked {
                        st.log.push("WARNING: Windows Firewall currently has a Block rule for tvpower-server.exe.");
                    } else if !st.service_mode && !has_rules {
                        st.log.push("Note: No TV Power firewall allow rule found yet — if your phone cannot connect, right-click the tray icon and choose 'Allow Through Windows Firewall'.");
                    }
                }
            }
        }
        if changed || (log_startup_hints && blocked) {
            unsafe {
                PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0);
            }
        }
        schedule_tray_trim();
    });
}

pub(super) fn show_transfer_balloon(title: &str, body: &str) {
    let snap = {
        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        guard.as_ref().map(|st| {
            let icon = if st.fw_blocked {
                st.icon_blocked
            } else if st.service_mode || st.local_server.is_some() {
                st.icon_running
            } else {
                st.icon_stopped
            };
            let tip = if !st.connected_name.is_empty() {
                fmt1(Str::TrayTipConnected, &st.connected_name)
            } else if st.service_mode {
                fmt1(Str::TrayTipService, &st.lan_ip)
            } else {
                fmt1(Str::TrayTipRunning, &st.lan_ip)
            };
            (st.hwnd, icon, tip)
        })
    };
    if let Some((hwnd, icon, tip)) = snap {
        add_or_update_tray_icon(hwnd, icon, &tip, Some((title, body)), true);
    }
}

pub(super) fn refresh_tray_visuals(modify: bool) {
    // Snapshot state and drop TRAY_STATE lock BEFORE running any TCP IPC check
    let snap = {
        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        guard.as_ref().map(|st| {
            let xfer = if st.service_mode {
                (
                    st.xfer_active,
                    st.xfer_idx,
                    st.xfer_total,
                    st.xfer_pct,
                    st.xfer_filename.clone(),
                )
            } else if let Some(ref srv) = st.local_server {
                let s = srv.sharing.snapshot();
                (s.active, s.batch_index, s.batch_total, s.percent(), s.filename)
            } else {
                (false, 0, 0, 0, String::new())
            };
            (
                st.hwnd,
                st.icon_blocked,
                st.icon_running,
                st.icon_stopped,
                st.service_mode,
                st.local_server.is_some(),
                st.fw_blocked,
                st.lan_ip.clone(),
                st.connected_name.clone(),
                xfer,
            )
        })
    };
    let Some((hwnd, icon_blocked, icon_running, icon_stopped, service_mode, has_local, fw_blocked, lan_ip, connected_name, xfer)) = snap else {
        return;
    };
    let running = if service_mode {
        query_service_ipc("STATUS").is_some()
    } else {
        has_local
    };
    let icon = if fw_blocked {
        icon_blocked
    } else if running {
        icon_running
    } else {
        icon_stopped
    };
    let tip = if fw_blocked {
        fmt1(Str::TrayTipFirewallBlocked, &lan_ip)
    } else if !running {
        fmt1(Str::TrayTipStopped, &lan_ip)
    } else if xfer.0 {
        fmt4(
            Str::MenuReceivingFile,
            &xfer.1.to_string(),
            &xfer.2.to_string(),
            &xfer.4,
            &xfer.3.to_string(),
        )
    } else if !connected_name.is_empty() {
        fmt1(Str::TrayTipConnected, &connected_name)
    } else if service_mode {
        fmt1(Str::TrayTipService, &lan_ip)
    } else {
        fmt1(Str::TrayTipRunning, &lan_ip)
    };
    if !modify && fw_blocked {
        add_or_update_tray_icon(
            hwnd,
            icon,
            &tip,
            Some((
                t(Str::TrayBalloonFirewallTitle),
                t(Str::TrayBalloonFirewallBody),
            )),
            false,
        );
    } else {
        add_or_update_tray_icon(hwnd, icon, &tip, None, modify);
    }
}

pub fn run_tray_app(sharing_overrides: SharingCliOverrides) {
    let class_name = to_wide("TVPowerTrayWindow");
    // Avoid spawning a duplicate tray icon if one is already running — but if a newer or
    // updated binary is launched while a Windows Service is active, offer 1-click in-place
    // upgrade AND cleanly hand off from the old tray process so zero manual quit/reinstall is needed.
    unsafe {
        let existing_hwnd = FindWindowW(class_name.as_ptr(), null());
        if !existing_hwnd.is_null() {
            if is_service_installed() && is_service_running() {
                let svc_ver = query_service_version();
                let ver_changed = svc_ver.as_deref() != Some(updater::CURRENT_VERSION);
                let exe_differs = std::env::current_exe().ok().is_some_and(|cur| {
                    let target = service_tokens_path().with_file_name("tvpower-server.exe");
                    cur != target
                        && std::fs::metadata(&cur).ok().map(|m| m.len())
                            != std::fs::metadata(&target).ok().map(|m| m.len())
                });
                if ver_changed || exe_differs {
                    let current_desc = svc_ver.as_deref().unwrap_or(t(Str::DialogUpdateServiceOlderLabel));
                    let msg = fmt2(
                        Str::DialogUpdateServiceBodyDuplicate,
                        current_desc,
                        updater::CURRENT_VERSION,
                    );
                    if ask_yes_no_box(t(Str::DialogUpdateServiceTitle), &msg) {
                        if !run_elevated_self(&format!(
                            "--install-service --quiet --user-tokens \"{}\"",
                            user_tokens_path().display()
                        )) {
                            return;
                        }
                        // Ask the older tray icon to exit cleanly so this updated binary can
                        // take over as the active tray companion with all new menu items.
                        PostMessageW(existing_hwnd, WM_QUIT_FOR_UPDATE, 0, 0);
                        for _ in 0..30 {
                            thread::sleep(Duration::from_millis(200));
                            if FindWindowW(class_name.as_ptr(), null()).is_null() {
                                break;
                            }
                        }
                        if !FindWindowW(class_name.as_ptr(), null()).is_null() {
                            return;
                        }
                        // Fall through to launch the updated tray icon seamlessly!
                    } else {
                        return;
                    }
                } else {
                    show_info_box(
                        t(Str::DialogAlreadyRunningTitle),
                        &fmt1(Str::DialogAlreadyRunningBody, updater::CURRENT_VERSION),
                    );
                    return;
                }
            } else {
                show_info_box(
                    t(Str::DialogAlreadyRunningTitle),
                    &fmt1(Str::DialogAlreadyRunningBody, updater::CURRENT_VERSION),
                );
                return;
            }
        }
    }

    let service_installed = is_service_installed();
    let service_active = service_installed || query_service_ipc("STATUS").is_some();
    let lan_ip = local_lan_ip();

    let hinst = unsafe { GetModuleHandleW(null()) };
    unsafe {
        TASKBAR_CREATED_MSG.store(
            RegisterWindowMessageW(to_wide("TaskbarCreated").as_ptr()),
            Ordering::Relaxed,
        );
        register_window_class(hinst, "TVPowerTrayWindow", 0, tray_wnd_proc, null_mut());
        register_window_class(hinst, PIN_WND_CLASS, 0x0003, pin_wnd_proc, null_mut());
        register_window_class(hinst, LOG_WND_CLASS, 0x0003, log_wnd_proc, CreateSolidBrush(0x001E_1E1E));
    }

    let hwnd = unsafe {
        CreateWindowExW(
            0,
            class_name.as_ptr(),
            to_wide("TV Power PC Server").as_ptr(),
            0,
            0,
            0,
            0,
            0,
            null_mut(),
            null_mut(),
            hinst,
            null_mut(),
        )
    };
    if hwnd.is_null() {
        return;
    }

    let icon_running = create_tray_icon(IconBadge::Running);
    let icon_stopped = create_tray_icon(IconBadge::Stopped);
    let icon_blocked = create_tray_icon(IconBadge::Blocked);
    let auth = Arc::new(AuthStore::new(user_tokens_path()));
    auth.merge_from_file(&service_tokens_path());
    let log = Arc::new(LogBuffer::new());

    let local_server = if service_active {
        log.push("Attached to TVPowerPcService (Login Screen & UAC mode).");
        None
    } else {
        match spawn_local_server(hwnd as usize, auth.clone(), log.clone(), sharing_overrides.clone()) {
            Ok(handle) => Some(handle),
            Err(e) => {
                show_info_box(
                    "TV Power PC Server — Could Not Start",
                    &format!(
                        "TV Power PC Server could not bind TCP port 47891 / UDP port 47892:\n{}\n\n\
                         Another instance or service may still be using those ports.",
                        e
                    ),
                );
                unsafe {
                    DestroyIcon(icon_running);
                    DestroyIcon(icon_stopped);
                    DestroyIcon(icon_blocked);
                    DestroyWindow(hwnd);
                }
                return;
            }
        }
    };

    let initial_sharing_disabled = local_server
        .as_ref()
        .map(|s| !s.sharing.is_enabled())
        .unwrap_or(sharing_overrides.disable_sharing);

    *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) = Some(TrayAppState {
        hwnd,
        icon_running,
        icon_stopped,
        icon_blocked,
        auth,
        log,
        sharing_overrides,
        local_server,
        service_mode: service_active,
        user_stopped: false,
        fw_blocked: false,
        fw_has_rules: true,
        pairing_locked: false,
        sharing_disabled: initial_sharing_disabled,
        xfer_active: false,
        xfer_idx: 0,
        xfer_total: 0,
        xfer_pct: 0,
        xfer_filename: String::new(),
        last_svc_notif_seq: 0,
        paired_count: 0,
        connected_name: String::new(),
        active_pin: String::new(),
        active_pin_who: String::new(),
        lan_ip,
        pin_hwnd: null_mut(),
        pin_btn_font: null_mut(),
        log_hwnd: null_mut(),
        log_edit_hwnd: null_mut(),
        log_mono_font: null_mut(),
        log_ui_font: null_mut(),
        log_last_text: String::new(),
    });

    refresh_tray_visuals(false);
    trim_working_set();
    refresh_firewall_status_async(hwnd as usize, true);
    if service_active {
        // Remove any leftover per-user HKCU Run autostart entry so Windows login only launches
        // the single HKLM TVPowerServerTray entry and never races two tray binaries.
        if is_autostart_enabled() {
            set_autostart(false);
        }
        let hwnd_raw = hwnd as usize;
        let _ = thread::spawn(move || {
            thread::sleep(Duration::from_millis(900));
            let svc_ver = query_service_version();
            if is_service_installed()
                && is_service_running()
                && svc_ver.as_deref() != Some(updater::CURRENT_VERSION)
            {
                let current_desc = svc_ver.as_deref().unwrap_or(t(Str::DialogUpdateServiceOlderLabel));
                let msg = fmt2(
                    Str::DialogUpdateServiceBodyStartup,
                    current_desc,
                    updater::CURRENT_VERSION,
                );
                if ask_yes_no_box(t(Str::DialogUpdateServiceTitle), &msg) {
                    install_service_keeping_tray(hwnd_raw);
                }
            }
        });
    } else {
        maybe_prompt_first_run_service(hwnd as usize, service_active);
    }

    // Lightweight background poller keeps PIN dialog, status & tray badge synced in Service Mode
    // (including seamless runtime switches between User Mode and Service Mode).
    {
        let hwnd_raw = hwnd as usize;
        let _ = thread::Builder::new()
            .name("tvp-tray-poll".into())
            .stack_size(128 * 1024)
            .spawn(move || {
            let wake_sock = std::net::UdpSocket::bind(("127.0.0.1", 0)).ok();
            let wake_port = wake_sock
                .as_ref()
                .and_then(|s| s.local_addr().ok())
                .map(|a| a.port())
                .unwrap_or(0);
            let status_cmd = if wake_port != 0 {
                format!("STATUS|{}", wake_port)
            } else {
                "STATUS".to_string()
            };
            let mut wake_buf = [0u8; 8];
            let mut last_notified_pin = String::new();
            let mut was_connected = false;
            let mut was_svc_running = false;
            let mut svc_supports_wake = false;
            let mut has_active_pin = false;
            let mut missing_svc_since: Option<std::time::Instant> = None;
            let mut last_np_json = String::new();
            let mut last_np_poll = std::time::Instant::now()
                .checked_sub(Duration::from_secs(10))
                .unwrap_or_else(std::time::Instant::now);
            let mut last_np_push = last_np_poll;
            let mut last_media_gen: u64 = 0;
            let mut fast_np_until: Option<std::time::Instant> = None;
            let mut trimmed_after_startup = false;
            let started_at = std::time::Instant::now();
            loop {
                let fast_active = fast_np_until
                    .is_some_and(|until| std::time::Instant::now() < until);
                let sleep_ms = if fast_active {
                    200
                } else if has_active_pin {
                    800
                } else if svc_supports_wake {
                    2000
                } else if was_connected {
                    600
                } else {
                    1000
                };
                if let Some(ref sock) = wake_sock {
                    let _ = sock.set_nonblocking(false);
                    let _ = sock.set_read_timeout(Some(Duration::from_millis(sleep_ms)));
                    if sock.recv(&mut wake_buf).is_ok() {
                        // Drain any coalesced wake pings so we run one clean poll immediately.
                        let _ = sock.set_nonblocking(true);
                        while sock.recv(&mut wake_buf).is_ok() {}
                        let _ = sock.set_nonblocking(false);
                    }
                } else {
                    thread::sleep(Duration::from_millis(sleep_ms));
                }
                if !trimmed_after_startup && started_at.elapsed() >= Duration::from_secs(3) {
                    trimmed_after_startup = true;
                    trim_working_set();
                }
                let rem = PENDING_TRIM_TICKS.load(Ordering::Relaxed);
                if rem > 0 {
                    if rem == 1 {
                        PENDING_TRIM_TICKS.store(0, Ordering::Relaxed);
                        trim_working_set();
                    } else {
                        PENDING_TRIM_TICKS.store(rem - 1, Ordering::Relaxed);
                    }
                }
                let (in_svc_mode, close_expired_user_pin) = {
                    let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                    let Some(ref mut st) = *guard else { break };
                    let expired_user_pin = !st.service_mode
                        && (!st.active_pin.is_empty() || !st.pin_hwnd.is_null())
                        && st.auth.active_pin().is_none();
                    let had_pin_window = !st.pin_hwnd.is_null();
                    if expired_user_pin {
                        st.active_pin.clear();
                        st.active_pin_who.clear();
                    }
                    (st.service_mode, expired_user_pin && had_pin_window)
                };
                if !in_svc_mode {
                    was_svc_running = false;
                    was_connected = false;
                    svc_supports_wake = false;
                    has_active_pin = false;
                    missing_svc_since = None;
                    last_notified_pin.clear();
                    super::audio_media::release_cached_gsmtc_manager();
                    if close_expired_user_pin {
                        unsafe { PostMessageW(hwnd_raw as HWND, WM_CLOSE_PIN, 0, 0); }
                    }
                    continue;
                }
                if let Some(resp) = query_service_ipc(&status_cmd) {
                    missing_svc_since = None;
                    if !was_svc_running {
                        was_svc_running = true;
                        unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                    }
                    let parts: Vec<&str> = resp.split('|').collect();
                    if parts.len() >= 4 && parts[0] == "STATUS" {
                        let conn = parts[1].to_string();
                        let pin = parts[2].to_string();
                        let who = parts[3].to_string();
                        let paired_n = parts.get(4).and_then(|s| s.parse::<usize>().ok()).unwrap_or(0);
                        let locked = parts.get(5).is_some_and(|s| *s == "1");
                        let media_gen = parts.get(6).and_then(|s| s.parse::<u64>().ok()).unwrap_or(0);
                        svc_supports_wake = parts.get(7).is_some_and(|s| *s == "1");
                        has_active_pin = !pin.is_empty();
                        let mut force_np_now = false;
                        if media_gen != last_media_gen {
                            last_media_gen = media_gen;
                            fast_np_until = Some(std::time::Instant::now() + Duration::from_secs(2));
                            force_np_now = true;
                        }
                        let mut notify_pin = false;
                        let mut close_pin = false;
                        let mut notify_connected = false;
                        let svc_sharing_disabled = parts.get(8).is_some_and(|s| *s == "1");
                        let svc_xfer_active = parts.get(9).is_some_and(|s| *s == "1");
                        let svc_xfer_idx = parts.get(10).and_then(|s| s.parse::<u16>().ok()).unwrap_or(0);
                        let svc_xfer_tot = parts.get(11).and_then(|s| s.parse::<u16>().ok()).unwrap_or(0);
                        let svc_xfer_pct = parts.get(12).and_then(|s| s.parse::<u8>().ok()).unwrap_or(0);
                        let svc_xfer_name = parts.get(13).copied().unwrap_or("").to_string();
                        let svc_notif_seq = parts.get(14).and_then(|s| s.parse::<u64>().ok()).unwrap_or(0);
                        let svc_notif_title = parts.get(15).copied().unwrap_or("").to_string();
                        let svc_notif_body = parts.get(16).copied().unwrap_or("").to_string();
                        let mut xfer_visual_changed = false;
                        let mut balloon_to_show: Option<(String, String)> = None;
                        {
                            let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                            let Some(ref mut st) = *guard else { break };
                            if st.xfer_active != svc_xfer_active
                                || st.xfer_idx != svc_xfer_idx
                                || st.xfer_total != svc_xfer_tot
                                || st.xfer_pct != svc_xfer_pct
                                || st.xfer_filename != svc_xfer_name
                            {
                                xfer_visual_changed = true;
                            }
                            if st.last_svc_notif_seq == 0 && svc_notif_seq > 0 && !svc_xfer_active {
                                // Seed from historical service notification seq on tray startup so
                                // launching/restarting the tray never replays an old balloon.
                                st.last_svc_notif_seq = svc_notif_seq;
                            } else if svc_notif_seq > st.last_svc_notif_seq
                                && !svc_notif_title.is_empty()
                                && !svc_notif_body.is_empty()
                            {
                                st.last_svc_notif_seq = svc_notif_seq;
                                balloon_to_show = Some((svc_notif_title, svc_notif_body));
                            } else if svc_notif_seq > st.last_svc_notif_seq {
                                st.last_svc_notif_seq = svc_notif_seq;
                            }
                            st.connected_name = conn.clone();
                            st.active_pin = pin.clone();
                            st.active_pin_who = who;
                            st.paired_count = paired_n;
                            st.pairing_locked = locked;
                            st.sharing_disabled = svc_sharing_disabled;
                            st.xfer_active = svc_xfer_active;
                            st.xfer_idx = svc_xfer_idx;
                            st.xfer_total = svc_xfer_tot;
                            st.xfer_pct = svc_xfer_pct;
                            st.xfer_filename = svc_xfer_name;
                            if !pin.is_empty() && pin != last_notified_pin {
                                last_notified_pin = pin;
                                notify_pin = true;
                            } else if pin.is_empty() {
                                last_notified_pin.clear();
                                if !st.pin_hwnd.is_null() {
                                    close_pin = true;
                                }
                            }
                            if !conn.is_empty() && !was_connected {
                                was_connected = true;
                                notify_connected = true;
                                force_np_now = true;
                            } else if conn.is_empty() && was_connected {
                                was_connected = false;
                                last_np_json.clear();
                                fast_np_until = None;
                                super::audio_media::release_cached_gsmtc_manager();
                                unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                                schedule_tray_trim();
                            }
                        }
                        if let Some((bt, bb)) = balloon_to_show {
                            show_transfer_balloon(&bt, &bb);
                        }
                        if notify_pin {
                            unsafe { PostMessageW(hwnd_raw as HWND, WM_NOTIFY_PIN, 0, 0); }
                        }
                        if notify_connected {
                            unsafe { PostMessageW(hwnd_raw as HWND, WM_CLIENT_CONNECTED, 0, 0); }
                        } else if close_pin {
                            unsafe { PostMessageW(hwnd_raw as HWND, WM_CLOSE_PIN, 0, 0); }
                        }
                        if xfer_visual_changed {
                            unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                        }
                        // While a phone is connected to the Session-0 Windows Service, feed live
                        // WinRT GSMTC "Now Playing" metadata from this Session-1 desktop user
                        // process: fast 200ms burst right after skip/play-pause, 4s steady-state.
                        // Never call trim_working_set() inside this active loop — evicting active
                        // WinRT pages every few seconds causes continuous page-fault CPU thrashing.
                        let np_interval = if fast_np_until
                            .is_some_and(|until| std::time::Instant::now() < until)
                        {
                            Duration::from_millis(200)
                        } else {
                            fast_np_until = None;
                            Duration::from_secs(4)
                        };
                        if !conn.is_empty() && (force_np_now || last_np_poll.elapsed() >= np_interval) {
                            last_np_poll = std::time::Instant::now();
                            if let Some(np_json) = super::audio_media::query_now_playing_json() {
                                if np_json != last_np_json
                                    || last_np_push.elapsed() >= Duration::from_secs(10)
                                {
                                    let cmd = format!("NP|{}", np_json);
                                    let _ = query_service_ipc(&cmd);
                                    last_np_json = np_json;
                                    last_np_push = std::time::Instant::now();
                                }
                            }
                        }
                    }
                } else {
                    svc_supports_wake = false;
                    has_active_pin = false;
                    if was_svc_running {
                        was_svc_running = false;
                        was_connected = false;
                        last_np_json.clear();
                        fast_np_until = None;
                        super::audio_media::release_cached_gsmtc_manager();
                        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
                            st.connected_name.clear();
                            st.xfer_active = false;
                            st.xfer_filename.clear();
                        }
                        unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                    }
                    // Self-heal if the Windows Service was uninstalled while tray stayed alive,
                    // debounced (~6 s) so an in-place `--install-service` upgrade never races with
                    // the tray stealing TCP port 47891 between delete and recreate.
                    if is_service_installed() {
                        missing_svc_since = None;
                    } else {
                        let since = *missing_svc_since.get_or_insert_with(std::time::Instant::now);
                        if since.elapsed() >= Duration::from_secs(6) {
                            missing_svc_since = None;
                            resume_user_mode_after_service_removal(hwnd_raw);
                        }
                    }
                }
            }
        });
    }

    unsafe {
        let mut msg: MSG = core::mem::zeroed();
        while GetMessageW(&mut msg, null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    // Drop TRAY_STATE's MutexGuard BEFORE DestroyWindow / srv.stop() so re-entrant window procs
    // and server disconnect notices can never deadlock trying to lock TRAY_STATE.
    let taken_state = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()).take();
    if let Some(st) = taken_state {
        if !st.pin_hwnd.is_null() {
            unsafe { DestroyWindow(st.pin_hwnd); }
        }
        if !st.log_hwnd.is_null() {
            unsafe { DestroyWindow(st.log_hwnd); }
        }
        remove_tray_icon(st.hwnd);
        // Destroy TVPowerTrayWindow *before* stopping the server so COM/Shell broadcasts cannot
        // deadlock against an unpumped top-level window and a quick relaunch never sees a ghost.
        unsafe { DestroyWindow(st.hwnd); }
        if let Some(srv) = st.local_server {
            srv.stop();
        }
        unsafe {
            DestroyIcon(st.icon_running);
            DestroyIcon(st.icon_stopped);
            DestroyIcon(st.icon_blocked);
        }
    }
    // Exit explicitly once cleanup finishes so no detached background thread can linger as a zombie.
    std::process::exit(0);
}

unsafe extern "system" fn tray_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wParam: WPARAM,
    lParam: LPARAM,
) -> LRESULT {
    let tb_msg = TASKBAR_CREATED_MSG.load(Ordering::Relaxed);
    if tb_msg != 0 && msg == tb_msg {
        refresh_tray_visuals(false);
        return 0;
    }
    match msg {
        WM_ENDSESSION => {
            if wParam != 0 {
                PostQuitMessage(0);
            }
            0
        }
        WM_TRAYICON => {
            let ev = (lParam & 0xFFFF) as u32;
            if ev == WM_RBUTTONUP || ev == WM_LBUTTONUP || ev == WM_CONTEXTMENU || ev == WM_LBUTTONDBLCLK {
                show_tray_menu(hwnd);
            }
            0
        }
        WM_NOTIFY_PIN => {
            show_or_update_pin_window(false);
            0
        }
        WM_CLIENT_CONNECTED => {
            close_pin_window();
            refresh_tray_visuals(true);
            0
        }
        WM_CLOSE_PIN => {
            close_pin_window();
            refresh_tray_visuals(true);
            0
        }
        WM_REFRESH_TRAY => {
            refresh_tray_visuals(true);
            0
        }
        WM_QUIT_FOR_UPDATE => {
            PostQuitMessage(0);
            0
        }
        WM_COMMAND => {
            let cmd = wParam & 0xFFFF;
            match cmd {
                IDM_TOGGLE_SERVER => {
                    toggle_server_running();
                }
                IDM_SHOW_PIN => {
                    show_or_update_pin_window(true);
                }
                IDM_VIEW_LOGS => {
                    open_or_focus_log_window();
                }
                IDM_CHECK_UPDATES => {
                    check_for_updates_async(Some(hwnd as usize));
                }
                IDM_INSTALL_SERVICE => {
                    install_service_keeping_tray(hwnd as usize);
                }
                IDM_UNINSTALL_SERVICE => {
                    uninstall_service_keeping_tray(hwnd as usize);
                }
                IDM_AUTOSTART => {
                    set_autostart(!is_autostart_enabled());
                }
                IDM_GAMEPAD_DRIVER => {
                    show_gamepad_driver_dialog();
                }
                IDM_TOGGLE_PAIR_LOCK => {
                    let (svc_mode, next_locked) = {
                        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                        if let Some(ref mut st) = *guard {
                            let cur = if st.service_mode {
                                st.pairing_locked
                            } else {
                                st.auth.is_pairing_locked()
                            };
                            let next = !cur;
                            st.pairing_locked = next;
                            if !st.service_mode {
                                st.auth.set_pairing_locked(next);
                                st.log.push(if next {
                                    "Locked new pairing requests."
                                } else {
                                    "Unlocked new pairing requests."
                                });
                            }
                            if next {
                                st.active_pin.clear();
                                st.active_pin_who.clear();
                            }
                            (st.service_mode, next)
                        } else {
                            (false, false)
                        }
                    };
                    if next_locked {
                        close_pin_window();
                    }
                    if svc_mode {
                        let cmd = if next_locked { "LOCK_PAIR" } else { "UNLOCK_PAIR" };
                        let _ = query_service_ipc(cmd);
                    }
                }
                IDM_DISABLE_SHARING => {
                    let (svc_mode, next_disabled) = {
                        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                        if let Some(ref mut st) = *guard {
                            let cur_disabled = if st.service_mode {
                                st.sharing_disabled
                            } else {
                                st.local_server
                                    .as_ref()
                                    .map(|s| !s.sharing.is_enabled())
                                    .unwrap_or(st.sharing_disabled)
                            };
                            let next = !cur_disabled;
                            st.sharing_disabled = next;
                            if !st.service_mode {
                                if let Some(ref srv) = st.local_server {
                                    srv.sharing.set_enabled(!next);
                                } else {
                                    // Persist sharing.conf even while local server is stopped
                                    let ctrl = SharingController::new(
                                        st.auth.sibling_path("sharing.conf"),
                                        super::sharing_win::default_windows_share_dir,
                                    );
                                    ctrl.set_enabled(!next);
                                }
                                st.log.push(if next {
                                    "Disabled clipboard & file sharing."
                                } else {
                                    "Enabled clipboard & file sharing."
                                });
                            }
                            (st.service_mode, next)
                        } else {
                            (false, false)
                        }
                    };
                    if svc_mode {
                        let _ = query_service_ipc(if next_disabled {
                            "DISABLE_SHARING"
                        } else {
                            "ENABLE_SHARING"
                        });
                    }
                    refresh_tray_visuals(true);
                }
                IDM_OPEN_SHARE_FOLDER => {
                    let (svc_mode, local_dir_info) = {
                        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                        guard
                            .as_ref()
                            .map(|st| {
                                let d = if let Some(ref s) = st.local_server {
                                    Some((s.sharing.share_dir(), s.sharing.is_custom_dir()))
                                } else {
                                    let ctrl = SharingController::new(
                                        st.auth.sibling_path("sharing.conf"),
                                        super::sharing_win::default_windows_share_dir,
                                    );
                                    Some((ctrl.share_dir(), ctrl.is_custom_dir()))
                                };
                                (st.service_mode, d)
                            })
                            .unwrap_or((false, None))
                    };
                    let (dir, is_custom) = if svc_mode {
                        let def_dir = super::sharing_win::default_windows_share_dir();
                        query_service_ipc("GET_SHARE_DIR")
                            .and_then(|r| {
                                r.strip_prefix("SHARE_DIR|").map(|s| {
                                    let p = std::path::PathBuf::from(s.trim());
                                    let custom = def_dir.as_deref() != Some(p.as_path());
                                    (p, custom)
                                })
                            })
                            .unwrap_or_else(|| {
                                (
                                    super::sharing_win::default_windows_share_dir()
                                        .unwrap_or_else(fallback_default_share_dir),
                                    false,
                                )
                            })
                    } else {
                        local_dir_info.unwrap_or_else(|| {
                            (
                                super::sharing_win::default_windows_share_dir()
                                    .unwrap_or_else(fallback_default_share_dir),
                                false,
                            )
                        })
                    };
                    super::sharing_win::open_folder_windows(&dir, is_custom);
                }
                IDM_CHOOSE_SHARE_FOLDER => {
                    let _ = thread::spawn(move || {
                        if let Some(picked) =
                            super::sharing_win::pick_folder_windows(t(Str::MenuChooseShareFolder))
                        {
                            let (svc_mode, err_msg) = {
                                let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                                if let Some(ref st) = *guard {
                                    let mut err_out = None;
                                    if !st.service_mode {
                                        let res = if let Some(ref srv) = st.local_server {
                                            srv.sharing.set_share_dir(Some(picked.clone()))
                                        } else {
                                            let ctrl = SharingController::new(
                                                st.auth.sibling_path("sharing.conf"),
                                                super::sharing_win::default_windows_share_dir,
                                            );
                                            ctrl.set_share_dir(Some(picked.clone()))
                                        };
                                        match res {
                                            Ok(()) => st.log.push(format!(
                                                "Updated share folder to {}",
                                                picked.display()
                                            )),
                                            Err(msg) => err_out = Some(msg),
                                        }
                                    }
                                    (st.service_mode, err_out)
                                } else {
                                    (false, None)
                                }
                            };
                            if let Some(msg) = err_msg {
                                show_info_box(t(Str::AppName), msg);
                            }
                            if svc_mode {
                                if let Some(resp) = query_service_ipc(&format!(
                                    "SET_SHARE_DIR|{}",
                                    picked.to_string_lossy()
                                )) {
                                    if let Some(err) = resp.strip_prefix("ERR|") {
                                        show_info_box(t(Str::AppName), err.trim());
                                    }
                                }
                            }
                        }
                    });
                }
                IDM_CANCEL_TRANSFER_CUR => {
                    let svc_mode = {
                        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                        if let Some(ref st) = *guard {
                            if !st.service_mode {
                                if let Some(ref srv) = st.local_server {
                                    srv.sharing.cancel_current();
                                }
                            }
                            st.service_mode
                        } else {
                            false
                        }
                    };
                    if svc_mode {
                        let _ = query_service_ipc("CANCEL_TRANSFER");
                    }
                }
                IDM_CANCEL_TRANSFER_ALL => {
                    let svc_mode = {
                        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                        if let Some(ref st) = *guard {
                            if !st.service_mode {
                                if let Some(ref srv) = st.local_server {
                                    srv.sharing.cancel_all();
                                }
                            }
                            st.service_mode
                        } else {
                            false
                        }
                    };
                    if svc_mode {
                        let _ = query_service_ipc("CANCEL_TRANSFER_ALL");
                    }
                }
                IDM_CLEAR_TOKENS => {
                    let svc_mode = {
                        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
                        if let Some(ref mut st) = *guard {
                            // Clear %APPDATA% tokens even in Service Mode so revoked User Mode
                            // tokens are never resurrected on service update or uninstall.
                            st.auth.clear_tokens();
                            st.active_pin.clear();
                            st.active_pin_who.clear();
                            if !st.service_mode {
                                st.log.push("Cleared all paired devices.");
                            }
                            st.service_mode
                        } else {
                            false
                        }
                    };
                    close_pin_window();
                    if svc_mode {
                        let _ = query_service_ipc("CLEAR");
                    }
                }
                IDM_FIX_FIREWALL => {
                    if !run_elevated_self("--fix-firewall --quiet") {
                        return 0;
                    }
                    let hwnd_raw = hwnd as usize;
                    let _ = thread::spawn(move || {
                        for _ in 0..20 {
                            thread::sleep(Duration::from_millis(500));
                            let blocked = is_firewall_blocking_exe();
                            let has_rules = has_tvpower_firewall_rules();
                            if !blocked && has_rules {
                                if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
                                    st.fw_blocked = false;
                                    st.fw_has_rules = true;
                                }
                                unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                                break;
                            }
                        }
                    });
                }
                IDM_REMOVE_FIREWALL => {
                    if !run_elevated_self("--remove-firewall --quiet") {
                        return 0;
                    }
                    let hwnd_raw = hwnd as usize;
                    let _ = thread::spawn(move || {
                        for _ in 0..20 {
                            thread::sleep(Duration::from_millis(500));
                            if !has_tvpower_firewall_rules() {
                                let blocked = is_firewall_blocking_exe();
                                if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
                                    st.fw_blocked = blocked;
                                    st.fw_has_rules = false;
                                }
                                unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                                break;
                            }
                        }
                    });
                }
                IDM_EXIT => {
                    PostQuitMessage(0);
                }
                _ => {}
            }
            0
        }
        WM_DESTROY => {
            PostQuitMessage(0);
            0
        }
        _ => DefWindowProcW(hwnd, msg, wParam, lParam),
    }
}

/// Installs the Windows Service while keeping the tray icon alive, seamlessly switching to
/// Service Companion Mode once running (or restoring User Mode if the UAC prompt is cancelled).
pub(super) fn install_service_keeping_tray(hwnd_raw: usize) {
    let old_srv = {
        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref mut st) = *guard else { return };
        st.log.push("Installing Windows Service for Login Screen & UAC support...");
        st.local_server.take()
    };
    if let Some(srv) = old_srv {
        srv.stop();
    }
    refresh_tray_visuals(true);
    let user_tok_arg = format!("--install-service --quiet --user-tokens \"{}\"", user_tokens_path().display());
    let launched = run_elevated_self(&user_tok_arg);

    let _ = thread::spawn(move || {
        // Wait up to 25s only if UAC was approved; otherwise restore User Mode immediately.
        let mut installed = false;
        if launched {
            for _ in 0..50 {
                thread::sleep(Duration::from_millis(500));
                if is_service_installed() && query_service_ipc("STATUS").is_some() {
                    installed = true;
                    break;
                }
            }
        }
        {
            let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
            let Some(ref mut st) = *guard else { return };
            if installed {
                st.service_mode = true;
                st.user_stopped = false;
                st.log.push("Windows Service active — tray switched to Service Companion Mode.");
                if is_autostart_enabled() {
                    set_autostart(false);
                }
            } else if st.local_server.is_none() && !st.user_stopped {
                // User cancelled UAC or install failed: restore User Mode automatically
                st.log.push("Service install not completed — resuming User Mode.");
                if let Ok(handle) = spawn_local_server(
                    hwnd_raw,
                    st.auth.clone(),
                    st.log.clone(),
                    st.sharing_overrides.clone(),
                ) {
                    st.local_server = Some(handle);
                }
            }
        }
        unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
        trim_working_set();
        schedule_tray_trim();
    });
}

/// Switches a running tray process from Service Companion Mode back to live User Mode:
/// reloads any tokens copied back by the elevated uninstaller (and merges if readable)
/// and retries port binding briefly while SCM releases TCP/UDP sockets.
fn resume_user_mode_after_service_removal(hwnd_raw: usize) {
    static RESUMING_USER_MODE: std::sync::atomic::AtomicBool =
        std::sync::atomic::AtomicBool::new(false);
    if RESUMING_USER_MODE
        .compare_exchange(
            false,
            true,
            std::sync::atomic::Ordering::AcqRel,
            std::sync::atomic::Ordering::Acquire,
        )
        .is_err()
    {
        return;
    }
    struct ResumeGuard;
    impl Drop for ResumeGuard {
        fn drop(&mut self) {
            RESUMING_USER_MODE.store(false, std::sync::atomic::Ordering::Release);
        }
    }
    let _resume_guard = ResumeGuard;

    let (auth, log, overrides) = {
        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref mut st) = *guard else { return };
        if !st.service_mode && st.local_server.is_some() {
            return;
        }
        st.auth.reload_from_disk();
        st.auth.merge_from_file(&service_tokens_path());
        st.service_mode = false;
        st.user_stopped = false;
        st.connected_name.clear();
        st.active_pin.clear();
        (st.auth.clone(), st.log.clone(), st.sharing_overrides.clone())
    };

    let mut bound = None;
    let mut last_err = String::new();
    for _ in 0..14 {
        match spawn_local_server(hwnd_raw, auth.clone(), log.clone(), overrides.clone()) {
            Ok(handle) => {
                bound = Some(handle);
                break;
            }
            Err(e) => {
                last_err = e.to_string();
                thread::sleep(Duration::from_millis(350));
            }
        }
    }

    let mut discard_handle = None;
    if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
        if let Some(handle) = bound {
            if st.local_server.is_none() && !st.service_mode && !st.user_stopped {
                st.local_server = Some(handle);
                st.log.push("Windows Service removed — resumed User Mode seamlessly.");
            } else {
                discard_handle = Some(handle);
            }
        } else {
            st.log.push(format!("Service removed, User Mode bind error: {}", last_err));
        }
    }
    if let Some(extra) = discard_handle {
        extra.stop();
    }
    unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
    trim_working_set();
    schedule_tray_trim();
}

/// Prompts the user with a warning explaining what changes when removing the Windows Service,
/// then uninstalls it while keeping the tray icon alive and resuming User Mode seamlessly.
fn uninstall_service_keeping_tray(hwnd_raw: usize) {
    let _ = thread::spawn(move || {
        if !ask_warning_yes_no_box(
            t(Str::DialogUninstallServiceTitle),
            t(Str::DialogUninstallServiceBody),
        ) {
            trim_working_set();
            schedule_tray_trim();
            return;
        }

        let was_running = is_service_running() || query_service_ipc("STATUS").is_some();
        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
            st.log.push("Uninstalling Windows Service...");
        }
        let user_tok_arg = format!("--uninstall-service --quiet --user-tokens \"{}\"", user_tokens_path().display());
        if !run_elevated_self(&user_tok_arg) {
            unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
            trim_working_set();
            schedule_tray_trim();
            return;
        }

        let mut removed = false;
        for _ in 0..50 {
            thread::sleep(Duration::from_millis(500));
            let gone = !is_service_installed()
                || (was_running && !is_service_running() && query_service_ipc("STATUS").is_none());
            if gone {
                removed = true;
                break;
            }
        }
        if removed {
            resume_user_mode_after_service_removal(hwnd_raw);
        } else {
            unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
            trim_working_set();
            schedule_tray_trim();
        }
    });
}

fn toggle_server_running() {
    let svc_check = {
        let guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        guard.as_ref().map(|st| (st.service_mode, st.hwnd as usize))
    };
    let Some((is_svc, hwnd_raw)) = svc_check else { return };
    if is_svc {
        let alive = query_service_ipc("STATUS").is_some();
        let arg = if alive { "--stop-service" } else { "--start-service" };
        if let Some(ref st) = *TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner()) {
            st.log.push(if alive {
                "Requesting Windows Service stop..."
            } else {
                "Requesting Windows Service start..."
            });
        }
        let _ = thread::spawn(move || {
            if !run_elevated_self(arg) {
                return;
            }
            for _ in 0..16 {
                thread::sleep(Duration::from_millis(350));
                unsafe {
                    PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0);
                }
            }
        });
        return;
    }

    let (stop_srv, start_err) = {
        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        let Some(ref mut st) = *guard else { return };
        if let Some(srv) = st.local_server.take() {
            st.user_stopped = true;
            st.connected_name.clear();
            st.active_pin.clear();
            (Some(srv), None)
        } else {
            // Start server
            let hwnd_raw = st.hwnd as usize;
            let auth = st.auth.clone();
            let log = st.log.clone();
            let overrides = st.sharing_overrides.clone();
            let mut err_msg: Option<String> = None;
            match spawn_local_server(hwnd_raw, auth, log, overrides) {
                Ok(handle) => {
                    st.local_server = Some(handle);
                    st.user_stopped = false;
                }
                Err(e) => {
                    let msg = e.to_string();
                    st.log.push(format!("Failed to start server: {}", msg));
                    err_msg = Some(msg);
                }
            }
            (None, err_msg)
        }
    };

    if let Some(err_msg) = start_err {
        show_info_box(t(Str::AppName), &fmt1(Str::DialogStartServerFailed, &err_msg));
    }
    if let Some(srv) = stop_srv {
        srv.stop();
        close_pin_window();
    }
    refresh_tray_visuals(true);
}

pub(super) fn decline_active_pairing() {
    let svc_mode = {
        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref mut st) = *guard {
            st.active_pin.clear();
            st.active_pin_who.clear();
            if !st.service_mode {
                if let Some(ip) = st.auth.decline_active_pin() {
                    st.log.push(format!("Declined pairing request from {} (blocked 15m).", ip));
                }
            }
            st.service_mode
        } else {
            false
        }
    };
    if svc_mode {
        let _ = query_service_ipc("DECLINE_PIN");
    }
    close_pin_window();
}

unsafe fn show_tray_menu(hwnd: HWND) {
    let menu = CreatePopupMenu();
    if menu.is_null() {
        return;
    }
    let live_ip = local_lan_ip();
    let (svc_mode, local_running, conn, pin, ip, fw_blocked, fw_has_rules, pair_locked, paired_n, sharing_disabled, xfer) = {
        let mut guard = TRAY_STATE.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref mut st) = *guard {
            if !live_ip.is_empty() && live_ip != "127.0.0.1" {
                st.lan_ip = live_ip.clone();
            }
            let locked = if st.service_mode { st.pairing_locked } else { st.auth.is_pairing_locked() };
            let count = if st.service_mode { st.paired_count } else { st.auth.paired_count() };
            let dis = if st.service_mode {
                st.sharing_disabled
            } else {
                st.local_server
                    .as_ref()
                    .map(|s| !s.sharing.is_enabled())
                    .unwrap_or(st.sharing_disabled)
            };
            let xf = if st.service_mode {
                (st.xfer_active, st.xfer_idx, st.xfer_total, st.xfer_pct, st.xfer_filename.clone())
            } else if let Some(ref srv) = st.local_server {
                let s = srv.sharing.snapshot();
                (s.active, s.batch_index, s.batch_total, s.percent(), s.filename)
            } else {
                (false, 0, 0, 0, String::new())
            };
            (
                st.service_mode,
                st.local_server.is_some(),
                st.connected_name.clone(),
                st.active_pin.clone(),
                st.lan_ip.clone(),
                st.fw_blocked,
                st.fw_has_rules,
                locked,
                count,
                dis,
                xf,
            )
        } else {
            (false, false, String::new(), String::new(), live_ip, false, true, false, 0, false, (false, 0, 0, 0, String::new()))
        }
    };

    let svc_running = if svc_mode {
        query_service_ipc("STATUS").is_some()
    } else {
        false
    };
    let is_running = if svc_mode { svc_running } else { local_running };

    let svc_ver = if svc_mode && svc_running {
        query_service_version()
    } else {
        None
    };
    let svc_outdated = svc_mode && svc_running && svc_ver.as_deref() != Some(updater::CURRENT_VERSION);

    let status_line = if !is_running {
        fmt1(Str::MenuStatusStopped, updater::CURRENT_VERSION)
    } else if svc_outdated {
        fmt2(
            Str::MenuStatusServiceOutdated,
            svc_ver.as_deref().unwrap_or(t(Str::MenuStatusServiceOldLabel)),
            updater::CURRENT_VERSION,
        )
    } else if !conn.is_empty() {
        fmt2(Str::MenuStatusConnected, updater::CURRENT_VERSION, &conn)
    } else if svc_mode {
        fmt1(Str::MenuStatusService, updater::CURRENT_VERSION)
    } else {
        fmt1(Str::MenuStatusUserMode, updater::CURRENT_VERSION)
    };
    // 1. Compact Status Header (read-only status lines + urgent/active alerts only when needed)
    let vigem_ready = super::gamepad::WinGamepad::is_driver_available();
    let svc_installed = is_service_installed();
    AppendMenuW(menu, MF_STRING | MF_GRAYED, 0, to_wide(&status_line).as_ptr());
    AppendMenuW(menu, MF_STRING | MF_GRAYED, 0, to_wide(&fmt1(Str::MenuWifiIp, &ip)).as_ptr());
    if vigem_ready {
        AppendMenuW(
            menu,
            MF_STRING | MF_GRAYED,
            0,
            to_wide(t(Str::MenuGamepadDriverReady)).as_ptr(),
        );
    }
    if !pin.is_empty() {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_SHOW_PIN,
            to_wide(&fmt1(Str::MenuShowPin, &format_pin_spaced(&pin))).as_ptr(),
        );
    }
    if svc_installed && svc_outdated {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_INSTALL_SERVICE,
            to_wide(&fmt1(Str::MenuUpdateService, updater::CURRENT_VERSION)).as_ptr(),
        );
    }
    if fw_blocked {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_FIX_FIREWALL,
            to_wide(t(Str::MenuFixFirewallBlocked)).as_ptr(),
        );
    }
    if xfer.0 {
        AppendMenuW(menu, MF_SEPARATOR, 0, null());
        let xfer_lbl = fmt4(
            Str::MenuReceivingFile,
            &xfer.1.to_string(),
            &xfer.2.to_string(),
            &xfer.4,
            &xfer.3.to_string(),
        );
        AppendMenuW(menu, MF_STRING | MF_GRAYED, 0, to_wide(&xfer_lbl).as_ptr());
        if xfer.2 > 1 {
            AppendMenuW(
                menu,
                MF_STRING,
                IDM_CANCEL_TRANSFER_CUR,
                to_wide(t(Str::MenuCancelCurrentTransfer)).as_ptr(),
            );
        }
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_CANCEL_TRANSFER_ALL,
            to_wide(t(Str::MenuCancelAllTransfers)).as_ptr(),
        );
    }
    AppendMenuW(menu, MF_SEPARATOR, 0, null());

    // 2. Server & Pairing
    let toggle_label = if svc_mode {
        if svc_running { t(Str::MenuStopServerService) } else { t(Str::MenuStartServerService) }
    } else if local_running {
        t(Str::MenuStopServer)
    } else {
        t(Str::MenuStartServer)
    };
    AppendMenuW(menu, MF_STRING, IDM_TOGGLE_SERVER, to_wide(toggle_label).as_ptr());
    if paired_n > 0 || pair_locked {
        let lock_flags = if pair_locked { MF_STRING | MF_CHECKED } else { MF_STRING };
        AppendMenuW(menu, lock_flags, IDM_TOGGLE_PAIR_LOCK, to_wide(t(Str::MenuLockPairings)).as_ptr());
    }
    AppendMenuW(menu, MF_STRING, IDM_CLEAR_TOKENS, to_wide(t(Str::MenuClearPaired)).as_ptr());
    AppendMenuW(menu, MF_SEPARATOR, 0, null());

    // 3. Sharing
    AppendMenuW(menu, MF_STRING, IDM_OPEN_SHARE_FOLDER, to_wide(t(Str::MenuOpenShareFolder)).as_ptr());
    AppendMenuW(menu, MF_STRING, IDM_CHOOSE_SHARE_FOLDER, to_wide(t(Str::MenuChooseShareFolder)).as_ptr());
    let share_flags = if sharing_disabled { MF_STRING | MF_CHECKED } else { MF_STRING };
    AppendMenuW(menu, share_flags, IDM_DISABLE_SHARING, to_wide(t(Str::MenuDisableSharing)).as_ptr());
    AppendMenuW(menu, MF_SEPARATOR, 0, null());

    // 4. System & Setup
    if svc_installed {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_UNINSTALL_SERVICE,
            to_wide(t(Str::MenuUninstallService)).as_ptr(),
        );
    } else {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_INSTALL_SERVICE,
            to_wide(t(Str::MenuInstallService)).as_ptr(),
        );
    }
    if !svc_installed && !svc_mode {
        let auto_flags = if is_autostart_enabled() {
            MF_STRING | MF_CHECKED
        } else {
            MF_STRING
        };
        AppendMenuW(menu, auto_flags, IDM_AUTOSTART, to_wide(t(Str::MenuStartOnBoot)).as_ptr());
    }
    if fw_has_rules && !fw_blocked {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_REMOVE_FIREWALL,
            to_wide(t(Str::MenuRemoveFirewall)).as_ptr(),
        );
    } else if !fw_blocked {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_FIX_FIREWALL,
            to_wide(t(Str::MenuAllowFirewall)).as_ptr(),
        );
    }
    if !vigem_ready {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_GAMEPAD_DRIVER,
            to_wide(t(Str::MenuGamepadDriverInstall)).as_ptr(),
        );
    }
    // Re-check firewall status in the background so any external change shows on next open
    refresh_firewall_status_async(hwnd as usize, false);
    AppendMenuW(menu, MF_SEPARATOR, 0, null());

    // 5. Diagnostics & App
    AppendMenuW(menu, MF_STRING, IDM_VIEW_LOGS, to_wide(t(Str::MenuViewLogs)).as_ptr());
    AppendMenuW(menu, MF_STRING, IDM_CHECK_UPDATES, to_wide(t(Str::MenuCheckUpdates)).as_ptr());
    if !svc_mode && !svc_installed {
        AppendMenuW(menu, MF_SEPARATOR, 0, null());
        AppendMenuW(menu, MF_STRING, IDM_EXIT, to_wide(t(Str::CommonExit)).as_ptr());
    }

    let mut pt = POINT { x: 0, y: 0 };
    GetCursorPos(&mut pt);
    SetForegroundWindow(hwnd);
    TrackPopupMenu(menu, TPM_RIGHTBUTTON | TPM_BOTTOMALIGN, pt.x, pt.y, 0, hwnd, null());
    DestroyMenu(menu);
    trim_working_set();
    schedule_tray_trim();
}


pub(super) fn add_or_update_tray_icon(
    hwnd: HWND,
    icon: HICON,
    tip: &str,
    balloon: Option<(&str, &str)>,
    modify: bool,
) {
    unsafe {
        let mut nid: NOTIFYICONDATAW = core::mem::zeroed();
        nid.cbSize = core::mem::size_of::<NOTIFYICONDATAW>() as u32;
        nid.hWnd = hwnd;
        nid.uID = 1;
        nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
        nid.uCallbackMessage = WM_TRAYICON;
        nid.hIcon = icon;
        copy_wide_buf(&mut nid.szTip, tip);
        if let Some((title, body)) = balloon {
            nid.uFlags |= NIF_INFO;
            copy_wide_buf(&mut nid.szInfoTitle, title);
            copy_wide_buf(&mut nid.szInfo, body);
            nid.dwInfoFlags = NIIF_INFO;
        }
        Shell_NotifyIconW(if modify { NIM_MODIFY } else { NIM_ADD }, &nid);
    }
}

pub(super) fn remove_tray_icon(hwnd: HWND) {
    unsafe {
        let mut nid: NOTIFYICONDATAW = core::mem::zeroed();
        nid.cbSize = core::mem::size_of::<NOTIFYICONDATAW>() as u32;
        nid.hWnd = hwnd;
        nid.uID = 1;
        Shell_NotifyIconW(NIM_DELETE, &nid);
    }
}

/// Renders a crisp, high-legibility 32x32 4x-supersampled Windows tray icon matching the
/// Prototype Q TV Power remote emblem: full-bleed 45°-tilted white capsule remote (no tiny
/// dark tile wasting space), bold crimson power dot, crisp slate D-Pad ring, two chunky white
/// wireless waves, subtle midnight-slate outline (for light & dark taskbars), and a clear
/// bottom-right status badge dot.
pub(super) fn create_tray_icon(badge: IconBadge) -> HICON {
    const W: i32 = 32;
    const H: i32 = 32;
    let angle = -45.0f32.to_radians(); // inverse rotation maps pixel -> upright local space
    let cos_a = angle.cos();
    let sin_a = angle.sin();
    let wave_half_angle = 40.0f32.to_radians();

    let (badge_r, badge_g, badge_b): (f32, f32, f32) = match badge {
        IconBadge::Running => (52.0, 199.0, 89.0),   // #34C759 green
        IconBadge::Stopped => (130.0, 134.0, 142.0), // muted grey
        IconBadge::Blocked => (255.0, 159.0, 10.0),  // #FF9F0A amber
    };

    // Distance from point (lx, ly) to a circular arc centered at (54, 36.0) with radius `rad`
    // spanning [-wave_half_angle, +wave_half_angle] around straight up (-Y).
    let wave_arc_dist = |lx: f32, ly: f32, rad: f32| -> f32 {
        let wx = lx - 54.0;
        let wy = 36.0 - ly;
        let r_pt = wx.hypot(wy);
        let theta = wx.atan2(wy);
        if theta.abs() <= wave_half_angle {
            (r_pt - rad).abs()
        } else {
            let sign = if theta >= 0.0 { 1.0 } else { -1.0 };
            let ex = sign * rad * wave_half_angle.sin();
            let ey = rad * wave_half_angle.cos();
            (wx - ex).hypot(wy - ey)
        }
    };

    // Signed distance to the chunky optical capsule remote body:
    // x in [39, 69] (width 30), y in [34, 86] (top corner radius 6.5, bottom pill radius 15)
    let remote_sdf = |lx: f32, ly: f32| -> f32 {
        let ax = (lx - 54.0).abs();
        if ly <= 71.0 {
            let rx = ax - 8.5;
            let ry = (ly - 55.5).abs() - 15.0;
            if ly < 40.5 {
                let cx = ax - 8.5;
                let cy = 40.5 - ly;
                cx.max(0.0).hypot(cy.max(0.0)) + cx.max(cy).min(0.0) - 6.5
            } else {
                let _ = (rx, ry);
                ax - 15.0
            }
        } else {
            (lx - 54.0).hypot(ly - 71.0) - 15.0
        }
    };

    // Sample one sub-pixel (px, py) in [0, 32) -> (r, g, b, a) in 0..255
    let sample = |px: f32, py: f32| -> (f32, f32, f32, f32) {
        let white_tone = if badge == IconBadge::Stopped { 182.0 } else { 255.0 };

        // 1. Bottom-right status badge dot (always crisp and on top)
        let bdist = (px - 25.0).hypot(py - 25.0);
        if bdist <= 4.6 {
            return (badge_r, badge_g, badge_b, 255.0);
        }
        if bdist <= 6.1 {
            return (15.0, 23.0, 42.0, 255.0);
        }

        // 2. Map full 32x32 canvas into upright 108x108 icon space at optical tray scale (1.88)
        //    Shifted slightly up-left (-1.2, +0.4) to balance against bottom-right status badge.
        let vx = (px - 14.8) * 1.88 + 54.0;
        let vy = (py - 16.4) * 1.88 + 54.0;
        let dx = vx - 54.0;
        let dy = vy - 54.0;
        let lx = dx * cos_a - dy * sin_a + 54.0;
        let ly = dx * sin_a + dy * cos_a + 54.0;

        let d_wave1 = wave_arc_dist(lx, ly, 7.8) - 2.3;
        let d_wave2 = wave_arc_dist(lx, ly, 15.4) - 2.3;
        let d_waves = d_wave1.min(d_wave2);
        let d_rem = remote_sdf(lx, ly);

        // 2a. Crisp white wireless signal waves
        if d_waves <= 0.0 {
            return (white_tone, white_tone, white_tone, 255.0);
        }

        // 2b. Crisp white remote body with bold optical crimson power dot & midnight-slate D-Pad
        if d_rem <= 0.0 {
            // Bold crimson power dot near top-left (48.5, 41.8)
            if (lx - 48.5).hypot(ly - 41.8) <= 3.5 {
                return if badge == IconBadge::Stopped {
                    (192.0, 74.0, 90.0, 255.0)
                } else {
                    (244.0, 63.0, 94.0, 255.0)
                };
            }
            // Bold optical D-Pad ring + center dot at (54.0, 58.5)
            let dpx = lx - 54.0;
            let dpy = ly - 58.5;
            let dpr = dpx.hypot(dpy);
            let diag_clearance = (dpx.abs() - dpy.abs()).abs() * core::f32::consts::FRAC_1_SQRT_2;
            let in_center = dpr <= 3.8;
            let in_ring = (6.0..=11.0).contains(&dpr) && diag_clearance > 1.35;
            if in_center || in_ring {
                return (15.0, 23.0, 42.0, 255.0);
            }
            return (white_tone, white_tone, white_tone, 255.0);
        }

        // 2c. Crisp midnight-slate silhouette outline (~1.4px) so white icon pops cleanly on
        //     BOTH light and dark Windows 10/11 taskbars.
        if d_rem.min(d_waves) <= 2.6 {
            return (15.0, 23.0, 42.0, 235.0);
        }

        (0.0, 0.0, 0.0, 0.0)
    };

    unsafe {
        let bmi = BITMAPINFOHEADER {
            biSize: core::mem::size_of::<BITMAPINFOHEADER>() as u32,
            biWidth: W,
            biHeight: -H,
            biPlanes: 1,
            biBitCount: 32,
            biCompression: 0,
            biSizeImage: 0,
            biXPelsPerMeter: 0,
            biYPelsPerMeter: 0,
            biClrUsed: 0,
            biClrImportant: 0,
        };
        let mut bits: *mut c_void = null_mut();
        let hbm_color = CreateDIBSection(null_mut(), &bmi, 0, &mut bits, null_mut(), 0);
        if !bits.is_null() {
            let pixels = core::slice::from_raw_parts_mut(bits as *mut u32, (W * H) as usize);
            for y in 0..H {
                for x in 0..W {
                    let (mut sr, mut sg, mut sb, mut sa) = (0.0f32, 0.0f32, 0.0f32, 0.0f32);
                    for sy in 0..4 {
                        for sx in 0..4 {
                            let (r, g, b, a) = sample(
                                x as f32 + (sx as f32 + 0.5) * 0.25,
                                y as f32 + (sy as f32 + 0.5) * 0.25,
                            );
                            sr += r * (a / 255.0);
                            sg += g * (a / 255.0);
                            sb += b * (a / 255.0);
                            sa += a;
                        }
                    }
                    let a = (sa / 16.0).clamp(0.0, 255.0) as u32;
                    let r = (sr / 16.0).clamp(0.0, 255.0) as u32;
                    let g = (sg / 16.0).clamp(0.0, 255.0) as u32;
                    let b = (sb / 16.0).clamp(0.0, 255.0) as u32;
                    // Premultiplied BGRA in little-endian u32: 0xAARRGGBB
                    pixels[(y * W + x) as usize] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
        }
        let mask = [0u8; (W * H / 8) as usize];
        let hbm_mask = CreateBitmap(W, H, 1, 1, mask.as_ptr() as *const c_void);
        let ii = ICONINFO {
            fIcon: 1,
            xHotspot: 0,
            yHotspot: 0,
            hbmMask: hbm_mask,
            hbmColor: hbm_color,
        };
        let hicon = CreateIconIndirect(&ii);
        DeleteObject(hbm_color);
        DeleteObject(hbm_mask);
        hicon
    }
}

fn show_gamepad_driver_dialog() {
    if super::gamepad::WinGamepad::is_driver_available() {
        show_info_box(t(Str::DialogGamepadReadyTitle), t(Str::DialogGamepadReadyBody));
        return;
    }
    let title_w = to_wide(t(Str::DialogGamepadInstallTitle));
    let body_w = to_wide(t(Str::DialogGamepadInstallBody));
    let choice = unsafe {
        MessageBoxW(
            null_mut(),
            body_w.as_ptr(),
            title_w.as_ptr(),
            0x0000_0004 | 0x0000_0040, // MB_YESNO | MB_ICONINFORMATION
        )
    };
    if choice == 6 /* IDYES */ {
        let verb = to_wide("open");
        let url = to_wide("https://github.com/nefarius/ViGEmBus/releases/latest");
        unsafe {
            ShellExecuteW(null_mut(), verb.as_ptr(), url.as_ptr(), null(), null(), SW_SHOW);
        }
    }
}

