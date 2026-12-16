//! Core multi-threaded LAN server:
//! - UDP 47890: LAN auto-discovery responder
//! - TCP 47891: PIN pairing, token auth, and reliable click/key/shortcut/text frames (TCP_NODELAY)
//! - UDP 47892: Sub-millisecond authenticated mouse motion & scroll datagrams

use crate::auth::{generate_udp_key, AuthStore};
use crate::protocol::{
    decode_input_event, format_discovery_reply, parse_udp_motion, read_frame, write_frame,
    InputEvent, DISCOVERY_MAGIC, DISCOVERY_PORT, OP_AUTH, OP_AUTH_ERR, OP_AUTH_OK, OP_LED_STATE,
    OP_PAIR_CHALLENGE, OP_PAIR_OK, OP_PAIR_REQ, OP_PAIR_VERIFY, OP_PING, OP_PONG, TCP_PORT,
    UDP_PACKET_LEN, UDP_PORT,
};
use std::collections::{HashMap, VecDeque};
use std::net::{SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub trait InputBackend: Send + Sync + 'static {
    fn inject(&self, ev: &InputEvent);
    /// Returns live host keyboard LED bitmask (0x01 NumLock, 0x02 CapsLock, 0x04 ScrollLock).
    fn lock_led_mask(&self) -> Option<u8> {
        None
    }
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
            entries: Mutex::new(VecDeque::with_capacity(256)),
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
        let mut guard = self.entries.lock().unwrap();
        if guard.len() >= self.max_entries {
            guard.pop_front();
        }
        guard.push_back(line);
    }

    pub fn dump_crlf(&self) -> String {
        let guard = self.entries.lock().unwrap();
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
        self.entries.lock().unwrap().iter().cloned().collect()
    }

    pub fn clear(&self) {
        self.entries.lock().unwrap().clear();
    }
}

struct UdpSession {
    last_seq: u32,
    logged_first_packet: bool,
}

pub struct ServerHandle {
    running: Arc<AtomicBool>,
    #[allow(dead_code)]
    pub auth: Arc<AuthStore>,
    #[allow(dead_code)]
    pub log: Arc<LogBuffer>,
    connected_client: Arc<Mutex<Option<String>>>,
    threads: Mutex<Vec<JoinHandle<()>>>,
}

impl ServerHandle {
    pub fn stop(&self) {
        if !self.running.swap(false, Ordering::SeqCst) {
            return;
        }
        self.log.push("Server stopping — releasing network ports...");
        let handles: Vec<JoinHandle<()>> = {
            let mut g = self.threads.lock().unwrap();
            std::mem::take(&mut *g)
        };
        for h in handles {
            let _ = h.join();
        }
        self.log.push("Server stopped.");
    }

    pub fn connected_name(&self) -> Option<String> {
        self.connected_client.lock().unwrap().clone()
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
    let sessions: Arc<Mutex<HashMap<[u8; 8], UdpSession>>> = Arc::new(Mutex::new(HashMap::new()));
    let connected_client: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    let mut threads = Vec::new();

    // Bind TCP first so we fail fast if another instance (e.g. Windows Service) owns the port
    let tcp_listener = TcpListener::bind(("0.0.0.0", TCP_PORT))?;
    tcp_listener.set_nonblocking(true)?;

    // Bind UDP motion receiver
    let udp_motion = UdpSocket::bind(("0.0.0.0", UDP_PORT))?;
    udp_motion.set_read_timeout(Some(Duration::from_millis(200)))?;

    // Bind UDP discovery responder (best-effort if another discovery responder holds port)
    let udp_disc = UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT)).ok();
    if let Some(ref s) = udp_disc {
        let _ = s.set_read_timeout(Some(Duration::from_millis(200)));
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

    // 1. Discovery responder thread
    if let Some(disc_sock) = udp_disc {
        let running_d = running.clone();
        let log_d = log.clone();
        let reply_str = format_discovery_reply(&hostname, os_name, lan_mac.as_deref());
        let h = thread::Builder::new()
            .name("tvp-discover".into())
            .spawn(move || {
                let mut buf = [0u8; 256];
                while running_d.load(Ordering::Relaxed) {
                    if let Ok((n, src)) = disc_sock.recv_from(&mut buf) {
                        if let Ok(msg) = std::str::from_utf8(&buf[..n]) {
                            if msg.trim() == DISCOVERY_MAGIC {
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
        let h = thread::Builder::new()
            .name("tvp-udp-motion".into())
            .spawn(move || {
                let mut buf = [0u8; 64];
                while running_u.load(Ordering::Relaxed) {
                    let (n, src) = match udp_motion.recv_from(&mut buf) {
                        Ok(r) => r,
                        Err(_) => continue,
                    };
                    if n != UDP_PACKET_LEN {
                        continue;
                    }
                    let Some(pkt) = parse_udp_motion(&buf[..n]) else {
                        continue;
                    };
                    let mut first_pkt = false;
                    let accept = {
                        let mut guard = sessions_u.lock().unwrap();
                        if let Some(sess) = guard.get_mut(&pkt.udp_key) {
                            let diff = pkt.seq.wrapping_sub(sess.last_seq);
                            if diff > 0 && diff < 0x8000_0000 {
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
                }
            })?;
        threads.push(h);
    }

    // 3. TCP accept loop
    {
        let running_t = running.clone();
        let auth_t = auth.clone();
        let backend_t = backend.clone();
        let sessions_t = sessions.clone();
        let connected_t = connected_client.clone();
        let log_t = log.clone();
        let notice_t = on_notice.clone();
        let h = thread::Builder::new()
            .name("tvp-tcp-accept".into())
            .spawn(move || {
                while running_t.load(Ordering::Relaxed) {
                    match tcp_listener.accept() {
                        Ok((stream, addr)) => {
                            log_t.push(format!("TCP connection from {}", addr));
                            let r = running_t.clone();
                            let a = auth_t.clone();
                            let b = backend_t.clone();
                            let s = sessions_t.clone();
                            let c = connected_t.clone();
                            let l = log_t.clone();
                            let n = notice_t.clone();
                            let _ = thread::Builder::new()
                                .name(format!("tvp-client-{}", addr.port()))
                                .spawn(move || handle_tcp_client(stream, addr, r, a, b, s, c, l, n));
                        }
                        Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(15));
                        }
                        Err(_) => {
                            thread::sleep(Duration::from_millis(50));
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
        connected_client,
        threads: Mutex::new(threads),
    })
}

#[allow(clippy::too_many_arguments)]
fn handle_tcp_client(
    mut stream: TcpStream,
    addr: SocketAddr,
    running: Arc<AtomicBool>,
    auth: Arc<AuthStore>,
    backend: Arc<dyn InputBackend>,
    sessions: Arc<Mutex<HashMap<[u8; 8], UdpSession>>>,
    connected_client: Arc<Mutex<Option<String>>>,
    log: Arc<LogBuffer>,
    on_notice: NoticeCallback,
) {
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_millis(200)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));

    let mut authenticated = false;
    let mut active_udp_key: Option<[u8; 8]> = None;
    let mut client_name = addr.ip().to_string();
    let mut last_led_mask: Option<u8> = None;

    let push_leds_if_changed = |stream: &mut TcpStream,
                                backend: &Arc<dyn InputBackend>,
                                last: &mut Option<u8>|
     -> bool {
        if let Some(mask) = backend.lock_led_mask() {
            if *last != Some(mask) {
                *last = Some(mask);
                if write_frame(stream, OP_LED_STATE, &[mask]).is_err() {
                    return false;
                }
            }
        }
        true
    };

    while running.load(Ordering::Relaxed) {
        let (op, payload) = match read_frame(&mut stream) {
            Ok(f) => f,
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut =>
            {
                if authenticated && !push_leds_if_changed(&mut stream, &backend, &mut last_led_mask)
                {
                    break;
                }
                continue;
            }
            Err(_) => break,
        };

        if !authenticated {
            match op {
                OP_PAIR_REQ => {
                    if let Some(name) = parse_client_name(&payload) {
                        client_name = name;
                    }
                    let pin = auth.issue_pin();
                    log.push(format!(
                        "Pairing requested by '{}' ({}) — PIN {} issued",
                        client_name,
                        addr.ip(),
                        pin
                    ));
                    on_notice(ServerNotice::PairingPin {
                        pin,
                        client_name: client_name.clone(),
                    });
                    if write_frame(&mut stream, OP_PAIR_CHALLENGE, &[]).is_err() {
                        break;
                    }
                }
                OP_PAIR_VERIFY => {
                    if payload.len() < 6 {
                        log.push(format!("Pairing rejected from {}: short PIN", addr.ip()));
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Invalid PIN format");
                        continue;
                    }
                    let pin_str = std::str::from_utf8(&payload[..6]).unwrap_or("");
                    if payload.len() > 6 {
                        if let Some(name) = parse_client_name(&payload[6..]) {
                            client_name = name;
                        }
                    }
                    if let Some(token) = auth.verify_pin_and_issue_token(pin_str) {
                        let udp_key = generate_udp_key();
                        sessions.lock().unwrap().insert(
                            udp_key,
                            UdpSession {
                                last_seq: 0,
                                logged_first_packet: false,
                            },
                        );
                        active_udp_key = Some(udp_key);
                        authenticated = true;
                        *connected_client.lock().unwrap() = Some(client_name.clone());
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
                        if !push_leds_if_changed(&mut stream, &backend, &mut last_led_mask) {
                            break;
                        }
                    } else {
                        log.push(format!("Pairing failed from {}: wrong or expired PIN", addr.ip()));
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Incorrect or expired PIN");
                    }
                }
                OP_AUTH => {
                    let token = std::str::from_utf8(&payload).unwrap_or("").trim();
                    if auth.is_valid_token(token) {
                        let udp_key = generate_udp_key();
                        sessions.lock().unwrap().insert(
                            udp_key,
                            UdpSession {
                                last_seq: 0,
                                logged_first_packet: false,
                            },
                        );
                        active_udp_key = Some(udp_key);
                        authenticated = true;
                        *connected_client.lock().unwrap() = Some(client_name.clone());
                        log.push(format!("Authenticated via token: {}", addr.ip()));
                        on_notice(ServerNotice::ClientConnected {
                            client_name: client_name.clone(),
                        });
                        if write_frame(&mut stream, OP_AUTH_OK, &udp_key).is_err() {
                            break;
                        }
                        if !push_leds_if_changed(&mut stream, &backend, &mut last_led_mask) {
                            break;
                        }
                    } else {
                        log.push(format!("Token rejected from {} (needs re-pairing)", addr.ip()));
                        let _ = write_frame(&mut stream, OP_AUTH_ERR, b"Re-pairing required");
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
            let _ = write_frame(&mut stream, OP_PONG, &payload);
            continue;
        }

        if let Some(ev) = decode_input_event(op, &payload) {
            let is_lock_key = matches!(
                ev,
                InputEvent::KeyTap { hid_code: 0x39 | 0x47 | 0x53, .. }
            );
            if let InputEvent::SystemAction { action } = ev {
                log.push(format!("System action 0x{:02X} requested by '{}'", action, client_name));
            }
            backend.inject(&ev);
            if is_lock_key {
                thread::sleep(Duration::from_millis(20));
                if !push_leds_if_changed(&mut stream, &backend, &mut last_led_mask) {
                    break;
                }
            }
        }
    }

    if let Some(key) = active_udp_key {
        sessions.lock().unwrap().remove(&key);
    }
    if authenticated {
        backend.inject(&InputEvent::ReleaseAll);
        *connected_client.lock().unwrap() = None;
        log.push(format!("Disconnected: '{}' ({})", client_name, addr.ip()));
        on_notice(ServerNotice::ClientDisconnected);
    } else {
        log.push(format!("TCP closed (unauthenticated): {}", addr));
    }
}

fn parse_client_name(buf: &[u8]) -> Option<String> {
    if buf.is_empty() {
        return None;
    }
    // Support raw UTF-8 (Android WifiPcProto) and optional 1-byte length prefix
    let slice = if buf.len() > 1 && (buf[0] as usize) == buf.len() - 1 && buf[0] < 0x20 {
        &buf[1..]
    } else {
        &buf[..buf.len().min(64)]
    };
    String::from_utf8(slice.to_vec())
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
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
        let mut current_mac: Option<String> = None;
        for line in text.lines() {
            let trimmed = line.trim();
            if !line.starts_with(' ') && trimmed.ends_with(':') {
                current_mac = None;
                continue;
            }
            if trimmed.contains("Physical Address") {
                if let Some((_, rhs)) = trimmed.split_once(':') {
                    let raw = rhs.trim().replace('-', ":").to_uppercase();
                    if raw.len() == 17 && raw.split(':').count() == 6 {
                        current_mac = Some(raw);
                    }
                }
            } else if trimmed.contains(lan_ip) {
                if let Some(ref m) = current_mac {
                    return Some(m.clone());
                }
            }
        }
        None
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
            let mac = addr.trim().to_uppercase();
            if mac.len() == 17 && mac != "00:00:00:00:00:00" {
                return Some(mac);
            }
        }
        None
    }
    #[cfg(not(any(windows, target_os = "linux")))]
    {
        let _ = lan_ip;
        None
    }
}
