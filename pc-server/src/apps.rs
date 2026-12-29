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

const MAX_TOTAL_APPS: usize = 500;
const MAX_CACHED_ICONS: usize = 48;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PcApp {
    pub id: String,
    pub name: String,
    pub kind: String, // "steam" or "app"
    pub steam_appid: Option<String>,
    pub target: String, // local path, steam:// URI, or shell:AppsFolder\<AUMID> (server-side allowlist only)
    pub icon_path: Option<PathBuf>, // optional local PNG/JPG icon file (e.g. Microsoft Store Assets)
}

pub struct AppCatalog {
    by_id: Mutex<HashMap<String, PcApp>>,
    steam_roots: Mutex<Option<Vec<PathBuf>>>,
    icon_cache: Mutex<HashMap<String, Option<Vec<u8>>>>,
}

impl AppCatalog {
    pub fn new() -> Self {
        Self {
            by_id: Mutex::new(HashMap::new()),
            steam_roots: Mutex::new(None),
            icon_cache: Mutex::new(HashMap::new()),
        }
    }

    fn cached_steam_roots(&self) -> Vec<PathBuf> {
        {
            let guard = self.steam_roots.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(ref roots) = *guard {
                return roots.clone();
            }
        }
        let roots = candidate_steam_roots();
        *self.steam_roots.lock().unwrap_or_else(|e| e.into_inner()) = Some(roots.clone());
        roots
    }

    /// Releases cached icons, app allowlist entries, and Steam root paths when no phone is
    /// connected so idle RAM stays tiny (launch/icon lookups auto-refresh on cache miss).
    pub fn clear_caches(&self) {
        let mut icons = self.icon_cache.lock().unwrap_or_else(|e| e.into_inner());
        icons.clear();
        icons.shrink_to_fit();
        drop(icons);
        let mut by_id = self.by_id.lock().unwrap_or_else(|e| e.into_inner());
        by_id.clear();
        by_id.shrink_to_fit();
        drop(by_id);
        *self.steam_roots.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }

    /// Scans Steam libraries and installed desktop apps, updates the allowlist, and returns the list.
    pub fn refresh(&self) -> Vec<PcApp> {
        let roots = candidate_steam_roots();
        *self.steam_roots.lock().unwrap_or_else(|e| e.into_inner()) = Some(roots.clone());
        let apps = discover_all_apps_with_roots(&roots);
        let mut guard = self.by_id.lock().unwrap_or_else(|e| e.into_inner());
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
                    let guard = self.by_id.lock().unwrap_or_else(|e| e.into_inner());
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
            let guard = self.by_id.lock().unwrap_or_else(|e| e.into_inner());
            guard.get(id).cloned()
        };
        let app = match found {
            Some(a) => a,
            None => {
                // Re-scan once in case the client has a pinned shortcut from a prior session
                let _ = self.refresh();
                let guard = self.by_id.lock().unwrap_or_else(|e| e.into_inner());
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
        let id = raw_id.trim();
        if id.is_empty() || id.len() > 128 {
            return None;
        }
        {
            let cache = self.icon_cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(hit) = cache.get(id) {
                return hit.clone();
            }
        }
        let computed = self.load_icon_bytes_uncached(id);
        let mut cache = self.icon_cache.lock().unwrap_or_else(|e| e.into_inner());
        if cache.len() >= MAX_CACHED_ICONS {
            cache.clear();
        }
        cache.insert(id.to_string(), computed.clone());
        computed
    }

    fn load_icon_bytes_uncached(&self, id: &str) -> Option<Vec<u8>> {
        const MAX_ICON_BYTES: usize = 60 * 1024;
        if id == "steam:bigpicture" {
            #[cfg(windows)]
            {
                for root in self.cached_steam_roots() {
                    let exe = root.join("steam.exe");
                    if exe.exists() {
                        if let Some(png) = crate::platform::extract_file_icon_png(&exe.to_string_lossy()) {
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
                let roots = self.cached_steam_roots();
                if let Some(img) = find_steam_icon_bytes(appid, &roots, MAX_ICON_BYTES) {
                    return Some(img);
                }
            }
            return None;
        }

        let (target, icon_path) = {
            let guard = self.by_id.lock().unwrap_or_else(|e| e.into_inner());
            guard.get(id).map(|a| (a.target.clone(), a.icon_path.clone()))
        }
        .or_else(|| {
            let _ = self.refresh();
            let guard = self.by_id.lock().unwrap_or_else(|e| e.into_inner());
            guard.get(id).map(|a| (a.target.clone(), a.icon_path.clone()))
        })?;

        #[cfg(target_os = "macos")]
        {
            if target.ends_with(".app") {
                if let Some(png) = crate::platform::extract_app_icon_png(&target, MAX_ICON_BYTES) {
                    return Some(png);
                }
            }
            if let Some(ref p) = icon_path {
                let ext = p
                    .extension()
                    .and_then(|s| s.to_str())
                    .map(|s| s.to_ascii_lowercase());
                if ext.as_deref() == Some("icns") {
                    return convert_macos_icns_to_png(p, MAX_ICON_BYTES);
                }
            }
        }

        if let Some(ref p) = icon_path {
            let is_raster = matches!(
                p.extension()
                    .and_then(|s| s.to_str())
                    .map(|s| s.to_ascii_lowercase())
                    .as_deref(),
                Some("png") | Some("jpg") | Some("jpeg")
            );
            if is_raster {
                if let Some(bytes) = read_file_bounded(p, MAX_ICON_BYTES) {
                    return Some(bytes);
                }
            }
        }

        #[cfg(windows)]
        {
            if target.starts_with("shell:") {
                None
            } else {
                crate::platform::extract_file_icon_png(&target).filter(|b| b.len() <= MAX_ICON_BYTES)
            }
        }
        #[cfg(not(windows))]
        {
            let _ = target;
            None
        }
    }
}

fn read_file_bounded(path: &Path, max_bytes: usize) -> Option<Vec<u8>> {
    use std::io::Read;
    let meta = fs::metadata(path).ok()?;
    if !meta.is_file() || meta.len() == 0 || meta.len() > max_bytes as u64 {
        return None;
    }
    let file = fs::File::open(path).ok()?;
    let mut buf = Vec::with_capacity(meta.len() as usize);
    let n = file.take((max_bytes as u64) + 1).read_to_end(&mut buf).ok()?;
    if n == 0 || n > max_bytes {
        return None;
    }
    Some(buf)
}

fn find_steam_icon_bytes(appid: &str, steam_roots: &[PathBuf], max_bytes: usize) -> Option<Vec<u8>> {
    for root in steam_roots {
        let cache = root.join("appcache").join("librarycache");
        if !cache.exists() {
            continue;
        }
        // Classic Steam cache filenames (square icon preferred, then header)
        let mut fname = String::with_capacity(appid.len() + 12);
        for suffix in ["_icon.jpg", "_icon.png", "_header.jpg"] {
            fname.clear();
            fname.push_str(appid);
            fname.push_str(suffix);
            let p = cache.join(&fname);
            if let Some(bytes) = read_file_bounded(&p, max_bytes) {
                return Some(bytes);
            }
        }
        // Newer Steam cache layout: appcache/librarycache/<appid>/<hash>.jpg (prefer smallest icon-like image)
        let sub = cache.join(appid);
        if let Ok(entries) = fs::read_dir(&sub) {
            let mut best: Option<(usize, PathBuf)> = None;
            for entry in entries.flatten() {
                let p = entry.path();
                let ext = p.extension().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
                if ext != "jpg" && ext != "jpeg" && ext != "png" {
                    continue;
                }
                let fname = p.file_name().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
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
                if let Some(bytes) = read_file_bounded(&p, max_bytes) {
                    return Some(bytes);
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
    // 128x128 RGBA + filter bytes = 65,664 B; split stored DEFLATE blocks at <= 65,535 B directly
    // into `zlib` with zero intermediate `raw` Vec allocation.
    let stride = w * 4;
    let row_bytes = 1 + stride;
    let total_raw = row_bytes * h;
    let max_rows_per_block = (65535 / row_bytes).max(1);

    let mut zlib = Vec::with_capacity(total_raw + 32);
    zlib.push(0x78); // CMF: deflate, 32K window
    zlib.push(0x01); // FLG: no dict, check bits valid (0x7801 % 31 == 0)

    let mut adler_a: u32 = 1;
    let mut adler_b: u32 = 0;
    let mut y = 0usize;
    while y < h {
        let rows_in_block = (h - y).min(max_rows_per_block);
        let block_len = (rows_in_block * row_bytes) as u16;
        let is_final = y + rows_in_block >= h;
        zlib.push(if is_final { 0x01 } else { 0x00 });
        zlib.extend_from_slice(&block_len.to_le_bytes());
        zlib.extend_from_slice(&(!block_len).to_le_bytes());
        for row_idx in y..(y + rows_in_block) {
            zlib.push(0u8); // PNG filter byte 0 (None)
            let start = row_idx * stride;
            let row = &rgba[start..start + stride];
            zlib.extend_from_slice(row);
            adler32_update(&mut adler_a, &mut adler_b, &[0u8]);
            adler32_update(&mut adler_a, &mut adler_b, row);
        }
        y += rows_in_block;
    }
    let adler = (adler_b << 16) | adler_a;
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

/// Deferred-modulo Adler-32 accumulator (5552 bytes per reduction avoids per-byte integer division).
#[allow(dead_code)]
fn adler32_update(a: &mut u32, b: &mut u32, data: &[u8]) {
    const MOD: u32 = 65521;
    for chunk in data.chunks(5552) {
        for &byte in chunk {
            *a += byte as u32;
            *b += *a;
        }
        *a %= MOD;
        *b %= MOD;
    }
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
            if !clean.is_empty() && seen.insert(clean.to_ascii_lowercase()) {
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
    let low = name.to_ascii_lowercase();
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
    let low = name.to_ascii_lowercase();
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

fn discover_all_apps_with_roots(steam_roots: &[PathBuf]) -> Vec<PcApp> {
    let mut result = Vec::new();
    let mut steam_games = discover_steam_games(steam_roots);
    steam_games.sort_by_key(|a| a.name.to_ascii_lowercase());

    if !steam_games.is_empty() || !steam_roots.is_empty() {
        result.push(PcApp {
            id: "steam:bigpicture".into(),
            name: "Steam Big Picture".into(),
            kind: "steam".into(),
            steam_appid: None,
            target: "steam://open/bigpicture".into(),
            icon_path: None,
        });
    }
    result.extend(steam_games);

    let mut desktop_apps = discover_desktop_apps();
    desktop_apps.sort_by_key(|a| a.name.to_ascii_lowercase());
    result.extend(desktop_apps);
    result.truncate(MAX_TOTAL_APPS);
    result
}

fn candidate_steam_roots() -> Vec<PathBuf> {
    let mut roots = Vec::new();
    let mut seen = HashSet::new();
    let mut push_unique = |pb: PathBuf| {
        let key = pb.to_string_lossy().to_ascii_lowercase();
        if pb.exists() && seen.insert(key) {
            roots.push(pb);
        }
    };
    #[cfg(windows)]
    {
        for pb in crate::platform::steam_registry_paths() {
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
    #[cfg(target_os = "linux")]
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
    #[cfg(target_os = "macos")]
    {
        if let Ok(home) = std::env::var("HOME") {
            let h = PathBuf::from(home);
            push_unique(h.join("Library/Application Support/Steam"));
        }
    }
    roots
}

fn discover_steam_games(steam_roots: &[PathBuf]) -> Vec<PcApp> {
    let mut lib_dirs = Vec::new();
    let mut seen_libs = HashSet::new();
    let mut push_lib = |pb: PathBuf| {
        let key = pb.to_string_lossy().to_ascii_lowercase();
        if pb.exists() && seen_libs.insert(key) {
            lib_dirs.push(pb);
        }
    };

    for root in steam_roots {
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
                        icon_path: None,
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
        discover_windows_desktop_and_store_apps()
    }
    #[cfg(target_os = "linux")]
    {
        discover_linux_desktop_apps()
    }
    #[cfg(target_os = "macos")]
    {
        discover_macos_app_bundles()
    }
    #[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
    {
        Vec::new()
    }
}

#[cfg(windows)]
fn discover_windows_desktop_and_store_apps() -> Vec<PcApp> {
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
    collect_windows_store_apps(&mut apps, &mut seen_names);
    apps
}

#[cfg(windows)]
fn collect_windows_store_apps(out: &mut Vec<PcApp>, seen_names: &mut HashSet<String>) {
    for (pkg_full_name, pkg_root) in crate::platform::enumerate_store_app_packages() {
        if out.len() >= 380 {
            break;
        }
        if is_windows_store_system_noise(&pkg_full_name) {
            continue;
        }
        let manifest_path = pkg_root.join("AppxManifest.xml");
        let Ok(xml) = fs::read_to_string(&manifest_path) else {
            continue;
        };
        let Some(family_name) = package_family_name(&pkg_full_name) else {
            continue;
        };
        for entry in parse_appx_manifest_apps(&xml) {
            let resolved_name = resolve_store_display_name(&pkg_full_name, &entry.app_id, &entry.display_name);
            let clean = resolved_name.trim();
            if clean.is_empty()
                || clean.starts_with("ms-resource:")
                || clean.starts_with("@{")
                || is_shortcut_noise(clean)
            {
                continue;
            }
            if !seen_names.insert(clean.to_ascii_lowercase()) {
                continue;
            }
            let aumid = format!("{}!{}", family_name, entry.app_id);
            let target = format!(r"shell:AppsFolder\{}", aumid);
            let id = format!("app:{}", fnv1a_hex(&aumid.to_ascii_lowercase()));
            let icon_path = entry
                .logo_rel
                .as_deref()
                .and_then(|rel| resolve_appx_logo_file(&pkg_root, rel));
            out.push(PcApp {
                id,
                name: clean.to_string(),
                kind: "app".into(),
                steam_appid: None,
                target,
                icon_path,
            });
        }
    }
}

#[cfg(windows)]
fn resolve_store_display_name(pkg_full_name: &str, app_id: &str, raw: &str) -> String {
    let trimmed = raw.trim();
    if !trimmed.is_empty() && !trimmed.starts_with("ms-resource:") && !trimmed.starts_with("@{") {
        return trimmed.to_string();
    }
    if let Some(cap_name) = crate::platform::read_store_app_capability_name(pkg_full_name, app_id) {
        return cap_name;
    }
    if let Some(rest) = trimmed.strip_prefix("ms-resource:") {
        let pkg_name = pkg_full_name.split('_').next().unwrap_or("");
        let clean_res = rest.trim_start_matches('/');
        // Try both `ms-resource://PkgName/Resources/Key` and `ms-resource://PkgName/Key` forms
        let candidates = if clean_res.contains('/') {
            vec![
                format!("@{{{}?ms-resource://{}/{}}}", pkg_full_name, pkg_name, clean_res),
                format!("@{{{}?ms-resource://{}}}", pkg_full_name, clean_res),
            ]
        } else {
            vec![
                format!("@{{{}?ms-resource://{}/Resources/{}}}", pkg_full_name, pkg_name, clean_res),
                format!("@{{{}?ms-resource://{}/{}}}", pkg_full_name, pkg_name, clean_res),
            ]
        };
        for c in candidates {
            if let Some(resolved) = crate::platform::resolve_indirect_string(&c) {
                return resolved;
            }
        }
    } else if trimmed.starts_with("@{") {
        if let Some(resolved) = crate::platform::resolve_indirect_string(trimmed) {
            return resolved;
        }
    }
    String::new()
}

#[cfg(windows)]
fn resolve_appx_logo_file(pkg_root: &Path, logo_rel: &str) -> Option<PathBuf> {
    const MAX_LOGO_BYTES: u64 = 60 * 1024;
    let canon_root = fs::canonicalize(pkg_root).ok()?;
    let rel_norm = logo_rel.replace('/', "\\");
    let direct = pkg_root.join(&rel_norm);
    let parent = direct.parent()?;
    let canon_parent = fs::canonicalize(parent).ok()?;
    if !canon_parent.starts_with(&canon_root) {
        return None;
    }
    let stem = direct.file_stem()?.to_str()?;
    let ext = direct.extension().and_then(|e| e.to_str()).unwrap_or("png");

    // Priority order: crisp 48px unplated/targetsize icon -> scale-200/150/125/100 -> exact file
    const SUFFIXES: &[&str] = &[
        ".targetsize-48_altform-unplated.",
        ".altform-unplated_targetsize-48.",
        ".targetsize-48.",
        ".targetsize-64_altform-unplated.",
        ".scale-200.",
        ".scale-150.",
        ".scale-125.",
        ".scale-100.",
        ".",
    ];
    let mut cand = String::with_capacity(stem.len() + ext.len() + 36);
    for suffix in SUFFIXES {
        cand.clear();
        cand.push_str(stem);
        cand.push_str(suffix);
        cand.push_str(ext);
        let p = parent.join(&cand);
        if let Ok(meta) = fs::metadata(&p) {
            if meta.is_file() && meta.len() > 0 && meta.len() <= MAX_LOGO_BYTES {
                return Some(p);
            }
        }
    }
    // Fallback: scan directory for any MRT variant matching `<stem>.*.<ext>`
    let prefix = format!("{}.", stem.to_ascii_lowercase());
    let mut best: Option<(u64, PathBuf)> = None;
    if let Ok(entries) = fs::read_dir(parent) {
        for e in entries.flatten() {
            let p = e.path();
            let Some(fname) = p.file_name().and_then(|s| s.to_str()) else { continue };
            let low = fname.to_ascii_lowercase();
            if !low.starts_with(&prefix) || !(low.ends_with(".png") || low.ends_with(".jpg")) {
                continue;
            }
            if low.contains("contrast-white") || low.contains("contrast-black") {
                continue;
            }
            let Ok(meta) = e.metadata() else { continue };
            let sz = meta.len();
            if sz == 0 || sz > MAX_LOGO_BYTES {
                continue;
            }
            // Prefer unplated or ~2–20 KB icons
            let score = if low.contains("unplated") { 0 } else { 100_000 } + sz;
            if best.as_ref().map(|(s, _)| score < *s).unwrap_or(true) {
                best = Some((score, p));
            }
        }
    }
    best.map(|(_, p)| p)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppxManifestEntry {
    pub app_id: String,
    pub display_name: String,
    pub logo_rel: Option<String>,
}

/// Derives `PackageFamilyName` (`<Name>_<PublisherId>`) from `PackageFullName`
/// (`<Name>_<Version>_<Arch>_<ResourceId>_<PublisherId>`).
#[allow(dead_code)]
pub fn package_family_name(pkg_full_name: &str) -> Option<String> {
    let first = pkg_full_name.find('_')?;
    let last = pkg_full_name.rfind('_')?;
    if first == last || last + 1 >= pkg_full_name.len() {
        return None;
    }
    Some(format!("{}_{}", &pkg_full_name[..first], &pkg_full_name[last + 1..]))
}

#[allow(dead_code)]
fn is_windows_store_system_noise(pkg_full_name: &str) -> bool {
    let low = pkg_full_name.to_ascii_lowercase();
    const NOISE_PREFIXES: &[&str] = &[
        "microsoft.vclibs.",
        "microsoft.ui.xaml.",
        "microsoft.net.",
        "microsoft.windowsappruntime.",
        "microsoft.services.store.",
        "microsoft.advertising.",
        "microsoft.directx.",
        "microsoft.heifimageextension",
        "microsoft.webpimageextension",
        "microsoft.vp9videoextensions",
        "microsoft.av1videoextension",
        "microsoft.mpeg2videoextension",
        "microsoft.hevcvideoextension",
        "microsoft.rawimageextension",
        "microsoft.webmediaextensions",
        "microsoft.languageexperiencepack",
        "microsoft.desktopappinstaller",
        "microsoft.storepurchaseapp",
        "microsoft.windows.sechealthui",
        "microsoft.windows.cloudexperiencehost",
        "microsoft.windows.contentdeliverymanager",
        "microsoft.windows.oobene",
        "microsoft.windows.shellexperiencehost",
        "microsoft.windows.startmenuexperiencehost",
        "microsoft.windows.search",
        "microsoft.windows.assignedaccesslockapp",
        "microsoft.windows.peopleexperiencehost",
        "microsoft.windows.parentalcontrols",
        "microsoft.windows.narratorquickstart",
        "microsoft.windows.apprep.chxapp",
        "microsoft.windows.capturepicker",
        "microsoft.windows.pinningconfirmationdialog",
        "microsoft.windows.xgpuejectdialog",
        "microsoft.lockapp",
        "microsoft.bioenrollment",
        "microsoft.creddialoghost",
        "microsoft.ecapp",
        "microsoft.win32webviewhost",
        "microsoft.accountscontrol",
        "microsoft.asynctextservice",
        "microsoft.aad.brokerplugin",
        "microsoft.xboxidentityprovider",
        "microsoft.xboxspeechtotextoverlay",
        "microsoft.xbox.tcui",
        "microsoftwindows.client.",
        "microsoftwindows.undockeddevtools",
        "windows.cbspreview",
        "windows.printdialog",
        "ncsiuwpapp",
        "inputapp",
        "1527c705-839a-4832-9118-54d4bd6a0c89",
        "c5e2524a-ea46-4f67-841f-6a9465d9d515",
        "e2a4f912-2574-4a75-9bb0-0d023378592b",
        "f46d4000-fd22-4db4-ac8e-4e1ddde828fe",
    ];
    NOISE_PREFIXES.iter().any(|p| low.starts_with(p))
}

/// Parses launchable `<Application>` entries from a Microsoft Store / MSIX `AppxManifest.xml`,
/// skipping framework/resource packages and hidden `AppListEntry="none"` entries.
#[allow(dead_code)]
pub fn parse_appx_manifest_apps(xml: &str) -> Vec<AppxManifestEntry> {
    let low_xml = xml.to_ascii_lowercase();
    if low_xml.contains("<framework>true</framework>")
        || low_xml.contains("<resourcepackage>true</resourcepackage>")
    {
        return Vec::new();
    }
    let prop_display = extract_xml_tag_text(xml, "DisplayName").unwrap_or_default();
    let prop_logo = extract_xml_tag_text(xml, "Logo");

    let mut out = Vec::new();
    let mut search = xml;
    while let Some(pos) = search.find("<Application ") {
        let rest = &search[pos..];
        let Some(tag_end) = rest.find('>') else { break };
        let open_tag = &rest[..tag_end];
        let end_pos = rest.find("</Application>").unwrap_or(rest.len());
        let block = &rest[..end_pos];
        search = &rest[end_pos.min(rest.len())..];

        let Some(app_id) = extract_xml_attr(open_tag, "Id") else { continue };
        if app_id.is_empty() {
            continue;
        }
        // Locate VisualElements tag inside this <Application> block
        let vis_tag = block
            .find("VisualElements")
            .and_then(|vp| {
                let sub = &block[vp..];
                sub.find('>').map(|ve| &sub[..ve])
            });
        let Some(vis) = vis_tag else { continue };
        if let Some(entry_vis) = extract_xml_attr(vis, "AppListEntry") {
            if entry_vis.eq_ignore_ascii_case("none") {
                continue;
            }
        }
        let display_name = extract_xml_attr(vis, "DisplayName")
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| prop_display.clone());
        let logo_rel = extract_xml_attr(vis, "Square44x44Logo")
            .or_else(|| extract_xml_attr(vis, "Square150x150Logo"))
            .or_else(|| prop_logo.clone());
        out.push(AppxManifestEntry {
            app_id,
            display_name,
            logo_rel,
        });
    }
    out
}

#[allow(dead_code)]
fn extract_xml_attr(tag: &str, attr_name: &str) -> Option<String> {
    let needle = format!("{}=", attr_name);
    let mut rest = tag;
    while let Some(idx) = rest.find(&needle) {
        // Ensure attribute boundary (preceded by whitespace)
        let boundary_ok = idx == 0
            || rest.as_bytes()[idx - 1].is_ascii_whitespace();
        let after = &rest[idx + needle.len()..];
        if boundary_ok {
            let mut chars = after.chars();
            if let Some(quote @ ('"' | '\'')) = chars.next() {
                let value_rest = &after[1..];
                if let Some(end) = value_rest.find(quote) {
                    return Some(unescape_xml(&value_rest[..end]));
                }
            }
        }
        rest = after;
    }
    None
}

#[allow(dead_code)]
fn extract_xml_tag_text(xml: &str, tag_name: &str) -> Option<String> {
    let open = format!("<{}>", tag_name);
    let close = format!("</{}>", tag_name);
    let start = xml.find(&open)? + open.len();
    let end = xml[start..].find(&close)? + start;
    let txt = unescape_xml(xml[start..end].trim());
    if txt.is_empty() { None } else { Some(txt) }
}

#[allow(dead_code)]
fn unescape_xml(s: &str) -> String {
    s.replace("&amp;", "&")
        .replace("&apos;", "'")
        .replace("&quot;", "\"")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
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
                .to_ascii_lowercase();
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
            let key = clean_name.to_ascii_lowercase();
            if !seen_names.insert(key) {
                continue;
            }
            let target = path.to_string_lossy().to_string();
            let id = format!("app:{}", fnv1a_hex(&target.to_ascii_lowercase()));
            out.push(PcApp {
                id,
                name: clean_name.to_string(),
                kind: "app".into(),
                steam_appid: None,
                target,
                icon_path: None,
            });
        }
    }
}

#[cfg(target_os = "linux")]
fn resolve_linux_icon_png(icon_spec: &str) -> Option<PathBuf> {
    let spec = icon_spec.trim();
    if spec.is_empty() || spec.contains("..") {
        return None;
    }
    let is_raster = |p: &Path| {
        matches!(
            p.extension().and_then(|s| s.to_str()).map(|s| s.to_ascii_lowercase()).as_deref(),
            Some("png") | Some("jpg") | Some("jpeg")
        ) && p.is_file()
    };
    let direct = PathBuf::from(spec);
    if direct.is_absolute() {
        return if is_raster(&direct) { Some(direct) } else { None };
    }
    if spec.contains('/') || spec.contains('\\') {
        return None;
    }
    let stem = spec.strip_suffix(".png").unwrap_or(spec);
    let file_png = format!("{}.png", stem);
    let mut icon_roots = Vec::new();
    if let Ok(home) = std::env::var("HOME") {
        icon_roots.push(PathBuf::from(home).join(".local/share/icons"));
    }
    icon_roots.push(PathBuf::from("/usr/share/icons"));
    let themes = ["hicolor", "PiXflat", "Adwaita", "Papirus", "breeze", "Yaru"];
    let sizes = ["128x128", "64x64", "48x48", "96x96", "256x256", "32x32"];
    for root in &icon_roots {
        for theme in &themes {
            let theme_dir = root.join(theme);
            if !theme_dir.is_dir() {
                continue;
            }
            for size in &sizes {
                let candidate = theme_dir.join(size).join("apps").join(&file_png);
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
    }
    let pixmap = PathBuf::from("/usr/share/pixmaps").join(&file_png);
    if pixmap.is_file() {
        return Some(pixmap);
    }
    None
}

#[cfg(target_os = "linux")]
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
            let mut icon_spec: Option<String> = None;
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
                } else if let Some(ic) = t.strip_prefix("Icon=") {
                    if icon_spec.is_none() && !ic.trim().is_empty() {
                        icon_spec = Some(ic.trim().to_string());
                    }
                }
            }
            if is_app && !hidden {
                if let Some(n) = name {
                    if !is_shortcut_noise(&n) && seen_names.insert(n.to_ascii_lowercase()) {
                        let target = path.to_string_lossy().to_string();
                        let id = format!("app:{}", fnv1a_hex(&target));
                        let icon_path = icon_spec.as_deref().and_then(resolve_linux_icon_png);
                        apps.push(PcApp {
                            id,
                            name: n,
                            kind: "app".into(),
                            steam_appid: None,
                            target,
                            icon_path,
                        });
                    }
                }
            }
        }
    }
    apps
}

/// Extracts `(display_name, icon_file)` from the top-level `<dict>` of a macOS XML `Info.plist`.
/// Tracks `<dict>` nesting depth so keys inside nested blocks (e.g. `CFBundleDocumentTypes` or
/// `UTExportedTypeDeclarations`) never shadow top-level `CFBundleDisplayName` / `CFBundleIconFile`.
#[cfg(any(target_os = "macos", test))]
fn parse_macos_info_plist_xml(xml: &str) -> (Option<String>, Option<String>) {
    fn unescape_xml(raw: &str) -> String {
        raw.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
    }

    let bytes = xml.as_bytes();
    let mut i = 0usize;
    let mut dict_depth: i32 = 0;
    let mut display_name: Option<String> = None;
    let mut bundle_name: Option<String> = None;
    let mut icon_file: Option<String> = None;
    let mut icon_name: Option<String> = None;
    let mut pending_key: Option<String> = None;

    while i < bytes.len() {
        let Some(rel_lt) = xml[i..].find('<') else {
            break;
        };
        let tag_start = i + rel_lt;
        let Some(rel_gt) = xml[tag_start..].find('>') else {
            break;
        };
        let tag_end = tag_start + rel_gt;
        let tag = xml[tag_start + 1..tag_end].trim();
        i = tag_end + 1;

        if tag.starts_with('?') || tag.starts_with('!') {
            continue;
        }
        let is_self_closing = tag.ends_with('/');
        let tag_name = tag
            .trim_end_matches('/')
            .split_whitespace()
            .next()
            .unwrap_or("");

        match tag_name {
            "dict" => {
                if !is_self_closing {
                    dict_depth += 1;
                }
                pending_key = None;
            }
            "/dict" => {
                dict_depth = (dict_depth - 1).max(0);
                pending_key = None;
            }
            "key" if dict_depth == 1 && !is_self_closing => {
                if let Some(close_rel) = xml[i..].find("</key>") {
                    let key_val = xml[i..i + close_rel].trim().to_string();
                    i += close_rel + 6;
                    pending_key = Some(key_val);
                }
            }
            "string" if dict_depth == 1 && pending_key.is_some() => {
                let key = pending_key.take().unwrap();
                if is_self_closing {
                    continue;
                }
                if let Some(close_rel) = xml[i..].find("</string>") {
                    let val = unescape_xml(xml[i..i + close_rel].trim());
                    i += close_rel + 9;
                    if !val.is_empty() {
                        match key.as_str() {
                            "CFBundleDisplayName" if display_name.is_none() => display_name = Some(val),
                            "CFBundleName" if bundle_name.is_none() => bundle_name = Some(val),
                            "CFBundleIconFile" if icon_file.is_none() => icon_file = Some(val),
                            "CFBundleIconName" if icon_name.is_none() => icon_name = Some(val),
                            _ => {}
                        }
                    }
                }
            }
            _ => {
                if dict_depth == 1 && !tag_name.starts_with('/') {
                    // Non-<string> value tag for the pending key — clear so a nested <string> won't match it
                    pending_key = None;
                }
            }
        }
    }

    (display_name.or(bundle_name), icon_file.or(icon_name))
}

#[cfg(target_os = "macos")]
fn read_macos_plist_xml(plist_path: &Path) -> Option<String> {
    let raw = fs::read(plist_path).ok()?;
    if raw.starts_with(b"bplist") {
        let out = std::process::Command::new("/usr/bin/plutil")
            .args(["-convert", "xml1", "-o", "-"])
            .arg(plist_path)
            .output()
            .ok()?;
        if !out.status.success() {
            return None;
        }
        String::from_utf8(out.stdout).ok()
    } else {
        String::from_utf8(raw).ok()
    }
}

#[cfg(target_os = "macos")]
fn convert_macos_icns_to_png(icns_path: &Path, max_bytes: usize) -> Option<Vec<u8>> {
    use std::os::unix::fs::PermissionsExt;
    use std::sync::atomic::{AtomicU64, Ordering};
    static SEQ: AtomicU64 = AtomicU64::new(1);
    let seq = SEQ.fetch_add(1, Ordering::Relaxed);
    let dir = std::env::temp_dir().join(format!("tvp-icons-{}", std::process::id()));
    let _ = fs::create_dir_all(&dir);
    let _ = fs::set_permissions(&dir, fs::Permissions::from_mode(0o700));
    let tmp = dir.join(format!("icon-{}.png", seq));
    let status = std::process::Command::new("/usr/bin/sips")
        .args(["-s", "format", "png", "-Z", "64"])
        .arg(icns_path)
        .arg("--out")
        .arg(&tmp)
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .status()
        .ok()?;
    let bytes = if status.success() {
        fs::read(&tmp).ok()
    } else {
        None
    };
    let _ = fs::remove_file(&tmp);
    bytes.filter(|b| !b.is_empty() && b.len() <= max_bytes)
}

#[cfg(target_os = "macos")]
fn discover_macos_app_bundles() -> Vec<PcApp> {
    let mut dirs = vec![
        PathBuf::from("/Applications"),
        PathBuf::from("/System/Applications"),
    ];
    if let Ok(home) = std::env::var("HOME") {
        dirs.push(PathBuf::from(home).join("Applications"));
    }
    let mut apps = Vec::new();
    let mut seen_names = HashSet::new();
    for dir in dirs {
        let Ok(entries) = fs::read_dir(dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().and_then(|s| s.to_str()) != Some("app") || !path.is_dir() {
                continue;
            }
            let fallback_name = path
                .file_stem()
                .and_then(|s| s.to_str())
                .unwrap_or("")
                .trim()
                .to_string();
            if fallback_name.is_empty() {
                continue;
            }
            let plist_path = path.join("Contents/Info.plist");
            let (plist_name, plist_icon) = read_macos_plist_xml(&plist_path)
                .map(|xml| parse_macos_info_plist_xml(&xml))
                .unwrap_or((None, None));
            let name = plist_name.unwrap_or(fallback_name);
            let low = name.to_ascii_lowercase();
            if low.contains("tvpower") || is_shortcut_noise(&name) {
                continue;
            }
            if !seen_names.insert(low) {
                continue;
            }
            let resources = path.join("Contents/Resources");
            let icon_path = plist_icon
                .and_then(|ic| {
                    if ic.contains("..") || ic.contains('/') {
                        return None;
                    }
                    let direct = resources.join(&ic);
                    if direct.is_file() {
                        return Some(direct);
                    }
                    let with_icns = resources.join(format!("{}.icns", ic));
                    if with_icns.is_file() {
                        return Some(with_icns);
                    }
                    let with_png = resources.join(format!("{}.png", ic));
                    if with_png.is_file() {
                        return Some(with_png);
                    }
                    None
                })
                .or_else(|| {
                    // Fallback for modern CFBundleIconName-only bundles that also ship a `.icns`
                    fs::read_dir(&resources).ok().and_then(|entries| {
                        entries
                            .flatten()
                            .map(|e| e.path())
                            .find(|p| {
                                p.extension()
                                    .and_then(|s| s.to_str())
                                    .map(|s| s.eq_ignore_ascii_case("icns"))
                                    .unwrap_or(false)
                                    && p.is_file()
                            })
                    })
                });
            let target = path.to_string_lossy().to_string();
            let id = format!("app:{}", fnv1a_hex(&target));
            apps.push(PcApp {
                id,
                name,
                kind: "app".into(),
                steam_appid: None,
                target,
                icon_path,
            });
        }
    }
    apps
}

// ── Safe OS-level launching ──────────────────────────────────────────────────

fn launch_target(target: &str) -> Result<(), String> {
    #[cfg(windows)]
    {
        crate::platform::launch_target_as_user(target)
    }
    #[cfg(target_os = "macos")]
    {
        extern "C" {
            fn geteuid() -> u32;
        }
        if unsafe { geteuid() } == 0 {
            return Err("App launching is disabled while running as root".into());
        }
        let mut cmd = std::process::Command::new("/usr/bin/open");
        if target.ends_with(".app") {
            cmd.arg("-a").arg(target);
        } else {
            cmd.arg("--").arg(target);
        }
        let mut child = cmd
            .spawn()
            .map_err(|e| format!("Failed to launch: {}", e))?;
        let _ = std::thread::Builder::new()
            .name("tvp-reap".into())
            .spawn(move || {
                let _ = child.wait();
            });
        Ok(())
    }
    #[cfg(target_os = "linux")]
    {
        extern "C" {
            fn geteuid() -> u32;
        }
        // Refuse launching arbitrary desktop apps as root under systemd headless service
        if unsafe { geteuid() } == 0 {
            return Err("App launching is disabled while running as root".into());
        }
        let spawn_and_reap = |mut cmd: std::process::Command| -> std::io::Result<()> {
            let mut child = cmd.spawn()?;
            let _ = std::thread::Builder::new()
                .name("tvp-reap".into())
                .spawn(move || {
                    let _ = child.wait();
                });
            Ok(())
        };
        if target.ends_with(".desktop") {
            let desktop_id = Path::new(target)
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or(target);
            if !desktop_id.starts_with('-') {
                let mut cmd = std::process::Command::new("gtk-launch");
                cmd.arg("--").arg(desktop_id);
                if spawn_and_reap(cmd).is_ok() {
                    return Ok(());
                }
            }
        }
        let mut cmd = std::process::Command::new("xdg-open");
        cmd.arg(target);
        spawn_and_reap(cmd).map_err(|e| format!("Failed to launch: {}", e))
    }
    #[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
    {
        let _ = target;
        Err("App launching is not supported on this OS".into())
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
                icon_path: None,
            },
            PcApp {
                id: "app:0123456789abcdef".into(),
                name: "Spotify".into(),
                kind: "app".into(),
                steam_appid: None,
                target: r"C:\Spotify.lnk".into(),
                icon_path: None,
            },
        ];
        let json = String::from_utf8(encode_apps_json(&apps)).unwrap();
        assert_eq!(
            json,
            r#"[{"id":"steam:1091500","n":"Cyberpunk \"2077\"","k":"steam","s":"1091500"},{"id":"app:0123456789abcdef","n":"Spotify","k":"app"}]"#
        );
    }

    #[test]
    fn parses_windows_store_appx_manifest_and_skips_hidden_entries() {
        let xml = r#"
<Package>
  <Properties>
    <DisplayName>ms-resource:AppTitle</DisplayName>
    <Logo>Assets\StoreLogo.png</Logo>
  </Properties>
  <Applications>
    <Application Id="Spotify" Executable="SpotifyMigrator.exe">
      <uap:VisualElements AppListEntry="default" DisplayName="Spotify" Square44x44Logo="Assets\Square44x44Logo.png" />
    </Application>
    <Application Id="SpotifyCli" Executable="spotify_cli.exe">
      <uap:VisualElements DisplayName="Spotify CLI" Square44x44Logo="Assets\Square44x44Logo.png" AppListEntry="none" />
    </Application>
  </Applications>
</Package>
"#;
        let entries = parse_appx_manifest_apps(xml);
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].app_id, "Spotify");
        assert_eq!(entries[0].display_name, "Spotify");
        assert_eq!(entries[0].logo_rel.as_deref(), Some(r"Assets\Square44x44Logo.png"));
        assert_eq!(
            package_family_name("SpotifyAB.SpotifyMusic_1.313.2972.0_x64__zpdnekdrzrea0").as_deref(),
            Some("SpotifyAB.SpotifyMusic_zpdnekdrzrea0")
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

    #[test]
    fn parses_macos_info_plist_xml_name_and_icon() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0">
<dict>
    <key>CFBundleDocumentTypes</key>
    <array>
        <dict>
            <key>CFBundleName</key>
            <string>NestedWrongName</string>
            <key>CFBundleIconFile</key>
            <string>NestedWrongIcon</string>
        </dict>
    </array>
    <key>CFBundleName</key>
    <string>Safari</string>
    <key>CFBundleDisplayName</key>
    <string>Safari &amp; Web</string>
    <key>CFBundleIconFile</key>
    <string>AppIcon</string>
</dict>
</plist>"#;
        let (name, icon) = parse_macos_info_plist_xml(xml);
        assert_eq!(name.as_deref(), Some("Safari & Web"));
        assert_eq!(icon.as_deref(), Some("AppIcon"));
    }

    #[cfg(windows)]
    #[test]
    fn refresh_catalog_discovers_apps_and_store_packages_cleanly() {
        let cat = AppCatalog::new();
        let apps = cat.refresh();
        let store: Vec<&PcApp> = apps
            .iter()
            .filter(|a| a.target.starts_with("shell:AppsFolder\\"))
            .collect();
        let steam_n = apps.iter().filter(|a| a.kind == "steam").count();
        println!(
            "Total={}, Steam={}, Store={}, DesktopLnk={}",
            apps.len(),
            steam_n,
            store.len(),
            apps.len().saturating_sub(steam_n + store.len())
        );
        for a in store.iter().take(25) {
            let icon_len = cat.icon_bytes(&a.id).map(|b| b.len()).unwrap_or(0);
            println!("  STORE: '{}' -> {} (icon={}B)", a.name, a.target, icon_len);
        }
        assert!(apps.len() <= MAX_TOTAL_APPS);
    }
}
