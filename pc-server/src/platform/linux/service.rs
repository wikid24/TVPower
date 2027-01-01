//! Linux systemd service + udev rule installer and CLI self-updater.

use super::tray::send_desktop_notification;
use crate::i18n::{fmt1, fmt2, t, Str};
use crate::updater;
use std::fs;
use std::path::PathBuf;
use std::process::Command;

pub fn install_systemd_service() -> Result<(), String> {
    use std::os::unix::fs::PermissionsExt;
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let target = PathBuf::from("/usr/local/bin/tvpower-server");
    if exe != target {
        if let Ok(meta) = fs::symlink_metadata(&target) {
            if meta.file_type().is_symlink() {
                return Err(format!("Refusing to overwrite symlink at {}", target.display()));
            }
        }
        // Copy to a sibling temp file + chmod 0755 + atomic rename so live upgrades never hit ETXTBSY
        let tmp = PathBuf::from(format!("/usr/local/bin/.tvpower-server.new.{}", std::process::id()));
        let _ = fs::remove_file(&tmp);
        fs::copy(&exe, &tmp)
            .map_err(|e| format!("Failed copying binary to {} (run with sudo): {}", tmp.display(), e))?;
        let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o755));
        fs::rename(&tmp, &target).map_err(|e| {
            let _ = fs::remove_file(&tmp);
            format!("Failed installing binary to {} (run with sudo): {}", target.display(), e)
        })?;
    }

    // Ensure uinput module loads at boot & desktop users in `input` group can open /dev/uinput
    let _ = fs::create_dir_all("/etc/modules-load.d");
    let _ = fs::write("/etc/modules-load.d/tvpower-uinput.conf", "uinput\n");
    let _ = Command::new("modprobe").arg("uinput").status();
    let udev = "KERNEL==\"uinput\", MODE=\"0660\", GROUP=\"input\", OPTIONS+=\"static_node=uinput\"\n";
    let _ = fs::write("/etc/udev/rules.d/99-tvpower-uinput.rules", udev);
    let _ = Command::new("udevadm").args(["control", "--reload-rules"]).status();
    let _ = Command::new("udevadm")
        .args(["trigger", "--subsystem-match=misc", "--sysname-match=uinput"])
        .status();

    let unit = "\
[Unit]
Description=TV Power Wi-Fi PC Mouse & Keyboard Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=/usr/local/bin/tvpower-server --headless
Restart=always
RestartSec=2
NoNewPrivileges=yes
PrivateTmp=yes
ProtectKernelTunables=yes

[Install]
WantedBy=multi-user.target
";
    fs::write("/etc/systemd/system/tvpower-server.service", unit)
        .map_err(|e| format!("Failed writing systemd unit (run with sudo): {}", e))?;

    let st = Command::new("systemctl")
        .args(["daemon-reload"])
        .status()
        .map_err(|e| e.to_string())?;
    if !st.success() {
        return Err("systemctl daemon-reload failed".into());
    }
    let st = Command::new("systemctl")
        .args(["enable", "--now", "tvpower-server.service"])
        .status()
        .map_err(|e| e.to_string())?;
    if !st.success() {
        return Err("systemctl enable --now failed".into());
    }
    println!("Installed & started tvpower-server.service (Wayland, X11, and Login Screen ready).");
    Ok(())
}

pub fn uninstall_systemd_service() -> Result<(), String> {
    let _ = Command::new("systemctl")
        .args(["disable", "--now", "tvpower-server.service"])
        .status();
    let _ = fs::remove_file("/etc/systemd/system/tvpower-server.service");
    let _ = fs::remove_file("/etc/udev/rules.d/99-tvpower-uinput.rules");
    let _ = fs::remove_file("/etc/modules-load.d/tvpower-uinput.conf");
    let _ = Command::new("systemctl").args(["daemon-reload"]).status();
    println!("Removed tvpower-server.service.");
    Ok(())
}

/// Checks GitHub Releases for a newer Linux package; when `apply` is true, updates the
/// running AppImage in-place or installs the matching `.deb`, Arch `.pkg.tar.zst`, or `.rpm`.
pub fn check_for_updates(apply: bool) -> Result<(), String> {
    let info = updater::fetch_latest_release()?;
    if !updater::is_newer(&info.version, updater::CURRENT_VERSION) {
        let msg = fmt1(Str::LinuxNotifUpToDateBody, updater::CURRENT_VERSION);
        println!("{}", msg);
        send_desktop_notification(t(Str::AppName), &msg);
        return Ok(());
    }

    let avail_msg = fmt2(
        Str::LinuxNotifUpdateAvailBody,
        &info.version,
        updater::CURRENT_VERSION,
    );
    println!("{}", avail_msg);
    if !apply {
        send_desktop_notification(t(Str::LinuxNotifUpdateAvailTitle), &avail_msg);
        return Ok(());
    }

    // 1. Portable AppImage (zero-admin in-place replacement)
    if let Ok(appimage_path) = std::env::var("APPIMAGE") {
        if let Some((name, url)) = info.find_asset(|n| n.ends_with(".AppImage")) {
            use std::os::unix::fs::PermissionsExt;
            let tmp = PathBuf::from(format!("{}.new", appimage_path));
            println!("Downloading {}...", name);
            updater::download_and_verify_asset(&info, name, url, &tmp)?;
            fs::set_permissions(&tmp, fs::Permissions::from_mode(0o755))
                .map_err(|e| format!("Failed setting permissions on AppImage: {}", e))?;
            fs::rename(&tmp, &appimage_path)
                .map_err(|e| format!("Failed replacing AppImage: {}", e))?;
            println!("Updated {} to v{}. Restart TV Power Server to use the new version.", appimage_path, info.version);
            return Ok(());
        }
    }

    let make_private_download_path = |asset_name: &str| -> Result<(PathBuf, PathBuf), String> {
        use std::os::unix::fs::PermissionsExt;
        let safe_name = std::path::Path::new(asset_name)
            .file_name()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty() && !s.contains(".."))
            .ok_or_else(|| "Invalid update asset filename".to_string())?;
        let dir = std::env::temp_dir().join(format!(
            "tvpower-upd-{}-{}",
            std::process::id(),
            &crate::auth::generate_secret_hex()[..12]
        ));
        fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        fs::set_permissions(&dir, fs::Permissions::from_mode(0o700))
            .map_err(|e| e.to_string())?;
        Ok((dir.clone(), dir.join(safe_name)))
    };

    // 2. Distro package managers: Debian/Ubuntu (.deb), Arch (.pkg.tar.zst), Fedora/RHEL (.rpm)
    struct PkgManager<'a> {
        probe_bin: &'a str,
        probe_args: &'a [&'a str],
        ext: &'a str,
        install_args: &'a [&'a str],
        mgr_name: &'a str,
    }
    let managers = [
        PkgManager { probe_bin: "dpkg", probe_args: &["-s", "tvpower-server"], ext: ".deb", install_args: &["apt", "install", "-y"], mgr_name: "apt" },
        PkgManager { probe_bin: "pacman", probe_args: &["-Q", "tvpower-server"], ext: ".pkg.tar.zst", install_args: &["pacman", "-U", "--noconfirm"], mgr_name: "pacman" },
        PkgManager { probe_bin: "rpm", probe_args: &["-q", "tvpower-server"], ext: ".rpm", install_args: &["rpm", "-Uvh", "--nosignature"], mgr_name: "rpm" },
    ];
    for PkgManager { probe_bin, probe_args, ext, install_args, mgr_name } in managers {
        let installed = Command::new(probe_bin)
            .args(probe_args)
            .status()
            .map(|s| s.success())
            .unwrap_or(false);
        if !installed {
            continue;
        }
        if let Some((name, url)) = info.find_asset(|n| n.ends_with(ext)) {
            let (tmp_dir, dest) = make_private_download_path(name)?;
            println!("Downloading {}...", name);
            if let Err(e) = updater::download_and_verify_asset(&info, name, url, &dest) {
                let _ = fs::remove_dir_all(&tmp_dir);
                return Err(e);
            }
            let mut cmd = Command::new("sudo");
            cmd.args(install_args).arg(&dest);
            let st = cmd.status().map_err(|e| e.to_string())?;
            if st.success() {
                let _ = fs::remove_dir_all(&tmp_dir);
                println!("Updated tvpower-server to v{} via {}.", info.version, mgr_name);
                return Ok(());
            }
            return Err(format!(
                "Downloaded {} — install manually with: sudo {} {}",
                dest.display(),
                install_args.join(" "),
                dest.display()
            ));
        }
    }

    println!("Download the latest package from: {}", info.html_url);
    Ok(())
}
