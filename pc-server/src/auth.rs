//! 6-digit PIN pairing and persistent token storage (zero external crates).
//! Hardened against PIN brute-forcing (5-attempt invalidation + 30s cooldown),
//! timing side channels (constant-time comparisons), and weak token permissions.

use std::collections::{HashMap, HashSet};
use std::fs;
use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const PIN_TTL: Duration = Duration::from_secs(120);
const MAX_PIN_ATTEMPTS: u8 = 5;
const PIN_LOCKOUT_DURATION: Duration = Duration::from_secs(30);
const PER_IP_NEW_PIN_COOLDOWN: Duration = Duration::from_secs(30);
#[allow(dead_code)]
const DECLINE_BLOCK_DURATION: Duration = Duration::from_secs(15 * 60);
const MAX_TRACKED_IPS: usize = 32;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairDenied {
    Locked,
    Blocked(Duration),
    Cooldown(Duration),
}

struct PendingPin {
    pin: String,
    expires_at: Instant,
    failed_attempts: u8,
    requester_ip: Option<IpAddr>,
}

#[derive(Default)]
struct PinState {
    pending: Option<PendingPin>,
    locked_until: Option<Instant>,
}

struct IpPairLimit {
    last_new_pin_at: Option<Instant>,
    blocked_until: Option<Instant>,
}

const MAX_PAIRED_TOKENS: usize = 32;

fn token_v2_id(token: &str) -> String {
    let digest = crate::crypto::sha256(token.as_bytes());
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(32);
    for b in &digest[..16] {
        s.push(HEX[(b >> 4) as usize] as char);
        s.push(HEX[(b & 0x0F) as usize] as char);
    }
    s
}

pub struct AuthStore {
    tokens_path: PathBuf,
    v2_pins_path: PathBuf,
    tokens: Mutex<HashSet<String>>,
    v2_tokens: Mutex<HashSet<String>>,
    pin_state: Mutex<PinState>,
    ip_limits: Mutex<HashMap<IpAddr, IpPairLimit>>,
    pairing_locked: AtomicBool,
    revocation_gen: AtomicU64,
}

impl AuthStore {
    pub fn new(tokens_path: PathBuf) -> Self {
        let mut set = HashSet::new();
        if Self::is_safe_path(&tokens_path) {
            if let Ok(contents) = fs::read_to_string(&tokens_path) {
                for line in contents.lines() {
                    let t = line.trim();
                    if t.len() == 64 && t.bytes().all(|b| b.is_ascii_hexdigit()) && set.len() < MAX_PAIRED_TOKENS {
                        set.insert(t.to_string());
                    }
                }
            }
        }
        let v2_pins_path = tokens_path.with_file_name("tokens_v2.txt");
        let mut v2_set = HashSet::new();
        if Self::is_safe_path(&v2_pins_path) {
            if let Ok(contents) = fs::read_to_string(&v2_pins_path) {
                for line in contents.lines() {
                    let h = line.trim();
                    if h.len() == 32
                        && h.bytes().all(|b| b.is_ascii_hexdigit())
                        && v2_set.len() < MAX_PAIRED_TOKENS
                    {
                        v2_set.insert(h.to_string());
                    }
                }
            }
        }
        Self {
            tokens_path,
            v2_pins_path,
            tokens: Mutex::new(set),
            v2_tokens: Mutex::new(v2_set),
            pin_state: Mutex::new(PinState::default()),
            ip_limits: Mutex::new(HashMap::new()),
            pairing_locked: AtomicBool::new(false),
            revocation_gen: AtomicU64::new(0),
        }
    }

    pub fn revocation_gen(&self) -> u64 {
        self.revocation_gen.load(Ordering::Acquire)
    }

    /// Returns a sibling config file path stored in the same directory as `tokens.txt`.
    pub fn sibling_path(&self, file_name: &str) -> PathBuf {
        self.tokens_path.with_file_name(file_name)
    }

    #[allow(dead_code)]
    pub fn is_pairing_locked(&self) -> bool {
        self.pairing_locked.load(Ordering::Acquire)
    }

    #[allow(dead_code)]
    pub fn set_pairing_locked(&self, locked: bool) {
        self.pairing_locked.store(locked, Ordering::Release);
        if locked {
            let mut guard = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
            guard.pending = None;
        }
    }

    /// Issues (or reuses an unexpired) 6-digit pairing PIN unless pairing is locked, the requester
    /// IP was declined, or a cooldown is active. Returns `Ok((pin, is_new_pin))`.
    /// Lock ordering invariant: always lock `pin_state` before `ip_limits`.
    pub fn try_issue_pin_for_ip(&self, ip: IpAddr) -> Result<(String, bool), PairDenied> {
        if self.pairing_locked.load(Ordering::Acquire) && self.paired_count() > 0 {
            return Err(PairDenied::Locked);
        }
        let now = Instant::now();
        let mut guard = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
        let mut limits = self.ip_limits.lock().unwrap_or_else(|e| e.into_inner());

        if let Some(entry) = limits.get(&ip) {
            if let Some(until) = entry.blocked_until {
                if now < until {
                    return Err(PairDenied::Blocked(until.saturating_duration_since(now)));
                }
            }
        }
        if limits.len() >= MAX_TRACKED_IPS {
            limits.retain(|_, v| {
                v.blocked_until.is_some_and(|u| now < u)
                    || v.last_new_pin_at
                        .is_some_and(|t| now.saturating_duration_since(t) < PER_IP_NEW_PIN_COOLDOWN)
            });
        }

        if let Some(until) = guard.locked_until {
            if now < until {
                return Err(PairDenied::Cooldown(until.saturating_duration_since(now)));
            }
            guard.locked_until = None;
        }
        if let Some(ref p) = guard.pending {
            if now < p.expires_at {
                if p.requester_ip.is_none() || p.requester_ip == Some(ip) {
                    // Reuse existing active PIN without triggering a duplicate popup
                    return Ok((p.pin.clone(), false));
                }
                return Err(PairDenied::Cooldown(
                    p.expires_at.saturating_duration_since(now).min(PER_IP_NEW_PIN_COOLDOWN),
                ));
            }
        }

        // Enforce per-IP cooldown before minting a brand-new PIN (prevents expiry-loop spam)
        if let Some(entry) = limits.get(&ip) {
            if let Some(last) = entry.last_new_pin_at {
                let elapsed = now.saturating_duration_since(last);
                if elapsed < PER_IP_NEW_PIN_COOLDOWN {
                    return Err(PairDenied::Cooldown(PER_IP_NEW_PIN_COOLDOWN - elapsed));
                }
            }
        }
        limits.insert(
            ip,
            IpPairLimit {
                last_new_pin_at: Some(now),
                blocked_until: None,
            },
        );

        // Rejection sampling avoids modulo bias across 000000..=999999
        let n = random_u32_uniform(1_000_000);
        let pin = format!("{:06}", n);
        guard.pending = Some(PendingPin {
            pin: pin.clone(),
            expires_at: now + PIN_TTL,
            failed_attempts: 0,
            requester_ip: Some(ip),
        });
        Ok((pin, true))
    }

    /// Cancels the active PIN and blocks the requesting IP for 15 minutes.
    /// Lock ordering invariant: `pin_state` before `ip_limits`.
    #[allow(dead_code)]
    pub fn decline_active_pin(&self) -> Option<IpAddr> {
        let mut guard = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
        let requester = guard.pending.take().and_then(|p| p.requester_ip);
        if let Some(ip) = requester {
            let now = Instant::now();
            let mut limits = self.ip_limits.lock().unwrap_or_else(|e| e.into_inner());
            if limits.len() >= MAX_TRACKED_IPS {
                limits.retain(|_, v| v.blocked_until.is_some_and(|u| now < u));
            }
            limits.insert(
                ip,
                IpPairLimit {
                    last_new_pin_at: Some(now),
                    blocked_until: Some(now + DECLINE_BLOCK_DURATION),
                },
            );
        }
        requester
    }

    /// Issues (or reuses an unexpired) 6-digit pairing PIN unless pairing is temporarily locked
    /// due to repeated failed attempts. Returns `Err(remaining_cooldown)` while locked out.
    #[allow(dead_code)]
    pub fn try_issue_pin(&self) -> Result<String, Duration> {
        let now = Instant::now();
        let mut guard = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(until) = guard.locked_until {
            if now < until {
                return Err(until.saturating_duration_since(now));
            }
            guard.locked_until = None;
        }
        if let Some(ref p) = guard.pending {
            if now < p.expires_at {
                return Ok(p.pin.clone());
            }
        }
        let n = random_u32_uniform(1_000_000);
        let pin = format!("{:06}", n);
        guard.pending = Some(PendingPin {
            pin: pin.clone(),
            expires_at: now + PIN_TTL,
            failed_attempts: 0,
            requester_ip: None,
        });
        Ok(pin)
    }

    #[allow(dead_code)]
    pub fn active_pin(&self) -> Option<String> {
        let mut guard = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref p) = guard.pending {
            if Instant::now() < p.expires_at {
                return Some(p.pin.clone());
            }
        }
        guard.pending = None;
        None
    }

    /// Verifies a 6-digit PIN in constant time. After `MAX_PIN_ATTEMPTS` failed guesses,
    /// the active PIN is immediately invalidated and pairing enters a 30-second cooldown.
    #[allow(dead_code)]
    pub fn verify_pin_and_issue_token(&self, pin: &str) -> Option<String> {
        self.verify_pin_inner(None, pin)
    }

    /// IP-scoped PIN verification: prevents declined/blocked or unrelated third-party LAN IPs
    /// from DoS-ing an active PIN via 5 wrong guesses, and clears the requester's cooldown on success.
    pub fn verify_pin_and_issue_token_for_ip(&self, ip: IpAddr, pin: &str) -> Option<String> {
        self.verify_pin_inner(Some(ip), pin)
    }

    fn verify_pin_inner(&self, caller_ip: Option<IpAddr>, pin: &str) -> Option<String> {
        let now = Instant::now();
        let mut guard = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ip) = caller_ip {
            let limits = self.ip_limits.lock().unwrap_or_else(|e| e.into_inner());
            if limits
                .get(&ip)
                .and_then(|e| e.blocked_until)
                .is_some_and(|until| now < until)
            {
                return None;
            }
        }
        if let Some(until) = guard.locked_until {
            if now < until {
                return None;
            }
            guard.locked_until = None;
        }
        let ok = match guard.pending {
            Some(ref mut p) if now < p.expires_at => {
                // Only the IP that requested this PIN may attempt verification (prevents third-party DoS)
                if let (Some(req_ip), Some(ip)) = (p.requester_ip, caller_ip) {
                    if req_ip != ip {
                        return None;
                    }
                }
                if constant_time_eq(p.pin.as_bytes(), pin.as_bytes()) {
                    true
                } else {
                    p.failed_attempts = p.failed_attempts.saturating_add(1);
                    if p.failed_attempts >= MAX_PIN_ATTEMPTS {
                        guard.pending = None;
                        guard.locked_until = Some(now + PIN_LOCKOUT_DURATION);
                    }
                    false
                }
            }
            _ => {
                guard.pending = None;
                false
            }
        };
        if !ok {
            return None;
        }
        let paired_ip = guard.pending.take().and_then(|p| p.requester_ip).or(caller_ip);
        drop(guard);

        if let Some(ip) = paired_ip {
            self.ip_limits.lock().unwrap_or_else(|e| e.into_inner()).remove(&ip);
        }

        let token = generate_secret_hex();
        let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        if tokens.len() >= MAX_PAIRED_TOKENS {
            return None;
        }
        tokens.insert(token.clone());
        self.save_locked(&tokens);
        Some(token)
    }

    pub fn mark_token_v2(&self, token: &str) {
        let id = token_v2_id(token);
        let mut v2 = self.v2_tokens.lock().unwrap_or_else(|e| e.into_inner());
        if v2.insert(id) {
            self.save_v2_pins_locked(&v2);
        }
    }

    pub fn is_token_v2_pinned(&self, token: &str) -> bool {
        let id = token_v2_id(token);
        self.v2_tokens.lock().unwrap_or_else(|e| e.into_inner()).contains(&id)
    }

    pub fn is_valid_token(&self, token: &str) -> bool {
        if token.len() != 64 || !token.bytes().all(|b| b.is_ascii_hexdigit()) {
            return false;
        }
        let tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        let mut matched = false;
        for stored in tokens.iter() {
            if constant_time_eq(stored.as_bytes(), token.as_bytes()) {
                matched = true;
            }
        }
        matched
    }

    /// Verifies a V2 challenge-response `HMAC-SHA256(token, "TVPOWER_AUTH_V2" || client_nonce || server_nonce)`
    /// proof against all stored tokens in constant time without ever transmitting the token on the wire.
    pub fn verify_auth_proof(
        &self,
        client_nonce: &[u8; 16],
        server_nonce: &[u8; 16],
        proof: &[u8],
    ) -> Option<String> {
        if proof.len() != 32 {
            return None;
        }
        let tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        let mut matched: Option<String> = None;
        for stored in tokens.iter() {
            let expected = crate::crypto::compute_auth_proof(stored, client_nonce, server_nonce);
            if constant_time_eq(&expected, proof) {
                matched = Some(stored.clone());
            }
        }
        matched
    }

    #[allow(dead_code)]
    pub fn clear_tokens(&self) {
        let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        tokens.clear();
        {
            let mut v2 = self.v2_tokens.lock().unwrap_or_else(|e| e.into_inner());
            v2.clear();
            if self.v2_pins_path.exists() {
                self.save_v2_pins_locked(&v2);
            }
        }
        self.pairing_locked.store(false, Ordering::Release);
        self.revocation_gen.fetch_add(1, Ordering::Release);
        {
            let mut pin = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
            pin.pending = None;
            pin.locked_until = None;
        }
        self.ip_limits.lock().unwrap_or_else(|e| e.into_inner()).clear();
        // Truncate in-place instead of removing the file so restrictive Windows service ACLs
        // on tokens.txt are preserved across clear/re-pair cycles.
        if self.tokens_path.exists() {
            self.save_locked(&tokens);
        }
    }

    /// Reloads any newly added tokens (and V2 downgrade pins) from disk (e.g. after an elevated
    /// Windows Service uninstaller copies paired tokens back into the user's token file).
    #[allow(dead_code)]
    pub fn reload_from_disk(&self) {
        if Self::is_safe_path(&self.tokens_path) {
            if let Ok(contents) = fs::read_to_string(&self.tokens_path) {
                let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
                for line in contents.lines() {
                    let t = line.trim();
                    if t.len() == 64
                        && t.bytes().all(|b| b.is_ascii_hexdigit())
                        && tokens.len() < MAX_PAIRED_TOKENS
                    {
                        tokens.insert(t.to_string());
                    }
                }
            }
        }
        if Self::is_safe_path(&self.v2_pins_path) {
            if let Ok(v2_contents) = fs::read_to_string(&self.v2_pins_path) {
                let mut pins = self.v2_tokens.lock().unwrap_or_else(|e| e.into_inner());
                for line in v2_contents.lines() {
                    let id = line.trim();
                    if id.len() == 32
                        && id.bytes().all(|b| b.is_ascii_hexdigit())
                        && pins.len() < MAX_PAIRED_TOKENS
                    {
                        pins.insert(id.to_string());
                    }
                }
            }
        }
    }

    /// Merges any valid paired tokens (and sibling `tokens_v2.txt` V2 downgrade pins) from another
    /// token file (e.g. Service <-> User mode handoff) so already-paired devices stay connected
    /// and V2-pinned without re-pairing.
    #[allow(dead_code)]
    pub fn merge_from_file(&self, other_path: &std::path::Path) {
        if !Self::is_safe_path(other_path) {
            return;
        }
        if let Ok(contents) = fs::read_to_string(other_path) {
            let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
            let mut added = false;
            for line in contents.lines() {
                let t = line.trim();
                if t.len() == 64
                    && t.bytes().all(|b| b.is_ascii_hexdigit())
                    && (tokens.contains(t) || tokens.len() < MAX_PAIRED_TOKENS)
                    && tokens.insert(t.to_string())
                {
                    added = true;
                }
            }
            if added {
                self.save_locked(&tokens);
            }
        }
        let other_v2 = other_path.with_file_name("tokens_v2.txt");
        if Self::is_safe_path(&other_v2) {
            if let Ok(v2_contents) = fs::read_to_string(&other_v2) {
                let mut pins = self.v2_tokens.lock().unwrap_or_else(|e| e.into_inner());
                let mut added_v2 = false;
                for line in v2_contents.lines() {
                    let id = line.trim();
                    if id.len() == 32
                        && id.bytes().all(|b| b.is_ascii_hexdigit())
                        && (pins.contains(id) || pins.len() < MAX_PAIRED_TOKENS)
                        && pins.insert(id.to_string())
                    {
                        added_v2 = true;
                    }
                }
                if added_v2 {
                    self.save_v2_pins_locked(&pins);
                }
            }
        }
    }

    fn is_safe_path(path: &std::path::Path) -> bool {
        let mut probe = PathBuf::new();
        for comp in path.components() {
            probe.push(comp);
            if matches!(comp, std::path::Component::Prefix(_) | std::path::Component::RootDir) {
                continue;
            }
            if let Ok(meta) = fs::symlink_metadata(&probe) {
                if crate::sharing::is_trusted_os_root_symlink(&probe, &meta) {
                    continue;
                }
                if crate::sharing::is_unsafe_reparse_or_symlink(&probe, &meta) {
                    return false;
                }
            }
        }
        true
    }

    pub fn paired_count(&self) -> usize {
        self.tokens.lock().unwrap_or_else(|e| e.into_inner()).len()
    }

    fn save_locked(&self, tokens: &HashSet<String>) {
        self.write_lines_safely(&self.tokens_path, tokens);
    }

    fn save_v2_pins_locked(&self, ids: &HashSet<String>) {
        self.write_lines_safely(&self.v2_pins_path, ids);
    }

    fn write_lines_safely(&self, path: &PathBuf, lines: &HashSet<String>) {
        // Verify existing path ancestors BEFORE creating directories or mutating permissions.
        if !Self::is_safe_path(path) {
            return;
        }
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
            if !Self::is_safe_path(path) {
                return;
            }
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(parent, fs::Permissions::from_mode(0o700));
            }
        }
        if !Self::is_safe_path(path) {
            return;
        }
        let mut body = String::new();
        for t in lines {
            body.push_str(t);
            body.push('\n');
        }
        #[cfg(unix)]
        {
            use std::io::Write;
            use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
            let nonce = &generate_secret_hex()[..12];
            let stem = path
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("tokens.txt");
            let tmp = path.with_file_name(format!(".{}.{}.tmp", stem, nonce));
            let wrote = fs::OpenOptions::new()
                .create_new(true)
                .write(true)
                .mode(0o600)
                .open(&tmp)
                .and_then(|mut f| {
                    f.write_all(body.as_bytes())?;
                    f.sync_all()
                });
            if wrote.is_ok() {
                let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o600));
                if fs::rename(&tmp, path).is_err() {
                    let _ = fs::remove_file(&tmp);
                }
            } else {
                let _ = fs::remove_file(&tmp);
            }
        }
        #[cfg(windows)]
        {
            use std::io::Write;
            // Write in-place + fsync to preserve explicit SYSTEM-only Windows Service DACLs
            // on %ProgramData%\TVPowerServer\tokens.txt across saves.
            if let Ok(mut f) = fs::OpenOptions::new()
                .create(true)
                .write(true)
                .truncate(true)
                .open(path)
            {
                if f.write_all(body.as_bytes()).is_ok() {
                    let _ = f.sync_all();
                }
            }
        }
        #[cfg(not(any(unix, windows)))]
        {
            let _ = fs::write(path, body);
        }
    }
}

pub fn generate_udp_key() -> [u8; 8] {
    let mut out = [0u8; 8];
    fill_random(&mut out);
    out
}

pub fn generate_nonce16() -> [u8; 16] {
    let mut out = [0u8; 16];
    fill_random(&mut out);
    out
}

/// Generates a 256-bit cryptographically random hex string (64 lowercase hex chars).
pub fn generate_secret_hex() -> String {
    let mut raw = [0u8; 32];
    fill_random(&mut raw);
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(64);
    for b in raw {
        s.push(HEX[(b >> 4) as usize] as char);
        s.push(HEX[(b & 0x0F) as usize] as char);
    }
    crate::crypto::zeroize_bytes(&mut raw);
    s
}

fn random_u32_uniform(bound: u32) -> u32 {
    let threshold = u32::MAX - (u32::MAX % bound);
    loop {
        let mut b = [0u8; 4];
        fill_random(&mut b);
        let v = u32::from_le_bytes(b);
        if v < threshold {
            return v % bound;
        }
    }
}

pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= core::hint::black_box(x ^ y);
    }
    core::hint::black_box(diff) == 0
}

#[cfg(windows)]
fn fill_random(buf: &mut [u8]) {
    #[link(name = "bcrypt")]
    extern "system" {
        fn BCryptGenRandom(
            h_algorithm: *mut core::ffi::c_void,
            pb_buffer: *mut u8,
            cb_buffer: u32,
            dw_flags: u32,
        ) -> i32;
    }
    const BCRYPT_USE_SYSTEM_PREFERRED_RNG: u32 = 0x0000_0002;
    let status = unsafe {
        BCryptGenRandom(
            core::ptr::null_mut(),
            buf.as_mut_ptr(),
            buf.len() as u32,
            BCRYPT_USE_SYSTEM_PREFERRED_RNG,
        )
    };
    assert_eq!(status, 0, "OS CSPRNG (BCryptGenRandom) failed");
}

#[cfg(unix)]
fn fill_random(buf: &mut [u8]) {
    use std::io::Read;
    let mut f = fs::File::open("/dev/urandom").expect("OS CSPRNG (/dev/urandom) unavailable");
    f.read_exact(buf)
        .expect("Failed reading random bytes from /dev/urandom");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pin_pairing_and_token_verification_roundtrip() {
        let mut path = std::env::temp_dir();
        path.push(format!("tvpower_auth_test_{}.txt", std::process::id()));
        let _ = fs::remove_file(&path);

        let store = AuthStore::new(path.clone());
        let pin = store.try_issue_pin().expect("initial PIN");
        assert_eq!(pin.len(), 6);
        let wrong = if pin == "000000" { "111111" } else { "000000" };
        assert!(store.verify_pin_and_issue_token(wrong).is_none());

        let token = store
            .verify_pin_and_issue_token(&pin)
            .expect("valid PIN should issue token");
        assert_eq!(token.len(), 64);
        assert!(store.is_valid_token(&token));
        assert!(!store.is_valid_token("invalid"));
        // PIN is single-use
        assert!(store.verify_pin_and_issue_token(&pin).is_none());

        // Persisted across reload
        let reloaded = AuthStore::new(path.clone());
        assert!(reloaded.is_valid_token(&token));

        let _ = fs::remove_file(&path);
    }

    #[test]
    fn pin_invalidates_and_locks_out_after_five_failures() {
        let mut path = std::env::temp_dir();
        path.push(format!("tvpower_auth_lockout_{}.txt", std::process::id()));
        let _ = fs::remove_file(&path);

        let store = AuthStore::new(path.clone());
        let pin = store.try_issue_pin().expect("initial PIN");
        let wrong = if pin == "000000" { "111111" } else { "000000" };

        for _ in 0..MAX_PIN_ATTEMPTS {
            assert!(store.verify_pin_and_issue_token(wrong).is_none());
        }
        // PIN is invalidated even if the caller now supplies the original PIN
        assert!(store.active_pin().is_none());
        assert!(store.verify_pin_and_issue_token(&pin).is_none());
        // Issuing a new PIN is blocked during cooldown
        assert!(store.try_issue_pin().is_err());

        let _ = fs::remove_file(&path);
    }

    #[test]
    fn pairing_lock_decline_block_and_dedupe_work() {
        let mut path = std::env::temp_dir();
        path.push(format!("tvpower_auth_antispam_{}.txt", std::process::id()));
        let _ = fs::remove_file(&path);

        let store = AuthStore::new(path.clone());
        let ip1: IpAddr = "192.168.1.50".parse().unwrap();
        let ip2: IpAddr = "192.168.1.99".parse().unwrap();

        // First request creates a new PIN; second request from same IP reuses it without re-notifying
        let (pin1, is_new1) = store.try_issue_pin_for_ip(ip1).expect("first PIN");
        assert!(is_new1);
        let (pin2, is_new2) = store.try_issue_pin_for_ip(ip1).expect("reuse active PIN");
        assert_eq!(pin1, pin2);
        assert!(!is_new2);

        // Another IP cannot hijack the active pairing window
        assert!(matches!(store.try_issue_pin_for_ip(ip2), Err(PairDenied::Cooldown(_))));

        // Declining cancels the PIN and blocks ip1 for 15 minutes
        assert_eq!(store.decline_active_pin(), Some(ip1));
        assert!(store.active_pin().is_none());
        assert!(matches!(store.try_issue_pin_for_ip(ip1), Err(PairDenied::Blocked(_))));

        // ip2 can pair once ip1's PIN was declined
        let (pin_ip2, is_new_ip2) = store.try_issue_pin_for_ip(ip2).expect("ip2 PIN");
        assert!(is_new_ip2);
        let tok = store.verify_pin_and_issue_token(&pin_ip2).expect("token");
        assert!(store.is_valid_token(&tok));

        // Locking pairing rejects further requests once >=1 device is paired
        store.set_pairing_locked(true);
        assert_eq!(store.try_issue_pin_for_ip(ip2), Err(PairDenied::Locked));

        // Clearing tokens unlocks pairing automatically so user can re-pair
        store.clear_tokens();
        assert!(!store.is_pairing_locked());

        let _ = fs::remove_file(&path);
    }

    #[test]
    fn third_party_ip_cannot_dos_active_pin_and_clear_tokens_resets_limits() {
        let mut path = std::env::temp_dir();
        path.push(format!("tvpower_auth_ip_scope_{}.txt", std::process::id()));
        let _ = fs::remove_file(&path);

        let store = AuthStore::new(path.clone());
        let ip1: IpAddr = "192.168.1.50".parse().unwrap();
        let ip2: IpAddr = "192.168.1.99".parse().unwrap();

        let (pin, _) = store.try_issue_pin_for_ip(ip1).expect("pin");
        let wrong = if pin == "000000" { "111111" } else { "000000" };

        // Third-party IP spamming wrong guesses must neither succeed nor exhaust ip1's attempts
        for _ in 0..(MAX_PIN_ATTEMPTS + 2) {
            assert!(store.verify_pin_and_issue_token_for_ip(ip2, wrong).is_none());
            assert!(store.verify_pin_and_issue_token_for_ip(ip2, &pin).is_none());
        }
        assert_eq!(store.active_pin().as_deref(), Some(pin.as_str()));

        // Legitimate requester pairs cleanly and its cooldown is cleared
        let tok = store
            .verify_pin_and_issue_token_for_ip(ip1, &pin)
            .expect("legitimate ip1 should pair");
        assert!(store.is_valid_token(&tok));

        // Declining ip1 blocks it; clear_tokens() resets the decline block so user can re-pair immediately
        let (_, _) = store.try_issue_pin_for_ip(ip1).expect("new pin after pairing");
        assert_eq!(store.decline_active_pin(), Some(ip1));
        assert!(matches!(store.try_issue_pin_for_ip(ip1), Err(PairDenied::Blocked(_))));
        store.clear_tokens();
        assert!(store.try_issue_pin_for_ip(ip1).is_ok());

        let _ = fs::remove_file(&path);
    }
}
