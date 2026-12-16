//! Zero-dependency GitHub Releases version checker & binary downloader.
//! - Windows: native WinHTTP (OS TLS, system proxy, follows redirects, 0 crates).
//! - Linux: `curl -fsSL` (standard on Linux distros, 0 crates).

use std::fs::File;
use std::io::Write;
use std::path::Path;

pub const CURRENT_VERSION: &str = env!("CARGO_PKG_VERSION");
pub const RELEASES_API_URL: &str = "https://api.github.com/repos/wikid24/TVPower/releases?per_page=30";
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

/// Walks a GitHub `/releases` JSON array and returns the highest-version non-draft,
/// non-prerelease release that includes PC Server assets (ignoring Android-only `v*` releases
/// and immune to GitHub's tag/date ordering when `v*` and `server-v*` tracks coexist).
pub fn parse_latest_server_release(json: &str) -> Option<ReleaseInfo> {
    let trimmed = json.trim();
    if trimmed.starts_with('{') {
        return parse_github_release(trimmed).filter(has_server_asset);
    }
    let arr_start = trimmed.find('[')?;
    let mut rest = &trimmed[arr_start + 1..];
    let mut best: Option<ReleaseInfo> = None;
    while let Some(obj_start) = rest.find('{') {
        rest = &rest[obj_start..];
        let end = find_matching_brace(rest)?;
        let obj = &rest[..=end];
        if !is_bool_true(obj, "draft") && !is_bool_true(obj, "prerelease") {
            if let Some(info) = parse_github_release(obj) {
                if has_server_asset(&info) {
                    let take = match &best {
                        None => true,
                        Some(cur) => is_newer(&info.version, &cur.version),
                    };
                    if take {
                        best = Some(info);
                    }
                }
            }
        }
        rest = &rest[end + 1..];
    }
    best
}

fn has_server_asset(info: &ReleaseInfo) -> bool {
    info.assets.iter().any(|(name, _)| {
        let lower = name.to_ascii_lowercase();
        lower.contains("tvpower-server")
            || lower.ends_with(".exe")
            || lower.ends_with(".deb")
            || lower.ends_with(".rpm")
            || lower.ends_with(".pkg.tar.zst")
            || lower.ends_with(".appimage")
    })
}

fn find_matching_brace(src: &str) -> Option<usize> {
    let mut depth = 0i32;
    let mut in_str = false;
    let mut esc = false;
    for (i, ch) in src.char_indices() {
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
                        return Some(i);
                    }
                }
                _ => {}
            }
        }
    }
    None
}

fn is_bool_true(obj: &str, key: &str) -> bool {
    let bytes = obj.as_bytes();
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
                let Some((s, next_i)) = parse_json_string(obj, i) else {
                    return false;
                };
                i = next_i;
                if depth <= 1 && s == key {
                    while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                        i += 1;
                    }
                    if i < bytes.len() && bytes[i] == b':' {
                        i += 1;
                        while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                            i += 1;
                        }
                        return obj[i..].starts_with("true");
                    }
                }
            }
            _ => i += 1,
        }
    }
    false
}

/// Minimal escape-aware extractor for a single GitHub Release JSON object.
pub fn parse_github_release(json: &str) -> Option<ReleaseInfo> {
    let tag = find_top_json_string(json, "tag_name")?;
    let version = tag
        .trim()
        .strip_prefix("server-v")
        .or_else(|| tag.trim().strip_prefix("server-V"))
        .or_else(|| tag.trim().strip_prefix("server-"))
        .unwrap_or(tag.trim())
        .trim_start_matches(['v', 'V'])
        .to_string();
    if version.is_empty() {
        return None;
    }
    let html_url =
        find_top_json_string(json, "html_url").unwrap_or_else(|| RELEASES_PAGE_URL.to_string());

    let mut assets = Vec::new();
    if let Some(assets_pos) = json.find("\"assets\"") {
        let slice = &json[assets_pos..];
        if let Some(arr_start) = slice.find('[') {
            let mut rest = &slice[arr_start + 1..];
            // Walk each asset object's "name" and "browser_download_url"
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

    Some(ReleaseInfo {
        version,
        tag,
        html_url,
        assets,
    })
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

pub fn fetch_latest_release() -> Result<ReleaseInfo, String> {
    let bytes = https_get_bytes(RELEASES_API_URL, true)?;
    let text = String::from_utf8(bytes).map_err(|e| e.to_string())?;
    parse_latest_server_release(&text)
        .ok_or_else(|| "No PC Server release found on GitHub".into())
}

pub fn download_to_file(url: &str, dest: &Path) -> Result<usize, String> {
    let bytes = https_get_bytes(url, false)?;
    if bytes.len() < 16 * 1024 {
        return Err("Downloaded file looks unexpectedly small".into());
    }
    let mut f = File::create(dest).map_err(|e| format!("Failed creating {}: {}", dest.display(), e))?;
    f.write_all(&bytes)
        .map_err(|e| format!("Failed writing {}: {}", dest.display(), e))?;
    Ok(bytes.len())
}

// ── Windows WinHTTP zero-dependency HTTPS client ─────────────────────────────

#[cfg(windows)]
fn https_get_bytes(url: &str, github_api: bool) -> Result<Vec<u8>, String> {
    use core::ffi::c_void;
    use core::ptr::{null, null_mut};

    type HINTERNET = *mut c_void;
    type BOOL = i32;

    const WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY: u32 = 4;
    const WINHTTP_FLAG_SECURE: u32 = 0x0080_0000;
    const WINHTTP_QUERY_STATUS_CODE: u32 = 19;
    const WINHTTP_QUERY_FLAG_NUMBER: u32 = 0x2000_0000;

    #[link(name = "winhttp")]
    extern "system" {
        fn WinHttpOpen(
            pszAgentW: *const u16,
            dwAccessType: u32,
            pszProxyW: *const u16,
            pszProxyBypassW: *const u16,
            dwFlags: u32,
        ) -> HINTERNET;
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

    fn wide(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(core::iter::once(0)).collect()
    }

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
        if status < 200 || status >= 300 {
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
                break;
            }
            if read == 0 {
                break;
            }
            data.extend_from_slice(&chunk[..read as usize]);
        }

        WinHttpCloseHandle(h_req);
        WinHttpCloseHandle(h_connect);
        WinHttpCloseHandle(h_session);
        Ok(data)
    }
}

// ── Linux curl HTTPS client ──────────────────────────────────────────────────

#[cfg(not(windows))]
fn https_get_bytes(url: &str, github_api: bool) -> Result<Vec<u8>, String> {
    use std::process::Command;
    let mut cmd = Command::new("curl");
    cmd.args([
        "-fsSL",
        "--connect-timeout",
        "10",
        "--max-time",
        "60",
        "-A",
        &format!("TVPower-Server/{}", CURRENT_VERSION),
    ]);
    if github_api {
        cmd.args(["-H", "Accept: application/vnd.github+json"]);
    }
    cmd.arg(url);
    let out = cmd
        .output()
        .map_err(|e| format!("Could not run curl to check updates: {}", e))?;
    if !out.status.success() {
        return Err(format!(
            "Download failed: {}",
            String::from_utf8_lossy(&out.stderr).trim()
        ));
    }
    Ok(out.stdout)
}

#[cfg(test)]
mod tests {
    use super::*;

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
    fn skips_android_only_releases_and_parses_server_v_tags() {
        let json = r#"[
            {
                "tag_name": "v1.47.0",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/wikid24/TVPower/releases/tag/v1.47.0",
                "assets": [
                    {
                        "name": "tvpower-android-1.47.0.apk",
                        "browser_download_url": "https://example.com/tvpower-android-1.47.0.apk"
                    }
                ]
            },
            {
                "tag_name": "server-v1.46.3",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/wikid24/TVPower/releases/tag/server-v1.46.3",
                "assets": [
                    {
                        "name": "tvpower-server-windows-x86_64.exe",
                        "browser_download_url": "https://example.com/tvpower-server-windows-x86_64.exe"
                    }
                ]
            }
        ]"#;
        let info = parse_latest_server_release(json).expect("should find server-v1.46.3");
        assert_eq!(info.version, "1.46.3");
        assert!(is_newer(&info.version, "1.46.2"));
        assert!(!is_newer(&info.version, "1.46.3"));
    }

    #[test]
    fn picks_highest_server_semver_even_when_listed_after_older_combined_release() {
        let json = r#"[
            {
                "tag_name": "v1.46.2",
                "draft": false,
                "prerelease": false,
                "assets": [
                    { "name": "tvpower-server-windows-x86_64.exe", "browser_download_url": "https://example.com/old.exe" }
                ]
            },
            {
                "tag_name": "server-v1.46.4",
                "draft": false,
                "prerelease": false,
                "assets": [
                    { "name": "tvpower-server-windows-x86_64.exe", "browser_download_url": "https://example.com/new.exe" }
                ]
            }
        ]"#;
        let info = parse_latest_server_release(json).expect("should find server-v1.46.4");
        assert_eq!(info.version, "1.46.4");
        assert_eq!(info.find_asset(|n| n.ends_with(".exe")).unwrap().1, "https://example.com/new.exe");
    }
}
