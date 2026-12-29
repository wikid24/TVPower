//! macOS launchd LaunchAgent installer (`Start at Login`) and GitHub Releases updater.

use super::input::{geteuid, home_dir, spawn_and_reap};
use super::tray::send_desktop_notification;
use crate::i18n::{fmt1, fmt2, t, Str};
use crate::updater;
use std::fs;
use std::path::PathBuf;
use std::process::Command;

const LAUNCH_AGENT_LABEL: &str = "com.nic.tvpower.server";

pub fn launch_agent_plist_path() -> Result<PathBuf, String> {
    let home = home_dir().ok_or_else(|| "HOME environment variable is not set".to_string())?;
    Ok(home
        .join("Library")
        .join("LaunchAgents")
        .join(format!("{}.plist", LAUNCH_AGENT_LABEL)))
}

pub fn is_launch_agent_installed() -> bool {
    launch_agent_plist_path()
        .map(|p| p.is_file())
        .unwrap_or(false)
}

fn xml_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            _ => out.push(ch),
        }
    }
    out
}

/// Writes the user LaunchAgent plist (`KeepAlive` only on crash, so Quit stays quit).
/// Pass `bootstrap_now = false` when called from an already-running menu bar instance so
/// `launchd` does not immediately spawn a duplicate process fighting over TCP 47891.
pub fn install_launch_agent(bootstrap_now: bool) -> Result<(), String> {
    let raw_exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let exe = fs::canonicalize(&raw_exe).unwrap_or(raw_exe);
    let exe_str = exe.to_string_lossy();
    if exe_str.starts_with("/Volumes/") || exe_str.starts_with("/private/var/folders/") {
        return Err(
            "Move TVPower Server.app to /Applications before enabling Start at Login.".to_string(),
        );
    }

    let plist_path = launch_agent_plist_path()?;
    if let Some(parent) = plist_path.parent() {
        fs::create_dir_all(parent)
            .map_err(|e| format!("Failed creating {}: {}", parent.display(), e))?;
    }

    let plist = format!(
        r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>Label</key>
    <string>{label}</string>
    <key>ProgramArguments</key>
    <array>
        <string>{exe}</string>
    </array>
    <key>RunAtLoad</key>
    <true/>
    <key>KeepAlive</key>
    <dict>
        <key>SuccessfulExit</key>
        <false/>
    </dict>
    <key>LimitLoadToSessionType</key>
    <string>Aqua</string>
</dict>
</plist>
"#,
        label = LAUNCH_AGENT_LABEL,
        exe = xml_escape(&exe_str),
    );

    fs::write(&plist_path, plist)
        .map_err(|e| format!("Failed writing {}: {}", plist_path.display(), e))?;

    if !bootstrap_now {
        println!(
            "Installed LaunchAgent {} ({}) — will start automatically on next login.",
            LAUNCH_AGENT_LABEL,
            plist_path.display()
        );
        return Ok(());
    }

    let uid = unsafe { geteuid() };
    let domain = format!("gui/{}", uid);
    let service_target = format!("{}/{}", domain, LAUNCH_AGENT_LABEL);
    let _ = Command::new("/bin/launchctl")
        .args(["bootout", &service_target])
        .output();
    match Command::new("/bin/launchctl")
        .args(["bootstrap", &domain])
        .arg(&plist_path)
        .output()
    {
        Ok(out) if out.status.success() => {
            println!(
                "Installed & started LaunchAgent {} ({}).",
                LAUNCH_AGENT_LABEL,
                plist_path.display()
            );
        }
        _ => {
            // Headless / SSH session without an active Aqua GUI domain — plist is still valid for next login
            println!(
                "Installed LaunchAgent {} ({}) — will start automatically on next desktop login.",
                LAUNCH_AGENT_LABEL,
                plist_path.display()
            );
        }
    }
    Ok(())
}

/// Removes the plist FIRST, then optionally unloads via `launchctl bootout`.
/// Pass `bootout_now = false` from a running menu bar instance so toggling "Disable Start at Login"
/// does not send `SIGTERM` to itself and deadlock the main thread waiting on `launchctl`.
pub fn uninstall_launch_agent(bootout_now: bool) -> Result<(), String> {
    let plist_path = launch_agent_plist_path()?;
    if plist_path.exists() {
        fs::remove_file(&plist_path)
            .map_err(|e| format!("Failed removing {}: {}", plist_path.display(), e))?;
    }
    if bootout_now {
        let uid = unsafe { geteuid() };
        let service_target = format!("gui/{}/{}", uid, LAUNCH_AGENT_LABEL);
        let _ = Command::new("/bin/launchctl")
            .args(["bootout", &service_target])
            .output();
    }
    println!("Removed LaunchAgent {}.", LAUNCH_AGENT_LABEL);
    Ok(())
}

/// Checks GitHub Releases for a newer macOS Universal DMG; when `apply` is true, downloads it
/// into `~/Downloads` and opens it in Finder so the user can drag `TVPower Server.app` into `/Applications`.
pub fn check_for_updates(apply: bool) -> Result<(), String> {
    let info = updater::fetch_latest_release()?;
    // Because macOS Universal packages attach asynchronously after Android/Windows/Linux publish,
    // wait until the `.dmg` asset is actually present on the release before advertising an update.
    let dmg_asset = info.find_asset(|n| n.ends_with(".dmg"));
    if !updater::is_newer(&info.version, updater::CURRENT_VERSION) || dmg_asset.is_none() {
        let msg = fmt1(Str::LinuxNotifUpToDateBody, updater::CURRENT_VERSION);
        println!("{}", msg);
        send_desktop_notification(t(Str::AppName), &msg);
        return Ok(());
    }

    let avail_msg = fmt2(
        Str::MacNotifUpdateAvailBody,
        &info.version,
        updater::CURRENT_VERSION,
    );
    println!("{}", avail_msg);
    if !apply {
        send_desktop_notification(t(Str::LinuxNotifUpdateAvailTitle), &avail_msg);
        return Ok(());
    }

    if let Some((name, url)) = dmg_asset {
        let safe_name = std::path::Path::new(name)
            .file_name()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty() && !s.contains(".."))
            .ok_or_else(|| "Invalid macOS DMG asset filename".to_string())?;
        let home = home_dir().ok_or_else(|| "HOME environment variable is not set".to_string())?;
        let downloads = home.join("Downloads");
        let _ = fs::create_dir_all(&downloads);
        let dest = downloads.join(safe_name);
        println!("Downloading {}...", safe_name);
        updater::download_and_verify_asset(&info, name, url, &dest)?;
        println!("Downloaded {} — opening DMG...", dest.display());
        let mut cmd = Command::new("/usr/bin/open");
        cmd.arg("--").arg(&dest);
        spawn_and_reap(cmd);
        return Ok(());
    }

    let safe_url = if updater::is_trusted_github_url(&info.html_url) {
        info.html_url.as_str()
    } else {
        updater::RELEASES_PAGE_URL
    };
    println!("Download the latest macOS release from: {}", safe_url);
    let mut cmd = Command::new("/usr/bin/open");
    cmd.arg("--").arg(safe_url);
    spawn_and_reap(cmd);
    Ok(())
}
