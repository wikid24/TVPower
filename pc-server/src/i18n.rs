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
    Fr,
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
        #[cfg(target_os = "macos")]
        {
            // Prefer UI language list (AppleLanguages) before region formatting (AppleLocale)
            if let Ok(out) = std::process::Command::new("/usr/bin/defaults")
                .args(["read", "-g", "AppleLanguages"])
                .output()
            {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout);
                    if let Some(loc) = parse_apple_languages_output(&s) {
                        return loc;
                    }
                }
            }
            if let Ok(out) = std::process::Command::new("/usr/bin/defaults")
                .args(["read", "-g", "AppleLocale"])
                .output()
            {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout);
                    if let Some(loc) = parse_locale_tag(&s) {
                        return loc;
                    }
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
    } else if base.eq_ignore_ascii_case("fr") {
        Some(Locale::Fr)
    } else {
        None
    }
}

/// Parses the first language entry from `defaults read -g AppleLanguages` output, e.g.:
/// `(\n    "fr-CA",\n    "en-US"\n)`
#[cfg(any(target_os = "macos", test))]
pub fn parse_apple_languages_output(output: &str) -> Option<Locale> {
    for line in output.lines() {
        let trimmed = line.trim().trim_end_matches(',').trim();
        let unquoted = trimmed.trim_matches('"').trim();
        if unquoted.is_empty() || unquoted == "(" || unquoted == ")" {
            continue;
        }
        return parse_locale_tag(unquoted);
    }
    None
}

/// Maps a Windows `LANGID` primary language ID (`lang_id & 0x03FF`) to a supported [`Locale`].
#[cfg_attr(not(windows), allow(dead_code))]
pub fn locale_from_win_lang_id(lang_id: u16) -> Option<Locale> {
    match lang_id & 0x03FF {
        0x09 => Some(Locale::En), // LANG_ENGLISH
        0x0C => Some(Locale::Fr), // LANG_FRENCH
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
    MenuGamepadDriverReady,
    MenuGamepadDriverInstall,
    MenuLockPairings,
    MenuDisableSharing,
    MenuEnableSharing,
    MenuOpenShareFolder,
    MenuChooseShareFolder,
    MenuReceivingFile,
    MenuCancelCurrentTransfer,
    MenuCancelAllTransfers,
    MenuClearPaired,

    // Sharing & transfer notifications
    NotifTransferStartTitle,
    NotifTransferStartOne,
    NotifTransferStartMany,
    NotifTransferCompleteTitle,
    NotifTransferCompleteOne,
    NotifTransferCompleteMany,
    NotifTransferInterruptedTitle,
    NotifTransferInterruptedOne,
    NotifTransferInterruptedPartial,
    NotifTransferCancelledTitle,
    NotifTransferCancelledNone,
    NotifTransferCancelledPartial,
    NotifSharingEnabled,
    NotifSharingDisabled,
    ChooseShareFolderPrompt,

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
    DialogGamepadReadyTitle,
    DialogGamepadReadyBody,
    DialogGamepadInstallTitle,
    DialogGamepadInstallBody,

    // Self-updater dialogs (Windows)
    DialogUpdateCheckTitle,
    DialogUpdateCheckFailed,
    DialogUpToDateTitle,
    DialogUpToDateBody,
    DialogUpdateAvailTitle,
    DialogUpdateAvailManualBody,
    DialogUpdateAvailPromptBody,
    DialogUpdateFailTitle,
    DialogUpdateCancelled,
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

    // macOS menu bar & notifications
    MacTrayAccessibilityMissing,
    MacTrayOpenAccessibility,
    MacTrayInstallLoginItem,
    MacTrayRemoveLoginItem,
    MacNotifAccessibilityTitle,
    MacNotifAccessibilityBody,
    MacNotifUpdateAvailBody,
}

/// Returns the localized static string for `key` in the active OS locale.
pub fn t(key: Str) -> &'static str {
    translate(current_locale(), key)
}

/// Formats a localized template string replacing `{0}` with `a0`.
pub fn fmt1(key: Str, a0: &str) -> String {
    t(key).replace("{0}", a0)
}

/// Formats a localized template string replacing `{0}` and `{1}` in a single pass.
pub fn fmt2(key: Str, a0: &str, a1: &str) -> String {
    fmt_single_pass(t(key), &[a0, a1])
}

/// Formats a localized template string replacing `{0}`, `{1}`, and `{2}`.
pub fn fmt3(key: Str, a0: &str, a1: &str, a2: &str) -> String {
    fmt_single_pass(t(key), &[a0, a1, a2])
}

/// Single-pass placeholder substitution for `{0}`..`{3}` so user filenames containing
/// literal `{1}`/`{3}` tokens are never corrupted by chained `.replace()` calls.
pub fn fmt4(key: Str, a0: &str, a1: &str, a2: &str, a3: &str) -> String {
    fmt_single_pass(t(key), &[a0, a1, a2, a3])
}

fn fmt_single_pass(template: &str, args: &[&str]) -> String {
    let mut out = String::with_capacity(template.len() + 32);
    let bytes = template.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'{' && i + 2 < bytes.len() && bytes[i + 2] == b'}' && bytes[i + 1].is_ascii_digit() {
            let idx = (bytes[i + 1] - b'0') as usize;
            if let Some(val) = args.get(idx) {
                out.push_str(val);
                i += 3;
                continue;
            }
        }
        let ch = template[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

pub fn translate(locale: Locale, key: Str) -> &'static str {
    match locale {
        Locale::En => translate_en(key),
        Locale::Fr => translate_fr(key),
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
        Str::MenuWifiIp => "PC IP: {0} (Port 47891)",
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
        Str::MenuGamepadDriverReady => "Xbox 360 Gamepad Driver (ViGEmBus Ready)",
        Str::MenuGamepadDriverInstall => "Xbox 360 Gamepad Driver (Install ViGEmBus)…",
        Str::MenuLockPairings => "Lock New Pairings",
        Str::MenuDisableSharing => "Disable Sharing",
        Str::MenuEnableSharing => "Enable Sharing",
        Str::MenuOpenShareFolder => "Open Share Folder",
        Str::MenuChooseShareFolder => "Choose Share Folder…",
        Str::MenuReceivingFile => "Receiving {0}/{1}: {2} ({3}%)",
        Str::MenuCancelCurrentTransfer => "Cancel Current File",
        Str::MenuCancelAllTransfers => "Cancel All Transfers",
        Str::MenuClearPaired => "Clear All Paired Devices",

        Str::NotifTransferStartTitle => "TV Power File Transfer",
        Str::NotifTransferStartOne => "Receiving {0} ({1}) from {2}",
        Str::NotifTransferStartMany => "Receiving {0} files from {1} ({2} · {3})",
        Str::NotifTransferCompleteTitle => "TV Power File Transfer Complete",
        Str::NotifTransferCompleteOne => "Saved 1 file to {0}",
        Str::NotifTransferCompleteMany => "Saved {0} files to {1}",
        Str::NotifTransferInterruptedTitle => "TV Power File Transfer Interrupted",
        Str::NotifTransferInterruptedOne => "Connection lost while receiving {0} — incomplete file removed",
        Str::NotifTransferInterruptedPartial => "Connection lost — saved {0} file(s); incomplete file removed",
        Str::NotifTransferCancelledTitle => "TV Power File Transfer Cancelled",
        Str::NotifTransferCancelledNone => "Transfer cancelled — incomplete file removed",
        Str::NotifTransferCancelledPartial => "Transfer cancelled — saved {0} file(s); incomplete file removed",
        Str::NotifSharingEnabled => "Sharing enabled",
        Str::NotifSharingDisabled => "Sharing disabled",
        Str::ChooseShareFolderPrompt => "Choose TV Power Share Folder",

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
        Str::DialogGamepadReadyTitle => "TV Power PC Server — Xbox 360 Gamepad Ready",
        Str::DialogGamepadReadyBody => "ViGEmBus is installed and ready on this PC.\n\nOpen Gamepad mode from TV Power on your phone to emulate a native Xbox 360 controller over Wi-Fi.",
        Str::DialogGamepadInstallTitle => "TV Power PC Server — Install Xbox 360 Gamepad Driver",
        Str::DialogGamepadInstallBody => "To emulate a native Xbox 360 controller on Windows, TV Power uses the free open-source ViGEmBus driver.\n\n• Keyboard + Mouse Gamepad Mode already works with no extra driver.\n• Installing ViGEmBus adds full analog Xbox 360 controller support in PC games.\n\nOpen the official ViGEmBus Releases download page now?",

        Str::DialogUpdateCheckTitle => "TV Power PC Server — Update Check",
        Str::DialogUpdateCheckFailed => "Could not check for updates:\n{0}",
        Str::DialogUpToDateTitle => "TV Power PC Server — Up to Date",
        Str::DialogUpToDateBody => "You are already running the latest version (v{0}).",
        Str::DialogUpdateAvailTitle => "TV Power PC Server — Update Available",
        Str::DialogUpdateAvailManualBody => "TV Power v{0} is available (installed: v{1}).\n\nDownload it from:\n{2}",
        Str::DialogUpdateAvailPromptBody => "A new version of TV Power PC Server is available!\n\nInstalled: v{0}\nAvailable: v{1}\n\nDownload and install the update now?",
        Str::DialogUpdateFailTitle => "TV Power PC Server — Update Failed",
        Str::DialogUpdateCancelled => "Update cancelled or administrator approval was declined.",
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

        Str::MacTrayAccessibilityMissing => "Accessibility Permission Required!",
        Str::MacTrayOpenAccessibility => "Open Accessibility Settings…",
        Str::MacTrayInstallLoginItem => "Start at Login (Install Agent)",
        Str::MacTrayRemoveLoginItem => "Disable Start at Login",
        Str::MacNotifAccessibilityTitle => "TV Power — Accessibility Needed",
        Str::MacNotifAccessibilityBody => "Allow TV Power in System Settings → Privacy & Security → Accessibility to control mouse & keyboard.",
        Str::MacNotifUpdateAvailBody => "TV Power PC Server v{0} is available (installed: v{1}). Download the latest macOS DMG from GitHub Releases.",
    }
}

fn translate_fr(key: Str) -> &'static str {
    match key {
        Str::AppName => "TV Power PC Server",
        Str::CommonDismiss => "Ignorer",
        Str::CommonDecline15m => "Refuser (15m)",
        Str::CommonRefresh => "Actualiser",
        Str::CommonCopyAll => "Tout copier",
        Str::CommonClear => "Effacer",
        Str::CommonClose => "Fermer",
        Str::CommonExit => "Quitter",

        Str::TrayTipFirewallBlocked => "TV Power Server (Pare-feu bloqué !) · {0}",
        Str::TrayTipStopped => "TV Power Server (Arrêté) · {0}",
        Str::TrayTipConnected => "TV Power Server · Connecté : {0}",
        Str::TrayTipService => "TV Power Server (Service : accès système complet) · {0}",
        Str::TrayTipRunning => "TV Power Server · {0}",
        Str::TrayTipPinWaiting => "TV Power Server · Code PIN en attente",
        Str::TrayBalloonFirewallTitle => "Le pare-feu Windows bloque TV Power",
        Str::TrayBalloonFirewallBody => "Cliquez sur cette icône → Corriger le pare-feu Windows pour permettre la connexion.",
        Str::TrayBalloonPinTitle => "TV Power — Demande d'appairage",
        Str::TrayBalloonPinBodyAnon => "PIN : {0} — cliquez sur l'icône de la barre des tâches pour voir ou refuser.",
        Str::TrayBalloonPinBodyWho => "{0} demande un appairage (PIN : {1}). Cliquez sur l'icône pour voir ou refuser.",

        Str::MenuStatusStopped => "TV Power v{0} · Arrêté",
        Str::MenuStatusServiceOutdated => "Service TV Power ({0}) · Mettre à jour vers v{1}",
        Str::MenuStatusServiceOldLabel => "ancien",
        Str::MenuStatusConnected => "TV Power v{0} · Connecté : {1}",
        Str::MenuStatusService => "TV Power v{0} · Service (accès système complet)",
        Str::MenuStatusUserMode => "TV Power v{0} · Actif (mode utilisateur)",
        Str::MenuWifiIp => "IP du PC : {0} (Port 47891)",
        Str::MenuShowPin => "Afficher le code PIN ({0})…",
        Str::MenuStopServerService => "Arrêter le serveur (Service)",
        Str::MenuStartServerService => "Démarrer le serveur (Service)",
        Str::MenuStopServer => "Arrêter le serveur",
        Str::MenuStartServer => "Démarrer le serveur",
        Str::MenuViewLogs => "Voir les journaux de connexion…",
        Str::MenuCheckUpdates => "Rechercher des mises à jour…",
        Str::MenuRemoveFirewall => "Supprimer les règles du pare-feu Windows",
        Str::MenuFixFirewallBlocked => "Corriger le pare-feu Windows (bloqué !)",
        Str::MenuAllowFirewall => "Autoriser dans le pare-feu Windows",
        Str::MenuUpdateService => "Mettre à jour le service Windows vers v{0}",
        Str::MenuUninstallService => "Désinstaller le service Windows",
        Str::MenuInstallService => "Installer le service Windows (configuration unique)",
        Str::MenuStartOnBoot => "Démarrer avec Windows",
        Str::MenuGamepadDriverReady => "Pilote manette Xbox 360 (ViGEmBus prêt)",
        Str::MenuGamepadDriverInstall => "Pilote manette Xbox 360 (Installer ViGEmBus)…",
        Str::MenuLockPairings => "Verrouiller les nouveaux appairages",
        Str::MenuDisableSharing => "Désactiver le partage",
        Str::MenuEnableSharing => "Activer le partage",
        Str::MenuOpenShareFolder => "Ouvrir le dossier partagé",
        Str::MenuChooseShareFolder => "Choisir le dossier partagé…",
        Str::MenuReceivingFile => "Réception {0}/{1} : {2} ({3} %)",
        Str::MenuCancelCurrentTransfer => "Annuler le fichier en cours",
        Str::MenuCancelAllTransfers => "Annuler tous les transferts",
        Str::MenuClearPaired => "Effacer tous les appareils appairés",

        Str::NotifTransferStartTitle => "Transfert de fichiers TV Power",
        Str::NotifTransferStartOne => "Réception de {0} ({1}) depuis {2}",
        Str::NotifTransferStartMany => "Réception de {0} fichiers depuis {1} ({2} · {3})",
        Str::NotifTransferCompleteTitle => "Transfert de fichiers terminé",
        Str::NotifTransferCompleteOne => "1 fichier enregistré dans {0}",
        Str::NotifTransferCompleteMany => "{0} fichiers enregistrés dans {1}",
        Str::NotifTransferInterruptedTitle => "Transfert de fichiers interrompu",
        Str::NotifTransferInterruptedOne => "Connexion perdue pendant la réception de {0} — fichier incomplet supprimé",
        Str::NotifTransferInterruptedPartial => "Connexion perdue — {0} fichier(s) enregistré(s) ; fichier incomplet supprimé",
        Str::NotifTransferCancelledTitle => "Transfert de fichiers annulé",
        Str::NotifTransferCancelledNone => "Transfert annulé — fichier incomplet supprimé",
        Str::NotifTransferCancelledPartial => "Transfert annulé — {0} fichier(s) enregistré(s) ; fichier incomplet supprimé",
        Str::NotifSharingEnabled => "Partage activé",
        Str::NotifSharingDisabled => "Partage désactivé",
        Str::ChooseShareFolderPrompt => "Choisir le dossier partagé TV Power",

        Str::PinWindowTitle => "TV Power — Code PIN d'appairage",
        Str::PinHeaderAnon => "Demande d'appairage",
        Str::PinHeaderFrom => "Demande d'appairage de {0}",
        Str::PinCaption => "Saisissez ce code dans TV Power sur votre téléphone (IP PC : {0}).\nSe ferme automatiquement une fois appairé.",
        Str::LogWindowTitle => "TV Power PC Server — Journaux de connexion",

        Str::DialogAlreadyRunningTitle => "TV Power PC Server est déjà en cours d'exécution",
        Str::DialogAlreadyRunningBody => "Une autre instance de TV Power PC Server est déjà active dans la barre des tâches.\n\nFaites un clic droit sur l'icône existante, cliquez sur Quitter, puis relancez la v{0}.",
        Str::DialogFirstRunTitle => "TV Power PC Server — Configuration unique",
        Str::DialogFirstRunBody => "TV Power PC Server fonctionne maintenant dans votre barre des tâches.\n\nVoulez-vous installer le service Windows facultatif ?\n• Configuration unique — ne redemande jamais les droits administrateur, même après redémarrage\n• Permet à votre téléphone de contrôler les applis administrateur, les fenêtres UAC et l'écran de connexion Windows\n• Désinstallable en 1 clic à tout moment depuis l'icône de la barre des tâches\n\nCliquez sur « Non » pour rester en mode utilisateur standard sans droits administrateur.",
        Str::DialogUpdateServiceTitle => "TV Power PC Server — Mettre à jour le service Windows",
        Str::DialogUpdateServiceOlderLabel => "une ancienne version (<= 2.1.7)",
        Str::DialogUpdateServiceBodyDuplicate => "Le service Windows TV Power installé exécute {0}.\n\nMettre à jour le service Windows vers la v{1} maintenant ?\n\nCela remplace C:\\ProgramData\\TVPowerServer\\tvpower-server.exe et redémarre le service (les appareils appairés restent connectés).",
        Str::DialogUpdateServiceBodyStartup => "Le service Windows TV Power installé exécute {0}.\n\nMettre à jour le service Windows vers la v{1} maintenant pour profiter des dernières fonctionnalités PC ?",
        Str::DialogUninstallServiceTitle => "TV Power PC Server — Désinstaller le service Windows ?",
        Str::DialogUninstallServiceBody => "Voulez-vous vraiment désinstaller le service Windows TV Power ?\n\nSi vous continuez :\n• TV Power reviendra en mode utilisateur standard (les appareils appairés restent connectés)\n• Votre téléphone ne pourra plus contrôler les applis administrateur, les fenêtres UAC ni l'écran de connexion Windows\n• Le démarrage automatique s'arrêtera sauf si vous activez « Démarrer avec Windows » dans le menu\n\nVous pourrez réinstaller le service Windows à tout moment depuis l'icône.",
        Str::DialogStartServerFailed => "Impossible de démarrer le serveur :\n{0}",
        Str::DialogInstallServiceOk => "Service Windows installé et démarré !\n\nL'icône restera dans la barre des tâches pour le statut et les codes PIN.",
        Str::DialogInstallServiceFailTitle => "TV Power PC Server — Échec de l'installation",
        Str::DialogInstallServiceFailBody => "Impossible d'installer le service Windows :\n{0}",
        Str::DialogUninstallServiceOk => "Service Windows désinstallé.\n\nVous pouvez toujours utiliser TV Power PC Server à tout moment sans droits administrateur.",
        Str::DialogUninstallServiceFailTitle => "TV Power PC Server — Échec de la désinstallation",
        Str::DialogUninstallServiceFailBody => "Impossible de désinstaller le service Windows :\n{0}",
        Str::DialogFirewallOk => "Règles du pare-feu Windows mises à jour !\n\nLes anciennes règles bloquantes ont été supprimées et TV Power est autorisé sur les ports 47890–47892.\nVotre téléphone devrait maintenant détecter ce PC immédiatement.",
        Str::DialogFirewallFailTitle => "TV Power PC Server — Échec de la mise à jour du pare-feu",
        Str::DialogFirewallFailBody => "Impossible de mettre à jour le pare-feu Windows :\n{0}",
        Str::DialogFirewallRemoveOk => "Toutes les règles du pare-feu Windows pour TV Power ont été supprimées.",
        Str::DialogFirewallRemoveFailTitle => "TV Power PC Server — Échec de la suppression du pare-feu",
        Str::DialogFirewallRemoveFailBody => "Impossible de supprimer les règles du pare-feu Windows :\n{0}",
        Str::DialogGamepadReadyTitle => "TV Power PC Server — Manette Xbox 360 prête",
        Str::DialogGamepadReadyBody => "ViGEmBus est installé et prêt sur ce PC.\n\nOuvrez le mode Manette dans TV Power sur votre téléphone pour émuler une manette Xbox 360 native en Wi-Fi.",
        Str::DialogGamepadInstallTitle => "TV Power PC Server — Installer le pilote manette Xbox 360",
        Str::DialogGamepadInstallBody => "Pour émuler une manette Xbox 360 native sous Windows, TV Power utilise le pilote libre et gratuit ViGEmBus.\n\n• Le mode Manette Clavier + Souris fonctionne déjà sans pilote supplémentaire.\n• L'installation de ViGEmBus ajoute la prise en charge complète d'une manette Xbox 360 analogique dans les jeux PC.\n\nOuvrir la page officielle de téléchargement de ViGEmBus maintenant ?",

        Str::DialogUpdateCheckTitle => "TV Power PC Server — Recherche de mise à jour",
        Str::DialogUpdateCheckFailed => "Impossible de rechercher les mises à jour :\n{0}",
        Str::DialogUpToDateTitle => "TV Power PC Server — À jour",
        Str::DialogUpToDateBody => "Vous utilisez déjà la dernière version (v{0}).",
        Str::DialogUpdateAvailTitle => "TV Power PC Server — Mise à jour disponible",
        Str::DialogUpdateAvailManualBody => "TV Power v{0} est disponible (installée : v{1}).\n\nTéléchargez-la depuis :\n{2}",
        Str::DialogUpdateAvailPromptBody => "Une nouvelle version de TV Power PC Server est disponible !\n\nInstallée : v{0}\nDisponible : v{1}\n\nTélécharger et installer la mise à jour maintenant ?",
        Str::DialogUpdateFailTitle => "TV Power PC Server — Échec de la mise à jour",
        Str::DialogUpdateCancelled => "Mise à jour annulée ou approbation administrateur refusée.",
        Str::DialogUpdateDownloadFailed => "Échec du téléchargement :\n{0}",
        Str::DialogUpdateInvalidExe => "Le fichier téléchargé n'est pas un exécutable Windows valide.",

        Str::LinuxTrayTitle => "TV Power PC Server v{0} ({1})",
        Str::LinuxTrayBackend => "Moteur : {0}",
        Str::LinuxTrayCheckUpdates => "Rechercher des mises à jour",
        Str::LinuxTrayQuit => "Quitter TV Power Server",
        Str::LinuxNotifUpdateCheckFailedTitle => "Échec de la recherche de mise à jour TV Power",
        Str::LinuxNotifPinTitle => "Code PIN d'appairage TV Power",
        Str::LinuxNotifPinBody => "{0} souhaite se connecter.\nPIN : {1}",
        Str::LinuxNotifUpToDateBody => "TV Power PC Server v{0} est à jour.",
        Str::LinuxNotifUpdateAvailTitle => "Mise à jour TV Power disponible",
        Str::LinuxNotifUpdateAvailBody => "TV Power PC Server v{0} est disponible (installée : v{1}). Lancez `tvpower-server --update` pour l'installer.",

        Str::MacTrayAccessibilityMissing => "Autorisation d'accessibilité requise !",
        Str::MacTrayOpenAccessibility => "Ouvrir les réglages d'accessibilité…",
        Str::MacTrayInstallLoginItem => "Démarrer à l'ouverture de session",
        Str::MacTrayRemoveLoginItem => "Désactiver le démarrage automatique",
        Str::MacNotifAccessibilityTitle => "TV Power — Accessibilité requise",
        Str::MacNotifAccessibilityBody => "Autorisez TV Power dans Réglages Système → Confidentialité et sécurité → Accessibilité pour contrôler la souris et le clavier.",
        Str::MacNotifUpdateAvailBody => "TV Power PC Server v{0} est disponible (installée : v{1}). Téléchargez le dernier DMG macOS sur GitHub Releases.",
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
        assert_eq!(parse_locale_tag("fr_FR.UTF-8"), Some(Locale::Fr));
        assert_eq!(parse_locale_tag("fr-CA"), Some(Locale::Fr));
        assert_eq!(parse_locale_tag("C"), None);
        assert_eq!(parse_locale_tag(""), None);
        assert_eq!(parse_locale_tag("de_DE.UTF-8"), None);
        assert_eq!(
            parse_apple_languages_output("(\n    \"fr-CA\",\n    \"en-US\"\n)\n"),
            Some(Locale::Fr)
        );
        assert_eq!(
            parse_apple_languages_output("(\n    \"en-US\"\n)\n"),
            Some(Locale::En)
        );
    }

    #[test]
    fn win_primary_lang_id_maps_english_and_french() {
        assert_eq!(locale_from_win_lang_id(0x0409), Some(Locale::En)); // en-US
        assert_eq!(locale_from_win_lang_id(0x0809), Some(Locale::En)); // en-GB
        assert_eq!(locale_from_win_lang_id(0x040C), Some(Locale::Fr)); // fr-FR
        assert_eq!(locale_from_win_lang_id(0x0C0C), Some(Locale::Fr)); // fr-CA
        assert_eq!(locale_from_win_lang_id(0x0407), None); // de-DE -> falls back to En
    }

    #[test]
    fn french_translations_are_non_empty() {
        assert_eq!(translate(Locale::Fr, Str::CommonExit), "Quitter");
        assert_eq!(translate(Locale::Fr, Str::MenuStartOnBoot), "Démarrer avec Windows");
    }

    #[test]
    fn formatting_replaces_positional_placeholders() {
        assert_eq!(
            fmt_single_pass(translate(Locale::En, Str::MenuStatusConnected), &["2.3.0", "Pixel 9"]),
            "TV Power v2.3.0 · Connected: Pixel 9"
        );
        // Verify single-pass substitution does not corrupt literal `{1}` in earlier arguments
        assert_eq!(
            fmt_single_pass(translate(Locale::En, Str::MenuStatusConnected), &["{1}", "Pixel 9"]),
            "TV Power v{1} · Connected: Pixel 9"
        );
        assert_eq!(
            fmt_single_pass(
                translate(Locale::En, Str::DialogUpdateAvailManualBody),
                &["2.4.0", "2.3.0", "https://example.test"],
            ),
            "TV Power v2.4.0 is available (installed: v2.3.0).\n\nDownload it from:\nhttps://example.test"
        );
    }
}
