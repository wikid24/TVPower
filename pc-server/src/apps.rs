//! Experimental hardened PC App & Steam Game discovery and launcher.
//!
//! Security model:
//! - Clients NEVER pass arbitrary shell commands or raw file paths.
//! - The server scans local Steam libraries (`libraryfolders.vdf` + `appmanifest_*.acf`) and
//!   Start Menu `.lnk` (Windows) / `.desktop` (Linux) entries into an in-memory allowlist keyed
//!   by opaque IDs (`steam:bigpicture`, `steam:<digits>`, `app:<16-hex>`).
//! - Launch requests are validated against that allowlist and executed strictly as the
//!   logged-in standard desktop user (never elevated as LocalSystem when running as a Service).

use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

const MAX_TOTAL_APPS: usize = 250;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PcApp {
    pub id: String,
    pub name: String,
    pub kind: String, // "steam" or "app"
    pub steam_appid: Option<String>,
    pub target: String, // local path or steam:// URI (server-side only, never trusted from client)
}

pub struct AppCatalog {
    by_id: Mutex<HashMap<String, PcApp>>,
}

impl AppCatalog {
    pub fn new() -> Self {
        Self {
            by_id: Mutex::new(HashMap::new()),
        }
    }

    /// Scans Steam libraries and installed desktop apps, updates the allowlist, and returns the list.
    pub fn refresh(&self) -> Vec<PcApp> {
        let apps = discover_all_apps();
        let mut guard = self.by_id.lock().unwrap();
        guard.clear();
        for a in &apps {
            guard.insert(a.id.clone(), a.clone());
        }
        apps
    }

    /// Launches a validated, allowlisted app or Steam game ID.
    pub fn launch(&self, raw_id: &str) -> Result<String, String> {
        let id = raw_id.trim();
        if id.is_empty() || id.len() > 128 {
            return Err("Invalid app ID".into());
        }

        // Fast path for Steam URIs (strictly validated numeric appid or bigpicture)
        if id == "steam:bigpicture" {
            launch_target("steam://open/bigpicture")?;
            return Ok("Steam Big Picture".into());
        }
        if let Some(appid) = id.strip_prefix("steam:") {
            if !appid.is_empty() && appid.len() <= 12 && appid.bytes().all(|b| b.is_ascii_digit()) {
                let uri = format!("steam://rungameid/{}", appid);
                let label = {
                    let guard = self.by_id.lock().unwrap();
                    guard
                        .get(id)
                        .map(|a| a.name.clone())
                        .unwrap_or_else(|| format!("Steam App {}", appid))
                };
                launch_target(&uri)?;
                return Ok(label);
            }
            return Err("Invalid Steam app ID".into());
        }

        // Desktop app IDs must exist in the server's locally scanned allowlist
        let found = {
            let guard = self.by_id.lock().unwrap();
            guard.get(id).cloned()
        };
        let app = match found {
            Some(a) => a,
            None => {
                // Re-scan once in case the client has a pinned shortcut from a prior session
                let _ = self.refresh();
                let guard = self.by_id.lock().unwrap();
                guard
                    .get(id)
                    .cloned()
                    .ok_or_else(|| "App not found in local Start Menu / library".to_string())?
            }
        };
        launch_target(&app.target)?;
        Ok(app.name)
    }

    /// Best-effort icon bytes (PNG or JPEG, capped at 60 KB) for an allowlisted PC app or Steam game.
    /// Returns `None` gracefully when the OS or app does not expose a local icon.
    pub fn icon_bytes(&self, raw_id: &str) -> Option<Vec<u8>> {
        const MAX_ICON_BYTES: usize = 60 * 1024;
        let id = raw_id.trim();
        if id.is_empty() || id.len() > 128 {
            return None;
        }
        if id == "steam:bigpicture" {
            #[cfg(windows)]
            {
                for root in candidate_steam_roots() {
                    let exe = root.join("steam.exe");
                    if exe.exists() {
                        if let Some(png) = crate::win::extract_file_icon_png(&exe.to_string_lossy()) {
                            if png.len() <= MAX_ICON_BYTES {
                                return Some(png);
                            }
                        }
                    }
                }
            }
            return None;
        }
        if let Some(appid) = id.strip_prefix("steam:") {
            if !appid.is_empty() && appid.len() <= 12 && appid.bytes().all(|b| b.is_ascii_digit()) {
                if let Some(img) = find_steam_icon_bytes(appid, MAX_ICON_BYTES) {
                    return Some(img);
                }
            }
            return None;
        }

        let target = {
            let guard = self.by_id.lock().unwrap();
            guard.get(id).map(|a| a.target.clone())
        }
        .or_else(|| {
            let _ = self.refresh();
            let guard = self.by_id.lock().unwrap();
            guard.get(id).map(|a| a.target.clone())
        })?;

        #[cfg(windows)]
        {
            crate::win::extract_file_icon_png(&target).filter(|b| b.len() <= MAX_ICON_BYTES)
        }
        #[cfg(not(windows))]
        {
            let _ = target;
            None
        }
    }
}

fn find_steam_icon_bytes(appid: &str, max_bytes: usize) -> Option<Vec<u8>> {
    for root in candidate_steam_roots() {
        let cache = root.join("appcache").join("librarycache");
        if !cache.exists() {
            continue;
        }
        // Classic Steam cache filenames (square icon preferred, then header)
        for name in [
            format!("{}_icon.jpg", appid),
            format!("{}_icon.png", appid),
            format!("{}_header.jpg", appid),
        ] {
            let p = cache.join(name);
            if let Ok(bytes) = fs::read(&p) {
                if !bytes.is_empty() && bytes.len() <= max_bytes {
                    return Some(bytes);
                }
            }
        }
        // Newer Steam cache layout: appcache/librarycache/<appid>/<hash>.jpg (prefer smallest icon-like image)
        let sub = cache.join(appid);
        if let Ok(entries) = fs::read_dir(&sub) {
            let mut best: Option<(usize, PathBuf)> = None;
            for entry in entries.flatten() {
                let p = entry.path();
                let ext = p.extension().and_then(|s| s.to_str()).unwrap_or("").to_lowercase();
                if ext != "jpg" && ext != "jpeg" && ext != "png" {
                    continue;
                }
                let fname = p.file_name().and_then(|s| s.to_str()).unwrap_or("").to_lowercase();
                if fname.contains("library_hero") || fname.contains("blur") {
                    continue;
                }
                let Ok(meta) = entry.metadata() else { continue };
                let sz = meta.len() as usize;
                if sz == 0 || sz > max_bytes {
                    continue;
                }
                // Prefer smaller square icon images (typically 2 KB - 25 KB) over wide banners
                let score = if fname.contains("icon") { 0 } else if fname.contains("logo") { 1 } else { 2 } * 1_000_000 + sz;
                if best.as_ref().map(|(s, _)| score < *s).unwrap_or(true) {
                    best = Some((score, p));
                }
            }
            if let Some((_, p)) = best {
                if let Ok(bytes) = fs::read(&p) {
                    if !bytes.is_empty() && bytes.len() <= max_bytes {
                        return Some(bytes);
                    }
                }
            }
        }
    }
    None
}

/// Encodes raw 32-bit RGBA pixels into a valid standard PNG using uncompressed DEFLATE blocks
/// (zero external crates; ~4.2 KB for a 32x32 icon with full alpha transparency).
#[allow(dead_code)]
pub fn encode_rgba_png(width: u32, height: u32, rgba: &[u8]) -> Option<Vec<u8>> {
    let w = width as usize;
    let h = height as usize;
    if w == 0 || h == 0 || w > 128 || h > 128 || rgba.len() != w * h * 4 {
        return None;
    }
    // Raw scanlines: 1 filter byte (0 = None) + width*4 RGBA bytes per row
    let row_bytes = 1 + w * 4;
    let mut raw = Vec::with_capacity(row_bytes * h);
    for y in 0..h {
        raw.push(0u8);
        let start = y * w * 4;
        raw.extend_from_slice(&rgba[start..start + w * 4]);
    }

    // Wrap raw scanlines in a valid zlib stream with stored (uncompressed) DEFLATE blocks
    let mut zlib = Vec::with_capacity(raw.len() + 32);
    zlib.push(0x78); // CMF: deflate, 32K window
    zlib.push(0x01); // FLG: no dict, check bits valid (0x7801 % 31 == 0)
    let mut offset = 0usize;
    while offset < raw.len() {
        let chunk_len = (raw.len() - offset).min(65535);
        let is_final = offset + chunk_len >= raw.len();
        zlib.push(if is_final { 0x01 } else { 0x00 });
        let len16 = chunk_len as u16;
        zlib.extend_from_slice(&len16.to_le_bytes());
        zlib.extend_from_slice(&(!len16).to_le_bytes());
        zlib.extend_from_slice(&raw[offset..offset + chunk_len]);
        offset += chunk_len;
    }
    let adler = adler32(&raw);
    zlib.extend_from_slice(&adler.to_be_bytes());

    let mut png = Vec::with_capacity(zlib.len() + 64);
    png.extend_from_slice(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]);
    let mut ihdr = [0u8; 13];
    ihdr[0..4].copy_from_slice(&width.to_be_bytes());
    ihdr[4..8].copy_from_slice(&height.to_be_bytes());
    ihdr[8] = 8;  // bit depth
    ihdr[9] = 6;  // color type: RGBA
    ihdr[10] = 0; // compression
    ihdr[11] = 0; // filter
    ihdr[12] = 0; // interlace
    push_png_chunk(&mut png, b"IHDR", &ihdr);
    push_png_chunk(&mut png, b"IDAT", &zlib);
    push_png_chunk(&mut png, b"IEND", &[]);
    Some(png)
}

#[allow(dead_code)]
fn push_png_chunk(dst: &mut Vec<u8>, chunk_type: &[u8; 4], data: &[u8]) {
    dst.extend_from_slice(&(data.len() as u32).to_be_bytes());
    let crc_start = dst.len();
    dst.extend_from_slice(chunk_type);
    dst.extend_from_slice(data);
    let crc = crc32(&dst[crc_start..]);
    dst.extend_from_slice(&crc.to_be_bytes());
}

#[allow(dead_code)]
fn adler32(data: &[u8]) -> u32 {
    const MOD: u32 = 65521;
    let mut a: u32 = 1;
    let mut b: u32 = 0;
    for &byte in data {
        a = (a + byte as u32) % MOD;
        b = (b + a) % MOD;
    }
    (b << 16) | a
}

#[allow(dead_code)]
fn crc32(data: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &byte in data {
        crc ^= byte as u32;
        for _ in 0..8 {
            if (crc & 1) != 0 {
                crc = (crc >> 1) ^ 0xEDB8_8320;
            } else {
                crc >>= 1;
            }
        }
    }
    !crc
}

/// Encodes apps into a compact UTF-8 JSON array without external crate dependencies.
pub fn encode_apps_json(apps: &[PcApp]) -> Vec<u8> {
    let mut out = String::with_capacity(apps.len() * 64 + 16);
    out.push('[');
    for (i, app) in apps.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str("{\"id\":\"");
        push_json_escaped(&mut out, &app.id);
        out.push_str("\",\"n\":\"");
        push_json_escaped(&mut out, &app.name);
        out.push_str("\",\"k\":\"");
        push_json_escaped(&mut out, &app.kind);
        out.push('"');
        if let Some(ref sid) = app.steam_appid {
            out.push_str(",\"s\":\"");
            push_json_escaped(&mut out, sid);
            out.push('"');
        }
        out.push('}');
    }
    out.push(']');
    out.into_bytes()
}

fn push_json_escaped(dst: &mut String, s: &str) {
    for ch in s.chars() {
        match ch {
            '"' => dst.push_str("\\\""),
            '\\' => dst.push_str("\\\\"),
            '\n' => dst.push_str("\\n"),
            '\r' => dst.push_str("\\r"),
            '\t' => dst.push_str("\\t"),
            c if (c as u32) < 0x20 => {}
            c => dst.push(c),
        }
    }
}

// ── Steam VDF / ACF parsing (pure functions, unit-tested) ────────────────────

/// Extracts all library directories from Steam's `libraryfolders.vdf` (both modern `"path"`
/// entries and legacy numeric-key `"1" "D:\\SteamLibrary"` entries).
pub fn parse_library_folders_vdf(content: &str) -> Vec<PathBuf> {
    let mut paths = Vec::new();
    let mut seen = HashSet::new();
    for line in content.lines() {
        let tokens = extract_quoted_tokens(line);
        if tokens.len() < 2 {
            continue;
        }
        let key = tokens[0].trim();
        let val = tokens[1].trim();
        let is_path_entry = key.eq_ignore_ascii_case("path")
            || (!key.is_empty()
                && key.bytes().all(|b| b.is_ascii_digit())
                && (val.contains('\\') || val.contains('/') || val.contains(':')));
        if is_path_entry {
            let unescaped = {
                let s = val.replace("\\\\", "\\");
                #[cfg(windows)]
                {
                    s.replace('/', "\\")
                }
                #[cfg(not(windows))]
                {
                    s
                }
            };
            let clean = unescaped.trim();
            if !clean.is_empty() && seen.insert(clean.to_lowercase()) {
                paths.push(PathBuf::from(clean));
            }
        }
    }
    paths
}

/// Parses `(appid, name)` from a Steam `appmanifest_<appid>.acf` file.
pub fn parse_app_manifest_acf(content: &str) -> Option<(String, String)> {
    let mut appid: Option<String> = None;
    let mut name: Option<String> = None;
    for line in content.lines() {
        let tokens = extract_quoted_tokens(line);
        if tokens.len() >= 2 {
            if tokens[0].eq_ignore_ascii_case("appid") && appid.is_none() {
                let id = tokens[1].trim();
                if !id.is_empty() && id.bytes().all(|b| b.is_ascii_digit()) {
                    appid = Some(id.to_string());
                }
            } else if tokens[0].eq_ignore_ascii_case("name") && name.is_none() {
                let n = tokens[1].trim();
                if !n.is_empty() {
                    name = Some(n.to_string());
                }
            }
        }
        if appid.is_some() && name.is_some() {
            break;
        }
    }
    match (appid, name) {
        (Some(id), Some(n)) if !is_steam_tool_noise(&n) => Some((id, n)),
        _ => None,
    }
}

fn is_steam_tool_noise(name: &str) -> bool {
    let low = name.to_lowercase();
    low.contains("steamworks common redistributables")
        || low.starts_with("proton ")
        || low.starts_with("steam linux runtime")
        || low.contains("dedicated server")
        || low == "steamvr"
}

fn extract_quoted_tokens(line: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut chars = line.chars().peekable();
    while let Some(c) = chars.next() {
        if c == '"' {
            let mut tok = String::new();
            while let Some(ch) = chars.next() {
                if ch == '\\' {
                    if let Some(next) = chars.next() {
                        tok.push('\\');
                        tok.push(next);
                    }
                } else if ch == '"' {
                    break;
                } else {
                    tok.push(ch);
                }
            }
            out.push(tok);
        }
    }
    out
}

fn fnv1a_hex(input: &str) -> String {
    let mut hash: u64 = 0xcbf29ce484222325;
    for b in input.as_bytes() {
        hash ^= *b as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    format!("{:016x}", hash)
}

fn is_shortcut_noise(name: &str) -> bool {
    let low = name.to_lowercase();
    low.contains("uninstall")
        || low.contains("readme")
        || low.contains("help")
        || low.contains("manual")
        || low.contains("license")
        || low.contains("website")
        || low.contains("release notes")
        || low.contains("documentation")
        || low.contains("troubleshoot")
        || low.contains("debug")
        || low.contains("safe mode")
        || low.contains("command prompt")
}

// ── Cross-platform discovery ─────────────────────────────────────────────────

fn discover_all_apps() -> Vec<PcApp> {
    let mut result = Vec::new();
    let mut steam_games = discover_steam_games();
    steam_games.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));

    if !steam_games.is_empty() || steam_install_exists() {
        result.push(PcApp {
            id: "steam:bigpicture".into(),
            name: "Steam Big Picture".into(),
            kind: "steam".into(),
            steam_appid: None,
            target: "steam://open/bigpicture".into(),
        });
    }
    result.extend(steam_games);

    let mut desktop_apps = discover_desktop_apps();
    desktop_apps.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
    result.extend(desktop_apps);
    result.truncate(MAX_TOTAL_APPS);
    result
}

fn candidate_steam_roots() -> Vec<PathBuf> {
    let mut roots = Vec::new();
    let mut seen = HashSet::new();
    let mut push_unique = |pb: PathBuf| {
        let key = pb.to_string_lossy().to_lowercase();
        if pb.exists() && seen.insert(key) {
            roots.push(pb);
        }
    };
    #[cfg(windows)]
    {
        for pb in crate::win::steam_registry_paths() {
            push_unique(pb);
        }
        if let Ok(pf86) = std::env::var("ProgramFiles(x86)") {
            push_unique(PathBuf::from(pf86).join("Steam"));
        }
        if let Ok(pf) = std::env::var("ProgramFiles") {
            push_unique(PathBuf::from(pf).join("Steam"));
        }
        for drive in b'C'..=b'Z' {
            let d = drive as char;
            let drive_root = format!("{}:\\", d);
            if !Path::new(&drive_root).exists() {
                continue;
            }
            for rel in [
                r"Program Files (x86)\Steam",
                r"Program Files\Steam",
                r"Steam",
                r"Games\Steam",
            ] {
                push_unique(PathBuf::from(format!("{}{}", drive_root, rel)));
            }
        }
    }
    #[cfg(not(windows))]
    {
        if let Ok(home) = std::env::var("HOME") {
            let h = PathBuf::from(home);
            for rel in [
                ".local/share/Steam",
                ".steam/steam",
                ".var/app/com.valvesoftware.Steam/.local/share/Steam",
            ] {
                push_unique(h.join(rel));
            }
        }
    }
    roots
}

fn steam_install_exists() -> bool {
    !candidate_steam_roots().is_empty()
}

fn discover_steam_games() -> Vec<PcApp> {
    let mut lib_dirs = Vec::new();
    let mut seen_libs = HashSet::new();
    let mut push_lib = |pb: PathBuf| {
        let key = pb.to_string_lossy().to_lowercase();
        if pb.exists() && seen_libs.insert(key) {
            lib_dirs.push(pb);
        }
    };

    for root in candidate_steam_roots() {
        push_lib(root.clone());
        for vdf_rel in [
            PathBuf::from("steamapps").join("libraryfolders.vdf"),
            PathBuf::from("config").join("libraryfolders.vdf"),
        ] {
            let vdf = root.join(vdf_rel);
            if let Ok(text) = fs::read_to_string(&vdf) {
                for extra in parse_library_folders_vdf(&text) {
                    push_lib(extra);
                }
            }
        }
    }

    // Also scan standard SteamLibrary folders on mounted Windows drives in case VDF is in another user profile
    #[cfg(windows)]
    {
        for drive in b'C'..=b'Z' {
            let d = drive as char;
            let drive_root = format!("{}:\\", d);
            if !Path::new(&drive_root).exists() {
                continue;
            }
            for rel in [r"SteamLibrary", r"Games\SteamLibrary", r"Steam"] {
                let candidate = PathBuf::from(format!("{}{}", drive_root, rel));
                if candidate.join("steamapps").exists() {
                    push_lib(candidate);
                }
            }
        }
    }

    let mut games = Vec::new();
    let mut seen_ids = HashSet::new();
    for lib in lib_dirs {
        let steamapps = lib.join("steamapps");
        let Ok(entries) = fs::read_dir(&steamapps) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            let Some(fname) = path.file_name().and_then(|s| s.to_str()) else {
                continue;
            };
            if !(fname.starts_with("appmanifest_") && fname.ends_with(".acf")) {
                continue;
            }
            let Ok(text) = fs::read_to_string(&path) else {
                continue;
            };
            if let Some((appid, name)) = parse_app_manifest_acf(&text) {
                if seen_ids.insert(appid.clone()) {
                    games.push(PcApp {
                        id: format!("steam:{}", appid),
                        name,
                        kind: "steam".into(),
                        steam_appid: Some(appid.clone()),
                        target: format!("steam://rungameid/{}", appid),
                    });
                }
            }
        }
    }
    games
}

fn discover_desktop_apps() -> Vec<PcApp> {
    #[cfg(windows)]
    {
        discover_windows_start_menu_apps()
    }
    #[cfg(not(windows))]
    {
        discover_linux_desktop_apps()
    }
}

#[cfg(windows)]
fn discover_windows_start_menu_apps() -> Vec<PcApp> {
    let mut dirs = Vec::new();
    let common = PathBuf::from(r"C:\ProgramData\Microsoft\Windows\Start Menu\Programs");
    if common.exists() {
        dirs.push(common);
    }
    if let Ok(appdata) = std::env::var("APPDATA") {
        let user_sm = PathBuf::from(appdata).join(r"Microsoft\Windows\Start Menu\Programs");
        if user_sm.exists() && !dirs.contains(&user_sm) {
            dirs.push(user_sm);
        }
    }
    // When running as Windows Service (LocalSystem), APPDATA points to systemprofile;
    // also scan interactive users' Start Menu folders under C:\Users\*.
    if let Ok(users) = fs::read_dir(r"C:\Users") {
        for entry in users.flatten() {
            let candidate = entry
                .path()
                .join(r"AppData\Roaming\Microsoft\Windows\Start Menu\Programs");
            if candidate.exists() && !dirs.contains(&candidate) {
                dirs.push(candidate);
            }
        }
    }

    let mut apps = Vec::new();
    let mut seen_names = HashSet::new();
    for dir in dirs {
        collect_lnk_files(&dir, 0, &mut apps, &mut seen_names);
    }
    apps
}

#[cfg(windows)]
fn collect_lnk_files(dir: &Path, depth: usize, out: &mut Vec<PcApp>, seen_names: &mut HashSet<String>) {
    if depth > 3 || out.len() >= 180 {
        return;
    }
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            let folder = path
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("")
                .to_lowercase();
            if folder == "startup" || folder == "administrative tools" || folder == "windows powershell" {
                continue;
            }
            collect_lnk_files(&path, depth + 1, out, seen_names);
        } else if path
            .extension()
            .and_then(|e| e.to_str())
            .map(|e| e.eq_ignore_ascii_case("lnk"))
            .unwrap_or(false)
        {
            let Some(stem) = path.file_stem().and_then(|s| s.to_str()) else {
                continue;
            };
            let clean_name = stem.trim();
            if clean_name.is_empty() || is_shortcut_noise(clean_name) {
                continue;
            }
            let key = clean_name.to_lowercase();
            if !seen_names.insert(key) {
                continue;
            }
            let target = path.to_string_lossy().to_string();
            let id = format!("app:{}", fnv1a_hex(&target.to_lowercase()));
            out.push(PcApp {
                id,
                name: clean_name.to_string(),
                kind: "app".into(),
                steam_appid: None,
                target,
            });
        }
    }
}

#[cfg(not(windows))]
fn discover_linux_desktop_apps() -> Vec<PcApp> {
    let mut dirs = vec![PathBuf::from("/usr/share/applications")];
    if let Ok(home) = std::env::var("HOME") {
        dirs.push(PathBuf::from(home).join(".local/share/applications"));
    }
    let mut apps = Vec::new();
    let mut seen_names = HashSet::new();
    for dir in dirs {
        let Ok(entries) = fs::read_dir(dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().and_then(|s| s.to_str()) != Some("desktop") {
                continue;
            }
            let Ok(text) = fs::read_to_string(&path) else {
                continue;
            };
            let mut in_entry = false;
            let mut name: Option<String> = None;
            let mut is_app = false;
            let mut hidden = false;
            for line in text.lines() {
                let t = line.trim();
                if t.starts_with('[') {
                    in_entry = t == "[Desktop Entry]";
                    continue;
                }
                if !in_entry {
                    continue;
                }
                if t == "Type=Application" {
                    is_app = true;
                } else if t == "NoDisplay=true" || t == "Hidden=true" {
                    hidden = true;
                } else if let Some(n) = t.strip_prefix("Name=") {
                    if name.is_none() && !n.trim().is_empty() {
                        name = Some(n.trim().to_string());
                    }
                }
            }
            if is_app && !hidden {
                if let Some(n) = name {
                    if !is_shortcut_noise(&n) && seen_names.insert(n.to_lowercase()) {
                        let target = path.to_string_lossy().to_string();
                        let id = format!("app:{}", fnv1a_hex(&target));
                        apps.push(PcApp {
                            id,
                            name: n,
                            kind: "app".into(),
                            steam_appid: None,
                            target,
                        });
                    }
                }
            }
        }
    }
    apps
}

// ── Safe OS-level launching ──────────────────────────────────────────────────

fn launch_target(target: &str) -> Result<(), String> {
    #[cfg(windows)]
    {
        crate::win::launch_target_as_user(target)
    }
    #[cfg(not(windows))]
    {
        if target.ends_with(".desktop") {
            let desktop_id = Path::new(target)
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or(target);
            if std::process::Command::new("gtk-launch")
                .arg(desktop_id)
                .spawn()
                .is_ok()
            {
                return Ok(());
            }
        }
        std::process::Command::new("xdg-open")
            .arg(target)
            .spawn()
            .map(|_| ())
            .map_err(|e| format!("Failed to launch: {}", e))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_steam_library_folders_vdf() {
        let vdf = r#"
"libraryfolders"
{
	"0"
	{
		"path"		"C:\\Program Files (x86)\\Steam"
		"label"		""
	}
	"1"
	{
		"path"		"D:\\SteamLibrary"
		"label"		"Games"
	}
}
"#;
        let libs = parse_library_folders_vdf(vdf);
        assert_eq!(libs.len(), 2);
        assert_eq!(libs[0], PathBuf::from(r"C:\Program Files (x86)\Steam"));
        assert_eq!(libs[1], PathBuf::from(r"D:\SteamLibrary"));
    }

    #[test]
    fn parses_app_manifest_acf_and_filters_tools() {
        let game = r#"
"AppState"
{
	"appid"		"1091500"
	"name"		"Cyberpunk 2077"
}
"#;
        assert_eq!(
            parse_app_manifest_acf(game),
            Some(("1091500".into(), "Cyberpunk 2077".into()))
        );

        let proton = r#"
"AppState"
{
	"appid"		"2805730"
	"name"		"Proton 9.0"
}
"#;
        assert_eq!(parse_app_manifest_acf(proton), None);
    }

    #[test]
    fn encodes_compact_escaped_json() {
        let apps = vec![
            PcApp {
                id: "steam:1091500".into(),
                name: "Cyberpunk \"2077\"".into(),
                kind: "steam".into(),
                steam_appid: Some("1091500".into()),
                target: "steam://rungameid/1091500".into(),
            },
            PcApp {
                id: "app:0123456789abcdef".into(),
                name: "Spotify".into(),
                kind: "app".into(),
                steam_appid: None,
                target: r"C:\Spotify.lnk".into(),
            },
        ];
        let json = String::from_utf8(encode_apps_json(&apps)).unwrap();
        assert_eq!(
            json,
            r#"[{"id":"steam:1091500","n":"Cyberpunk \"2077\"","k":"steam","s":"1091500"},{"id":"app:0123456789abcdef","n":"Spotify","k":"app"}]"#
        );
    }

    #[test]
    fn rejects_invalid_steam_ids() {
        let cat = AppCatalog::new();
        assert!(cat.launch("steam:123;calc").is_err());
        assert!(cat.launch("cmd.exe /c whoami").is_err());
        assert!(cat.launch("").is_err());
    }

    #[test]
    fn encodes_valid_rgba_png_header_and_chunks() {
        let rgba = vec![255u8, 0, 128, 255, 0, 255, 0, 128, 0, 0, 255, 255, 255, 255, 255, 0];
        let png = encode_rgba_png(2, 2, &rgba).expect("valid 2x2 png");
        assert_eq!(&png[0..8], &[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]);
        assert_eq!(&png[12..16], b"IHDR");
        assert!(png.windows(4).any(|w| w == b"IDAT"));
        assert!(png.ends_with(&[0, 0, 0, 0, b'I', b'E', b'N', b'D', 0xAE, 0x42, 0x60, 0x82]));
    }
}
