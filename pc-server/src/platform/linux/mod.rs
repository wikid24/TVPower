//! Linux platform module:
//! - input: `/dev/uinput` + X11 XTest fallback, sysfs lock LEDs, and system actions
//! - tray: GTK3/AppIndicator3 system tray, desktop notifications, and server runner
//! - service: systemd service + udev installer and CLI self-updater

mod audio_media;
mod gamepad;
mod input;
mod service;
mod tray;

pub use service::{check_for_updates, install_systemd_service, uninstall_systemd_service};
pub use tray::run_app;

pub(crate) fn trim_working_set() {}

pub fn run_cli(args: &[String]) {
    if args.iter().any(|a| a == "--check-update") {
        if let Err(e) = check_for_updates(false) {
            eprintln!("{}", e);
            std::process::exit(1);
        }
        return;
    }
    if args.iter().any(|a| a == "--update") {
        if let Err(e) = check_for_updates(true) {
            eprintln!("{}", e);
            std::process::exit(1);
        }
        return;
    }
    if args.iter().any(|a| a == "--install-service") {
        if let Err(e) = install_systemd_service() {
            eprintln!("{}", e);
            std::process::exit(1);
        }
        return;
    }
    if args.iter().any(|a| a == "--uninstall-service") {
        if let Err(e) = uninstall_systemd_service() {
            eprintln!("{}", e);
            std::process::exit(1);
        }
        return;
    }
    let headless = args.iter().any(|a| a == "--headless" || a == "--service");
    let sharing_overrides = crate::sharing::parse_sharing_cli_overrides(args);
    run_app(headless, sharing_overrides);
}
