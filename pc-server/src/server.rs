//! Core multi-threaded LAN server:
//! - UDP 47890: LAN auto-discovery responder
//! - TCP 47891: PIN pairing, token auth, and reliable click/key/shortcut/text frames (TCP_NODELAY)
//! - UDP 47892: Sub-millisecond authenticated mouse motion & scroll datagrams

use crate::apps::{encode_apps_json, AppCatalog};
use crate::auth::{constant_time_eq, generate_nonce16, generate_udp_key, AuthStore, PairDenied};
use crate::crypto::{compute_udp_tag, zeroize_bytes, SessionCipher, Sha256};
use crate::protocol::{
    decode_gamepad_report, decode_input_event, format_discovery_reply, parse_udp_gamepad,
    parse_udp_motion, write_frame, FrameReader, GamepadReport, InputEvent, AUTH_MODE_TRANSFER,
    CAP_APP_LAUNCHER, CAP_ENCRYPTED, CAP_KEY_HOLD, CAP_KEY_REPEAT, CAP_SHARING,
    CLIPBOARD_FLAG_PASTE_NOW, CLIPBOARD_STATUS_DISABLED, CLIPBOARD_STATUS_EMPTY,
    CLIPBOARD_STATUS_ERROR, CLIPBOARD_STATUS_OK, CLIPBOARD_STATUS_TOO_LARGE, DISCOVERY_MAGIC,
    DISCOVERY_PORT, FILE_PROGRESS_ACK_INTERVAL, GAMEPAD_STATUS_DRIVER_MISSING,
    GAMEPAD_STATUS_NATIVE_ACTIVE, MAX_AUTH_FRAME_LEN, MAX_CLIPBOARD_BYTES, OP_APP_ICON_CHUNK,
    OP_APP_LIST_CHUNK, OP_AUDIO_STATE, OP_AUTH, OP_AUTH_CHALLENGE, OP_AUTH_ERR, OP_AUTH_INIT,
    OP_AUTH_OK, OP_AUTH_PROOF, OP_CLIPBOARD_STATE, OP_ENC_FRAME, OP_FILE_ACK, OP_FILE_BEGIN,
    OP_FILE_CANCEL, OP_FILE_CHUNK, OP_FILE_FINISH, OP_GAMEPAD_ENABLE, OP_GAMEPAD_STATE,
    OP_GAMEPAD_STATUS, OP_GET_APP_ICON, OP_GET_AUDIO, OP_GET_CLIPBOARD, OP_GET_NOW_PLAYING,
    OP_LAUNCH_APP, OP_LAUNCH_RESULT, OP_LED_STATE, OP_LIST_APPS, OP_NOW_PLAYING_STATE,
    OP_OPEN_URL, OP_PAIR_CHALLENGE, OP_PAIR_OK, OP_PAIR_REQ, OP_PAIR_VERIFY, OP_PING, OP_PONG,
    OP_SET_AUDIO_DEVICE, OP_SET_AUDIO_VOLUME, OP_SET_CLIPBOARD, OP_SHARING_RESULT,
    OP_SHARING_STATE, SHARING_ERR_BUSY, SHARING_ERR_CANCELLED_ALL_BY_PC,
    SHARING_ERR_CANCELLED_BY_PC, SHARING_ERR_DISABLED, SHARING_ERR_INTEGRITY, SHARING_ERR_INVALID,
    SHARING_ERR_IO, SHARING_OK, TCP_PORT, UDP_AUTH_GAMEPAD_PACKET_LEN, UDP_AUTH_PACKET_LEN,
    UDP_GAMEPAD_PACKET_LEN, UDP_PACKET_LEN, UDP_PORT,
};
use crate::i18n::{fmt1, fmt2, fmt3, fmt4, t, Str};
use crate::sharing::{
    check_disk_space, cleanup_orphan_part_files, ensure_share_dir, fallback_default_share_dir,
    format_bytes_human, free_disk_space_bytes, sanitize_filename, validate_http_url,
    SharingCliOverrides, SharingController, TempPartFile, DISK_HEADROOM_BYTES,
    MAX_FILES_PER_TRANSFER_SESSION, PERIODIC_DISK_CHECK_BYTES,
};
use std::collections::{HashMap, VecDeque};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const MAX_CONCURRENT_TCP_CLIENTS: usize = 8;
const UNAUTH_IDLE_TIMEOUT: Duration = Duration::from_secs(20);
const PAIRING_IDLE_TIMEOUT: Duration = Duration::from_secs(130);
const AUTH_IDLE_TIMEOUT: Duration = Duration::from_secs(35);
const TRANSFER_STALL_TIMEOUT: Duration = Duration::from_secs(10);
const TRANSFER_PROBE_INTERVAL: Duration = Duration::from_secs(3);
const FAILED_AUTH_DELAY: Duration = Duration::from_millis(500);
const MAX_TEXT_CHARS_PER_FRAME: usize = 512;

pub trait InputBackend: Send + Sync + 'static {
    fn inject(&self, ev: &InputEvent);
    /// Returns live host keyboard LED bitmask (0x01 NumLock, 0x02 CapsLock, 0x04 ScrollLock).
    fn lock_led_mask(&self) -> Option<u8> {
        None
    }
    /// Optional platform capabilities (e.g. CAP_AUDIO_CONTROL | CAP_NOW_PLAYING | CAP_GAMEPAD_XINPUT).
    fn capabilities(&self) -> u8 {
        0
    }
    /// Queries master volume, mute state, and active/available audio outputs as compact JSON.
    fn query_audio_state_json(&self) -> Option<String> {
        None
    }
    /// Switches the default system audio playback output by platform device ID.
    fn set_audio_device(&self, _device_id: &str) -> bool {
        false
    }
    /// Sets master audio volume (0..=100, or 255 to keep current) and mute mode (0=keep,1=mute,2=unmute,3=toggle).
    fn set_audio_volume(&self, _volume_pct: u8, _mute_mode: u8) -> bool {
        false
    }
    /// Queries current OS Now Playing media metadata as compact JSON.
    fn query_now_playing_json(&self) -> Option<String> {
        None
    }
    /// Hints that a media transport key was just triggered so Session-1 helpers refresh immediately.
    fn notify_media_changed(&self) {}
    /// Lazily plugs in or unplugs the native virtual Xbox 360 gamepad.
    /// Returns `GAMEPAD_STATUS_*`.
    fn set_gamepad_enabled(&self, _enabled: bool) -> u8 {
        GAMEPAD_STATUS_DRIVER_MISSING
    }
    /// Submits a 12-byte Xbox 360 controller state report.
    fn submit_gamepad_report(&self, _report: &GamepadReport) {}
    /// Returns the OS-native default destination directory for received files (`<Downloads>/TVPower`),
    /// or `None` when no desktop user profile is currently available (e.g. Session-0 Service at login screen).
    fn default_share_dir(&self) -> Option<PathBuf> {
        Some(fallback_default_share_dir())
    }
    /// Optional RAII filesystem security context guard (e.g. Windows Service impersonating the active
    /// desktop user so received files inherit the desktop user's ACLs and respect user permissions).
    /// Returns `Err` (fail-closed) if Service Mode cannot impersonate a logged-in desktop user.
    fn enter_share_fs_context(&self) -> Result<Option<Box<dyn std::any::Any>>, (u8, String)> {
        Ok(None)
    }
    /// Reads plain UTF-8 text from the desktop user's clipboard (`Ok(None)` if empty/non-text).
    fn read_clipboard(&self) -> Result<Option<String>, (u8, String)> {
        Err((SHARING_ERR_IO, "Clipboard unavailable on this host".to_string()))
    }
    /// Writes plain UTF-8 text to the desktop user's clipboard.
    fn write_clipboard(&self, _text: &str) -> Result<(), (u8, String)> {
        Err((SHARING_ERR_IO, "Clipboard unavailable on this host".to_string()))
    }
    /// Opens a validated `http://` or `https://` URL in the desktop user's default browser.
    fn open_url(&self, _url: &str) -> Result<(), (u8, String)> {
        Err((SHARING_ERR_IO, "Browser launch unavailable on this host".to_string()))
    }
    /// Shows an OS desktop notification for file transfer start/completion events.
    fn notify_transfer_event(&self, _title: &str, _body: &str) {}
}

#[derive(Debug, Clone)]
pub enum ServerNotice {
    PairingPin { pin: String, client_name: String },
    ClientConnected { client_name: String },
    ClientDisconnected,
    TransferStateChanged,
}

pub type NoticeCallback = Arc<dyn Fn(ServerNotice) + Send + Sync>;

/// Thread-safe bounded ring buffer of timestamped connection & lifecycle logs.
pub struct LogBuffer {
    entries: Mutex<VecDeque<String>>,
    max_entries: usize,
}

impl LogBuffer {
    pub fn new() -> Self {
        Self {
            entries: Mutex::new(VecDeque::with_capacity(32)),
            max_entries: 500,
        }
    }

    pub fn push(&self, msg: impl AsRef<str>) {
        let secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        // UTC HH:MM:SS (zero-dependency portable timestamp)
        let tod = secs % 86_400;
        let h = tod / 3600;
        let m = (tod % 3600) / 60;
        let s = tod % 60;
        let line = format!("[{:02}:{:02}:{:02} UTC] {}", h, m, s, msg.as_ref());
        let mut guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        if guard.len() >= self.max_entries {
            guard.pop_front();
        }
        guard.push_back(line);
    }

    #[allow(dead_code)]
    pub fn dump_crlf(&self) -> String {
        let guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        if guard.is_empty() {
            return "(No connection events logged yet)".to_string();
        }
        let mut out = String::with_capacity(guard.len() * 64);
        for (i, line) in guard.iter().enumerate() {
            if i > 0 {
                out.push_str("\r\n");
            }
            out.push_str(line);
        }
        out
    }

    #[allow(dead_code)]
    pub fn lines(&self) -> Vec<String> {
        self.entries
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .cloned()
            .collect()
    }

    #[allow(dead_code)]
    pub fn clear(&self) {
        self.entries
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
    }
}

struct UdpSession {
    peer_ip: IpAddr,
    last_seq: u32,
    last_gamepad_seq: u32,
    logged_first_packet: bool,
    udp_mac_key: Option<[u8; 32]>,
}

impl Drop for UdpSession {
    fn drop(&mut self) {
        if let Some(ref mut mk) = self.udp_mac_key {
            zeroize_bytes(mk);
        }
    }
}

/// Tracks all concurrently authenticated TCP clients so one client disconnecting never
/// prematurely fires `ReleaseAll` or clears the connected state while another client is active.
#[derive(Default)]
struct ConnectedClients {
    entries: Vec<(u64, String)>,
}

impl ConnectedClients {
    fn register(&mut self, id: u64, name: String) {
        self.entries.retain(|(existing_id, _)| *existing_id != id);
        self.entries.push((id, name));
    }

    /// Removes `id` and returns `(remaining_last_client_name, became_empty)`.
    fn unregister(&mut self, id: u64) -> (Option<String>, bool) {
        let before = self.entries.len();
        self.entries.retain(|(existing_id, _)| *existing_id != id);
        let remaining = self.entries.last().map(|(_, n)| n.clone());
        let became_empty = before > 0 && self.entries.is_empty();
        (remaining, became_empty)
    }

    fn current_name(&self) -> Option<String> {
        self.entries.last().map(|(_, n)| n.clone())
    }
}

struct ActiveClientGuard(Arc<AtomicUsize>);
impl Drop for ActiveClientGuard {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::Relaxed);
    }
}

pub struct ServerHandle {
    running: Arc<AtomicBool>,
    #[allow(dead_code)]
    pub auth: Arc<AuthStore>,
    #[allow(dead_code)]
    pub log: Arc<LogBuffer>,
    #[allow(dead_code)]
    pub sharing: Arc<SharingController>,
    #[allow(dead_code)]
    connected_clients: Arc<Mutex<ConnectedClients>>,
    threads: Mutex<Vec<JoinHandle<()>>>,
    client_threads: Arc<Mutex<Vec<JoinHandle<()>>>>,
}

impl ServerHandle {
    pub fn stop(&self) {
        if !self.running.swap(false, Ordering::SeqCst) {
            return;
        }
        self.log.push("Server stopping — releasing network ports...");
        let handles: Vec<JoinHandle<()>> = {
            let mut g = self.threads.lock().unwrap_or_else(|e| e.into_inner());
            std::mem::take(&mut *g)
        };
        for h in handles {
            let _ = h.join();
        }
        let client_handles: Vec<JoinHandle<()>> = {
            let mut g = self.client_threads.lock().unwrap_or_else(|e| e.into_inner());
            std::mem::take(&mut *g)
        };
        // Wait briefly for active client handlers to observe `running == false` and send
        // ReleaseAll, but never block shutdown indefinitely if a client thread is stuck inside
        // a slow OS/Shell call or socket timeout.
        let deadline = Instant::now() + Duration::from_millis(500);
        let mut pending = client_handles;
        while !pending.is_empty() && Instant::now() < deadline {
            let mut still_running = Vec::new();
            for h in pending {
                if h.is_finished() {
                    let _ = h.join();
                } else {
                    still_running.push(h);
                }
            }
            pending = still_running;
            if !pending.is_empty() {
                thread::sleep(Duration::from_millis(20));
            }
        }
        self.log.push("Server stopped.");
    }

    #[allow(dead_code)]
    pub fn connected_name(&self) -> Option<String> {
        self.connected_clients
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .current_name()
    }
}

#[allow(dead_code)]
pub fn start_server(
    auth: Arc<AuthStore>,
    backend: Arc<dyn InputBackend>,
    hostname: String,
    os_name: &'static str,
    log: Arc<LogBuffer>,
    on_notice: NoticeCallback,
) -> std::io::Result<ServerHandle> {
    start_server_with_sharing_overrides(
        auth,
        backend,
        hostname,
        os_name,
        log,
        on_notice,
        SharingCliOverrides::default(),
    )
}

pub fn start_server_with_sharing_overrides(
    auth: Arc<AuthStore>,
    backend: Arc<dyn InputBackend>,
    hostname: String,
    os_name: &'static str,
    log: Arc<LogBuffer>,
    on_notice: NoticeCallback,
    sharing_overrides: SharingCliOverrides,
) -> std::io::Result<ServerHandle> {
    let running = Arc::new(AtomicBool::new(true));
    let active_clients = Arc::new(AtomicUsize::new(0));
    let next_client_id = Arc::new(AtomicU64::new(1));
    let gamepad_refcount = Arc::new(Mutex::new(0usize));
    let sessions: Arc<Mutex<HashMap<[u8; 8], UdpSession>>> = Arc::new(Mutex::new(HashMap::new()));
    let connected_clients: Arc<Mutex<ConnectedClients>> =
        Arc::new(Mutex::new(ConnectedClients::default()));
    let client_threads: Arc<Mutex<Vec<JoinHandle<()>>>> = Arc::new(Mutex::new(Vec::new()));
    let backend_for_dir = backend.clone();
    let sharing = Arc::new(SharingController::new(
        auth.sibling_path("sharing.conf"),
        move || backend_for_dir.default_share_dir(),
    ));
    sharing.apply_cli_overrides(&sharing_overrides);
    if sharing.is_enabled() {
        if let Ok(_fs_guard) = backend.enter_share_fs_context() {
            if let Ok(dir) = sharing.resolve_share_dir() {
                if dir.exists() {
                    let swept = cleanup_orphan_part_files(&dir);
                    if swept > 0 {
                        log.push(format!("Cleaned up {} orphaned partial transfer file(s).", swept));
                    }
                }
            }
        }
    }
    let mut threads = Vec::new();

    // Bind TCP first so we fail fast if another instance (e.g. Windows Service) owns the port
    let tcp_listener = TcpListener::bind(("0.0.0.0", TCP_PORT))?;
    tcp_listener.set_nonblocking(true)?;

    // Bind UDP motion receiver
    let udp_motion = UdpSocket::bind(("0.0.0.0", UDP_PORT))?;
    udp_motion.set_read_timeout(Some(Duration::from_millis(1000)))?;

    // Bind UDP discovery responder (best-effort if another discovery responder holds port)
    let udp_disc = UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT)).ok();
    if let Some(ref s) = udp_disc {
        let _ = s.set_read_timeout(Some(Duration::from_millis(1000)));
        let _ = s.set_broadcast(true);
    }

    let lan_ip = local_lan_ip();
    let lan_mac = local_lan_mac(&lan_ip);
    log.push(format!(
        "Server started on {} (host='{}', MAC={}, TCP {}, UDP {}, Discovery UDP {})",
        lan_ip,
        hostname,
        lan_mac.as_deref().unwrap_or("unknown"),
        TCP_PORT,
        UDP_PORT,
        if udp_disc.is_some() { "47890" } else { "unavailable" }
    ));

    // 1. Discovery responder thread (periodically refreshes MAC if network adapter changes)
    if let Some(disc_sock) = udp_disc {
        let running_d = running.clone();
        let log_d = log.clone();
        let host_d = hostname.clone();
        let initial_ip = lan_ip.clone();
        let initial_reply = format_discovery_reply(&host_d, os_name, lan_mac.as_deref());
        let h = thread::Builder::new()
            .name("tvp-discover".into())
            .stack_size(128 * 1024)
            .spawn(move || {
                let mut buf = [0u8; 256];
                let mut cached_ip = initial_ip;
                let mut reply_str = initial_reply;
                let mut last_refresh = Instant::now();
                let mut mac_miss_retries: u8 = 0;
                let mut last_logged_by_ip: HashMap<IpAddr, Instant> = HashMap::new();
                while running_d.load(Ordering::Relaxed) {
                    if let Ok((n, src)) = disc_sock.recv_from(&mut buf) {
                        if let Ok(msg) = std::str::from_utf8(&buf[..n]) {
                            if msg.trim() == DISCOVERY_MAGIC {
                                if last_refresh.elapsed() >= Duration::from_secs(30) {
                                    last_refresh = Instant::now();
                                    let now_ip = local_lan_ip();
                                    let ip_changed = now_ip != cached_ip;
                                    let retry_missing_mac = !reply_str.contains(':') && mac_miss_retries < 3;
                                    if ip_changed || retry_missing_mac {
                                        if ip_changed {
                                            mac_miss_retries = 0;
                                        }
                                        cached_ip = now_ip;
                                        let now_mac = local_lan_mac(&cached_ip);
                                        if now_mac.is_none() {
                                            mac_miss_retries = mac_miss_retries.saturating_add(1);
                                        }
                                        reply_str = format_discovery_reply(
                                            &host_d,
                                            os_name,
                                            now_mac.as_deref(),
                                        );
                                    }
                                }
                                let _ = disc_sock.send_to(reply_str.as_bytes(), src);
                                // Suppress local/virtual-adapter self-echoes (e.g. local emulators)
                                // and rate-limit remote LAN discovery logs to once per 30 s per IP.
                                if !is_local_interface_ip(src.ip()) {
                                    let now = Instant::now();
                                    let should_log = last_logged_by_ip
                                        .get(&src.ip())
                                        .is_none_or(|t| now.duration_since(*t) >= Duration::from_secs(30));
                                    if should_log {
                                        if last_logged_by_ip.len() >= 64 {
                                            last_logged_by_ip.retain(|_, t| {
                                                now.duration_since(*t) < Duration::from_secs(30)
                                            });
                                        }
                                        last_logged_by_ip.insert(src.ip(), now);
                                        log_d.push(format!("Discovery probe from {} -> replied", src.ip()));
                                    }
                                }
                            }
                        }
                    }
                }
            })?;
        threads.push(h);
    }

    // 2. Ultra-low-latency UDP motion & scroll thread
    {
        let running_u = running.clone();
        let sessions_u = sessions.clone();
        let backend_u = backend.clone();
        let log_u = log.clone();
        let motion_stack = if cfg!(target_os = "macos") {
        512 * 1024
    } else {
        128 * 1024
    };
    let h = thread::Builder::new()
            .name("tvp-udp-motion".into())
            .stack_size(motion_stack)
            .spawn(move || {
                let mut buf = [0u8; 64];
                while running_u.load(Ordering::Relaxed) {
                    let (n, src) = match udp_motion.recv_from(&mut buf) {
                        Ok(r) => r,
                        Err(_) => continue,
                    };
                    if n == UDP_PACKET_LEN || n == UDP_AUTH_PACKET_LEN {
                        let Some(pkt) = parse_udp_motion(&buf[..UDP_PACKET_LEN]) else {
                            continue;
                        };
                        let has_tag = n == UDP_AUTH_PACKET_LEN;
                        let mut first_pkt = false;
                        let accept = {
                            let mut guard = sessions_u.lock().unwrap_or_else(|e| e.into_inner());
                            if let Some(sess) = guard.get_mut(&pkt.udp_key) {
                                let mac_ok = match sess.udp_mac_key {
                                    Some(ref mk) => {
                                        has_tag
                                            && constant_time_eq(
                                                &compute_udp_tag(mk, &buf[..UDP_PACKET_LEN]),
                                                &buf[UDP_PACKET_LEN..UDP_AUTH_PACKET_LEN],
                                            )
                                    }
                                    None => !has_tag,
                                };
                                let diff = pkt.seq.wrapping_sub(sess.last_seq);
                                if mac_ok && sess.peer_ip == src.ip() && diff > 0 && diff < 0x8000_0000 {
                                    sess.last_seq = pkt.seq;
                                    if !sess.logged_first_packet {
                                        sess.logged_first_packet = true;
                                        first_pkt = true;
                                    }
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        };
                        if first_pkt {
                            log_u.push(format!("UDP low-latency motion active from {}", src.ip()));
                        }
                        if accept {
                            backend_u.inject(&InputEvent::MouseMove {
                                dx: pkt.dx,
                                dy: pkt.dy,
                                wheel: pkt.wheel,
                                pan: pkt.pan,
                            });
                        }
                    } else if n == UDP_GAMEPAD_PACKET_LEN || n == UDP_AUTH_GAMEPAD_PACKET_LEN {
                        let Some(pkt) = parse_udp_gamepad(&buf[..UDP_GAMEPAD_PACKET_LEN]) else {
                            continue;
                        };
                        let has_tag = n == UDP_AUTH_GAMEPAD_PACKET_LEN;
                        let accept = {
                            let mut guard = sessions_u.lock().unwrap_or_else(|e| e.into_inner());
                            if let Some(sess) = guard.get_mut(&pkt.udp_key) {
                                let mac_ok = match sess.udp_mac_key {
                                    Some(ref mk) => {
                                        has_tag
                                            && constant_time_eq(
                                                &compute_udp_tag(mk, &buf[..UDP_GAMEPAD_PACKET_LEN]),
                                                &buf[UDP_GAMEPAD_PACKET_LEN..UDP_AUTH_GAMEPAD_PACKET_LEN],
                                            )
                                    }
                                    None => !has_tag,
                                };
                                let diff = pkt.seq.wrapping_sub(sess.last_gamepad_seq);
                                if mac_ok && sess.peer_ip == src.ip() && diff > 0 && diff < 0x8000_0000 {
                                    sess.last_gamepad_seq = pkt.seq;
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        };
                        if accept {
                            backend_u.submit_gamepad_report(&pkt.report);
                        }
                    }
                }
            })?;
        threads.push(h);
    }

    // 3. TCP accept loop
    let app_catalog = Arc::new(AppCatalog::new());
    {
        let running_t = running.clone();
        let active_t = active_clients.clone();
        let next_id_t = next_client_id.clone();
        let auth_t = auth.clone();
        let backend_t = backend.clone();
        let sessions_t = sessions.clone();
        let connected_t = connected_clients.clone();
        let client_threads_t = client_threads.clone();
        let log_t = log.clone();
        let notice_t = on_notice.clone();
        let catalog_t = app_catalog.clone();
        let sharing_t = sharing.clone();
        let h = thread::Builder::new()
            .name("tvp-tcp-accept".into())
            .stack_size(128 * 1024)
            .spawn(move || {
                while running_t.load(Ordering::Relaxed) {
                    match tcp_listener.accept() {
                        Ok((stream, addr)) => {
                            let prev = active_t.fetch_add(1, Ordering::Relaxed);
                            if prev >= MAX_CONCURRENT_TCP_CLIENTS {
                                active_t.fetch_sub(1, Ordering::Relaxed);
                                log_t.push(format!(
                                    "Rejected TCP connection from {} (max {} concurrent clients)",
                                    addr, MAX_CONCURRENT_TCP_CLIENTS
                                ));
                                drop(stream);
                                continue;
                            }
                            let client_id = next_id_t.fetch_add(1, Ordering::Relaxed);
                            let guard = ActiveClientGuard(active_t.clone());
                            log_t.push(format!("TCP connection from {}", addr));
                            let r = running_t.clone();
                            let a = auth_t.clone();
                            let b = backend_t.clone();
                            let s = sessions_t.clone();
                            let c = connected_t.clone();
                            let l = log_t.clone();
                            let n = notice_t.clone();
                            let cat = catalog_t.clone();
                            let gp_rc = gamepad_refcount.clone();
                            let sh = sharing_t.clone();
                            let client_stack = if cfg!(target_os = "macos") {
                            512 * 1024
                        } else {
                            256 * 1024
                        };
                        let spawn_res = thread::Builder::new()
                                .name(format!("tvp-client-{}", addr.port()))
                                .stack_size(client_stack)
                                .spawn(move || {
                                    let _client_guard = guard;
                                    handle_tcp_client(
                                        client_id, stream, addr, r, a, b, s, c, l, n, cat, gp_rc, sh,
                                    );
                                });
                            if let Ok(handle) = spawn_res {
                                let mut g =
                                    client_threads_t.lock().unwrap_or_else(|e| e.into_inner());
                                g.retain(|h| !h.is_finished());
                                g.push(handle);
                            }
                        }
                        Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(100));
                        }
                        Err(_) => {
                            thread::sleep(Duration::from_millis(100));
                        }
                    }
                }
            })?;
        threads.push(h);
    }

    Ok(ServerHandle {
        running,
        auth,
        log,
        sharing,
        connected_clients,
        threads: Mutex::new(threads),
        client_threads,
    })
}

#[allow(clippy::too_many_arguments)]
fn handle_tcp_client(
    client_id: u64,
    mut stream: TcpStream,
    addr: SocketAddr,
    running: Arc<AtomicBool>,
    auth: Arc<AuthStore>,
    backend: Arc<dyn InputBackend>,
    sessions: Arc<Mutex<HashMap<[u8; 8], UdpSession>>>,
    connected_clients: Arc<Mutex<ConnectedClients>>,
    log: Arc<LogBuffer>,
    on_notice: NoticeCallback,
    app_catalog: Arc<AppCatalog>,
    gamepad_refcount: Arc<Mutex<usize>>,
    sharing: Arc<SharingController>,
) {
    // On Windows Winsock, accepted TcpStreams inherit non-blocking mode from a non-blocking
    // TcpListener, which makes SO_RCVTIMEO a no-op and causes WouldBlock busy-spinning at 100% CPU.
    let _ = stream.set_nonblocking(false);
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_millis(500)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));

    let mut frame_reader = FrameReader::new();
    let mut authenticated = false;
    let mut auth_gen: u64 = 0;
    let mut pairing_in_progress = false;
    let connected_at = Instant::now();
    let mut last_client_rx = Instant::now();
    let mut active_udp_key: Option<[u8; 8]> = None;
    let mut client_name = addr.ip().to_string();
    let mut last_led_mask: Option<u8> = None;
    let mut last_audio_json: Option<String> = None;
    let mut last_now_playing_json: Option<String> = None;
    let mut last_np_poll = Instant::now();
    let mut last_audio_poll = Instant::now();
    let mut fast_np_until: Option<Instant> = None;
    let mut fast_read_timeout = false;
    let mut client_gamepad_enabled = false;
    let mut pending_auth_nonces: Option<([u8; 16], [u8; 16])> = None;
    let mut auth_init_seen = false;
    let mut transfer_mode = false;
    let mut last_sharing_gen: u64 = 0;
    let mut auth_failures: u8 = 0;
    let mut session_cipher: Option<SessionCipher> = None;

    let write_session_frame = |stream: &mut TcpStream,
                               cipher: &mut Option<SessionCipher>,
                               op: u8,
                               payload: &[u8]|
     -> std::io::Result<()> {
        if let Some(c) = cipher.as_mut() {
            let sealed = c.encrypt_frame(op, payload).ok_or_else(|| {
                std::io::Error::new(std::io::ErrorKind::InvalidData, "nonce overflow")
            })?;
            write_frame(stream, OP_ENC_FRAME, &sealed)
        } else {
            write_frame(stream, op, payload)
        }
    };

    let push_leds_if_changed = |stream: &mut TcpStream,
                                cipher: &mut Option<SessionCipher>,
                                backend: &Arc<dyn InputBackend>,
                                last: &mut Option<u8>|
     -> bool {
        if let Some(mask) = backend.lock_led_mask() {
            if *last != Some(mask) {
                *last = Some(mask);
                if write_session_frame(stream, cipher, OP_LED_STATE, &[mask]).is_err() {
                    return false;
                }
            }
        }
        true
    };

    let push_audio_state = |stream: &mut TcpStream,
                            cipher: &mut Option<SessionCipher>,
                            backend: &Arc<dyn InputBackend>,
                            last: &mut Option<String>,
                            force: bool|
     -> bool {
        if let Some(json) = backend.query_audio_state_json() {
            if force || last.as_deref() != Some(json.as_str()) {
                let slice = truncate_utf8_bytes(&json, crate::protocol::MAX_FRAME_LEN - 32);
                if write_session_frame(stream, cipher, OP_AUDIO_STATE, slice.as_bytes()).is_err() {
                    return false;
                }
                *last = Some(json);
            }
        }
        true
    };

    let push_now_playing = |stream: &mut TcpStream,
                            cipher: &mut Option<SessionCipher>,
                            backend: &Arc<dyn InputBackend>,
                            last: &mut Option<String>,
                            force: bool|
     -> bool {
        if let Some(json) = backend.query_now_playing_json() {
            if force || last.as_deref() != Some(json.as_str()) {
                let slice = truncate_utf8_bytes(&json, crate::protocol::MAX_FRAME_LEN - 32);
                if write_session_frame(stream, cipher, OP_NOW_PLAYING_STATE, slice.as_bytes())
                    .is_err()
                {
                    return false;
                }
                *last = Some(json);
            }
        }
        true
    };

    let is_same_host = is_local_interface_ip(addr.ip())
        || stream.local_addr().map(|la| la.ip() == addr.ip()).unwrap_or(false);

    while running.load(Ordering::Relaxed) {
        if authenticated && auth.revocation_gen() != auth_gen {
            log.push(format!("Revoking active session '{}' after pairings were cleared", client_name));
            let _ = write_session_frame(&mut stream, &mut session_cipher, OP_AUTH_ERR, b"Pairing cleared");
            break;
        }
        if !authenticated {
            let limit = if pairing_in_progress {
                PAIRING_IDLE_TIMEOUT
            } else {
                UNAUTH_IDLE_TIMEOUT
            };
            if connected_at.elapsed() > limit {
                break;
            }
        }
        let want_fast_timeout = fast_np_until.is_some_and(|until| Instant::now() < until);
        if want_fast_timeout != fast_read_timeout {
            fast_read_timeout = want_fast_timeout;
            let _ = stream.set_read_timeout(Some(Duration::from_millis(if fast_read_timeout {
                150
            } else {
                500
            })));
        }
        let (raw_op, raw_payload) = match frame_reader.next_frame(&mut stream) {
            Ok(Some(f)) => {
                last_client_rx = Instant::now();
                f
            }
            Ok(None) => {
                if authenticated {
                    if last_client_rx.elapsed() >= AUTH_IDLE_TIMEOUT {
                        log.push(format!(
                            "Client '{}' ({}) timed out (no keepalive) — disconnecting",
                            client_name, addr.ip()
                        ));
                        break;
                    }
                    let cur_sharing_gen = sharing.config_gen();
                    if cur_sharing_gen != last_sharing_gen {
                        last_sharing_gen = cur_sharing_gen;
                        let en = if sharing.is_enabled() { 1u8 } else { 0u8 };
                        if write_session_frame(&mut stream, &mut session_cipher, OP_SHARING_STATE, &[en]).is_err() {
                            break;
                        }
                    }
                    if !push_leds_if_changed(&mut stream, &mut session_cipher, &backend, &mut last_led_mask) {
                        break;
                    }
                    let np_interval = if fast_np_until.is_some_and(|until| Instant::now() < until) {
                        Duration::from_millis(150)
                    } else {
                        fast_np_until = None;
                        Duration::from_secs(4)
                    };
                    if last_np_poll.elapsed() >= np_interval {
                        last_np_poll = Instant::now();
                        if !push_now_playing(
                            &mut stream,
                            &mut session_cipher,
                            &backend,
                            &mut last_now_playing_json,
                            false,
                        ) {
                            break;
                        }
                    }
                    if last_audio_poll.elapsed() >= Duration::from_secs(8) {
                        last_audio_poll = Instant::now();
                        if !push_audio_state(
                            &mut stream,
                            &mut session_cipher,
                            &backend,
                            &mut last_audio_json,
                            false,
                        ) {
                            break;
                        }
                    }
                }
                continue;
            }
            Err(_) => break,
        };

        let (op, payload) = if let Some(ref mut cipher) = session_cipher {
            if raw_op != OP_ENC_FRAME {
                log.push(format!(
                    "Rejected unencrypted frame 0x{:02X} on encrypted session from {}",
                    raw_op,
                    addr.ip()
                ));
                break;
            }
            match cipher.decrypt_frame(&raw_payload) {
                Some(decrypted) => decrypted,
                None => {
                    log.push(format!("AEAD authentication failed on frame from {}", addr.ip()));
                    break;
                }
            }
        } else {
            (raw_op, raw_payload)
        };

        if !authenticated {
            match op {
                OP_PAIR_REQ => {
                    // Reject same-host pairing (loopback OR local LAN interface) so unprivileged
                    // local processes cannot self-pair with an elevated TVPowerPcService instance.
                    if is_same_host {
                        log.push("Rejected pairing request from local machine");
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Local pairing not permitted");
                        break;
                    }
                    if let Some(name) = parse_client_name(&payload) {
                        client_name = name;
                    }
                    match auth.try_issue_pin_for_ip(addr.ip()) {
                        Ok((pin, is_new)) => {
                            pairing_in_progress = true;
                            if is_new {
                                log.push(format!(
                                    "Pairing requested by '{}' ({}) — 6-digit PIN shown on screen",
                                    client_name,
                                    addr.ip(),
                                ));
                                on_notice(ServerNotice::PairingPin {
                                    pin,
                                    client_name: client_name.clone(),
                                });
                            }
                            if write_frame(&mut stream, OP_PAIR_CHALLENGE, &[]).is_err() {
                                break;
                            }
                        }
                        Err(PairDenied::Locked) => {
                            log.push(format!(
                                "Pairing locked — ignored request from '{}' ({})",
                                client_name,
                                addr.ip()
                            ));
                            let _ = write_frame(
                                &mut stream,
                                OP_AUTH_ERR,
                                b"Pairing is locked on this PC (unlock in PC tray menu)",
                            );
                            thread::sleep(FAILED_AUTH_DELAY);
                        }
                        Err(PairDenied::Blocked(wait)) => {
                            let mins = wait.as_secs().div_ceil(60).max(1);
                            log.push(format!(
                                "Blocked pairing request from {} ({}m remaining)",
                                addr.ip(),
                                mins
                            ));
                            let msg = format!("Pairing declined on PC — try again in {}m", mins);
                            let _ = write_frame(&mut stream, OP_AUTH_ERR, msg.as_bytes());
                            thread::sleep(FAILED_AUTH_DELAY);
                        }
                        Err(PairDenied::Cooldown(wait)) => {
                            let secs = wait.as_secs().max(1);
                            log.push(format!(
                                "Pairing cooldown ({}s remaining) — request from {} rejected",
                                secs,
                                addr.ip()
                            ));
                            let msg = format!("Pairing busy or rate-limited — wait {}s", secs);
                            let _ = write_frame(&mut stream, OP_AUTH_ERR, msg.as_bytes());
                            thread::sleep(FAILED_AUTH_DELAY);
                        }
                    }
                }
                OP_PAIR_VERIFY => {
                    if is_same_host {
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Local pairing not permitted");
                        break;
                    }
                    if payload.len() < 6 {
                        log.push(format!("Pairing rejected from {}: short PIN", addr.ip()));
                        thread::sleep(FAILED_AUTH_DELAY);
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Invalid PIN format");
                        continue;
                    }
                    let pin_str = std::str::from_utf8(&payload[..6]).unwrap_or("");
                    if payload.len() > 6 {
                        if let Some(name) = parse_client_name(&payload[6..]) {
                            client_name = name;
                        }
                    }
                    let pre_auth_gen = auth.revocation_gen();
                    if let Some(token) = auth.verify_pin_and_issue_token_for_ip(addr.ip(), pin_str) {
                        let udp_key = generate_udp_key();
                        sessions.lock().unwrap_or_else(|e| e.into_inner()).insert(
                            udp_key,
                            UdpSession {
                                peer_ip: addr.ip(),
                                last_seq: 0,
                                last_gamepad_seq: 0,
                                logged_first_packet: false,
                                udp_mac_key: None,
                            },
                        );
                        active_udp_key = Some(udp_key);
                        authenticated = true;
                        auth_gen = pre_auth_gen;
                        connected_clients
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .register(client_id, client_name.clone());
                        log.push(format!("Paired & connected: '{}' ({})", client_name, addr.ip()));
                        on_notice(ServerNotice::ClientConnected {
                            client_name: client_name.clone(),
                        });
                        let mut resp = Vec::with_capacity(72);
                        resp.extend_from_slice(token.as_bytes());
                        resp.extend_from_slice(&udp_key);
                        if write_frame(&mut stream, OP_PAIR_OK, &resp).is_err() {
                            break;
                        }
                        if !push_leds_if_changed(&mut stream, &mut session_cipher, &backend, &mut last_led_mask) {
                            break;
                        }
                    } else {
                        log.push(format!("Pairing failed from {}: wrong or expired PIN", addr.ip()));
                        thread::sleep(FAILED_AUTH_DELAY);
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Incorrect or expired PIN");
                    }
                }
                OP_AUTH_INIT => {
                    if auth_init_seen || (payload.len() != 16 && payload.len() != 17) {
                        thread::sleep(FAILED_AUTH_DELAY);
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Invalid auth challenge request");
                        break;
                    }
                    auth_init_seen = true;
                    transfer_mode = payload.len() == 17 && payload[16] == AUTH_MODE_TRANSFER;
                    let mut client_nonce = [0u8; 16];
                    client_nonce.copy_from_slice(&payload[..16]);
                    let server_nonce = generate_nonce16();
                    pending_auth_nonces = Some((client_nonce, server_nonce));
                    if write_frame(&mut stream, OP_AUTH_CHALLENGE, &server_nonce).is_err() {
                        break;
                    }
                }
                OP_AUTH_PROOF => {
                    let Some((client_nonce, server_nonce)) = pending_auth_nonces.take() else {
                        thread::sleep(FAILED_AUTH_DELAY);
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Missing auth challenge");
                        break;
                    };
                    let pre_auth_gen = auth.revocation_gen();
                    if let Some(matched_token) =
                        auth.verify_auth_proof(&client_nonce, &server_nonce, &payload)
                    {
                        auth.mark_token_v2(&matched_token);
                        let cipher = SessionCipher::for_server(
                            &matched_token,
                            &client_nonce,
                            &server_nonce,
                        );
                        frame_reader.set_max_frame_len(MAX_AUTH_FRAME_LEN);
                        let udp_key = generate_udp_key();

                        if transfer_mode {
                            // Dedicated encrypted file-transfer stream: does not disturb active
                            // control sessions, ReleaseAll, UDP keys, or audio/media polling.
                            let mut auth_ok = Vec::with_capacity(9);
                            auth_ok.extend_from_slice(&udp_key);
                            auth_ok.push(CAP_ENCRYPTED | CAP_SHARING);
                            let mut tc = Some(cipher);
                            if write_session_frame(&mut stream, &mut tc, OP_AUTH_OK, &auth_ok).is_err() {
                                break;
                            }
                            let en = if sharing.is_enabled() { 1u8 } else { 0u8 };
                            if write_session_frame(&mut stream, &mut tc, OP_SHARING_STATE, &[en]).is_err() {
                                break;
                            }
                            if let Some(c) = tc {
                                handle_transfer_session(
                                    &mut stream,
                                    &mut frame_reader,
                                    c,
                                    addr,
                                    &running,
                                    &auth,
                                    pre_auth_gen,
                                    &backend,
                                    &sharing,
                                    &connected_clients,
                                    &log,
                                    &on_notice,
                                );
                            }
                            return;
                        }

                        sessions.lock().unwrap_or_else(|e| e.into_inner()).insert(
                            udp_key,
                            UdpSession {
                                peer_ip: addr.ip(),
                                last_seq: 0,
                                last_gamepad_seq: 0,
                                logged_first_packet: false,
                                udp_mac_key: Some(cipher.udp_mac_key()),
                            },
                        );
                        active_udp_key = Some(udp_key);
                        authenticated = true;
                        auth_gen = pre_auth_gen;
                        session_cipher = Some(cipher);
                        connected_clients
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .register(client_id, client_name.clone());
                        log.push(format!("Authenticated (ChaCha20-Poly1305 encrypted): {}", addr.ip()));
                        on_notice(ServerNotice::ClientConnected {
                            client_name: client_name.clone(),
                        });
                        let mut auth_ok = Vec::with_capacity(9);
                        auth_ok.extend_from_slice(&udp_key);
                        auth_ok.push(
                            CAP_KEY_REPEAT
                                | CAP_APP_LAUNCHER
                                | CAP_KEY_HOLD
                                | CAP_ENCRYPTED
                                | CAP_SHARING
                                | backend.capabilities(),
                        );
                        if write_session_frame(&mut stream, &mut session_cipher, OP_AUTH_OK, &auth_ok)
                            .is_err()
                        {
                            break;
                        }
                        last_sharing_gen = sharing.config_gen();
                        let en = if sharing.is_enabled() { 1u8 } else { 0u8 };
                        if write_session_frame(&mut stream, &mut session_cipher, OP_SHARING_STATE, &[en])
                            .is_err()
                        {
                            break;
                        }
                        if !push_leds_if_changed(&mut stream, &mut session_cipher, &backend, &mut last_led_mask) {
                            break;
                        }
                        if !push_audio_state(
                            &mut stream,
                            &mut session_cipher,
                            &backend,
                            &mut last_audio_json,
                            true,
                        ) || !push_now_playing(
                            &mut stream,
                            &mut session_cipher,
                            &backend,
                            &mut last_now_playing_json,
                            true,
                        ) {
                            break;
                        }
                        last_np_poll = Instant::now();
                        last_audio_poll = Instant::now();
                        crate::platform::trim_working_set();
                    } else {
                        log.push(format!("Encrypted auth proof rejected from {} (needs re-pairing)", addr.ip()));
                        thread::sleep(FAILED_AUTH_DELAY);
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Re-pairing required");
                        auth_failures = auth_failures.saturating_add(1);
                        if auth_failures >= 2 {
                            break;
                        }
                    }
                }
                OP_AUTH => {
                    let token = std::str::from_utf8(&payload).unwrap_or("").trim();
                    let pre_auth_gen = auth.revocation_gen();
                    if auth.is_valid_token(token) {
                        if auth.is_token_v2_pinned(token) {
                            log.push(format!(
                                "Rejected plaintext OP_AUTH downgrade for V2-pinned token from {}",
                                addr.ip()
                            ));
                            thread::sleep(FAILED_AUTH_DELAY);
                            let _ = write_frame(
                                &mut stream,
                                OP_AUTH_ERR,
                                b"Encrypted V2 authentication required",
                            );
                            break;
                        }
                        let udp_key = generate_udp_key();
                        sessions.lock().unwrap_or_else(|e| e.into_inner()).insert(
                            udp_key,
                            UdpSession {
                                peer_ip: addr.ip(),
                                last_seq: 0,
                                last_gamepad_seq: 0,
                                logged_first_packet: false,
                                udp_mac_key: None,
                            },
                        );
                        active_udp_key = Some(udp_key);
                        authenticated = true;
                        auth_gen = pre_auth_gen;
                        connected_clients
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .register(client_id, client_name.clone());
                        log.push(format!("Authenticated via token (legacy): {}", addr.ip()));
                        on_notice(ServerNotice::ClientConnected {
                            client_name: client_name.clone(),
                        });
                        let mut auth_ok = Vec::with_capacity(9);
                        auth_ok.extend_from_slice(&udp_key);
                        auth_ok.push(
                            CAP_KEY_REPEAT
                                | CAP_APP_LAUNCHER
                                | CAP_KEY_HOLD
                                | backend.capabilities(),
                        );
                        if write_session_frame(&mut stream, &mut session_cipher, OP_AUTH_OK, &auth_ok)
                            .is_err()
                        {
                            break;
                        }
                        if !push_leds_if_changed(&mut stream, &mut session_cipher, &backend, &mut last_led_mask) {
                            break;
                        }
                        if !push_audio_state(
                            &mut stream,
                            &mut session_cipher,
                            &backend,
                            &mut last_audio_json,
                            true,
                        ) || !push_now_playing(
                            &mut stream,
                            &mut session_cipher,
                            &backend,
                            &mut last_now_playing_json,
                            true,
                        ) {
                            break;
                        }
                        last_np_poll = Instant::now();
                        last_audio_poll = Instant::now();
                        crate::platform::trim_working_set();
                    } else {
                        log.push(format!("Token rejected from {} (needs re-pairing)", addr.ip()));
                        thread::sleep(FAILED_AUTH_DELAY);
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Re-pairing required");
                        auth_failures = auth_failures.saturating_add(1);
                        if auth_failures >= 2 {
                            break;
                        }
                    }
                }
                OP_PING => {
                    let _ = write_frame(&mut stream, OP_PONG, &payload);
                }
                _ => {
                    let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Not authenticated");
                    break;
                }
            }
            continue;
        }

        if op == OP_PING {
            let _ = write_session_frame(&mut stream, &mut session_cipher, OP_PONG, &payload);
            continue;
        }

        if op == OP_LIST_APPS {
            let apps = app_catalog.refresh();
            let steam_n = apps.iter().filter(|a| a.kind == "steam").count();
            let desktop_n = apps.len().saturating_sub(steam_n);
            log.push(format!(
                "Discovered {} Steam & {} desktop apps for '{}'",
                steam_n, desktop_n, client_name
            ));
            let json = encode_apps_json(&apps);
            const CHUNK_SIZE: usize = 3500;
            if json.is_empty() {
                if write_session_frame(
                    &mut stream,
                    &mut session_cipher,
                    OP_APP_LIST_CHUNK,
                    &[0x01, b'[', b']'],
                )
                .is_err()
                {
                    break;
                }
            } else {
                let total_chunks = json.len().div_ceil(CHUNK_SIZE);
                let mut ok = true;
                for (idx, chunk) in json.chunks(CHUNK_SIZE).enumerate() {
                    let flags = if idx + 1 == total_chunks { 0x01 } else { 0x00 };
                    let mut frame_payload = Vec::with_capacity(1 + chunk.len());
                    frame_payload.push(flags);
                    frame_payload.extend_from_slice(chunk);
                    if write_session_frame(
                        &mut stream,
                        &mut session_cipher,
                        OP_APP_LIST_CHUNK,
                        &frame_payload,
                    )
                    .is_err()
                    {
                        ok = false;
                        break;
                    }
                }
                if !ok {
                    break;
                }
            }
            continue;
        }

        if op == OP_LAUNCH_APP {
            let id = std::str::from_utf8(&payload).unwrap_or("").trim();
            match app_catalog.launch(id) {
                Ok(label) => {
                    log.push(format!("Launched '{}' ({}) for '{}'", label, id, client_name));
                    let truncated = truncate_utf8_bytes(&label, crate::protocol::MAX_FRAME_LEN - 32);
                    let mut resp = Vec::with_capacity(1 + truncated.len());
                    resp.push(0x00);
                    resp.extend_from_slice(truncated.as_bytes());
                    let _ = write_session_frame(&mut stream, &mut session_cipher, OP_LAUNCH_RESULT, &resp);
                }
                Err(err) => {
                    log.push(format!("Launch rejected for '{}': {}", id, err));
                    let truncated = truncate_utf8_bytes(&err, crate::protocol::MAX_FRAME_LEN - 32);
                    let mut resp = Vec::with_capacity(1 + truncated.len());
                    resp.push(0x01);
                    resp.extend_from_slice(truncated.as_bytes());
                    let _ = write_session_frame(&mut stream, &mut session_cipher, OP_LAUNCH_RESULT, &resp);
                }
            }
            continue;
        }

        if op == OP_GET_APP_ICON {
            let id = std::str::from_utf8(&payload).unwrap_or("").trim();
            let bytes = app_catalog.icon_bytes(id).unwrap_or_default();
            const CHUNK_SIZE: usize = 3500;
            if bytes.is_empty() {
                if write_session_frame(&mut stream, &mut session_cipher, OP_APP_ICON_CHUNK, &[0x01])
                    .is_err()
                {
                    break;
                }
            } else {
                let total_chunks = bytes.len().div_ceil(CHUNK_SIZE);
                let mut ok = true;
                for (idx, chunk) in bytes.chunks(CHUNK_SIZE).enumerate() {
                    let flags = if idx + 1 == total_chunks { 0x01 } else { 0x00 };
                    let mut frame_payload = Vec::with_capacity(1 + chunk.len());
                    frame_payload.push(flags);
                    frame_payload.extend_from_slice(chunk);
                    if write_session_frame(
                        &mut stream,
                        &mut session_cipher,
                        OP_APP_ICON_CHUNK,
                        &frame_payload,
                    )
                    .is_err()
                    {
                        ok = false;
                        break;
                    }
                }
                if !ok {
                    break;
                }
            }
            continue;
        }

        if op == OP_GET_AUDIO {
            if !push_audio_state(&mut stream, &mut session_cipher, &backend, &mut last_audio_json, true) {
                break;
            }
            continue;
        }

        if op == OP_SET_AUDIO_DEVICE {
            if let Ok(dev_id) = std::str::from_utf8(&payload) {
                let trimmed = dev_id.trim();
                if !trimmed.is_empty() && backend.set_audio_device(trimmed) {
                    log.push(format!("Audio output switched by '{}'", client_name));
                }
            }
            if !push_audio_state(&mut stream, &mut session_cipher, &backend, &mut last_audio_json, true) {
                break;
            }
            continue;
        }

        if op == OP_SET_AUDIO_VOLUME {
            if payload.len() >= 2 {
                let vol = payload[0];
                let mute_mode = payload[1];
                let _ = backend.set_audio_volume(vol, mute_mode);
            }
            if !push_audio_state(&mut stream, &mut session_cipher, &backend, &mut last_audio_json, true) {
                break;
            }
            continue;
        }

        if op == OP_GET_NOW_PLAYING {
            backend.notify_media_changed();
            fast_np_until = Some(Instant::now() + Duration::from_secs(2));
            if !push_now_playing(
                &mut stream,
                &mut session_cipher,
                &backend,
                &mut last_now_playing_json,
                true,
            ) {
                break;
            }
            continue;
        }

        if op == OP_GAMEPAD_ENABLE {
            let enable = payload.first().copied().unwrap_or(0) != 0;
            // Serialize refcount + virtual gamepad plug/unplug atomically to eliminate TOCTOU races
            // when multiple phones toggle gamepad mode concurrently.
            let status = {
                let mut rc = gamepad_refcount.lock().unwrap_or_else(|e| e.into_inner());
                if enable {
                    let st = backend.set_gamepad_enabled(true);
                    if st == GAMEPAD_STATUS_NATIVE_ACTIVE && !client_gamepad_enabled {
                        client_gamepad_enabled = true;
                        *rc = rc.saturating_add(1);
                    }
                    st
                } else if client_gamepad_enabled {
                    client_gamepad_enabled = false;
                    *rc = rc.saturating_sub(1);
                    if *rc == 0 {
                        backend.set_gamepad_enabled(false)
                    } else {
                        crate::protocol::GAMEPAD_STATUS_INACTIVE
                    }
                } else {
                    crate::protocol::GAMEPAD_STATUS_INACTIVE
                }
            };
            log.push(format!(
                "Virtual Xbox 360 gamepad {} for '{}' (status={})",
                if enable { "requested" } else { "disabled" },
                client_name,
                status
            ));
            if write_session_frame(&mut stream, &mut session_cipher, OP_GAMEPAD_STATUS, &[status])
                .is_err()
            {
                break;
            }
            continue;
        }

        if op == OP_GAMEPAD_STATE {
            if let Some(report) = decode_gamepad_report(&payload) {
                backend.submit_gamepad_report(&report);
            }
            continue;
        }

        if op == OP_GET_CLIPBOARD {
            if session_cipher.is_none() {
                log.push(format!("Clipboard read rejected for '{}': encrypted connection required", client_name));
                let _ = write_session_frame(
                    &mut stream,
                    &mut session_cipher,
                    OP_CLIPBOARD_STATE,
                    &[CLIPBOARD_STATUS_DISABLED],
                );
                continue;
            }
            if !sharing.is_enabled() {
                log.push(format!("Clipboard read rejected for '{}': sharing disabled", client_name));
                let _ = write_session_frame(
                    &mut stream,
                    &mut session_cipher,
                    OP_CLIPBOARD_STATE,
                    &[CLIPBOARD_STATUS_DISABLED],
                );
                continue;
            }
            match backend.read_clipboard() {
                Ok(None) => {
                    log.push(format!("Clipboard read by '{}': empty or non-text", client_name));
                    let _ = write_session_frame(
                        &mut stream,
                        &mut session_cipher,
                        OP_CLIPBOARD_STATE,
                        &[CLIPBOARD_STATUS_EMPTY],
                    );
                }
                Ok(Some(text)) if text.is_empty() => {
                    log.push(format!("Clipboard read by '{}': empty", client_name));
                    let _ = write_session_frame(
                        &mut stream,
                        &mut session_cipher,
                        OP_CLIPBOARD_STATE,
                        &[CLIPBOARD_STATUS_EMPTY],
                    );
                }
                Ok(Some(text)) if text.len() > MAX_CLIPBOARD_BYTES => {
                    log.push(format!("Clipboard read rejected for '{}': exceeds 60 KB limit", client_name));
                    let _ = write_session_frame(
                        &mut stream,
                        &mut session_cipher,
                        OP_CLIPBOARD_STATE,
                        &[CLIPBOARD_STATUS_TOO_LARGE],
                    );
                }
                Ok(Some(text)) => {
                    log.push(format!("Clipboard read by '{}' ({} bytes)", client_name, text.len()));
                    let mut resp = Vec::with_capacity(1 + text.len());
                    resp.push(CLIPBOARD_STATUS_OK);
                    resp.extend_from_slice(text.as_bytes());
                    if write_session_frame(&mut stream, &mut session_cipher, OP_CLIPBOARD_STATE, &resp)
                        .is_err()
                    {
                        break;
                    }
                }
                Err((_, msg)) => {
                    log.push(format!("Clipboard read failed for '{}': {}", client_name, msg));
                    let trunc = truncate_utf8_bytes(&msg, 512);
                    let mut resp = Vec::with_capacity(1 + trunc.len());
                    resp.push(CLIPBOARD_STATUS_ERROR);
                    resp.extend_from_slice(trunc.as_bytes());
                    let _ = write_session_frame(&mut stream, &mut session_cipher, OP_CLIPBOARD_STATE, &resp);
                }
            }
            continue;
        }

        if op == OP_SET_CLIPBOARD {
            if session_cipher.is_none() {
                log.push(format!("Clipboard write rejected for '{}': encrypted connection required", client_name));
                let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_DISABLED, "Encrypted connection required");
                continue;
            }
            if !sharing.is_enabled() {
                log.push(format!("Clipboard write rejected for '{}': sharing disabled", client_name));
                let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_DISABLED, "Sharing is disabled on this PC");
                continue;
            }
            if payload.is_empty() {
                log.push(format!("Clipboard write rejected for '{}': empty payload", client_name));
                let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_INVALID, "Empty clipboard payload");
                continue;
            }
            let flags = payload[0];
            let text_bytes = &payload[1..];
            if text_bytes.len() > MAX_CLIPBOARD_BYTES {
                log.push(format!("Clipboard write rejected for '{}': exceeds 60 KB limit", client_name));
                let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_INVALID, "Clipboard text too large (max 60 KB)");
                continue;
            }
            match std::str::from_utf8(text_bytes) {
                Ok(text) => match backend.write_clipboard(text) {
                    Ok(()) => {
                        if (flags & CLIPBOARD_FLAG_PASTE_NOW) != 0 {
                            thread::sleep(Duration::from_millis(35));
                            let paste_mod = if cfg!(target_os = "macos") { 0x08 } else { 0x01 }; // Cmd vs Ctrl
                            backend.inject(&InputEvent::KeyTap {
                                mods: paste_mod,
                                hid_code: 0x19, // 'V'
                            });
                        }
                        log.push(format!(
                            "Clipboard {} ({} bytes) from '{}'",
                            if (flags & CLIPBOARD_FLAG_PASTE_NOW) != 0 { "pasted" } else { "updated" },
                            text.len(),
                            client_name
                        ));
                        let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_OK, "");
                    }
                    Err((code, msg)) => {
                        log.push(format!("Clipboard write failed for '{}': {}", client_name, msg));
                        let _ = write_sharing_result(&mut stream, &mut session_cipher, code, &msg);
                    }
                },
                Err(_) => {
                    log.push(format!("Clipboard write rejected for '{}': invalid UTF-8", client_name));
                    let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_INVALID, "Invalid UTF-8 text");
                }
            }
            continue;
        }

        if op == OP_OPEN_URL {
            if session_cipher.is_none() {
                log.push(format!("Open URL rejected for '{}': encrypted connection required", client_name));
                let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_DISABLED, "Encrypted connection required");
                continue;
            }
            if !sharing.is_enabled() {
                log.push(format!("Open URL rejected for '{}': sharing disabled", client_name));
                let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_DISABLED, "Sharing is disabled on this PC");
                continue;
            }
            let raw = std::str::from_utf8(&payload).unwrap_or("");
            match validate_http_url(raw) {
                Ok(url) => match backend.open_url(&url) {
                    Ok(()) => {
                        log.push(format!("Opened URL from '{}'", client_name));
                        let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_OK, "");
                    }
                    Err((code, msg)) => {
                        log.push(format!("Open URL failed for '{}': {}", client_name, msg));
                        let _ = write_sharing_result(&mut stream, &mut session_cipher, code, &msg);
                    }
                },
                Err(msg) => {
                    log.push(format!("Open URL rejected for '{}': {}", client_name, msg));
                    let _ = write_sharing_result(&mut stream, &mut session_cipher, SHARING_ERR_INVALID, msg);
                }
            }
            continue;
        }

        if let Some(mut ev) = decode_input_event(op, &payload) {
            if let InputEvent::TextUtf8(ref mut s) = ev {
                if s.chars().count() > MAX_TEXT_CHARS_PER_FRAME {
                    *s = s.chars().take(MAX_TEXT_CHARS_PER_FRAME).collect();
                }
            }
            let is_lock_key = matches!(
                ev,
                InputEvent::KeyTap { hid_code: 0x39 | 0x47 | 0x53, .. }
            );
            let is_volume_consumer = matches!(
                ev,
                InputEvent::ConsumerTap { usage: 0x00E2 | 0x00E9 | 0x00EA }
            );
            let is_media_consumer = matches!(
                ev,
                InputEvent::ConsumerTap { usage: 0x00CD | 0x00B5 | 0x00B6 | 0x00B7 }
            );
            if let InputEvent::SystemAction { action } = ev {
                log.push(format!("System action 0x{:02X} requested by '{}'", action, client_name));
            }
            backend.inject(&ev);
            if is_lock_key {
                thread::sleep(Duration::from_millis(20));
                if !push_leds_if_changed(&mut stream, &mut session_cipher, &backend, &mut last_led_mask) {
                    break;
                }
            }
            if is_volume_consumer {
                thread::sleep(Duration::from_millis(30));
                if !push_audio_state(&mut stream, &mut session_cipher, &backend, &mut last_audio_json, false) {
                    break;
                }
            }
            if is_media_consumer {
                backend.notify_media_changed();
                fast_np_until = Some(Instant::now() + Duration::from_millis(2200));
                thread::sleep(Duration::from_millis(120));
                if !push_now_playing(
                    &mut stream,
                    &mut session_cipher,
                    &backend,
                    &mut last_now_playing_json,
                    false,
                ) {
                    break;
                }
            }
        }
    }

    if client_gamepad_enabled {
        let mut rc = gamepad_refcount.lock().unwrap_or_else(|e| e.into_inner());
        *rc = rc.saturating_sub(1);
        if *rc == 0 {
            let _ = backend.set_gamepad_enabled(false);
        }
    }

    if let Some(key) = active_udp_key {
        sessions.lock().unwrap_or_else(|e| e.into_inner()).remove(&key);
    }
    if authenticated {
        let (remaining, became_empty) = connected_clients
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .unregister(client_id);
        log.push(format!("Disconnected: '{}' ({})", client_name, addr.ip()));
        if became_empty {
            backend.inject(&InputEvent::ReleaseAll);
            app_catalog.clear_caches();
            crate::platform::trim_working_set();
            on_notice(ServerNotice::ClientDisconnected);
        } else if let Some(other_name) = remaining {
            on_notice(ServerNotice::ClientConnected {
                client_name: other_name,
            });
        }
    } else {
        log.push(format!("TCP closed (unauthenticated): {}", addr));
    }
}

fn write_sharing_result(
    stream: &mut TcpStream,
    cipher: &mut Option<SessionCipher>,
    status: u8,
    msg: &str,
) -> std::io::Result<()> {
    let trunc = truncate_utf8_bytes(msg, 512);
    let mut payload = Vec::with_capacity(1 + trunc.len());
    payload.push(status);
    payload.extend_from_slice(trunc.as_bytes());
    if let Some(c) = cipher.as_mut() {
        let sealed = c.encrypt_frame(OP_SHARING_RESULT, &payload).ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "nonce overflow")
        })?;
        write_frame(stream, OP_ENC_FRAME, &sealed)
    } else {
        write_frame(stream, OP_SHARING_RESULT, &payload)
    }
}

fn write_file_ack(
    stream: &mut TcpStream,
    cipher: &mut SessionCipher,
    status: u8,
    bytes_received: u64,
    msg: &str,
) -> std::io::Result<()> {
    let trunc = truncate_utf8_bytes(msg, 512);
    let mut payload = Vec::with_capacity(9 + trunc.len());
    payload.push(status);
    payload.extend_from_slice(&bytes_received.to_be_bytes());
    payload.extend_from_slice(trunc.as_bytes());
    let sealed = cipher.encrypt_frame(OP_FILE_ACK, &payload).ok_or_else(|| {
        std::io::Error::new(std::io::ErrorKind::InvalidData, "nonce overflow")
    })?;
    write_frame(stream, OP_ENC_FRAME, &sealed)
}

struct ActiveIncomingFile {
    dir: PathBuf,
    part: TempPartFile,
    sanitized_name: String,
    expected_size: u64,
    bytes_received: u64,
    bytes_since_disk_check: u64,
    started_at: Instant,
    last_ack_bytes: u64,
    last_ack_at: Instant,
    last_notice_at: Instant,
    batch_index: u16,
    batch_total: u16,
    hasher: Sha256,
}

/// Drops an uncommitted `.part` file strictly inside the active user's filesystem context.
/// If impersonation fails (e.g. desktop user signed out mid-transfer), disarms RAII deletion so
/// `fs::remove_file` never executes as `LocalSystem`.
fn drop_part_safely(mut part: TempPartFile, backend: &Arc<dyn InputBackend>) {
    match backend.enter_share_fs_context() {
        Ok(_fs_guard) => drop(part),
        Err(_) => {
            part.disarm_cleanup();
            drop(part);
        }
    }
}

fn abort_code_message(code: u8) -> &'static str {
    match code {
        SHARING_ERR_DISABLED => "Sharing was disabled on this PC",
        SHARING_ERR_CANCELLED_ALL_BY_PC => "All transfers cancelled on this PC",
        _ => "File transfer cancelled on this PC",
    }
}

#[allow(clippy::too_many_arguments)]
fn handle_transfer_session(
    stream: &mut TcpStream,
    frame_reader: &mut FrameReader,
    mut cipher: SessionCipher,
    addr: SocketAddr,
    running: &Arc<AtomicBool>,
    auth: &Arc<AuthStore>,
    auth_gen: u64,
    backend: &Arc<dyn InputBackend>,
    sharing: &Arc<SharingController>,
    connected_clients: &Arc<Mutex<ConnectedClients>>,
    log: &Arc<LogBuffer>,
    on_notice: &NoticeCallback,
) {
    let _ = stream.set_read_timeout(Some(Duration::from_millis(500)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));

    let peer_label = connected_clients
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .current_name()
        .unwrap_or_else(|| addr.ip().to_string());

    let Some(_session_guard) = sharing.try_begin_transfer_session() else {
        log.push(format!("File transfer rejected from {}: another transfer is active", addr.ip()));
        // Read the client's first frame (e.g. OP_FILE_BEGIN) briefly before replying SHARING_ERR_BUSY
        // and half-closing write so TCP RST never swallows our error frame before the client reads it.
        let wait_deadline = Instant::now() + Duration::from_secs(2);
        while running.load(Ordering::Relaxed) && Instant::now() < wait_deadline {
            match frame_reader.next_frame(stream) {
                Ok(Some(_)) => break,
                Ok(None) => continue,
                Err(_) => break,
            }
        }
        let _ = write_file_ack(
            stream,
            &mut cipher,
            SHARING_ERR_BUSY,
            0,
            "Another file transfer is already in progress",
        );
        let _ = stream.shutdown(std::net::Shutdown::Write);
        return;
    };

    log.push(format!("File transfer session opened from '{}' ({})", peer_label, addr.ip()));
    let mut active_file: Option<ActiveIncomingFile> = None;
    let mut aborted_current_file = false;
    let mut last_activity = Instant::now();
    let mut last_probe_at = Instant::now();
    let mut completed_count: u32 = 0;
    let mut cancelled_files_count: u32 = 0;
    let mut last_batch_total: u16 = 0;
    let mut files_started_in_session: u32 = 0;
    let mut notified_start = false;
    let mut pc_cancelled_all = false;
    let mut sender_cancelled_all = false;

    while running.load(Ordering::Relaxed) {
        if auth.revocation_gen() != auth_gen {
            log.push("Aborting file transfer: pairings were cleared");
            let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_DISABLED, 0, "Pairings cleared");
            pc_cancelled_all = true;
            break;
        }

        // Poll PC-side Cancel Current / Cancel All / Disable Sharing even while waiting for chunks
        if let Some(abort_code) = sharing.check_abort_code() {
            if let Some(in_flight) = active_file.take() {
                let bytes = in_flight.bytes_received;
                drop_part_safely(in_flight.part, backend);
                sharing.clear_active_file();
                on_notice(ServerNotice::TransferStateChanged);
                let msg = abort_code_message(abort_code);
                log.push(format!("{} ({})", msg, addr.ip()));
                let _ = write_file_ack(stream, &mut cipher, abort_code, bytes, msg);
                if abort_code == SHARING_ERR_CANCELLED_BY_PC {
                    sharing.reset_file_cancel_flag();
                    cancelled_files_count = cancelled_files_count.saturating_add(1);
                    aborted_current_file = true;
                    last_activity = Instant::now();
                    last_probe_at = Instant::now();
                    continue;
                }
                pc_cancelled_all = true;
                break;
            } else if abort_code != SHARING_ERR_CANCELLED_BY_PC {
                let _ = write_file_ack(stream, &mut cipher, abort_code, 0, abort_code_message(abort_code));
                pc_cancelled_all = true;
                break;
            }
        }

        let (raw_op, raw_payload) = match frame_reader.next_frame(stream) {
            Ok(Some(f)) => {
                last_activity = Instant::now();
                last_probe_at = Instant::now();
                f
            }
            Ok(None) => {
                if last_activity.elapsed() >= TRANSFER_STALL_TIMEOUT {
                    log.push(format!("File transfer stalled/timed out from {}", addr.ip()));
                    break;
                }
                // Proactive TCP liveness probe after 3s of silence during an active file:
                // writing to a socket whose peer rebooted triggers immediate TCP RST/write failure
                // instead of sitting silently until the full stall timeout expires.
                if let Some(ref cur) = active_file {
                    if last_activity.elapsed() >= TRANSFER_PROBE_INTERVAL
                        && last_probe_at.elapsed() >= TRANSFER_PROBE_INTERVAL
                    {
                        last_probe_at = Instant::now();
                        if write_file_ack(stream, &mut cipher, SHARING_OK, cur.bytes_received, "").is_err() {
                            log.push(format!(
                                "File transfer probe failed (peer vanished) from {}",
                                addr.ip()
                            ));
                            break;
                        }
                    }
                }
                continue;
            }
            Err(_) => {
                if active_file.is_some() {
                    log.push(format!("File transfer interrupted (connection dropped) from {}", addr.ip()));
                }
                break;
            }
        };

        if raw_op != OP_ENC_FRAME {
            log.push(format!("Rejected unencrypted transfer frame 0x{:02X} from {}", raw_op, addr.ip()));
            break;
        }
        let Some((op, payload)) = cipher.decrypt_frame(&raw_payload) else {
            log.push(format!("Transfer AEAD verification failed from {}", addr.ip()));
            break;
        };

        match op {
            OP_FILE_BEGIN => {
                aborted_current_file = false;
                // Drop any previous unfinished file cleanly before starting the next
                if let Some(prev) = active_file.take() {
                    drop_part_safely(prev.part, backend);
                    sharing.clear_active_file();
                }
                if !sharing.is_enabled() {
                    let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_DISABLED, 0, abort_code_message(SHARING_ERR_DISABLED));
                    pc_cancelled_all = true;
                    break;
                }
                if sharing.is_cancel_all_requested() {
                    let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_CANCELLED_ALL_BY_PC, 0, abort_code_message(SHARING_ERR_CANCELLED_ALL_BY_PC));
                    pc_cancelled_all = true;
                    break;
                }
                if files_started_in_session >= MAX_FILES_PER_TRANSFER_SESSION {
                    let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_INVALID, 0, "Session file limit reached");
                    break;
                }
                // [batch_idx: u16][batch_total: u16][file_size: u64][name_len: u16][utf8 filename]
                if payload.len() < 14 {
                    let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_INVALID, 0, "Malformed file header");
                    continue;
                }
                let batch_index = u16::from_be_bytes([payload[0], payload[1]]).max(1);
                let batch_total = u16::from_be_bytes([payload[2], payload[3]]).max(batch_index);
                let file_size = u64::from_be_bytes([
                    payload[4], payload[5], payload[6], payload[7],
                    payload[8], payload[9], payload[10], payload[11],
                ]);
                let name_len = u16::from_be_bytes([payload[12], payload[13]]) as usize;
                if payload.len() < 14 + name_len {
                    let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_INVALID, 0, "Truncated filename");
                    continue;
                }
                let raw_name = std::str::from_utf8(&payload[14..14 + name_len]).unwrap_or("");
                let sanitized = sanitize_filename(raw_name);
                let is_custom = sharing.is_custom_dir();
                let (dir, part) = {
                    let _fs_guard = match backend.enter_share_fs_context() {
                        Ok(g) => g,
                        Err((code, msg)) => {
                            log.push(format!("File transfer rejected ({}): {}", sanitized, msg));
                            let _ = write_file_ack(stream, &mut cipher, code, 0, &msg);
                            continue;
                        }
                    };
                    let dir = match sharing.resolve_share_dir() {
                        Ok(d) => d,
                        Err((code, msg)) => {
                            log.push(format!("File transfer rejected ({}): {}", sanitized, msg));
                            let _ = write_file_ack(stream, &mut cipher, code, 0, &msg);
                            continue;
                        }
                    };
                    if let Err((code, msg)) = ensure_share_dir(&dir, is_custom) {
                        log.push(format!("File transfer rejected ({}): {}", sanitized, msg));
                        let _ = write_file_ack(stream, &mut cipher, code, 0, &msg);
                        continue;
                    }
                    if let Err((code, msg)) = check_disk_space(
                        free_disk_space_bytes(&dir),
                        file_size,
                        DISK_HEADROOM_BYTES,
                    ) {
                        log.push(format!("File transfer rejected ({}): {}", sanitized, msg));
                        let _ = write_file_ack(stream, &mut cipher, code, 0, &msg);
                        continue;
                    }
                    match TempPartFile::create(&dir) {
                        Ok(p) => (dir, p),
                        Err((code, msg)) => {
                            log.push(format!("Cannot create temp file for {}: {}", sanitized, msg));
                            let _ = write_file_ack(stream, &mut cipher, code, 0, &msg);
                            continue;
                        }
                    }
                };
                files_started_in_session = files_started_in_session.saturating_add(1);
                last_batch_total = batch_total;
                sharing.reset_file_cancel_flag();
                sharing.update_active_file(
                    &peer_label,
                    &sanitized,
                    batch_index,
                    batch_total,
                    0,
                    file_size,
                );
                if !notified_start {
                    notified_start = true;
                    let size_str = format_bytes_human(file_size);
                    let title = t(Str::NotifTransferStartTitle);
                    let body = if batch_total > 1 {
                        fmt4(
                            Str::NotifTransferStartMany,
                            &batch_total.to_string(),
                            &peer_label,
                            &sanitized,
                            &size_str,
                        )
                    } else {
                        fmt3(Str::NotifTransferStartOne, &sanitized, &size_str, &peer_label)
                    };
                    sharing.record_notification(title, &body);
                    backend.notify_transfer_event(title, &body);
                }
                log.push(format!(
                    "File transfer started from '{}': '{}' ({}) [{}/{}] -> {}",
                    peer_label,
                    sanitized,
                    format_bytes_human(file_size),
                    batch_index,
                    batch_total,
                    dir.display()
                ));
                on_notice(ServerNotice::TransferStateChanged);
                active_file = Some(ActiveIncomingFile {
                    dir,
                    part,
                    sanitized_name: sanitized,
                    expected_size: file_size,
                    bytes_received: 0,
                    bytes_since_disk_check: 0,
                    started_at: Instant::now(),
                    last_ack_bytes: 0,
                    last_ack_at: Instant::now(),
                    last_notice_at: Instant::now(),
                    batch_index,
                    batch_total,
                    hasher: Sha256::new(),
                });
                if write_file_ack(stream, &mut cipher, SHARING_OK, 0, "").is_err() {
                    break;
                }
            }
            OP_FILE_CHUNK => {
                let Some(ref mut cur) = active_file else {
                    // Silently discard trailing pipelined chunks after an abort/cancel
                    continue;
                };
                if let Some(abort_code) = sharing.check_abort_code() {
                    let bytes = cur.bytes_received;
                    if let Some(in_flight) = active_file.take() {
                        drop_part_safely(in_flight.part, backend);
                    }
                    sharing.clear_active_file();
                    on_notice(ServerNotice::TransferStateChanged);
                    let msg = abort_code_message(abort_code);
                    let _ = write_file_ack(stream, &mut cipher, abort_code, bytes, msg);
                    if abort_code == SHARING_ERR_CANCELLED_BY_PC {
                        sharing.reset_file_cancel_flag();
                        cancelled_files_count = cancelled_files_count.saturating_add(1);
                        aborted_current_file = true;
                        continue;
                    }
                    pc_cancelled_all = true;
                    break;
                }
                let next_total = cur.bytes_received.saturating_add(payload.len() as u64);
                if next_total > cur.expected_size {
                    let bytes = cur.bytes_received;
                    if let Some(in_flight) = active_file.take() {
                        drop_part_safely(in_flight.part, backend);
                    }
                    aborted_current_file = true;
                    sharing.clear_active_file();
                    on_notice(ServerNotice::TransferStateChanged);
                    let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_INTEGRITY, bytes, "Received more bytes than declared");
                    continue;
                }
                // File handle was already opened under the desktop user's security context in
                // OP_FILE_BEGIN, so WriteFile on the open handle needs zero per-chunk RPC calls!
                if let Err((code, msg)) = cur.part.write_all(&payload) {
                    let bytes = cur.bytes_received;
                    log.push(format!("Disk write failed for {}: {}", cur.sanitized_name, msg));
                    if let Some(in_flight) = active_file.take() {
                        drop_part_safely(in_flight.part, backend);
                    }
                    aborted_current_file = true;
                    sharing.clear_active_file();
                    on_notice(ServerNotice::TransferStateChanged);
                    let _ = write_file_ack(stream, &mut cipher, code, bytes, &msg);
                    continue;
                }
                cur.hasher.update(&payload);
                cur.bytes_received = next_total;
                cur.bytes_since_disk_check = cur.bytes_since_disk_check.saturating_add(payload.len() as u64);
                sharing.update_progress(cur.bytes_received);

                // Periodic free-space check during large files so we catch concurrent disk fill cleanly
                if cur.bytes_since_disk_check >= PERIODIC_DISK_CHECK_BYTES {
                    cur.bytes_since_disk_check = 0;
                    let remaining = cur.expected_size.saturating_sub(cur.bytes_received);
                    let space_res = match backend.enter_share_fs_context() {
                        Ok(_fs_guard) => check_disk_space(
                            free_disk_space_bytes(&cur.dir),
                            remaining,
                            DISK_HEADROOM_BYTES,
                        ),
                        Err(err) => Err(err),
                    };
                    if let Err((code, msg)) = space_res {
                        let bytes = cur.bytes_received;
                        log.push(format!("Disk space exhausted during {}: {}", cur.sanitized_name, msg));
                        if let Some(in_flight) = active_file.take() {
                            drop_part_safely(in_flight.part, backend);
                        }
                        aborted_current_file = true;
                        sharing.clear_active_file();
                        on_notice(ServerNotice::TransferStateChanged);
                        let _ = write_file_ack(stream, &mut cipher, code, bytes, &msg);
                        continue;
                    }
                }

                if cur.bytes_received.saturating_sub(cur.last_ack_bytes) >= FILE_PROGRESS_ACK_INTERVAL
                    || cur.last_ack_at.elapsed() >= Duration::from_secs(1)
                {
                    cur.last_ack_bytes = cur.bytes_received;
                    cur.last_ack_at = Instant::now();
                    if write_file_ack(stream, &mut cipher, SHARING_OK, cur.bytes_received, "").is_err() {
                        break;
                    }
                }
                if cur.last_notice_at.elapsed() >= Duration::from_millis(800) {
                    cur.last_notice_at = Instant::now();
                    on_notice(ServerNotice::TransferStateChanged);
                }
            }
            OP_FILE_FINISH => {
                let Some(cur) = active_file.take() else {
                    // If the current file was already aborted mid-stream (e.g. PC cancel or disk error),
                    // silently absorb the client's in-flight OP_FILE_FINISH without emitting a duplicate
                    // error ACK that would desync the next file's OP_FILE_BEGIN!
                    if aborted_current_file {
                        aborted_current_file = false;
                        continue;
                    }
                    let _ = write_file_ack(stream, &mut cipher, SHARING_ERR_INVALID, 0, "No active file");
                    continue;
                };
                if let Some(abort_code) = sharing.check_abort_code() {
                    let bytes = cur.bytes_received;
                    drop_part_safely(cur.part, backend);
                    sharing.clear_active_file();
                    on_notice(ServerNotice::TransferStateChanged);
                    let _ = write_file_ack(stream, &mut cipher, abort_code, bytes, abort_code_message(abort_code));
                    if abort_code == SHARING_ERR_CANCELLED_BY_PC {
                        sharing.reset_file_cancel_flag();
                        cancelled_files_count = cancelled_files_count.saturating_add(1);
                        continue;
                    }
                    pc_cancelled_all = true;
                    break;
                }
                if cur.bytes_received != cur.expected_size {
                    let bytes = cur.bytes_received;
                    drop_part_safely(cur.part, backend);
                    sharing.clear_active_file();
                    on_notice(ServerNotice::TransferStateChanged);
                    let _ = write_file_ack(
                        stream,
                        &mut cipher,
                        SHARING_ERR_INTEGRITY,
                        bytes,
                        "Incomplete file received",
                    );
                    continue;
                }
                if !payload.is_empty() && payload.len() != 32 {
                    let bytes = cur.bytes_received;
                    drop_part_safely(cur.part, backend);
                    sharing.clear_active_file();
                    on_notice(ServerNotice::TransferStateChanged);
                    let _ = write_file_ack(
                        stream,
                        &mut cipher,
                        SHARING_ERR_INVALID,
                        bytes,
                        "Invalid SHA-256 checksum length",
                    );
                    continue;
                }
                if payload.len() == 32 {
                    let actual_hash = cur.hasher.finalize();
                    if !constant_time_eq(&actual_hash, &payload) {
                        let bytes = cur.bytes_received;
                        drop_part_safely(cur.part, backend);
                        sharing.clear_active_file();
                        on_notice(ServerNotice::TransferStateChanged);
                        log.push(format!("SHA-256 mismatch for {}", cur.sanitized_name));
                        let _ = write_file_ack(
                            stream,
                            &mut cipher,
                            SHARING_ERR_INTEGRITY,
                            bytes,
                            "Checksum mismatch — file discarded",
                        );
                        continue;
                    }
                }
                let final_bytes = cur.bytes_received;
                let elapsed_secs = cur.started_at.elapsed().as_secs_f64();
                let batch_idx = cur.batch_index;
                let batch_tot = cur.batch_total;
                let commit_res = match backend.enter_share_fs_context() {
                    Ok(_fs_guard) => cur.part.commit(&cur.sanitized_name),
                    Err((code, msg)) => {
                        let mut part = cur.part;
                        part.disarm_cleanup();
                        drop(part);
                        Err((code, msg))
                    }
                };
                match commit_res {
                    Ok(saved_name) => {
                        completed_count = completed_count.saturating_add(1);
                        let speed_str = if final_bytes > 0 && elapsed_secs >= 0.05 {
                            format!(", {}/s", format_bytes_human((final_bytes as f64 / elapsed_secs) as u64))
                        } else {
                            String::new()
                        };
                        log.push(format!(
                            "File transfer completed: '{}' ({}{}) [{}/{}]",
                            saved_name,
                            format_bytes_human(final_bytes),
                            speed_str,
                            batch_idx,
                            batch_tot
                        ));
                        sharing.clear_active_file();
                        on_notice(ServerNotice::TransferStateChanged);
                        if write_file_ack(stream, &mut cipher, SHARING_OK, final_bytes, &saved_name).is_err() {
                            break;
                        }
                    }
                    Err((code, msg)) => {
                        log.push(format!("Failed to finalize '{}': {}", cur.sanitized_name, msg));
                        sharing.clear_active_file();
                        on_notice(ServerNotice::TransferStateChanged);
                        let _ = write_file_ack(stream, &mut cipher, code, final_bytes, &msg);
                    }
                }
            }
            OP_FILE_CANCEL => {
                aborted_current_file = false;
                let cancel_all = payload.first().copied().unwrap_or(0) != 0;
                let had_active = active_file.is_some();
                let bytes = if let Some(cur) = active_file.take() {
                    let b = cur.bytes_received;
                    log.push(format!(
                        "File '{}' cancelled by sender ({})",
                        cur.sanitized_name,
                        addr.ip()
                    ));
                    drop_part_safely(cur.part, backend);
                    b
                } else {
                    0
                };
                sharing.clear_active_file();
                on_notice(ServerNotice::TransferStateChanged);
                if cancel_all {
                    sender_cancelled_all = true;
                    break;
                }
                if had_active {
                    cancelled_files_count = cancelled_files_count.saturating_add(1);
                }
                // Deterministic fence ACK so the sender can drain any stale progress ACKs cleanly
                if write_file_ack(stream, &mut cipher, SHARING_ERR_CANCELLED_BY_PC, bytes, "cancelled").is_err() {
                    break;
                }
            }
            OP_PING => {
                let sealed = cipher.encrypt_frame(OP_PONG, &payload);
                if let Some(s) = sealed {
                    if write_frame(stream, OP_ENC_FRAME, &s).is_err() {
                        break;
                    }
                }
            }
            _ => {
                log.push(format!("Unexpected opcode 0x{:02X} on transfer stream", op));
                break;
            }
        }
    }

    let interrupted_name = active_file.as_ref().map(|f| f.sanitized_name.clone());
    // Drop any incomplete file before exiting (deletes .part under user context only)
    if let Some(in_flight) = active_file.take() {
        drop_part_safely(in_flight.part, backend);
    }
    sharing.clear_active_file();

    let batch_incomplete = notified_start
        && (interrupted_name.is_some()
            || completed_count.saturating_add(cancelled_files_count) < last_batch_total as u32);
    if pc_cancelled_all
        || sender_cancelled_all
        || (notified_start && !batch_incomplete && completed_count == 0 && cancelled_files_count > 0)
    {
        if notified_start {
            let title = t(Str::NotifTransferCancelledTitle);
            let body = if completed_count > 0 {
                fmt1(Str::NotifTransferCancelledPartial, &completed_count.to_string())
            } else {
                t(Str::NotifTransferCancelledNone).to_string()
            };
            sharing.record_notification(title, &body);
            backend.notify_transfer_event(title, &body);
        }
    } else if batch_incomplete {
        let title = t(Str::NotifTransferInterruptedTitle);
        let body = if completed_count > 0 {
            fmt1(Str::NotifTransferInterruptedPartial, &completed_count.to_string())
        } else {
            let fname = interrupted_name.as_deref().unwrap_or("file");
            fmt1(Str::NotifTransferInterruptedOne, fname)
        };
        sharing.record_notification(title, &body);
        backend.notify_transfer_event(title, &body);
    } else if completed_count > 0 {
        let dir_disp = sharing.share_dir().to_string_lossy().to_string();
        let title = t(Str::NotifTransferCompleteTitle);
        let body = if completed_count == 1 {
            fmt1(Str::NotifTransferCompleteOne, &dir_disp)
        } else {
            fmt2(Str::NotifTransferCompleteMany, &completed_count.to_string(), &dir_disp)
        };
        sharing.record_notification(title, &body);
        backend.notify_transfer_event(title, &body);
    }
    on_notice(ServerNotice::TransferStateChanged);
    log.push(format!(
        "File transfer session closed from '{}' ({} saved)",
        peer_label, completed_count
    ));
}

/// Returns true when `ip` belongs to ANY local network interface on this host (loopback,
/// Wi-Fi, Ethernet, WSL2, Hyper-V, VPN, Docker), blocking multi-homed local self-pairing.
fn is_local_interface_ip(ip: std::net::IpAddr) -> bool {
    ip.is_loopback() || UdpSocket::bind((ip, 0)).is_ok()
}

fn truncate_utf8_bytes(s: &str, max_bytes: usize) -> &str {
    if s.len() <= max_bytes {
        return s;
    }
    let mut end = max_bytes;
    while end > 0 && !s.is_char_boundary(end) {
        end -= 1;
    }
    &s[..end]
}

fn parse_client_name(buf: &[u8]) -> Option<String> {
    if buf.is_empty() {
        return None;
    }
    // Support raw UTF-8 (Android WifiPcProto) and optional 1-byte length prefix
    let slice = if buf.len() > 1 && (buf[0] as usize) == buf.len() - 1 && buf[0] < 0x20 {
        &buf[1..]
    } else {
        buf
    };
    let raw = std::str::from_utf8(slice).ok()?;
    // Strip control chars and '|' to prevent log forging or IPC field injection
    let clean: String = raw
        .chars()
        .filter(|&c| !c.is_control() && c != '|')
        .take(64)
        .collect();
    let trimmed = clean.trim().to_string();
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed)
    }
}

/// Detects the primary outbound LAN IPv4 address without making external network calls.
pub fn local_lan_ip() -> String {
    if let Ok(s) = UdpSocket::bind("0.0.0.0:0") {
        if s.connect("192.0.2.1:80").is_ok() {
            if let Ok(addr) = s.local_addr() {
                return addr.ip().to_string();
            }
        }
    }
    "127.0.0.1".into()
}

/// Locale-independent parser for `ipconfig /all` output: matches any 6-octet hex MAC
/// (`AA-BB-CC-DD-EE-FF` or `AA:BB:CC:DD:EE:FF`) within the adapter block containing `lan_ip`.
#[cfg_attr(not(windows), allow(dead_code))]
pub(crate) fn parse_mac_from_ipconfig(text: &str, lan_ip: &str) -> Option<String> {
    let mut current_mac: Option<String> = None;
    for line in text.lines() {
        let trimmed = line.trim();
        if !line.starts_with(' ') && !line.starts_with('\t') && trimmed.ends_with(':') {
            current_mac = None;
            continue;
        }
        if let Some((_, rhs)) = trimmed.split_once(':') {
            let val = rhs.trim();
            if let Some(mac) = parse_strict_mac(val) {
                current_mac = Some(mac);
                continue;
            }
        }
        if contains_ip_token(trimmed, lan_ip) {
            if let Some(ref m) = current_mac {
                return Some(m.clone());
            }
        }
    }
    None
}

#[cfg_attr(not(windows), allow(dead_code))]
fn contains_ip_token(haystack: &str, ip: &str) -> bool {
    if ip.is_empty() {
        return false;
    }
    let bytes = haystack.as_bytes();
    let mut start = 0;
    while let Some(pos) = haystack[start..].find(ip) {
        let abs = start + pos;
        let before_ok = abs == 0
            || !matches!(
                bytes[abs - 1],
                b'0'..=b'9' | b'a'..=b'f' | b'A'..=b'F' | b'.' | b':'
            );
        let after = abs + ip.len();
        let after_ok = after == bytes.len()
            || !matches!(
                bytes[after],
                b'0'..=b'9' | b'a'..=b'f' | b'A'..=b'F' | b'.' | b':'
            );
        if before_ok && after_ok {
            return true;
        }
        start = abs + 1;
    }
    false
}

#[cfg_attr(not(windows), allow(dead_code))]
fn parse_strict_mac(candidate: &str) -> Option<String> {
    let bytes = candidate.as_bytes();
    if bytes.len() != 17 {
        return None;
    }
    let sep = bytes[2];
    if sep != b'-' && sep != b':' {
        return None;
    }
    for (i, &b) in bytes.iter().enumerate() {
        if i % 3 == 2 {
            if b != sep {
                return None;
            }
        } else if !b.is_ascii_hexdigit() {
            return None;
        }
    }
    let normalized = candidate.replace('-', ":").to_ascii_uppercase();
    if normalized == "00:00:00:00:00:00" {
        None
    } else {
        Some(normalized)
    }
}

/// Best-effort lookup of the LAN adapter's MAC address matching `lan_ip` (for Wake-on-LAN).
pub fn local_lan_mac(lan_ip: &str) -> Option<String> {
    #[cfg(windows)]
    {
        let mut cmd = std::process::Command::new("ipconfig");
        cmd.arg("/all");
        let (ok, stdout, _) = crate::process::run_bounded_stdout(
            cmd,
            256 * 1024,
            std::time::Duration::from_secs(3),
        )
        .ok()?;
        if !ok && stdout.is_empty() {
            return None;
        }
        let text = String::from_utf8_lossy(&stdout);
        parse_mac_from_ipconfig(&text, lan_ip)
    }
    #[cfg(target_os = "linux")]
    {
        let _ = lan_ip;
        let entries = std::fs::read_dir("/sys/class/net").ok()?;
        for entry in entries.flatten() {
            let name = entry.file_name().to_string_lossy().to_string();
            if name == "lo" || name.starts_with("docker") || name.starts_with("veth") {
                continue;
            }
            let oper = std::fs::read_to_string(entry.path().join("operstate")).unwrap_or_default();
            if oper.trim() != "up" {
                continue;
            }
            let addr = std::fs::read_to_string(entry.path().join("address")).unwrap_or_default();
            let mac = addr.trim().to_ascii_uppercase();
            if mac.len() == 17 && mac != "00:00:00:00:00:00" {
                return Some(mac);
            }
        }
        None
    }
    #[cfg(target_os = "macos")]
    {
        let cmd = std::process::Command::new("/sbin/ifconfig");
        let (ok, stdout, _) = crate::process::run_bounded_stdout(
            cmd,
            256 * 1024,
            std::time::Duration::from_secs(3),
        )
        .ok()?;
        if !ok {
            return None;
        }
        let text = String::from_utf8_lossy(&stdout);
        parse_mac_from_ifconfig(&text, lan_ip)
    }
    #[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
    {
        let _ = lan_ip;
        None
    }
}

/// Parses BSD/macOS `ifconfig` output to find the `ether` MAC address on the interface block
/// whose `inet <lan_ip>` matches `lan_ip`.
#[cfg(any(target_os = "macos", test))]
pub(crate) fn parse_mac_from_ifconfig(text: &str, lan_ip: &str) -> Option<String> {
    if lan_ip.is_empty() {
        return None;
    }
    let mut current_mac: Option<String> = None;
    let mut matched_ip = false;
    for line in text.lines() {
        let is_header = !line.starts_with(' ') && !line.starts_with('\t') && line.contains(':');
        if is_header {
            if matched_ip {
                if let Some(mac) = current_mac.take() {
                    return Some(mac);
                }
            }
            current_mac = None;
            matched_ip = false;
            continue;
        }
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("ether ") {
            if let Some(tok) = rest.split_whitespace().next() {
                if let Some(mac) = parse_strict_mac(tok) {
                    current_mac = Some(mac);
                }
            }
        } else if let Some(rest) = trimmed.strip_prefix("inet ") {
            if rest.split_whitespace().next() == Some(lan_ip) {
                matched_ip = true;
            }
        }
    }
    if matched_ip {
        current_mac
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn connected_clients_only_signals_empty_when_last_client_disconnects() {
        let mut cc = ConnectedClients::default();
        cc.register(1, "Pixel 8".into());
        cc.register(2, "Tablet".into());
        assert_eq!(cc.current_name().as_deref(), Some("Tablet"));

        let (remaining, became_empty) = cc.unregister(2);
        assert!(!became_empty);
        assert_eq!(remaining.as_deref(), Some("Pixel 8"));
        assert_eq!(cc.current_name().as_deref(), Some("Pixel 8"));

        let (remaining2, became_empty2) = cc.unregister(1);
        assert!(became_empty2);
        assert_eq!(remaining2, None);
        assert_eq!(cc.current_name(), None);
    }

    #[test]
    fn parse_mac_from_ipconfig_is_locale_independent() {
        let german = "\
Ethernet-Adapter Ethernet:

   Verbindungsspezifisches DNS-Suffix: home.arpa
   Physische Adresse . . . . . . . . : 11-22-33-44-55-66
   IPv4-Adresse  . . . . . . . . . . : 192.168.1.42(Bevorzugt)

Drahtlos-LAN-Adapter WLAN:

   Physische Adresse . . . . . . . . : AA-BB-CC-DD-EE-FF
   IPv4-Adresse  . . . . . . . . . . : 10.0.0.5(Bevorzugt)
";
        assert_eq!(
            parse_mac_from_ipconfig(german, "192.168.1.42").as_deref(),
            Some("11:22:33:44:55:66")
        );
        assert_eq!(
            parse_mac_from_ipconfig(german, "10.0.0.5").as_deref(),
            Some("AA:BB:CC:DD:EE:FF")
        );
        assert_eq!(parse_mac_from_ipconfig(german, "172.16.0.9"), None);
        // Ensure prefix substrings (e.g. 192.168.1.4 vs 192.168.1.42) do not falsely collide
        assert_eq!(parse_mac_from_ipconfig(german, "192.168.1.4"), None);
    }

    #[test]
    fn parse_mac_from_ifconfig_matches_interface_block() {
        let sample = "\
lo0: flags=8049<UP,LOOPBACK,RUNNING,MULTICAST> mtu 16384
\tinet 127.0.0.1 netmask 0xff000000
en0: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
\tether a4:83:e7:11:22:33
\tinet 192.168.1.55 netmask 0xffffff00 broadcast 192.168.1.255
en1: flags=8863<UP,BROADCAST,SMART,RUNNING,SIMPLEX,MULTICAST> mtu 1500
\tinet 10.0.0.12 netmask 0xffffff00 broadcast 10.0.0.255
\tether 11:22:33:44:55:66
";
        assert_eq!(
            parse_mac_from_ifconfig(sample, "192.168.1.55").as_deref(),
            Some("A4:83:E7:11:22:33")
        );
        assert_eq!(
            parse_mac_from_ifconfig(sample, "10.0.0.12").as_deref(),
            Some("11:22:33:44:55:66")
        );
        assert_eq!(parse_mac_from_ifconfig(sample, "127.0.0.1"), None);
    }

    #[test]
    fn encrypted_transfer_session_verifies_sha256_zero_byte_collision_and_pc_cancel() {
        struct MockBackend {
            dir: PathBuf,
        }
        impl InputBackend for MockBackend {
            fn inject(&self, _ev: &InputEvent) {}
            fn default_share_dir(&self) -> Option<PathBuf> {
                Some(self.dir.clone())
            }
        }

        let nonce = generate_nonce16();
        let test_dir = std::env::temp_dir().join(format!(
            "tvp_xfer_e2e_{:02x}{:02x}{:02x}{:02x}",
            nonce[0], nonce[1], nonce[2], nonce[3]
        ));
        let share_dir = test_dir.join("TVPower");
        let _ = std::fs::create_dir_all(&share_dir);

        let token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        std::fs::write(test_dir.join("tokens.txt"), format!("{}\n", token)).unwrap();
        let auth = Arc::new(AuthStore::new(test_dir.join("tokens.txt")));
        let backend: Arc<dyn InputBackend> = Arc::new(MockBackend {
            dir: share_dir.clone(),
        });
        let sharing = Arc::new(SharingController::new(
            test_dir.join("sharing.conf"),
            {
                let d = share_dir.clone();
                move || Some(d.clone())
            },
        ));
        let running = Arc::new(AtomicBool::new(true));
        let log = Arc::new(LogBuffer::new());
        let connected = Arc::new(Mutex::new(ConnectedClients::default()));
        let on_notice: NoticeCallback = Arc::new(|_| {});

        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();

        let c_nonce = [0x11u8; 16];
        let s_nonce = [0x22u8; 16];
        let server_cipher = SessionCipher::for_server(token, &c_nonce, &s_nonce);
        let mut client_cipher = SessionCipher::for_client(token, &c_nonce, &s_nonce);

        let s_running = running.clone();
        let s_auth = auth.clone();
        let s_backend = backend.clone();
        let s_sharing = sharing.clone();
        let s_connected = connected.clone();
        let s_log = log.clone();
        let s_notice = on_notice.clone();

        let srv_thread = thread::spawn(move || {
            let (mut sock, peer) = listener.accept().unwrap();
            let mut fr = FrameReader::new();
            fr.set_max_frame_len(MAX_AUTH_FRAME_LEN);
            handle_transfer_session(
                &mut sock,
                &mut fr,
                server_cipher,
                peer,
                &s_running,
                &s_auth,
                s_auth.revocation_gen(),
                &s_backend,
                &s_sharing,
                &s_connected,
                &s_log,
                &s_notice,
            );
        });

        let mut cli = TcpStream::connect(("127.0.0.1", port)).unwrap();
        cli.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let mut cli_reader = FrameReader::new();
        cli_reader.set_max_frame_len(MAX_AUTH_FRAME_LEN);

        let send_enc = |s: &mut TcpStream, c: &mut SessionCipher, op: u8, payload: &[u8]| {
            let sealed = c.encrypt_frame(op, payload).unwrap();
            write_frame(s, OP_ENC_FRAME, &sealed).unwrap();
        };
        let recv_enc = |s: &mut TcpStream, fr: &mut FrameReader, c: &mut SessionCipher| -> (u8, Vec<u8>) {
            let (raw_op, raw_p) = fr.next_frame(s).unwrap().unwrap();
            assert_eq!(raw_op, OP_ENC_FRAME);
            c.decrypt_frame(&raw_p).unwrap()
        };

        // 1. Send a 0-byte empty file
        let mut hdr0 = Vec::new();
        hdr0.extend_from_slice(&1u16.to_be_bytes());
        hdr0.extend_from_slice(&3u16.to_be_bytes());
        hdr0.extend_from_slice(&0u64.to_be_bytes());
        hdr0.extend_from_slice(&(9u16).to_be_bytes());
        hdr0.extend_from_slice(b"empty.txt");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_BEGIN, &hdr0);
        let (op, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(op, OP_FILE_ACK);
        assert_eq!(ack[0], SHARING_OK);
        let h0 = Sha256::new().finalize();
        send_enc(&mut cli, &mut client_cipher, OP_FILE_FINISH, &h0);
        let (op, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(op, OP_FILE_ACK);
        assert_eq!(ack[0], SHARING_OK);
        assert_eq!(&ack[9..], b"empty.txt");
        assert_eq!(std::fs::read(share_dir.join("empty.txt")).unwrap(), b"");

        // 2. Send a 96 KB multi-chunk binary file with SHA-256 verification
        let data: Vec<u8> = (0..(96 * 1024)).map(|i| ((i * 31) & 0xFF) as u8).collect();
        let mut hasher = Sha256::new();
        hasher.update(&data);
        let expected_hash = hasher.finalize();

        let mut hdr1 = Vec::new();
        hdr1.extend_from_slice(&2u16.to_be_bytes());
        hdr1.extend_from_slice(&3u16.to_be_bytes());
        hdr1.extend_from_slice(&(data.len() as u64).to_be_bytes());
        hdr1.extend_from_slice(&(10u16).to_be_bytes());
        hdr1.extend_from_slice(b"binary.bin");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_BEGIN, &hdr1);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        for chunk in data.chunks(32 * 1024) {
            send_enc(&mut cli, &mut client_cipher, OP_FILE_CHUNK, chunk);
        }
        send_enc(&mut cli, &mut client_cipher, OP_FILE_FINISH, &expected_hash);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        assert_eq!(&ack[9..], b"binary.bin");
        assert_eq!(std::fs::read(share_dir.join("binary.bin")).unwrap(), data);

        // 3. Bad SHA-256 must fail with SHARING_ERR_INTEGRITY and leave zero .part files
        let mut hdr_bad = Vec::new();
        hdr_bad.extend_from_slice(&3u16.to_be_bytes());
        hdr_bad.extend_from_slice(&3u16.to_be_bytes());
        hdr_bad.extend_from_slice(&5u64.to_be_bytes());
        hdr_bad.extend_from_slice(&7u16.to_be_bytes());
        hdr_bad.extend_from_slice(b"bad.txt");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_BEGIN, &hdr_bad);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        send_enc(&mut cli, &mut client_cipher, OP_FILE_CHUNK, b"hello");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_FINISH, &[0xAA; 32]);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_ERR_INTEGRITY);
        assert!(!share_dir.join("bad.txt").exists());

        // 4. PC-side Cancel Current File mid-stream aborts with SHARING_ERR_CANCELLED_BY_PC,
        //    and trailing pipelined OP_FILE_CHUNK + OP_FILE_FINISH MUST be silently absorbed
        //    without desyncing the next file!
        let mut hdr_cancel = Vec::new();
        hdr_cancel.extend_from_slice(&1u16.to_be_bytes());
        hdr_cancel.extend_from_slice(&2u16.to_be_bytes());
        hdr_cancel.extend_from_slice(&1024u64.to_be_bytes());
        hdr_cancel.extend_from_slice(&10u16.to_be_bytes());
        hdr_cancel.extend_from_slice(b"cancel.bin");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_BEGIN, &hdr_cancel);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        sharing.cancel_current();
        send_enc(&mut cli, &mut client_cipher, OP_FILE_CHUNK, &[1u8; 64]);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_ERR_CANCELLED_BY_PC);
        // Simulate pipelined trailing chunk + finish already on the wire before client read the cancel ACK
        send_enc(&mut cli, &mut client_cipher, OP_FILE_CHUNK, &[2u8; 64]);
        send_enc(&mut cli, &mut client_cipher, OP_FILE_FINISH, &[0u8; 32]);
        // OP_PING/OP_PONG barrier proves zero spurious "No active file" ACK was emitted!
        send_enc(&mut cli, &mut client_cipher, OP_PING, b"sync");
        let (op, pong) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(op, OP_PONG);
        assert_eq!(pong, b"sync");

        // 5. Malformed checksum length (16 bytes instead of 0 or 32) rejected with SHARING_ERR_INVALID
        let mut hdr_mal = Vec::new();
        hdr_mal.extend_from_slice(&1u16.to_be_bytes());
        hdr_mal.extend_from_slice(&1u16.to_be_bytes());
        hdr_mal.extend_from_slice(&3u64.to_be_bytes());
        hdr_mal.extend_from_slice(&7u16.to_be_bytes());
        hdr_mal.extend_from_slice(b"mal.txt");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_BEGIN, &hdr_mal);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        send_enc(&mut cli, &mut client_cipher, OP_FILE_CHUNK, b"abc");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_FINISH, &[0xBB; 16]);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_ERR_INVALID);
        assert!(!share_dir.join("mal.txt").exists());

        // 6. Client-side OP_FILE_CANCEL(0) returns deterministic fence ACK and allows next file cleanly
        let mut hdr_cc = Vec::new();
        hdr_cc.extend_from_slice(&1u16.to_be_bytes());
        hdr_cc.extend_from_slice(&2u16.to_be_bytes());
        hdr_cc.extend_from_slice(&1024u64.to_be_bytes());
        hdr_cc.extend_from_slice(&(b"skip_me.bin".len() as u16).to_be_bytes());
        hdr_cc.extend_from_slice(b"skip_me.bin");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_BEGIN, &hdr_cc);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        send_enc(&mut cli, &mut client_cipher, OP_FILE_CHUNK, &[7u8; 32]);
        send_enc(&mut cli, &mut client_cipher, OP_FILE_CANCEL, &[0u8]);
        let (op, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(op, OP_FILE_ACK);
        assert_eq!(ack[0], SHARING_ERR_CANCELLED_BY_PC);
        // Follow immediately with a valid file to verify stream alignment
        let mut hdr_after = Vec::new();
        hdr_after.extend_from_slice(&2u16.to_be_bytes());
        hdr_after.extend_from_slice(&2u16.to_be_bytes());
        hdr_after.extend_from_slice(&2u64.to_be_bytes());
        hdr_after.extend_from_slice(&6u16.to_be_bytes());
        hdr_after.extend_from_slice(b"ok.txt");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_BEGIN, &hdr_after);
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        send_enc(&mut cli, &mut client_cipher, OP_FILE_CHUNK, b"ok");
        let mut h_ok = Sha256::new();
        h_ok.update(b"ok");
        send_enc(&mut cli, &mut client_cipher, OP_FILE_FINISH, &h_ok.finalize());
        let (_, ack) = recv_enc(&mut cli, &mut cli_reader, &mut client_cipher);
        assert_eq!(ack[0], SHARING_OK);
        assert_eq!(std::fs::read(share_dir.join("ok.txt")).unwrap(), b"ok");

        // 7. Concurrent second transfer session receives SHARING_ERR_BUSY cleanly (no RST race)
        let listener2 = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port2 = listener2.local_addr().unwrap().port();
        let s_cipher2 = SessionCipher::for_server(token, &c_nonce, &s_nonce);
        let mut c_cipher2 = SessionCipher::for_client(token, &c_nonce, &s_nonce);
        let r2 = running.clone();
        let a2 = auth.clone();
        let b2 = backend.clone();
        let sh2 = sharing.clone();
        let cc2 = connected.clone();
        let l2 = log.clone();
        let n2 = on_notice.clone();
        let busy_srv = thread::spawn(move || {
            let (mut sock, peer) = listener2.accept().unwrap();
            let mut fr = FrameReader::new();
            fr.set_max_frame_len(MAX_AUTH_FRAME_LEN);
            handle_transfer_session(
                &mut sock,
                &mut fr,
                s_cipher2,
                peer,
                &r2,
                &a2,
                a2.revocation_gen(),
                &b2,
                &sh2,
                &cc2,
                &l2,
                &n2,
            );
        });
        let mut cli2 = TcpStream::connect(("127.0.0.1", port2)).unwrap();
        cli2.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let mut cli2_reader = FrameReader::new();
        cli2_reader.set_max_frame_len(MAX_AUTH_FRAME_LEN);
        send_enc(&mut cli2, &mut c_cipher2, OP_FILE_BEGIN, &hdr_after);
        let (op2, ack2) = recv_enc(&mut cli2, &mut cli2_reader, &mut c_cipher2);
        assert_eq!(op2, OP_FILE_ACK);
        assert_eq!(ack2[0], SHARING_ERR_BUSY);
        drop(cli2);
        busy_srv.join().unwrap();

        drop(cli);
        srv_thread.join().unwrap();
        // Verify notification relay recorded completion
        assert!(sharing.latest_notification().0 > 0);
        assert_eq!(cleanup_orphan_part_files(&share_dir), 0);
        let _ = std::fs::remove_dir_all(&test_dir);
    }

    #[test]
    fn abrupt_disconnect_mid_transfer_cleans_part_and_notifies_interrupted() {
        let test_dir = std::env::temp_dir().join(format!(
            "tvpower_e2e_drop_{}_{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        let share_dir = test_dir.join("share");
        std::fs::create_dir_all(&share_dir).unwrap();

        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();

        struct DropBackend(PathBuf);
        impl InputBackend for DropBackend {
            fn inject(&self, _ev: &InputEvent) {}
            fn default_share_dir(&self) -> Option<PathBuf> {
                Some(self.0.clone())
            }
        }

        let auth = Arc::new(AuthStore::new(test_dir.join("tokens.txt")));
        let log = Arc::new(LogBuffer::new());
        let running = Arc::new(AtomicBool::new(true));
        let connected = Arc::new(Mutex::new(ConnectedClients::default()));
        let share_dir_clone = share_dir.clone();
        let sharing = Arc::new(SharingController::new(
            test_dir.join("sharing.conf"),
            move || Some(share_dir_clone.clone()),
        ));
        let backend: Arc<dyn InputBackend> = Arc::new(DropBackend(share_dir.clone()));
        let on_notice: NoticeCallback = Arc::new(|_| {});

        let token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        let c_nonce = [0x21u8; 16];
        let s_nonce = [0x32u8; 16];
        let server_cipher = SessionCipher::for_server(token, &c_nonce, &s_nonce);
        let mut client_cipher = SessionCipher::for_client(token, &c_nonce, &s_nonce);

        let srv_running = running.clone();
        let srv_auth = auth.clone();
        let srv_backend = backend.clone();
        let srv_sharing = sharing.clone();
        let srv_conn = connected.clone();
        let srv_log = log.clone();
        let srv_notice = on_notice.clone();
        let srv_thread = thread::spawn(move || {
            let (mut sock, peer) = listener.accept().unwrap();
            let mut fr = FrameReader::new();
            fr.set_max_frame_len(MAX_AUTH_FRAME_LEN);
            handle_transfer_session(
                &mut sock,
                &mut fr,
                server_cipher,
                peer,
                &srv_running,
                &srv_auth,
                srv_auth.revocation_gen(),
                &srv_backend,
                &srv_sharing,
                &srv_conn,
                &srv_log,
                &srv_notice,
            );
        });

        let mut cli = TcpStream::connect(("127.0.0.1", port)).unwrap();
        cli.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let mut cli_reader = FrameReader::new();
        cli_reader.set_max_frame_len(MAX_AUTH_FRAME_LEN);

        // Start a 1 MB file, send only 1 KB, then drop the socket abruptly (simulating phone reboot)
        let mut hdr = Vec::new();
        hdr.extend_from_slice(&1u16.to_be_bytes());
        hdr.extend_from_slice(&1u16.to_be_bytes());
        hdr.extend_from_slice(&(1024 * 1024u64).to_be_bytes());
        hdr.extend_from_slice(&11u16.to_be_bytes());
        hdr.extend_from_slice(b"bigfile.apk");
        let sealed_begin = client_cipher.encrypt_frame(OP_FILE_BEGIN, &hdr).unwrap();
        write_frame(&mut cli, OP_ENC_FRAME, &sealed_begin).unwrap();
        let (raw_op, raw_p) = cli_reader.next_frame(&mut cli).unwrap().unwrap();
        assert_eq!(raw_op, OP_ENC_FRAME);
        let (op, ack) = client_cipher.decrypt_frame(&raw_p).unwrap();
        assert_eq!(op, OP_FILE_ACK);
        assert_eq!(ack[0], SHARING_OK);

        let sealed_chunk = client_cipher.encrypt_frame(OP_FILE_CHUNK, &[0x42u8; 1024]).unwrap();
        write_frame(&mut cli, OP_ENC_FRAME, &sealed_chunk).unwrap();
        drop(cli);

        srv_thread.join().unwrap();

        assert!(!sharing.snapshot().active);
        assert!(!share_dir.join("bigfile.apk").exists());
        assert_eq!(cleanup_orphan_part_files(&share_dir), 0);
        let (seq, title, body) = sharing.latest_notification();
        assert!(seq >= 2);
        assert_eq!(title, t(Str::NotifTransferInterruptedTitle));
        assert!(body.contains("bigfile.apk"));
        // Verify transfer session slot was released so a new transfer can start immediately
        assert!(sharing.try_begin_transfer_session().is_some());

        let _ = std::fs::remove_dir_all(&test_dir);
    }
}
