//! Core multi-threaded LAN server:
//! - UDP 47890: LAN auto-discovery responder
//! - TCP 47891: PIN pairing, token auth, and reliable click/key/shortcut/text frames (TCP_NODELAY)
//! - UDP 47892: Sub-millisecond authenticated mouse motion & scroll datagrams

use crate::apps::{encode_apps_json, AppCatalog};
use crate::auth::{constant_time_eq, generate_nonce16, generate_udp_key, AuthStore, PairDenied};
use crate::crypto::{compute_udp_tag, zeroize_bytes, SessionCipher};
use crate::protocol::{
    decode_gamepad_report, decode_input_event, format_discovery_reply, parse_udp_gamepad,
    parse_udp_motion, write_frame, FrameReader, GamepadReport, InputEvent, CAP_APP_LAUNCHER,
    CAP_ENCRYPTED, CAP_KEY_HOLD, CAP_KEY_REPEAT, DISCOVERY_MAGIC, DISCOVERY_PORT,
    GAMEPAD_STATUS_DRIVER_MISSING, GAMEPAD_STATUS_NATIVE_ACTIVE, OP_APP_ICON_CHUNK,
    OP_APP_LIST_CHUNK, OP_AUDIO_STATE, OP_AUTH, OP_AUTH_CHALLENGE, OP_AUTH_ERR, OP_AUTH_INIT,
    OP_AUTH_OK, OP_AUTH_PROOF, OP_ENC_FRAME, OP_GAMEPAD_ENABLE, OP_GAMEPAD_STATE,
    OP_GAMEPAD_STATUS, OP_GET_APP_ICON, OP_GET_AUDIO, OP_GET_NOW_PLAYING, OP_LAUNCH_APP,
    OP_LAUNCH_RESULT, OP_LED_STATE, OP_LIST_APPS, OP_NOW_PLAYING_STATE, OP_PAIR_CHALLENGE,
    OP_PAIR_OK, OP_PAIR_REQ, OP_PAIR_VERIFY, OP_PING, OP_PONG, OP_SET_AUDIO_DEVICE,
    OP_SET_AUDIO_VOLUME, TCP_PORT, UDP_AUTH_GAMEPAD_PACKET_LEN, UDP_AUTH_PACKET_LEN,
    UDP_GAMEPAD_PACKET_LEN, UDP_PACKET_LEN, UDP_PORT,
};
use std::collections::{HashMap, VecDeque};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const MAX_CONCURRENT_TCP_CLIENTS: usize = 8;
const UNAUTH_IDLE_TIMEOUT: Duration = Duration::from_secs(20);
const PAIRING_IDLE_TIMEOUT: Duration = Duration::from_secs(130);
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
}

#[derive(Debug, Clone)]
pub enum ServerNotice {
    PairingPin { pin: String, client_name: String },
    ClientConnected { client_name: String },
    ClientDisconnected,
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

    pub fn lines(&self) -> Vec<String> {
        self.entries
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .cloned()
            .collect()
    }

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

    pub fn connected_name(&self) -> Option<String> {
        self.connected_clients
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .current_name()
    }
}

pub fn start_server(
    auth: Arc<AuthStore>,
    backend: Arc<dyn InputBackend>,
    hostname: String,
    os_name: &'static str,
    log: Arc<LogBuffer>,
    on_notice: NoticeCallback,
) -> std::io::Result<ServerHandle> {
    let running = Arc::new(AtomicBool::new(true));
    let active_clients = Arc::new(AtomicUsize::new(0));
    let next_client_id = Arc::new(AtomicU64::new(1));
    let gamepad_refcount = Arc::new(AtomicUsize::new(0));
    let sessions: Arc<Mutex<HashMap<[u8; 8], UdpSession>>> = Arc::new(Mutex::new(HashMap::new()));
    let connected_clients: Arc<Mutex<ConnectedClients>> =
        Arc::new(Mutex::new(ConnectedClients::default()));
    let client_threads: Arc<Mutex<Vec<JoinHandle<()>>>> = Arc::new(Mutex::new(Vec::new()));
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
                                log_d.push(format!("Discovery probe from {} -> replied", src.ip()));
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
                                        client_id, stream, addr, r, a, b, s, c, l, n, cat, gp_rc,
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
    gamepad_refcount: Arc<AtomicUsize>,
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
            Ok(Some(f)) => f,
            Ok(None) => {
                if authenticated {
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
                        auth_gen = auth.revocation_gen();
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
                    if auth_init_seen || payload.len() != 16 {
                        thread::sleep(FAILED_AUTH_DELAY);
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Invalid auth challenge request");
                        break;
                    }
                    auth_init_seen = true;
                    let mut client_nonce = [0u8; 16];
                    client_nonce.copy_from_slice(&payload);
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
                    if let Some(matched_token) =
                        auth.verify_auth_proof(&client_nonce, &server_nonce, &payload)
                    {
                        auth.mark_token_v2(&matched_token);
                        let cipher = SessionCipher::for_server(
                            &matched_token,
                            &client_nonce,
                            &server_nonce,
                        );
                        let udp_key = generate_udp_key();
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
                        auth_gen = auth.revocation_gen();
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
                        auth_gen = auth.revocation_gen();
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
            let status = if enable {
                let st = backend.set_gamepad_enabled(true);
                if st == GAMEPAD_STATUS_NATIVE_ACTIVE && !client_gamepad_enabled {
                    client_gamepad_enabled = true;
                    gamepad_refcount.fetch_add(1, Ordering::AcqRel);
                }
                st
            } else {
                if client_gamepad_enabled {
                    client_gamepad_enabled = false;
                    if gamepad_refcount.fetch_sub(1, Ordering::AcqRel) == 1 {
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

    if client_gamepad_enabled && gamepad_refcount.fetch_sub(1, Ordering::AcqRel) == 1 {
        let _ = backend.set_gamepad_enabled(false);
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
        if !lan_ip.is_empty() && trimmed.contains(lan_ip) {
            if let Some(ref m) = current_mac {
                return Some(m.clone());
            }
        }
    }
    None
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
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let out = std::process::Command::new("ipconfig")
            .creation_flags(CREATE_NO_WINDOW)
            .arg("/all")
            .output()
            .ok()?;
        let text = String::from_utf8_lossy(&out.stdout);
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
        let out = std::process::Command::new("/sbin/ifconfig").output().ok()?;
        if !out.status.success() {
            return None;
        }
        let text = String::from_utf8_lossy(&out.stdout);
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
}
