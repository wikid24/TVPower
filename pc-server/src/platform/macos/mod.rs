//! macOS platform module (Phase 1 Beta):
//! - input: CoreGraphics mouse/keyboard/scroll/Unicode, IOKit media & Caps Lock, Accessibility check & power actions
//! - audio_media: native CoreAudio volume (VirtualMainVolume + scalar), mute, and persistent-UID output switcher
//! - tray: AppKit NSStatusBar menu bar icon, in-memory NSWorkspace PNG icons, notifications, and clean shutdown
//! - service: launchd LaunchAgent login-item installer and GitHub Releases DMG updater

mod audio_media;
mod input;
mod service;
mod tray;

pub use service::{check_for_updates, install_launch_agent, uninstall_launch_agent};
pub(crate) use tray::extract_app_icon_png;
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
        if let Err(e) = install_launch_agent(true) {
            eprintln!("{}", e);
            std::process::exit(1);
        }
        return;
    }
    if args.iter().any(|a| a == "--uninstall-service") {
        if let Err(e) = uninstall_launch_agent(true) {
            eprintln!("{}", e);
            std::process::exit(1);
        }
        return;
    }
    let headless = args.iter().any(|a| a == "--headless" || a == "--service");
    let sharing_overrides = crate::sharing::parse_sharing_cli_overrides(args);
    run_app(headless, sharing_overrides);
}
