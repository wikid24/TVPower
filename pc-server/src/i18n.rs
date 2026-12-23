//! Lightweight, zero-dependency localization for user-facing PC Server UI strings.
//!
//! Design:
//! - Compile-time checked [`Str`] keys backed by static `&'static str` tables in `.rodata`
//!   (zero external crates, zero heap allocations for static strings, negligible binary size).
//! - Detects OS UI language once via `GetUserDefaultUILanguage()` on Windows or
//!   `LC_ALL` / `LC_MESSAGES` / `LANG` on Linux (with optional `TVPOWER_LANG` override).
//! - Uses positional placeholders (`{0}`, `{1}`, `{2}`) so future translations can freely
//!   reorder arguments for target-language grammar.
//! - Scoped strictly to end-user UI (tray menus, tooltips, notifications, and dialogs);
//!   internal IPC commands, protocol payloads, and developer logs stay unlocalized.

#![allow(dead_code)]

use std::sync::OnceLock;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Locale {
    En,
}

static ACTIVE_LOCALE: OnceLock<Locale> = OnceLock::new();

pub fn current_locale() -> Locale {
    *ACTIVE_LOCALE.get_or_init(detect_locale)
}

fn detect_locale() -> Locale {
    if let Ok(override_lang) = std::env::var("TVPOWER_LANG") {
        if let Some(loc) = parse_locale_tag(&override_lang) {
            return loc;
        }
    }
    #[cfg(windows)]
    {
        #[link(name = "kernel32")]
        extern "system" {
            fn GetUserDefaultUILanguage() -> u16;
        }
        let lang_id = unsafe { GetUserDefaultUILanguage() };
        if let Some(loc) = locale_from_win_lang_id(lang_id) {
            return loc;
        }
    }
    #[cfg(not(windows))]
    {
        for var in ["LC_ALL", "LC_MESSAGES", "LANG"] {
            if let Ok(val) = std::env::var(var) {
                if let Some(loc) = parse_locale_tag(&val) {
                    return loc;
                }
            }
        }
    }
    Locale::En
}

/// Maps a BCP-47 / POSIX locale tag (e.g. `"en_US.UTF-8"`, `"es-MX"`) to a supported [`Locale`].
pub fn parse_locale_tag(tag: &str) -> Option<Locale> {
    let trimmed = tag.trim();
    if trimmed.is_empty() {
        return None;
    }
    let base = trimmed
        .split(['.', '@'])
        .next()
        .unwrap_or("")
        .split(['_', '-'])
        .next()
        .unwrap_or("");
    if base.eq_ignore_ascii_case("en") {
        Some(Locale::En)
    } else {
        None
    }
}

/// Maps a Windows `LANGID` primary language ID (`lang_id & 0x03FF`) to a supported [`Locale`].
#[cfg_attr(not(windows), allow(dead_code))]
pub fn locale_from_win_lang_id(lang_id: u16) -> Option<Locale> {
    match lang_id & 0x03FF {
        0x09 => Some(Locale::En), // LANG_ENGLISH
        _ => None,
    }
}

/// Typed keys for all user-facing PC Server UI strings (Windows & Linux).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Str {
    // Shared product & common labels
    AppName,
    CommonDismiss,
    CommonDecline15m,
    CommonRefresh,
    CommonCopyAll,
    CommonClear,
    CommonClose,
    CommonExit,

    // Tray tooltips & balloons (Windows)
    TrayTipFirewallBlocked,
    TrayTipStopped,
    TrayTipConnected,
    TrayTipService,
    TrayTipRunning,
    TrayTipPinWaiting,
    TrayBalloonFirewallTitle,
    TrayBalloonFirewallBody,
    TrayBalloonPinTitle,
    TrayBalloonPinBodyAnon,
    TrayBalloonPinBodyWho,

    // Tray context menu (Windows)
    MenuStatusStopped,
    MenuStatusServiceOutdated,
    MenuStatusServiceOldLabel,
    MenuStatusConnected,
    MenuStatusService,
    MenuStatusUserMode,
    MenuWifiIp,
    MenuShowPin,
    MenuStopServerService,
    MenuStartServerService,
    MenuStopServer,
    MenuStartServer,
    MenuViewLogs,
    MenuCheckUpdates,
    MenuRemoveFirewall,
    MenuFixFirewallBlocked,
    MenuAllowFirewall,
    MenuUpdateService,
    MenuUninstallService,
    MenuInstallService,
    MenuStartOnBoot,
    MenuLockPairings,
    MenuClearPaired,

    // PIN dialog & Log viewer (Windows)
    PinWindowTitle,
    PinHeaderAnon,
    PinHeaderFrom,
    PinCaption,
    LogWindowTitle,

    // Lifecycle, service & firewall dialogs (Windows)
    DialogAlreadyRunningTitle,
    DialogAlreadyRunningBody,
    DialogFirstRunTitle,
    DialogFirstRunBody,
    DialogUpdateServiceTitle,
    DialogUpdateServiceOlderLabel,
    DialogUpdateServiceBodyDuplicate,
    DialogUpdateServiceBodyStartup,
    DialogUninstallServiceTitle,
    DialogUninstallServiceBody,
    DialogStartServerFailed,
    DialogInstallServiceOk,
    DialogInstallServiceFailTitle,
    DialogInstallServiceFailBody,
    DialogUninstallServiceOk,
    DialogUninstallServiceFailTitle,
    DialogUninstallServiceFailBody,
    DialogFirewallOk,
    DialogFirewallFailTitle,
    DialogFirewallFailBody,
    DialogFirewallRemoveOk,
    DialogFirewallRemoveFailTitle,
    DialogFirewallRemoveFailBody,

    // Self-updater dialogs (Windows)
    DialogUpdateCheckTitle,
    DialogUpdateCheckFailed,
    DialogUpToDateTitle,
    DialogUpToDateBody,
    DialogUpdateAvailTitle,
    DialogUpdateAvailManualBody,
    DialogUpdateAvailPromptBody,
    DialogUpdateFailTitle,
    DialogUpdateDownloadFailed,
    DialogUpdateInvalidExe,

    // Linux tray & desktop notifications
    LinuxTrayTitle,
    LinuxTrayBackend,
    LinuxTrayCheckUpdates,
    LinuxTrayQuit,
    LinuxNotifUpdateCheckFailedTitle,
    LinuxNotifPinTitle,
    LinuxNotifPinBody,
    LinuxNotifUpToDateBody,
    LinuxNotifUpdateAvailTitle,
    LinuxNotifUpdateAvailBody,
}

/// Returns the localized static string for `key` in the active OS locale.
pub fn t(key: Str) -> &'static str {
    translate(current_locale(), key)
}

/// Formats a localized template string replacing `{0}` with `a0`.
pub fn fmt1(key: Str, a0: &str) -> String {
    t(key).replace("{0}", a0)
}

/// Formats a localized template string replacing `{0}` and `{1}`.
pub fn fmt2(key: Str, a0: &str, a1: &str) -> String {
    t(key).replace("{0}", a0).replace("{1}", a1)
}

/// Formats a localized template string replacing `{0}`, `{1}`, and `{2}`.
pub fn fmt3(key: Str, a0: &str, a1: &str, a2: &str) -> String {
    t(key)
        .replace("{0}", a0)
        .replace("{1}", a1)
        .replace("{2}", a2)
}

pub fn translate(locale: Locale, key: Str) -> &'static str {
    match locale {
        Locale::En => translate_en(key),
    }
}

fn translate_en(key: Str) -> &'static str {
    match key {
        Str::AppName => "TV Power PC Server",
        Str::CommonDismiss => "Dismiss",
        Str::CommonDecline15m => "Decline (15m)",
        Str::CommonRefresh => "Refresh",
        Str::CommonCopyAll => "Copy All",
        Str::CommonClear => "Clear",
        Str::CommonClose => "Close",
        Str::CommonExit => "Exit",

        Str::TrayTipFirewallBlocked => "TV Power Server (Firewall Blocked!) · {0}",
        Str::TrayTipStopped => "TV Power Server (Stopped) · {0}",
        Str::TrayTipConnected => "TV Power Server · Connected: {0}",
        Str::TrayTipService => "TV Power Server (Service: Full System Access) · {0}",
        Str::TrayTipRunning => "TV Power Server · {0}",
        Str::TrayTipPinWaiting => "TV Power Server · Pairing PIN waiting",
        Str::TrayBalloonFirewallTitle => "Windows Firewall Blocking TV Power",
        Str::TrayBalloonFirewallBody => "Click this tray icon → Fix Windows Firewall so your phone can connect.",
        Str::TrayBalloonPinTitle => "TV Power — Pairing Request",
        Str::TrayBalloonPinBodyAnon => "PIN: {0} — click the tray icon to view or decline.",
        Str::TrayBalloonPinBodyWho => "{0} requested pairing (PIN: {1}). Click the tray icon to view or decline.",

        Str::MenuStatusStopped => "TV Power v{0} · Stopped",
        Str::MenuStatusServiceOutdated => "TV Power Service ({0}) · Update to v{1}",
        Str::MenuStatusServiceOldLabel => "old",
        Str::MenuStatusConnected => "TV Power v{0} · Connected: {1}",
        Str::MenuStatusService => "TV Power v{0} · Service (Full System Access)",
        Str::MenuStatusUserMode => "TV Power v{0} · Running (User Mode)",
        Str::MenuWifiIp => "Wi-Fi IP: {0} (Port 47891)",
        Str::MenuShowPin => "Show Pairing PIN ({0})…",
        Str::MenuStopServerService => "Stop Server (Service)",
        Str::MenuStartServerService => "Start Server (Service)",
        Str::MenuStopServer => "Stop Server",
        Str::MenuStartServer => "Start Server",
        Str::MenuViewLogs => "View Connection Logs…",
        Str::MenuCheckUpdates => "Check for Updates…",
        Str::MenuRemoveFirewall => "Remove Windows Firewall Rules",
        Str::MenuFixFirewallBlocked => "Fix Windows Firewall (Blocked!)",
        Str::MenuAllowFirewall => "Allow Through Windows Firewall",
        Str::MenuUpdateService => "Update Windows Service to v{0}",
        Str::MenuUninstallService => "Uninstall Windows Service",
        Str::MenuInstallService => "Install Windows Service (One-Time Setup)",
        Str::MenuStartOnBoot => "Start on Windows Boot",
        Str::MenuLockPairings => "Lock New Pairings",
        Str::MenuClearPaired => "Clear All Paired Devices",

        Str::PinWindowTitle => "TV Power — Pairing PIN",
        Str::PinHeaderAnon => "Pairing Request",
        Str::PinHeaderFrom => "Pairing request from {0}",
        Str::PinCaption => "Enter this code in TV Power on your phone (PC IP: {0}).\nCloses automatically once paired.",
        Str::LogWindowTitle => "TV Power PC Server — Connection Logs",

        Str::DialogAlreadyRunningTitle => "TV Power PC Server Already Running",
        Str::DialogAlreadyRunningBody => "Another TV Power PC Server instance is already running in the system tray.\n\nRight-click the existing tray icon and click Exit, then launch v{0} again.",
        Str::DialogFirstRunTitle => "TV Power PC Server — One-Time Setup",
        Str::DialogFirstRunBody => "TV Power PC Server is now running in your taskbar tray.\n\nWould you like to install the optional Windows Service?\n• One-time setup — never asks for admin rights again, even after reboots\n• Lets your phone control apps that require administrator rights, UAC prompts, and the Windows login screen\n• Can be uninstalled anytime in 1 click from the tray icon\n\nClick \"No\" to stay in standard User Mode without admin rights.",
        Str::DialogUpdateServiceTitle => "TV Power PC Server — Update Windows Service",
        Str::DialogUpdateServiceOlderLabel => "an older version (<= 2.1.7)",
        Str::DialogUpdateServiceBodyDuplicate => "The installed TV Power Windows Service is running {0}.\n\nUpdate the Windows Service to v{1} now?\n\nThis replaces C:\\ProgramData\\TVPowerServer\\tvpower-server.exe and restarts the service (paired devices stay connected).",
        Str::DialogUpdateServiceBodyStartup => "The installed TV Power Windows Service is running {0}.\n\nUpdate the Windows Service to v{1} now so your phone can use the latest PC features?",
        Str::DialogUninstallServiceTitle => "TV Power PC Server — Uninstall Windows Service?",
        Str::DialogUninstallServiceBody => "Are you sure you want to uninstall the TV Power Windows Service?\n\nIf you continue:\n• TV Power will switch back to standard User Mode (paired devices stay connected)\n• Your phone will no longer be able to control apps that require administrator rights, UAC prompts, or the Windows login screen\n• Automatic startup on boot will stop unless you enable \"Start on Windows Boot\" in the tray menu\n\nYou can reinstall the Windows Service anytime from the tray icon.",
        Str::DialogStartServerFailed => "Could not start server:\n{0}",
        Str::DialogInstallServiceOk => "Windows Service installed and started!\n\nThe tray icon will remain in your taskbar for status & pairing PINs.",
        Str::DialogInstallServiceFailTitle => "TV Power PC Server — Install Failed",
        Str::DialogInstallServiceFailBody => "Could not install Windows Service:\n{0}",
        Str::DialogUninstallServiceOk => "Windows Service uninstalled.\n\nYou can still run TV Power PC Server anytime without admin rights.",
        Str::DialogUninstallServiceFailTitle => "TV Power PC Server — Uninstall Failed",
        Str::DialogUninstallServiceFailBody => "Could not uninstall Windows Service:\n{0}",
        Str::DialogFirewallOk => "Windows Firewall rules updated!\n\nRemoved any stale block rules and allowed TV Power on ports 47890–47892.\nYour phone should now discover and connect to this PC immediately.",
        Str::DialogFirewallFailTitle => "TV Power PC Server — Firewall Update Failed",
        Str::DialogFirewallFailBody => "Could not update Windows Firewall:\n{0}",
        Str::DialogFirewallRemoveOk => "All TV Power Windows Firewall rules have been removed.",
        Str::DialogFirewallRemoveFailTitle => "TV Power PC Server — Firewall Removal Failed",
        Str::DialogFirewallRemoveFailBody => "Could not remove Windows Firewall rules:\n{0}",

        Str::DialogUpdateCheckTitle => "TV Power PC Server — Update Check",
        Str::DialogUpdateCheckFailed => "Could not check for updates:\n{0}",
        Str::DialogUpToDateTitle => "TV Power PC Server — Up to Date",
        Str::DialogUpToDateBody => "You are already running the latest version (v{0}).",
        Str::DialogUpdateAvailTitle => "TV Power PC Server — Update Available",
        Str::DialogUpdateAvailManualBody => "TV Power v{0} is available (installed: v{1}).\n\nDownload it from:\n{2}",
        Str::DialogUpdateAvailPromptBody => "A new version of TV Power PC Server is available!\n\nInstalled: v{0}\nAvailable: v{1}\n\nDownload and install the update now?",
        Str::DialogUpdateFailTitle => "TV Power PC Server — Update Failed",
        Str::DialogUpdateDownloadFailed => "Download failed:\n{0}",
        Str::DialogUpdateInvalidExe => "Downloaded file did not verify as a valid Windows executable.",

        Str::LinuxTrayTitle => "TV Power PC Server v{0} ({1})",
        Str::LinuxTrayBackend => "Backend: {0}",
        Str::LinuxTrayCheckUpdates => "Check for Updates",
        Str::LinuxTrayQuit => "Quit TV Power Server",
        Str::LinuxNotifUpdateCheckFailedTitle => "TV Power Update Check Failed",
        Str::LinuxNotifPinTitle => "TV Power Pairing PIN",
        Str::LinuxNotifPinBody => "{0} wants to connect.\nPIN: {1}",
        Str::LinuxNotifUpToDateBody => "TV Power PC Server v{0} is up to date.",
        Str::LinuxNotifUpdateAvailTitle => "TV Power Update Available",
        Str::LinuxNotifUpdateAvailBody => "TV Power PC Server v{0} is available (installed: v{1}). Run `tvpower-server --update` to install.",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_posix_and_bcp47_tags() {
        assert_eq!(parse_locale_tag("en_US.UTF-8"), Some(Locale::En));
        assert_eq!(parse_locale_tag("EN-gb"), Some(Locale::En));
        assert_eq!(parse_locale_tag("en@euro"), Some(Locale::En));
        assert_eq!(parse_locale_tag("C"), None);
        assert_eq!(parse_locale_tag(""), None);
        assert_eq!(parse_locale_tag("fr_FR.UTF-8"), None);
    }

    #[test]
    fn win_primary_lang_id_maps_english() {
        assert_eq!(locale_from_win_lang_id(0x0409), Some(Locale::En)); // en-US
        assert_eq!(locale_from_win_lang_id(0x0809), Some(Locale::En)); // en-GB
        assert_eq!(locale_from_win_lang_id(0x040C), None); // fr-FR -> falls back to En in detect_locale
    }

    #[test]
    fn formatting_replaces_positional_placeholders() {
        assert_eq!(
            fmt2(Str::MenuStatusConnected, "2.3.0", "Pixel 9"),
            "TV Power v2.3.0 · Connected: Pixel 9"
        );
        assert_eq!(
            fmt3(
                Str::DialogUpdateAvailManualBody,
                "2.4.0",
                "2.3.0",
                "https://example.test"
            ),
            "TV Power v2.4.0 is available (installed: v2.3.0).\n\nDownload it from:\nhttps://example.test"
        );
    }
}
