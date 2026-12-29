//! TV Power PC Server — Lightweight native Wi-Fi Mouse & Keyboard server for Windows, Linux & macOS.
//!
//! Default mode: runs immediately with ZERO admin rights as a tiny taskbar/tray/menu-bar app.
//! Optional background mode: installs a Windows Service, Linux systemd service, or macOS LaunchAgent.

#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

mod apps;
mod auth;
mod crypto;
mod hid_map;
mod i18n;
mod json;
mod platform;
mod process;
mod protocol;
mod server;
mod sharing;
mod updater;

fn main() {
    let args: Vec<String> = std::env::args().collect();

    if args.iter().any(|a| a == "--version" || a == "-V") {
        println!("tvpower-server {}", updater::CURRENT_VERSION);
        return;
    }

    if args.iter().any(|a| a == "--help" || a == "-h") {
        println!("TV Power PC Server v{}", updater::CURRENT_VERSION);
        println!("Usage: tvpower-server [OPTIONS]");
        println!("  --headless            Run without system tray icon");
        println!("  --disable-sharing     Disable clipboard, URL, and file sharing for this run");
        println!("  --share-dir <PATH>    Override destination folder for received files");
        println!("  --check-update        Check GitHub Releases for a newer PC Server version");
        println!("  --update              Download and install the latest PC Server update");
        println!("  --install-service     Install background system service (requires admin/sudo)");
        println!("  --uninstall-service   Remove background system service (requires admin/sudo)");
        println!("  -V, --version         Print version information");
        println!("  -h, --help            Print this help message");
        return;
    }

    platform::run_cli(&args);
}
