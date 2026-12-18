//! Windows implementation:
//! - Direct Win32 `SendInput` (mouse, wheel, hwheel, keys, combos, Unicode UTF-8, media keys)
//! - Native Win32 taskbar tray icon (`Shell_NotifyIconW`) with balloon PIN notifications (zero admin)
//! - Optional `LocalSystem` Windows Service (`--install-service` / `--uninstall-service` / `--service`)
//!   that spawns a console-session `--input-agent` attaching to `OpenInputDesktop` so input works on
//!   the Windows Login Screen, Lock Screen, and UAC Secure Desktop prompts.

#![allow(non_snake_case, non_camel_case_types)]

use crate::auth::{constant_time_eq, generate_secret_hex, AuthStore};
use crate::hid_map::{
    ascii_to_hid, consumer_to_vk, hid_to_scancode, hid_to_vk, MOD_LEFT_ALT, MOD_LEFT_CTRL,
    MOD_LEFT_GUI, MOD_LEFT_SHIFT, MOD_RIGHT_ALT, MOD_RIGHT_CTRL, MOD_RIGHT_GUI, MOD_RIGHT_SHIFT,
    MOUSE_LEFT, MOUSE_MIDDLE, MOUSE_RIGHT,
};
use crate::protocol::{
    decode_input_event, encode_input_event, read_frame, write_frame, InputEvent, LED_CAPS_LOCK,
    LED_NUM_LOCK, LED_SCROLL_LOCK, OP_LED_STATE, SYS_DISPLAY_CLONE, SYS_DISPLAY_EXTEND,
    SYS_DISPLAY_EXTERNAL, SYS_DISPLAY_INTERNAL, SYS_LOCK, SYS_MONITOR_OFF, SYS_REBOOT,
    SYS_SHUTDOWN, SYS_SLEEP,
};
use crate::server::{
    local_lan_ip, start_server, InputBackend, LogBuffer, ServerHandle, ServerNotice,
};
use crate::updater;
use core::ffi::c_void;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::os::windows::process::CommandExt;
use std::path::PathBuf;
use std::process::Command;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicBool, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

const SERVICE_NAME: &str = "TVPowerPcService";
const SERVICE_DISPLAY: &str = "TV Power PC Remote Service";
const STATUS_IPC_PORT: u16 = 47893;

// ── Win32 FFI ────────────────────────────────────────────────────────────────

type HWND = *mut c_void;
type HINSTANCE = *mut c_void;
type HICON = *mut c_void;
type HMENU = *mut c_void;
type HBRUSH = *mut c_void;
type HBITMAP = *mut c_void;
type HDC = *mut c_void;
type HANDLE = *mut c_void;
type HDESK = *mut c_void;
type SC_HANDLE = *mut c_void;
type SERVICE_STATUS_HANDLE = *mut c_void;
type HKEY = *mut c_void;
type WPARAM = usize;
type LPARAM = isize;
type LRESULT = isize;
type BOOL = i32;

const INPUT_MOUSE: u32 = 0;
const INPUT_KEYBOARD: u32 = 1;

const MOUSEEVENTF_MOVE: u32 = 0x0001;
const MOUSEEVENTF_LEFTDOWN: u32 = 0x0002;
const MOUSEEVENTF_LEFTUP: u32 = 0x0004;
const MOUSEEVENTF_RIGHTDOWN: u32 = 0x0008;
const MOUSEEVENTF_RIGHTUP: u32 = 0x0010;
const MOUSEEVENTF_MIDDLEDOWN: u32 = 0x0020;
const MOUSEEVENTF_MIDDLEUP: u32 = 0x0040;
const MOUSEEVENTF_WHEEL: u32 = 0x0800;
const MOUSEEVENTF_HWHEEL: u32 = 0x1000;
const WHEEL_DELTA: i32 = 120;

const KEYEVENTF_EXTENDEDKEY: u32 = 0x0001;
const KEYEVENTF_KEYUP: u32 = 0x0002;
const KEYEVENTF_UNICODE: u32 = 0x0004;
const KEYEVENTF_SCANCODE: u32 = 0x0008;

/// Hold duration for discrete key taps/combos so polling apps & games reliably see every press.
const KEY_HOLD_MS: u64 = 40;
/// Brief settle pause around extra modifiers so combos register cleanly everywhere.
const MOD_SETTLE_MS: u64 = 12;
/// Hold duration for discrete mouse clicks.
const MOUSE_CLICK_HOLD_MS: u64 = 25;

const VK_CAPITAL: u16 = 0x14;

const WM_DESTROY: u32 = 0x0002;
const WM_SIZE: u32 = 0x0005;
const WM_PAINT: u32 = 0x000F;
const WM_CLOSE: u32 = 0x0010;
const WM_SETFONT: u32 = 0x0030;
const WM_SETICON: u32 = 0x0080;
const WM_KEYDOWN: u32 = 0x0100;
const WM_COMMAND: u32 = 0x0111;
const WM_TIMER: u32 = 0x0113;
const WM_USER: u32 = 0x0400;
const WM_TRAYICON: u32 = WM_USER + 1;
const WM_NOTIFY_PIN: u32 = WM_USER + 2;
const WM_CLIENT_CONNECTED: u32 = WM_USER + 3;
const WM_REFRESH_TRAY: u32 = WM_USER + 4;
const WM_QUIT_FOR_UPDATE: u32 = WM_USER + 5;
const WM_LBUTTONUP: u32 = 0x0202;
const WM_RBUTTONUP: u32 = 0x0205;
const WM_LBUTTONDBLCLK: u32 = 0x0203;
const WM_CONTEXTMENU: u32 = 0x007B;

const NIM_ADD: u32 = 0x00000000;
const NIM_MODIFY: u32 = 0x00000001;
const NIM_DELETE: u32 = 0x00000002;
const NIF_MESSAGE: u32 = 0x00000001;
const NIF_ICON: u32 = 0x00000002;
const NIF_TIP: u32 = 0x00000004;
const NIF_INFO: u32 = 0x00000010;
const NIIF_INFO: u32 = 0x00000001;

const MF_STRING: u32 = 0x00000000;
const MF_GRAYED: u32 = 0x00000001;
const MF_CHECKED: u32 = 0x00000008;
const MF_SEPARATOR: u32 = 0x00000800;
const TPM_RIGHTBUTTON: u32 = 0x0002;
const TPM_BOTTOMALIGN: u32 = 0x0020;

const IDM_INSTALL_SERVICE: usize = 1001;
const IDM_UNINSTALL_SERVICE: usize = 1002;
const IDM_AUTOSTART: usize = 1003;
const IDM_CLEAR_TOKENS: usize = 1004;
const IDM_EXIT: usize = 1005;
const IDM_FIX_FIREWALL: usize = 1006;
const IDM_TOGGLE_SERVER: usize = 1007;
const IDM_VIEW_LOGS: usize = 1008;
const IDM_SHOW_PIN: usize = 1009;
const IDM_REMOVE_FIREWALL: usize = 1010;
const IDM_CHECK_UPDATES: usize = 1011;

const IDC_PIN_DISMISS: usize = 2001;
const IDC_LOG_EDIT: usize = 3001;
const IDC_LOG_REFRESH: usize = 3002;
const IDC_LOG_COPY: usize = 3003;
const IDC_LOG_CLEAR: usize = 3004;
const IDC_LOG_CLOSE: usize = 3005;

const WS_OVERLAPPEDWINDOW: u32 = 0x00CF_0000;
const WS_POPUP: u32 = 0x8000_0000;
const WS_CHILD: u32 = 0x4000_0000;
const WS_VISIBLE: u32 = 0x1000_0000;
const WS_CAPTION: u32 = 0x00C0_0000;
const WS_SYSMENU: u32 = 0x0008_0000;
const WS_VSCROLL: u32 = 0x0020_0000;
const WS_HSCROLL: u32 = 0x0010_0000;
const WS_TABSTOP: u32 = 0x0001_0000;
const WS_EX_TOPMOST: u32 = 0x0000_0008;
const WS_EX_CLIENTEDGE: u32 = 0x0000_0200;

const ES_MULTILINE: u32 = 0x0004;
const ES_AUTOVSCROLL: u32 = 0x0040;
const ES_AUTOHSCROLL: u32 = 0x0080;
const ES_READONLY: u32 = 0x0800;
const BS_DEFPUSHBUTTON: u32 = 0x0001;
const BS_PUSHBUTTON: u32 = 0x0000;

const SW_HIDE: i32 = 0;
const SW_SHOW: i32 = 5;
const SW_RESTORE: i32 = 9;
const SM_CXSCREEN: i32 = 0;
const SM_CYSCREEN: i32 = 1;
const DT_CENTER: u32 = 0x0001;
const DT_SINGLELINE: u32 = 0x0020;
const DT_VCENTER: u32 = 0x0004;
const DT_WORDBREAK: u32 = 0x0010;
const TRANSPARENT: i32 = 1;
const CF_UNICODETEXT: u32 = 13;
const GMEM_MOVEABLE: u32 = 0x0002;
const VK_RETURN: usize = 0x0D;
const VK_ESCAPE: usize = 0x1B;
const EM_SETSEL: u32 = 0x00B1;
const EM_SCROLLCARET: u32 = 0x00B7;
const LOG_TIMER_ID: usize = 1;

const MAXIMUM_ALLOWED: u32 = 0x0200_0000;
const TOKEN_ALL_ACCESS: u32 = 0x000F_01FF;
const SECURITY_IMPERSONATION: i32 = 2;
const TOKEN_PRIMARY: i32 = 1;
const TOKEN_SESSION_ID: i32 = 12;
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const SC_MANAGER_ALL_ACCESS: u32 = 0xF003F;
const SERVICE_ALL_ACCESS: u32 = 0xF01FF;
const SERVICE_QUERY_STATUS: u32 = 0x0004;
const SERVICE_WIN32_OWN_PROCESS: u32 = 0x0000_0010;
const SERVICE_AUTO_START: u32 = 0x0000_0002;
const SERVICE_ERROR_NORMAL: u32 = 0x0000_0001;
const SERVICE_CONTROL_STOP: u32 = 0x0000_0001;
const SERVICE_CONTROL_SHUTDOWN: u32 = 0x0000_0005;
const SERVICE_STOPPED: u32 = 1;
const SERVICE_START_PENDING: u32 = 2;
const SERVICE_STOP_PENDING: u32 = 3;
const SERVICE_RUNNING: u32 = 4;
const SERVICE_ACCEPT_STOP: u32 = 1;
const SERVICE_ACCEPT_SHUTDOWN: u32 = 4;

const HKEY_CURRENT_USER: HKEY = 0x8000_0001usize as HKEY;
const HKEY_LOCAL_MACHINE: HKEY = 0x8000_0002usize as HKEY;
const HKEY_USERS: HKEY = 0x8000_0003usize as HKEY;
const KEY_SET_VALUE: u32 = 0x0002;
const KEY_QUERY_VALUE: u32 = 0x0001;
const KEY_ENUMERATE_SUB_KEYS: u32 = 0x0008;
const REG_SZ: u32 = 1;

#[repr(C)]
#[derive(Clone, Copy)]
struct MOUSEINPUT {
    dx: i32,
    dy: i32,
    mouseData: u32,
    dwFlags: u32,
    time: u32,
    dwExtraInfo: usize,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct KEYBDINPUT {
    wVk: u16,
    wScan: u16,
    dwFlags: u32,
    time: u32,
    dwExtraInfo: usize,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct HARDWAREINPUT {
    uMsg: u32,
    wParamL: u16,
    wParamH: u16,
}

#[repr(C)]
#[derive(Clone, Copy)]
union INPUT_UNION {
    mi: MOUSEINPUT,
    ki: KEYBDINPUT,
    hi: HARDWAREINPUT,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct INPUT {
    r#type: u32,
    u: INPUT_UNION,
}

#[repr(C)]
struct POINT {
    x: i32,
    y: i32,
}

#[repr(C)]
struct MSG {
    hwnd: HWND,
    message: u32,
    wParam: WPARAM,
    lParam: LPARAM,
    time: u32,
    pt: POINT,
}

#[repr(C)]
struct WNDCLASSW {
    style: u32,
    lpfnWndProc: Option<unsafe extern "system" fn(HWND, u32, WPARAM, LPARAM) -> LRESULT>,
    cbClsExtra: i32,
    cbWndExtra: i32,
    hInstance: HINSTANCE,
    hIcon: HICON,
    hCursor: HICON,
    hbrBackground: HBRUSH,
    lpszMenuName: *const u16,
    lpszClassName: *const u16,
}

#[repr(C)]
struct NOTIFYICONDATAW {
    cbSize: u32,
    hWnd: HWND,
    uID: u32,
    uFlags: u32,
    uCallbackMessage: u32,
    hIcon: HICON,
    szTip: [u16; 128],
    dwState: u32,
    dwStateMask: u32,
    szInfo: [u16; 256],
    uTimeoutOrVersion: u32,
    szInfoTitle: [u16; 64],
    dwInfoFlags: u32,
    guidItem: [u8; 16],
    hBalloonIcon: HICON,
}

#[repr(C)]
struct ICONINFO {
    fIcon: BOOL,
    xHotspot: u32,
    yHotspot: u32,
    hbmMask: HBITMAP,
    hbmColor: HBITMAP,
}

#[repr(C)]
struct BITMAPINFOHEADER {
    biSize: u32,
    biWidth: i32,
    biHeight: i32,
    biPlanes: u16,
    biBitCount: u16,
    biCompression: u32,
    biSizeImage: u32,
    biXPelsPerMeter: i32,
    biYPelsPerMeter: i32,
    biClrUsed: u32,
    biClrImportant: u32,
}

#[repr(C)]
struct SERVICE_TABLE_ENTRYW {
    lpServiceName: *mut u16,
    lpServiceProc: Option<unsafe extern "system" fn(u32, *mut *mut u16)>,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct SERVICE_STATUS {
    dwServiceType: u32,
    dwCurrentState: u32,
    dwControlsAccepted: u32,
    dwWin32ExitCode: u32,
    dwServiceSpecificExitCode: u32,
    dwCheckPoint: u32,
    dwWaitHint: u32,
}

#[repr(C)]
struct STARTUPINFOW {
    cb: u32,
    lpReserved: *mut u16,
    lpDesktop: *mut u16,
    lpTitle: *mut u16,
    dwX: u32,
    dwY: u32,
    dwXSize: u32,
    dwYSize: u32,
    dwXCountChars: u32,
    dwYCountChars: u32,
    dwFillAttribute: u32,
    dwFlags: u32,
    wShowWindow: u16,
    cbReserved2: u16,
    lpReserved2: *mut u8,
    hStdInput: HANDLE,
    hStdOutput: HANDLE,
    hStdError: HANDLE,
}

#[repr(C)]
struct PROCESS_INFORMATION {
    hProcess: HANDLE,
    hThread: HANDLE,
    dwProcessId: u32,
    dwThreadId: u32,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct RECT {
    left: i32,
    top: i32,
    right: i32,
    bottom: i32,
}

#[repr(C)]
struct PAINTSTRUCT {
    hdc: HDC,
    fErase: BOOL,
    rcPaint: RECT,
    fRestore: BOOL,
    fIncUpdate: BOOL,
    rgbReserved: [u8; 32],
}

#[link(name = "user32")]
extern "system" {
    fn SendInput(cInputs: u32, pInputs: *const INPUT, cbSize: i32) -> u32;
    fn GetKeyState(nVirtKey: i32) -> i16;
    fn OpenInputDesktop(dwFlags: u32, fInherit: BOOL, dwDesiredAccess: u32) -> HDESK;
    fn SetThreadDesktop(hDesktop: HDESK) -> BOOL;
    fn CloseDesktop(hDesktop: HDESK) -> BOOL;
    fn RegisterClassW(lpWndClass: *const WNDCLASSW) -> u16;
    fn FindWindowW(lpClassName: *const u16, lpWindowName: *const u16) -> HWND;
    fn CreateWindowExW(
        dwExStyle: u32,
        lpClassName: *const u16,
        lpWindowName: *const u16,
        dwStyle: u32,
        x: i32,
        y: i32,
        nWidth: i32,
        nHeight: i32,
        hWndParent: HWND,
        hMenu: HMENU,
        hInstance: HINSTANCE,
        lpParam: *mut c_void,
    ) -> HWND;
    fn DefWindowProcW(hWnd: HWND, msg: u32, wParam: WPARAM, lParam: LPARAM) -> LRESULT;
    fn GetMessageW(lpMsg: *mut MSG, hWnd: HWND, wMsgFilterMin: u32, wMsgFilterMax: u32) -> BOOL;
    fn TranslateMessage(lpMsg: *const MSG) -> BOOL;
    fn DispatchMessageW(lpMsg: *const MSG) -> LRESULT;
    fn PostQuitMessage(nExitCode: i32);
    fn PostMessageW(hWnd: HWND, msg: u32, wParam: WPARAM, lParam: LPARAM) -> BOOL;
    fn SendMessageW(hWnd: HWND, msg: u32, wParam: WPARAM, lParam: LPARAM) -> LRESULT;
    fn DestroyWindow(hWnd: HWND) -> BOOL;
    fn ShowWindow(hWnd: HWND, nCmdShow: i32) -> BOOL;
    fn UpdateWindow(hWnd: HWND) -> BOOL;
    fn SetWindowTextW(hWnd: HWND, lpString: *const u16) -> BOOL;
    fn GetClientRect(hWnd: HWND, lpRect: *mut RECT) -> BOOL;
    fn GetDlgItem(hDlg: HWND, nIDDlgItem: i32) -> HWND;
    fn MoveWindow(hWnd: HWND, x: i32, y: i32, nWidth: i32, nHeight: i32, bRepaint: BOOL) -> BOOL;
    fn GetSystemMetrics(nIndex: i32) -> i32;
    fn InvalidateRect(hWnd: HWND, lpRect: *const RECT, bErase: BOOL) -> BOOL;
    fn BeginPaint(hWnd: HWND, lpPaint: *mut PAINTSTRUCT) -> HDC;
    fn EndPaint(hWnd: HWND, lpPaint: *const PAINTSTRUCT) -> BOOL;
    fn FillRect(hDC: HDC, lprc: *const RECT, hbr: *mut c_void) -> i32;
    fn DrawTextW(hdc: HDC, lpchText: *const u16, cchText: i32, lprc: *mut RECT, format: u32) -> i32;
    fn SetTimer(hWnd: HWND, nIDEvent: usize, uElapse: u32, lpTimerFunc: Option<unsafe extern "system" fn(HWND, u32, usize, u32)>) -> usize;
    fn KillTimer(hWnd: HWND, uIDEvent: usize) -> BOOL;
    fn FlashWindow(hWnd: HWND, bInvert: BOOL) -> BOOL;
    fn OpenClipboard(hWndNewOwner: HWND) -> BOOL;
    fn EmptyClipboard() -> BOOL;
    fn SetClipboardData(uFormat: u32, hMem: HANDLE) -> HANDLE;
    fn CloseClipboard() -> BOOL;
    fn CreatePopupMenu() -> HMENU;
    fn AppendMenuW(hMenu: HMENU, uFlags: u32, uIDNewItem: usize, lpNewItem: *const u16) -> BOOL;
    fn TrackPopupMenu(
        hMenu: HMENU,
        uFlags: u32,
        x: i32,
        y: i32,
        nReserved: i32,
        hWnd: HWND,
        prcRect: *const c_void,
    ) -> BOOL;
    fn DestroyMenu(hMenu: HMENU) -> BOOL;
    fn GetCursorPos(lpPoint: *mut POINT) -> BOOL;
    fn SetForegroundWindow(hWnd: HWND) -> BOOL;
    fn CreateIconIndirect(piconinfo: *const ICONINFO) -> HICON;
    fn GetIconInfo(hIcon: HICON, piconinfo: *mut ICONINFO) -> BOOL;
    fn DestroyIcon(hIcon: HICON) -> BOOL;
    fn GetDC(hWnd: HWND) -> HDC;
    fn ReleaseDC(hWnd: HWND, hDC: HDC) -> i32;
    fn MessageBoxW(hWnd: HWND, lpText: *const u16, lpCaption: *const u16, uType: u32) -> i32;
    fn LockWorkStation() -> BOOL;
}

#[link(name = "powrprof")]
extern "system" {
    fn SetSuspendState(bHibernate: u8, bForce: u8, bWakeupEventsDisabled: u8) -> u8;
}

#[link(name = "gdi32")]
extern "system" {
    fn CreateDIBSection(
        hdc: HDC,
        pbmi: *const BITMAPINFOHEADER,
        usage: u32,
        ppvBits: *mut *mut c_void,
        hSection: HANDLE,
        offset: u32,
    ) -> HBITMAP;
    fn CreateBitmap(nWidth: i32, nHeight: i32, nPlanes: u32, nBitCount: u32, lpBits: *const c_void) -> HBITMAP;
    fn CreateSolidBrush(color: u32) -> *mut c_void;
    fn CreatePen(iStyle: i32, cWidth: i32, color: u32) -> *mut c_void;
    fn CreateFontW(
        cHeight: i32,
        cWidth: i32,
        cEscapement: i32,
        cOrientation: i32,
        cWeight: i32,
        bItalic: u32,
        bUnderline: u32,
        bStrikeOut: u32,
        iCharSet: u32,
        iOutPrecision: u32,
        iClipPrecision: u32,
        iQuality: u32,
        iPitchAndFamily: u32,
        pszFaceName: *const u16,
    ) -> *mut c_void;
    fn SelectObject(hdc: HDC, h: *mut c_void) -> *mut c_void;
    fn SetTextColor(hdc: HDC, color: u32) -> u32;
    fn SetBkMode(hdc: HDC, mode: i32) -> i32;
    fn RoundRect(hdc: HDC, left: i32, top: i32, right: i32, bottom: i32, width: i32, height: i32) -> BOOL;
    fn DeleteObject(ho: *mut c_void) -> BOOL;
    fn CreateCompatibleDC(hdc: HDC) -> HDC;
    fn DeleteDC(hdc: HDC) -> BOOL;
    fn GetObjectW(h: *mut c_void, c: i32, pv: *mut c_void) -> i32;
    fn GetDIBits(
        hdc: HDC,
        hbm: HBITMAP,
        start: u32,
        cLines: u32,
        lpvBits: *mut c_void,
        lpbmi: *mut BITMAPINFOHEADER,
        usage: u32,
    ) -> i32;
}

#[repr(C)]
struct BITMAP {
    bmType: i32,
    bmWidth: i32,
    bmHeight: i32,
    bmWidthBytes: i32,
    bmPlanes: u16,
    bmBitsPixel: u16,
    bmBits: *mut c_void,
}

#[repr(C)]
struct SHFILEINFOW {
    hIcon: HICON,
    iIcon: i32,
    dwAttributes: u32,
    szDisplayName: [u16; 260],
    szTypeName: [u16; 80],
}

#[link(name = "ole32")]
extern "system" {
    fn CoInitializeEx(pvReserved: *mut c_void, dwCoInit: u32) -> i32;
    fn CoUninitialize();
}

#[link(name = "shell32")]
extern "system" {
    fn Shell_NotifyIconW(dwMessage: u32, lpData: *const NOTIFYICONDATAW) -> BOOL;
    fn SHGetFileInfoW(
        pszPath: *const u16,
        dwFileAttributes: u32,
        psfi: *mut SHFILEINFOW,
        cbFileInfo: u32,
        uFlags: u32,
    ) -> usize;
    fn ShellExecuteW(
        hwnd: HWND,
        lpOperation: *const u16,
        lpFile: *const u16,
        lpParameters: *const u16,
        lpDirectory: *const u16,
        nShowCmd: i32,
    ) -> isize;
}

#[link(name = "wtsapi32")]
extern "system" {
    fn WTSQueryUserToken(SessionId: u32, phToken: *mut HANDLE) -> BOOL;
}

#[link(name = "kernel32")]
extern "system" {
    fn GetModuleHandleW(lpModuleName: *const u16) -> HINSTANCE;
    fn GetCurrentProcess() -> HANDLE;
    fn WTSGetActiveConsoleSessionId() -> u32;
    fn CloseHandle(hObject: HANDLE) -> BOOL;
    fn TerminateProcess(hProcess: HANDLE, uExitCode: u32) -> BOOL;
    fn WaitForSingleObject(hHandle: HANDLE, dwMilliseconds: u32) -> u32;
    fn SetPriorityClass(hProcess: HANDLE, dwPriorityClass: u32) -> BOOL;
    fn GlobalAlloc(uFlags: u32, dwBytes: usize) -> HANDLE;
    fn GlobalLock(hMem: HANDLE) -> *mut c_void;
    fn GlobalUnlock(hMem: HANDLE) -> BOOL;
}

#[link(name = "advapi32")]
extern "system" {
    fn OpenProcessToken(ProcessHandle: HANDLE, DesiredAccess: u32, TokenHandle: *mut HANDLE) -> BOOL;
    fn DuplicateTokenEx(
        hExistingToken: HANDLE,
        dwDesiredAccess: u32,
        lpTokenAttributes: *const c_void,
        ImpersonationLevel: i32,
        TokenType: i32,
        phNewToken: *mut HANDLE,
    ) -> BOOL;
    fn SetTokenInformation(
        TokenHandle: HANDLE,
        TokenInformationClass: i32,
        TokenInformation: *const c_void,
        TokenInformationLength: u32,
    ) -> BOOL;
    fn CreateProcessAsUserW(
        hToken: HANDLE,
        lpApplicationName: *const u16,
        lpCommandLine: *mut u16,
        lpProcessAttributes: *const c_void,
        lpThreadAttributes: *const c_void,
        bInheritHandles: BOOL,
        dwCreationFlags: u32,
        lpEnvironment: *const c_void,
        lpCurrentDirectory: *const u16,
        lpStartupInfo: *const STARTUPINFOW,
        lpProcessInformation: *mut PROCESS_INFORMATION,
    ) -> BOOL;
    fn StartServiceCtrlDispatcherW(lpServiceStartTable: *const SERVICE_TABLE_ENTRYW) -> BOOL;
    fn RegisterServiceCtrlHandlerW(
        lpServiceName: *const u16,
        lpHandlerProc: unsafe extern "system" fn(u32),
    ) -> SERVICE_STATUS_HANDLE;
    fn SetServiceStatus(hServiceStatus: SERVICE_STATUS_HANDLE, lpServiceStatus: *const SERVICE_STATUS) -> BOOL;
    fn OpenSCManagerW(lpMachineName: *const u16, lpDatabaseName: *const u16, dwDesiredAccess: u32) -> SC_HANDLE;
    fn OpenServiceW(hSCManager: SC_HANDLE, lpServiceName: *const u16, dwDesiredAccess: u32) -> SC_HANDLE;
    fn CreateServiceW(
        hSCManager: SC_HANDLE,
        lpServiceName: *const u16,
        lpDisplayName: *const u16,
        dwDesiredAccess: u32,
        dwServiceType: u32,
        dwStartType: u32,
        dwErrorControl: u32,
        lpBinaryPathName: *const u16,
        lpLoadOrderGroup: *const u16,
        lpdwTagId: *mut u32,
        lpDependencies: *const u16,
        lpServiceStartName: *const u16,
        lpPassword: *const u16,
    ) -> SC_HANDLE;
    fn StartServiceW(hService: SC_HANDLE, dwNumServiceArgs: u32, lpServiceArgVectors: *const *const u16) -> BOOL;
    fn ControlService(hService: SC_HANDLE, dwControl: u32, lpServiceStatus: *mut SERVICE_STATUS) -> BOOL;
    fn QueryServiceStatus(hService: SC_HANDLE, lpServiceStatus: *mut SERVICE_STATUS) -> BOOL;
    fn DeleteService(hService: SC_HANDLE) -> BOOL;
    fn CloseServiceHandle(hSCObject: SC_HANDLE) -> BOOL;
    fn RegOpenKeyExW(hKey: HKEY, lpSubKey: *const u16, ulOptions: u32, samDesired: u32, phkResult: *mut HKEY) -> i32;
    fn RegSetValueExW(
        hKey: HKEY,
        lpValueName: *const u16,
        Reserved: u32,
        dwType: u32,
        lpData: *const u8,
        cbData: u32,
    ) -> i32;
    fn RegDeleteValueW(hKey: HKEY, lpValueName: *const u16) -> i32;
    fn RegQueryValueExW(
        hKey: HKEY,
        lpValueName: *const u16,
        lpReserved: *mut u32,
        lpType: *mut u32,
        lpData: *mut u8,
        lpcbData: *mut u32,
    ) -> i32;
    fn RegEnumKeyExW(
        hKey: HKEY,
        dwIndex: u32,
        lpName: *mut u16,
        lpcchName: *mut u32,
        lpReserved: *mut u32,
        lpClass: *mut u16,
        lpcchClass: *mut u32,
        lpftLastWriteTime: *mut c_void,
    ) -> i32;
    fn RegCloseKey(hKey: HKEY) -> i32;
}

#[link(name = "shlwapi")]
extern "system" {
    fn SHLoadIndirectString(
        pszSource: *const u16,
        pszOutBuf: *mut u16,
        cchOutBuf: u32,
        ppvReserved: *mut *mut c_void,
    ) -> i32;
}

fn to_wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(core::iter::once(0)).collect()
}

fn copy_wide_buf(dst: &mut [u16], src: &str) {
    dst.fill(0);
    for (i, u) in src.encode_utf16().take(dst.len().saturating_sub(1)).enumerate() {
        dst[i] = u;
    }
}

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

// ── Direct Win32 Input Injector ──────────────────────────────────────────────

pub struct WinDirectInjector {
    switch_desktop: bool,
    state: Mutex<HeldState>,
}

#[derive(Default)]
struct HeldState {
    mouse_buttons: u8,
    key_mods: u8,
}

impl WinDirectInjector {
    pub fn new(switch_desktop: bool) -> Self {
        Self {
            switch_desktop,
            state: Mutex::new(HeldState::default()),
        }
    }

    fn ensure_input_desktop(&self) {
        if !self.switch_desktop {
            return;
        }
        unsafe {
            let desk = OpenInputDesktop(0, 0, MAXIMUM_ALLOWED);
            if !desk.is_null() {
                let _ = SetThreadDesktop(desk);
                CloseDesktop(desk);
            }
        }
    }
}

impl InputBackend for WinDirectInjector {
    fn inject(&self, ev: &InputEvent) {
        self.ensure_input_desktop();
        match ev {
            InputEvent::MouseMove { dx, dy, wheel, pan } => {
                let mut inputs = Vec::with_capacity(3);
                if *dx != 0 || *dy != 0 {
                    inputs.push(mouse_input(*dx as i32, *dy as i32, 0, MOUSEEVENTF_MOVE));
                }
                if *wheel != 0 {
                    inputs.push(mouse_input(0, 0, (*wheel as i32 * WHEEL_DELTA) as u32, MOUSEEVENTF_WHEEL));
                }
                if *pan != 0 {
                    inputs.push(mouse_input(0, 0, (*pan as i32 * WHEEL_DELTA) as u32, MOUSEEVENTF_HWHEEL));
                }
                send_inputs(&inputs);
            }
            InputEvent::MouseButton { button_bit, down } => {
                {
                    let mut st = self.state.lock().unwrap();
                    if *down {
                        st.mouse_buttons |= *button_bit;
                    } else {
                        st.mouse_buttons &= !*button_bit;
                    }
                }
                if let Some(flag) = mouse_btn_flag(*button_bit, *down) {
                    send_inputs(&[mouse_input(0, 0, 0, flag)]);
                }
            }
            InputEvent::MouseClick { button_bit } => {
                if let (Some(d), Some(u)) = (
                    mouse_btn_flag(*button_bit, true),
                    mouse_btn_flag(*button_bit, false),
                ) {
                    send_inputs(&[mouse_input(0, 0, 0, d)]);
                    thread::sleep(Duration::from_millis(MOUSE_CLICK_HOLD_MS));
                    send_inputs(&[mouse_input(0, 0, 0, u)]);
                }
            }
            InputEvent::KeyModifier { mod_bit, down } => {
                {
                    let mut st = self.state.lock().unwrap();
                    if *down {
                        st.key_mods |= *mod_bit;
                    } else {
                        st.key_mods &= !*mod_bit;
                    }
                }
                let mut inputs = Vec::new();
                push_mod_inputs(&mut inputs, *mod_bit, *down);
                send_inputs(&inputs);
            }
            InputEvent::KeyTap { mods, hid_code } => {
                let (Some(down), Some(up)) = (
                    hid_key_input(*hid_code, false),
                    hid_key_input(*hid_code, true),
                ) else {
                    return;
                };
                let held = self.state.lock().unwrap().key_mods;
                let extra = *mods & !held;
                if extra != 0 {
                    let mut mod_down = Vec::new();
                    push_mod_inputs(&mut mod_down, extra, true);
                    send_inputs(&mod_down);
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                }
                send_inputs(&[down]);
                thread::sleep(Duration::from_millis(KEY_HOLD_MS));
                send_inputs(&[up]);
                if extra != 0 {
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                    let mut mod_up = Vec::new();
                    push_mod_inputs(&mut mod_up, extra, false);
                    send_inputs(&mod_up);
                }
            }
            InputEvent::KeyRepeat { mods, hid_code, count } => {
                let n = (*count as usize).min(1024);
                if n == 0 {
                    return;
                }
                let (Some(down), Some(up)) = (
                    hid_key_input(*hid_code, false),
                    hid_key_input(*hid_code, true),
                ) else {
                    return;
                };
                let held = self.state.lock().unwrap().key_mods;
                let extra = *mods & !held;
                if extra != 0 {
                    let mut mod_down = Vec::new();
                    push_mod_inputs(&mut mod_down, extra, true);
                    send_inputs(&mod_down);
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                }
                // Batch up to 16 down/up pairs per SendInput call with 2ms pacing so
                // cursor navigation and multi-backspace complete in milliseconds without
                // overflowing slower foreground app message queues.
                const CHUNK: usize = 16;
                let mut remaining = n;
                let mut batch = Vec::with_capacity(CHUNK * 2);
                while remaining > 0 {
                    let step = remaining.min(CHUNK);
                    batch.clear();
                    for _ in 0..step {
                        batch.push(down);
                        batch.push(up);
                    }
                    send_inputs(&batch);
                    remaining -= step;
                    if remaining > 0 {
                        thread::sleep(Duration::from_millis(2));
                    }
                }
                if extra != 0 {
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                    let mut mod_up = Vec::new();
                    push_mod_inputs(&mut mod_up, extra, false);
                    send_inputs(&mod_up);
                }
            }
            InputEvent::KeyCombo { mods, hid_codes } => {
                let held = self.state.lock().unwrap().key_mods;
                let extra = *mods & !held;
                if extra != 0 {
                    let mut mod_down = Vec::new();
                    push_mod_inputs(&mut mod_down, extra, true);
                    send_inputs(&mod_down);
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                }
                let mut downs = Vec::with_capacity(hid_codes.len());
                let mut ups = Vec::with_capacity(hid_codes.len());
                for &code in hid_codes {
                    if let Some(ev) = hid_key_input(code, false) {
                        downs.push(ev);
                    }
                }
                for &code in hid_codes.iter().rev() {
                    if let Some(ev) = hid_key_input(code, true) {
                        ups.push(ev);
                    }
                }
                if !downs.is_empty() {
                    send_inputs(&downs);
                    thread::sleep(Duration::from_millis(KEY_HOLD_MS));
                    send_inputs(&ups);
                }
                if extra != 0 {
                    thread::sleep(Duration::from_millis(MOD_SETTLE_MS));
                    let mut mod_up = Vec::new();
                    push_mod_inputs(&mut mod_up, extra, false);
                    send_inputs(&mod_up);
                }
            }
            InputEvent::TextUtf8(text) => {
                let held = self.state.lock().unwrap().key_mods;
                let hold_ms = if text.chars().count() == 1 { KEY_HOLD_MS } else { 10 };
                let caps_on = unsafe { (GetKeyState(VK_CAPITAL as i32) & 1) != 0 };
                let shift_held = (held & (MOD_LEFT_SHIFT | MOD_RIGHT_SHIFT)) != 0;

                for ch in text.chars() {
                    if let Some((hid, want_shift)) = ascii_to_hid(ch) {
                        if let (Some(down), Some(up)) =
                            (hid_key_input(hid, false), hid_key_input(hid, true))
                        {
                            let effective_shift = if ch.is_ascii_alphabetic() {
                                want_shift ^ caps_on
                            } else {
                                want_shift
                            };
                            let need_shift = effective_shift && !shift_held;
                            if need_shift {
                                send_inputs(&[scancode_input(0x2A, false, false)]);
                            }
                            send_inputs(&[down]);
                            thread::sleep(Duration::from_millis(hold_ms));
                            send_inputs(&[up]);
                            if need_shift {
                                send_inputs(&[scancode_input(0x2A, false, true)]);
                            }
                            continue;
                        }
                    }
                    let mut buf = [0u16; 2];
                    let mut inputs = Vec::with_capacity(4);
                    for &u in ch.encode_utf16(&mut buf).iter() {
                        inputs.push(unicode_input(u, false));
                        inputs.push(unicode_input(u, true));
                    }
                    send_inputs(&inputs);
                }
            }
            InputEvent::ConsumerTap { usage } => {
                if let Some(vk) = consumer_to_vk(*usage) {
                    send_inputs(&[vk_only_input(vk, true, false)]);
                    thread::sleep(Duration::from_millis(MOUSE_CLICK_HOLD_MS));
                    send_inputs(&[vk_only_input(vk, true, true)]);
                }
            }
            InputEvent::ReleaseAll => {
                let (btns, mods) = {
                    let mut st = self.state.lock().unwrap();
                    let out = (st.mouse_buttons, st.key_mods);
                    st.mouse_buttons = 0;
                    st.key_mods = 0;
                    out
                };
                let mut inputs = Vec::new();
                for bit in [MOUSE_LEFT, MOUSE_RIGHT, MOUSE_MIDDLE] {
                    if (btns & bit) != 0 {
                        if let Some(flag) = mouse_btn_flag(bit, false) {
                            inputs.push(mouse_input(0, 0, 0, flag));
                        }
                    }
                }
                push_mod_inputs(&mut inputs, mods, false);
                send_inputs(&inputs);
            }
            InputEvent::SystemAction { action } => {
                execute_windows_system_action(*action);
            }
        }
    }

    fn lock_led_mask(&self) -> Option<u8> {
        self.ensure_input_desktop();
        Some(read_windows_lock_leds())
    }
}

/// Reads the live OS toggle state for Num Lock, Caps Lock, and Scroll Lock (reflects physical
/// keyboards as well as remote keystrokes).
fn read_windows_lock_leds() -> u8 {
    const VK_CAPITAL: i32 = 0x14;
    const VK_NUMLOCK: i32 = 0x90;
    const VK_SCROLL: i32 = 0x91;
    let mut mask = 0u8;
    unsafe {
        if (GetKeyState(VK_NUMLOCK) & 1) != 0 {
            mask |= LED_NUM_LOCK;
        }
        if (GetKeyState(VK_CAPITAL) & 1) != 0 {
            mask |= LED_CAPS_LOCK;
        }
        if (GetKeyState(VK_SCROLL) & 1) != 0 {
            mask |= LED_SCROLL_LOCK;
        }
    }
    mask
}

fn execute_windows_system_action(action: u8) {
    match action {
        SYS_DISPLAY_INTERNAL => {
            let _ = Command::new("DisplaySwitch.exe")
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/internal")
                .spawn();
        }
        SYS_DISPLAY_CLONE => {
            let _ = Command::new("DisplaySwitch.exe")
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/clone")
                .spawn();
        }
        SYS_DISPLAY_EXTEND => {
            let _ = Command::new("DisplaySwitch.exe")
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/extend")
                .spawn();
        }
        SYS_DISPLAY_EXTERNAL => {
            let _ = Command::new("DisplaySwitch.exe")
                .creation_flags(CREATE_NO_WINDOW)
                .arg("/external")
                .spawn();
        }
        SYS_LOCK => unsafe {
            LockWorkStation();
        },
        SYS_SLEEP => {
            let _ = thread::spawn(|| unsafe {
                SetSuspendState(0, 0, 0);
            });
        }
        SYS_SHUTDOWN => {
            let _ = Command::new("shutdown.exe")
                .creation_flags(CREATE_NO_WINDOW)
                .args(["/s", "/t", "0"])
                .spawn();
        }
        SYS_REBOOT => {
            let _ = Command::new("shutdown.exe")
                .creation_flags(CREATE_NO_WINDOW)
                .args(["/r", "/t", "0"])
                .spawn();
        }
        SYS_MONITOR_OFF => {
            // WM_SYSCOMMAND = 0x0112, SC_MONITORPOWER = 0xF170, power off = 2, HWND_BROADCAST = 0xFFFF
            let _ = thread::spawn(|| unsafe {
                thread::sleep(Duration::from_millis(120));
                PostMessageW(0xFFFF as HWND, 0x0112, 0xF170, 2);
            });
        }
        _ => {}
    }
}

fn send_inputs(inputs: &[INPUT]) {
    if inputs.is_empty() {
        return;
    }
    unsafe {
        SendInput(
            inputs.len() as u32,
            inputs.as_ptr(),
            core::mem::size_of::<INPUT>() as i32,
        );
    }
}

fn mouse_input(dx: i32, dy: i32, data: u32, flags: u32) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        u: INPUT_UNION {
            mi: MOUSEINPUT {
                dx,
                dy,
                mouseData: data,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn kbd_input(w_vk: u16, w_scan: u16, flags: u32) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        u: INPUT_UNION {
            ki: KEYBDINPUT {
                wVk: w_vk,
                wScan: w_scan,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

/// Synthesizes a uniform PS/2 Set-1 hardware scan code event (`KEYEVENTF_SCANCODE`),
/// identical to a physical USB/Bluetooth keyboard regardless of the foreground app.
fn scancode_input(scan: u16, extended: bool, key_up: bool) -> INPUT {
    let flags = KEYEVENTF_SCANCODE
        | if extended { KEYEVENTF_EXTENDEDKEY } else { 0 }
        | if key_up { KEYEVENTF_KEYUP } else { 0 };
    kbd_input(0, scan, flags)
}

/// Virtual-key fallback for keys without a single Set-1 scan code (Pause, PrintScreen, Media).
fn vk_only_input(vk: u16, extended: bool, key_up: bool) -> INPUT {
    let flags = if extended { KEYEVENTF_EXTENDEDKEY } else { 0 }
        | if key_up { KEYEVENTF_KEYUP } else { 0 };
    kbd_input(vk, 0, flags)
}

fn hid_key_input(hid: u8, key_up: bool) -> Option<INPUT> {
    if let Some((scan, ext)) = hid_to_scancode(hid) {
        return Some(scancode_input(scan, ext, key_up));
    }
    hid_to_vk(hid).map(|(vk, ext)| vk_only_input(vk, ext, key_up))
}

fn unicode_input(unit: u16, key_up: bool) -> INPUT {
    kbd_input(0, unit, KEYEVENTF_UNICODE | if key_up { KEYEVENTF_KEYUP } else { 0 })
}

fn mouse_btn_flag(bit: u8, down: bool) -> Option<u32> {
    match (bit, down) {
        (MOUSE_LEFT, true) => Some(MOUSEEVENTF_LEFTDOWN),
        (MOUSE_LEFT, false) => Some(MOUSEEVENTF_LEFTUP),
        (MOUSE_RIGHT, true) => Some(MOUSEEVENTF_RIGHTDOWN),
        (MOUSE_RIGHT, false) => Some(MOUSEEVENTF_RIGHTUP),
        (MOUSE_MIDDLE, true) => Some(MOUSEEVENTF_MIDDLEDOWN),
        (MOUSE_MIDDLE, false) => Some(MOUSEEVENTF_MIDDLEUP),
        _ => None,
    }
}

fn push_mod_inputs(out: &mut Vec<INPUT>, mods: u8, down: bool) {
    // Direct IBM PC AT Set-1 hardware scan codes for all 8 modifier keys
    let table: [(u8, u16, bool); 8] = [
        (MOD_LEFT_CTRL, 0x1D, false),
        (MOD_LEFT_SHIFT, 0x2A, false),
        (MOD_LEFT_ALT, 0x38, false),
        (MOD_LEFT_GUI, 0x5B, true),
        (MOD_RIGHT_CTRL, 0x1D, true),
        (MOD_RIGHT_SHIFT, 0x36, false),
        (MOD_RIGHT_ALT, 0x38, true),
        (MOD_RIGHT_GUI, 0x5C, true),
    ];
    for (bit, scan, ext) in table {
        if (mods & bit) != 0 {
            out.push(scancode_input(scan, ext, !down));
        }
    }
}

// ── Session-0 Service <-> Active Console Session Input Agent ─────────────────

struct SessionAgentBackend {
    conn: Mutex<Option<TcpStream>>,
    led_mask: Arc<AtomicU8>,
}

impl SessionAgentBackend {
    fn new(running: Arc<AtomicBool>) -> Arc<Self> {
        let backend = Arc::new(Self {
            conn: Mutex::new(None),
            led_mask: Arc::new(AtomicU8::new(0)),
        });
        let listener = match TcpListener::bind("127.0.0.1:0") {
            Ok(l) => l,
            Err(_) => return backend,
        };
        let port = listener.local_addr().map(|a| a.port()).unwrap_or(0);
        let _ = listener.set_nonblocking(true);
        let secret = generate_secret_hex();

        // Accept authenticated --input-agent connection
        let b_accept = backend.clone();
        let r_accept = running.clone();
        let secret_accept = secret.clone();
        let _ = thread::Builder::new().name("tvp-agent-accept".into()).spawn(move || {
            while r_accept.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((mut s, _)) => {
                        let _ = s.set_nodelay(true);
                        let _ = s.set_read_timeout(Some(Duration::from_secs(2)));
                        if let Ok((0xFE, payload)) = read_frame(&mut s) {
                            if constant_time_eq(&payload, secret_accept.as_bytes()) {
                                let _ = s.set_write_timeout(Some(Duration::from_millis(500)));
                                if let Ok(mut reader) = s.try_clone() {
                                    let _ = reader.set_read_timeout(Some(Duration::from_millis(500)));
                                    let led_ref = b_accept.led_mask.clone();
                                    let r_led = r_accept.clone();
                                    let _ = thread::Builder::new().name("tvp-agent-leds".into()).spawn(move || {
                                        while r_led.load(Ordering::Relaxed) {
                                            match read_frame(&mut reader) {
                                                Ok((OP_LED_STATE, p)) if !p.is_empty() => {
                                                    led_ref.store(p[0], Ordering::Relaxed);
                                                }
                                                Ok(_) => {}
                                                Err(e)
                                                    if e.kind() == std::io::ErrorKind::WouldBlock
                                                        || e.kind() == std::io::ErrorKind::TimedOut =>
                                                {
                                                    continue;
                                                }
                                                Err(_) => break,
                                            }
                                        }
                                    });
                                }
                                *b_accept.conn.lock().unwrap() = Some(s);
                            }
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(20));
                    }
                    Err(_) => thread::sleep(Duration::from_millis(100)),
                }
            }
        });

        // Monitor WTSGetActiveConsoleSessionId() and keep --input-agent alive in that session
        let b_mon = backend.clone();
        let r_mon = running.clone();
        let _ = thread::Builder::new().name("tvp-agent-mon".into()).spawn(move || {
            let mut active_proc: HANDLE = null_mut();
            let mut active_session: u32 = u32::MAX;
            while r_mon.load(Ordering::Relaxed) {
                let cur_session = unsafe { WTSGetActiveConsoleSessionId() };
                let proc_dead = if active_proc.is_null() {
                    true
                } else {
                    unsafe { WaitForSingleObject(active_proc, 0) == 0 }
                };
                if cur_session != 0xFFFF_FFFF && (cur_session != active_session || proc_dead) {
                    if !active_proc.is_null() {
                        unsafe {
                            TerminateProcess(active_proc, 0);
                            CloseHandle(active_proc);
                        }
                        active_proc = null_mut();
                        *b_mon.conn.lock().unwrap() = None;
                    }
                    if let Some(h) = spawn_input_agent_in_session(cur_session, port, &secret) {
                        active_proc = h;
                        active_session = cur_session;
                    }
                }
                thread::sleep(Duration::from_millis(500));
            }
            if !active_proc.is_null() {
                unsafe {
                    TerminateProcess(active_proc, 0);
                    CloseHandle(active_proc);
                }
            }
        });

        backend
    }
}

impl InputBackend for SessionAgentBackend {
    fn inject(&self, ev: &InputEvent) {
        let (op, payload) = encode_input_event(ev);
        let mut guard = self.conn.lock().unwrap();
        if let Some(ref mut s) = *guard {
            if write_frame(s, op, &payload).is_err() {
                *guard = None;
            }
        }
    }

    fn lock_led_mask(&self) -> Option<u8> {
        Some(self.led_mask.load(Ordering::Relaxed))
    }
}

fn spawn_input_agent_in_session(session_id: u32, port: u16, secret: &str) -> Option<HANDLE> {
    let exe = std::env::current_exe().ok()?;
    let cmd = format!("\"{}\" --input-agent {} {}", exe.display(), port, secret);
    let mut cmd_w = to_wide(&cmd);
    let mut desktop_w = to_wide("winsta0\\default");

    unsafe {
        let mut cur_token: HANDLE = null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_ALL_ACCESS, &mut cur_token) == 0 {
            return None;
        }
        let mut dup_token: HANDLE = null_mut();
        let ok_dup = DuplicateTokenEx(
            cur_token,
            TOKEN_ALL_ACCESS,
            null(),
            SECURITY_IMPERSONATION,
            TOKEN_PRIMARY,
            &mut dup_token,
        );
        CloseHandle(cur_token);
        if ok_dup == 0 {
            return None;
        }
        let ok_sess = SetTokenInformation(
            dup_token,
            TOKEN_SESSION_ID,
            (&session_id as *const u32) as *const c_void,
            core::mem::size_of::<u32>() as u32,
        );
        if ok_sess == 0 {
            CloseHandle(dup_token);
            return None;
        }
        let mut si: STARTUPINFOW = core::mem::zeroed();
        si.cb = core::mem::size_of::<STARTUPINFOW>() as u32;
        si.lpDesktop = desktop_w.as_mut_ptr();
        let mut pi: PROCESS_INFORMATION = core::mem::zeroed();
        let ok_proc = CreateProcessAsUserW(
            dup_token,
            null(),
            cmd_w.as_mut_ptr(),
            null(),
            null(),
            0,
            CREATE_NO_WINDOW,
            null(),
            null(),
            &si,
            &mut pi,
        );
        CloseHandle(dup_token);
        if ok_proc == 0 {
            return None;
        }
        CloseHandle(pi.hThread);
        Some(pi.hProcess)
    }
}

/// Launches a validated local `.lnk` shortcut or `steam://` URI strictly in the active
/// interactive user's standard desktop session (never elevated as LocalSystem in Service mode).
pub fn launch_target_as_user(target: &str) -> Result<(), String> {
    if target.is_empty() || target.contains('\0') || target.contains('"') {
        return Err("Unsafe launch target".into());
    }
    let running_as_service = SERVICE_RUNNING_FLAG.load(Ordering::Relaxed);
    if running_as_service {
        let session_id = unsafe { WTSGetActiveConsoleSessionId() };
        if session_id == 0xFFFF_FFFF {
            return Err("No active desktop session".into());
        }
        unsafe {
            let mut user_token: HANDLE = null_mut();
            if WTSQueryUserToken(session_id, &mut user_token) == 0 || user_token.is_null() {
                return Err("Could not query active desktop user token".into());
            }
            let mut primary_token: HANDLE = null_mut();
            let ok_dup = DuplicateTokenEx(
                user_token,
                TOKEN_ALL_ACCESS,
                null(),
                SECURITY_IMPERSONATION,
                TOKEN_PRIMARY,
                &mut primary_token,
            );
            CloseHandle(user_token);
            if ok_dup == 0 || primary_token.is_null() {
                return Err("Could not duplicate user token".into());
            }
            let mut desktop_w = to_wide("winsta0\\default");
            let explorer_app = to_wide(r"C:\Windows\explorer.exe");
            let mut cmd_w = to_wide(&format!(r#""C:\Windows\explorer.exe" "{}""#, target));
            let mut si: STARTUPINFOW = core::mem::zeroed();
            si.cb = core::mem::size_of::<STARTUPINFOW>() as u32;
            si.lpDesktop = desktop_w.as_mut_ptr();
            let mut pi: PROCESS_INFORMATION = core::mem::zeroed();
            let ok = CreateProcessAsUserW(
                primary_token,
                explorer_app.as_ptr(),
                cmd_w.as_mut_ptr(),
                null(),
                null(),
                0,
                0,
                null(),
                null(),
                &si,
                &mut pi,
            );
            CloseHandle(primary_token);
            if ok == 0 {
                return Err("CreateProcessAsUserW failed".into());
            }
            CloseHandle(pi.hThread);
            CloseHandle(pi.hProcess);
            return Ok(());
        }
    }

    // Standard desktop tray mode: open via ShellExecuteW directly under current user
    let verb = to_wide("open");
    let file = to_wide(target);
    let rc = unsafe { ShellExecuteW(null_mut(), verb.as_ptr(), file.as_ptr(), null(), null(), 5 /* SW_SHOW */) };
    if rc > 32 {
        Ok(())
    } else {
        Err(format!("ShellExecuteW failed ({})", rc))
    }
}

/// Extracts the native Windows Shell icon for a `.lnk` shortcut or `.exe` file as a 32-bit RGBA PNG.
pub fn extract_file_icon_png(path: &str) -> Option<Vec<u8>> {
    const SHGFI_ICON: u32 = 0x0000_0100;
    const SHGFI_LARGEICON: u32 = 0x0000_0000;
    const COINIT_APARTMENTTHREADED: u32 = 0x2;

    let path_w = to_wide(path);
    unsafe {
        let hr = CoInitializeEx(null_mut(), COINIT_APARTMENTTHREADED);
        let did_init = hr == 0 || hr == 1;

        let mut shfi: SHFILEINFOW = core::mem::zeroed();
        let res = SHGetFileInfoW(
            path_w.as_ptr(),
            0,
            &mut shfi,
            core::mem::size_of::<SHFILEINFOW>() as u32,
            SHGFI_ICON | SHGFI_LARGEICON,
        );
        if res == 0 || shfi.hIcon.is_null() {
            if did_init {
                CoUninitialize();
            }
            return None;
        }

        let mut ii: ICONINFO = core::mem::zeroed();
        let got_info = GetIconInfo(shfi.hIcon, &mut ii) != 0;
        DestroyIcon(shfi.hIcon);
        if !got_info || ii.hbmColor.is_null() {
            if !ii.hbmColor.is_null() {
                DeleteObject(ii.hbmColor);
            }
            if !ii.hbmMask.is_null() {
                DeleteObject(ii.hbmMask);
            }
            if did_init {
                CoUninitialize();
            }
            return None;
        }

        let mut bmp: BITMAP = core::mem::zeroed();
        let got_obj = GetObjectW(
            ii.hbmColor,
            core::mem::size_of::<BITMAP>() as i32,
            &mut bmp as *mut _ as *mut c_void,
        );
        let w = bmp.bmWidth;
        let h = bmp.bmHeight;
        let png = if got_obj != 0 && w > 0 && h > 0 && w <= 128 && h <= 128 {
            let screen_dc = GetDC(null_mut());
            let mem_dc = CreateCompatibleDC(screen_dc);
            let mut bmi = BITMAPINFOHEADER {
                biSize: core::mem::size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: w,
                biHeight: -h, // top-down
                biPlanes: 1,
                biBitCount: 32,
                biCompression: 0, // BI_RGB
                biSizeImage: 0,
                biXPelsPerMeter: 0,
                biYPelsPerMeter: 0,
                biClrUsed: 0,
                biClrImportant: 0,
            };
            let pixel_count = (w as usize) * (h as usize);
            let mut bgra = vec![0u8; pixel_count * 4];
            let rows = GetDIBits(
                mem_dc,
                ii.hbmColor,
                0,
                h as u32,
                bgra.as_mut_ptr() as *mut c_void,
                &mut bmi,
                0, // DIB_RGB_COLORS
            );

            let out = if rows > 0 {
                let any_alpha = bgra.chunks_exact(4).any(|px| px[3] != 0);
                let mut mask_bgra = if !any_alpha && !ii.hbmMask.is_null() {
                    let mut m = vec![0u8; pixel_count * 4];
                    let mut mbmi = bmi;
                    let mrows = GetDIBits(
                        mem_dc,
                        ii.hbmMask,
                        0,
                        h as u32,
                        m.as_mut_ptr() as *mut c_void,
                        &mut mbmi,
                        0,
                    );
                    if mrows > 0 { Some(m) } else { None }
                } else {
                    None
                };
                let mut rgba = Vec::with_capacity(pixel_count * 4);
                for i in 0..pixel_count {
                    let b = bgra[i * 4];
                    let g = bgra[i * 4 + 1];
                    let r = bgra[i * 4 + 2];
                    let a = if any_alpha {
                        bgra[i * 4 + 3]
                    } else if let Some(ref mut m) = mask_bgra {
                        if m[i * 4] == 0 && m[i * 4 + 1] == 0 && m[i * 4 + 2] == 0 { 255 } else { 0 }
                    } else {
                        255
                    };
                    rgba.push(r);
                    rgba.push(g);
                    rgba.push(b);
                    rgba.push(a);
                }
                crate::apps::encode_rgba_png(w as u32, h as u32, &rgba)
            } else {
                None
            };
            DeleteDC(mem_dc);
            ReleaseDC(null_mut(), screen_dc);
            out
        } else {
            None
        };

        DeleteObject(ii.hbmColor);
        if !ii.hbmMask.is_null() {
            DeleteObject(ii.hbmMask);
        }
        if did_init {
            CoUninitialize();
        }
        png
    }
}

/// Worker spawned by `TVPowerPcService` inside the active console session as LocalSystem.
/// Attaches to `OpenInputDesktop` (Default OR Winlogon for Login Screen & UAC prompts).
pub fn run_input_agent(port: u16, secret: &str) {
    unsafe {
        SetPriorityClass(GetCurrentProcess(), 0x0000_0080); // HIGH_PRIORITY_CLASS
    }
    let injector = WinDirectInjector::new(true);
    let mut stream = match TcpStream::connect(("127.0.0.1", port)) {
        Ok(s) => s,
        Err(_) => return,
    };
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_millis(200)));
    if write_frame(&mut stream, 0xFE, secret.as_bytes()).is_err() {
        return;
    }
    let mut last_led: Option<u8> = None;
    let push_agent_leds = |stream: &mut TcpStream, injector: &WinDirectInjector, last: &mut Option<u8>| -> bool {
        if let Some(m) = injector.lock_led_mask() {
            if *last != Some(m) {
                *last = Some(m);
                if write_frame(stream, OP_LED_STATE, &[m]).is_err() {
                    return false;
                }
            }
        }
        true
    };
    let _ = push_agent_leds(&mut stream, &injector, &mut last_led);
    loop {
        match read_frame(&mut stream) {
            Ok((op, payload)) => {
                if let Some(ev) = decode_input_event(op, &payload) {
                    let is_lock_key = matches!(
                        ev,
                        InputEvent::KeyTap { hid_code: 0x39 | 0x47 | 0x53, .. }
                    );
                    injector.inject(&ev);
                    if is_lock_key {
                        thread::sleep(Duration::from_millis(20));
                        if !push_agent_leds(&mut stream, &injector, &mut last_led) {
                            break;
                        }
                    }
                }
            }
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut =>
            {
                if !push_agent_leds(&mut stream, &injector, &mut last_led) {
                    break;
                }
            }
            Err(_) => break,
        }
    }
    injector.inject(&InputEvent::ReleaseAll);
}

// ── Windows Service Entry (--service / --install-service / --uninstall-service) ──

static mut SERVICE_STATUS_HANDLE_GLOBAL: SERVICE_STATUS_HANDLE = null_mut();
static SERVICE_RUNNING_FLAG: AtomicBool = AtomicBool::new(false);

pub fn run_windows_service() {
    let mut name_w = to_wide(SERVICE_NAME);
    let table = [
        SERVICE_TABLE_ENTRYW {
            lpServiceName: name_w.as_mut_ptr(),
            lpServiceProc: Some(service_main),
        },
        SERVICE_TABLE_ENTRYW {
            lpServiceName: null_mut(),
            lpServiceProc: None,
        },
    ];
    unsafe {
        StartServiceCtrlDispatcherW(table.as_ptr());
    }
}

unsafe extern "system" fn service_main(_argc: u32, _argv: *mut *mut u16) {
    let name_w = to_wide(SERVICE_NAME);
    SERVICE_STATUS_HANDLE_GLOBAL = RegisterServiceCtrlHandlerW(name_w.as_ptr(), service_ctrl_handler);
    if SERVICE_STATUS_HANDLE_GLOBAL.is_null() {
        return;
    }
    report_service_status(SERVICE_START_PENDING);
    SERVICE_RUNNING_FLAG.store(true, Ordering::SeqCst);

    let running = Arc::new(AtomicBool::new(true));
    let svc_tokens = service_tokens_path();
    if let Some(dir) = svc_tokens.parent() {
        harden_service_directory_acls(dir, &svc_tokens);
    }
    let auth = Arc::new(AuthStore::new(svc_tokens));
    let log = Arc::new(LogBuffer::new());
    log.push("Windows Service (LocalSystem) starting — full system access ready.");
    let backend = SessionAgentBackend::new(running.clone());
    let last_pin: Arc<Mutex<Option<(String, String)>>> = Arc::new(Mutex::new(None));
    let last_pin_cb = last_pin.clone();

    let server = match start_server(
        auth.clone(),
        backend,
        hostname(),
        "windows",
        log.clone(),
        Arc::new(move |notice| {
            if let ServerNotice::PairingPin { pin, client_name } = notice {
                *last_pin_cb.lock().unwrap() = Some((pin, client_name));
            }
        }),
    ) {
        Ok(h) => h,
        Err(_) => {
            report_service_status(SERVICE_STOPPED);
            return;
        }
    };

    // Local loopback status/PIN/logs bridge so the taskbar tray app reflects service state
    let running_ipc = running.clone();
    let auth_ipc = auth.clone();
    let log_ipc = log.clone();
    let pin_ipc = last_pin.clone();
    let connected_ref = Arc::new(Mutex::new(server));
    let srv_ipc = connected_ref.clone();
    let _ = thread::Builder::new().name("tvp-status-ipc".into()).spawn(move || {
        if let Ok(l) = TcpListener::bind(("127.0.0.1", STATUS_IPC_PORT)) {
            let _ = l.set_nonblocking(true);
            while running_ipc.load(Ordering::Relaxed) {
                match l.accept() {
                    Ok((mut s, _)) => {
                        let _ = s.set_read_timeout(Some(Duration::from_millis(500)));
                        let mut line = String::new();
                        if let Ok(cloned) = s.try_clone() {
                            let mut br = BufReader::new(cloned.take(128));
                            let _ = br.read_line(&mut line);
                        }
                        match line.trim() {
                            "CLEAR" => {
                                auth_ipc.clear_tokens();
                log_ipc.push("Cleared all paired devices.");
                                let _ = writeln!(s, "OK");
                            }
                            "CLEAR_LOGS" => {
                                log_ipc.clear();
                                let _ = writeln!(s, "OK");
                            }
                            "VERSION" => {
                                let _ = writeln!(s, "VERSION|{}", updater::CURRENT_VERSION);
                            }
                            "LOGS" => {
                                for entry in log_ipc.lines() {
                                    let _ = writeln!(s, "{}", entry);
                                }
                                let _ = writeln!(s, "__END_LOGS__");
                            }
                            _ => {
                                let conn = srv_ipc.lock().unwrap().connected_name().unwrap_or_default();
                                let pin = auth_ipc.active_pin().unwrap_or_default();
                                let pin_who = pin_ipc
                                    .lock()
                                    .unwrap()
                                    .as_ref()
                                    .filter(|(p, _)| *p == pin && !pin.is_empty())
                                    .map(|(_, c)| c.clone())
                                    .unwrap_or_default();
                                let _ = writeln!(
                                    s,
                                    "STATUS|{}|{}|{}|{}",
                                    conn,
                                    pin,
                                    pin_who,
                                    auth_ipc.paired_count()
                                );
                            }
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(100));
                    }
                    Err(_) => thread::sleep(Duration::from_millis(200)),
                }
            }
        }
    });

    report_service_status(SERVICE_RUNNING);

    while SERVICE_RUNNING_FLAG.load(Ordering::Relaxed) {
        thread::sleep(Duration::from_millis(250));
    }

    report_service_status(SERVICE_STOP_PENDING);
    running.store(false, Ordering::SeqCst);
    connected_ref.lock().unwrap().stop();
    thread::sleep(Duration::from_millis(300));
    report_service_status(SERVICE_STOPPED);
}

unsafe extern "system" fn service_ctrl_handler(ctrl: u32) {
    if ctrl == SERVICE_CONTROL_STOP || ctrl == SERVICE_CONTROL_SHUTDOWN {
        SERVICE_RUNNING_FLAG.store(false, Ordering::SeqCst);
    }
}

unsafe fn report_service_status(state: u32) {
    if SERVICE_STATUS_HANDLE_GLOBAL.is_null() {
        return;
    }
    let st = SERVICE_STATUS {
        dwServiceType: SERVICE_WIN32_OWN_PROCESS,
        dwCurrentState: state,
        dwControlsAccepted: if state == SERVICE_RUNNING {
            SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN
        } else {
            0
        },
        dwWin32ExitCode: 0,
        dwServiceSpecificExitCode: 0,
        dwCheckPoint: 0,
        dwWaitHint: 0,
    };
    SetServiceStatus(SERVICE_STATUS_HANDLE_GLOBAL, &st);
}

pub fn install_windows_service(user_tokens: Option<PathBuf>) -> Result<(), String> {
    let cur_exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let target_dir = service_tokens_path().parent().unwrap().to_path_buf();
    std::fs::create_dir_all(&target_dir).map_err(|e| e.to_string())?;
    let target_exe = target_dir.join("tvpower-server.exe");

    // Merge any paired user tokens into service token store so phones don't need to re-pair
    let user_tok = user_tokens.unwrap_or_else(user_tokens_path);
    let svc_tok = service_tokens_path();
    if user_tok.exists() {
        let svc_auth = AuthStore::new(svc_tok.clone());
        svc_auth.merge_from_file(&user_tok);
    }

    // Stop any running instance of service and wait for it to reach SERVICE_STOPPED
    let _ = uninstall_windows_service_quiet();
    if cur_exe != target_exe {
        replace_exe_safe(&cur_exe, &target_exe)?;
    }

    // Lock down C:\ProgramData\TVPowerServer ACLs so standard users cannot modify the
    // LocalSystem binary or read/modify service auth tokens.
    harden_service_directory_acls(&target_dir, &svc_tok);

    // Open Windows Firewall ports (and clear any auto-generated Windows Block rules)
    let _ = fix_windows_firewall();

    let bin_cmd = format!("\"{}\" --service", target_exe.display());
    let name_w = to_wide(SERVICE_NAME);
    let disp_w = to_wide(SERVICE_DISPLAY);
    let bin_w = to_wide(&bin_cmd);

    unsafe {
        let scm = OpenSCManagerW(null(), null(), SC_MANAGER_ALL_ACCESS);
        if scm.is_null() {
            return Err("Administrator permission required to install Windows Service.".into());
        }
        // Retry CreateServiceW briefly in case SCM is still finishing deleting the old service entry
        let mut svc: SC_HANDLE = null_mut();
        for _ in 0..10 {
            svc = CreateServiceW(
                scm,
                name_w.as_ptr(),
                disp_w.as_ptr(),
                SERVICE_ALL_ACCESS,
                SERVICE_WIN32_OWN_PROCESS,
                SERVICE_AUTO_START,
                SERVICE_ERROR_NORMAL,
                bin_w.as_ptr(),
                null(),
                null_mut(),
                null(),
                null(), // LocalSystem
                null(),
            );
            if !svc.is_null() {
                break;
            }
            thread::sleep(Duration::from_millis(250));
        }
        if svc.is_null() {
            CloseServiceHandle(scm);
            return Err("Could not register TVPowerPcService.".into());
        }
        let started = StartServiceW(svc, 0, null());
        CloseServiceHandle(svc);
        CloseServiceHandle(scm);
        if started == 0 {
            return Err("Service installed, but failed to start immediately.".into());
        }
    }
    // Ensure the taskbar tray companion starts automatically on Windows login
    set_machine_tray_autostart(Some(&target_exe));
    Ok(())
}

/// Safely replaces a Windows executable even if another process (e.g. tray companion or
/// exiting input-agent) still holds a read/execute lock on `dst`: Windows allows renaming
/// a running `.exe` out of the way before copying the new binary into place.
fn replace_exe_safe(src: &PathBuf, dst: &PathBuf) -> Result<(), String> {
    if let Some(dir) = dst.parent() {
        // Best-effort cleanup of stale .old binaries from prior updates
        if let Ok(entries) = std::fs::read_dir(dir) {
            for e in entries.flatten() {
                let p = e.path();
                if p.extension().and_then(|s| s.to_str()) == Some("old") {
                    let _ = std::fs::remove_file(p);
                }
            }
        }
    }

    if dst.exists() {
        // Fast path: try direct overwrite first
        if std::fs::copy(src, dst).is_ok() {
            return Ok(());
        }
        // Locked by another process (os error 32): rename live binary out of the way, then copy
        let backup = dst.with_file_name(format!("tvpower-server.{}.old", std::process::id()));
        let _ = std::fs::remove_file(&backup);
        std::fs::rename(dst, &backup)
            .map_err(|e| format!("Could not move previous binary aside: {}", e))?;
        if let Err(e) = std::fs::copy(src, dst) {
            let _ = std::fs::rename(&backup, dst);
            return Err(format!("Copy failed: {}", e));
        }
        // Best-effort delete if lock already released; otherwise cleaned up on next update
        let _ = std::fs::remove_file(&backup);
        return Ok(());
    }

    std::fs::copy(src, dst).map_err(|e| format!("Copy failed: {}", e))?;
    Ok(())
}

/// Opens `TVPowerPcService` via SCM with the requested access masks, passes the handle to `f`,
/// and guarantees both handles are closed.
unsafe fn with_service_handle<T>(
    scm_access: u32,
    svc_access: u32,
    f: impl FnOnce(SC_HANDLE) -> T,
) -> Result<Option<T>, String> {
    let scm = OpenSCManagerW(null(), null(), scm_access);
    if scm.is_null() {
        return Err("Administrator permission required.".into());
    }
    let name_w = to_wide(SERVICE_NAME);
    let svc = OpenServiceW(scm, name_w.as_ptr(), svc_access);
    let result = if !svc.is_null() {
        let out = f(svc);
        CloseServiceHandle(svc);
        Some(out)
    } else {
        None
    };
    CloseServiceHandle(scm);
    Ok(result)
}

fn uninstall_windows_service_quiet() -> Result<(), String> {
    unsafe {
        with_service_handle(SC_MANAGER_ALL_ACCESS, SERVICE_ALL_ACCESS, |svc| {
            let mut st: SERVICE_STATUS = core::mem::zeroed();
            ControlService(svc, SERVICE_CONTROL_STOP, &mut st);
            for _ in 0..33 {
                if QueryServiceStatus(svc, &mut st) == 0 || st.dwCurrentState == SERVICE_STOPPED {
                    break;
                }
                thread::sleep(Duration::from_millis(150));
            }
            DeleteService(svc);
            thread::sleep(Duration::from_millis(250));
        })?;
    }
    Ok(())
}

pub fn uninstall_windows_service(user_tokens: Option<PathBuf>) -> Result<(), String> {
    // Copy paired tokens from the ACL-hardened service store back into the user's token file
    // while we still hold Administrator privileges, so User Mode works immediately without re-pairing.
    let svc_tok = service_tokens_path();
    let user_tok = user_tokens.unwrap_or_else(user_tokens_path);
    if svc_tok.exists() {
        let user_auth = AuthStore::new(user_tok);
        user_auth.merge_from_file(&svc_tok);
    }
    uninstall_windows_service_quiet()?;
    set_run_reg_value(HKEY_LOCAL_MACHINE, "TVPowerServerTray", None);
    // Clean up ProgramData copy if we aren't currently executing from it
    if let (Ok(cur), Some(dir)) = (std::env::current_exe(), service_tokens_path().parent()) {
        let copied = dir.join("tvpower-server.exe");
        if cur != copied {
            let _ = std::fs::remove_file(copied);
        }
    }
    Ok(())
}

fn set_machine_tray_autostart(exe_path: Option<&PathBuf>) {
    set_run_reg_value(HKEY_LOCAL_MACHINE, "TVPowerServerTray", exe_path);
}

const FIREWALL_RULES: [(&str, &str, &str); 3] = [
    ("TV Power PC Discovery", "UDP", "47890"),
    ("TV Power PC Control", "TCP", "47891"),
    ("TV Power PC Motion", "UDP", "47892"),
];

fn run_netsh(args: &[&str]) -> std::io::Result<std::process::Output> {
    Command::new("netsh")
        .creation_flags(CREATE_NO_WINDOW)
        .args(args)
        .output()
}

/// Removes any auto-generated Windows Firewall Block rules for tvpower-server.exe and adds
/// clean inbound Allow rules for Private/Domain networks.
pub fn fix_windows_firewall() -> Result<(), String> {
    for name in ["tvpower-server.exe", "TV Power PC Discovery", "TV Power PC Control", "TV Power PC Motion"] {
        let _ = run_netsh(&["advfirewall", "firewall", "delete", "rule", &format!("name={}", name)]);
    }
    if let Ok(cur_exe) = std::env::current_exe() {
        let _ = run_netsh(&[
            "advfirewall",
            "firewall",
            "delete",
            "rule",
            "name=all",
            &format!("program={}", cur_exe.display()),
        ]);
    }
    let mut failed = false;
    for (name, proto, port) in FIREWALL_RULES {
        let ok = run_netsh(&[
            "advfirewall", "firewall", "add", "rule",
            &format!("name={}", name),
            "dir=in", "action=allow",
            &format!("protocol={}", proto),
            &format!("localport={}", port),
            "profile=private,domain",
        ])
        .map(|o| o.status.success())
        .unwrap_or(false);
        if !ok {
            failed = true;
        }
    }
    if failed {
        Err("Administrator permission required to update Windows Firewall rules.".into())
    } else {
        Ok(())
    }
}

/// Removes all TV Power Windows Firewall rules (Discovery, Control, Motion, and exe rules).
pub fn remove_windows_firewall() -> Result<(), String> {
    let mut any_ok = false;
    let mut any_access_denied = false;
    for name in ["TV Power PC Discovery", "TV Power PC Control", "TV Power PC Motion", "tvpower-server.exe"] {
        if let Ok(o) = run_netsh(&["advfirewall", "firewall", "delete", "rule", &format!("name={}", name)]) {
            let txt = String::from_utf8_lossy(&o.stdout);
            if o.status.success() {
                any_ok = true;
            } else if txt.contains("elevation") || txt.contains("Administrator") || txt.contains("Access is denied") {
                any_access_denied = true;
            }
        }
    }
    if any_access_denied && !any_ok {
        Err("Administrator permission required to remove Windows Firewall rules.".into())
    } else {
        Ok(())
    }
}

/// Non-admin check: returns true if any TV Power allow rule is currently present in Windows Firewall.
fn has_tvpower_firewall_rules() -> bool {
    FIREWALL_RULES.iter().any(|(name, _, _)| {
        run_netsh(&["advfirewall", "firewall", "show", "rule", &format!("name={}", name)])
            .map(|o| o.status.success())
            .unwrap_or(false)
    })
}

/// Non-admin check: detects whether Windows Defender Firewall has a Block rule for tvpower-server.exe.
fn is_firewall_blocking_exe() -> bool {
    let has_block = |out: &std::process::Output| {
        String::from_utf8_lossy(&out.stdout).lines().any(|l| {
            let trimmed = l.trim();
            trimmed.starts_with("Action:") && trimmed.contains("Block")
        })
    };
    if let Ok(out) = run_netsh(&["advfirewall", "firewall", "show", "rule", "name=tvpower-server.exe"]) {
        if has_block(&out) {
            return true;
        }
    }
    if let Ok(cur_exe) = std::env::current_exe() {
        if let Ok(out) = run_netsh(&[
            "advfirewall",
            "firewall",
            "show",
            "rule",
            "name=all",
            &format!("program={}", cur_exe.display()),
        ]) {
            if has_block(&out) {
                return true;
            }
        }
    }
    false
}

fn is_service_installed() -> bool {
    unsafe { with_service_handle(0x0001, SERVICE_QUERY_STATUS, |_| true) }
        .ok()
        .flatten()
        .unwrap_or(false)
}

fn is_service_running() -> bool {
    unsafe {
        with_service_handle(0x0001, SERVICE_QUERY_STATUS, |svc| {
            let mut st: SERVICE_STATUS = core::mem::zeroed();
            QueryServiceStatus(svc, &mut st) != 0
                && (st.dwCurrentState == SERVICE_RUNNING || st.dwCurrentState == SERVICE_START_PENDING)
        })
    }
    .ok()
    .flatten()
    .unwrap_or(false)
}

fn query_service_ipc(cmd: &str) -> Option<String> {
    let addr = std::net::SocketAddr::from(([127, 0, 0, 1], STATUS_IPC_PORT));
    let mut s = TcpStream::connect_timeout(&addr, Duration::from_millis(120)).ok()?;
    let _ = s.set_read_timeout(Some(Duration::from_millis(250)));
    writeln!(s, "{}", cmd).ok()?;
    let mut line = String::new();
    BufReader::new(s).read_line(&mut line).ok()?;
    Some(line.trim().to_string())
}

fn query_service_version() -> Option<String> {
    let reply = query_service_ipc("VERSION")?;
    reply.strip_prefix("VERSION|").map(|v| v.trim().to_string())
}

fn query_service_logs() -> Option<String> {
    let addr = std::net::SocketAddr::from(([127, 0, 0, 1], STATUS_IPC_PORT));
    let mut s = TcpStream::connect_timeout(&addr, Duration::from_millis(150)).ok()?;
    let _ = s.set_read_timeout(Some(Duration::from_millis(500)));
    writeln!(s, "LOGS").ok()?;
    let mut br = BufReader::new(s);
    let mut lines = Vec::new();
    let mut buf = String::new();
    loop {
        buf.clear();
        if br.read_line(&mut buf).ok()? == 0 {
            break;
        }
        let trimmed = buf.trim_end_matches(&['\r', '\n'][..]);
        if trimmed == "__END_LOGS__" {
            break;
        }
        lines.push(trimmed.to_string());
    }
    if lines.is_empty() {
        Some("(No connection events logged yet)".to_string())
    } else {
        Some(lines.join("\r\n"))
    }
}

pub fn start_windows_service() -> Result<(), String> {
    match unsafe { with_service_handle(SC_MANAGER_ALL_ACCESS, SERVICE_ALL_ACCESS, |svc| StartServiceW(svc, 0, null()) != 0) }? {
        Some(true) => Ok(()),
        Some(false) => Err("Could not start TVPowerPcService.".into()),
        None => Err("TVPowerPcService is not installed.".into()),
    }
}

pub fn stop_windows_service() -> Result<(), String> {
    match unsafe {
        with_service_handle(SC_MANAGER_ALL_ACCESS, SERVICE_ALL_ACCESS, |svc| {
            let mut st: SERVICE_STATUS = core::mem::zeroed();
            ControlService(svc, SERVICE_CONTROL_STOP, &mut st) != 0
        })
    }? {
        Some(true) => Ok(()),
        Some(false) => Err("Could not stop TVPowerPcService.".into()),
        None => Err("TVPowerPcService is not installed.".into()),
    }
}

// ── Auto-Start Registry Helpers (HKCU & HKLM) ────────────────────────────────

const RUN_SUBKEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
const RUN_VALUE: &str = "TVPowerServer";

fn set_run_reg_value(root: HKEY, val_name: &str, exe_path: Option<&PathBuf>) {
    let sub_w = to_wide(RUN_SUBKEY);
    let val_w = to_wide(val_name);
    unsafe {
        let mut hkey: HKEY = null_mut();
        if RegOpenKeyExW(root, sub_w.as_ptr(), 0, KEY_SET_VALUE, &mut hkey) != 0 {
            return;
        }
        if let Some(p) = exe_path {
            let cmd = format!("\"{}\"", p.display());
            let cmd_w = to_wide(&cmd);
            RegSetValueExW(hkey, val_w.as_ptr(), 0, REG_SZ, cmd_w.as_ptr() as *const u8, (cmd_w.len() * 2) as u32);
        } else {
            RegDeleteValueW(hkey, val_w.as_ptr());
        }
        RegCloseKey(hkey);
    }
}

fn is_autostart_enabled() -> bool {
    let sub_w = to_wide(RUN_SUBKEY);
    let val_w = to_wide(RUN_VALUE);
    unsafe {
        let mut hkey: HKEY = null_mut();
        if RegOpenKeyExW(HKEY_CURRENT_USER, sub_w.as_ptr(), 0, KEY_QUERY_VALUE, &mut hkey) != 0 {
            return false;
        }
        let mut sz: u32 = 0;
        let exists = RegQueryValueExW(hkey, val_w.as_ptr(), null_mut(), null_mut(), null_mut(), &mut sz) == 0;
        RegCloseKey(hkey);
        exists
    }
}

fn set_autostart(enable: bool) {
    let exe = if enable { std::env::current_exe().ok() } else { None };
    set_run_reg_value(HKEY_CURRENT_USER, RUN_VALUE, exe.as_ref());
}

fn read_reg_string(root: HKEY, subkey: &str, val_name: &str) -> Option<String> {
    let sub_w = to_wide(subkey);
    let val_w = to_wide(val_name);
    unsafe {
        let mut hkey: HKEY = null_mut();
        if RegOpenKeyExW(root, sub_w.as_ptr(), 0, KEY_QUERY_VALUE, &mut hkey) != 0 {
            return None;
        }
        let mut sz: u32 = 0;
        let mut ty: u32 = 0;
        let rc = RegQueryValueExW(hkey, val_w.as_ptr(), null_mut(), &mut ty, null_mut(), &mut sz);
        if rc != 0 || sz == 0 || sz > 4096 {
            RegCloseKey(hkey);
            return None;
        }
        let mut buf = vec![0u16; ((sz as usize) + 1) / 2];
        let rc2 = RegQueryValueExW(
            hkey,
            val_w.as_ptr(),
            null_mut(),
            &mut ty,
            buf.as_mut_ptr() as *mut u8,
            &mut sz,
        );
        RegCloseKey(hkey);
        if rc2 != 0 {
            return None;
        }
        let end = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
        let s = String::from_utf16_lossy(&buf[..end]).trim().to_string();
        if s.is_empty() { None } else { Some(s) }
    }
}

/// Queries Windows Registry for Steam installation paths (works in both User Mode and LocalSystem Service).
pub fn steam_registry_paths() -> Vec<PathBuf> {
    let queries = [
        (HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Valve\Steam", "InstallPath"),
        (HKEY_LOCAL_MACHINE, r"SOFTWARE\Valve\Steam", "InstallPath"),
        (HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamPath"),
        (HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamExe"),
    ];
    let mut out = Vec::new();
    for (root, subkey, val) in queries {
        if let Some(raw) = read_reg_string(root, subkey, val) {
            let normalized = raw.replace('/', "\\");
            let pb = PathBuf::from(&normalized);
            let dir = if pb.is_file() {
                pb.parent().map(PathBuf::from).unwrap_or(pb)
            } else {
                pb
            };
            if dir.exists() && !out.contains(&dir) {
                out.push(dir);
            }
        }
    }
    out
}

fn enum_reg_subkeys(root: HKEY, subkey: &str) -> Vec<String> {
    let mut out = Vec::new();
    let sub_w = to_wide(subkey);
    unsafe {
        let mut hkey: HKEY = null_mut();
        let open_rc = if subkey.is_empty() {
            hkey = root;
            0
        } else {
            RegOpenKeyExW(root, sub_w.as_ptr(), 0, KEY_ENUMERATE_SUB_KEYS, &mut hkey)
        };
        if open_rc != 0 {
            return out;
        }
        let mut idx: u32 = 0;
        let mut buf = [0u16; 512];
        loop {
            let mut len = buf.len() as u32;
            let rc = RegEnumKeyExW(
                hkey,
                idx,
                buf.as_mut_ptr(),
                &mut len,
                null_mut(),
                null_mut(),
                null_mut(),
                null_mut(),
            );
            if rc != 0 {
                break;
            }
            let name = String::from_utf16_lossy(&buf[..len as usize]);
            if !name.is_empty() {
                out.push(name);
            }
            idx += 1;
            if idx > 4096 {
                break;
            }
        }
        if !subkey.is_empty() {
            RegCloseKey(hkey);
        }
    }
    out
}

fn is_interactive_user_sid(sid: &str) -> bool {
    let up = sid.to_ascii_uppercase();
    up != ".DEFAULT"
        && !up.ends_with("_CLASSES")
        && up != "S-1-5-18"
        && up != "S-1-5-19"
        && up != "S-1-5-20"
}

/// Enumerates installed Microsoft Store / MSIX / UWP packages (`(package_full_name, package_root_folder)`)
/// from the current user's hive AND loaded user hives under `HKEY_USERS` (so LocalSystem Service
/// mode discovers every logged-in user's Store apps such as Spotify, WhatsApp, Netflix, Xbox, etc.).
pub fn enumerate_store_app_packages() -> Vec<(String, PathBuf)> {
    const REPO_SUBKEY: &str =
        r"Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages";
    let mut results = Vec::new();
    let mut seen = std::collections::HashSet::new();

    let mut scan_root = |root: HKEY, prefix: &str| {
        let repo_path = if prefix.is_empty() {
            REPO_SUBKEY.to_string()
        } else {
            format!(r"{}\{}", prefix, REPO_SUBKEY)
        };
        for pkg_name in enum_reg_subkeys(root, &repo_path) {
            let key_low = pkg_name.to_ascii_lowercase();
            if seen.contains(&key_low) {
                continue;
            }
            let full_sub = format!(r"{}\{}", repo_path, pkg_name);
            if let Some(root_dir) = read_reg_string(root, &full_sub, "PackageRootFolder") {
                let pb = PathBuf::from(&root_dir);
                if pb.exists() && seen.insert(key_low) {
                    results.push((pkg_name, pb));
                }
            }
        }
    };

    scan_root(HKEY_CURRENT_USER, "");
    for sid in enum_reg_subkeys(HKEY_USERS, "") {
        if is_interactive_user_sid(&sid) {
            scan_root(HKEY_USERS, &sid);
        }
    }

    results
}

/// Resolves a Windows PRI / indirect resource string (e.g. `@{PkgFullName?ms-resource://...}`)
/// into its localized display name via `shlwapi!SHLoadIndirectString`.
pub fn resolve_indirect_string(indirect: &str) -> Option<String> {
    let src_w = to_wide(indirect);
    let mut out = [0u16; 256];
    let hr = unsafe {
        SHLoadIndirectString(src_w.as_ptr(), out.as_mut_ptr(), out.len() as u32, null_mut())
    };
    if hr != 0 {
        return None;
    }
    let end = out.iter().position(|&c| c == 0).unwrap_or(out.len());
    let s = String::from_utf16_lossy(&out[..end]).trim().to_string();
    if s.is_empty() { None } else { Some(s) }
}

/// Reads `<PkgFullName>\<AppId>\Capabilities\ApplicationName` if registered in AppModel.
pub fn read_store_app_capability_name(pkg_full_name: &str, app_id: &str) -> Option<String> {
    const REPO_SUBKEY: &str =
        r"Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages";
    let rel = format!(r"{}\{}\{}\Capabilities", REPO_SUBKEY, pkg_full_name, app_id);
    if let Some(n) = read_reg_string(HKEY_CURRENT_USER, &rel, "ApplicationName") {
        if !n.starts_with("@{") && !n.starts_with("ms-resource:") {
            return Some(n);
        }
    }
    for sid in enum_reg_subkeys(HKEY_USERS, "") {
        if !is_interactive_user_sid(&sid) {
            continue;
        }
        let full = format!(r"{}\{}", sid, rel);
        if let Some(n) = read_reg_string(HKEY_USERS, &full, "ApplicationName") {
            if !n.starts_with("@{") && !n.starts_with("ms-resource:") {
                return Some(n);
            }
        }
    }
    None
}

fn run_elevated_self(arg: &str) {
    if let Ok(exe) = std::env::current_exe() {
        let verb = to_wide("runas");
        let file = to_wide(&exe.display().to_string());
        let params = to_wide(arg);
        unsafe {
            ShellExecuteW(null_mut(), verb.as_ptr(), file.as_ptr(), params.as_ptr(), null(), SW_HIDE);
        }
    }
}

// ── Native Win32 Taskbar Tray Icon, Persistent PIN Dialog & Log Viewer ───────

#[derive(Clone, Copy, PartialEq, Eq)]
enum IconBadge {
    Running,
    Stopped,
    Blocked,
}

struct TrayAppState {
    hwnd: HWND,
    icon_running: HICON,
    icon_stopped: HICON,
    icon_blocked: HICON,
    auth: Arc<AuthStore>,
    log: Arc<LogBuffer>,
    local_server: Option<ServerHandle>,
    service_mode: bool,
    user_stopped: bool,
    connected_name: String,
    active_pin: String,
    active_pin_who: String,
    lan_ip: String,
    pin_hwnd: HWND,
    log_hwnd: HWND,
    log_edit_hwnd: HWND,
    log_last_text: String,
}

static TRAY_STATE: Mutex<Option<TrayAppState>> = Mutex::new(None);
unsafe impl Send for TrayAppState {}

pub fn show_info_box(title: &str, text: &str) {
    msg_box(title, text, 0x0000_0040 | 0x0001_0000);
}

fn spawn_local_server(
    hwnd_raw: usize,
    auth: Arc<AuthStore>,
    log: Arc<LogBuffer>,
) -> std::io::Result<ServerHandle> {
    let backend = Arc::new(WinDirectInjector::new(false));
    start_server(
        auth,
        backend,
        hostname(),
        "windows",
        log,
        Arc::new(move |notice| {
            let mut guard = TRAY_STATE.lock().unwrap();
            if let Some(ref mut st) = *guard {
                match notice {
                    ServerNotice::PairingPin { pin, client_name } => {
                        st.active_pin = pin;
                        st.active_pin_who = client_name;
                        unsafe {
                            PostMessageW(hwnd_raw as HWND, WM_NOTIFY_PIN, 0, 0);
                        }
                    }
                    ServerNotice::ClientConnected { client_name } => {
                        st.connected_name = client_name;
                        st.active_pin.clear();
                        unsafe {
                            PostMessageW(hwnd_raw as HWND, WM_CLIENT_CONNECTED, 0, 0);
                        }
                    }
                    ServerNotice::ClientDisconnected => {
                        st.connected_name.clear();
                    }
                }
            }
        }),
    )
}

fn refresh_tray_visuals(modify: bool) {
    let info = {
        let guard = TRAY_STATE.lock().unwrap();
        guard.as_ref().map(|st| {
            let fw_blocked = is_firewall_blocking_exe();
            let running = if st.service_mode {
                query_service_ipc("STATUS").is_some()
            } else {
                st.local_server.is_some()
            };
            let icon = if fw_blocked {
                st.icon_blocked
            } else if running {
                st.icon_running
            } else {
                st.icon_stopped
            };
            let tip = if fw_blocked {
                format!("TV Power Server (Firewall Blocked!) · {}", st.lan_ip)
            } else if !running {
                format!("TV Power Server (Stopped) · {}", st.lan_ip)
            } else if !st.connected_name.is_empty() {
                format!("TV Power Server · Connected: {}", st.connected_name)
            } else if st.service_mode {
                format!("TV Power Server (Service: Full System Access) · {}", st.lan_ip)
            } else {
                format!("TV Power Server · {}", st.lan_ip)
            };
            (st.hwnd, icon, tip, fw_blocked)
        })
    };
    if let Some((hwnd, icon, tip, fw_blocked)) = info {
        if !modify && fw_blocked {
            add_or_update_tray_icon(
                hwnd,
                icon,
                &tip,
                Some((
                    "Windows Firewall Blocking TV Power",
                    "Click this tray icon → Fix Windows Firewall so your phone can connect.",
                )),
                false,
            );
        } else {
            add_or_update_tray_icon(hwnd, icon, &tip, None, modify);
        }
    }
}

pub fn run_tray_app() {
    let class_name = to_wide("TVPowerTrayWindow");
    // Avoid spawning a duplicate tray icon if one is already running — but if an older
    // Windows Service is installed, offer to upgrade it in-place to this binary's version.
    unsafe {
        if !FindWindowW(class_name.as_ptr(), null()).is_null() {
            if is_service_installed() {
                let svc_ver = query_service_version();
                if svc_ver.as_deref() != Some(updater::CURRENT_VERSION) {
                    let current_desc = svc_ver.as_deref().unwrap_or("an older version (<= 2.1.7)");
                    let msg = format!(
                        "The installed TV Power Windows Service is running {}.\n\n\
                         Update the Windows Service to v{} now?\n\n\
                         This replaces C:\\ProgramData\\TVPowerServer\\tvpower-server.exe and restarts the service (paired devices stay connected).",
                        current_desc,
                        updater::CURRENT_VERSION
                    );
                    if ask_yes_no_box("TV Power PC Server — Update Windows Service", &msg) {
                        run_elevated_self("--install-service --quiet");
                    }
                }
            } else {
                show_info_box(
                    "TV Power PC Server Already Running",
                    &format!(
                        "Another TV Power PC Server instance is already running in the system tray.\n\n\
                         Right-click the existing tray icon and click Exit, then launch v{} again.",
                        updater::CURRENT_VERSION
                    ),
                );
            }
            return;
        }
    }

    let service_installed = is_service_installed();
    let service_active = service_installed || query_service_ipc("STATUS").is_some();
    let lan_ip = local_lan_ip();

    let hinst = unsafe { GetModuleHandleW(null()) };
    unsafe {
        register_window_class(hinst, "TVPowerTrayWindow", 0, tray_wnd_proc, null_mut());
        register_window_class(hinst, PIN_WND_CLASS, 0x0003, pin_wnd_proc, null_mut());
        register_window_class(hinst, LOG_WND_CLASS, 0x0003, log_wnd_proc, CreateSolidBrush(0x001E_1E1E));
    }

    let hwnd = unsafe {
        CreateWindowExW(
            0,
            class_name.as_ptr(),
            to_wide("TV Power PC Server").as_ptr(),
            0,
            0,
            0,
            0,
            0,
            null_mut(),
            null_mut(),
            hinst,
            null_mut(),
        )
    };
    if hwnd.is_null() {
        return;
    }

    let icon_running = create_tray_icon(IconBadge::Running);
    let icon_stopped = create_tray_icon(IconBadge::Stopped);
    let icon_blocked = create_tray_icon(IconBadge::Blocked);
    let auth = Arc::new(AuthStore::new(user_tokens_path()));
    auth.merge_from_file(&service_tokens_path());
    let log = Arc::new(LogBuffer::new());
    if is_firewall_blocking_exe() {
        log.push("WARNING: Windows Firewall currently has a Block rule for tvpower-server.exe.");
    }

    let local_server = if service_active {
        log.push("Attached to TVPowerPcService (Login Screen & UAC mode).");
        None
    } else {
        match spawn_local_server(hwnd as usize, auth.clone(), log.clone()) {
            Ok(handle) => {
                if !has_tvpower_firewall_rules() {
                    log.push("Note: No TV Power firewall allow rule found yet — if your phone cannot connect, right-click the tray icon and choose 'Allow Through Windows Firewall'.");
                }
                Some(handle)
            }
            Err(e) => {
                show_info_box(
                    "TV Power PC Server — Could Not Start",
                    &format!(
                        "TV Power PC Server could not bind TCP port 47891 / UDP port 47892:\n{}\n\n\
                         Another instance or service may still be using those ports.",
                        e
                    ),
                );
                unsafe {
                    DestroyIcon(icon_running);
                    DestroyIcon(icon_stopped);
                    DestroyIcon(icon_blocked);
                    DestroyWindow(hwnd);
                }
                return;
            }
        }
    };

    *TRAY_STATE.lock().unwrap() = Some(TrayAppState {
        hwnd,
        icon_running,
        icon_stopped,
        icon_blocked,
        auth,
        log,
        local_server,
        service_mode: service_active,
        user_stopped: false,
        connected_name: String::new(),
        active_pin: String::new(),
        active_pin_who: String::new(),
        lan_ip,
        pin_hwnd: null_mut(),
        log_hwnd: null_mut(),
        log_edit_hwnd: null_mut(),
        log_last_text: String::new(),
    });

    refresh_tray_visuals(false);
    if service_active {
        let hwnd_raw = hwnd as usize;
        let _ = thread::spawn(move || {
            thread::sleep(Duration::from_millis(900));
            let svc_ver = query_service_version();
            if is_service_installed() && svc_ver.as_deref() != Some(updater::CURRENT_VERSION) {
                let current_desc = svc_ver.as_deref().unwrap_or("an older version (<= 2.1.7)");
                let msg = format!(
                    "The installed TV Power Windows Service is running {}.\n\n\
                     Update the Windows Service to v{} now so your phone can use the latest PC features?",
                    current_desc,
                    updater::CURRENT_VERSION
                );
                if ask_yes_no_box("TV Power PC Server — Update Windows Service", &msg) {
                    install_service_keeping_tray(hwnd_raw);
                }
            }
        });
    } else {
        maybe_prompt_first_run_service(hwnd as usize, service_active);
    }

    // Lightweight background poller keeps PIN dialog, status & tray badge synced in Service Mode
    // (including seamless runtime switches between User Mode and Service Mode).
    {
        let hwnd_raw = hwnd as usize;
        let _ = thread::Builder::new().name("tvp-tray-poll".into()).spawn(move || {
            let mut last_notified_pin = String::new();
            let mut was_connected = false;
            let mut was_svc_running = false;
            loop {
                thread::sleep(Duration::from_millis(500));
                let in_svc_mode = {
                    let guard = TRAY_STATE.lock().unwrap();
                    let Some(ref st) = *guard else { break };
                    st.service_mode
                };
                if !in_svc_mode {
                    was_svc_running = false;
                    was_connected = false;
                    last_notified_pin.clear();
                    continue;
                }
                if let Some(resp) = query_service_ipc("STATUS") {
                    if !was_svc_running {
                        was_svc_running = true;
                        unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                    }
                    let parts: Vec<&str> = resp.split('|').collect();
                    if parts.len() >= 4 && parts[0] == "STATUS" {
                        let conn = parts[1].to_string();
                        let pin = parts[2].to_string();
                        let who = parts[3].to_string();
                        let mut notify_pin = false;
                        let mut notify_connected = false;
                        {
                            let mut guard = TRAY_STATE.lock().unwrap();
                            let Some(ref mut st) = *guard else { break };
                            st.connected_name = conn.clone();
                            st.active_pin = pin.clone();
                            st.active_pin_who = who;
                            if !pin.is_empty() && pin != last_notified_pin {
                                last_notified_pin = pin;
                                notify_pin = true;
                            }
                            if !conn.is_empty() && !was_connected {
                                was_connected = true;
                                notify_connected = true;
                            } else if conn.is_empty() && was_connected {
                                was_connected = false;
                                unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                            }
                        }
                        if notify_pin {
                            unsafe { PostMessageW(hwnd_raw as HWND, WM_NOTIFY_PIN, 0, 0); }
                        }
                        if notify_connected {
                            unsafe { PostMessageW(hwnd_raw as HWND, WM_CLIENT_CONNECTED, 0, 0); }
                        }
                    }
                } else {
                    if was_svc_running {
                        was_svc_running = false;
                        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap() {
                            st.connected_name.clear();
                        }
                        unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                    }
                    // Self-heal if the Windows Service was uninstalled while tray stayed alive
                    if !is_service_installed() {
                        resume_user_mode_after_service_removal(hwnd_raw);
                    }
                }
            }
        });
    }

    unsafe {
        let mut msg: MSG = core::mem::zeroed();
        while GetMessageW(&mut msg, null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    if let Some(st) = TRAY_STATE.lock().unwrap().take() {
        if !st.pin_hwnd.is_null() {
            unsafe { DestroyWindow(st.pin_hwnd); }
        }
        if !st.log_hwnd.is_null() {
            unsafe { DestroyWindow(st.log_hwnd); }
        }
        remove_tray_icon(st.hwnd);
        if let Some(srv) = st.local_server {
            srv.stop();
        }
        unsafe {
            DestroyIcon(st.icon_running);
            DestroyIcon(st.icon_stopped);
            DestroyIcon(st.icon_blocked);
        }
    }
}

unsafe extern "system" fn tray_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wParam: WPARAM,
    lParam: LPARAM,
) -> LRESULT {
    match msg {
        WM_TRAYICON => {
            let ev = (lParam & 0xFFFF) as u32;
            if ev == WM_RBUTTONUP || ev == WM_LBUTTONUP || ev == WM_CONTEXTMENU || ev == WM_LBUTTONDBLCLK {
                show_tray_menu(hwnd);
            }
            0
        }
        WM_NOTIFY_PIN => {
            show_or_update_pin_window();
            0
        }
        WM_CLIENT_CONNECTED => {
            close_pin_window();
            refresh_tray_visuals(true);
            0
        }
        WM_REFRESH_TRAY => {
            refresh_tray_visuals(true);
            0
        }
        WM_QUIT_FOR_UPDATE => {
            PostQuitMessage(0);
            0
        }
        WM_COMMAND => {
            let cmd = wParam & 0xFFFF;
            match cmd {
                IDM_TOGGLE_SERVER => {
                    toggle_server_running();
                }
                IDM_SHOW_PIN => {
                    show_or_update_pin_window();
                }
                IDM_VIEW_LOGS => {
                    open_or_focus_log_window();
                }
                IDM_CHECK_UPDATES => {
                    check_for_updates_async(Some(hwnd as usize));
                }
                IDM_INSTALL_SERVICE => {
                    install_service_keeping_tray(hwnd as usize);
                }
                IDM_UNINSTALL_SERVICE => {
                    uninstall_service_keeping_tray(hwnd as usize);
                }
                IDM_AUTOSTART => {
                    set_autostart(!is_autostart_enabled());
                }
                IDM_CLEAR_TOKENS => {
                    let guard = TRAY_STATE.lock().unwrap();
                    if let Some(ref st) = *guard {
                        if st.service_mode {
                            let _ = query_service_ipc("CLEAR");
                        } else {
                            st.auth.clear_tokens();
                            st.log.push("Cleared all paired devices.");
                        }
                    }
                }
                IDM_FIX_FIREWALL => {
                    run_elevated_self("--fix-firewall --quiet");
                    let hwnd_raw = hwnd as usize;
                    let _ = thread::spawn(move || {
                        for _ in 0..20 {
                            thread::sleep(Duration::from_millis(500));
                            if !is_firewall_blocking_exe() && has_tvpower_firewall_rules() {
                                unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                                break;
                            }
                        }
                    });
                }
                IDM_REMOVE_FIREWALL => {
                    run_elevated_self("--remove-firewall --quiet");
                    let hwnd_raw = hwnd as usize;
                    let _ = thread::spawn(move || {
                        for _ in 0..20 {
                            thread::sleep(Duration::from_millis(500));
                            if !has_tvpower_firewall_rules() {
                                unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                                break;
                            }
                        }
                    });
                }
                IDM_EXIT => {
                    PostQuitMessage(0);
                }
                _ => {}
            }
            0
        }
        WM_DESTROY => {
            PostQuitMessage(0);
            0
        }
        _ => DefWindowProcW(hwnd, msg, wParam, lParam),
    }
}

/// Installs the Windows Service while keeping the tray icon alive, seamlessly switching to
/// Service Companion Mode once running (or restoring User Mode if the UAC prompt is cancelled).
fn install_service_keeping_tray(hwnd_raw: usize) {
    let old_srv = {
        let mut guard = TRAY_STATE.lock().unwrap();
        let Some(ref mut st) = *guard else { return };
        st.log.push("Installing Windows Service for Login Screen & UAC support...");
        st.local_server.take()
    };
    if let Some(srv) = old_srv {
        srv.stop();
    }
    refresh_tray_visuals(true);
    let user_tok_arg = format!("--install-service --quiet --user-tokens \"{}\"", user_tokens_path().display());
    run_elevated_self(&user_tok_arg);

    let _ = thread::spawn(move || {
        // Wait up to 25s for user to accept UAC and service to bind IPC
        let mut installed = false;
        for _ in 0..50 {
            thread::sleep(Duration::from_millis(500));
            if is_service_installed() && query_service_ipc("STATUS").is_some() {
                installed = true;
                break;
            }
        }
        {
            let mut guard = TRAY_STATE.lock().unwrap();
            let Some(ref mut st) = *guard else { return };
            if installed {
                st.service_mode = true;
                st.user_stopped = false;
                st.log.push("Windows Service active — tray switched to Service Companion Mode.");
            } else if st.local_server.is_none() && !st.user_stopped {
                // User cancelled UAC or install failed: restore User Mode automatically
                st.log.push("Service install not completed — resuming User Mode.");
                if let Ok(handle) = spawn_local_server(hwnd_raw, st.auth.clone(), st.log.clone()) {
                    st.local_server = Some(handle);
                }
            }
        }
        unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
    });
}

/// Switches a running tray process from Service Companion Mode back to live User Mode:
/// reloads any tokens copied back by the elevated uninstaller (and merges if readable)
/// and retries port binding briefly while SCM releases TCP/UDP sockets.
fn resume_user_mode_after_service_removal(hwnd_raw: usize) {
    let (auth, log) = {
        let mut guard = TRAY_STATE.lock().unwrap();
        let Some(ref mut st) = *guard else { return };
        if !st.service_mode && st.local_server.is_some() {
            return;
        }
        st.auth.reload_from_disk();
        st.auth.merge_from_file(&service_tokens_path());
        st.service_mode = false;
        st.user_stopped = false;
        st.connected_name.clear();
        st.active_pin.clear();
        (st.auth.clone(), st.log.clone())
    };

    let mut bound = None;
    let mut last_err = String::new();
    for _ in 0..14 {
        match spawn_local_server(hwnd_raw, auth.clone(), log.clone()) {
            Ok(handle) => {
                bound = Some(handle);
                break;
            }
            Err(e) => {
                last_err = e.to_string();
                thread::sleep(Duration::from_millis(350));
            }
        }
    }

    if let Some(ref mut st) = *TRAY_STATE.lock().unwrap() {
        if let Some(handle) = bound {
            st.local_server = Some(handle);
            st.log.push("Windows Service removed — resumed User Mode seamlessly.");
        } else {
            st.log.push(format!("Service removed, User Mode bind error: {}", last_err));
        }
    }
    unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
}

/// Prompts the user with a warning explaining what changes when removing the Windows Service,
/// then uninstalls it while keeping the tray icon alive and resuming User Mode seamlessly.
fn uninstall_service_keeping_tray(hwnd_raw: usize) {
    let _ = thread::spawn(move || {
        let warning = "Are you sure you want to uninstall the TV Power Windows Service?\n\n\
                       If you continue:\n\
                       • TV Power will switch back to standard User Mode (paired devices stay connected)\n\
                       • Your phone will no longer be able to control apps that require administrator rights, UAC prompts, or the Windows login screen\n\
                       • Automatic startup on boot will stop unless you enable \"Start on Windows Boot\" in the tray menu\n\n\
                       You can reinstall the Windows Service anytime from the tray icon.";
        if !ask_warning_yes_no_box("TV Power PC Server — Uninstall Windows Service?", warning) {
            return;
        }

        let was_running = is_service_running() || query_service_ipc("STATUS").is_some();
        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap() {
            st.log.push("Uninstalling Windows Service...");
        }
        let user_tok_arg = format!("--uninstall-service --quiet --user-tokens \"{}\"", user_tokens_path().display());
        run_elevated_self(&user_tok_arg);

        let mut removed = false;
        for _ in 0..50 {
            thread::sleep(Duration::from_millis(500));
            let gone = !is_service_installed()
                || (was_running && !is_service_running() && query_service_ipc("STATUS").is_none());
            if gone {
                removed = true;
                break;
            }
        }
        if removed {
            resume_user_mode_after_service_removal(hwnd_raw);
        } else {
            unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
        }
    });
}

fn toggle_server_running() {
    let action = {
        let mut guard = TRAY_STATE.lock().unwrap();
        let Some(ref mut st) = *guard else { return };
        if st.service_mode {
            let alive = query_service_ipc("STATUS").is_some();
            if alive {
                st.log.push("Requesting Windows Service stop...");
                Some(("--stop-service", None, st.hwnd as usize))
            } else {
                st.log.push("Requesting Windows Service start...");
                Some(("--start-service", None, st.hwnd as usize))
            }
        } else if let Some(srv) = st.local_server.take() {
            st.user_stopped = true;
            st.connected_name.clear();
            st.active_pin.clear();
            Some(("", Some(srv), st.hwnd as usize))
        } else {
            // Start server
            let hwnd_raw = st.hwnd as usize;
            let auth = st.auth.clone();
            let log = st.log.clone();
            match spawn_local_server(hwnd_raw, auth, log) {
                Ok(handle) => {
                    st.local_server = Some(handle);
                    st.user_stopped = false;
                }
                Err(e) => {
                    st.log.push(format!("Failed to start server: {}", e));
                    show_info_box("TV Power PC Server", &format!("Could not start server:\n{}", e));
                }
            }
            None
        }
    };

    if let Some((svc_arg, maybe_srv, hwnd_raw)) = action {
        if let Some(srv) = maybe_srv {
            srv.stop();
            close_pin_window();
        } else if !svc_arg.is_empty() {
            run_elevated_self(svc_arg);
            let _ = thread::spawn(move || {
                for _ in 0..16 {
                    thread::sleep(Duration::from_millis(400));
                    unsafe { PostMessageW(hwnd_raw as HWND, WM_REFRESH_TRAY, 0, 0); }
                }
            });
        }
    }
    refresh_tray_visuals(true);
}

unsafe fn show_tray_menu(hwnd: HWND) {
    let menu = CreatePopupMenu();
    if menu.is_null() {
        return;
    }
    let (svc_mode, local_running, conn, pin, ip) = {
        let guard = TRAY_STATE.lock().unwrap();
        if let Some(ref st) = *guard {
            (
                st.service_mode,
                st.local_server.is_some(),
                st.connected_name.clone(),
                st.active_pin.clone(),
                st.lan_ip.clone(),
            )
        } else {
            (false, false, String::new(), String::new(), local_lan_ip())
        }
    };

    let svc_running = if svc_mode {
        query_service_ipc("STATUS").is_some()
    } else {
        false
    };
    let is_running = if svc_mode { svc_running } else { local_running };

    let svc_ver = if svc_mode && svc_running {
        query_service_version()
    } else {
        None
    };
    let svc_outdated = svc_mode && svc_running && svc_ver.as_deref() != Some(updater::CURRENT_VERSION);

    let status_line = if !is_running {
        format!("TV Power v{} · Stopped", updater::CURRENT_VERSION)
    } else if svc_outdated {
        format!(
            "TV Power Service ({}) · Update to v{}",
            svc_ver.as_deref().unwrap_or("old"),
            updater::CURRENT_VERSION
        )
    } else if !conn.is_empty() {
        format!("TV Power v{} · Connected: {}", updater::CURRENT_VERSION, conn)
    } else if svc_mode {
        format!("TV Power v{} · Service (Full System Access)", updater::CURRENT_VERSION)
    } else {
        format!("TV Power v{} · Running (User Mode)", updater::CURRENT_VERSION)
    };
    AppendMenuW(menu, MF_STRING | MF_GRAYED, 0, to_wide(&status_line).as_ptr());
    AppendMenuW(menu, MF_STRING | MF_GRAYED, 0, to_wide(&format!("Wi-Fi IP: {} (Port 47891)", ip)).as_ptr());
    if !pin.is_empty() {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_SHOW_PIN,
            to_wide(&format!("Show Pairing PIN ({})…", format_pin_spaced(&pin))).as_ptr(),
        );
    }
    AppendMenuW(menu, MF_SEPARATOR, 0, null());

    let toggle_label = if svc_mode {
        if svc_running { "Stop Server (Service)" } else { "Start Server (Service)" }
    } else if local_running {
        "Stop Server"
    } else {
        "Start Server"
    };
    AppendMenuW(menu, MF_STRING, IDM_TOGGLE_SERVER, to_wide(toggle_label).as_ptr());
    AppendMenuW(menu, MF_STRING, IDM_VIEW_LOGS, to_wide("View Connection Logs…").as_ptr());
    AppendMenuW(menu, MF_STRING, IDM_CHECK_UPDATES, to_wide("Check for Updates…").as_ptr());
    AppendMenuW(menu, MF_SEPARATOR, 0, null());

    let fw_blocked = is_firewall_blocking_exe();
    let fw_has_rules = has_tvpower_firewall_rules();
    if fw_has_rules && !fw_blocked {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_REMOVE_FIREWALL,
            to_wide("Remove Windows Firewall Rules").as_ptr(),
        );
    } else {
        let fw_label = if fw_blocked {
            "Fix Windows Firewall (Blocked!)"
        } else {
            "Allow Through Windows Firewall"
        };
        AppendMenuW(menu, MF_STRING, IDM_FIX_FIREWALL, to_wide(fw_label).as_ptr());
    }

    let svc_installed = is_service_installed();
    if svc_installed {
        if svc_outdated {
            AppendMenuW(
                menu,
                MF_STRING,
                IDM_INSTALL_SERVICE,
                to_wide(&format!("Update Windows Service to v{}", updater::CURRENT_VERSION)).as_ptr(),
            );
        }
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_UNINSTALL_SERVICE,
            to_wide("Uninstall Windows Service").as_ptr(),
        );
    } else {
        AppendMenuW(
            menu,
            MF_STRING,
            IDM_INSTALL_SERVICE,
            to_wide("Install Windows Service (One-Time Setup)").as_ptr(),
        );
    }

    if !svc_installed && !svc_mode {
        let auto_flags = if is_autostart_enabled() {
            MF_STRING | MF_CHECKED
        } else {
            MF_STRING
        };
        AppendMenuW(menu, auto_flags, IDM_AUTOSTART, to_wide("Start on Windows Boot").as_ptr());
    }
    AppendMenuW(menu, MF_STRING, IDM_CLEAR_TOKENS, to_wide("Clear All Paired Devices").as_ptr());
    if !svc_mode && !svc_installed {
        AppendMenuW(menu, MF_SEPARATOR, 0, null());
        AppendMenuW(menu, MF_STRING, IDM_EXIT, to_wide("Exit").as_ptr());
    }

    let mut pt = POINT { x: 0, y: 0 };
    GetCursorPos(&mut pt);
    SetForegroundWindow(hwnd);
    TrackPopupMenu(menu, TPM_RIGHTBUTTON | TPM_BOTTOMALIGN, pt.x, pt.y, 0, hwnd, null());
    DestroyMenu(menu);
}

// ── Persistent Always-On-Top PIN Dialog (Dark OLED Theme) ────────────────────

const PIN_WND_CLASS: &str = "TVPowerPinDialog";

fn format_pin_spaced(pin: &str) -> String {
    if pin.len() == 6 {
        format!("{}  {}", &pin[..3], &pin[3..])
    } else {
        pin.to_string()
    }
}

unsafe fn register_window_class(
    hinst: HINSTANCE,
    name: &str,
    style: u32,
    wnd_proc: unsafe extern "system" fn(HWND, u32, WPARAM, LPARAM) -> LRESULT,
    bg: HBRUSH,
) {
    let cls = to_wide(name);
    let wc = WNDCLASSW {
        style,
        lpfnWndProc: Some(wnd_proc),
        cbClsExtra: 0,
        cbWndExtra: 0,
        hInstance: hinst,
        hIcon: null_mut(),
        hCursor: null_mut(),
        hbrBackground: bg,
        lpszMenuName: null(),
        lpszClassName: cls.as_ptr(),
    };
    RegisterClassW(&wc);
}

fn show_or_update_pin_window() {
    let (existing, icon, has_pin) = {
        let guard = TRAY_STATE.lock().unwrap();
        let Some(ref st) = *guard else { return };
        (st.pin_hwnd, st.icon_running, !st.active_pin.is_empty())
    };
    if !has_pin {
        return;
    }
    unsafe {
        if !existing.is_null() {
            InvalidateRect(existing, null(), 1);
            ShowWindow(existing, SW_RESTORE);
            SetForegroundWindow(existing);
            FlashWindow(existing, 1);
            return;
        }
        let hinst = GetModuleHandleW(null());
        let w = 390;
        let h = 265;
        let sx = GetSystemMetrics(SM_CXSCREEN);
        let sy = GetSystemMetrics(SM_CYSCREEN);
        let x = ((sx - w) / 2).max(40);
        let y = ((sy - h) / 2).max(40);

        let hwnd = CreateWindowExW(
            WS_EX_TOPMOST,
            to_wide(PIN_WND_CLASS).as_ptr(),
            to_wide("TV Power — Pairing PIN").as_ptr(),
            WS_POPUP | WS_CAPTION | WS_SYSMENU | WS_VISIBLE,
            x,
            y,
            w,
            h,
            null_mut(),
            null_mut(),
            hinst,
            null_mut(),
        );
        if hwnd.is_null() {
            return;
        }
        SendMessageW(hwnd, WM_SETICON, 0, icon as LPARAM);
        SendMessageW(hwnd, WM_SETICON, 1, icon as LPARAM);

        let btn = CreateWindowExW(
            0,
            to_wide("BUTTON").as_ptr(),
            to_wide("Dismiss").as_ptr(),
            WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_DEFPUSHBUTTON,
            (w - 130) / 2 - 8,
            175,
            130,
            36,
            hwnd,
            IDC_PIN_DISMISS as HMENU,
            hinst,
            null_mut(),
        );
        let btn_font = create_ui_font(16, 600, "Segoe UI");
        if !btn_font.is_null() {
            SendMessageW(btn, WM_SETFONT, btn_font as WPARAM, 1);
        }

        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap() {
            st.pin_hwnd = hwnd;
        }
        ShowWindow(hwnd, SW_SHOW);
        UpdateWindow(hwnd);
        SetForegroundWindow(hwnd);
        FlashWindow(hwnd, 1);
    }
}

fn close_pin_window() {
    let hwnd = {
        let mut guard = TRAY_STATE.lock().unwrap();
        if let Some(ref mut st) = *guard {
            let h = st.pin_hwnd;
            st.pin_hwnd = null_mut();
            h
        } else {
            null_mut()
        }
    };
    if !hwnd.is_null() {
        unsafe {
            DestroyWindow(hwnd);
        }
    }
}

unsafe extern "system" fn pin_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wParam: WPARAM,
    lParam: LPARAM,
) -> LRESULT {
    match msg {
        WM_PAINT => {
            let (pin, who, ip) = {
                let guard = TRAY_STATE.lock().unwrap();
                if let Some(ref st) = *guard {
                    (st.active_pin.clone(), st.active_pin_who.clone(), st.lan_ip.clone())
                } else {
                    (String::new(), String::new(), String::new())
                }
            };
            let mut ps: PAINTSTRUCT = core::mem::zeroed();
            let hdc = BeginPaint(hwnd, &mut ps);
            let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
            GetClientRect(hwnd, &mut rc);

            // Dark OLED background (#121212)
            let bg_brush = CreateSolidBrush(0x0012_1212);
            FillRect(hdc, &rc, bg_brush);
            DeleteObject(bg_brush);

            SetBkMode(hdc, TRANSPARENT);

            // Header subtitle
            let header_font = create_ui_font(17, 600, "Segoe UI");
            let old_font = SelectObject(hdc, header_font);
            SetTextColor(hdc, 0x00E5_E5EA);
            let mut rc_hdr = RECT { left: 16, top: 16, right: rc.right - 16, bottom: 44 };
            let hdr_text = if who.is_empty() {
                "Pairing Request".to_string()
            } else {
                format!("Pairing request from {}", who)
            };
            let hdr_w = to_wide(&hdr_text);
            DrawTextW(hdc, hdr_w.as_ptr(), -1, &mut rc_hdr, DT_CENTER | DT_SINGLELINE | DT_VCENTER);

            // Rounded PIN surface box (#1E1E22 with subtle border #34343A)
            let card_brush = CreateSolidBrush(0x0022_1E1E);
            let card_pen = CreatePen(0, 1, 0x003A_3434);
            let old_brush = SelectObject(hdc, card_brush);
            let old_pen = SelectObject(hdc, card_pen);
            RoundRect(hdc, 28, 52, rc.right - 28, 126, 16, 16);
            SelectObject(hdc, old_brush);
            SelectObject(hdc, old_pen);
            DeleteObject(card_brush);
            DeleteObject(card_pen);

            // Huge crisp spaced 6-digit PIN
            let pin_font = create_ui_font(48, 700, "Segoe UI");
            SelectObject(hdc, pin_font);
            SetTextColor(hdc, 0x00FF_FFFF);
            let mut rc_pin = RECT { left: 28, top: 52, right: rc.right - 28, bottom: 126 };
            let pin_display = to_wide(&format_pin_spaced(&pin));
            DrawTextW(hdc, pin_display.as_ptr(), -1, &mut rc_pin, DT_CENTER | DT_SINGLELINE | DT_VCENTER);

            // Helper caption
            let sub_font = create_ui_font(14, 400, "Segoe UI");
            SelectObject(hdc, sub_font);
            SetTextColor(hdc, 0x00A0_9A96);
            let mut rc_sub = RECT { left: 20, top: 134, right: rc.right - 20, bottom: 168 };
            let sub_text = format!(
                "Enter this code in TV Power on your phone (PC IP: {}).\nCloses automatically once paired.",
                ip
            );
            let sub_w = to_wide(&sub_text);
            DrawTextW(hdc, sub_w.as_ptr(), -1, &mut rc_sub, DT_CENTER | DT_WORDBREAK);

            SelectObject(hdc, old_font);
            DeleteObject(header_font);
            DeleteObject(pin_font);
            DeleteObject(sub_font);

            EndPaint(hwnd, &ps);
            0
        }
        WM_COMMAND => {
            if (wParam & 0xFFFF) == IDC_PIN_DISMISS {
                close_pin_window();
            }
            0
        }
        WM_KEYDOWN => {
            if wParam == VK_ESCAPE || wParam == VK_RETURN {
                close_pin_window();
            }
            0
        }
        WM_CLOSE => {
            close_pin_window();
            0
        }
        WM_DESTROY => {
            if let Some(ref mut st) = *TRAY_STATE.lock().unwrap() {
                if st.pin_hwnd == hwnd {
                    st.pin_hwnd = null_mut();
                }
            }
            0
        }
        _ => DefWindowProcW(hwnd, msg, wParam, lParam),
    }
}

// ── Live Connection Logs Viewer Window ───────────────────────────────────────

const LOG_WND_CLASS: &str = "TVPowerLogWindow";

fn fetch_current_logs_text() -> String {
    let (svc_mode, local_log) = {
        let guard = TRAY_STATE.lock().unwrap();
        let Some(ref st) = *guard else {
            return String::new();
        };
        (st.service_mode, st.log.clone())
    };
    if svc_mode {
        if let Some(text) = query_service_logs() {
            return text;
        }
    }
    local_log.dump_crlf()
}

fn refresh_log_edit_box(force: bool) {
    let text = fetch_current_logs_text();
    let edit = {
        let mut guard = TRAY_STATE.lock().unwrap();
        let Some(ref mut st) = *guard else { return };
        if st.log_edit_hwnd.is_null() {
            return;
        }
        if !force && st.log_last_text == text {
            return;
        }
        st.log_last_text = text.clone();
        st.log_edit_hwnd
    };
    unsafe {
        let wide = to_wide(&text);
        SetWindowTextW(edit, wide.as_ptr());
        let len = wide.len().saturating_sub(1);
        SendMessageW(edit, EM_SETSEL, len, len as LPARAM);
        SendMessageW(edit, EM_SCROLLCARET, 0, 0);
    }
}

fn open_or_focus_log_window() {
    let (existing, icon) = {
        let guard = TRAY_STATE.lock().unwrap();
        let Some(ref st) = *guard else { return };
        (st.log_hwnd, st.icon_running)
    };
    unsafe {
        if !existing.is_null() {
            refresh_log_edit_box(true);
            ShowWindow(existing, SW_RESTORE);
            SetForegroundWindow(existing);
            return;
        }
        let hinst = GetModuleHandleW(null());
        let w = 680;
        let h = 440;
        let sx = GetSystemMetrics(SM_CXSCREEN);
        let sy = GetSystemMetrics(SM_CYSCREEN);
        let x = ((sx - w) / 2).max(40);
        let y = ((sy - h) / 2).max(40);

        let hwnd = CreateWindowExW(
            0,
            to_wide(LOG_WND_CLASS).as_ptr(),
            to_wide("TV Power PC Server — Connection Logs").as_ptr(),
            WS_OVERLAPPEDWINDOW | WS_VISIBLE,
            x,
            y,
            w,
            h,
            null_mut(),
            null_mut(),
            hinst,
            null_mut(),
        );
        if hwnd.is_null() {
            return;
        }
        SendMessageW(hwnd, WM_SETICON, 0, icon as LPARAM);
        SendMessageW(hwnd, WM_SETICON, 1, icon as LPARAM);

        let edit = CreateWindowExW(
            WS_EX_CLIENTEDGE,
            to_wide("EDIT").as_ptr(),
            to_wide("").as_ptr(),
            WS_CHILD | WS_VISIBLE | WS_VSCROLL | WS_HSCROLL | ES_MULTILINE | ES_AUTOVSCROLL | ES_AUTOHSCROLL | ES_READONLY,
            12,
            12,
            640,
            340,
            hwnd,
            IDC_LOG_EDIT as HMENU,
            hinst,
            null_mut(),
        );
        let mono_font = create_ui_font(15, 400, "Consolas");
        if !mono_font.is_null() {
            SendMessageW(edit, WM_SETFONT, mono_font as WPARAM, 1);
        }

        let ui_font = create_ui_font(15, 400, "Segoe UI");
        for (id, label, bx) in [
            (IDC_LOG_REFRESH, "Refresh", 12),
            (IDC_LOG_COPY, "Copy All", 112),
            (IDC_LOG_CLEAR, "Clear", 212),
            (IDC_LOG_CLOSE, "Close", 552),
        ] {
            let b = CreateWindowExW(
                0,
                to_wide("BUTTON").as_ptr(),
                to_wide(label).as_ptr(),
                WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_PUSHBUTTON,
                bx,
                362,
                92,
                30,
                hwnd,
                id as HMENU,
                hinst,
                null_mut(),
            );
            if !ui_font.is_null() {
                SendMessageW(b, WM_SETFONT, ui_font as WPARAM, 1);
            }
        }

        if let Some(ref mut st) = *TRAY_STATE.lock().unwrap() {
            st.log_hwnd = hwnd;
            st.log_edit_hwnd = edit;
            st.log_last_text.clear();
        }
        layout_log_window(hwnd);
        refresh_log_edit_box(true);
        SetTimer(hwnd, LOG_TIMER_ID, 1000, None);
        ShowWindow(hwnd, SW_SHOW);
        UpdateWindow(hwnd);
        SetForegroundWindow(hwnd);
    }
}

unsafe fn layout_log_window(hwnd: HWND) {
    let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
    GetClientRect(hwnd, &mut rc);
    let w = (rc.right - rc.left).max(280);
    let h = (rc.bottom - rc.top).max(160);
    let edit_h = (h - 58).max(80);
    let btn_y = h - 38;
    let edit = {
        TRAY_STATE.lock().unwrap().as_ref().map(|s| s.log_edit_hwnd).unwrap_or(null_mut())
    };
    if !edit.is_null() {
        MoveWindow(edit, 10, 10, w - 20, edit_h, 1);
    }
    let btn_specs = [
        (IDC_LOG_REFRESH, 10),
        (IDC_LOG_COPY, 110),
        (IDC_LOG_CLEAR, 210),
        (IDC_LOG_CLOSE, (w - 102).max(310)),
    ];
    for (id, bx) in btn_specs {
        let child = GetDlgItem(hwnd, id as i32);
        if !child.is_null() {
            MoveWindow(child, bx, btn_y, 92, 28, 1);
        }
    }
}

unsafe fn copy_text_to_clipboard(hwnd: HWND, text: &str) {
    if OpenClipboard(hwnd) == 0 {
        return;
    }
    EmptyClipboard();
    let wide = to_wide(text);
    let byte_len = wide.len() * 2;
    let hmem = GlobalAlloc(GMEM_MOVEABLE, byte_len);
    if !hmem.is_null() {
        let ptr = GlobalLock(hmem) as *mut u16;
        if !ptr.is_null() {
            core::ptr::copy_nonoverlapping(wide.as_ptr(), ptr, wide.len());
            GlobalUnlock(hmem);
            SetClipboardData(CF_UNICODETEXT, hmem);
        }
    }
    CloseClipboard();
}

unsafe extern "system" fn log_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wParam: WPARAM,
    lParam: LPARAM,
) -> LRESULT {
    match msg {
        WM_SIZE => {
            layout_log_window(hwnd);
            0
        }
        WM_TIMER => {
            if wParam == LOG_TIMER_ID {
                refresh_log_edit_box(false);
            }
            0
        }
        WM_COMMAND => {
            match wParam & 0xFFFF {
                IDC_LOG_REFRESH => refresh_log_edit_box(true),
                IDC_LOG_COPY => {
                    let txt = fetch_current_logs_text();
                    copy_text_to_clipboard(hwnd, &txt);
                }
                IDC_LOG_CLEAR => {
                    let guard = TRAY_STATE.lock().unwrap();
                    if let Some(ref st) = *guard {
                        if st.service_mode {
                            let _ = query_service_ipc("CLEAR_LOGS");
                        } else {
                            st.log.clear();
                        }
                    }
                    drop(guard);
                    refresh_log_edit_box(true);
                }
                IDC_LOG_CLOSE => {
                    DestroyWindow(hwnd);
                }
                _ => {}
            }
            0
        }
        WM_CLOSE => {
            DestroyWindow(hwnd);
            0
        }
        WM_DESTROY => {
            KillTimer(hwnd, LOG_TIMER_ID);
            if let Some(ref mut st) = *TRAY_STATE.lock().unwrap() {
                if st.log_hwnd == hwnd {
                    st.log_hwnd = null_mut();
                    st.log_edit_hwnd = null_mut();
                    st.log_last_text.clear();
                }
            }
            0
        }
        _ => DefWindowProcW(hwnd, msg, wParam, lParam),
    }
}

unsafe fn create_ui_font(height: i32, weight: i32, face: &str) -> *mut c_void {
    CreateFontW(
        -height,
        0,
        0,
        0,
        weight,
        0,
        0,
        0,
        1, // DEFAULT_CHARSET
        0,
        0,
        5, // CLEARTYPE_QUALITY
        0,
        to_wide(face).as_ptr(),
    )
}

fn add_or_update_tray_icon(
    hwnd: HWND,
    icon: HICON,
    tip: &str,
    balloon: Option<(&str, &str)>,
    modify: bool,
) {
    unsafe {
        let mut nid: NOTIFYICONDATAW = core::mem::zeroed();
        nid.cbSize = core::mem::size_of::<NOTIFYICONDATAW>() as u32;
        nid.hWnd = hwnd;
        nid.uID = 1;
        nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
        nid.uCallbackMessage = WM_TRAYICON;
        nid.hIcon = icon;
        copy_wide_buf(&mut nid.szTip, tip);
        if let Some((title, body)) = balloon {
            nid.uFlags |= NIF_INFO;
            copy_wide_buf(&mut nid.szInfoTitle, title);
            copy_wide_buf(&mut nid.szInfo, body);
            nid.dwInfoFlags = NIIF_INFO;
        }
        Shell_NotifyIconW(if modify { NIM_MODIFY } else { NIM_ADD }, &nid);
    }
}

fn remove_tray_icon(hwnd: HWND) {
    unsafe {
        let mut nid: NOTIFYICONDATAW = core::mem::zeroed();
        nid.cbSize = core::mem::size_of::<NOTIFYICONDATAW>() as u32;
        nid.hWnd = hwnd;
        nid.uID = 1;
        Shell_NotifyIconW(NIM_DELETE, &nid);
    }
}

/// Renders a crisp 32x32 4x-supersampled icon matching the Android TV Power launcher icon:
/// dark OLED rounded tile + white 40°-tilted remote silhouette with dot button cutouts + status dot.
fn create_tray_icon(badge: IconBadge) -> HICON {
    const W: i32 = 32;
    const H: i32 = 32;
    // Matches ic_launcher_foreground.xml: rotation = +40 deg around (54, 54) in 108x108 viewport
    let angle = -40.0f32.to_radians(); // inverse rotation maps pixel -> remote local space
    let cos_a = angle.cos();
    let sin_a = angle.sin();

    let (badge_r, badge_g, badge_b): (f32, f32, f32) = match badge {
        IconBadge::Running => (52.0, 199.0, 89.0),  // #34C759 green
        IconBadge::Stopped => (118.0, 118.0, 124.0), // muted grey
        IconBadge::Blocked => (255.0, 159.0, 10.0),  // #FF9F0A amber
    };

    // Sample one sub-pixel (px, py) in [0, 32) -> (r, g, b, a) in 0..255
    let sample = |px: f32, py: f32| -> (f32, f32, f32, f32) {
        // 1. Rounded square tile background (radius 7px inside 32x32)
        let cx = (px - 16.0).abs() - 9.0;
        let cy = (py - 16.0).abs() - 9.0;
        let dist_tile = (cx.max(0.0).hypot(cy.max(0.0))) + cx.max(cy).min(0.0) - 6.8;
        if dist_tile > 0.0 {
            return (0.0, 0.0, 0.0, 0.0);
        }

        // Base dark OLED tile (#121214) with subtle border (#303034)
        let (mut r, mut g, mut b) = if dist_tile > -1.2 {
            (52.0, 52.0, 56.0)
        } else {
            (18.0, 18.0, 20.0)
        };

        // 2. Map to Android icon 108x108 viewport (centered, scaled to fill tile cleanly)
        let vx = (px - 16.0) * 2.55 + 54.0;
        let vy = (py - 16.0) * 2.55 + 54.0;
        let dx = vx - 54.0;
        let dy = vy - 54.0;
        let lx = dx * cos_a - dy * sin_a + 54.0;
        let ly = dx * sin_a + dy * cos_a + 54.0;

        // Remote body rounded rect: x in [37, 71], y in [26, 88], corner radius 9
        let rx = (lx - 54.0).abs() - 8.0;
        let ry = (ly - 57.0).abs() - 22.0;
        let dist_remote = (rx.max(0.0).hypot(ry.max(0.0))) + rx.max(ry).min(0.0) - 9.0;

        if dist_remote <= 0.0 {
            // Check button cutouts from ic_launcher_foreground.xml
            let cutouts: &[(f32, f32, f32)] = &[
                (47.0, 38.0, 4.2), // top-left power cutout
                (61.0, 38.0, 4.2), // top-right cutout
                (44.0, 53.0, 3.1),
                (54.0, 53.0, 3.1),
                (64.0, 53.0, 3.1),
                (44.0, 63.0, 3.1),
                (54.0, 63.0, 3.1),
                (64.0, 63.0, 3.1),
                (44.0, 73.0, 3.1),
                (54.0, 73.0, 3.1),
                (64.0, 73.0, 3.1),
            ];
            let mut in_hole = false;
            for &(hx, hy, hr) in cutouts {
                if (lx - hx).hypot(ly - hy) <= hr {
                    in_hole = true;
                    break;
                }
            }
            if !in_hole {
                let tone = if badge == IconBadge::Stopped { 165.0 } else { 255.0 };
                r = tone;
                g = tone;
                b = tone;
            } else if (lx - 47.0).hypot(ly - 38.0) <= 3.0 {
                // Subtle signature TV Power red power dot inside top-left button
                r = 229.0;
                g = 57.0;
                b = 53.0;
            }
        }

        // 3. Bottom-right status indicator dot with dark halo
        let bdist = (px - 25.5).hypot(py - 25.5);
        if bdist <= 4.3 {
            r = 18.0;
            g = 18.0;
            b = 20.0;
        }
        if bdist <= 3.1 {
            r = badge_r;
            g = badge_g;
            b = badge_b;
        }

        (r, g, b, 255.0)
    };

    unsafe {
        let bmi = BITMAPINFOHEADER {
            biSize: core::mem::size_of::<BITMAPINFOHEADER>() as u32,
            biWidth: W,
            biHeight: -H,
            biPlanes: 1,
            biBitCount: 32,
            biCompression: 0,
            biSizeImage: 0,
            biXPelsPerMeter: 0,
            biYPelsPerMeter: 0,
            biClrUsed: 0,
            biClrImportant: 0,
        };
        let mut bits: *mut c_void = null_mut();
        let hbm_color = CreateDIBSection(null_mut(), &bmi, 0, &mut bits, null_mut(), 0);
        if !bits.is_null() {
            let pixels = core::slice::from_raw_parts_mut(bits as *mut u32, (W * H) as usize);
            for y in 0..H {
                for x in 0..W {
                    let (mut sr, mut sg, mut sb, mut sa) = (0.0f32, 0.0f32, 0.0f32, 0.0f32);
                    for sy in 0..4 {
                        for sx in 0..4 {
                            let (r, g, b, a) = sample(
                                x as f32 + (sx as f32 + 0.5) * 0.25,
                                y as f32 + (sy as f32 + 0.5) * 0.25,
                            );
                            sr += r * (a / 255.0);
                            sg += g * (a / 255.0);
                            sb += b * (a / 255.0);
                            sa += a;
                        }
                    }
                    let a = (sa / 16.0).clamp(0.0, 255.0) as u32;
                    let r = (sr / 16.0).clamp(0.0, 255.0) as u32;
                    let g = (sg / 16.0).clamp(0.0, 255.0) as u32;
                    let b = (sb / 16.0).clamp(0.0, 255.0) as u32;
                    // Premultiplied BGRA in little-endian u32: 0xAARRGGBB
                    pixels[(y * W + x) as usize] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
        }
        let mask = [0u8; (W * H / 8) as usize];
        let hbm_mask = CreateBitmap(W, H, 1, 1, mask.as_ptr() as *const c_void);
        let ii = ICONINFO {
            fIcon: 1,
            xHotspot: 0,
            yHotspot: 0,
            hbmMask: hbm_mask,
            hbmColor: hbm_color,
        };
        let hicon = CreateIconIndirect(&ii);
        DeleteObject(hbm_color);
        DeleteObject(hbm_mask);
        hicon
    }
}

// ── Windows Self-Updater (GitHub Releases via WinHTTP) ──────────────────────

static UPDATE_IN_FLIGHT: AtomicBool = AtomicBool::new(false);

fn first_run_marker_path() -> PathBuf {
    user_tokens_path()
        .parent()
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir)
        .join("first_run_prompted")
}

/// On the very first launch in User Mode, briefly offers the optional one-time Windows Service
/// setup so the user knows how to control apps requiring admin rights, UAC prompts, and the login screen.
fn maybe_prompt_first_run_service(hwnd_raw: usize, service_active: bool) {
    let marker = first_run_marker_path();
    if marker.exists() {
        return;
    }
    if let Some(parent) = marker.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = std::fs::write(&marker, b"1");
    if service_active {
        return;
    }
    let _ = thread::spawn(move || {
        thread::sleep(Duration::from_millis(350));
        let msg = "TV Power PC Server is now running in your taskbar tray.\n\n\
                   Would you like to install the optional Windows Service?\n\
                   • One-time setup — never asks for admin rights again, even after reboots\n\
                   • Lets your phone control apps that require administrator rights, UAC prompts, and the Windows login screen\n\
                   • Can be uninstalled anytime in 1 click from the tray icon\n\n\
                   Click \"No\" to stay in standard User Mode without admin rights.";
        if ask_yes_no_box("TV Power PC Server — One-Time Setup", msg) {
            install_service_keeping_tray(hwnd_raw);
        }
    });
}

fn msg_box(title: &str, text: &str, flags: u32) -> i32 {
    unsafe { MessageBoxW(null_mut(), to_wide(text).as_ptr(), to_wide(title).as_ptr(), flags) }
}

fn ask_yes_no_box(title: &str, text: &str) -> bool {
    const MB_YESNO_INFO: u32 = 0x0000_0004 | 0x0000_0040 | 0x0001_0000;
    msg_box(title, text, MB_YESNO_INFO) == 6
}

fn ask_warning_yes_no_box(title: &str, text: &str) -> bool {
    // MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2 | MB_SETFOREGROUND
    const MB_YESNO_WARN_DEFAULT_NO: u32 = 0x0000_0004 | 0x0000_0030 | 0x0000_0100 | 0x0001_0000;
    msg_box(title, text, MB_YESNO_WARN_DEFAULT_NO) == 6
}

pub fn run_standalone_update_check() {
    perform_windows_update_check(None);
}

fn check_for_updates_async(tray_hwnd: Option<usize>) {
    if UPDATE_IN_FLIGHT.swap(true, Ordering::SeqCst) {
        return;
    }
    let _ = thread::spawn(move || {
        perform_windows_update_check(tray_hwnd);
        UPDATE_IN_FLIGHT.store(false, Ordering::SeqCst);
    });
}

fn log_tray_msg(msg: &str) {
    if let Ok(guard) = TRAY_STATE.lock() {
        if let Some(ref st) = *guard {
            st.log.push(msg);
        }
    }
}

fn perform_windows_update_check(tray_hwnd: Option<usize>) {
    log_tray_msg("Checking GitHub for TV Power PC Server updates...");
    let info = match updater::fetch_latest_release() {
        Ok(i) => i,
        Err(e) => {
            log_tray_msg(&format!("Update check failed: {}", e));
            show_info_box(
                "TV Power PC Server — Update Check",
                &format!("Could not check for updates:\n{}", e),
            );
            return;
        }
    };

    if !updater::is_newer(&info.version, updater::CURRENT_VERSION) {
        log_tray_msg(&format!(
            "Up to date (installed v{}, latest v{}).",
            updater::CURRENT_VERSION, info.version
        ));
        show_info_box(
            "TV Power PC Server — Up to Date",
            &format!(
                "You are already running the latest version (v{}).",
                updater::CURRENT_VERSION
            ),
        );
        return;
    }

    let Some((_, exe_url)) = info.find_asset(|name| {
        let lower = name.to_ascii_lowercase();
        lower.ends_with(".exe") && lower.contains("tvpower-server")
    }) else {
        show_info_box(
            "TV Power PC Server — Update Available",
            &format!(
                "TV Power v{} is available (installed: v{}).\n\n\
                 Download it from:\n{}",
                info.version, updater::CURRENT_VERSION, info.html_url
            ),
        );
        return;
    };

    let prompt = format!(
        "A new version of TV Power PC Server is available!\n\n\
         Installed: v{}\n\
         Available: v{}\n\n\
         Download and install the update now?",
        updater::CURRENT_VERSION, info.version
    );
    if !ask_yes_no_box("TV Power PC Server — Update Available", &prompt) {
        return;
    }

    // Download into a private per-user randomized staging directory (not shared %TEMP%)
    let staging_dir = std::env::var("LOCALAPPDATA")
        .map(PathBuf::from)
        .unwrap_or_else(|_| std::env::temp_dir())
        .join("TVPowerServer")
        .join("updates")
        .join(&generate_secret_hex()[..16]);
    if let Err(e) = std::fs::create_dir_all(&staging_dir) {
        show_info_box("TV Power PC Server — Update Failed", &e.to_string());
        return;
    }
    let tmp_exe = staging_dir.join("tvpower-server-update.exe");
    log_tray_msg(&format!("Downloading v{} from GitHub...", info.version));
    if let Err(e) = updater::download_to_file(exe_url, &tmp_exe) {
        log_tray_msg(&format!("Update download failed: {}", e));
        show_info_box(
            "TV Power PC Server — Update Failed",
            &format!("Download failed:\n{}", e),
        );
        return;
    }

    // Validate Windows PE magic header ('MZ') before executing
    let valid_pe = std::fs::read(&tmp_exe)
        .ok()
        .map(|b| b.len() > 50_000 && b[0] == b'M' && b[1] == b'Z')
        .unwrap_or(false);
    if !valid_pe {
        let _ = std::fs::remove_file(&tmp_exe);
        show_info_box(
            "TV Power PC Server — Update Failed",
            "Downloaded file did not verify as a valid Windows executable.",
        );
        return;
    }

    let cur_exe = match std::env::current_exe() {
        Ok(p) => p,
        Err(e) => {
            show_info_box("TV Power PC Server — Update Failed", &e.to_string());
            return;
        }
    };

    // Stop user-mode local server first so ports are released immediately
    if let Ok(mut guard) = TRAY_STATE.lock() {
        if let Some(ref mut st) = *guard {
            if let Some(srv) = st.local_server.take() {
                srv.stop();
            }
        }
    }

    if is_service_installed() {
        // Run the NEW downloaded binary elevated with --install-service so it replaces
        // C:\ProgramData\TVPowerServer\tvpower-server.exe and restarts TVPowerPcService.
        let verb = to_wide("runas");
        let file = to_wide(&tmp_exe.display().to_string());
        let params = to_wide("--install-service --quiet");
        unsafe {
            ShellExecuteW(
                null_mut(),
                verb.as_ptr(),
                file.as_ptr(),
                params.as_ptr(),
                null(),
                SW_HIDE,
            );
        }
        let svc_exe = service_tokens_path()
            .parent()
            .unwrap()
            .join("tvpower-server.exe");
        // Spawn the new binary directly (no cmd.exe shell interpolation) to replace/relaunch tray
        if cur_exe == svc_exe {
            let _ = Command::new(&tmp_exe)
                .creation_flags(CREATE_NO_WINDOW)
                .args(["--apply-update", "4500", &svc_exe.to_string_lossy()])
                .spawn();
        } else {
            let _ = Command::new(&tmp_exe)
                .creation_flags(CREATE_NO_WINDOW)
                .args(["--apply-update", "3500", &cur_exe.to_string_lossy(), "--copy"])
                .spawn();
        }
    } else {
        // User Mode: spawn the new binary directly (no cmd.exe) to wait, replace exe, and relaunch
        let _ = Command::new(&tmp_exe)
            .creation_flags(CREATE_NO_WINDOW)
            .args(["--apply-update", "1500", &cur_exe.to_string_lossy(), "--copy"])
            .spawn();
    }

    if let Some(h) = tray_hwnd {
        unsafe {
            PostMessageW(h as HWND, WM_QUIT_FOR_UPDATE, 0, 0);
        }
    }
}

/// Safe shell-free self-update helper invoked by the newly downloaded binary (`--apply-update`).
/// Waits briefly for the previous tray process to exit, replaces `target_exe` if requested,
/// and relaunches `target_exe` directly via `Command::new` (zero cmd.exe interpolation).
pub fn apply_self_update(delay_ms: u64, target_exe: &str, copy_self: bool) {
    thread::sleep(Duration::from_millis(delay_ms));
    let dst = PathBuf::from(target_exe);
    if copy_self {
        if let Ok(self_exe) = std::env::current_exe() {
            if self_exe != dst {
                for _ in 0..8 {
                    if replace_exe_safe(&self_exe, &dst).is_ok() {
                        break;
                    }
                    thread::sleep(Duration::from_millis(350));
                }
            }
        }
    }
    if dst.exists() {
        let _ = Command::new(&dst).spawn();
    }
}

/// Locks down `C:\ProgramData\TVPowerServer` and its `tokens.txt` using language-independent
/// well-known Windows SIDs:
/// - Service directory: SYSTEM (Full), Administrators (Full), Users (Read & Execute only)
///   so the unprivileged tray companion can run `tvpower-server.exe` without write access.
/// - `tokens.txt`: SYSTEM (Full) & Administrators (Full) only — blocks standard users from
///   reading or injecting paired device tokens for the LocalSystem service.
fn harden_service_directory_acls(dir: &std::path::Path, tokens_path: &std::path::Path) {
    let _ = std::fs::create_dir_all(dir);
    let _ = Command::new("icacls")
        .creation_flags(CREATE_NO_WINDOW)
        .args([
            &dir.to_string_lossy(),
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:(OI)(CI)F",
            "/grant:r",
            "*S-1-5-32-544:(OI)(CI)F",
            "/grant:r",
            "*S-1-5-32-545:(OI)(CI)RX",
        ])
        .status();

    if !tokens_path.exists() {
        let _ = std::fs::OpenOptions::new()
            .create(true)
            .write(true)
            .open(tokens_path);
    }
    let _ = Command::new("icacls")
        .creation_flags(CREATE_NO_WINDOW)
        .args([
            &tokens_path.to_string_lossy(),
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:F",
            "/grant:r",
            "*S-1-5-32-544:F",
        ])
        .status();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn function_keys_use_hardware_scancodes() {
        let expected_scans: &[(u8, u16)] = &[
            (0x3A, 0x3B), // F1
            (0x3B, 0x3C), // F2
            (0x3C, 0x3D), // F3
            (0x3D, 0x3E), // F4
            (0x3E, 0x3F), // F5
            (0x3F, 0x40), // F6
            (0x40, 0x41), // F7
            (0x41, 0x42), // F8
            (0x42, 0x43), // F9
            (0x43, 0x44), // F10
            (0x44, 0x57), // F11
            (0x45, 0x58), // F12
        ];
        for &(hid, expected_scan) in expected_scans {
            let down = hid_key_input(hid, false).expect("F-key must map");
            let up = hid_key_input(hid, true).expect("F-key must map");
            unsafe {
                assert_eq!(down.u.ki.wVk, 0, "F-key down should synthesize via scancode");
                assert_eq!(down.u.ki.wScan, expected_scan);
                assert_eq!(down.u.ki.dwFlags, KEYEVENTF_SCANCODE);
                assert_eq!(up.u.ki.wVk, 0);
                assert_eq!(up.u.ki.wScan, expected_scan);
                assert_eq!(up.u.ki.dwFlags, KEYEVENTF_SCANCODE | KEYEVENTF_KEYUP);
            }
        }
    }

    #[test]
    fn extended_keys_and_modifiers_emit_correct_flags() {
        // Up Arrow (HID 0x52 -> scan 0x48, extended)
        let ev_up = hid_key_input(0x52, false).unwrap();
        unsafe {
            assert_eq!(ev_up.u.ki.wVk, 0);
            assert_eq!(ev_up.u.ki.wScan, 0x48);
            assert_eq!(ev_up.u.ki.dwFlags, KEYEVENTF_SCANCODE | KEYEVENTF_EXTENDEDKEY);
        }

        // Right Shift must NOT carry KEYEVENTF_EXTENDEDKEY (PS/2 Set-1 make code is 0x36)
        let mut rshift = Vec::new();
        push_mod_inputs(&mut rshift, MOD_RIGHT_SHIFT, true);
        assert_eq!(rshift.len(), 1);
        unsafe {
            assert_eq!(rshift[0].u.ki.wVk, 0);
            assert_eq!(rshift[0].u.ki.wScan, 0x36);
            assert_eq!(rshift[0].u.ki.dwFlags, KEYEVENTF_SCANCODE);
        }

        // Left Control -> scan 0x1D without extended flag
        let mut lctrl = Vec::new();
        push_mod_inputs(&mut lctrl, MOD_LEFT_CTRL, true);
        unsafe {
            assert_eq!(lctrl[0].u.ki.wVk, 0);
            assert_eq!(lctrl[0].u.ki.wScan, 0x1D);
            assert_eq!(lctrl[0].u.ki.dwFlags, KEYEVENTF_SCANCODE);
        }

        // Pause (HID 0x48) and PrintScreen (HID 0x46) fall back to virtual-key mode
        let pause = hid_key_input(0x48, false).unwrap();
        let prtsc = hid_key_input(0x46, false).unwrap();
        unsafe {
            assert_eq!(pause.u.ki.wVk, 0x13);
            assert_eq!(pause.u.ki.dwFlags & KEYEVENTF_SCANCODE, 0);
            assert_eq!(prtsc.u.ki.wVk, 0x2C);
            assert_eq!(prtsc.u.ki.dwFlags & KEYEVENTF_SCANCODE, 0);
        }
    }
}

