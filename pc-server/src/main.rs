//! TV Power PC Server — Lightweight native Wi-Fi Mouse & Keyboard server for Windows & Linux.
//!
//! Default mode: runs immediately with ZERO admin rights as a tiny taskbar/tray app.
//! Optional elevated service mode: installs a background system service so mouse & keyboard
//! also work on the Windows Login Screen, UAC prompts, and Linux display-manager login screens.

#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

mod apps;
mod auth;
mod crypto;
mod hid_map;
mod i18n;
mod platform;
mod protocol;
mod server;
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
