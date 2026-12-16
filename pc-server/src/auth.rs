//! 6-digit PIN pairing and persistent token storage (zero external crates).

use std::collections::HashSet;
use std::fs;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const PIN_TTL: Duration = Duration::from_secs(120);

struct PendingPin {
    pin: String,
    expires_at: Instant,
}

pub struct AuthStore {
    tokens_path: PathBuf,
    tokens: Mutex<HashSet<String>>,
    pending_pin: Mutex<Option<PendingPin>>,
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
            pending_pin: Mutex::new(None),
        }
    }

    pub fn issue_pin(&self) -> String {
        let mut guard = self.pending_pin.lock().unwrap();
        if let Some(ref p) = *guard {
            if Instant::now() < p.expires_at {
                return p.pin.clone();
            }
        }
        let n = random_u32() % 1_000_000;
        let pin = format!("{:06}", n);
        *guard = Some(PendingPin {
            pin: pin.clone(),
            expires_at: Instant::now() + PIN_TTL,
        });
        pin
    }

    pub fn active_pin(&self) -> Option<String> {
        let mut guard = self.pending_pin.lock().unwrap();
        if let Some(ref p) = *guard {
            if Instant::now() < p.expires_at {
                return Some(p.pin.clone());
            }
        }
        *guard = None;
        None
    }

    pub fn verify_pin_and_issue_token(&self, pin: &str) -> Option<String> {
        let mut guard = self.pending_pin.lock().unwrap();
        let ok = match *guard {
            Some(ref p) if Instant::now() < p.expires_at => constant_time_eq(p.pin.as_bytes(), pin.as_bytes()),
            _ => false,
        };
        if !ok {
            return None;
        }
        *guard = None;
        drop(guard);

        let token = generate_token_hex();
        let mut tokens = self.tokens.lock().unwrap();
        tokens.insert(token.clone());
        self.save_locked(&tokens);
        Some(token)
    }

    pub fn is_valid_token(&self, token: &str) -> bool {
        if token.len() != 64 {
            return false;
        }
        let tokens = self.tokens.lock().unwrap();
        tokens.iter().any(|stored| constant_time_eq(stored.as_bytes(), token.as_bytes()))
    }

    pub fn clear_tokens(&self) {
        let mut tokens = self.tokens.lock().unwrap();
        tokens.clear();
        let _ = fs::remove_file(&self.tokens_path);
    }

    /// Merges any valid paired tokens from another token file (e.g. Service <-> User mode
    /// handoff) so already-paired devices stay connected without re-pairing.
    #[allow(dead_code)]
    pub fn merge_from_file(&self, other_path: &std::path::Path) {
        let Ok(contents) = fs::read_to_string(other_path) else {
            return;
        };
        let mut tokens = self.tokens.lock().unwrap();
        let mut added = false;
        for line in contents.lines() {
            let t = line.trim();
            if t.len() == 64 && t.bytes().all(|b| b.is_ascii_hexdigit()) {
                if tokens.insert(t.to_string()) {
                    added = true;
                }
            }
        }
        if added {
            self.save_locked(&tokens);
        }
    }

    pub fn paired_count(&self) -> usize {
        self.tokens.lock().unwrap().len()
    }

    fn save_locked(&self, tokens: &HashSet<String>) {
        if let Some(parent) = self.tokens_path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let mut body = String::new();
        for t in tokens {
            body.push_str(t);
            body.push('\n');
        }
        let _ = fs::write(&self.tokens_path, body);
    }
}

pub fn generate_udp_key() -> [u8; 8] {
    let mut out = [0u8; 8];
    fill_random(&mut out);
    out
}

fn generate_token_hex() -> String {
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

fn random_u32() -> u32 {
    let mut b = [0u8; 4];
    fill_random(&mut b);
    u32::from_le_bytes(b)
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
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
    if status != 0 {
        fallback_random(buf);
    }
}

#[cfg(unix)]
fn fill_random(buf: &mut [u8]) {
    use std::io::Read;
    if let Ok(mut f) = fs::File::open("/dev/urandom") {
        if f.read_exact(buf).is_ok() {
            return;
        }
    }
    fallback_random(buf);
}

fn fallback_random(buf: &mut [u8]) {
    let mut seed = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0x9E37_79B9_7F4A_7C15)
        ^ (std::process::id() as u64).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    for byte in buf.iter_mut() {
        seed ^= seed << 13;
        seed ^= seed >> 7;
        seed ^= seed << 17;
        *byte = (seed & 0xFF) as u8;
    }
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
        let pin = store.issue_pin();
        assert_eq!(pin.len(), 6);
        assert!(store.verify_pin_and_issue_token("000000").is_none() || pin == "000000");

        let token = store.verify_pin_and_issue_token(&pin).expect("valid PIN should issue token");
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
}
