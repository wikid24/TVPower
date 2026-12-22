//! 6-digit PIN pairing and persistent token storage (zero external crates).
//! Hardened against PIN brute-forcing (5-attempt invalidation + 30s cooldown),
//! timing side channels (constant-time comparisons), and weak token permissions.

use std::collections::HashSet;
use std::fs;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::{Duration, Instant};

const PIN_TTL: Duration = Duration::from_secs(120);
const MAX_PIN_ATTEMPTS: u8 = 5;
const PIN_LOCKOUT_DURATION: Duration = Duration::from_secs(30);

struct PendingPin {
    pin: String,
    expires_at: Instant,
    failed_attempts: u8,
}

#[derive(Default)]
struct PinState {
    pending: Option<PendingPin>,
    locked_until: Option<Instant>,
}

pub struct AuthStore {
    tokens_path: PathBuf,
    tokens: Mutex<HashSet<String>>,
    pin_state: Mutex<PinState>,
}

impl AuthStore {
    pub fn new(tokens_path: PathBuf) -> Self {
        let mut set = HashSet::new();
        if let Ok(contents) = fs::read_to_string(&tokens_path) {
            for line in contents.lines() {
                let t = line.trim();
                if t.len() == 64 && t.bytes().all(|b| b.is_ascii_hexdigit()) {
                    set.insert(t.to_string());
                }
            }
        }
        Self {
            tokens_path,
            tokens: Mutex::new(set),
            pin_state: Mutex::new(PinState::default()),
        }
    }

    /// Issues (or reuses an unexpired) 6-digit pairing PIN unless pairing is temporarily locked
    /// due to repeated failed attempts. Returns `Err(remaining_cooldown)` while locked out.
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
        // Rejection sampling avoids modulo bias across 000000..=999999
        let n = random_u32_uniform(1_000_000);
        let pin = format!("{:06}", n);
        guard.pending = Some(PendingPin {
            pin: pin.clone(),
            expires_at: now + PIN_TTL,
            failed_attempts: 0,
        });
        Ok(pin)
    }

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
    pub fn verify_pin_and_issue_token(&self, pin: &str) -> Option<String> {
        let now = Instant::now();
        let mut guard = self.pin_state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(until) = guard.locked_until {
            if now < until {
                return None;
            }
            guard.locked_until = None;
        }
        let ok = match guard.pending {
            Some(ref mut p) if now < p.expires_at => {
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
        guard.pending = None;
        drop(guard);

        let token = generate_secret_hex();
        let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        tokens.insert(token.clone());
        self.save_locked(&tokens);
        Some(token)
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

    pub fn clear_tokens(&self) {
        let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        tokens.clear();
        // Truncate in-place instead of removing the file so restrictive Windows service ACLs
        // on tokens.txt are preserved across clear/re-pair cycles.
        if self.tokens_path.exists() {
            self.save_locked(&tokens);
        }
    }

    /// Reloads any newly added tokens from `self.tokens_path` on disk (e.g. after an elevated
    /// Windows Service uninstaller copies paired tokens back into the user's token file).
    #[allow(dead_code)]
    pub fn reload_from_disk(&self) {
        let Ok(contents) = fs::read_to_string(&self.tokens_path) else {
            return;
        };
        let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        for line in contents.lines() {
            let t = line.trim();
            if t.len() == 64 && t.bytes().all(|b| b.is_ascii_hexdigit()) {
                tokens.insert(t.to_string());
            }
        }
    }

    /// Merges any valid paired tokens from another token file (e.g. Service <-> User mode
    /// handoff) so already-paired devices stay connected without re-pairing.
    #[allow(dead_code)]
    pub fn merge_from_file(&self, other_path: &std::path::Path) {
        let Ok(contents) = fs::read_to_string(other_path) else {
            return;
        };
        let mut tokens = self.tokens.lock().unwrap_or_else(|e| e.into_inner());
        let mut added = false;
        for line in contents.lines() {
            let t = line.trim();
            if t.len() == 64
                && t.bytes().all(|b| b.is_ascii_hexdigit())
                && tokens.insert(t.to_string())
            {
                added = true;
            }
        }
        if added {
            self.save_locked(&tokens);
        }
    }

    pub fn paired_count(&self) -> usize {
        self.tokens.lock().unwrap_or_else(|e| e.into_inner()).len()
    }

    fn save_locked(&self, tokens: &HashSet<String>) {
        if let Some(parent) = self.tokens_path.parent() {
            let _ = fs::create_dir_all(parent);
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(parent, fs::Permissions::from_mode(0o700));
            }
        }
        let mut body = String::new();
        for t in tokens {
            body.push_str(t);
            body.push('\n');
        }
        #[cfg(unix)]
        {
            use std::io::Write;
            use std::os::unix::fs::OpenOptionsExt;
            // Refuse to follow symlinks at tokens_path to prevent local symlink clobber attacks
            if let Ok(meta) = fs::symlink_metadata(&self.tokens_path) {
                if meta.file_type().is_symlink() {
                    return;
                }
            }
            if let Ok(mut f) = fs::OpenOptions::new()
                .create(true)
                .write(true)
                .truncate(true)
                .mode(0o600)
                .open(&self.tokens_path)
            {
                let _ = f.write_all(body.as_bytes());
            }
            return;
        }
        #[cfg(windows)]
        {
            use std::os::windows::fs::MetadataExt;
            const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x0400;
            // Refuse to follow symlinks/junctions on Windows during elevated service installs
            if let Ok(meta) = fs::symlink_metadata(&self.tokens_path) {
                if meta.file_type().is_symlink()
                    || (meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT) != 0
                {
                    return;
                }
            }
            let _ = fs::write(&self.tokens_path, body);
        }
        #[cfg(not(any(unix, windows)))]
        {
            let _ = fs::write(&self.tokens_path, body);
        }
    }
}

pub fn generate_udp_key() -> [u8; 8] {
    let mut out = [0u8; 8];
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
        diff |= x ^ y;
    }
    diff == 0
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
}
