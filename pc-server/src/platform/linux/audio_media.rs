//! Zero-dependency Linux Audio Output Switcher (via `pactl` or WirePlumber `wpctl`
//! for PipeWire & PulseAudio) and "Now Playing" metadata reader (via `playerctl`).

use crate::protocol::{AUDIO_MUTE_KEEP, AUDIO_MUTE_SET, AUDIO_MUTE_TOGGLE, AUDIO_MUTE_UNSET};
use std::process::Command;

fn escape_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {}
            c => out.push(c),
        }
    }
    out
}

fn classify_output(name: &str, desc: &str) -> &'static str {
    let combined = format!("{} {}", name, desc).to_ascii_lowercase();
    if combined.contains("bluez") || combined.contains("bluetooth") {
        "bt"
    } else if combined.contains("headphone") || combined.contains("headset") {
        "headphones"
    } else if combined.contains("hdmi") || combined.contains("displayport") || combined.contains("tv") {
        "hdmi"
    } else if combined.contains("speaker") || combined.contains("analog") || combined.contains("built-in") {
        "speakers"
    } else {
        "other"
    }
}

fn run_cmd(bin: &str, args: &[&str]) -> Option<String> {
    let out = Command::new(bin).args(args).output().ok()?;
    if !out.status.success() {
        return None;
    }
    Some(String::from_utf8_lossy(&out.stdout).into_owned())
}

pub fn has_pactl() -> bool {
    Command::new("pactl").arg("--version").output().map(|o| o.status.success()).unwrap_or(false)
}

pub fn has_wpctl() -> bool {
    Command::new("wpctl").arg("--help").output().map(|o| o.status.success()).unwrap_or(false)
}

pub fn has_audio_control() -> bool {
    has_pactl() || has_wpctl()
}

pub fn has_playerctl() -> bool {
    Command::new("playerctl").arg("--version").output().map(|o| o.status.success()).unwrap_or(false)
}

fn format_audio_state_json(
    vol_pct: u8,
    muted: bool,
    default_sink: &str,
    devices: &[(String, String)],
) -> String {
    let mut json = String::with_capacity(128 + devices.len() * 64);
    json.push_str("{\"v\":");
    json.push_str(&vol_pct.to_string());
    json.push_str(",\"m\":");
    json.push_str(if muted { "true" } else { "false" });
    json.push_str(",\"a\":\"");
    json.push_str(&escape_json(default_sink));
    json.push_str("\",\"d\":[");
    for (idx, (id, desc)) in devices.iter().take(24).enumerate() {
        if idx > 0 {
            json.push(',');
        }
        let kind = classify_output(id, desc);
        json.push_str("{\"i\":\"");
        json.push_str(&escape_json(id));
        json.push_str("\",\"n\":\"");
        json.push_str(&escape_json(desc));
        json.push_str("\",\"t\":\"");
        json.push_str(kind);
        json.push_str("\"}");
    }
    json.push_str("]}");
    json
}

fn query_audio_state_pactl() -> Option<String> {
    let default_sink = run_cmd("pactl", &["get-default-sink"])?.trim().to_string();
    let sinks_text = run_cmd("pactl", &["list", "sinks"])?;

    let mut devices: Vec<(String, String)> = Vec::new();
    let mut cur_name = String::new();
    let mut cur_desc = String::new();
    for line in sinks_text.lines() {
        let t = line.trim();
        if t.starts_with("Sink #") {
            if !cur_name.is_empty() {
                let label = if cur_desc.is_empty() { cur_name.clone() } else { cur_desc.clone() };
                devices.push((cur_name.clone(), label));
            }
            cur_name.clear();
            cur_desc.clear();
        } else if let Some(rest) = t.strip_prefix("Name:") {
            cur_name = rest.trim().to_string();
        } else if let Some(rest) = t.strip_prefix("Description:") {
            cur_desc = rest.trim().to_string();
        }
    }
    if !cur_name.is_empty() {
        let label = if cur_desc.is_empty() { cur_name.clone() } else { cur_desc.clone() };
        devices.push((cur_name, label));
    }

    let vol_text = run_cmd("pactl", &["get-sink-volume", "@DEFAULT_SINK@"]).unwrap_or_default();
    let vol_pct: u8 = vol_text
        .split('%')
        .next()
        .and_then(|before| before.split_whitespace().last())
        .and_then(|num| num.parse::<u16>().ok())
        .map(|v| v.min(100) as u8)
        .unwrap_or(0);

    let mute_text = run_cmd("pactl", &["get-sink-mute", "@DEFAULT_SINK@"]).unwrap_or_default();
    let muted = mute_text.to_ascii_lowercase().contains("yes");

    Some(format_audio_state_json(vol_pct, muted, &default_sink, &devices))
}

/// Parses `wpctl get-volume @DEFAULT_AUDIO_SINK@` output (e.g. `Volume: 0.40` or `Volume: 0.40 [MUTED]`).
fn parse_wpctl_volume(vol_text: &str) -> (u8, bool) {
    let muted = vol_text.to_ascii_uppercase().contains("MUTED");
    let vol_pct = vol_text
        .split_whitespace()
        .find_map(|tok| tok.parse::<f32>().ok())
        .map(|v| (v * 100.0).round().clamp(0.0, 100.0) as u8)
        .unwrap_or(0);
    (vol_pct, muted)
}

/// Parses the `Audio -> Sinks:` section of `wpctl status` into `(default_id, Vec<(id, desc)>)`.
fn parse_wpctl_sinks(status_text: &str) -> (String, Vec<(String, String)>) {
    let mut in_audio = false;
    let mut in_sinks = false;
    let mut default_sink = String::new();
    let mut devices: Vec<(String, String)> = Vec::new();

    for line in status_text.lines() {
        let trimmed = line.trim();
        let is_top_section = !trimmed.is_empty()
            && !line.starts_with([' ', '\t', '│', '├', '└', '─', '|', '+']);
        if is_top_section {
            in_audio = trimmed == "Audio";
            in_sinks = false;
            continue;
        }
        if !in_audio {
            continue;
        }
        let content = line.trim_start_matches(|c: char| {
            matches!(c, ' ' | '\t' | '│' | '├' | '└' | '─' | '|' | '+')
        });
        if content == "Sinks:" {
            in_sinks = true;
            continue;
        }
        if !in_sinks {
            continue;
        }
        if content.is_empty() || content.ends_with(':') {
            in_sinks = false;
            continue;
        }
        let (is_default, rest) = match content.strip_prefix('*') {
            Some(r) => (true, r.trim_start()),
            None => (false, content),
        };
        let Some((id_str, after_dot)) = rest.split_once('.') else {
            continue;
        };
        let id = id_str.trim();
        if id.is_empty() || !id.chars().all(|c| c.is_ascii_digit()) {
            continue;
        }
        let name = after_dot.split('[').next().unwrap_or(after_dot).trim();
        let label = if name.is_empty() { id } else { name };
        if is_default {
            default_sink = id.to_string();
        }
        devices.push((id.to_string(), label.to_string()));
    }
    if default_sink.is_empty() {
        if let Some((first_id, _)) = devices.first() {
            default_sink = first_id.clone();
        }
    }
    (default_sink, devices)
}

fn query_audio_state_wpctl() -> Option<String> {
    let vol_text = run_cmd("wpctl", &["get-volume", "@DEFAULT_AUDIO_SINK@"])?;
    let status_text = run_cmd("wpctl", &["status"])?;
    let (vol_pct, muted) = parse_wpctl_volume(&vol_text);
    let (default_sink, devices) = parse_wpctl_sinks(&status_text);
    Some(format_audio_state_json(vol_pct, muted, &default_sink, &devices))
}

pub fn query_audio_state_json() -> Option<String> {
    query_audio_state_pactl().or_else(query_audio_state_wpctl)
}

pub fn set_audio_device(device_id: &str) -> bool {
    if device_id.is_empty()
        || device_id.starts_with('-')
        || device_id.chars().any(|c| c.is_control() || c.is_whitespace())
    {
        return false;
    }
    if has_pactl() {
        let ok = Command::new("pactl")
            .args(["--", "set-default-sink", device_id])
            .status()
            .map(|s| s.success())
            .unwrap_or(false);
        if ok {
            // Also move currently playing audio streams to the new sink
            if let Some(inputs) = run_cmd("pactl", &["list", "short", "sink-inputs"]) {
                for line in inputs.lines() {
                    if let Some(stream_id) = line.split_whitespace().next() {
                        if stream_id.chars().all(|c| c.is_ascii_digit()) {
                            let _ = Command::new("pactl")
                                .args(["--", "move-sink-input", stream_id, device_id])
                                .status();
                        }
                    }
                }
            }
        }
        return ok;
    }
    if device_id.chars().all(|c| c.is_ascii_digit()) {
        return Command::new("wpctl")
            .args(["set-default", device_id])
            .status()
            .map(|s| s.success())
            .unwrap_or(false);
    }
    false
}

pub fn set_audio_volume(volume_pct: u8, mute_mode: u8) -> bool {
    if has_pactl() {
        let mut ok = false;
        if volume_pct <= 100 {
            let arg = format!("{}%", volume_pct);
            ok |= Command::new("pactl")
                .args(["set-sink-volume", "@DEFAULT_SINK@", &arg])
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
            if volume_pct > 0 && mute_mode == AUDIO_MUTE_KEEP {
                let _ = Command::new("pactl")
                    .args(["set-sink-mute", "@DEFAULT_SINK@", "0"])
                    .status();
            }
        }
        let mute_arg = match mute_mode {
            AUDIO_MUTE_SET => Some("1"),
            AUDIO_MUTE_UNSET => Some("0"),
            AUDIO_MUTE_TOGGLE => Some("toggle"),
            _ => None,
        };
        if let Some(arg) = mute_arg {
            ok |= Command::new("pactl")
                .args(["set-sink-mute", "@DEFAULT_SINK@", arg])
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
        }
        return ok;
    }

    // WirePlumber (`wpctl`) fallback for distros without `pulseaudio-utils` (e.g. stock Ubuntu 24.04+)
    let mut ok = false;
    if volume_pct <= 100 {
        let arg = format!("{}%", volume_pct);
        ok |= Command::new("wpctl")
            .args(["set-volume", "@DEFAULT_AUDIO_SINK@", &arg])
            .status()
            .map(|s| s.success())
            .unwrap_or(false);
        if volume_pct > 0 && mute_mode == AUDIO_MUTE_KEEP {
            let _ = Command::new("wpctl")
                .args(["set-mute", "@DEFAULT_AUDIO_SINK@", "0"])
                .status();
        }
    }
    let mute_arg = match mute_mode {
        AUDIO_MUTE_SET => Some("1"),
        AUDIO_MUTE_UNSET => Some("0"),
        AUDIO_MUTE_TOGGLE => Some("toggle"),
        _ => None,
    };
    if let Some(arg) = mute_arg {
        ok |= Command::new("wpctl")
            .args(["set-mute", "@DEFAULT_AUDIO_SINK@", arg])
            .status()
            .map(|s| s.success())
            .unwrap_or(false);
    }
    ok
}

pub fn query_now_playing_json() -> Option<String> {
    let raw = run_cmd(
        "playerctl",
        &[
            "metadata",
            "--format",
            "{{status}}\t{{title}}\t{{artist}}\t{{playerName}}",
        ],
    );
    let Some(line) = raw else {
        return Some("{\"p\":false,\"t\":\"\",\"a\":\"\",\"s\":\"\",\"pv\":false,\"nx\":false}".to_string());
    };
    let mut parts = line.trim_end_matches(['\r', '\n']).split('\t');
    let status = parts.next().unwrap_or("");
    let title: String = parts.next().unwrap_or("").trim().chars().take(120).collect();
    let artist: String = parts.next().unwrap_or("").trim().chars().take(100).collect();
    let source: String = parts.next().unwrap_or("").trim().chars().take(40).collect();
    let playing = status.eq_ignore_ascii_case("playing");
    let has_track = playing || !title.is_empty() || !artist.is_empty();
    Some(format!(
        "{{\"p\":{},\"t\":\"{}\",\"a\":\"{}\",\"s\":\"{}\",\"pv\":{},\"nx\":{}}}",
        if playing { "true" } else { "false" },
        escape_json(&title),
        escape_json(&artist),
        escape_json(&source),
        if has_track { "true" } else { "false" },
        if has_track { "true" } else { "false" },
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_wpctl_volume_and_mute() {
        assert_eq!(parse_wpctl_volume("Volume: 0.40\n"), (40, false));
        assert_eq!(parse_wpctl_volume("Volume: 0.75 [MUTED]\n"), (75, true));
        assert_eq!(parse_wpctl_volume("Volume: 1.50"), (100, false));
        assert_eq!(parse_wpctl_volume("Volume: 0.00 [MUTED]"), (0, true));
    }

    #[test]
    fn parses_wpctl_status_sinks() {
        let sample = "\
PipeWire 'pipewire-0' [1.0.5]
 └─ Clients:
        32. pipewire

Audio
 ├─ Devices:
 │      54. Built-in Audio                      [alsa]
 │
 ├─ Sinks:
 │  *   55. Built-in Audio Analog Stereo        [vol: 0.40]
 │      62. HDMI / DisplayPort Output           [vol: 0.80 MUTED]
 │
 ├─ Sink endpoints:
 │
 ├─ Sources:
 │  *   57. Built-in Audio Analog Stereo        [vol: 1.00]

Video
 ├─ Sinks:
 │      99. Virtual Camera
";
        let (default_id, devices) = parse_wpctl_sinks(sample);
        assert_eq!(default_id, "55");
        assert_eq!(devices.len(), 2);
        assert_eq!(devices[0], ("55".to_string(), "Built-in Audio Analog Stereo".to_string()));
        assert_eq!(devices[1], ("62".to_string(), "HDMI / DisplayPort Output".to_string()));
    }
}
