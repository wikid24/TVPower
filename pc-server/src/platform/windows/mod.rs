//! Windows platform module split into focused submodules:
//! - ffi: Win32 types, constants, extern blocks, and UTF-16 helpers
//! - input: Direct Win32 SendInput, Session-0 console input agent, app launch, and icon extraction
//! - service: Windows Service (SCM), Firewall rules, Auto-Start, and Steam/Store registry queries
//! - tray: Native Win32 taskbar tray icon, menu, and user-mode server coordinator
//! - dialogs: Always-on-top PIN dialog, live logs viewer, and WinHTTP self-updater

mod audio_media;
mod dialogs;
mod ffi;
mod gamepad;
mod input;
mod service;
mod sharing_win;
mod tray;

use crate::i18n::{fmt1, t, Str};
use std::path::PathBuf;

pub use dialogs::{apply_self_update, run_standalone_update_check};
pub(crate) use ffi::{to_wide, trim_working_set};
pub use input::{extract_file_icon_png, launch_target_as_user, run_input_agent};
pub use service::{
    enumerate_store_app_packages, fix_windows_firewall, install_windows_service,
    read_store_app_capability_name, remove_windows_firewall, resolve_indirect_string,
    run_windows_service, start_windows_service, steam_registry_paths, stop_windows_service,
    uninstall_windows_service,
};
pub use tray::{run_tray_app, show_info_box};

pub fn hostname() -> String {
    std::env::var("COMPUTERNAME").unwrap_or_else(|_| "Windows PC".into())
}

pub fn user_tokens_path() -> PathBuf {
    let base = std::env::var("APPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(|_| std::env::temp_dir());
    base.join("TVPowerServer").join("tokens.txt")
}

pub fn service_tokens_path() -> PathBuf {
    let base = std::env::var("ProgramData")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from(r"C:\ProgramData"));
    base.join("TVPowerServer").join("tokens.txt")
}

pub fn run_cli(args: &[String]) {
    if args.iter().any(|a| a == "--service") {
        run_windows_service();
        return;
    }
    if args.iter().any(|a| a == "--win-clip-get") {
        sharing_win::run_win_clipboard_cli(false);
        return;
    }
    if args.iter().any(|a| a == "--win-clip-set") {
        sharing_win::run_win_clipboard_cli(true);
        return;
    }
    if let Some(pos) = args.iter().position(|a| a == "--input-agent") {
        if args.len() > pos + 1 {
            if let Ok(port) = args[pos + 1].parse::<u16>() {
                let cli_secret = args.get(pos + 2).map(|s| s.as_str());
                run_input_agent(port, cli_secret);
            }
        }
        return;
    }
    if let Some(pos) = args.iter().position(|a| a == "--apply-update") {
        if args.len() > pos + 2 {
            let delay_ms = args[pos + 1].parse::<u64>().unwrap_or(2000).min(15_000);
            let copy_self = args.get(pos + 3).map(|s| s == "--copy").unwrap_or(false);
            apply_self_update(delay_ms, &args[pos + 2], copy_self);
        }
        return;
    }
    let quiet = args.iter().any(|a| a == "--quiet");
    let user_tokens_arg = args
        .iter()
        .position(|a| a == "--user-tokens")
        .and_then(|i| args.get(i + 1))
        .map(PathBuf::from);
    if args.iter().any(|a| a == "--install-service") {
        match install_windows_service(user_tokens_arg) {
            Ok(()) => {
                if !quiet {
                    show_info_box(t(Str::AppName), t(Str::DialogInstallServiceOk));
                }
            }
            Err(e) => show_info_box(
                t(Str::DialogInstallServiceFailTitle),
                &fmt1(Str::DialogInstallServiceFailBody, &e),
            ),
        }
        return;
    }
    if args.iter().any(|a| a == "--uninstall-service") {
        match uninstall_windows_service(user_tokens_arg) {
            Ok(()) => {
                if !quiet {
                    show_info_box(t(Str::AppName), t(Str::DialogUninstallServiceOk));
                }
            }
            Err(e) => show_info_box(
                t(Str::DialogUninstallServiceFailTitle),
                &fmt1(Str::DialogUninstallServiceFailBody, &e),
            ),
        }
        return;
    }
    if args.iter().any(|a| a == "--fix-firewall") {
        match fix_windows_firewall() {
            Ok(()) => {
                if !quiet {
                    show_info_box(t(Str::AppName), t(Str::DialogFirewallOk));
                }
            }
            Err(e) => show_info_box(
                t(Str::DialogFirewallFailTitle),
                &fmt1(Str::DialogFirewallFailBody, &e),
            ),
        }
        return;
    }
    if args.iter().any(|a| a == "--remove-firewall") {
        match remove_windows_firewall() {
            Ok(()) => {
                if !quiet {
                    show_info_box(t(Str::AppName), t(Str::DialogFirewallRemoveOk));
                }
            }
            Err(e) => show_info_box(
                t(Str::DialogFirewallRemoveFailTitle),
                &fmt1(Str::DialogFirewallRemoveFailBody, &e),
            ),
        }
        return;
    }
    if args.iter().any(|a| a == "--start-service") {
        if let Err(e) = start_windows_service() {
            show_info_box(t(Str::AppName), &e);
        }
        return;
    }
    if args.iter().any(|a| a == "--stop-service") {
        if let Err(e) = stop_windows_service() {
            show_info_box(t(Str::AppName), &e);
        }
        return;
    }
    if args.iter().any(|a| a == "--check-update" || a == "--update") {
        run_standalone_update_check();
        return;
    }
    let sharing_overrides = crate::sharing::parse_sharing_cli_overrides(args);
    run_tray_app(sharing_overrides);
}
