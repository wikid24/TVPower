//! Windows implementation split into focused submodules:
//! - fi: Win32 types, constants, extern blocks, and UTF-16 helpers
//! - input: Direct Win32 SendInput, Session-0 console input agent, app launch, and icon extraction
//! - service: Windows Service (SCM), Firewall rules, Auto-Start, and Steam/Store registry queries
//! - 	ray: Native Win32 taskbar tray icon, menu, and user-mode server coordinator
//! - dialogs: Always-on-top PIN dialog, live logs viewer, and WinHTTP self-updater

mod dialogs;
mod ffi;
mod input;
mod service;
mod tray;

use std::path::PathBuf;

pub use dialogs::{apply_self_update, run_standalone_update_check};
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
