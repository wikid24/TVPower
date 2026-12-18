//! TV Power PC Server — Lightweight native Wi-Fi Mouse & Keyboard server for Windows & Linux.
//!
//! Default mode: runs immediately with ZERO admin rights as a tiny taskbar/tray app.
//! Optional elevated service mode: installs a background system service so mouse & keyboard
//! also work on the Windows Login Screen, UAC prompts, and Linux display-manager login screens.

#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

mod apps;
mod auth;
mod hid_map;
mod protocol;
mod server;
mod updater;

#[cfg(windows)]
mod win;

#[cfg(target_os = "linux")]
mod linux;

fn main() {
    let args: Vec<String> = std::env::args().collect();

    if args.iter().any(|a| a == "--version" || a == "-V") {
        println!("tvpower-server {}", updater::CURRENT_VERSION);
        return;
    }

    #[cfg(windows)]
    {
        if args.iter().any(|a| a == "--service") {
            win::run_windows_service();
            return;
        }
        if let Some(pos) = args.iter().position(|a| a == "--input-agent") {
            if args.len() > pos + 2 {
                if let Ok(port) = args[pos + 1].parse::<u16>() {
                    win::run_input_agent(port, &args[pos + 2]);
                }
            }
            return;
        }
        if let Some(pos) = args.iter().position(|a| a == "--apply-update") {
            if args.len() > pos + 2 {
                let delay_ms = args[pos + 1].parse::<u64>().unwrap_or(2000).min(15_000);
                let copy_self = args.get(pos + 3).map(|s| s == "--copy").unwrap_or(false);
                win::apply_self_update(delay_ms, &args[pos + 2], copy_self);
            }
            return;
        }
        let quiet = args.iter().any(|a| a == "--quiet");
        let user_tokens_arg = args
            .iter()
            .position(|a| a == "--user-tokens")
            .and_then(|i| args.get(i + 1))
            .map(std::path::PathBuf::from);
        if args.iter().any(|a| a == "--install-service") {
            match win::install_windows_service(user_tokens_arg) {
                Ok(()) => {
                    if !quiet {
                        win::show_info_box(
                            "TV Power PC Server",
                            "Windows Service installed and started!\n\n\
                             The tray icon will remain in your taskbar for status & pairing PINs.",
                        );
                    }
                }
                Err(e) => win::show_info_box(
                    "TV Power PC Server — Install Failed",
                    &format!("Could not install Windows Service:\n{}", e),
                ),
            }
            return;
        }
        if args.iter().any(|a| a == "--uninstall-service") {
            match win::uninstall_windows_service(user_tokens_arg) {
                Ok(()) => {
                    if !quiet {
                        win::show_info_box(
                            "TV Power PC Server",
                            "Windows Service uninstalled.\n\n\
                             You can still run TV Power PC Server anytime without admin rights.",
                        );
                    }
                }
                Err(e) => win::show_info_box(
                    "TV Power PC Server — Uninstall Failed",
                    &format!("Could not uninstall Windows Service:\n{}", e),
                ),
            }
            return;
        }
        if args.iter().any(|a| a == "--fix-firewall") {
            match win::fix_windows_firewall() {
                Ok(()) => {
                    if !quiet {
                        win::show_info_box(
                            "TV Power PC Server",
                            "Windows Firewall rules updated!\n\n\
                             Removed any stale block rules and allowed TV Power on ports 47890–47892.\n\
                             Your phone should now discover and connect to this PC immediately.",
                        );
                    }
                }
                Err(e) => win::show_info_box(
                    "TV Power PC Server — Firewall Update Failed",
                    &format!("Could not update Windows Firewall:\n{}", e),
                ),
            }
            return;
        }
        if args.iter().any(|a| a == "--remove-firewall") {
            match win::remove_windows_firewall() {
                Ok(()) => {
                    if !quiet {
                        win::show_info_box(
                            "TV Power PC Server",
                            "All TV Power Windows Firewall rules have been removed.",
                        );
                    }
                }
                Err(e) => win::show_info_box(
                    "TV Power PC Server — Firewall Removal Failed",
                    &format!("Could not remove Windows Firewall rules:\n{}", e),
                ),
            }
            return;
        }
        if args.iter().any(|a| a == "--start-service") {
            if let Err(e) = win::start_windows_service() {
                win::show_info_box("TV Power PC Server", &e);
            }
            return;
        }
        if args.iter().any(|a| a == "--stop-service") {
            if let Err(e) = win::stop_windows_service() {
                win::show_info_box("TV Power PC Server", &e);
            }
            return;
        }
        if args.iter().any(|a| a == "--check-update" || a == "--update") {
            win::run_standalone_update_check();
            return;
        }
        win::run_tray_app();
    }

    #[cfg(target_os = "linux")]
    {
        if args.iter().any(|a| a == "--check-update") {
            if let Err(e) = linux::check_for_updates(false) {
                eprintln!("{}", e);
                std::process::exit(1);
            }
            return;
        }
        if args.iter().any(|a| a == "--update") {
            if let Err(e) = linux::check_for_updates(true) {
                eprintln!("{}", e);
                std::process::exit(1);
            }
            return;
        }
        if args.iter().any(|a| a == "--install-service") {
            if let Err(e) = linux::install_systemd_service() {
                eprintln!("{}", e);
                std::process::exit(1);
            }
            return;
        }
        if args.iter().any(|a| a == "--uninstall-service") {
            if let Err(e) = linux::uninstall_systemd_service() {
                eprintln!("{}", e);
                std::process::exit(1);
            }
            return;
        }
        let headless = args.iter().any(|a| a == "--headless" || a == "--service");
        linux::run_app(headless);
    }

    #[cfg(not(any(windows, target_os = "linux")))]
    {
        eprintln!("TV Power PC Server currently supports Windows and Linux.");
    }
}
