//! Cross-platform file, clipboard & URL sharing controller for TV Power PC Server.
//!
//! Responsibilities:
//! - Persistent sharing configuration (`sharing.conf`: `disabled`, `share_dir`).
//! - OS-native default save folder (`<Downloads>/TVPower` on Windows, macOS & Linux).
//! - Live active transfer snapshot + atomic `cancel_current` / `cancel_all` flags shared
//!   across transfer worker threads, tray/menu-bar UI, and Windows Service IPC.
//! - Hardened filename sanitizer (traversal, reserved names, BiDi RLO spoofing), atomic
//!   non-overwriting `.part` writer with RAII cleanup, symlink/reparse rejection, startup
//!   orphan `.part` sweep, pre-flight & periodic disk-space checks, bounded subprocess helpers,
//!   and strict `http`/`https` URL validation.

use crate::auth::generate_nonce16;
use crate::i18n::{fmt4, Str};
use crate::protocol::{
    MAX_URL_BYTES, SHARING_ERR_CANCELLED_ALL_BY_PC, SHARING_ERR_CANCELLED_BY_PC,
    SHARING_ERR_DIR_UNAVAILABLE, SHARING_ERR_DISABLED, SHARING_ERR_IO, SHARING_ERR_NO_SPACE,
    SHARING_ERR_PERMISSION,
};
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufWriter, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Mutex;
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// Reserve 64 MiB headroom on the target filesystem so uploads never fill a system drive to 100%.
pub const DISK_HEADROOM_BYTES: u64 = 64 * 1024 * 1024;
/// Re-verify free disk space every 32 MiB during large uploads so concurrent disk usage is caught.
pub const PERIODIC_DISK_CHECK_BYTES: u64 = 32 * 1024 * 1024;
/// Upper bound on files accepted in a single transfer stream (prevents inode-flooding DoS).
pub const MAX_FILES_PER_TRANSFER_SESSION: u32 = 2000;
const PART_PREFIX: &str = ".tvpower-";
const PART_SUFFIX: &str = ".part";
const MAX_FILENAME_BYTES: usize = 180;

#[derive(Debug, Clone, Default)]
pub struct SharingCliOverrides {
    pub disable_sharing: bool,
    pub share_dir: Option<PathBuf>,
}

/// Parses shared `--disable-sharing` and `--share-dir <PATH>` CLI flags consistently across
/// Windows, macOS, and Linux.
pub fn parse_sharing_cli_overrides(args: &[String]) -> SharingCliOverrides {
    let disable_sharing = args.iter().any(|a| a == "--disable-sharing");
    let share_dir = args
        .iter()
        .position(|a| a == "--share-dir")
        .and_then(|i| args.get(i + 1))
        .map(PathBuf::from)
        .and_then(|p| validate_custom_share_dir(&p).ok());
    SharingCliOverrides {
        disable_sharing,
        share_dir,
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct TransferSnapshot {
    pub active: bool,
    pub client_name: String,
    pub filename: String,
    pub batch_index: u16,
    pub batch_total: u16,
    pub bytes_received: u64,
    pub total_bytes: u64,
}

impl TransferSnapshot {
    pub fn percent(&self) -> u8 {
        match self.bytes_received.saturating_mul(100).checked_div(self.total_bytes) {
            Some(pct) => pct.min(100) as u8,
            None => if self.active { 100 } else { 0 },
        }
    }

    #[allow(dead_code)]
    pub fn progress_label(&self) -> String {
        fmt4(
            Str::MenuReceivingFile,
            &self.batch_index.to_string(),
            &self.batch_total.to_string(),
            &self.filename,
            &self.percent().to_string(),
        )
    }
}

/// Thread-safe sharing configuration & live file-transfer coordinator.
pub struct SharingController {
    config_path: PathBuf,
    enabled: AtomicBool,
    config_gen: AtomicU64,
    custom_dir: Mutex<Option<PathBuf>>,
    default_dir_resolver: Box<dyn Fn() -> Option<PathBuf> + Send + Sync>,
    persist_lock: Mutex<()>,
    active_transfers: AtomicUsize,
    cancel_current: AtomicBool,
    cancel_all: AtomicBool,
    transfer_state: Mutex<TransferSnapshot>,
    latest_notif: Mutex<(u64, String, String)>,
}

impl SharingController {
    pub fn new(
        config_path: PathBuf,
        default_dir_resolver: impl Fn() -> Option<PathBuf> + Send + Sync + 'static,
    ) -> Self {
        let mut enabled = true;
        let mut custom_dir: Option<PathBuf> = None;
        if let Ok(contents) = fs::read_to_string(&config_path) {
            for line in contents.lines() {
                let trimmed = line.trim();
                if let Some(val) = trimmed.strip_prefix("disabled=") {
                    enabled = val.trim() != "1" && !val.trim().eq_ignore_ascii_case("true");
                } else if let Some(val) = trimmed.strip_prefix("share_dir=") {
                    let clean = val.trim();
                    if !clean.is_empty() {
                        if let Ok(valid) = validate_custom_share_dir(Path::new(clean)) {
                            custom_dir = Some(valid);
                        }
                    }
                }
            }
        }
        Self {
            config_path,
            enabled: AtomicBool::new(enabled),
            config_gen: AtomicU64::new(1),
            custom_dir: Mutex::new(custom_dir),
            default_dir_resolver: Box::new(default_dir_resolver),
            persist_lock: Mutex::new(()),
            active_transfers: AtomicUsize::new(0),
            cancel_current: AtomicBool::new(false),
            cancel_all: AtomicBool::new(false),
            transfer_state: Mutex::new(TransferSnapshot::default()),
            latest_notif: Mutex::new((0, String::new(), String::new())),
        }
    }

    pub fn is_enabled(&self) -> bool {
        self.enabled.load(Ordering::Acquire)
    }

    pub fn config_gen(&self) -> u64 {
        self.config_gen.load(Ordering::Acquire)
    }

    pub fn set_enabled(&self, enabled: bool) {
        let prev = self.enabled.swap(enabled, Ordering::AcqRel);
        if prev != enabled {
            self.config_gen.fetch_add(1, Ordering::AcqRel);
        }
        if !enabled {
            self.cancel_all();
        }
        self.persist();
    }

    pub fn apply_cli_overrides(&self, overrides: &SharingCliOverrides) {
        if let Some(ref dir) = overrides.share_dir {
            *self.custom_dir.lock().unwrap_or_else(|e| e.into_inner()) = Some(dir.clone());
        }
        if overrides.disable_sharing {
            if self.enabled.swap(false, Ordering::AcqRel) {
                self.config_gen.fetch_add(1, Ordering::AcqRel);
            }
            self.cancel_all();
        }
    }

    pub fn is_custom_dir(&self) -> bool {
        self.custom_dir
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_some()
    }

    /// Resolves the target share directory, returning `Err` if no desktop user Downloads path
    /// is available (e.g. Windows Service Mode with nobody logged in and no custom dir set).
    pub fn resolve_share_dir(&self) -> Result<PathBuf, (u8, String)> {
        if let Some(custom) = self
            .custom_dir
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
        {
            return Ok(custom);
        }
        (self.default_dir_resolver)().ok_or_else(|| {
            (
                SHARING_ERR_DIR_UNAVAILABLE,
                "No active desktop user session for default Downloads folder".to_string(),
            )
        })
    }

    /// Best-effort share directory for display/UI actions.
    pub fn share_dir(&self) -> PathBuf {
        self.resolve_share_dir()
            .unwrap_or_else(|_| fallback_default_share_dir())
    }

    pub fn set_share_dir(&self, dir: Option<PathBuf>) -> Result<(), &'static str> {
        let validated = match dir {
            Some(p) if !p.as_os_str().is_empty() => Some(validate_custom_share_dir(&p)?),
            _ => None,
        };
        *self.custom_dir.lock().unwrap_or_else(|e| e.into_inner()) = validated;
        self.persist();
        Ok(())
    }

    fn persist(&self) {
        let _guard = self.persist_lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(parent) = self.config_path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let disabled_val = if self.is_enabled() { "0" } else { "1" };
        let dir_val = self
            .custom_dir
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .map(|p| p.to_string_lossy().replace(['\r', '\n'], ""))
            .unwrap_or_default();
        let body = format!("disabled={}\nshare_dir={}\n", disabled_val, dir_val);
        let nonce = generate_nonce16();
        let tmp = self.config_path.with_extension(format!(
            "conf.{:02x}{:02x}{:02x}{:02x}.tmp",
            nonce[0], nonce[1], nonce[2], nonce[3]
        ));
        if fs::write(&tmp, body.as_bytes()).is_ok()
            && fs::rename(&tmp, &self.config_path).is_err()
        {
            let _ = fs::write(&self.config_path, body.as_bytes());
            let _ = fs::remove_file(&tmp);
        }
    }

    pub fn record_notification(&self, title: &str, body: &str) {
        let mut g = self.latest_notif.lock().unwrap_or_else(|e| e.into_inner());
        g.0 = g.0.saturating_add(1);
        g.1 = title.replace(['|', '\r', '\n'], " ");
        g.2 = body.replace(['|', '\r', '\n'], " ");
    }

    #[allow(dead_code)]
    pub fn latest_notification(&self) -> (u64, String, String) {
        self.latest_notif
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn try_begin_transfer_session(&self) -> Option<TransferSessionGuard<'_>> {
        if self
            .active_transfers
            .compare_exchange(0, 1, Ordering::AcqRel, Ordering::Acquire)
            .is_err()
        {
            return None;
        }
        self.cancel_current.store(false, Ordering::Release);
        self.cancel_all.store(false, Ordering::Release);
        Some(TransferSessionGuard { ctrl: self })
    }

    pub fn reset_file_cancel_flag(&self) {
        self.cancel_current.store(false, Ordering::Release);
    }

    pub fn update_active_file(
        &self,
        client_name: &str,
        filename: &str,
        batch_index: u16,
        batch_total: u16,
        bytes_received: u64,
        total_bytes: u64,
    ) {
        let mut g = self.transfer_state.lock().unwrap_or_else(|e| e.into_inner());
        g.active = true;
        g.client_name = client_name.to_string();
        g.filename = filename.to_string();
        g.batch_index = batch_index;
        g.batch_total = batch_total;
        g.bytes_received = bytes_received;
        g.total_bytes = total_bytes;
    }

    pub fn update_progress(&self, bytes_received: u64) {
        let mut g = self.transfer_state.lock().unwrap_or_else(|e| e.into_inner());
        if g.active {
            g.bytes_received = bytes_received;
        }
    }

    pub fn clear_active_file(&self) {
        let mut g = self.transfer_state.lock().unwrap_or_else(|e| e.into_inner());
        *g = TransferSnapshot::default();
    }

    pub fn snapshot(&self) -> TransferSnapshot {
        self.transfer_state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn cancel_current(&self) {
        self.cancel_current.store(true, Ordering::Release);
    }

    pub fn cancel_all(&self) {
        self.cancel_all.store(true, Ordering::Release);
        self.cancel_current.store(true, Ordering::Release);
    }

    pub fn check_abort_code(&self) -> Option<u8> {
        if !self.is_enabled() {
            return Some(SHARING_ERR_DISABLED);
        }
        if self.cancel_all.load(Ordering::Acquire) {
            return Some(SHARING_ERR_CANCELLED_ALL_BY_PC);
        }
        if self.cancel_current.load(Ordering::Acquire) {
            return Some(SHARING_ERR_CANCELLED_BY_PC);
        }
        None
    }

    pub fn is_cancel_all_requested(&self) -> bool {
        self.cancel_all.load(Ordering::Acquire)
    }
}

pub struct TransferSessionGuard<'a> {
    ctrl: &'a SharingController,
}

impl Drop for TransferSessionGuard<'_> {
    fn drop(&mut self) {
        self.ctrl.clear_active_file();
        self.ctrl.cancel_current.store(false, Ordering::Release);
        self.ctrl.cancel_all.store(false, Ordering::Release);
        self.ctrl.active_transfers.store(0, Ordering::Release);
    }
}

// ── Filename Sanitization, Path & URL Validation, Formatting ────────────────

fn is_bidi_or_format_char(ch: char) -> bool {
    matches!(
        ch as u32,
        0x061C
            | 0x200E..=0x200F
            | 0x202A..=0x202E
            | 0x2066..=0x2069
            | 0xFEFF
    )
}

/// Strictly sanitizes an untrusted filename from a mobile client so it is safe on
/// Windows, macOS, and Linux (no traversal, no control/BiDi RLO spoofing/forbidden chars,
/// no Windows reserved device names, UTF-8 safe length clamp preserving extension).
pub fn sanitize_filename(raw: &str) -> String {
    let tail = raw.rsplit(['/', '\\']).next().unwrap_or("");
    let mut cleaned = String::with_capacity(tail.len().min(MAX_FILENAME_BYTES));
    for ch in tail.chars() {
        if ch.is_control() || is_bidi_or_format_char(ch) {
            continue;
        }
        match ch {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => cleaned.push('_'),
            _ => cleaned.push(ch),
        }
    }
    let mut s = cleaned.trim().trim_end_matches(['.', ' ']).to_string();
    while s.starts_with('.') {
        s.remove(0);
    }
    s = s.trim().trim_end_matches(['.', ' ']).to_string();

    if s.is_empty() {
        return "received_file".to_string();
    }

    let stem = s.split('.').next().unwrap_or("");
    if is_windows_reserved_name(stem) {
        s = format!("_{}", s);
    }

    clamp_filename_utf8(&s, MAX_FILENAME_BYTES)
}

fn is_windows_reserved_name(stem: &str) -> bool {
    let upper = stem.trim().to_ascii_uppercase();
    matches!(
        upper.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    )
}

fn clamp_filename_utf8(name: &str, max_bytes: usize) -> String {
    if name.len() <= max_bytes {
        return name.to_string();
    }
    let (stem, ext) = match name.rfind('.') {
        Some(dot) if dot > 0 && name.len() - dot <= 24 => (&name[..dot], &name[dot..]),
        _ => (name, ""),
    };
    let budget = max_bytes.saturating_sub(ext.len()).max(1);
    let mut end = budget.min(stem.len());
    while end > 0 && !stem.is_char_boundary(end) {
        end -= 1;
    }
    let kept = stem[..end].trim_end_matches(['.', ' ']);
    let base = if kept.is_empty() { "file" } else { kept };
    format!("{}{}", base, ext)
}

/// Validates a user-configured custom share directory path (must be absolute, local, and
/// free of `..` traversal, UNC/device prefixes, or control characters).
pub fn validate_custom_share_dir(path: &Path) -> Result<PathBuf, &'static str> {
    let s = path.to_string_lossy();
    if s.trim().is_empty() {
        return Err("Share folder path is empty");
    }
    if s.chars().any(|c| c.is_control()) {
        return Err("Share folder path contains control characters");
    }
    if s.starts_with(r"\\") || s.starts_with("//") {
        return Err("Network/device share paths are not supported");
    }
    if !path.is_absolute() {
        return Err("Share folder must be an absolute path");
    }
    for comp in path.components() {
        if matches!(comp, Component::ParentDir) {
            return Err("Share folder path must not contain '..'");
        }
    }
    Ok(path.to_path_buf())
}

/// Strictly validates a web URL for `OP_OPEN_URL` (only printable ASCII `http://` and `https://`
/// without shell/Explorer metacharacters and with a non-empty host authority).
pub fn validate_http_url(raw: &str) -> Result<String, &'static str> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("Empty URL");
    }
    if trimmed.len() > MAX_URL_BYTES {
        return Err("URL is too long");
    }
    if trimmed.chars().any(|c| {
        !c.is_ascii()
            || c.is_control()
            || c.is_whitespace()
            || matches!(c, '"' | '\\' | '<' | '>' | '`' | '{' | '}' | '|' | '^')
    }) {
        return Err("URL contains unsupported characters");
    }
    let lower = trimmed.to_ascii_lowercase();
    let after_scheme = if lower.starts_with("https://") {
        &trimmed[8..]
    } else if lower.starts_with("http://") {
        &trimmed[7..]
    } else {
        return Err("Only http:// and https:// URLs are allowed");
    };
    let authority = after_scheme
        .split(['/', '?', '#'])
        .next()
        .unwrap_or("");
    if authority.is_empty()
        || authority.starts_with(['/', '\\', '?', '#', '@', ':', '.'])
        || authority.ends_with('@')
    {
        return Err("URL is missing a valid host");
    }
    Ok(trimmed.to_string())
}

pub fn format_bytes_human(bytes: u64) -> String {
    const KB: f64 = 1024.0;
    const MB: f64 = 1024.0 * 1024.0;
    const GB: f64 = 1024.0 * 1024.0 * 1024.0;
    let b = bytes as f64;
    if b >= GB {
        format!("{:.1} GB", b / GB)
    } else if b >= MB {
        format!("{:.1} MB", b / MB)
    } else if b >= KB {
        format!("{:.0} KB", b / KB)
    } else {
        format!("{} B", bytes)
    }
}

// ── Bounded Subprocess Helpers (macOS & Linux Clipboard / df) ───────────────

/// Spawns a subprocess, reads at most `max_bytes` from stdout within `timeout`, and kills the
/// child if it stalls or exceeds the cap (preventing OOM bombs and stalled clipboard owners).
#[allow(dead_code)]
pub fn run_command_bounded_stdout(
    mut cmd: std::process::Command,
    max_bytes: usize,
    timeout: Duration,
) -> Result<(bool, Vec<u8>, bool), io::Error> {
    use std::process::Stdio;
    cmd.stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    let mut child = cmd.spawn()?;
    let stdout = child.stdout.take();
    let reader = thread::spawn(move || {
        let mut buf = Vec::new();
        let mut exceeded = false;
        if let Some(mut s) = stdout {
            let mut tmp = [0u8; 4096];
            loop {
                match s.read(&mut tmp) {
                    Ok(0) => break,
                    Ok(n) => {
                        if buf.len() + n > max_bytes {
                            let take = max_bytes.saturating_sub(buf.len());
                            buf.extend_from_slice(&tmp[..take]);
                            exceeded = true;
                            break;
                        }
                        buf.extend_from_slice(&tmp[..n]);
                    }
                    Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                    Err(_) => break,
                }
            }
        }
        (buf, exceeded)
    });

    let deadline = Instant::now() + timeout;
    let mut exited_ok = false;
    loop {
        match child.try_wait() {
            Ok(Some(st)) => {
                exited_ok = st.success();
                break;
            }
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    break;
                }
                thread::sleep(Duration::from_millis(15));
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                break;
            }
        }
    }
    let (data, exceeded) = reader.join().unwrap_or_else(|_| (Vec::new(), false));
    Ok((exited_ok, data, exceeded))
}

/// Spawns a clipboard writer (`pbcopy`, `wl-copy`, `xclip`, `xsel`), writes `stdin_data`, closes
/// stdin, and polls briefly to verify the process did not fail immediately (e.g. missing display).
/// Returns `Ok(true)` if the process succeeded or daemonized cleanly, `Ok(false)` if it exited
/// with a non-zero error code.
#[allow(dead_code)]
pub fn run_command_write_clipboard(
    mut cmd: std::process::Command,
    stdin_data: &[u8],
    grace: Duration,
) -> Result<bool, io::Error> {
    use std::process::Stdio;
    cmd.stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    let mut child = cmd.spawn()?;
    // Write stdin on a detached thread so a hung compositor/X11 selection cannot stall the
    // caller's TCP thread beyond `grace` when `stdin_data` exceeds the OS pipe buffer (16-64 KiB).
    let writer_done = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
    if let Some(mut stdin) = child.stdin.take() {
        let payload = stdin_data.to_vec();
        let done_flag = writer_done.clone();
        let _ = thread::Builder::new().name("tvp-clip-write".into()).spawn(move || {
            let _ = stdin.write_all(&payload);
            let _ = stdin.flush();
            drop(stdin);
            done_flag.store(true, std::sync::atomic::Ordering::Release);
        });
    } else {
        writer_done.store(true, std::sync::atomic::Ordering::Release);
    }
    let deadline = Instant::now() + grace;
    loop {
        match child.try_wait() {
            Ok(Some(st)) => return Ok(st.success()),
            Ok(None) => {
                if Instant::now() >= deadline {
                    if !writer_done.load(std::sync::atomic::Ordering::Acquire) {
                        // Child stalled without draining stdin — kill & reap to fail fast.
                        let _ = child.kill();
                        let _ = child.wait();
                        return Ok(false);
                    }
                    // Process drained stdin and stayed alive (e.g. clipboard owner daemon) — reap in background.
                    let _ = thread::spawn(move || {
                        let _ = child.wait();
                    });
                    return Ok(true);
                }
                thread::sleep(Duration::from_millis(15));
            }
            Err(_) => return Ok(false),
        }
    }
}

// ── Default OS Downloads Folder ─────────────────────────────────────────────

pub fn fallback_default_share_dir() -> PathBuf {
    #[cfg(target_os = "linux")]
    {
        if let Some(dl) = read_xdg_download_dir() {
            return dl.join("TVPower");
        }
    }
    if let Ok(home) = std::env::var("HOME") {
        if !home.trim().is_empty() {
            return PathBuf::from(home).join("Downloads").join("TVPower");
        }
    }
    if let Ok(profile) = std::env::var("USERPROFILE") {
        if !profile.trim().is_empty() {
            return PathBuf::from(profile).join("Downloads").join("TVPower");
        }
    }
    std::env::temp_dir().join("TVPower")
}

#[cfg(target_os = "linux")]
fn read_xdg_download_dir() -> Option<PathBuf> {
    let home = std::env::var("HOME").ok()?;
    let config_home = std::env::var("XDG_CONFIG_HOME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(&home).join(".config"));
    let dirs_file = config_home.join("user-dirs.dirs");
    let content = fs::read_to_string(dirs_file).ok()?;
    for line in content.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("XDG_DOWNLOAD_DIR=") {
            let unquoted = rest.trim().trim_matches('"');
            let expanded = if let Some(rel) = unquoted.strip_prefix("$HOME/") {
                PathBuf::from(&home).join(rel)
            } else if unquoted == "$HOME" {
                PathBuf::from(&home)
            } else {
                PathBuf::from(unquoted)
            };
            if expanded.is_absolute() {
                return Some(expanded);
            }
        }
    }
    None
}

// ── Directory Validation, Disk Space & Orphan Cleanup ───────────────────────

#[cfg(windows)]
fn windows_reparse_tag(path: &Path) -> Option<u32> {
    use std::os::windows::ffi::OsStrExt;
    #[repr(C)]
    #[allow(non_snake_case, clippy::upper_case_acronyms)]
    struct FILETIME {
        dwLowDateTime: u32,
        dwHighDateTime: u32,
    }
    #[repr(C)]
    #[allow(non_snake_case, clippy::upper_case_acronyms)]
    struct WIN32_FIND_DATAW {
        dwFileAttributes: u32,
        ftCreationTime: FILETIME,
        ftLastAccessTime: FILETIME,
        ftLastWriteTime: FILETIME,
        nFileSizeHigh: u32,
        nFileSizeLow: u32,
        dwReserved0: u32,
        dwReserved1: u32,
        cFileName: [u16; 260],
        cAlternateFileName: [u16; 14],
    }
    extern "system" {
        fn FindFirstFileW(lp_file_name: *const u16, lp_find_file_data: *mut WIN32_FIND_DATAW) -> isize;
        fn FindClose(h_find_file: isize) -> i32;
    }
    const INVALID_HANDLE_VALUE: isize = -1;
    // FindFirstFileW fails on drive roots (`C:\`) and paths ending with a trailing separator.
    let raw = path.as_os_str().to_string_lossy();
    let trimmed = raw.trim_end_matches(['\\', '/']);
    if trimmed.is_empty() || (trimmed.len() == 2 && trimmed.as_bytes()[1] == b':') {
        return None;
    }
    let wide: Vec<u16> = std::ffi::OsStr::new(trimmed)
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();
    unsafe {
        let mut data: WIN32_FIND_DATAW = core::mem::zeroed();
        let h = FindFirstFileW(wide.as_ptr(), &mut data);
        if h == INVALID_HANDLE_VALUE {
            return None;
        }
        let tag = data.dwReserved0;
        FindClose(h);
        Some(tag)
    }
}

#[cfg(windows)]
fn is_windows_cloud_files_tag(tag: u32) -> bool {
    // Microsoft Cloud Files (OneDrive / iCloud / Dropbox Files On-Demand) placeholder tags:
    // IO_REPARSE_TAG_CLOUD (0x9000_001A) through IO_REPARSE_TAG_CLOUD_F (0x9000_F01A).
    const IO_REPARSE_TAG_CLOUD_BASE: u32 = 0x9000_001A;
    const IO_REPARSE_TAG_CLOUD_MASK: u32 = 0x0000_F000;
    (tag & !IO_REPARSE_TAG_CLOUD_MASK) == IO_REPARSE_TAG_CLOUD_BASE
}

/// Returns true for OS-managed root-level symlinks that must be traversed on macOS (`/var`,
/// `/tmp`, `/etc` -> `/private/*`) and immutable Linux distros (Fedora Silverblue, Bazzite,
/// SteamOS where root-owned `/home`, `/var`, `/tmp` are OS-managed symlinks).
pub fn is_trusted_os_root_symlink(probe: &Path, meta: &fs::Metadata) -> bool {
    #[cfg(target_os = "macos")]
    {
        let _ = meta;
        if probe == Path::new("/var") || probe == Path::new("/tmp") || probe == Path::new("/etc") {
            return true;
        }
    }
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::MetadataExt;
        if meta.file_type().is_symlink()
            && meta.uid() == 0
            && (probe == Path::new("/home")
                || probe == Path::new("/var")
                || probe == Path::new("/tmp"))
        {
            return true;
        }
    }
    let _ = (probe, meta);
    false
}

/// Returns true if `path` is a symlink or unsafe NTFS reparse point (junction/symlink/unknown),
/// while permitting Windows Cloud Files (OneDrive Known Folder Move) placeholder directories.
pub fn is_unsafe_reparse_or_symlink(path: &Path, meta: &fs::Metadata) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0000_0400;
        if (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0 {
            if let Some(tag) = windows_reparse_tag(path) {
                if is_windows_cloud_files_tag(tag) {
                    return false;
                }
            }
            return true;
        }
    }
    let _ = path;
    meta.file_type().is_symlink()
}

pub fn ensure_share_dir(dir: &Path, is_custom: bool) -> Result<(), (u8, String)> {
    // Reject symlinks and Windows NTFS junctions on any existing ancestor component so a local
    // user cannot redirect Service writes through a junctioned parent folder.
    let mut probe = PathBuf::new();
    for comp in dir.components() {
        probe.push(comp);
        // Skip drive/root prefixes (e.g. `C:\`, `/`) where symlink_metadata may not apply cleanly
        if matches!(comp, std::path::Component::Prefix(_) | std::path::Component::RootDir) {
            continue;
        }
        if let Ok(meta) = fs::symlink_metadata(&probe) {
            if is_trusted_os_root_symlink(&probe, &meta) {
                continue;
            }
            if is_unsafe_reparse_or_symlink(&probe, &meta) {
                return Err((
                    SHARING_ERR_PERMISSION,
                    "Share folder path cannot traverse a symbolic link or NTFS junction".to_string(),
                ));
            }
        }
    }
    if !dir.exists() {
        if is_custom {
            let parent_ok = dir.parent().map(|p| p.exists() && p.is_dir()).unwrap_or(false);
            if !parent_ok {
                return Err((
                    SHARING_ERR_DIR_UNAVAILABLE,
                    format!("Share folder drive or parent is unavailable: {}", dir.display()),
                ));
            }
        }
        fs::create_dir_all(dir).map_err(map_dir_io_error)?;
    }
    // Re-check final leaf folder against symlink / NTFS junction
    let sym_meta = fs::symlink_metadata(dir).map_err(map_dir_io_error)?;
    if is_unsafe_reparse_or_symlink(dir, &sym_meta) {
        return Err((
            SHARING_ERR_PERMISSION,
            "Share folder cannot be a symbolic link or NTFS junction".to_string(),
        ));
    }
    if !sym_meta.is_dir() {
        return Err((
            SHARING_ERR_DIR_UNAVAILABLE,
            format!("Share path is not a folder: {}", dir.display()),
        ));
    }
    Ok(())
}

fn map_dir_io_error(err: io::Error) -> (u8, String) {
    if err.kind() == io::ErrorKind::PermissionDenied {
        #[cfg(target_os = "macos")]
        {
            return (
                SHARING_ERR_PERMISSION,
                "macOS blocked access to the share folder. Allow access in System Settings > Privacy & Security > Files and Folders, or choose another Share Folder.".to_string(),
            );
        }
        #[cfg(not(target_os = "macos"))]
        {
            return (
                SHARING_ERR_PERMISSION,
                format!("Permission denied accessing share folder ({})", err),
            );
        }
    }
    (
        SHARING_ERR_DIR_UNAVAILABLE,
        format!("Share folder unavailable ({})", err),
    )
}

pub fn map_file_io_error(err: &io::Error) -> (u8, String) {
    if err.kind() == io::ErrorKind::PermissionDenied {
        #[cfg(target_os = "macos")]
        {
            return (
                SHARING_ERR_PERMISSION,
                "macOS blocked writing to the share folder. Allow access in System Settings > Privacy & Security > Files and Folders, or choose another Share Folder.".to_string(),
            );
        }
        #[cfg(not(target_os = "macos"))]
        {
            return (
                SHARING_ERR_PERMISSION,
                format!("Permission denied writing file ({})", err),
            );
        }
    }
    if is_disk_full_error(err) {
        return (
            SHARING_ERR_NO_SPACE,
            "Not enough free disk space on this PC".to_string(),
        );
    }
    (SHARING_ERR_IO, format!("Disk write error ({})", err))
}

fn is_disk_full_error(err: &io::Error) -> bool {
    #[cfg(windows)]
    {
        if matches!(err.raw_os_error(), Some(112) | Some(39)) {
            return true;
        }
    }
    #[cfg(unix)]
    {
        if matches!(err.raw_os_error(), Some(28) | Some(122) | Some(69)) {
            return true;
        }
    }
    false
}

pub fn check_disk_space(
    free_bytes: Option<u64>,
    needed_bytes: u64,
    headroom_bytes: u64,
) -> Result<(), (u8, String)> {
    let Some(free) = free_bytes else {
        return Ok(());
    };
    let required = needed_bytes.saturating_add(headroom_bytes);
    if free < required {
        return Err((
            SHARING_ERR_NO_SPACE,
            format!(
                "Not enough space on PC (need {}, {} available)",
                format_bytes_human(needed_bytes),
                format_bytes_human(free)
            ),
        ));
    }
    Ok(())
}

pub fn free_disk_space_bytes(dir: &Path) -> Option<u64> {
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        extern "system" {
            fn GetDiskFreeSpaceExW(
                lp_directory_name: *const u16,
                lp_free_bytes_available_to_caller: *mut u64,
                lp_total_number_of_bytes: *mut u64,
                lp_total_number_of_free_bytes: *mut u64,
            ) -> i32;
        }
        let mut wide: Vec<u16> = dir.as_os_str().encode_wide().collect();
        wide.push(0);
        let mut avail: u64 = 0;
        let mut total: u64 = 0;
        let mut free: u64 = 0;
        let ok = unsafe { GetDiskFreeSpaceExW(wide.as_ptr(), &mut avail, &mut total, &mut free) };
        if ok != 0 { Some(avail) } else { None }
    }
    #[cfg(unix)]
    {
        let mut cmd = std::process::Command::new("df");
        cmd.arg("-Pk").arg("--").arg(dir);
        let (ok, data, _) = run_command_bounded_stdout(cmd, 8192, Duration::from_secs(2)).ok()?;
        if !ok {
            return None;
        }
        let text = String::from_utf8_lossy(&data);
        parse_df_available_bytes(&text)
    }
    #[cfg(not(any(windows, unix)))]
    {
        let _ = dir;
        None
    }
}

#[allow(dead_code)]
pub fn parse_df_available_bytes(stdout: &str) -> Option<u64> {
    let data_line = stdout.lines().rev().find(|l| !l.trim().is_empty())?;
    let tokens: Vec<&str> = data_line.split_whitespace().collect();
    let pct_idx = tokens.iter().position(|tok| {
        tok.ends_with('%') && tok.len() >= 2 && tok[..tok.len() - 1].chars().all(|c| c.is_ascii_digit())
    })?;
    if pct_idx == 0 {
        return None;
    }
    let avail_kb: u64 = tokens[pct_idx - 1].parse().ok()?;
    Some(avail_kb.saturating_mul(1024))
}

pub fn cleanup_orphan_part_files(dir: &Path) -> usize {
    if !dir.exists() {
        return 0;
    }
    let Ok(sym) = fs::symlink_metadata(dir) else {
        return 0;
    };
    if is_unsafe_reparse_or_symlink(dir, &sym) || !sym.is_dir() {
        return 0;
    }
    let Ok(entries) = fs::read_dir(dir) else {
        return 0;
    };
    let mut removed = 0;
    for entry in entries.flatten() {
        let name = entry.file_name();
        let s = name.to_string_lossy();
        if s.starts_with(PART_PREFIX)
            && s.ends_with(PART_SUFFIX)
            && fs::remove_file(entry.path()).is_ok()
        {
            removed += 1;
        }
    }
    removed
}

// ── Atomic Temp `.part` File Writer with RAII Cleanup ───────────────────────

pub struct TempPartFile {
    dir: PathBuf,
    part_path: PathBuf,
    writer: Option<BufWriter<File>>,
    committed: bool,
}

impl TempPartFile {
    pub fn create(dir: &Path) -> Result<Self, (u8, String)> {
        let nonce = generate_nonce16();
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let mut hex = String::with_capacity(16);
        for b in &nonce[..8] {
            hex.push(HEX[(b >> 4) as usize] as char);
            hex.push(HEX[(b & 0x0F) as usize] as char);
        }
        let part_path = dir.join(format!("{}{}{}", PART_PREFIX, hex, PART_SUFFIX));
        let file = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&part_path)
            .map_err(|e| map_file_io_error(&e))?;
        Ok(Self {
            dir: dir.to_path_buf(),
            part_path,
            writer: Some(BufWriter::with_capacity(256 * 1024, file)),
            committed: false,
        })
    }

    pub fn write_all(&mut self, data: &[u8]) -> Result<(), (u8, String)> {
        let w = self
            .writer
            .as_mut()
            .ok_or_else(|| (SHARING_ERR_IO, "File handle closed".to_string()))?;
        w.write_all(data).map_err(|e| map_file_io_error(&e))
    }

    pub fn commit(mut self, sanitized_name: &str) -> Result<String, (u8, String)> {
        if let Some(mut w) = self.writer.take() {
            w.flush().map_err(|e| map_file_io_error(&e))?;
            let f = w
                .into_inner()
                .map_err(|e| map_file_io_error(&e.into_error()))?;
            f.sync_data().map_err(|e| map_file_io_error(&e))?;
            drop(f);
        }

        // Clamp filename further on Windows if parent folder path is very deep (MAX_PATH safety)
        let effective_name = {
            #[cfg(windows)]
            {
                let dir_len = self.dir.to_string_lossy().len();
                let budget = 240usize.saturating_sub(dir_len).clamp(24, MAX_FILENAME_BYTES);
                clamp_filename_utf8(sanitized_name, budget)
            }
            #[cfg(not(windows))]
            {
                sanitized_name.to_string()
            }
        };

        let (stem, ext) = split_stem_ext(&effective_name);
        for attempt in 0u32..=9999 {
            let candidate_name = if attempt == 0 {
                effective_name.clone()
            } else {
                format!("{} ({}){}", stem, attempt, ext)
            };
            let dest = self.dir.join(&candidate_name);
            match atomic_move_no_overwrite(&self.part_path, &dest) {
                Ok(()) => {
                    self.committed = true;
                    return Ok(candidate_name);
                }
                Err(MoveError::AlreadyExists) => continue,
                Err(MoveError::Io(e)) => return Err(map_file_io_error(&e)),
            }
        }

        let ts = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let fallback_name = format!("{}_{}{}", stem, ts, ext);
        let dest = self.dir.join(&fallback_name);
        match atomic_move_no_overwrite(&self.part_path, &dest) {
            Ok(()) => {
                self.committed = true;
                Ok(fallback_name)
            }
            Err(MoveError::AlreadyExists) => Err((
                SHARING_ERR_IO,
                "Could not pick a unique filename".to_string(),
            )),
            Err(MoveError::Io(e)) => Err(map_file_io_error(&e)),
        }
    }

    /// Closes the file handle and disables RAII `fs::remove_file` deletion.
    /// Used when Session-0 Service Mode cannot impersonate the desktop user so cleanup never
    /// deletes files as `LocalSystem` (orphan sweep removes stale `.part` files under user context).
    pub fn disarm_cleanup(&mut self) {
        self.writer.take();
        self.committed = true;
    }
}

impl Drop for TempPartFile {
    fn drop(&mut self) {
        self.writer.take();
        if !self.committed {
            let _ = fs::remove_file(&self.part_path);
        }
    }
}

fn split_stem_ext(name: &str) -> (&str, &str) {
    match name.rfind('.') {
        Some(dot) if dot > 0 && name.len() - dot <= 24 => (&name[..dot], &name[dot..]),
        _ => (name, ""),
    }
}

enum MoveError {
    AlreadyExists,
    Io(io::Error),
}

fn atomic_move_no_overwrite(src: &Path, dest: &Path) -> Result<(), MoveError> {
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        extern "system" {
            fn MoveFileW(lp_existing_file_name: *const u16, lp_new_file_name: *const u16) -> i32;
        }
        let mut src_w: Vec<u16> = src.as_os_str().encode_wide().collect();
        src_w.push(0);
        let mut dest_w: Vec<u16> = dest.as_os_str().encode_wide().collect();
        dest_w.push(0);
        for retry in 0..5 {
            let ok = unsafe { MoveFileW(src_w.as_ptr(), dest_w.as_ptr()) };
            if ok != 0 {
                return Ok(());
            }
            let err = io::Error::last_os_error();
            match err.raw_os_error() {
                Some(183) | Some(80) => return Err(MoveError::AlreadyExists),
                Some(32) | Some(5) if retry < 4 => {
                    thread::sleep(Duration::from_millis(100));
                    continue;
                }
                _ => return Err(MoveError::Io(err)),
            }
        }
        Err(MoveError::Io(io::Error::last_os_error()))
    }
    #[cfg(unix)]
    {
        match fs::hard_link(src, dest) {
            Ok(()) => {
                let _ = fs::remove_file(src);
                Ok(())
            }
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => Err(MoveError::AlreadyExists),
            Err(e) => {
                // Only fall back on filesystems that don't support hard links (FAT32/exFAT:
                // EOPNOTSUPP=95 Linux / ENOTSUP=45 macOS / EPERM=1 / EXDEV=18), and use
                // symlink_metadata so dangling symlinks are never clobbered.
                let link_unsupported = matches!(e.raw_os_error(), Some(95) | Some(45) | Some(1) | Some(18));
                if !link_unsupported {
                    return Err(MoveError::Io(e));
                }
                if fs::symlink_metadata(dest).is_ok() {
                    return Err(MoveError::AlreadyExists);
                }
                fs::rename(src, dest).map_err(MoveError::Io)
            }
        }
    }
    #[cfg(not(any(windows, unix)))]
    {
        if fs::symlink_metadata(dest).is_ok() {
            return Err(MoveError::AlreadyExists);
        }
        fs::rename(src, dest).map_err(MoveError::Io)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_test_dir(tag: &str) -> PathBuf {
        let nonce = generate_nonce16();
        let dir = std::env::temp_dir().join(format!(
            "tvp_share_test_{}_{:02x}{:02x}{:02x}{:02x}",
            tag, nonce[0], nonce[1], nonce[2], nonce[3]
        ));
        let _ = fs::create_dir_all(&dir);
        dir
    }

    #[test]
    fn sanitize_filename_blocks_traversal_reserved_bidi_and_long_names() {
        assert_eq!(sanitize_filename("../../etc/passwd"), "passwd");
        assert_eq!(sanitize_filename("C:\\Users\\Bob\\photo.jpg"), "photo.jpg");
        assert_eq!(sanitize_filename("CON"), "_CON");
        assert_eq!(sanitize_filename("nul.txt"), "_nul.txt");
        assert_eq!(sanitize_filename("COM1.log"), "_COM1.log");
        assert_eq!(sanitize_filename("bad:name*?<>|.png"), "bad_name_____.png");
        assert_eq!(sanitize_filename("...hidden..."), "hidden");
        assert_eq!(sanitize_filename("   "), "received_file");
        assert_eq!(sanitize_filename("file\0name\n.txt"), "filename.txt");
        // BiDi Right-to-Left Override spoofing stripped
        assert_eq!(sanitize_filename("invoice\u{202E}gpj.exe"), "invoicegpj.exe");

        let long_name = format!("{}.mp4", "é".repeat(120));
        let clamped = sanitize_filename(&long_name);
        assert!(clamped.len() <= MAX_FILENAME_BYTES);
        assert!(clamped.ends_with(".mp4"));
    }

    #[test]
    fn validate_http_url_allows_web_and_rejects_dangerous_schemes_and_metachars() {
        assert_eq!(
            validate_http_url("https://example.com/watch?v=123").unwrap(),
            "https://example.com/watch?v=123"
        );
        assert_eq!(
            validate_http_url("  http://192.168.1.10:8080/test ").unwrap(),
            "http://192.168.1.10:8080/test"
        );
        assert!(validate_http_url("file:///etc/passwd").is_err());
        assert!(validate_http_url("javascript:alert(1)").is_err());
        assert!(validate_http_url("ms-msdt:/id").is_err());
        assert!(validate_http_url("cmd.exe /c calc").is_err());
        assert!(validate_http_url("https://example.com/\ncurl").is_err());
        assert!(validate_http_url("https://example.com/\"foo\"").is_err());
        assert!(validate_http_url("https://\\..\\windows\\calc.exe").is_err());
        assert!(validate_http_url("https://?query=only").is_err());
        assert!(validate_http_url("https://").is_err());
        assert!(validate_http_url(&format!("https://a.com/{}", "x".repeat(2100))).is_err());
    }

    #[test]
    fn validate_custom_share_dir_rejects_relative_unc_and_traversal() {
        assert!(validate_custom_share_dir(Path::new("relative/dir")).is_err());
        assert!(validate_custom_share_dir(Path::new(r"\\server\share")).is_err());
        assert!(validate_custom_share_dir(Path::new(r"\\?\C:\Windows")).is_err());
        #[cfg(windows)]
        {
            assert!(validate_custom_share_dir(Path::new(r"C:\Users\Bob\..\Admin")).is_err());
            assert!(validate_custom_share_dir(Path::new(r"C:\Users\Bob\Drop")).is_ok());
        }
        #[cfg(unix)]
        {
            assert!(validate_custom_share_dir(Path::new("/tmp/../etc")).is_err());
            assert!(validate_custom_share_dir(Path::new("/tmp/tvpower")).is_ok());
        }
    }

    #[test]
    fn progress_label_single_pass_does_not_corrupt_brace_placeholders_in_filenames() {
        let snap = TransferSnapshot {
            active: true,
            client_name: "Phone".into(),
            filename: "clip_{3}_{0}.mp4".into(),
            batch_index: 1,
            batch_total: 4,
            bytes_received: 50,
            total_bytes: 100,
        };
        let label = snap.progress_label();
        assert!(label.contains("clip_{3}_{0}.mp4"), "Unexpected label: {}", label);
        assert!(label.contains("50"), "Unexpected label: {}", label);
    }

    #[test]
    fn parse_df_handles_spaces_in_mountpoint() {
        let mac_df = "Filesystem 1024-blocks Used Available Capacity Mounted on\n\
                      /dev/disk3s1 482797652 10394028 312345678 4% /Volumes/My External Drive\n";
        assert_eq!(parse_df_available_bytes(mac_df), Some(312345678 * 1024));
    }

    #[test]
    fn check_disk_space_enforces_headroom() {
        assert!(check_disk_space(Some(200 * 1024 * 1024), 100 * 1024 * 1024, DISK_HEADROOM_BYTES).is_ok());
        let err = check_disk_space(Some(100 * 1024 * 1024), 80 * 1024 * 1024, DISK_HEADROOM_BYTES)
            .unwrap_err();
        assert_eq!(err.0, SHARING_ERR_NO_SPACE);
    }

    #[test]
    fn temp_part_file_cleans_up_on_drop_and_resolves_collisions_on_commit() {
        let dir = temp_test_dir("part");
        let orphan_path = {
            let mut p = TempPartFile::create(&dir).unwrap();
            p.write_all(b"partial data").unwrap();
            let path = p.part_path.clone();
            assert!(path.exists());
            path
        };
        assert!(!orphan_path.exists());

        let mut p1 = TempPartFile::create(&dir).unwrap();
        p1.write_all(b"first").unwrap();
        assert_eq!(p1.commit("note.txt").unwrap(), "note.txt");

        let mut p2 = TempPartFile::create(&dir).unwrap();
        p2.write_all(b"second").unwrap();
        assert_eq!(p2.commit("note.txt").unwrap(), "note (1).txt");

        let mut p3 = TempPartFile::create(&dir).unwrap();
        p3.write_all(b"third").unwrap();
        assert_eq!(p3.commit("note.txt").unwrap(), "note (2).txt");

        assert_eq!(fs::read(dir.join("note.txt")).unwrap(), b"first");
        assert_eq!(fs::read(dir.join("note (1).txt")).unwrap(), b"second");
        assert_eq!(fs::read(dir.join("note (2).txt")).unwrap(), b"third");

        fs::write(dir.join(".tvpower-deadbeef.part"), b"stale").unwrap();
        assert_eq!(cleanup_orphan_part_files(&dir), 1);
        assert!(!dir.join(".tvpower-deadbeef.part").exists());
        assert!(dir.join("note.txt").exists());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn controller_persists_config_and_disabling_cancels_active_transfer() {
        let dir = temp_test_dir("ctrl");
        let conf = dir.join("sharing.conf");
        let custom = dir.join("MyDrop");

        let dir_for_ctrl = dir.clone();
        let ctrl = SharingController::new(conf.clone(), move || Some(dir_for_ctrl.join("TVPower")));
        assert!(ctrl.is_enabled());
        assert!(!ctrl.is_custom_dir());
        assert_eq!(ctrl.share_dir(), dir.join("TVPower"));

        ctrl.set_share_dir(Some(custom.clone())).unwrap();
        assert!(ctrl.is_custom_dir());
        assert_eq!(ctrl.share_dir(), custom);

        let _guard = ctrl.try_begin_transfer_session().unwrap();
        assert!(ctrl.try_begin_transfer_session().is_none());
        let gen_before = ctrl.config_gen();
        ctrl.set_enabled(false);
        assert!(!ctrl.is_enabled());
        assert!(ctrl.config_gen() > gen_before);
        assert_eq!(ctrl.check_abort_code(), Some(SHARING_ERR_DISABLED));
        assert!(ctrl.is_cancel_all_requested());

        let dir_for_reload = dir.clone();
        let reloaded = SharingController::new(conf, move || Some(dir_for_reload.join("TVPower")));
        assert!(!reloaded.is_enabled());
        assert_eq!(reloaded.share_dir(), custom);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn temp_part_file_disarm_cleanup_skips_delete_on_drop() {
        let dir = temp_test_dir("disarm");
        let kept_path = {
            let mut p = TempPartFile::create(&dir).unwrap();
            p.write_all(b"partial").unwrap();
            let path = p.part_path.clone();
            p.disarm_cleanup();
            path
        };
        assert!(kept_path.exists());
        assert_eq!(cleanup_orphan_part_files(&dir), 1);
        assert!(!kept_path.exists());
        let _ = fs::remove_dir_all(&dir);
    }

    #[cfg(windows)]
    #[test]
    fn windows_cloud_files_reparse_tags_allowed_while_junctions_and_symlinks_rejected() {
        assert!(is_windows_cloud_files_tag(0x9000_001A)); // IO_REPARSE_TAG_CLOUD
        assert!(is_windows_cloud_files_tag(0x9000_101A)); // IO_REPARSE_TAG_CLOUD_1
        assert!(is_windows_cloud_files_tag(0x9000_F01A)); // IO_REPARSE_TAG_CLOUD_F
        assert!(!is_windows_cloud_files_tag(0xA000_0003)); // IO_REPARSE_TAG_MOUNT_POINT (junction)
        assert!(!is_windows_cloud_files_tag(0xA000_000C)); // IO_REPARSE_TAG_SYMLINK
        assert!(!is_windows_cloud_files_tag(0));
    }
}
