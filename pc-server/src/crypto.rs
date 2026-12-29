//! Zero-dependency FIPS 180-4 SHA-256, RFC 2104 HMAC-SHA256, and RFC 8439 ChaCha20-Poly1305 AEAD
//! for authenticated, encrypted Wi-Fi PC TCP sessions (Protocol V2).
//!
//! Security properties:
//! - Challenge-response authentication: the 256-bit pairing token never crosses the network.
//! - Direction-separated 256-bit session keys (`c2s_key` vs `s2c_key`) derived via domain-separated
//!   HMAC-SHA256 over both 16-byte CSPRNG nonces.
//! - Monotonic 64-bit frame counters bound into both the 96-bit ChaCha20 nonce and Poly1305 AAD,
//!   preventing replay, reordering, tampering, and reflection attacks.
//! - Constant-time ChaCha20 ARX rounds + Poly1305 tag verification (no table-lookup side channels).

use crate::auth::constant_time_eq;

pub const AEAD_TAG_LEN: usize = 16;

// ── SHA-256 (FIPS 180-4) ────────────────────────────────────────────────────

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

pub struct Sha256 {
    state: [u32; 8],
    buf: [u8; 64],
    buf_len: usize,
    total_bits: u64,
}

impl Sha256 {
    pub fn new() -> Self {
        Self {
            state: [
                0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
            ],
            buf: [0u8; 64],
            buf_len: 0,
            total_bits: 0,
        }
    }

    fn compress(state: &mut [u32; 8], block: &[u8; 64]) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                block[i * 4],
                block[i * 4 + 1],
                block[i * 4 + 2],
                block[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(s0).wrapping_add(w[i - 7]).wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut h] = *state;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let t1 = h.wrapping_add(s1).wrapping_add(ch).wrapping_add(SHA256_K[i]).wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            h = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        state[0] = state[0].wrapping_add(a);
        state[1] = state[1].wrapping_add(b);
        state[2] = state[2].wrapping_add(c);
        state[3] = state[3].wrapping_add(d);
        state[4] = state[4].wrapping_add(e);
        state[5] = state[5].wrapping_add(f);
        state[6] = state[6].wrapping_add(g);
        state[7] = state[7].wrapping_add(h);
    }

    pub fn update(&mut self, mut data: &[u8]) {
        self.total_bits = self.total_bits.wrapping_add((data.len() as u64) * 8);
        if self.buf_len > 0 {
            let take = (64 - self.buf_len).min(data.len());
            self.buf[self.buf_len..self.buf_len + take].copy_from_slice(&data[..take]);
            self.buf_len += take;
            data = &data[take..];
            if self.buf_len == 64 {
                let blk = self.buf;
                Self::compress(&mut self.state, &blk);
                self.buf_len = 0;
            }
        }
        while data.len() >= 64 {
            let mut blk = [0u8; 64];
            blk.copy_from_slice(&data[..64]);
            Self::compress(&mut self.state, &blk);
            data = &data[64..];
        }
        if !data.is_empty() {
            self.buf[..data.len()].copy_from_slice(data);
            self.buf_len = data.len();
        }
    }

    pub fn finalize(mut self) -> [u8; 32] {
        self.buf[self.buf_len] = 0x80;
        self.buf_len += 1;
        if self.buf_len > 56 {
            for b in &mut self.buf[self.buf_len..64] {
                *b = 0;
            }
            let blk = self.buf;
            Self::compress(&mut self.state, &blk);
            self.buf_len = 0;
        }
        for b in &mut self.buf[self.buf_len..56] {
            *b = 0;
        }
        self.buf[56..64].copy_from_slice(&self.total_bits.to_be_bytes());
        let blk = self.buf;
        Self::compress(&mut self.state, &blk);
        let mut out = [0u8; 32];
        for (i, word) in self.state.iter().enumerate() {
            out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
        }
        out
    }
}

pub fn zeroize_bytes(buf: &mut [u8]) {
    for b in buf.iter_mut() {
        unsafe { core::ptr::write_volatile(b, 0) };
    }
    core::sync::atomic::compiler_fence(core::sync::atomic::Ordering::SeqCst);
}

pub fn sha256(data: &[u8]) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(data);
    h.finalize()
}

pub fn hmac_sha256(key: &[u8], parts: &[&[u8]]) -> [u8; 32] {
    let mut k_block = [0u8; 64];
    if key.len() > 64 {
        let digest = sha256(key);
        k_block[..32].copy_from_slice(&digest);
    } else {
        k_block[..key.len()].copy_from_slice(key);
    }
    let mut ipad = [0x36u8; 64];
    let mut opad = [0x5cu8; 64];
    for i in 0..64 {
        ipad[i] ^= k_block[i];
        opad[i] ^= k_block[i];
    }
    let mut inner = Sha256::new();
    inner.update(&ipad);
    for p in parts {
        inner.update(p);
    }
    let mut inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(&opad);
    outer.update(&inner_hash);
    let out = outer.finalize();
    zeroize_bytes(&mut k_block);
    zeroize_bytes(&mut ipad);
    zeroize_bytes(&mut opad);
    zeroize_bytes(&mut inner_hash);
    out
}

// ── ChaCha20 (RFC 8439 Section 2.3) ─────────────────────────────────────────

#[inline]
fn quarter_round(s: &mut [u32; 16], a: usize, b: usize, c: usize, d: usize) {
    s[a] = s[a].wrapping_add(s[b]);
    s[d] ^= s[a];
    s[d] = s[d].rotate_left(16);

    s[c] = s[c].wrapping_add(s[d]);
    s[b] ^= s[c];
    s[b] = s[b].rotate_left(12);

    s[a] = s[a].wrapping_add(s[b]);
    s[d] ^= s[a];
    s[d] = s[d].rotate_left(8);

    s[c] = s[c].wrapping_add(s[d]);
    s[b] ^= s[c];
    s[b] = s[b].rotate_left(7);
}

fn chacha20_block(key: &[u8; 32], counter: u32, nonce: &[u8; 12]) -> [u8; 64] {
    let mut init = [0u32; 16];
    init[0] = 0x61707865; // "expa"
    init[1] = 0x3320646e; // "nd 3"
    init[2] = 0x79622d32; // "2-by"
    init[3] = 0x6b206574; // "te k"
    for i in 0..8 {
        init[4 + i] = u32::from_le_bytes([
            key[i * 4],
            key[i * 4 + 1],
            key[i * 4 + 2],
            key[i * 4 + 3],
        ]);
    }
    init[12] = counter;
    init[13] = u32::from_le_bytes([nonce[0], nonce[1], nonce[2], nonce[3]]);
    init[14] = u32::from_le_bytes([nonce[4], nonce[5], nonce[6], nonce[7]]);
    init[15] = u32::from_le_bytes([nonce[8], nonce[9], nonce[10], nonce[11]]);

    let mut w = init;
    for _ in 0..10 {
        quarter_round(&mut w, 0, 4, 8, 12);
        quarter_round(&mut w, 1, 5, 9, 13);
        quarter_round(&mut w, 2, 6, 10, 14);
        quarter_round(&mut w, 3, 7, 11, 15);
        quarter_round(&mut w, 0, 5, 10, 15);
        quarter_round(&mut w, 1, 6, 11, 12);
        quarter_round(&mut w, 2, 7, 8, 13);
        quarter_round(&mut w, 3, 4, 9, 14);
    }

    let mut out = [0u8; 64];
    for i in 0..16 {
        let v = w[i].wrapping_add(init[i]);
        out[i * 4..i * 4 + 4].copy_from_slice(&v.to_le_bytes());
    }
    out
}

fn chacha20_xor(key: &[u8; 32], initial_counter: u32, nonce: &[u8; 12], data: &mut [u8]) {
    let mut counter = initial_counter;
    for chunk in data.chunks_mut(64) {
        let stream = chacha20_block(key, counter, nonce);
        for (b, s) in chunk.iter_mut().zip(stream.iter()) {
            *b ^= *s;
        }
        counter = counter.wrapping_add(1);
    }
}

// ── Poly1305 (RFC 8439 Section 2.5, 26-bit limbs, constant-time) ────────────

struct Poly1305 {
    r: [u64; 5],
    s: [u32; 4],
    h: [u64; 5],
}

impl Poly1305 {
    fn new(key: &[u8; 32]) -> Self {
        let t0 = u32::from_le_bytes([key[0], key[1], key[2], key[3]]) as u64;
        let t1 = u32::from_le_bytes([key[4], key[5], key[6], key[7]]) as u64;
        let t2 = u32::from_le_bytes([key[8], key[9], key[10], key[11]]) as u64;
        let t3 = u32::from_le_bytes([key[12], key[13], key[14], key[15]]) as u64;

        // Clamp r per RFC 8439 §2.5
        let r0 = t0 & 0x03ff_ffff;
        let r1 = ((t0 >> 26) | (t1 << 6)) & 0x03ff_ff03;
        let r2 = ((t1 >> 20) | (t2 << 12)) & 0x03ff_c0ff;
        let r3 = ((t2 >> 14) | (t3 << 18)) & 0x03f0_3fff;
        let r4 = (t3 >> 8) & 0x000f_ffff;

        let s = [
            u32::from_le_bytes([key[16], key[17], key[18], key[19]]),
            u32::from_le_bytes([key[20], key[21], key[22], key[23]]),
            u32::from_le_bytes([key[24], key[25], key[26], key[27]]),
            u32::from_le_bytes([key[28], key[29], key[30], key[31]]),
        ];

        Self {
            r: [r0, r1, r2, r3, r4],
            s,
            h: [0u64; 5],
        }
    }

    fn block(&mut self, msg: &[u8]) {
        let mut buf = [0u8; 17];
        buf[..msg.len()].copy_from_slice(msg);
        buf[msg.len()] = 1; // RFC 8439 hibit

        let t0 = u32::from_le_bytes([buf[0], buf[1], buf[2], buf[3]]) as u64;
        let t1 = u32::from_le_bytes([buf[4], buf[5], buf[6], buf[7]]) as u64;
        let t2 = u32::from_le_bytes([buf[8], buf[9], buf[10], buf[11]]) as u64;
        let t3 = u32::from_le_bytes([buf[12], buf[13], buf[14], buf[15]]) as u64;
        let hibit = (buf[16] as u64) << 24;

        let h0 = self.h[0] + (t0 & 0x03ff_ffff);
        let h1 = self.h[1] + (((t0 >> 26) | (t1 << 6)) & 0x03ff_ffff);
        let h2 = self.h[2] + (((t1 >> 20) | (t2 << 12)) & 0x03ff_ffff);
        let h3 = self.h[3] + (((t2 >> 14) | (t3 << 18)) & 0x03ff_ffff);
        let h4 = self.h[4] + (t3 >> 8) + hibit;

        let [r0, r1, r2, r3, r4] = self.r;
        let s1 = r1 * 5;
        let s2 = r2 * 5;
        let s3 = r3 * 5;
        let s4 = r4 * 5;

        let d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1;
        let mut d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2;
        let mut d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3;
        let mut d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4;
        let mut d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0;

        let mut c = d0 >> 26;
        let mut nh0 = d0 & 0x03ff_ffff;
        d1 += c;
        c = d1 >> 26;
        let mut nh1 = d1 & 0x03ff_ffff;
        d2 += c;
        c = d2 >> 26;
        let nh2 = d2 & 0x03ff_ffff;
        d3 += c;
        c = d3 >> 26;
        let nh3 = d3 & 0x03ff_ffff;
        d4 += c;
        c = d4 >> 26;
        let nh4 = d4 & 0x03ff_ffff;
        nh0 += c * 5;
        c = nh0 >> 26;
        nh0 &= 0x03ff_ffff;
        nh1 += c;

        self.h = [nh0, nh1, nh2, nh3, nh4];
    }

    fn update_padded(&mut self, data: &[u8]) {
        for chunk in data.chunks(16) {
            if chunk.len() == 16 {
                self.block(chunk);
            } else {
                let mut padded = [0u8; 16];
                padded[..chunk.len()].copy_from_slice(chunk);
                self.block(&padded);
            }
        }
    }

    fn finish(self) -> [u8; 16] {
        let [mut h0, mut h1, mut h2, mut h3, mut h4] = self.h;

        let mut c = h1 >> 26;
        h1 &= 0x03ff_ffff;
        h2 += c;
        c = h2 >> 26;
        h2 &= 0x03ff_ffff;
        h3 += c;
        c = h3 >> 26;
        h3 &= 0x03ff_ffff;
        h4 += c;
        c = h4 >> 26;
        h4 &= 0x03ff_ffff;
        h0 += c * 5;
        c = h0 >> 26;
        h0 &= 0x03ff_ffff;
        h1 += c;

        // Compute h + 5 - 2^130
        let mut g0 = h0 + 5;
        c = g0 >> 26;
        g0 &= 0x03ff_ffff;
        let mut g1 = h1 + c;
        c = g1 >> 26;
        g1 &= 0x03ff_ffff;
        let mut g2 = h2 + c;
        c = g2 >> 26;
        g2 &= 0x03ff_ffff;
        let mut g3 = h3 + c;
        c = g3 >> 26;
        g3 &= 0x03ff_ffff;
        let g4 = h4.wrapping_add(c).wrapping_sub(1 << 26);

        // Select h if h < p else g (constant-time mask)
        let mask = (g4 >> 63).wrapping_sub(1);
        g0 &= mask;
        g1 &= mask;
        g2 &= mask;
        g3 &= mask;
        let mask_inv = !mask;
        h0 = (h0 & mask_inv) | g0;
        h1 = (h1 & mask_inv) | g1;
        h2 = (h2 & mask_inv) | g2;
        h3 = (h3 & mask_inv) | g3;
        h4 = (h4 & mask_inv) | (g4 & mask);

        let f0 = (h0 | (h1 << 26)) & 0xffff_ffff;
        let f1 = ((h1 >> 6) | (h2 << 20)) & 0xffff_ffff;
        let f2 = ((h2 >> 12) | (h3 << 14)) & 0xffff_ffff;
        let f3 = ((h3 >> 18) | (h4 << 8)) & 0xffff_ffff;

        let mut acc = f0 + (self.s[0] as u64);
        let o0 = acc as u32;
        acc = f1 + (self.s[1] as u64) + (acc >> 32);
        let o1 = acc as u32;
        acc = f2 + (self.s[2] as u64) + (acc >> 32);
        let o2 = acc as u32;
        acc = f3 + (self.s[3] as u64) + (acc >> 32);
        let o3 = acc as u32;

        let mut out = [0u8; 16];
        out[0..4].copy_from_slice(&o0.to_le_bytes());
        out[4..8].copy_from_slice(&o1.to_le_bytes());
        out[8..12].copy_from_slice(&o2.to_le_bytes());
        out[12..16].copy_from_slice(&o3.to_le_bytes());
        out
    }
}

fn poly1305_aead_tag(otk: &[u8; 32], aad: &[u8], ciphertext: &[u8]) -> [u8; 16] {
    let mut poly = Poly1305::new(otk);
    poly.update_padded(aad);
    poly.update_padded(ciphertext);
    let mut lens = [0u8; 16];
    lens[0..8].copy_from_slice(&(aad.len() as u64).to_le_bytes());
    lens[8..16].copy_from_slice(&(ciphertext.len() as u64).to_le_bytes());
    poly.block(&lens);
    poly.finish()
}

pub fn chacha20_poly1305_seal(
    key: &[u8; 32],
    nonce: &[u8; 12],
    aad: &[u8],
    plaintext: &[u8],
) -> Vec<u8> {
    let mut block0 = chacha20_block(key, 0, nonce);
    let mut otk = [0u8; 32];
    otk.copy_from_slice(&block0[..32]);
    zeroize_bytes(&mut block0);

    let mut out = Vec::with_capacity(plaintext.len() + AEAD_TAG_LEN);
    out.extend_from_slice(plaintext);
    chacha20_xor(key, 1, nonce, &mut out);
    let tag = poly1305_aead_tag(&otk, aad, &out);
    zeroize_bytes(&mut otk);
    out.extend_from_slice(&tag);
    out
}

pub fn chacha20_poly1305_open(
    key: &[u8; 32],
    nonce: &[u8; 12],
    aad: &[u8],
    sealed: &[u8],
) -> Option<Vec<u8>> {
    if sealed.len() < AEAD_TAG_LEN {
        return None;
    }
    let ct_len = sealed.len() - AEAD_TAG_LEN;
    let (ciphertext, recv_tag) = sealed.split_at(ct_len);

    let mut block0 = chacha20_block(key, 0, nonce);
    let mut otk = [0u8; 32];
    otk.copy_from_slice(&block0[..32]);
    zeroize_bytes(&mut block0);
    let expected_tag = poly1305_aead_tag(&otk, aad, ciphertext);
    zeroize_bytes(&mut otk);
    if !constant_time_eq(&expected_tag, recv_tag) {
        return None;
    }

    let mut plain = ciphertext.to_vec();
    chacha20_xor(key, 1, nonce, &mut plain);
    Some(plain)
}

// ── TV Power Protocol V2 Auth Proof & Per-Session AEAD Cipher ───────────────

pub fn compute_auth_proof(
    token: &str,
    client_nonce: &[u8; 16],
    server_nonce: &[u8; 16],
) -> [u8; 32] {
    hmac_sha256(
        token.as_bytes(),
        &[b"TVPOWER_AUTH_V2", client_nonce, server_nonce],
    )
}

/// Computes an 8-byte truncated HMAC-SHA256 authentication tag over a V2 UDP datagram body.
pub fn compute_udp_tag(udp_mac_key: &[u8; 32], body: &[u8]) -> [u8; 8] {
    let full = hmac_sha256(udp_mac_key, &[body]);
    let mut tag = [0u8; 8];
    tag.copy_from_slice(&full[..8]);
    tag
}

pub struct SessionCipher {
    rx_key: [u8; 32],
    tx_key: [u8; 32],
    udp_mac_key: [u8; 32],
    rx_counter: u64,
    tx_counter: u64,
}

impl Drop for SessionCipher {
    fn drop(&mut self) {
        zeroize_bytes(&mut self.rx_key);
        zeroize_bytes(&mut self.tx_key);
        zeroize_bytes(&mut self.udp_mac_key);
    }
}

impl SessionCipher {
    /// Server-side session cipher: decrypts with `c2s_key`, encrypts with `s2c_key`.
    pub fn for_server(token: &str, client_nonce: &[u8; 16], server_nonce: &[u8; 16]) -> Self {
        let c2s = hmac_sha256(
            token.as_bytes(),
            &[b"TVPOWER_C2S_KEY_V2", client_nonce, server_nonce],
        );
        let s2c = hmac_sha256(
            token.as_bytes(),
            &[b"TVPOWER_S2C_KEY_V2", client_nonce, server_nonce],
        );
        let udp = hmac_sha256(
            token.as_bytes(),
            &[b"TVPOWER_UDP_KEY_V2", client_nonce, server_nonce],
        );
        Self {
            rx_key: c2s,
            tx_key: s2c,
            udp_mac_key: udp,
            rx_counter: 1,
            tx_counter: 1,
        }
    }

    #[cfg(test)]
    pub fn for_client(token: &str, client_nonce: &[u8; 16], server_nonce: &[u8; 16]) -> Self {
        let c2s = hmac_sha256(
            token.as_bytes(),
            &[b"TVPOWER_C2S_KEY_V2", client_nonce, server_nonce],
        );
        let s2c = hmac_sha256(
            token.as_bytes(),
            &[b"TVPOWER_S2C_KEY_V2", client_nonce, server_nonce],
        );
        let udp = hmac_sha256(
            token.as_bytes(),
            &[b"TVPOWER_UDP_KEY_V2", client_nonce, server_nonce],
        );
        Self {
            rx_key: s2c,
            tx_key: c2s,
            udp_mac_key: udp,
            rx_counter: 1,
            tx_counter: 1,
        }
    }

    pub fn udp_mac_key(&self) -> [u8; 32] {
        self.udp_mac_key
    }

    fn nonce_and_aad(counter: u64) -> ([u8; 12], [u8; 8]) {
        let ctr_be = counter.to_be_bytes();
        let mut nonce = [0u8; 12];
        nonce[4..12].copy_from_slice(&ctr_be);
        (nonce, ctr_be)
    }

    pub fn encrypt_frame(&mut self, inner_op: u8, inner_payload: &[u8]) -> Option<Vec<u8>> {
        let ctr = self.tx_counter;
        self.tx_counter = ctr.checked_add(1)?;
        let (nonce, aad) = Self::nonce_and_aad(ctr);
        let mut plain = Vec::with_capacity(1 + inner_payload.len());
        plain.push(inner_op);
        plain.extend_from_slice(inner_payload);
        let sealed = chacha20_poly1305_seal(&self.tx_key, &nonce, &aad, &plain);
        zeroize_bytes(&mut plain);
        Some(sealed)
    }

    pub fn decrypt_frame(&mut self, sealed_payload: &[u8]) -> Option<(u8, Vec<u8>)> {
        let ctr = self.rx_counter;
        let (nonce, aad) = Self::nonce_and_aad(ctr);
        let mut plain = chacha20_poly1305_open(&self.rx_key, &nonce, &aad, sealed_payload)?;
        if plain.is_empty() {
            return None;
        }
        self.rx_counter = ctr.checked_add(1)?;
        let op = plain[0];
        let payload = plain[1..].to_vec();
        zeroize_bytes(&mut plain);
        Some((op, payload))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex_to_bytes(s: &str) -> Vec<u8> {
        let clean: String = s.chars().filter(|c| c.is_ascii_hexdigit()).collect();
        (0..clean.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&clean[i..i + 2], 16).unwrap())
            .collect()
    }

    fn bytes_to_hex(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{:02x}", b)).collect()
    }

    #[test]
    fn rfc4231_hmac_sha256_test_vector() {
        // RFC 4231 Test Case 2
        let mac = hmac_sha256(b"Jefe", &[b"what do ya want for nothing?"]);
        assert_eq!(
            bytes_to_hex(&mac),
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
        );
    }

    #[test]
    fn rfc8439_chacha20_poly1305_aead_test_vector() {
        // RFC 8439 Section 2.8.2 official AEAD test vector
        let key: [u8; 32] = hex_to_bytes(
            "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f",
        )
        .try_into()
        .unwrap();
        let nonce: [u8; 12] = hex_to_bytes("070000004041424344454647").try_into().unwrap();
        let aad = hex_to_bytes("50515253c0c1c2c3c4c5c6c7");
        let plaintext = b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";

        let expected_ct = hex_to_bytes(
            "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6\
             3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36\
             92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc\
             3ff4def08e4b7a9de576d26586cec64b6116",
        );
        let expected_tag = hex_to_bytes("1ae10b594f09e26a7e902ecbd0600691");

        let sealed = chacha20_poly1305_seal(&key, &nonce, &aad, plaintext);
        assert_eq!(&sealed[..plaintext.len()], expected_ct.as_slice());
        assert_eq!(&sealed[plaintext.len()..], expected_tag.as_slice());

        let opened = chacha20_poly1305_open(&key, &nonce, &aad, &sealed).unwrap();
        assert_eq!(opened.as_slice(), plaintext);

        // Tampering ciphertext or AAD must fail authentication
        let mut tampered = sealed.clone();
        tampered[5] ^= 0x01;
        assert!(chacha20_poly1305_open(&key, &nonce, &aad, &tampered).is_none());
        assert!(chacha20_poly1305_open(&key, &nonce, b"wrong aad", &sealed).is_none());
    }

    #[test]
    fn session_cipher_roundtrip_and_replay_rejection() {
        let token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        let cn = [0x11u8; 16];
        let sn = [0x22u8; 16];
        let mut client = SessionCipher::for_client(token, &cn, &sn);
        let mut server = SessionCipher::for_server(token, &cn, &sn);

        let f1 = client.encrypt_frame(0x23, b"secret-password!").unwrap();
        assert_eq!(
            server.decrypt_frame(&f1),
            Some((0x23, b"secret-password!".to_vec()))
        );
        // Replay of f1 must fail (counter advanced)
        assert!(server.decrypt_frame(&f1).is_none());

        // Server -> Client direction uses independent key
        let s1 = server.encrypt_frame(0x84, &[1, 2, 3, 4, 5, 6, 7, 8, 0x7F]).unwrap();
        assert_eq!(
            client.decrypt_frame(&s1),
            Some((0x84, vec![1, 2, 3, 4, 5, 6, 7, 8, 0x7F]))
        );
        // Reflection attack (feeding server ciphertext back to server) must fail
        assert!(server.decrypt_frame(&s1).is_none());

        // V2 UDP MAC tag matches across client & server and detects tampering
        let body = [0x54u8, 0x50, 1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 1, 0, 5, 0, 2, 0, 0];
        let c_tag = compute_udp_tag(&client.udp_mac_key(), &body);
        let s_tag = compute_udp_tag(&server.udp_mac_key(), &body);
        assert_eq!(c_tag, s_tag);
        let mut tampered_body = body;
        tampered_body[15] ^= 0x01;
        assert_ne!(c_tag, compute_udp_tag(&server.udp_mac_key(), &tampered_body));

        // Empty plaintext AEAD + zeroize_bytes sanity
        let mut buf = [0xAAu8; 16];
        zeroize_bytes(&mut buf);
        assert_eq!(buf, [0u8; 16]);
        let sealed_empty = chacha20_poly1305_seal(&[0x11u8; 32], &[0x22u8; 12], &[], &[]);
        assert_eq!(sealed_empty.len(), AEAD_TAG_LEN);
        assert_eq!(
            chacha20_poly1305_open(&[0x11u8; 32], &[0x22u8; 12], &[], &sealed_empty),
            Some(Vec::new())
        );
    }
}
