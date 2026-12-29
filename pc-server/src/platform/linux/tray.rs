//! Linux desktop notifications, optional GTK3 + AppIndicator3 tray, and main server loop.

use super::input::{dlopen, dlsym, geteuid, hostname, spawn_and_reap, token_store_path, LinuxInputBackend, RTLD_LAZY};
use super::service::check_for_updates;
use crate::auth::AuthStore;
use crate::i18n::{fmt1, fmt2, t, Str};
use crate::server::{local_lan_ip, start_server_with_sharing_overrides, ServerNotice};
use crate::sharing::{ensure_share_dir, SharingCliOverrides, SharingController};
use crate::updater;
use std::ffi::{c_char, c_int, c_ulong, c_void, CString};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

const SIGINT: c_int = 2;
const SIGTERM: c_int = 15;

extern "C" {
    fn signal(sig: c_int, handler: extern "C" fn(c_int)) -> usize;
}

static LINUX_SHARING: Mutex<Option<Arc<SharingController>>> = Mutex::new(None);
static LINUX_HEADLESS: AtomicBool = AtomicBool::new(false);
static LINUX_SHUTDOWN: AtomicBool = AtomicBool::new(false);

extern "C" fn on_linux_signal(_sig: c_int) {
    LINUX_SHUTDOWN.store(true, Ordering::SeqCst);
}

fn escape_pango_markup(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            _ => out.push(ch),
        }
    }
    out
}

pub(super) fn send_desktop_notification(title: &str, body: &str) {
    if LINUX_HEADLESS.load(Ordering::Relaxed) {
        return;
    }
    let safe_body = escape_pango_markup(body);
    let mut cmd = Command::new("notify-send");
    cmd.args(["-a", t(Str::AppName), "--", title, &safe_body]);
    let _ = spawn_and_reap(cmd);
}

unsafe fn try_run_appindicator_tray(ip: &str, backend_label: &str) -> bool {
    if std::env::var("DISPLAY").is_err() && std::env::var("WAYLAND_DISPLAY").is_err() {
        return false;
    }
    let gtk = dlopen(b"libgtk-3.so.0\0".as_ptr() as *const c_char, RTLD_LAZY);
    if gtk.is_null() {
        return false;
    }
    let ind_lib = {
        let a = dlopen(
            b"libayatana-appindicator3.so.1\0".as_ptr() as *const c_char,
            RTLD_LAZY,
        );
        if !a.is_null() {
            a
        } else {
            dlopen(
                b"libappindicator3.so.1\0".as_ptr() as *const c_char,
                RTLD_LAZY,
            )
        }
    };
    if ind_lib.is_null() {
        return false;
    }

    type GtkInitCheckFn = unsafe extern "C" fn(*mut c_int, *mut *mut *mut c_char) -> c_int;
    type GtkMainFn = unsafe extern "C" fn();
    type GtkMainQuitFn = unsafe extern "C" fn();
    type GtkMenuNewFn = unsafe extern "C" fn() -> *mut c_void;
    type GtkMenuItemNewLabelFn = unsafe extern "C" fn(*const c_char) -> *mut c_void;
    type GtkMenuShellAppendFn = unsafe extern "C" fn(*mut c_void, *mut c_void);
    type GtkWidgetShowAllFn = unsafe extern "C" fn(*mut c_void);
    type GtkWidgetSetSensitiveFn = unsafe extern "C" fn(*mut c_void, c_int);
    type GSignalConnectDataFn = unsafe extern "C" fn(
        *mut c_void,
        *const c_char,
        *const c_void,
        *mut c_void,
        *const c_void,
        c_int,
    ) -> c_ulong;
    type AppIndNewFn = unsafe extern "C" fn(*const c_char, *const c_char, c_int) -> *mut c_void;
    type AppIndSetStatusFn = unsafe extern "C" fn(*mut c_void, c_int);
    type AppIndSetMenuFn = unsafe extern "C" fn(*mut c_void, *mut c_void);

    let sym = |lib: *mut c_void, name: &[u8]| dlsym(lib, name.as_ptr() as *const c_char);
    let (
        s_init,
        s_main,
        s_quit,
        s_menu,
        s_item,
        s_append,
        s_show,
        s_sens,
        s_sig,
        s_ind_new,
        s_ind_status,
        s_ind_menu,
    ) = (
        sym(gtk, b"gtk_init_check\0"),
        sym(gtk, b"gtk_main\0"),
        sym(gtk, b"gtk_main_quit\0"),
        sym(gtk, b"gtk_menu_new\0"),
        sym(gtk, b"gtk_menu_item_new_with_label\0"),
        sym(gtk, b"gtk_menu_shell_append\0"),
        sym(gtk, b"gtk_widget_show_all\0"),
        sym(gtk, b"gtk_widget_set_sensitive\0"),
        sym(gtk, b"g_signal_connect_data\0"),
        sym(ind_lib, b"app_indicator_new\0"),
        sym(ind_lib, b"app_indicator_set_status\0"),
        sym(ind_lib, b"app_indicator_set_menu\0"),
    );

    if [
        s_init,
        s_main,
        s_quit,
        s_menu,
        s_item,
        s_append,
        s_show,
        s_sens,
        s_sig,
        s_ind_new,
        s_ind_status,
        s_ind_menu,
    ]
    .iter()
    .any(|p| p.is_null())
    {
        return false;
    }

    let gtk_init_check: GtkInitCheckFn = std::mem::transmute(s_init);
    let gtk_main: GtkMainFn = std::mem::transmute(s_main);
    let gtk_menu_new: GtkMenuNewFn = std::mem::transmute(s_menu);
    let gtk_item: GtkMenuItemNewLabelFn = std::mem::transmute(s_item);
    let gtk_append: GtkMenuShellAppendFn = std::mem::transmute(s_append);
    let gtk_show_all: GtkWidgetShowAllFn = std::mem::transmute(s_show);
    let gtk_sens: GtkWidgetSetSensitiveFn = std::mem::transmute(s_sens);
    let g_sig: GSignalConnectDataFn = std::mem::transmute(s_sig);
    let ind_new: AppIndNewFn = std::mem::transmute(s_ind_new);
    let ind_status: AppIndSetStatusFn = std::mem::transmute(s_ind_status);
    let ind_menu: AppIndSetMenuFn = std::mem::transmute(s_ind_menu);

    let mut argc: c_int = 0;
    let mut argv: *mut *mut c_char = std::ptr::null_mut();
    if gtk_init_check(&mut argc, &mut argv) == 0 {
        return false;
    }

    let id = CString::new("tvpower-pc-server").unwrap();
    let icon_name = if std::path::Path::new("/usr/share/icons/hicolor/scalable/apps/tvpower-server.svg").exists() {
        "tvpower-server"
    } else {
        "input-mouse"
    };
    let icon = CString::new(icon_name).unwrap();
    // Category 0 = APPLICATION_STATUS, Status 1 = ACTIVE
    let ind = ind_new(id.as_ptr(), icon.as_ptr(), 0);
    if ind.is_null() {
        return false;
    }
    ind_status(ind, 1);

    let to_cstr = |s: &str| -> CString {
        CString::new(s.replace('\0', "")).unwrap_or_else(|_| CString::new(" ").unwrap_or_default())
    };
    let menu = gtk_menu_new();
    let lbl_title = to_cstr(&fmt2(Str::LinuxTrayTitle, updater::CURRENT_VERSION, ip));
    let lbl_backend = to_cstr(&fmt1(Str::LinuxTrayBackend, backend_label));
    let lbl_update = to_cstr(t(Str::LinuxTrayCheckUpdates));
    let lbl_quit = to_cstr(t(Str::LinuxTrayQuit));

    let item_title = gtk_item(lbl_title.as_ptr());
    gtk_sens(item_title, 0);
    gtk_append(menu, item_title);

    let item_backend = gtk_item(lbl_backend.as_ptr());
    gtk_sens(item_backend, 0);
    gtk_append(menu, item_backend);

    extern "C" fn on_tray_open_folder(_widget: *mut c_void, _data: *mut c_void) {
        let ctrl = LINUX_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
        if let Some(ctrl) = ctrl {
            let dir = ctrl.share_dir();
            let is_custom = ctrl.is_custom_dir();
            if ensure_share_dir(&dir, is_custom).is_ok() {
                // Standard Linux `xdg-open` rejects `--`; canonical/absolute paths never start with `-`.
                let mut cmd = Command::new("xdg-open");
                cmd.arg(dir);
                let _ = spawn_and_reap(cmd);
            }
        }
    }
    extern "C" fn on_tray_toggle_sharing(widget: *mut c_void, set_label_ptr: *mut c_void) {
        let ctrl = LINUX_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
        if let Some(ctrl) = ctrl {
            let next = !ctrl.is_enabled();
            ctrl.set_enabled(next);
            if !widget.is_null() && !set_label_ptr.is_null() {
                let label_text = if next {
                    t(Str::MenuDisableSharing)
                } else {
                    t(Str::MenuEnableSharing)
                };
                if let Ok(cs) = CString::new(label_text.replace('\0', "")) {
                    unsafe {
                        type GtkSetLabelFn = unsafe extern "C" fn(*mut c_void, *const c_char);
                        let set_label: GtkSetLabelFn = std::mem::transmute(set_label_ptr);
                        set_label(widget, cs.as_ptr());
                    }
                }
            }
            let msg = if next {
                t(Str::NotifSharingEnabled)
            } else {
                t(Str::NotifSharingDisabled)
            };
            send_desktop_notification(t(Str::AppName), msg);
        }
    }
    extern "C" fn on_tray_cancel_transfers(_widget: *mut c_void, _data: *mut c_void) {
        let ctrl = LINUX_SHARING.lock().unwrap_or_else(|e| e.into_inner()).clone();
        if let Some(ctrl) = ctrl {
            ctrl.cancel_all();
        }
    }

    type GtkSepNewFn = unsafe extern "C" fn() -> *mut c_void;
    let s_sep_new = sym(gtk, b"gtk_separator_menu_item_new\0");
    let s_set_label = sym(gtk, b"gtk_menu_item_set_label\0");
    let append_sep = |target_menu: *mut c_void| {
        if !s_sep_new.is_null() {
            let gtk_sep_new: GtkSepNewFn = std::mem::transmute(s_sep_new);
            gtk_append(target_menu, gtk_sep_new());
        }
    };

    append_sep(menu);

    let lbl_open_share = to_cstr(t(Str::MenuOpenShareFolder));
    let item_open_share = gtk_item(lbl_open_share.as_ptr());
    g_sig(
        item_open_share,
        b"activate\0".as_ptr() as *const c_char,
        on_tray_open_folder as *const c_void,
        std::ptr::null_mut(),
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_open_share);

    let initial_share_enabled = LINUX_SHARING
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .as_ref()
        .map(|c| c.is_enabled())
        .unwrap_or(true);
    let lbl_disable_share = to_cstr(if initial_share_enabled {
        t(Str::MenuDisableSharing)
    } else {
        t(Str::MenuEnableSharing)
    });
    let item_disable_share = gtk_item(lbl_disable_share.as_ptr());
    g_sig(
        item_disable_share,
        b"activate\0".as_ptr() as *const c_char,
        on_tray_toggle_sharing as *const c_void,
        s_set_label,
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_disable_share);

    let lbl_cancel_all = to_cstr(t(Str::MenuCancelAllTransfers));
    let item_cancel_all = gtk_item(lbl_cancel_all.as_ptr());
    g_sig(
        item_cancel_all,
        b"activate\0".as_ptr() as *const c_char,
        on_tray_cancel_transfers as *const c_void,
        std::ptr::null_mut(),
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_cancel_all);

    append_sep(menu);

    extern "C" fn on_tray_check_update(_widget: *mut c_void, _data: *mut c_void) {
        let _ = thread::spawn(|| {
            if let Err(e) = check_for_updates(false) {
                send_desktop_notification(t(Str::LinuxNotifUpdateCheckFailedTitle), &e);
            }
        });
    }
    let item_update = gtk_item(lbl_update.as_ptr());
    g_sig(
        item_update,
        b"activate\0".as_ptr() as *const c_char,
        on_tray_check_update as *const c_void,
        std::ptr::null_mut(),
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_update);

    let item_quit = gtk_item(lbl_quit.as_ptr());
    g_sig(
        item_quit,
        b"activate\0".as_ptr() as *const c_char,
        on_gtk_quit as *const c_void,
        s_quit,
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_quit);

    gtk_show_all(menu);
    ind_menu(ind, menu);

    // Poll LINUX_SHUTDOWN inside gtk_main() so SIGINT/SIGTERM triggers clean server teardown
    type GTimeoutAddFn = unsafe extern "C" fn(u32, extern "C" fn(*mut c_void) -> c_int, *mut c_void) -> u32;
    let s_timeout = sym(gtk, b"g_timeout_add\0");
    if !s_timeout.is_null() {
        let g_timeout_add: GTimeoutAddFn = std::mem::transmute(s_timeout);
        g_timeout_add(250, on_gtk_shutdown_poll, s_quit);
    }

    gtk_main();
    true
}

extern "C" fn on_gtk_quit(_widget: *mut c_void, quit_fn_ptr: *mut c_void) {
    if !quit_fn_ptr.is_null() {
        unsafe {
            let gtk_main_quit: unsafe extern "C" fn() = std::mem::transmute(quit_fn_ptr);
            gtk_main_quit();
        }
    }
}

extern "C" fn on_gtk_shutdown_poll(quit_fn_ptr: *mut c_void) -> c_int {
    if LINUX_SHUTDOWN.load(Ordering::SeqCst) {
        on_gtk_quit(std::ptr::null_mut(), quit_fn_ptr);
        return 0; // G_SOURCE_REMOVE
    }
    1 // G_SOURCE_CONTINUE
}

// ============================================================================
// 4. Main Linux Entry + Systemd Service Installer
// ============================================================================

pub fn run_app(headless: bool, sharing_overrides: SharingCliOverrides) {
    LINUX_HEADLESS.store(headless, Ordering::SeqCst);
    LINUX_SHUTDOWN.store(false, Ordering::SeqCst);
    unsafe {
        signal(SIGINT, on_linux_signal);
        signal(SIGTERM, on_linux_signal);
    }

    let backend = match LinuxInputBackend::open() {
        Ok(b) => Arc::new(b),
        Err(e) => {
            eprintln!("TV Power PC Server error: {}", e);
            std::process::exit(1);
        }
    };

    let is_root = unsafe { geteuid() == 0 };
    let auth = Arc::new(AuthStore::new(token_store_path(headless && is_root)));
    let ip = local_lan_ip();
    let backend_label = backend.backend_label;

    let notice_cb = Arc::new(move |n: ServerNotice| match n {
        ServerNotice::PairingPin { pin, client_name } => {
            println!(
                "[TVPower] Pairing request from '{}' — Enter PIN on phone: {}",
                client_name, pin
            );
            if !headless {
                send_desktop_notification(
                    t(Str::LinuxNotifPinTitle),
                    &fmt2(Str::LinuxNotifPinBody, &client_name, &pin),
                );
            }
        }
        ServerNotice::ClientConnected { client_name } => {
            println!("[TVPower] Connected: {}", client_name);
        }
        ServerNotice::ClientDisconnected => {
            println!("[TVPower] Client disconnected");
        }
        ServerNotice::TransferStateChanged => {}
    });

    let log = Arc::new(crate::server::LogBuffer::new());
    let handle = match start_server_with_sharing_overrides(
        auth,
        backend,
        hostname(),
        "linux",
        log,
        notice_cb,
        sharing_overrides,
    ) {
        Ok(h) => h,
        Err(e) => {
            eprintln!("TV Power PC Server failed to bind ports: {}", e);
            std::process::exit(1);
        }
    };
    *LINUX_SHARING.lock().unwrap_or_else(|e| e.into_inner()) = Some(handle.sharing.clone());

    println!(
        "TV Power PC Server listening on {} (TCP 47891 / UDP 47892) via {}",
        ip, backend_label
    );

    if !headless {
        let ran_tray = unsafe { try_run_appindicator_tray(&ip, backend_label) };
        if ran_tray {
            *LINUX_SHARING.lock().unwrap_or_else(|e| e.into_inner()) = None;
            handle.stop();
            return;
        }
    }

    // Headless / no tray fallback: sleep until SIGINT/SIGTERM triggers clean shutdown & .part cleanup
    while !LINUX_SHUTDOWN.load(Ordering::Relaxed) {
        thread::sleep(Duration::from_millis(200));
    }
    *LINUX_SHARING.lock().unwrap_or_else(|e| e.into_inner()) = None;
    handle.stop();
}

