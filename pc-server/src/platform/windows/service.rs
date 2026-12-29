//! Windows Service (SCM), Firewall rules, Auto-Start, and Steam/Store registry helpers.

#![allow(non_snake_case, non_camel_case_types)]

use super::ffi::*;
use super::input::SessionAgentBackend;
use super::{hostname, service_tokens_path, user_tokens_path};
use crate::auth::AuthStore;
use crate::server::{start_server, LogBuffer, ServerNotice};
use crate::updater;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::os::windows::process::CommandExt;
use std::path::PathBuf;
use std::process::Command;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicBool, AtomicPtr, AtomicU16, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant};

// ── Windows Service Entry (--service / --install-service / --uninstall-service) ──

static SERVICE_STATUS_HANDLE_GLOBAL: AtomicPtr<core::ffi::c_void> = AtomicPtr::new(null_mut());
pub(super) static SERVICE_RUNNING_FLAG: AtomicBool = AtomicBool::new(false);
static TRAY_WAKE_PORT: AtomicU16 = AtomicU16::new(0);
static TRAY_WAKE_SOCK: OnceLock<Option<UdpSocket>> = OnceLock::new();
static LAST_TRAY_HEARTBEAT_SECS: AtomicU64 = AtomicU64::new(0);

fn uptime_secs(origin: Instant) -> u64 {
    origin.elapsed().as_secs().max(1)
}

/// Sends a 1-byte localhost UDP wake ping to the Session-1 tray poller (if registered)
/// so skip/play-pause, pairing PINs, and connect/disconnect events reflect in <1 ms
/// without high-frequency TCP polling.
pub(crate) fn wake_tray_poller() {
    let port = TRAY_WAKE_PORT.load(Ordering::Relaxed);
    if port == 0 {
        return;
    }
    let sock = TRAY_WAKE_SOCK.get_or_init(|| UdpSocket::bind(("127.0.0.1", 0)).ok());
    if let Some(ref s) = *sock {
        let _ = s.send_to(&[1u8], ("127.0.0.1", port));
    }
}

pub fn run_windows_service() {
    let mut name_w = to_wide(SERVICE_NAME);
    let table = [
        SERVICE_TABLE_ENTRYW {
            lpServiceName: name_w.as_mut_ptr(),
            lpServiceProc: Some(service_main),
        },
        SERVICE_TABLE_ENTRYW {
            lpServiceName: null_mut(),
            lpServiceProc: None,
        },
    ];
    unsafe {
        StartServiceCtrlDispatcherW(table.as_ptr());
    }
}

unsafe extern "system" fn service_main(_argc: u32, _argv: *mut *mut u16) {
    let name_w = to_wide(SERVICE_NAME);
    let handle = RegisterServiceCtrlHandlerW(name_w.as_ptr(), service_ctrl_handler);
    if handle.is_null() {
        return;
    }
    SERVICE_STATUS_HANDLE_GLOBAL.store(handle, Ordering::SeqCst);
    report_service_status(SERVICE_START_PENDING);
    SERVICE_RUNNING_FLAG.store(true, Ordering::SeqCst);

    let running = Arc::new(AtomicBool::new(true));
    let svc_tokens = service_tokens_path();
    if let Some(dir) = svc_tokens.parent() {
        let _ = harden_service_directory_acls(dir, &svc_tokens);
    }
    let auth = Arc::new(AuthStore::new(svc_tokens));
    let log = Arc::new(LogBuffer::new());
    log.push("Windows Service (LocalSystem) starting — full system access ready.");
    let backend = SessionAgentBackend::new(running.clone());
    let last_pin: Arc<Mutex<Option<(String, String)>>> = Arc::new(Mutex::new(None));
    let last_pin_cb = last_pin.clone();

    let server = match start_server(
        auth.clone(),
        backend,
        hostname(),
        "windows",
        log.clone(),
        Arc::new(move |notice| match notice {
            ServerNotice::PairingPin { pin, client_name } => {
                *last_pin_cb.lock().unwrap_or_else(|e| e.into_inner()) = Some((pin, client_name));
                wake_tray_poller();
            }
            ServerNotice::ClientConnected { .. } => {
                *last_pin_cb.lock().unwrap_or_else(|e| e.into_inner()) = None;
                wake_tray_poller();
            }
            ServerNotice::ClientDisconnected => {
                wake_tray_poller();
            }
            ServerNotice::TransferStateChanged => {
                wake_tray_poller();
            }
        }),
    ) {
        Ok(h) => h,
        Err(_) => {
            report_service_status(SERVICE_STOPPED);
            return;
        }
    };

    // Local loopback status/PIN/logs bridge so the taskbar tray app reflects service state
    let service_started_at = Instant::now();
    LAST_TRAY_HEARTBEAT_SECS.store(0, Ordering::Relaxed);
    let ipc_secret = crate::auth::generate_secret_hex();
    let ipc_key_ok = match write_secret_file_with_acls(&service_ipc_key_path(), &ipc_secret, true) {
        Ok(()) => true,
        Err(e) => {
            log.push(format!("Refusing to start local status IPC: {}", e));
            false
        }
    };
    let running_ipc = running.clone();
    let auth_ipc = auth.clone();
    let log_ipc = log.clone();
    let pin_ipc = last_pin.clone();
    let connected_ref = Arc::new(Mutex::new(server));
    let srv_ipc = connected_ref.clone();
    let _ = thread::Builder::new()
        .name("tvp-status-ipc".into())
        .stack_size(128 * 1024)
        .spawn(move || {
        if !ipc_key_ok {
            return;
        }
        const MAX_IPC_WORKERS: usize = 4;
        let active_workers = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        if let Ok(l) = TcpListener::bind(("127.0.0.1", STATUS_IPC_PORT)) {
            let _ = l.set_nonblocking(true);
            while running_ipc.load(Ordering::Relaxed) {
                match l.accept() {
                    Ok((s, _)) => {
                        let prev = active_workers.fetch_add(1, Ordering::AcqRel);
                        if prev >= MAX_IPC_WORKERS {
                            active_workers.fetch_sub(1, Ordering::AcqRel);
                            drop(s);
                            continue;
                        }
                        let workers_ref = active_workers.clone();
                        let auth_w = auth_ipc.clone();
                        let log_w = log_ipc.clone();
                        let pin_w = pin_ipc.clone();
                        let srv_w = srv_ipc.clone();
                        let secret_w = ipc_secret.clone();
                        let spawn_res = thread::Builder::new()
                            .name("tvp-ipc-req".into())
                            .stack_size(128 * 1024)
                            .spawn(move || {
                                struct WorkerGuard(Arc<std::sync::atomic::AtomicUsize>);
                                impl Drop for WorkerGuard {
                                    fn drop(&mut self) {
                                        self.0.fetch_sub(1, Ordering::AcqRel);
                                    }
                                }
                                let _wg = WorkerGuard(workers_ref);
                                let mut s = s;
                                let _ = s.set_nonblocking(false);
                                let _ = s.set_read_timeout(Some(Duration::from_millis(500)));
                                let _ = s.set_write_timeout(Some(Duration::from_millis(500)));
                                let mut line = String::new();
                                if let Ok(cloned) = s.try_clone() {
                                    let mut br = BufReader::new(cloned.take(4096));
                                    let _ = br.read_line(&mut line);
                                }
                                if !line.ends_with('\n') {
                                    let _ = writeln!(s, "ERR|LINE_TOO_LONG");
                                    return;
                                }
                                let raw_cmd = line.trim();
                                // VERSION is intentionally unauthenticated so newer tray binaries can
                                // detect older service versions and offer the 1-click upgrade prompt.
                                if raw_cmd == "VERSION" {
                                    let _ = writeln!(s, "VERSION|{}", updater::CURRENT_VERSION);
                                    return;
                                }
                                let Some(rest) = raw_cmd.strip_prefix("AUTH|") else {
                                    let _ = writeln!(s, "ERR|UNAUTHORIZED");
                                    return;
                                };
                                let Some((provided_secret, trimmed_cmd)) = rest.split_once('|') else {
                                    let _ = writeln!(s, "ERR|UNAUTHORIZED");
                                    return;
                                };
                                if !crate::auth::constant_time_eq(
                                    provided_secret.as_bytes(),
                                    secret_w.as_bytes(),
                                ) {
                                    let _ = writeln!(s, "ERR|UNAUTHORIZED");
                                    return;
                                }
                                if let Some(np_json) = trimmed_cmd.strip_prefix("NP|") {
                                    super::audio_media::update_service_now_playing(np_json);
                                    let _ = writeln!(s, "OK");
                                    return;
                                }
                                if let Some(dir_str) = trimmed_cmd.strip_prefix("SET_SHARE_DIR|") {
                                    let clean = dir_str.trim();
                                    let next = if clean.is_empty() {
                                        None
                                    } else {
                                        Some(PathBuf::from(clean))
                                    };
                                    match srv_w
                                        .lock()
                                        .unwrap_or_else(|e| e.into_inner())
                                        .sharing
                                        .set_share_dir(next)
                                    {
                                        Ok(()) => {
                                            let resolved = srv_w
                                                .lock()
                                                .unwrap_or_else(|e| e.into_inner())
                                                .sharing
                                                .share_dir();
                                            log_w.push(format!("Share folder set to {}", resolved.display()));
                                            let _ = writeln!(s, "OK");
                                        }
                                        Err(msg) => {
                                            let _ = writeln!(s, "ERR|{}", msg);
                                        }
                                    }
                                    return;
                                }
                                match trimmed_cmd {
                                    "DISABLE_SHARING" => {
                                        srv_w
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .sharing
                                            .set_enabled(false);
                                        log_w.push("Disabled clipboard & file sharing.");
                                        let _ = writeln!(s, "OK");
                                    }
                                    "ENABLE_SHARING" => {
                                        srv_w
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .sharing
                                            .set_enabled(true);
                                        log_w.push("Enabled clipboard & file sharing.");
                                        let _ = writeln!(s, "OK");
                                    }
                                    "GET_SHARE_DIR" => {
                                        let dir = srv_w
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .sharing
                                            .share_dir();
                                        let _ = writeln!(s, "SHARE_DIR|{}", dir.to_string_lossy());
                                    }
                                    "CANCEL_TRANSFER" => {
                                        srv_w
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .sharing
                                            .cancel_current();
                                        let _ = writeln!(s, "OK");
                                    }
                                    "CANCEL_TRANSFER_ALL" => {
                                        srv_w
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .sharing
                                            .cancel_all();
                                        let _ = writeln!(s, "OK");
                                    }
                                    "CLEAR" => {
                                        auth_w.clear_tokens();
                                        log_w.push("Cleared all paired devices.");
                                        let _ = writeln!(s, "OK");
                                    }
                                    "DECLINE_PIN" => {
                                        if let Some(ip) = auth_w.decline_active_pin() {
                                            log_w.push(format!("Declined pairing request from {} (blocked 15m).", ip));
                                        }
                                        *pin_w.lock().unwrap_or_else(|e| e.into_inner()) = None;
                                        let _ = writeln!(s, "OK");
                                    }
                                    "LOCK_PAIR" => {
                                        auth_w.set_pairing_locked(true);
                                        *pin_w.lock().unwrap_or_else(|e| e.into_inner()) = None;
                                        log_w.push("Locked new pairing requests.");
                                        let _ = writeln!(s, "OK");
                                    }
                                    "UNLOCK_PAIR" => {
                                        auth_w.set_pairing_locked(false);
                                        log_w.push("Unlocked new pairing requests.");
                                        let _ = writeln!(s, "OK");
                                    }
                                    "CLEAR_LOGS" => {
                                        log_w.clear();
                                        let _ = writeln!(s, "OK");
                                    }
                                    "VERSION" => {
                                        let _ = writeln!(s, "VERSION|{}", updater::CURRENT_VERSION);
                                    }
                                    "LOGS" => {
                                        for entry in log_w.lines() {
                                            if writeln!(s, "{}", entry).is_err() {
                                                break;
                                            }
                                        }
                                        let _ = writeln!(s, "__END_LOGS__");
                                    }
                                    _ => {
                                        if let Some(port_str) = trimmed_cmd.strip_prefix("STATUS|") {
                                            if let Ok(port) = port_str.parse::<u16>() {
                                                TRAY_WAKE_PORT.store(port, Ordering::Relaxed);
                                                LAST_TRAY_HEARTBEAT_SECS.store(
                                                    uptime_secs(service_started_at),
                                                    Ordering::Relaxed,
                                                );
                                            }
                                        }
                                        let (conn, sharing_disabled, xfer, notif) = {
                                            let guard = srv_w.lock().unwrap_or_else(|e| e.into_inner());
                                            (
                                                guard.connected_name().unwrap_or_default(),
                                                if guard.sharing.is_enabled() { 0 } else { 1 },
                                                guard.sharing.snapshot(),
                                                guard.sharing.latest_notification(),
                                            )
                                        };
                                        let pin = auth_w.active_pin().unwrap_or_default();
                                        let pin_who = pin_w
                                            .lock()
                                            .unwrap_or_else(|e| e.into_inner())
                                            .as_ref()
                                            .filter(|(p, _)| *p == pin && !pin.is_empty())
                                            .map(|(_, c)| c.clone())
                                            .unwrap_or_default();
                                        let locked = if auth_w.is_pairing_locked() { 1 } else { 0 };
                                        let media_gen = super::audio_media::media_hint_gen();
                                        let xfer_active = if xfer.active { 1 } else { 0 };
                                        let xfer_name = xfer.filename.replace(['|', '\r', '\n'], " ");
                                        let (notif_seq, raw_title, raw_body) = notif;
                                        let notif_title = raw_title.replace(['|', '\r', '\n'], " ");
                                        let notif_body = raw_body.replace(['|', '\r', '\n'], " ");
                                        let _ = writeln!(
                                            s,
                                            "STATUS|{}|{}|{}|{}|{}|{}|1|{}|{}|{}|{}|{}|{}|{}|{}|{}",
                                            conn,
                                            pin,
                                            pin_who,
                                            auth_w.paired_count(),
                                            locked,
                                            media_gen,
                                            sharing_disabled,
                                            xfer_active,
                                            xfer.batch_index,
                                            xfer.batch_total,
                                            xfer.percent(),
                                            xfer_name,
                                            notif_seq,
                                            notif_title,
                                            notif_body
                                        );
                                    }
                                }
                            });
                        if spawn_res.is_err() {
                            active_workers.fetch_sub(1, Ordering::AcqRel);
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(100));
                    }
                    Err(_) => thread::sleep(Duration::from_millis(200)),
                }
            }
        }
    });

    report_service_status(SERVICE_RUNNING);
    trim_working_set();

    // Watchdog inside the existing 500ms service loop (zero extra threads): whenever an
    // interactive desktop user is logged in and no tray companion has checked in for 10 s,
    // spawn the tray icon as that standard (non-elevated) user so Service Mode never runs
    // headlessly without a visible tray icon / PIN popup / Now Playing bridge.
    let mut last_tray_spawn: Option<Instant> = None;
    while SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
        thread::sleep(Duration::from_millis(500));
        let now_s = uptime_secs(service_started_at);
        let last_seen_s = LAST_TRAY_HEARTBEAT_SECS.load(Ordering::Relaxed);
        let tray_missing = now_s >= 6 && (last_seen_s == 0 || now_s.saturating_sub(last_seen_s) >= 10);
        if tray_missing && last_tray_spawn.is_none_or(|t| t.elapsed() >= Duration::from_secs(30)) {
            last_tray_spawn = Some(Instant::now());
            let _ = super::input::spawn_tray_for_console_user();
        }
    }

    report_service_status(SERVICE_STOP_PENDING);
    running.store(false, Ordering::SeqCst);
    connected_ref.lock().unwrap_or_else(|e| e.into_inner()).stop();
    thread::sleep(Duration::from_millis(300));
    report_service_status(SERVICE_STOPPED);
}

unsafe extern "system" fn service_ctrl_handler(ctrl: u32) {
    if ctrl == SERVICE_CONTROL_STOP || ctrl == SERVICE_CONTROL_SHUTDOWN {
        SERVICE_RUNNING_FLAG.store(false, Ordering::SeqCst);
    }
}

unsafe fn report_service_status(state: u32) {
    let handle = SERVICE_STATUS_HANDLE_GLOBAL.load(Ordering::SeqCst);
    if handle.is_null() {
        return;
    }
    let st = SERVICE_STATUS {
        dwServiceType: SERVICE_WIN32_OWN_PROCESS,
        dwCurrentState: state,
        dwControlsAccepted: if state == SERVICE_RUNNING {
            SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN
        } else {
            0
        },
        dwWin32ExitCode: 0,
        dwServiceSpecificExitCode: 0,
        dwCheckPoint: 0,
        dwWaitHint: 0,
    };
    SetServiceStatus(handle, &st);
}

pub fn install_windows_service(user_tokens: Option<PathBuf>) -> Result<(), String> {
    let cur_exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let svc_tok = service_tokens_path();
    let target_dir = svc_tok
        .parent()
        .ok_or_else(|| "Invalid service directory path".to_string())?
        .to_path_buf();
    std::fs::create_dir_all(&target_dir).map_err(|e| e.to_string())?;

    // Lock down C:\ProgramData\TVPowerServer ACLs BEFORE copying the LocalSystem binary or
    // merging service tokens so a standard user cannot tamper with files during install.
    harden_service_directory_acls(&target_dir, &svc_tok)?;

    let target_exe = target_dir.join("tvpower-server.exe");

    // Merge any paired user tokens into service token store so phones don't need to re-pair
    let user_tok = user_tokens.unwrap_or_else(user_tokens_path);
    if user_tok.exists() {
        let svc_auth = AuthStore::new(svc_tok.clone());
        svc_auth.merge_from_file(&user_tok);
    }
    // Preserve user sharing.conf (disabled state / custom folder) when upgrading into Service Mode
    let user_sharing = user_tok.with_file_name("sharing.conf");
    let svc_sharing = svc_tok.with_file_name("sharing.conf");
    if user_sharing.exists() && !svc_sharing.exists() && is_safe_non_reparse_path(&user_sharing) {
        let _ = std::fs::copy(&user_sharing, &svc_sharing);
    }

    // Stop any running instance of service and wait for it to reach SERVICE_STOPPED
    let _ = uninstall_windows_service_quiet();
    if cur_exe != target_exe {
        replace_exe_safe(&cur_exe, &target_exe)?;
    }

    // Re-verify ACLs on the copied binary and token file
    harden_service_directory_acls(&target_dir, &svc_tok)?;

    // Open Windows Firewall ports (and clear any auto-generated Windows Block rules)
    let _ = fix_windows_firewall();

    let bin_cmd = format!("\"{}\" --service", target_exe.display());
    let name_w = to_wide(SERVICE_NAME);
    let disp_w = to_wide(SERVICE_DISPLAY);
    let bin_w = to_wide(&bin_cmd);

    unsafe {
        let scm = OpenSCManagerW(null(), null(), SC_MANAGER_ALL_ACCESS);
        if scm.is_null() {
            return Err("Administrator permission required to install Windows Service.".into());
        }
        // Retry CreateServiceW briefly in case SCM is still finishing deleting the old service entry
        let mut svc: SC_HANDLE = null_mut();
        for _ in 0..10 {
            svc = CreateServiceW(
                scm,
                name_w.as_ptr(),
                disp_w.as_ptr(),
                SERVICE_ALL_ACCESS,
                SERVICE_WIN32_OWN_PROCESS,
                SERVICE_AUTO_START,
                SERVICE_ERROR_NORMAL,
                bin_w.as_ptr(),
                null(),
                null_mut(),
                null(),
                null(), // LocalSystem
                null(),
            );
            if !svc.is_null() {
                break;
            }
            thread::sleep(Duration::from_millis(250));
        }
        if svc.is_null() {
            CloseServiceHandle(scm);
            return Err("Could not register TVPowerPcService.".into());
        }
        let started = StartServiceW(svc, 0, null());
        CloseServiceHandle(svc);
        CloseServiceHandle(scm);
        // Configure automatic recovery so SCM restarts TVPowerPcService after any unexpected exit
        let _ = Command::new(system32_exe("sc.exe"))
            .creation_flags(CREATE_NO_WINDOW)
            .args([
                "failure",
                SERVICE_NAME,
                "reset=",
                "60",
                "actions=",
                "restart/3000/restart/5000",
            ])
            .status();
        if started == 0 {
            return Err("Service installed, but failed to start immediately.".into());
        }
    }
    // Ensure the taskbar tray companion starts automatically on Windows login
    set_machine_tray_autostart(Some(&target_exe));
    Ok(())
}

/// Safely replaces a Windows executable even if another process (e.g. tray companion or
/// exiting input-agent) still holds a read/execute lock on `dst`: Windows allows renaming
/// a running `.exe` out of the way before copying the new binary into place.
pub(super) fn replace_exe_safe(src: &PathBuf, dst: &PathBuf) -> Result<(), String> {
    use std::os::windows::fs::MetadataExt;
    const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0400;

    if let Some(dir) = dst.parent() {
        // Best-effort cleanup of stale .old binaries from prior updates
        if let Ok(entries) = std::fs::read_dir(dir) {
            for e in entries.flatten() {
                let p = e.path();
                if p.extension().and_then(|s| s.to_str()) == Some("old") {
                    let _ = std::fs::remove_file(p);
                }
            }
        }
    }

    if let Ok(meta) = std::fs::symlink_metadata(dst) {
        if meta.file_type().is_symlink()
            || (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0
        {
            return Err("Refusing to overwrite symlink/reparse target executable".into());
        }
        // Delete or rename existing file BEFORE copying so we never inherit a pre-seeded
        // attacker DACL when installing into C:\ProgramData\TVPowerServer.
        if std::fs::remove_file(dst).is_err() {
            let backup = dst.with_file_name(format!("tvpower-server.{}.old", std::process::id()));
            let _ = std::fs::remove_file(&backup);
            std::fs::rename(dst, &backup)
                .map_err(|e| format!("Could not move previous binary aside: {}", e))?;
            if let Err(e) = std::fs::copy(src, dst) {
                let _ = std::fs::rename(&backup, dst);
                return Err(format!("Copy failed: {}", e));
            }
            let _ = std::fs::remove_file(&backup);
            return Ok(());
        }
    }

    std::fs::copy(src, dst).map_err(|e| format!("Copy failed: {}", e))?;
    Ok(())
}

/// Opens `TVPowerPcService` via SCM with the requested access masks, passes the handle to `f`,
/// and guarantees both handles are closed.
unsafe fn with_service_handle<T>(
    scm_access: u32,
    svc_access: u32,
    f: impl FnOnce(SC_HANDLE) -> T,
) -> Result<Option<T>, String> {
    let scm = OpenSCManagerW(null(), null(), scm_access);
    if scm.is_null() {
        return Err("Administrator permission required.".into());
    }
    let name_w = to_wide(SERVICE_NAME);
    let svc = OpenServiceW(scm, name_w.as_ptr(), svc_access);
    let result = if !svc.is_null() {
        let out = f(svc);
        CloseServiceHandle(svc);
        Some(out)
    } else {
        None
    };
    CloseServiceHandle(scm);
    Ok(result)
}

pub(super) fn uninstall_windows_service_quiet() -> Result<(), String> {
    unsafe {
        with_service_handle(SC_MANAGER_ALL_ACCESS, SERVICE_ALL_ACCESS, |svc| {
            let mut st: SERVICE_STATUS = core::mem::zeroed();
            ControlService(svc, SERVICE_CONTROL_STOP, &mut st);
            for _ in 0..33 {
                if QueryServiceStatus(svc, &mut st) == 0 || st.dwCurrentState == SERVICE_STOPPED {
                    break;
                }
                thread::sleep(Duration::from_millis(150));
            }
            DeleteService(svc);
            thread::sleep(Duration::from_millis(250));
        })?;
    }
    Ok(())
}

pub fn uninstall_windows_service(user_tokens: Option<PathBuf>) -> Result<(), String> {
    // Copy paired tokens from the ACL-hardened service store back into the user's token file
    // while we still hold Administrator privileges, so User Mode works immediately without re-pairing.
    let svc_tok = service_tokens_path();
    let user_tok = user_tokens.unwrap_or_else(user_tokens_path);
    if svc_tok.exists() {
        let user_auth = AuthStore::new(user_tok.clone());
        user_auth.merge_from_file(&svc_tok);
    }
    let svc_sharing = svc_tok.with_file_name("sharing.conf");
    let user_sharing = user_tok.with_file_name("sharing.conf");
    if svc_sharing.exists() && is_safe_non_reparse_path(&user_sharing) {
        if let Some(parent) = user_sharing.parent() {
            if is_safe_non_reparse_path(parent) {
                let _ = std::fs::create_dir_all(parent);
                if is_safe_non_reparse_path(&user_sharing) {
                    let _ = std::fs::copy(&svc_sharing, &user_sharing);
                }
            }
        }
    }
    uninstall_windows_service_quiet()?;
    set_run_reg_value(HKEY_LOCAL_MACHINE, "TVPowerServerTray", None);
    // Clean up ProgramData copy if we aren't currently executing from it
    if let (Ok(cur), Some(dir)) = (std::env::current_exe(), service_tokens_path().parent()) {
        let copied = dir.join("tvpower-server.exe");
        if cur != copied {
            let _ = std::fs::remove_file(copied);
        }
    }
    Ok(())
}

pub(super) fn set_machine_tray_autostart(exe_path: Option<&PathBuf>) {
    set_run_reg_value(HKEY_LOCAL_MACHINE, "TVPowerServerTray", exe_path);
}

const FIREWALL_RULES: [(&str, &str, &str); 3] = [
    ("TV Power PC Discovery", "UDP", "47890"),
    ("TV Power PC Control", "TCP", "47891"),
    ("TV Power PC Motion", "UDP", "47892"),
];

fn run_netsh(args: &[&str]) -> std::io::Result<std::process::Output> {
    Command::new(system32_exe("netsh.exe"))
        .creation_flags(CREATE_NO_WINDOW)
        .args(args)
        .output()
}

/// Removes any auto-generated Windows Firewall Block rules for tvpower-server.exe and adds
/// clean inbound Allow rules for Private/Domain networks.
pub fn fix_windows_firewall() -> Result<(), String> {
    for name in ["tvpower-server.exe", "TV Power PC Discovery", "TV Power PC Control", "TV Power PC Motion"] {
        let _ = run_netsh(&["advfirewall", "firewall", "delete", "rule", &format!("name={}", name)]);
    }
    if let Ok(cur_exe) = std::env::current_exe() {
        let _ = run_netsh(&[
            "advfirewall",
            "firewall",
            "delete",
            "rule",
            "name=all",
            &format!("program={}", cur_exe.display()),
        ]);
    }
    let mut failed = false;
    for (name, proto, port) in FIREWALL_RULES {
        let ok = run_netsh(&[
            "advfirewall", "firewall", "add", "rule",
            &format!("name={}", name),
            "dir=in", "action=allow",
            &format!("protocol={}", proto),
            &format!("localport={}", port),
            "profile=private,domain",
        ])
        .map(|o| o.status.success())
        .unwrap_or(false);
        if !ok {
            failed = true;
        }
    }
    if failed {
        Err("Administrator permission required to update Windows Firewall rules.".into())
    } else {
        Ok(())
    }
}

/// Removes all TV Power Windows Firewall rules (Discovery, Control, Motion, and exe rules).
pub fn remove_windows_firewall() -> Result<(), String> {
    let mut any_ok = false;
    let mut any_access_denied = false;
    for name in ["TV Power PC Discovery", "TV Power PC Control", "TV Power PC Motion", "tvpower-server.exe"] {
        if let Ok(o) = run_netsh(&["advfirewall", "firewall", "delete", "rule", &format!("name={}", name)]) {
            let txt = String::from_utf8_lossy(&o.stdout);
            if o.status.success() {
                any_ok = true;
            } else {
                let lower = txt.to_ascii_lowercase();
                if lower.contains("elevation")
                    || lower.contains("administrator")
                    || lower.contains("access is denied")
                    || lower.contains("administrateur")
                    || lower.contains("accès refusé")
                    || lower.contains("élévation")
                {
                    any_access_denied = true;
                }
            }
        }
    }
    if any_access_denied && !any_ok {
        Err("Administrator permission required to remove Windows Firewall rules.".into())
    } else {
        Ok(())
    }
}

/// Non-admin check: returns true if any TV Power allow rule is currently present in Windows Firewall.
pub(super) fn has_tvpower_firewall_rules() -> bool {
    FIREWALL_RULES.iter().any(|(name, _, _)| {
        run_netsh(&["advfirewall", "firewall", "show", "rule", &format!("name={}", name)])
            .map(|o| o.status.success())
            .unwrap_or(false)
    })
}

/// Non-admin check: detects whether Windows Defender Firewall has a Block rule for tvpower-server.exe.
pub(super) fn is_firewall_blocking_exe() -> bool {
    let has_block = |out: &std::process::Output| {
        String::from_utf8_lossy(&out.stdout).lines().any(|l| {
            let trimmed = l.trim();
            if let Some((lhs, rhs)) = trimmed.split_once(':') {
                let key = lhs.trim();
                let val = rhs.trim();
                (key.eq_ignore_ascii_case("Action") || key.eq_ignore_ascii_case("Aktion") || key.eq_ignore_ascii_case("Acción"))
                    && (val.contains("Block") || val.contains("Bloquer") || val.contains("Bloquear") || val.contains("Blockieren"))
            } else {
                false
            }
        })
    };
    if let Ok(out) = run_netsh(&["advfirewall", "firewall", "show", "rule", "name=tvpower-server.exe"]) {
        if has_block(&out) {
            return true;
        }
    }
    if let Ok(cur_exe) = std::env::current_exe() {
        if let Ok(out) = run_netsh(&[
            "advfirewall",
            "firewall",
            "show",
            "rule",
            "name=all",
            &format!("program={}", cur_exe.display()),
        ]) {
            if has_block(&out) {
                return true;
            }
        }
    }
    false
}

pub(super) fn is_service_installed() -> bool {
    unsafe { with_service_handle(0x0001, SERVICE_QUERY_STATUS, |_| true) }
        .ok()
        .flatten()
        .unwrap_or(false)
}

pub(super) fn is_service_running() -> bool {
    unsafe {
        with_service_handle(0x0001, SERVICE_QUERY_STATUS, |svc| {
            let mut st: SERVICE_STATUS = core::mem::zeroed();
            QueryServiceStatus(svc, &mut st) != 0
                && (st.dwCurrentState == SERVICE_RUNNING || st.dwCurrentState == SERVICE_START_PENDING)
        })
    }
    .ok()
    .flatten()
    .unwrap_or(false)
}

pub(super) fn service_ipc_key_path() -> PathBuf {
    service_tokens_path().with_file_name("ipc.key")
}

pub(super) fn service_agent_key_path() -> PathBuf {
    service_tokens_path().with_file_name("agent.key")
}

fn is_safe_non_reparse_path(path: &std::path::Path) -> bool {
    use std::os::windows::fs::MetadataExt;
    const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0400;
    let mut probe = PathBuf::new();
    for comp in path.components() {
        probe.push(comp);
        if matches!(comp, std::path::Component::Prefix(_) | std::path::Component::RootDir) {
            continue;
        }
        if let Ok(meta) = std::fs::symlink_metadata(&probe) {
            if meta.file_type().is_symlink()
                || (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0
            {
                return false;
            }
        }
    }
    true
}

/// Writes a service secret file with zero ACL race window: creates an empty placeholder first,
/// locks down ACLs to SYSTEM + Administrators (plus optional INTERACTIVE read), re-checks
/// symlink/reparse safety, and only then writes the secret bytes into the already-locked file.
pub(super) fn write_secret_file_with_acls(
    path: &std::path::Path,
    secret: &str,
    grant_interactive_read: bool,
) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    if !is_safe_non_reparse_path(path) {
        return Err("Refusing to write secret to symlink/reparse path".into());
    }
    // 1. Create (or truncate to empty) BEFORE locking ACLs so secret bytes never exist under inherited ACLs
    std::fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .open(path)
        .map_err(|e| e.to_string())?;

    // 2. Lock down ACLs immediately while the file is empty
    let icacls = system32_exe("icacls.exe");
    let path_str = path.to_string_lossy().to_string();
    let mut args: Vec<&str> = vec![
        &path_str,
        "/inheritance:r",
        "/grant:r",
        "*S-1-5-18:F",
        "/grant:r",
        "*S-1-5-32-544:F",
    ];
    if grant_interactive_read {
        // S-1-5-4 (INTERACTIVE) allows only processes in the local interactive console logon
        // session (the user's desktop tray companion), blocking remote users and AppContainers.
        args.push("/grant:r");
        args.push("*S-1-5-4:R");
    }
    let st = Command::new(&icacls)
        .creation_flags(CREATE_NO_WINDOW)
        .args(&args)
        .status()
        .map_err(|e| e.to_string())?;
    if !st.success() {
        let _ = std::fs::remove_file(path);
        return Err("Failed to lock down secret file ACLs".into());
    }

    // 3. Re-check non-reparse and write secret bytes into the locked-down file in place
    if !is_safe_non_reparse_path(path) {
        return Err("Secret file path became a symlink/reparse point".into());
    }
    let mut f = std::fs::OpenOptions::new()
        .write(true)
        .truncate(true)
        .open(path)
        .map_err(|e| e.to_string())?;
    f.write_all(secret.as_bytes()).map_err(|e| e.to_string())?;
    let _ = f.sync_all();
    Ok(())
}

fn read_service_ipc_key() -> Option<String> {
    let raw = std::fs::read_to_string(service_ipc_key_path()).ok()?;
    let trimmed = raw.trim();
    if trimmed.len() == 64 && trimmed.bytes().all(|b| b.is_ascii_hexdigit()) {
        Some(trimmed.to_string())
    } else {
        None
    }
}

pub(super) fn query_service_ipc(cmd: &str) -> Option<String> {
    let addr = std::net::SocketAddr::from(([127, 0, 0, 1], STATUS_IPC_PORT));
    let mut s = TcpStream::connect_timeout(&addr, Duration::from_millis(120)).ok()?;
    let _ = s.set_read_timeout(Some(Duration::from_millis(250)));
    if cmd == "VERSION" {
        writeln!(s, "VERSION").ok()?;
    } else if let Some(key) = read_service_ipc_key() {
        writeln!(s, "AUTH|{}|{}", key, cmd).ok()?;
    } else {
        // Fallback for pre-v2.5.0 service before user accepts upgrade
        writeln!(s, "{}", cmd).ok()?;
    }
    let mut line = String::new();
    BufReader::new(s).read_line(&mut line).ok()?;
    let resp = line.trim().to_string();
    if resp == "ERR|UNAUTHORIZED" {
        return None;
    }
    Some(resp)
}

pub(super) fn query_service_version() -> Option<String> {
    let reply = query_service_ipc("VERSION")?;
    reply.strip_prefix("VERSION|").map(|v| v.trim().to_string())
}

pub(super) fn query_service_logs() -> Option<String> {
    let addr = std::net::SocketAddr::from(([127, 0, 0, 1], STATUS_IPC_PORT));
    let mut s = TcpStream::connect_timeout(&addr, Duration::from_millis(150)).ok()?;
    let _ = s.set_read_timeout(Some(Duration::from_millis(500)));
    if let Some(key) = read_service_ipc_key() {
        writeln!(s, "AUTH|{}|LOGS", key).ok()?;
    } else {
        writeln!(s, "LOGS").ok()?;
    }
    let mut br = BufReader::new(s);
    let mut lines = Vec::new();
    let mut buf = String::new();
    loop {
        buf.clear();
        if br.read_line(&mut buf).ok()? == 0 {
            break;
        }
        let trimmed = buf.trim_end_matches(&['\r', '\n'][..]);
        if trimmed == "__END_LOGS__" || trimmed == "ERR|UNAUTHORIZED" {
            break;
        }
        lines.push(trimmed.to_string());
    }
    if lines.is_empty() {
        Some("(No connection events logged yet)".to_string())
    } else {
        Some(lines.join("\r\n"))
    }
}

pub fn start_windows_service() -> Result<(), String> {
    match unsafe { with_service_handle(SC_MANAGER_ALL_ACCESS, SERVICE_ALL_ACCESS, |svc| StartServiceW(svc, 0, null()) != 0) }? {
        Some(true) => Ok(()),
        Some(false) => Err("Could not start TVPowerPcService.".into()),
        None => Err("TVPowerPcService is not installed.".into()),
    }
}

pub fn stop_windows_service() -> Result<(), String> {
    match unsafe {
        with_service_handle(SC_MANAGER_ALL_ACCESS, SERVICE_ALL_ACCESS, |svc| {
            let mut st: SERVICE_STATUS = core::mem::zeroed();
            ControlService(svc, SERVICE_CONTROL_STOP, &mut st) != 0
        })
    }? {
        Some(true) => Ok(()),
        Some(false) => Err("Could not stop TVPowerPcService.".into()),
        None => Err("TVPowerPcService is not installed.".into()),
    }
}

// ── Auto-Start Registry Helpers (HKCU & HKLM) ────────────────────────────────

const RUN_SUBKEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
const RUN_VALUE: &str = "TVPowerServer";

fn set_run_reg_value(root: HKEY, val_name: &str, exe_path: Option<&PathBuf>) {
    let sub_w = to_wide(RUN_SUBKEY);
    let val_w = to_wide(val_name);
    unsafe {
        let mut hkey: HKEY = null_mut();
        if RegOpenKeyExW(root, sub_w.as_ptr(), 0, KEY_SET_VALUE, &mut hkey) != 0 {
            return;
        }
        if let Some(p) = exe_path {
            let cmd = format!("\"{}\"", p.display());
            let cmd_w = to_wide(&cmd);
            RegSetValueExW(hkey, val_w.as_ptr(), 0, REG_SZ, cmd_w.as_ptr() as *const u8, (cmd_w.len() * 2) as u32);
        } else {
            RegDeleteValueW(hkey, val_w.as_ptr());
        }
        RegCloseKey(hkey);
    }
}

pub(super) fn is_autostart_enabled() -> bool {
    let sub_w = to_wide(RUN_SUBKEY);
    let val_w = to_wide(RUN_VALUE);
    unsafe {
        let mut hkey: HKEY = null_mut();
        if RegOpenKeyExW(HKEY_CURRENT_USER, sub_w.as_ptr(), 0, KEY_QUERY_VALUE, &mut hkey) != 0 {
            return false;
        }
        let mut sz: u32 = 0;
        let exists = RegQueryValueExW(hkey, val_w.as_ptr(), null_mut(), null_mut(), null_mut(), &mut sz) == 0;
        RegCloseKey(hkey);
        exists
    }
}

pub(super) fn set_autostart(enable: bool) {
    let exe = if enable { std::env::current_exe().ok() } else { None };
    set_run_reg_value(HKEY_CURRENT_USER, RUN_VALUE, exe.as_ref());
}

fn read_reg_string(root: HKEY, subkey: &str, val_name: &str) -> Option<String> {
    let sub_w = to_wide(subkey);
    let val_w = to_wide(val_name);
    unsafe {
        let mut hkey: HKEY = null_mut();
        if RegOpenKeyExW(root, sub_w.as_ptr(), 0, KEY_QUERY_VALUE, &mut hkey) != 0 {
            return None;
        }
        let mut sz: u32 = 0;
        let mut ty: u32 = 0;
        let rc = RegQueryValueExW(hkey, val_w.as_ptr(), null_mut(), &mut ty, null_mut(), &mut sz);
        if rc != 0 || sz == 0 || sz > 4096 {
            RegCloseKey(hkey);
            return None;
        }
        let mut buf = vec![0u16; (sz as usize).div_ceil(2)];
        let rc2 = RegQueryValueExW(
            hkey,
            val_w.as_ptr(),
            null_mut(),
            &mut ty,
            buf.as_mut_ptr() as *mut u8,
            &mut sz,
        );
        RegCloseKey(hkey);
        if rc2 != 0 {
            return None;
        }
        let end = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
        let s = String::from_utf16_lossy(&buf[..end]).trim().to_string();
        if s.is_empty() { None } else { Some(s) }
    }
}

/// Queries Windows Registry for Steam installation paths (works in both User Mode and LocalSystem Service).
pub fn steam_registry_paths() -> Vec<PathBuf> {
    let queries = [
        (HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Valve\Steam", "InstallPath"),
        (HKEY_LOCAL_MACHINE, r"SOFTWARE\Valve\Steam", "InstallPath"),
        (HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamPath"),
        (HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamExe"),
    ];
    let mut out = Vec::new();
    for (root, subkey, val) in queries {
        if let Some(raw) = read_reg_string(root, subkey, val) {
            let normalized = raw.replace('/', "\\");
            let pb = PathBuf::from(&normalized);
            let dir = if pb.is_file() {
                pb.parent().map(PathBuf::from).unwrap_or(pb)
            } else {
                pb
            };
            if dir.exists() && !out.contains(&dir) {
                out.push(dir);
            }
        }
    }
    out
}

fn enum_reg_subkeys(root: HKEY, subkey: &str) -> Vec<String> {
    let mut out = Vec::new();
    let sub_w = to_wide(subkey);
    unsafe {
        let mut hkey: HKEY = null_mut();
        let open_rc = if subkey.is_empty() {
            hkey = root;
            0
        } else {
            RegOpenKeyExW(root, sub_w.as_ptr(), 0, KEY_ENUMERATE_SUB_KEYS, &mut hkey)
        };
        if open_rc != 0 {
            return out;
        }
        let mut idx: u32 = 0;
        let mut buf = [0u16; 512];
        loop {
            let mut len = buf.len() as u32;
            let rc = RegEnumKeyExW(
                hkey,
                idx,
                buf.as_mut_ptr(),
                &mut len,
                null_mut(),
                null_mut(),
                null_mut(),
                null_mut(),
            );
            if rc != 0 {
                break;
            }
            let name = String::from_utf16_lossy(&buf[..len as usize]);
            if !name.is_empty() {
                out.push(name);
            }
            idx += 1;
            if idx > 4096 {
                break;
            }
        }
        if !subkey.is_empty() {
            RegCloseKey(hkey);
        }
    }
    out
}

fn is_interactive_user_sid(sid: &str) -> bool {
    let up = sid.to_ascii_uppercase();
    up != ".DEFAULT"
        && !up.ends_with("_CLASSES")
        && up != "S-1-5-18"
        && up != "S-1-5-19"
        && up != "S-1-5-20"
}

/// Enumerates installed Microsoft Store / MSIX / UWP packages (`(package_full_name, package_root_folder)`)
/// from the current user's hive AND loaded user hives under `HKEY_USERS` (so LocalSystem Service
/// mode discovers every logged-in user's Store apps such as Spotify, WhatsApp, Netflix, Xbox, etc.).
pub fn enumerate_store_app_packages() -> Vec<(String, PathBuf)> {
    const REPO_SUBKEY: &str =
        r"Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages";
    let mut results = Vec::new();
    let mut seen = std::collections::HashSet::new();

    let mut scan_root = |root: HKEY, prefix: &str| {
        let repo_path = if prefix.is_empty() {
            REPO_SUBKEY.to_string()
        } else {
            format!(r"{}\{}", prefix, REPO_SUBKEY)
        };
        for pkg_name in enum_reg_subkeys(root, &repo_path) {
            let key_low = pkg_name.to_ascii_lowercase();
            if seen.contains(&key_low) {
                continue;
            }
            let full_sub = format!(r"{}\{}", repo_path, pkg_name);
            if let Some(root_dir) = read_reg_string(root, &full_sub, "PackageRootFolder") {
                let pb = PathBuf::from(&root_dir);
                if pb.exists() && seen.insert(key_low) {
                    results.push((pkg_name, pb));
                }
            }
        }
    };

    scan_root(HKEY_CURRENT_USER, "");
    for sid in enum_reg_subkeys(HKEY_USERS, "") {
        if is_interactive_user_sid(&sid) {
            scan_root(HKEY_USERS, &sid);
        }
    }

    results
}

/// Resolves a Windows PRI / indirect resource string (e.g. `@{PkgFullName?ms-resource://...}`)
/// into its localized display name via `shlwapi!SHLoadIndirectString`.
pub fn resolve_indirect_string(indirect: &str) -> Option<String> {
    let src_w = to_wide(indirect);
    let mut out = [0u16; 256];
    let hr = unsafe {
        SHLoadIndirectString(src_w.as_ptr(), out.as_mut_ptr(), out.len() as u32, null_mut())
    };
    if hr != 0 {
        return None;
    }
    let end = out.iter().position(|&c| c == 0).unwrap_or(out.len());
    let s = String::from_utf16_lossy(&out[..end]).trim().to_string();
    if s.is_empty() { None } else { Some(s) }
}

/// Reads `<PkgFullName>\<AppId>\Capabilities\ApplicationName` if registered in AppModel.
pub fn read_store_app_capability_name(pkg_full_name: &str, app_id: &str) -> Option<String> {
    const REPO_SUBKEY: &str =
        r"Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages";
    let rel = format!(r"{}\{}\{}\Capabilities", REPO_SUBKEY, pkg_full_name, app_id);
    if let Some(n) = read_reg_string(HKEY_CURRENT_USER, &rel, "ApplicationName") {
        if !n.starts_with("@{") && !n.starts_with("ms-resource:") {
            return Some(n);
        }
    }
    for sid in enum_reg_subkeys(HKEY_USERS, "") {
        if !is_interactive_user_sid(&sid) {
            continue;
        }
        let full = format!(r"{}\{}", sid, rel);
        if let Some(n) = read_reg_string(HKEY_USERS, &full, "ApplicationName") {
            if !n.starts_with("@{") && !n.starts_with("ms-resource:") {
                return Some(n);
            }
        }
    }
    None
}

pub(super) fn run_elevated_self(arg: &str) -> bool {
    let Ok(exe) = std::env::current_exe() else {
        return false;
    };
    let verb = to_wide("runas");
    let file = to_wide(&exe.display().to_string());
    let params = to_wide(arg);
    let rc = unsafe {
        ShellExecuteW(null_mut(), verb.as_ptr(), file.as_ptr(), params.as_ptr(), null(), SW_HIDE)
    };
    (rc as isize) > 32
}


/// Locks down `C:\ProgramData\TVPowerServer` and its `tokens.txt` using language-independent
/// well-known Windows SIDs:
/// - Service directory: SYSTEM (Full), Administrators (Full), Users (Read & Execute only)
///   so the unprivileged tray companion can run `tvpower-server.exe` without write access.
/// - `tokens.txt`: SYSTEM (Full) & Administrators (Full) only — blocks standard users from
///   reading or injecting paired device tokens for the LocalSystem service.
pub(super) fn harden_service_directory_acls(
    dir: &std::path::Path,
    tokens_path: &std::path::Path,
) -> Result<(), String> {
    use std::os::windows::fs::MetadataExt;
    const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0400;

    std::fs::create_dir_all(dir).map_err(|e| format!("Failed to create service dir: {}", e))?;
    if let Ok(meta) = std::fs::symlink_metadata(dir) {
        if meta.file_type().is_symlink()
            || (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0
        {
            return Err("Refusing to install service into a symlink/junction directory".into());
        }
    }

    let icacls = system32_exe("icacls.exe");
    let st_dir = Command::new(&icacls)
        .creation_flags(CREATE_NO_WINDOW)
        .args([
            &dir.to_string_lossy(),
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:(OI)(CI)F",
            "/grant:r",
            "*S-1-5-32-544:(OI)(CI)F",
            "/grant:r",
            "*S-1-5-32-545:(OI)(CI)RX",
        ])
        .status()
        .map_err(|e| format!("Failed to run icacls on service dir: {}", e))?;
    if !st_dir.success() {
        return Err("Failed to harden service directory ACLs".into());
    }

    if let Ok(meta) = std::fs::symlink_metadata(tokens_path) {
        if meta.file_type().is_symlink()
            || (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0
        {
            return Err("Refusing to harden symlink/junction tokens file".into());
        }
    } else {
        let _ = std::fs::OpenOptions::new()
            .create(true)
            .write(true)
            .truncate(false)
            .open(tokens_path);
    }
    let st_tok = Command::new(&icacls)
        .creation_flags(CREATE_NO_WINDOW)
        .args([
            &tokens_path.to_string_lossy(),
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:F",
            "/grant:r",
            "*S-1-5-32-544:F",
        ])
        .status()
        .map_err(|e| format!("Failed to run icacls on tokens.txt: {}", e))?;
    if !st_tok.success() {
        return Err("Failed to harden service tokens ACLs".into());
    }

    // Explicitly harden tvpower-server.exe itself so no pre-existing file DACL can allow
    // standard users to tamper with the LocalSystem service executable.
    let exe_path = dir.join("tvpower-server.exe");
    if let Ok(meta) = std::fs::symlink_metadata(&exe_path) {
        if meta.file_type().is_symlink()
            || (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0
        {
            return Err("Refusing to harden symlink/junction service binary".into());
        }
        let st_exe = Command::new(&icacls)
            .creation_flags(CREATE_NO_WINDOW)
            .args([
                &exe_path.to_string_lossy(),
                "/inheritance:r",
                "/grant:r",
                "*S-1-5-18:F",
                "/grant:r",
                "*S-1-5-32-544:F",
                "/grant:r",
                "*S-1-5-32-545:RX",
            ])
            .status()
            .map_err(|e| format!("Failed to run icacls on tvpower-server.exe: {}", e))?;
        if !st_exe.success() {
            return Err("Failed to harden service binary ACLs".into());
        }
    }

    // Proactively create and lock down V2 token pin sidecar so future V2 writes never inherit Users:RX
    let v2_path = dir.join("tokens_v2.txt");
    if !is_safe_non_reparse_path(&v2_path) {
        return Err("Refusing to harden reparse-point tokens_v2.txt in service directory".into());
    }
    if !v2_path.exists() {
        let _ = std::fs::OpenOptions::new()
            .write(true)
            .create(true)
            .truncate(false)
            .open(&v2_path);
    }
    if !is_safe_non_reparse_path(&v2_path) {
        return Err("Refusing to harden reparse-point tokens_v2.txt in service directory".into());
    }
    let st_v2 = Command::new(&icacls)
        .creation_flags(CREATE_NO_WINDOW)
        .args([
            &v2_path.to_string_lossy(),
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:F",
            "/grant:r",
            "*S-1-5-32-544:F",
        ])
        .status()
        .map_err(|e| format!("Failed to run icacls on tokens_v2.txt: {}", e))?;
    if !st_v2.success() {
        return Err("Failed to harden tokens_v2.txt ACLs".into());
    }
    Ok(())
}

