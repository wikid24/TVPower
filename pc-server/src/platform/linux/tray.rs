//! Linux desktop notifications, optional GTK3 + AppIndicator3 tray, and main server loop.

use super::input::{dlopen, dlsym, geteuid, hostname, spawn_and_reap, token_store_path, LinuxInputBackend, RTLD_LAZY};
use super::service::check_for_updates;
use crate::auth::AuthStore;
use crate::i18n::{fmt1, fmt2, t, Str};
use crate::server::{local_lan_ip, start_server, ServerNotice};
use crate::updater;
use std::ffi::{c_char, c_int, c_ulong, c_void, CString};
use std::process::Command;
use std::sync::Arc;
use std::thread;
use std::time::Duration;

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
    let safe_body = escape_pango_markup(body);
    let mut cmd = Command::new("notify-send");
    cmd.args(["-a", t(Str::AppName), "--", title, &safe_body]);
    spawn_and_reap(cmd);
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

    let menu = gtk_menu_new();
    let lbl_title = CString::new(fmt2(Str::LinuxTrayTitle, updater::CURRENT_VERSION, ip)).unwrap();
    let lbl_backend = CString::new(fmt1(Str::LinuxTrayBackend, backend_label)).unwrap();
    let lbl_update = CString::new(t(Str::LinuxTrayCheckUpdates)).unwrap();
    let lbl_quit = CString::new(t(Str::LinuxTrayQuit)).unwrap();

    let item_title = gtk_item(lbl_title.as_ptr());
    gtk_sens(item_title, 0);
    gtk_append(menu, item_title);

    let item_backend = gtk_item(lbl_backend.as_ptr());
    gtk_sens(item_backend, 0);
    gtk_append(menu, item_backend);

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
        s_quit,
        std::ptr::null_mut(),
        std::ptr::null(),
        0,
    );
    gtk_append(menu, item_quit);

    gtk_show_all(menu);
    ind_menu(ind, menu);

    let _: GtkMainQuitFn = std::mem::transmute(s_quit);
    gtk_main();
    true
}

// ============================================================================
// 4. Main Linux Entry + Systemd Service Installer
// ============================================================================

pub fn run_app(headless: bool) {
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
    });

    let log = Arc::new(crate::server::LogBuffer::new());
    let handle = match start_server(auth, backend, hostname(), "linux", log, notice_cb) {
        Ok(h) => h,
        Err(e) => {
            eprintln!("TV Power PC Server failed to bind ports: {}", e);
            std::process::exit(1);
        }
    };

    println!(
        "TV Power PC Server listening on {} (TCP 47891 / UDP 47892) via {}",
        ip, backend_label
    );

    if !headless {
        let ran_tray = unsafe { try_run_appindicator_tray(&ip, backend_label) };
        if ran_tray {
            handle.stop();
            return;
        }
    }

    // Headless / no tray fallback: sleep until terminated by signal
    loop {
        thread::sleep(Duration::from_secs(60));
    }
}

