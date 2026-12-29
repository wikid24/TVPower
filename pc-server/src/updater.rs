//! Zero-dependency GitHub Releases version checker & binary downloader.
//! - Windows: native WinHTTP (OS TLS, system proxy, follows redirects, 0 crates).
//! - Linux: `curl -fsSL` with automatic `wget --https-only` fallback (stock Ubuntu Desktop ships `wget` without `curl`, 0 crates).

use std::io::Write;
use std::path::Path;

pub const CURRENT_VERSION: &str = env!("CARGO_PKG_VERSION");
pub const LATEST_RELEASE_API_URL: &str =
    "https://api.github.com/repos/wikid24/TVPower/releases/latest";
pub const RELEASES_PAGE_URL: &str = "https://github.com/wikid24/TVPower/releases";

#[derive(Debug, Clone)]
pub struct ReleaseInfo {
    pub version: String,
    #[allow(dead_code)]
    pub tag: String,
    pub html_url: String,
    pub assets: Vec<(String, String)>, // (name, browser_download_url)
}

impl ReleaseInfo {
    pub fn find_asset(&self, pred: impl Fn(&str) -> bool) -> Option<(&str, &str)> {
        self.assets
            .iter()
            .find(|(n, _)| pred(n))
            .map(|(n, u)| (n.as_str(), u.as_str()))
    }
}

/// Returns true if `remote` (e.g. "v1.46.0") is strictly newer than `current` (e.g. "1.45.2").
pub fn is_newer(remote: &str, current: &str) -> bool {
    let r = parse_semver(remote);
    let c = parse_semver(current);
    let max_len = r.len().max(c.len());
    for i in 0..max_len {
        let rv = r.get(i).copied().unwrap_or(0);
        let cv = c.get(i).copied().unwrap_or(0);
        if rv != cv {
            return rv > cv;
        }
    }
    false
}

fn parse_semver(raw: &str) -> Vec<u32> {
    let trimmed = raw.trim();
    let without_prefix = trimmed
        .strip_prefix("server-v")
        .or_else(|| trimmed.strip_prefix("server-V"))
        .or_else(|| trimmed.strip_prefix("server-"))
        .unwrap_or(trimmed);
    let s = without_prefix
        .trim_start_matches('v')
        .trim_start_matches('V')
        .split(['-', '+'])
        .next()
        .unwrap_or("");
    if s.is_empty() {
        return Vec::new();
    }
    s.split('.').map(|p| p.parse::<u32>().unwrap_or(0)).collect()
}

/// Minimal escape-aware extractor for a unified GitHub Release JSON object.
/// Determines PC Server's own version independently of the Android version or Git tag:
///   1. PC Server asset filenames (`tvpower-server-windows-x86_64-<ver>.exe`,
///      `tvpower-server_<ver>_amd64.deb`, `TVPower-Server-<ver>-x86_64.AppImage`,
///      `tvpower-server-<ver>-1-x86_64.pkg.tar.zst`, `tvpower-server-<ver>-1.x86_64.rpm`)
///   2. `PC Server: v<ver>` marker in the release body
///   3. Fallback to `tag_name`
pub fn parse_github_release(json: &str) -> Option<ReleaseInfo> {
    let tag = find_top_json_string(json, "tag_name")?;
    let body = find_top_json_string(json, "body").unwrap_or_default();
    let html_url =
        find_top_json_string(json, "html_url").unwrap_or_else(|| RELEASES_PAGE_URL.to_string());

    let mut assets = Vec::new();
    if let Some(assets_pos) = find_top_json_array_key(json, "assets") {
        let slice = &json[assets_pos..];
        if let Some(arr_start) = slice.find('[') {
            let mut rest = &slice[arr_start + 1..];
            loop {
                let next_brace = rest.find('{').unwrap_or(usize::MAX);
                let next_bracket = rest.find(']').unwrap_or(usize::MAX);
                if next_brace == usize::MAX || next_bracket < next_brace {
                    break;
                }
                rest = &rest[next_brace + 1..];
                let mut depth = 1i32;
                let mut in_str = false;
                let mut esc = false;
                let mut obj_end = None;
                for (i, ch) in rest.char_indices() {
                    if in_str {
                        if esc {
                            esc = false;
                        } else if ch == '\\' {
                            esc = true;
                        } else if ch == '"' {
                            in_str = false;
                        }
                    } else {
                        match ch {
                            '"' => in_str = true,
                            '{' => depth += 1,
                            '}' => {
                                depth -= 1;
                                if depth == 0 {
                                    obj_end = Some(i);
                                    break;
                                }
                            }
                            _ => {}
                        }
                    }
                }
                let Some(end) = obj_end else { break };
                let obj = &rest[..end];
                if let (Some(name), Some(url)) = (
                    find_top_json_string(obj, "name"),
                    find_top_json_string(obj, "browser_download_url"),
                ) {
                    assets.push((name, url));
                }
                rest = &rest[end + 1..];
            }
        }
    }

    let version = extract_server_version_from_assets(&assets)
        .or_else(|| extract_server_version_from_body(&body))
        .unwrap_or_else(|| {
            tag.trim()
                .strip_prefix("server-v")
                .or_else(|| tag.trim().strip_prefix("server-V"))
                .or_else(|| tag.trim().strip_prefix("server-"))
                .unwrap_or(tag.trim())
                .trim_start_matches(['v', 'V'])
                .to_string()
        });
    if version.is_empty() {
        return None;
    }

    Some(ReleaseInfo {
        version,
        tag,
        html_url,
        assets,
    })
}

/// Extracts a dotted version string (e.g. `2.0.0` or `2.1`) from any PC Server release asset name.
fn extract_server_version_from_assets(assets: &[(String, String)]) -> Option<String> {
    for (name, _) in assets {
        let lower = name.to_ascii_lowercase();
        if !lower.contains("tvpower-server") {
            continue;
        }
        // Check known versioned asset patterns:
        //   tvpower-server-windows-x86_64-2.0.0.exe
        //   tvpower-server-macos-universal-2.5.3.dmg
        //   tvpower-server_2.0.0_amd64.deb
        //   TVPower-Server-2.0.0-x86_64.AppImage
        //   tvpower-server-2.0.0-1-x86_64.pkg.tar.zst
        //   tvpower-server-2.0.0-1.x86_64.rpm
        let candidate_rest = lower
            .strip_prefix("tvpower-server-windows-x86_64-")
            .or_else(|| lower.strip_prefix("tvpower-server-windows-x86_64_"))
            .or_else(|| lower.strip_prefix("tvpower-server-macos-universal-"))
            .or_else(|| lower.strip_prefix("tvpower-server-macos-"))
            .or_else(|| lower.strip_prefix("tvpower-server_"))
            .or_else(|| lower.strip_prefix("tvpower-server-"));
        if let Some(rest) = candidate_rest {
            let rest = rest.trim_start_matches('v');
            if let Some(ver) = take_leading_semver(rest) {
                return Some(ver);
            }
        }
    }
    None
}

/// Extracts `<ver>` from a `PC Server: v<ver>` line in the GitHub release body.
fn extract_server_version_from_body(body: &str) -> Option<String> {
    let lower = body.to_ascii_lowercase();
    let idx = lower.find("pc server:")?;
    let after = body[idx + "pc server:".len()..].trim_start();
    let after = after.trim_start_matches(['v', 'V', '*', '`', ' ']);
    take_leading_semver(after)
}

/// Reads a leading dotted numeric version like `2.0` or `2.0.1` (must contain at least one dot).
fn take_leading_semver(s: &str) -> Option<String> {
    let mut end = 0usize;
    let bytes = s.as_bytes();
    while end < bytes.len() && (bytes[end].is_ascii_digit() || bytes[end] == b'.') {
        end += 1;
    }
    let candidate = s[..end].trim_end_matches('.');
    if candidate.contains('.')
        && candidate
            .split('.')
            .all(|part| !part.is_empty() && part.chars().all(|c| c.is_ascii_digit()))
    {
        Some(candidate.to_string())
    } else {
        None
    }
}

/// Finds the first `"key": "value"` at brace-depth 0 inside `src`.
fn find_top_json_string(src: &str, key: &str) -> Option<String> {
    let bytes = src.as_bytes();
    let mut i = 0usize;
    let mut depth = 0i32;
    while i < bytes.len() {
        match bytes[i] {
            b'{' | b'[' => {
                depth += 1;
                i += 1;
            }
            b'}' | b']' => {
                depth -= 1;
                i += 1;
            }
            b'"' => {
                let (s, next_i) = parse_json_string(src, i)?;
                i = next_i;
                // Only match keys at the root object level (depth 0 or 1 for full JSON doc)
                if depth <= 1 && s == key {
                    while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                        i += 1;
                    }
                    if i < bytes.len() && bytes[i] == b':' {
                        i += 1;
                        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                            i += 1;
                        }
                        if i < bytes.len() && bytes[i] == b'"' {
                            let (val, _) = parse_json_string(src, i)?;
                            return Some(val);
                        }
                    }
                }
            }
            _ => i += 1,
        }
    }
    None
}

fn parse_json_string(src: &str, start_quote: usize) -> Option<(String, usize)> {
    let mut out = String::new();
    let mut chars = src[start_quote + 1..].char_indices();
    while let Some((off, ch)) = chars.next() {
        match ch {
            '"' => return Some((out, start_quote + 1 + off + 1)),
            '\\' => {
                let (_, esc) = chars.next()?;
                match esc {
                    '"' => out.push('"'),
                    '\\' => out.push('\\'),
                    '/' => out.push('/'),
                    'n' => out.push('\n'),
                    'r' => out.push('\r'),
                    't' => out.push('\t'),
                    other => out.push(other),
                }
            }
            other => out.push(other),
        }
    }
    None
}

const MAX_API_BYTES: usize = 1024 * 1024; // 1 MiB
const MAX_DOWNLOAD_BYTES: usize = 32 * 1024 * 1024; // 32 MiB

/// Verifies that a URL uses HTTPS on an official GitHub domain (blocking userinfo tricks,
/// HTTP downgrades, and third-party redirect/asset hosts).
pub fn is_trusted_github_url(url: &str) -> bool {
    if url.chars().any(|c| c.is_whitespace() || c.is_control()) {
        return false;
    }
    let Some(rest) = url.strip_prefix("https://") else {
        return false;
    };
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    if authority.is_empty()
        || authority.contains('@')
        || authority.contains('\\')
    {
        return false;
    }
    let (host, port_ok) = match authority.rsplit_once(':') {
        Some((h, p)) => (h, p == "443"),
        None => (authority, true),
    };
    if !port_ok
        || host.is_empty()
        || host.contains("..")
        || !host.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-')
    {
        return false;
    }
    let h = host.to_ascii_lowercase();
    matches!(
        h.as_str(),
        "github.com"
            | "api.github.com"
            | "objects.githubusercontent.com"
            | "release-assets.githubusercontent.com"
            | "github-releases.githubusercontent.com"
            | "raw.githubusercontent.com"
    )
}

/// Finds the byte offset of a top-level JSON key whose value is an array (ignoring mentions inside strings).
fn find_top_json_array_key(json: &str, key: &str) -> Option<usize> {
    let target = format!("\"{}\"", key);
    let bytes = json.as_bytes();
    let mut i = 0usize;
    let mut depth = 0i32;
    while i < bytes.len() {
        match bytes[i] {
            b'{' | b'[' => {
                depth += 1;
                i += 1;
            }
            b'}' | b']' => {
                depth -= 1;
                i += 1;
            }
            b'"' => {
                let start = i;
                i += 1;
                while i < bytes.len() {
                    if bytes[i] == b'\\' {
                        i = (i + 2).min(bytes.len());
                    } else if bytes[i] == b'"' {
                        i += 1;
                        break;
                    } else {
                        i += 1;
                    }
                }
                if depth == 1 && json.get(start..i) == Some(target.as_str()) {
                    let mut j = i;
                    while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                        j += 1;
                    }
                    if j < bytes.len() && bytes[j] == b':' {
                        j += 1;
                        while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                            j += 1;
                        }
                        if j < bytes.len() && bytes[j] == b'[' {
                            return Some(j);
                        }
                    }
                }
            }
            _ => i += 1,
        }
    }
    None
}

pub fn fetch_latest_release() -> Result<ReleaseInfo, String> {
    let bytes = https_get_bytes(LATEST_RELEASE_API_URL, true, MAX_API_BYTES)?;
    let text = String::from_utf8(bytes).map_err(|e| e.to_string())?;
    parse_github_release(&text)
        .ok_or_else(|| "Unexpected response from GitHub Releases API".into())
}

#[allow(dead_code)]
pub fn download_to_file(url: &str, dest: &Path) -> Result<usize, String> {
    download_to_file_verified(url, dest, None)
}

/// Parses a `SHA256SUMS` manifest (`<64-hex>  <filename>`) and returns the expected lowercase
/// hex digest for `asset_name`, if listed.
pub fn find_expected_sha256(manifest: &str, asset_name: &str) -> Option<String> {
    for line in manifest.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let Some((hash, rest)) = trimmed.split_once(char::is_whitespace) else {
            continue;
        };
        let name = rest.trim_start();
        if name.is_empty() {
            continue;
        }
        let clean_name = name.trim_start_matches('*');
        let base_name = std::path::Path::new(clean_name)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(clean_name);
        if base_name == asset_name
            && hash.len() == 64
            && hash.bytes().all(|b| b.is_ascii_hexdigit())
        {
            return Some(hash.to_ascii_lowercase());
        }
    }
    None
}

fn sha256_hex(data: &[u8]) -> String {
    let digest = crate::crypto::sha256(data);
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(64);
    for b in digest {
        s.push(HEX[(b >> 4) as usize] as char);
        s.push(HEX[(b & 0x0F) as usize] as char);
    }
    s
}

/// Downloads a GitHub Release asset and verifies its SHA-256 digest against the release's
/// `SHA256SUMS.txt` (or `SHA256SUMS-macos.txt` for macOS assets) whenever a checksum manifest
/// is published on that release. Fails closed if a manifest exists but omits or disagrees with
/// `asset_name`.
pub fn download_and_verify_asset(
    info: &ReleaseInfo,
    asset_name: &str,
    url: &str,
    dest: &Path,
) -> Result<usize, String> {
    let manifest_asset = if asset_name.ends_with(".dmg") || asset_name.ends_with(".tar.gz") {
        info.find_asset(|n| n == "SHA256SUMS-macos.txt")
            .or_else(|| info.find_asset(|n| n == "SHA256SUMS.txt"))
    } else {
        info.find_asset(|n| n == "SHA256SUMS.txt")
    };
    let expected_sha = if let Some((_, sums_url)) = manifest_asset {
        let raw = https_get_bytes(sums_url, false, 64 * 1024)?;
        let text = String::from_utf8(raw)
            .map_err(|_| "Release SHA256SUMS manifest is not valid UTF-8".to_string())?;
        let expected = find_expected_sha256(&text, asset_name).ok_or_else(|| {
            format!("Release SHA256SUMS manifest does not list {}", asset_name)
        })?;
        Some(expected)
    } else {
        None
    };
    download_to_file_verified(url, dest, expected_sha.as_deref())
}

fn download_to_file_verified(
    url: &str,
    dest: &Path,
    expected_sha256_hex: Option<&str>,
) -> Result<usize, String> {
    if !is_trusted_github_url(url) {
        return Err("Refusing to download update from untrusted URL".into());
    }
    let bytes = https_get_bytes(url, false, MAX_DOWNLOAD_BYTES)?;
    if bytes.len() < 16 * 1024 {
        return Err("Downloaded file looks unexpectedly small".into());
    }
    if let Some(expected) = expected_sha256_hex {
        let actual = sha256_hex(&bytes);
        if !crate::auth::constant_time_eq(actual.as_bytes(), expected.as_bytes()) {
            return Err("Downloaded update failed SHA-256 integrity verification".into());
        }
    }
    let nonce = &crate::auth::generate_secret_hex()[..12];
    let file_stem = dest
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("tvpower-update");
    let part_path = dest.with_file_name(format!(".{}.{}.part", file_stem, nonce));
    let write_res = (|| -> Result<(), String> {
        let mut f = std::fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&part_path)
            .map_err(|e| format!("Failed creating {}: {}", part_path.display(), e))?;
        f.write_all(&bytes)
            .map_err(|e| format!("Failed writing {}: {}", part_path.display(), e))?;
        f.sync_all()
            .map_err(|e| format!("Failed syncing {}: {}", part_path.display(), e))?;
        Ok(())
    })();
    if let Err(e) = write_res {
        let _ = std::fs::remove_file(&part_path);
        return Err(e);
    }
    #[cfg(windows)]
    if dest.exists() {
        let _ = std::fs::remove_file(dest);
    }
    if let Err(e) = std::fs::rename(&part_path, dest) {
        let _ = std::fs::remove_file(&part_path);
        return Err(format!("Failed moving update into {}: {}", dest.display(), e));
    }
    Ok(bytes.len())
}

// ── Windows WinHTTP zero-dependency HTTPS client ─────────────────────────────

#[cfg(windows)]
fn https_get_bytes(url: &str, github_api: bool, max_bytes: usize) -> Result<Vec<u8>, String> {
    use core::ffi::c_void;
    use core::ptr::{null, null_mut};

    if !is_trusted_github_url(url) {
        return Err("Refusing request to untrusted URL".into());
    }

    #[allow(clippy::upper_case_acronyms)]
    type HINTERNET = *mut c_void;
    #[allow(clippy::upper_case_acronyms)]
    type BOOL = i32;

    const WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY: u32 = 4;
    const WINHTTP_FLAG_SECURE: u32 = 0x0080_0000;
    const WINHTTP_QUERY_STATUS_CODE: u32 = 19;
    const WINHTTP_QUERY_FLAG_NUMBER: u32 = 0x2000_0000;
    const WINHTTP_OPTION_URL: u32 = 34;
    const WINHTTP_OPTION_REDIRECT_POLICY: u32 = 88;
    const WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP: u32 = 1;

    #[link(name = "winhttp")]
    extern "system" {
        fn WinHttpOpen(
            pszAgentW: *const u16,
            dwAccessType: u32,
            pszProxyW: *const u16,
            pszProxyBypassW: *const u16,
            dwFlags: u32,
        ) -> HINTERNET;
        fn WinHttpSetTimeouts(
            hInternet: HINTERNET,
            nResolveTimeout: i32,
            nConnectTimeout: i32,
            nSendTimeout: i32,
            nReceiveTimeout: i32,
        ) -> BOOL;
        fn WinHttpConnect(
            hSession: HINTERNET,
            pswzServerName: *const u16,
            nServerPort: u16,
            dwReserved: u32,
        ) -> HINTERNET;
        fn WinHttpOpenRequest(
            hConnect: HINTERNET,
            pwszVerb: *const u16,
            pwszObjectName: *const u16,
            pwszVersion: *const u16,
            pwszReferrer: *const u16,
            ppwszAcceptTypes: *const *const u16,
            dwFlags: u32,
        ) -> HINTERNET;
        fn WinHttpSetOption(
            hInternet: HINTERNET,
            dwOption: u32,
            lpBuffer: *const c_void,
            dwBufferLength: u32,
        ) -> BOOL;
        fn WinHttpQueryOption(
            hInternet: HINTERNET,
            dwOption: u32,
            lpBuffer: *mut c_void,
            lpdwBufferLength: *mut u32,
        ) -> BOOL;
        fn WinHttpAddRequestHeaders(
            hRequest: HINTERNET,
            lpszHeaders: *const u16,
            dwHeadersLength: u32,
            dwModifiers: u32,
        ) -> BOOL;
        fn WinHttpSendRequest(
            hRequest: HINTERNET,
            lpszHeaders: *const u16,
            dwHeadersLength: u32,
            lpOptional: *mut c_void,
            dwOptionalLength: u32,
            dwTotalLength: u32,
            dwContext: usize,
        ) -> BOOL;
        fn WinHttpReceiveResponse(hRequest: HINTERNET, lpReserved: *mut c_void) -> BOOL;
        fn WinHttpQueryHeaders(
            hRequest: HINTERNET,
            dwInfoLevel: u32,
            pwszName: *const u16,
            lpBuffer: *mut c_void,
            lpdwBufferLength: *mut u32,
            lpdwIndex: *mut u32,
        ) -> BOOL;
        fn WinHttpReadData(
            hRequest: HINTERNET,
            lpBuffer: *mut c_void,
            dwNumberOfBytesToRead: u32,
            lpdwNumberOfBytesRead: *mut u32,
        ) -> BOOL;
        fn WinHttpCloseHandle(hInternet: HINTERNET) -> BOOL;
    }

    use crate::platform::to_wide as wide;

    let stripped = url
        .strip_prefix("https://")
        .ok_or_else(|| "Only HTTPS URLs are supported".to_string())?;
    let (host_port, path) = match stripped.find('/') {
        Some(idx) => (&stripped[..idx], &stripped[idx..]),
        None => (stripped, "/"),
    };
    let (host, port) = match host_port.rsplit_once(':') {
        Some((h, p)) => (h, p.parse::<u16>().unwrap_or(443)),
        None => (host_port, 443u16),
    };

    unsafe {
        let agent = wide(&format!("TVPower-Server/{}", CURRENT_VERSION));
        let h_session = WinHttpOpen(
            agent.as_ptr(),
            WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
            null(),
            null(),
            0,
        );
        if h_session.is_null() {
            return Err("WinHttpOpen failed".into());
        }
        // Bound DNS/connect/send/receive so stalled networks can never wedge the update thread
        WinHttpSetTimeouts(h_session, 10_000, 10_000, 15_000, 30_000);

        let host_w = wide(host);
        let h_connect = WinHttpConnect(h_session, host_w.as_ptr(), port, 0);
        if h_connect.is_null() {
            WinHttpCloseHandle(h_session);
            return Err(format!("Could not connect to {}", host));
        }

        let verb_w = wide("GET");
        let path_w = wide(path);
        let h_req = WinHttpOpenRequest(
            h_connect,
            verb_w.as_ptr(),
            path_w.as_ptr(),
            null(),
            null(),
            null(),
            WINHTTP_FLAG_SECURE,
        );
        if h_req.is_null() {
            WinHttpCloseHandle(h_connect);
            WinHttpCloseHandle(h_session);
            return Err("WinHttpOpenRequest failed".into());
        }

        // Prevent HTTPS -> HTTP downgrade on redirects
        let redir_policy: u32 = WINHTTP_OPTION_REDIRECT_POLICY_DISALLOW_HTTPS_TO_HTTP;
        WinHttpSetOption(
            h_req,
            WINHTTP_OPTION_REDIRECT_POLICY,
            (&redir_policy as *const u32) as *const c_void,
            core::mem::size_of::<u32>() as u32,
        );

        if github_api {
            let hdr = wide("Accept: application/vnd.github+json\r\n");
            WinHttpAddRequestHeaders(h_req, hdr.as_ptr(), u32::MAX, 0x2000_0000);
        }

        let sent = WinHttpSendRequest(h_req, null(), 0, null_mut(), 0, 0, 0) != 0
            && WinHttpReceiveResponse(h_req, null_mut()) != 0;
        if !sent {
            WinHttpCloseHandle(h_req);
            WinHttpCloseHandle(h_connect);
            WinHttpCloseHandle(h_session);
            return Err("Network request to GitHub failed — check internet connection".into());
        }

        // Fail closed: verify the final post-redirect URL stayed on a trusted GitHub HTTPS domain.
        let mut final_url_bytes: u32 = 0;
        WinHttpQueryOption(h_req, WINHTTP_OPTION_URL, null_mut(), &mut final_url_bytes);
        if final_url_bytes < 2 {
            WinHttpCloseHandle(h_req);
            WinHttpCloseHandle(h_connect);
            WinHttpCloseHandle(h_session);
            return Err("Could not verify post-redirect download URL".into());
        }
        let mut url_buf = vec![0u16; (final_url_bytes as usize) / 2 + 1];
        if WinHttpQueryOption(
            h_req,
            WINHTTP_OPTION_URL,
            url_buf.as_mut_ptr() as *mut c_void,
            &mut final_url_bytes,
        ) == 0
        {
            WinHttpCloseHandle(h_req);
            WinHttpCloseHandle(h_connect);
            WinHttpCloseHandle(h_session);
            return Err("Could not read post-redirect download URL".into());
        }
        let nul = url_buf.iter().position(|&c| c == 0).unwrap_or(url_buf.len());
        let final_url = String::from_utf16_lossy(&url_buf[..nul]);
        if !is_trusted_github_url(&final_url) {
            WinHttpCloseHandle(h_req);
            WinHttpCloseHandle(h_connect);
            WinHttpCloseHandle(h_session);
            return Err("Refusing update redirect to untrusted domain".into());
        }

        let mut status: u32 = 0;
        let mut status_len: u32 = 4;
        WinHttpQueryHeaders(
            h_req,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            null(),
            (&mut status as *mut u32) as *mut c_void,
            &mut status_len,
            null_mut(),
        );
        if !(200..300).contains(&status) {
            WinHttpCloseHandle(h_req);
            WinHttpCloseHandle(h_connect);
            WinHttpCloseHandle(h_session);
            return Err(format!("GitHub returned HTTP {}", status));
        }

        let mut data = Vec::with_capacity(64 * 1024);
        let mut chunk = [0u8; 16 * 1024];
        loop {
            let mut read: u32 = 0;
            if WinHttpReadData(
                h_req,
                chunk.as_mut_ptr() as *mut c_void,
                chunk.len() as u32,
                &mut read,
            ) == 0
            {
                WinHttpCloseHandle(h_req);
                WinHttpCloseHandle(h_connect);
                WinHttpCloseHandle(h_session);
                return Err("Download interrupted before completion".into());
            }
            if read == 0 {
                break;
            }
            if data.len().saturating_add(read as usize) > max_bytes {
                WinHttpCloseHandle(h_req);
                WinHttpCloseHandle(h_connect);
                WinHttpCloseHandle(h_session);
                return Err("Downloaded payload exceeded maximum allowed size".into());
            }
            data.extend_from_slice(&chunk[..read as usize]);
        }

        WinHttpCloseHandle(h_req);
        WinHttpCloseHandle(h_connect);
        WinHttpCloseHandle(h_session);
        Ok(data)
    }
}

// ── Linux curl / wget HTTPS client ───────────────────────────────────────────

/// Verifies that every `Location:` redirect printed by `wget` on stderr stays on a trusted GitHub HTTPS domain.
#[allow(dead_code)]
fn verify_wget_redirects(stderr: &str) -> Result<(), String> {
    for line in stderr.lines() {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("Location:") {
            let target = rest
                .split_whitespace()
                .next()
                .unwrap_or("");
            if !is_trusted_github_url(target) {
                return Err(format!("Refused untrusted redirect host: {}", target));
            }
        }
    }
    Ok(())
}

#[cfg(not(windows))]
fn https_get_bytes_wget(url: &str, github_api: bool, max_bytes: usize) -> Result<Vec<u8>, String> {
    use std::io::Read;
    use std::process::{Command, Stdio};
    let mut cmd = Command::new("wget");
    // Force English stderr messages so `Location:` redirect lines are never localized away.
    cmd.env("LC_ALL", "C");
    cmd.args([
        "--https-only",
        "--max-redirect=5",
        "--timeout=15",
        "--tries=1",
        "-U",
        &format!("TVPower-Server/{}", CURRENT_VERSION),
    ]);
    if github_api {
        cmd.arg("--header=Accept: application/vnd.github+json");
    }
    cmd.args(["-O", "-", "--", url]);
    cmd.stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    let mut child = cmd
        .spawn()
        .map_err(|e| format!("Could not run curl or wget to check updates: {}", e))?;
    let mut stdout = child.stdout.take().ok_or_else(|| "Missing wget stdout".to_string())?;
    let mut stderr = child.stderr.take().ok_or_else(|| "Missing wget stderr".to_string())?;

    let stderr_handle = std::thread::spawn(move || {
        let mut buf = Vec::new();
        let _ = (&mut stderr).take(64 * 1024).read_to_end(&mut buf);
        buf
    });

    // Stream stdout with a strict `max_bytes + 1` cap so unbounded responses never exhaust RAM.
    let mut data = Vec::new();
    let mut chunk = [0u8; 16 * 1024];
    let mut exceeded = false;
    loop {
        match stdout.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => {
                if data.len().saturating_add(n) > max_bytes {
                    exceeded = true;
                    let _ = child.kill();
                    break;
                }
                data.extend_from_slice(&chunk[..n]);
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(_) => {
                let _ = child.kill();
                break;
            }
        }
    }
    drop(stdout);
    let status = child.wait().map_err(|e| format!("wget wait failed: {}", e))?;
    let stderr_bytes = stderr_handle.join().unwrap_or_default();
    let stderr_text = String::from_utf8_lossy(&stderr_bytes);

    if exceeded {
        return Err("Downloaded payload exceeded maximum allowed size".into());
    }
    if !status.success() {
        return Err(format!("Download failed: {}", stderr_text.trim()));
    }
    verify_wget_redirects(&stderr_text)?;
    Ok(data)
}

#[cfg(not(windows))]
fn https_get_bytes(url: &str, github_api: bool, max_bytes: usize) -> Result<Vec<u8>, String> {
    use std::process::Command;
    if !is_trusted_github_url(url) {
        return Err("Refusing request to untrusted URL".into());
    }
    let marker = "\n__TVPOWER_EFFECTIVE_URL__:";
    let mut cmd = Command::new("curl");
    cmd.args([
        "-fsSL",
        "--proto",
        "=https",
        "--proto-redir",
        "=https",
        "--max-filesize",
        &max_bytes.to_string(),
        "--connect-timeout",
        "10",
        "--max-time",
        "60",
        "-w",
        &format!("{}%{{url_effective}}", marker),
        "-A",
        &format!("TVPower-Server/{}", CURRENT_VERSION),
    ]);
    if github_api {
        cmd.args(["-H", "Accept: application/vnd.github+json"]);
    }
    cmd.arg("--");
    cmd.arg(url);
    let out = match cmd.output() {
        Ok(o) => o,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            return https_get_bytes_wget(url, github_api, max_bytes);
        }
        Err(e) => return Err(format!("Could not run curl to check updates: {}", e)),
    };
    if !out.status.success() {
        return Err(format!(
            "Download failed: {}",
            String::from_utf8_lossy(&out.stderr).trim()
        ));
    }
    let marker_bytes = marker.as_bytes();
    let split_pos = out
        .stdout
        .windows(marker_bytes.len())
        .rposition(|w| w == marker_bytes)
        .ok_or_else(|| "Could not verify post-redirect download URL".to_string())?;
    let effective_url = std::str::from_utf8(&out.stdout[split_pos + marker_bytes.len()..])
        .unwrap_or("")
        .trim();
    if !is_trusted_github_url(effective_url) {
        return Err(format!("Refused untrusted redirect host: {}", effective_url));
    }
    let body = out.stdout[..split_pos].to_vec();
    if body.len() > max_bytes {
        return Err("Downloaded payload exceeded maximum allowed size".into());
    }
    Ok(body)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wget_redirect_verification_enforces_trusted_github_hosts() {
        let ok_log = "--2026-12-26--  https://github.com/wikid24/TVPower/releases/latest\n\
            HTTP request sent, awaiting response... 302 Found\n\
            Location: https://objects.githubusercontent.com/github-production-release-asset/foo [following]\n\
            200 OK\n";
        assert!(verify_wget_redirects(ok_log).is_ok());

        let evil_log = "HTTP request sent, awaiting response... 302 Found\n\
            Location: https://evil.example.com/payload.deb [following]\n";
        assert!(verify_wget_redirects(evil_log).is_err());

        let downgrade_log = "Location: http://github.com/wikid24/TVPower [following]\n";
        assert!(verify_wget_redirects(downgrade_log).is_err());
    }

    #[test]
    fn trusted_github_url_validation() {
        assert!(is_trusted_github_url(LATEST_RELEASE_API_URL));
        assert!(is_trusted_github_url(
            "https://github.com/wikid24/TVPower/releases/download/v2026.12.3/tvpower-server.exe"
        ));
        assert!(is_trusted_github_url(
            "https://objects.githubusercontent.com/github-production-release-asset/foo"
        ));
        assert!(!is_trusted_github_url("http://github.com/wikid24/TVPower"));
        assert!(!is_trusted_github_url("https://github.com.evil.com/x.exe"));
        assert!(!is_trusted_github_url("https://github.com@evil.com/x.exe"));
        assert!(!is_trusted_github_url("https://evil.com\\.githubusercontent.com/x.exe"));
        assert!(!is_trusted_github_url("https://github.com/wikid24/TVPower/a b.exe"));
        assert!(!is_trusted_github_url("https://evil.com/tvpower-server.exe"));
    }

    #[test]
    fn semver_comparison_works() {
        assert!(is_newer("v1.46.0", "1.45.2"));
        assert!(is_newer("1.46.10", "1.46.2"));
        assert!(!is_newer("v1.46.0", "1.46.0"));
        assert!(!is_newer("1.45.9", "1.46.0"));
    }

    #[test]
    fn parses_github_release_json_and_assets() {
        let json = r#"{
            "tag_name": "v1.46.0",
            "html_url": "https://github.com/wikid24/TVPower/releases/tag/v1.46.0",
            "assets": [
                {
                    "name": "tvpower-server-windows-x86_64.exe",
                    "browser_download_url": "https://example.com/tvpower-server-windows-x86_64.exe"
                },
                {
                    "name": "tvpower-server_1.46.0_amd64.deb",
                    "browser_download_url": "https://example.com/tvpower-server_1.46.0_amd64.deb"
                }
            ]
        }"#;
        let info = parse_github_release(json).expect("should parse release");
        assert_eq!(info.version, "1.46.0");
        assert_eq!(info.assets.len(), 2);
        let (_, win_url) = info.find_asset(|n| n.ends_with(".exe")).unwrap();
        assert_eq!(win_url, "https://example.com/tvpower-server-windows-x86_64.exe");
        let (_, deb_url) = info.find_asset(|n| n.ends_with(".deb")).unwrap();
        assert_eq!(deb_url, "https://example.com/tvpower-server_1.46.0_amd64.deb");
    }

    #[test]
    fn unified_release_uses_independent_server_version_ignoring_android_bump() {
        let json = r#"{
            "tag_name": "v1.47.0",
            "html_url": "https://github.com/wikid24/TVPower/releases/tag/v1.47.0",
            "body": "Android App: v1.47.0\nPC Server: v2.0.0",
            "assets": [
                {
                    "name": "tvpower-android-1.47.0.apk",
                    "browser_download_url": "https://example.com/tvpower-android-1.47.0.apk"
                },
                {
                    "name": "tvpower-server-windows-x86_64-2.0.0.exe",
                    "browser_download_url": "https://example.com/tvpower-server-windows-x86_64-2.0.0.exe"
                },
                {
                    "name": "tvpower-server_2.0.0_amd64.deb",
                    "browser_download_url": "https://example.com/tvpower-server_2.0.0_amd64.deb"
                }
            ]
        }"#;
        let info = parse_github_release(json).expect("should parse unified release");
        assert_eq!(info.version, "2.0.0");
        assert!(!is_newer(&info.version, "2.0.0"));
        assert!(!is_newer(&info.version, "2.0"));
        assert!(is_newer(&info.version, "1.46.4"));
        assert_eq!(
            info.find_asset(|n| n.ends_with(".exe")).unwrap().1,
            "https://example.com/tvpower-server-windows-x86_64-2.0.0.exe"
        );
    }

    #[test]
    fn unified_release_detects_server_bump_even_when_android_version_unchanged() {
        let json = r#"{
            "tag_name": "v1.46.4-s2.1.0",
            "html_url": "https://github.com/wikid24/TVPower/releases/tag/v1.46.4-s2.1.0",
            "body": "Android App: v1.46.4\nPC Server: v2.1.0",
            "assets": [
                {
                    "name": "tvpower-android-1.46.4.apk",
                    "browser_download_url": "https://example.com/tvpower-android-1.46.4.apk"
                },
                {
                    "name": "tvpower-server-windows-x86_64-2.1.0.exe",
                    "browser_download_url": "https://example.com/tvpower-server-windows-x86_64-2.1.0.exe"
                }
            ]
        }"#;
        let info = parse_github_release(json).expect("should parse unified release");
        assert_eq!(info.version, "2.1.0");
        assert!(is_newer(&info.version, "2.0.0"));
        assert!(!is_newer(&info.version, "2.1.0"));
    }

    #[test]
    fn extracts_macos_universal_dmg_asset_version() {
        let json = r#"{
          "tag_name": "v2026.12.28.08",
          "html_url": "https://github.com/wikid24/TVPower/releases/tag/v2026.12.28.08",
          "assets": [
            {
              "name": "TVPower-Server-2.6.0-macos-universal.dmg",
              "browser_download_url": "https://github.com/wikid24/TVPower/releases/download/v2026.12.28.08/TVPower-Server-2.6.0-macos-universal.dmg"
            }
          ]
        }"#;
        let info = parse_github_release(json).expect("should parse macos dmg release");
        assert_eq!(info.version, "2.6.0");
        assert!(info.find_asset(|n| n.ends_with(".dmg")).is_some());
    }

    #[test]
    fn malformed_trailing_backslash_json_does_not_panic() {
        assert_eq!(find_top_json_array_key(r#"{"assets":\"#, "assets"), None);
        assert_eq!(find_top_json_array_key("{\"a\\", "assets"), None);
        let parsed = parse_github_release("{\"tag_name\":\"v2.7.1\",\"assets\\");
        assert!(parsed.map(|r| r.assets.is_empty()).unwrap_or(true));
    }

    #[test]
    fn parses_sha256_manifest_entries_strictly() {
        let manifest = "\
# release checksums
0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  tvpower-server-windows-x86_64-2.7.2.exe
ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789 *dist/TVPower-Server-2.7.2-macos-universal.dmg
deadbeef  bad-short-hash.exe
";
        assert_eq!(
            find_expected_sha256(manifest, "tvpower-server-windows-x86_64-2.7.2.exe").as_deref(),
            Some("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
        );
        assert_eq!(
            find_expected_sha256(manifest, "TVPower-Server-2.7.2-macos-universal.dmg").as_deref(),
            Some("abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789")
        );
        assert_eq!(find_expected_sha256(manifest, "bad-short-hash.exe"), None);
        assert_eq!(find_expected_sha256(manifest, "missing.deb"), None);
    }
}
