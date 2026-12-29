//! Win32 FFI types, constants, extern blocks, and UTF-16 helpers.

#![allow(non_snake_case, non_camel_case_types, dead_code, clippy::upper_case_acronyms)]

use core::ffi::c_void;

pub(super) const SERVICE_NAME: &str = "TVPowerPcService";
pub(super) const SERVICE_DISPLAY: &str = "TV Power PC Remote Service";
pub(super) const STATUS_IPC_PORT: u16 = 47893;

// ── Win32 FFI ────────────────────────────────────────────────────────────────

pub(super) type HWND = *mut c_void;
pub(super) type HINSTANCE = *mut c_void;
pub(super) type HICON = *mut c_void;
pub(super) type HMENU = *mut c_void;
pub(super) type HBRUSH = *mut c_void;
pub(super) type HBITMAP = *mut c_void;
pub(super) type HDC = *mut c_void;
pub(super) type HANDLE = *mut c_void;
pub(super) type HDESK = *mut c_void;
pub(super) type SC_HANDLE = *mut c_void;
pub(super) type SERVICE_STATUS_HANDLE = *mut c_void;
pub(super) type HKEY = *mut c_void;
pub(super) type WPARAM = usize;
pub(super) type LPARAM = isize;
pub(super) type LRESULT = isize;
pub(super) type BOOL = i32;

pub(super) const INPUT_MOUSE: u32 = 0;
pub(super) const INPUT_KEYBOARD: u32 = 1;

pub(super) const MOUSEEVENTF_MOVE: u32 = 0x0001;
pub(super) const MOUSEEVENTF_LEFTDOWN: u32 = 0x0002;
pub(super) const MOUSEEVENTF_LEFTUP: u32 = 0x0004;
pub(super) const MOUSEEVENTF_RIGHTDOWN: u32 = 0x0008;
pub(super) const MOUSEEVENTF_RIGHTUP: u32 = 0x0010;
pub(super) const MOUSEEVENTF_MIDDLEDOWN: u32 = 0x0020;
pub(super) const MOUSEEVENTF_MIDDLEUP: u32 = 0x0040;
pub(super) const MOUSEEVENTF_WHEEL: u32 = 0x0800;
pub(super) const MOUSEEVENTF_HWHEEL: u32 = 0x1000;
pub(super) const WHEEL_DELTA: i32 = 120;

pub(super) const KEYEVENTF_EXTENDEDKEY: u32 = 0x0001;
pub(super) const KEYEVENTF_KEYUP: u32 = 0x0002;
pub(super) const KEYEVENTF_UNICODE: u32 = 0x0004;
pub(super) const KEYEVENTF_SCANCODE: u32 = 0x0008;

/// Hold duration for discrete key taps/combos so polling apps & games reliably see every press.
pub(super) const KEY_HOLD_MS: u64 = 40;
/// Brief settle pause around extra modifiers so combos register cleanly everywhere.
pub(super) const MOD_SETTLE_MS: u64 = 12;
/// Hold duration for discrete mouse clicks.
pub(super) const MOUSE_CLICK_HOLD_MS: u64 = 25;

pub(super) const VK_CAPITAL: u16 = 0x14;

pub(super) const WM_DESTROY: u32 = 0x0002;
pub(super) const WM_SIZE: u32 = 0x0005;
pub(super) const WM_PAINT: u32 = 0x000F;
pub(super) const WM_CLOSE: u32 = 0x0010;
pub(super) const WM_ENDSESSION: u32 = 0x0016;
pub(super) const WM_SETFONT: u32 = 0x0030;
pub(super) const WM_SETICON: u32 = 0x0080;
pub(super) const WM_KEYDOWN: u32 = 0x0100;
pub(super) const WM_COMMAND: u32 = 0x0111;
pub(super) const WM_TIMER: u32 = 0x0113;
pub(super) const WM_USER: u32 = 0x0400;
pub(super) const WM_TRAYICON: u32 = WM_USER + 1;
pub(super) const WM_NOTIFY_PIN: u32 = WM_USER + 2;
pub(super) const WM_CLIENT_CONNECTED: u32 = WM_USER + 3;
pub(super) const WM_REFRESH_TRAY: u32 = WM_USER + 4;
pub(super) const WM_QUIT_FOR_UPDATE: u32 = WM_USER + 5;
pub(super) const WM_CLOSE_PIN: u32 = WM_USER + 6;
pub(super) const WM_LBUTTONUP: u32 = 0x0202;
pub(super) const WM_RBUTTONUP: u32 = 0x0205;
pub(super) const WM_LBUTTONDBLCLK: u32 = 0x0203;
pub(super) const WM_CONTEXTMENU: u32 = 0x007B;

pub(super) const NIM_ADD: u32 = 0x00000000;
pub(super) const NIM_MODIFY: u32 = 0x00000001;
pub(super) const NIM_DELETE: u32 = 0x00000002;
pub(super) const NIF_MESSAGE: u32 = 0x00000001;
pub(super) const NIF_ICON: u32 = 0x00000002;
pub(super) const NIF_TIP: u32 = 0x00000004;
pub(super) const NIF_INFO: u32 = 0x00000010;
pub(super) const NIIF_INFO: u32 = 0x00000001;

pub(super) const MF_STRING: u32 = 0x00000000;
pub(super) const MF_GRAYED: u32 = 0x00000001;
pub(super) const MF_CHECKED: u32 = 0x00000008;
pub(super) const MF_SEPARATOR: u32 = 0x00000800;
pub(super) const TPM_RIGHTBUTTON: u32 = 0x0002;
pub(super) const TPM_BOTTOMALIGN: u32 = 0x0020;

pub(super) const IDM_INSTALL_SERVICE: usize = 1001;
pub(super) const IDM_UNINSTALL_SERVICE: usize = 1002;
pub(super) const IDM_AUTOSTART: usize = 1003;
pub(super) const IDM_CLEAR_TOKENS: usize = 1004;
pub(super) const IDM_EXIT: usize = 1005;
pub(super) const IDM_FIX_FIREWALL: usize = 1006;
pub(super) const IDM_TOGGLE_SERVER: usize = 1007;
pub(super) const IDM_VIEW_LOGS: usize = 1008;
pub(super) const IDM_SHOW_PIN: usize = 1009;
pub(super) const IDM_REMOVE_FIREWALL: usize = 1010;
pub(super) const IDM_CHECK_UPDATES: usize = 1011;
pub(super) const IDM_TOGGLE_PAIR_LOCK: usize = 1012;
pub(super) const IDM_GAMEPAD_DRIVER: usize = 1013;
pub(super) const IDM_DISABLE_SHARING: usize = 1014;
pub(super) const IDM_OPEN_SHARE_FOLDER: usize = 1015;
pub(super) const IDM_CHOOSE_SHARE_FOLDER: usize = 1016;
pub(super) const IDM_CANCEL_TRANSFER_CUR: usize = 1017;
pub(super) const IDM_CANCEL_TRANSFER_ALL: usize = 1018;

pub(super) const IDC_PIN_DISMISS: usize = 2001;
pub(super) const IDC_PIN_DECLINE: usize = 2002;
pub(super) const IDC_LOG_EDIT: usize = 3001;
pub(super) const IDC_LOG_REFRESH: usize = 3002;
pub(super) const IDC_LOG_COPY: usize = 3003;
pub(super) const IDC_LOG_CLEAR: usize = 3004;
pub(super) const IDC_LOG_CLOSE: usize = 3005;

pub(super) const WS_OVERLAPPEDWINDOW: u32 = 0x00CF_0000;
pub(super) const WS_POPUP: u32 = 0x8000_0000;
pub(super) const WS_CHILD: u32 = 0x4000_0000;
pub(super) const WS_VISIBLE: u32 = 0x1000_0000;
pub(super) const WS_CAPTION: u32 = 0x00C0_0000;
pub(super) const WS_SYSMENU: u32 = 0x0008_0000;
pub(super) const WS_VSCROLL: u32 = 0x0020_0000;
pub(super) const WS_HSCROLL: u32 = 0x0010_0000;
pub(super) const WS_TABSTOP: u32 = 0x0001_0000;
pub(super) const WS_EX_TOPMOST: u32 = 0x0000_0008;
pub(super) const WS_EX_CLIENTEDGE: u32 = 0x0000_0200;

pub(super) const ES_MULTILINE: u32 = 0x0004;
pub(super) const ES_AUTOVSCROLL: u32 = 0x0040;
pub(super) const ES_AUTOHSCROLL: u32 = 0x0080;
pub(super) const ES_READONLY: u32 = 0x0800;
pub(super) const BS_DEFPUSHBUTTON: u32 = 0x0001;
pub(super) const BS_PUSHBUTTON: u32 = 0x0000;

pub(super) const SW_HIDE: i32 = 0;
pub(super) const SW_SHOW: i32 = 5;
pub(super) const SW_RESTORE: i32 = 9;
pub(super) const SM_CXSCREEN: i32 = 0;
pub(super) const SM_CYSCREEN: i32 = 1;
pub(super) const DT_CENTER: u32 = 0x0001;
pub(super) const DT_SINGLELINE: u32 = 0x0020;
pub(super) const DT_VCENTER: u32 = 0x0004;
pub(super) const DT_WORDBREAK: u32 = 0x0010;
pub(super) const TRANSPARENT: i32 = 1;
pub(super) const CF_UNICODETEXT: u32 = 13;
pub(super) const GMEM_MOVEABLE: u32 = 0x0002;
pub(super) const VK_RETURN: usize = 0x0D;
pub(super) const VK_ESCAPE: usize = 0x1B;
pub(super) const EM_SETSEL: u32 = 0x00B1;
pub(super) const EM_SCROLLCARET: u32 = 0x00B7;
pub(super) const LOG_TIMER_ID: usize = 1;

pub(super) const MAXIMUM_ALLOWED: u32 = 0x0200_0000;
pub(super) const TOKEN_ALL_ACCESS: u32 = 0x000F_01FF;
pub(super) const SECURITY_IMPERSONATION: i32 = 2;
pub(super) const TOKEN_PRIMARY: i32 = 1;
pub(super) const TOKEN_SESSION_ID: i32 = 12;
pub(super) const CREATE_NO_WINDOW: u32 = 0x0800_0000;

pub(super) const SC_MANAGER_ALL_ACCESS: u32 = 0xF003F;
pub(super) const SERVICE_ALL_ACCESS: u32 = 0xF01FF;
pub(super) const SERVICE_QUERY_STATUS: u32 = 0x0004;
pub(super) const SERVICE_WIN32_OWN_PROCESS: u32 = 0x0000_0010;
pub(super) const SERVICE_AUTO_START: u32 = 0x0000_0002;
pub(super) const SERVICE_ERROR_NORMAL: u32 = 0x0000_0001;
pub(super) const SERVICE_CONTROL_STOP: u32 = 0x0000_0001;
pub(super) const SERVICE_CONTROL_SHUTDOWN: u32 = 0x0000_0005;
pub(super) const SERVICE_STOPPED: u32 = 1;
pub(super) const SERVICE_START_PENDING: u32 = 2;
pub(super) const SERVICE_STOP_PENDING: u32 = 3;
pub(super) const SERVICE_RUNNING: u32 = 4;
pub(super) const SERVICE_ACCEPT_STOP: u32 = 1;
pub(super) const SERVICE_ACCEPT_SHUTDOWN: u32 = 4;

pub(super) const HKEY_CURRENT_USER: HKEY = 0x8000_0001usize as HKEY;
pub(super) const HKEY_LOCAL_MACHINE: HKEY = 0x8000_0002usize as HKEY;
pub(super) const HKEY_USERS: HKEY = 0x8000_0003usize as HKEY;
pub(super) const KEY_SET_VALUE: u32 = 0x0002;
pub(super) const KEY_QUERY_VALUE: u32 = 0x0001;
pub(super) const KEY_ENUMERATE_SUB_KEYS: u32 = 0x0008;
pub(super) const REG_SZ: u32 = 1;

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct MOUSEINPUT {
    pub(super) dx: i32,
    pub(super) dy: i32,
    pub(super) mouseData: u32,
    pub(super) dwFlags: u32,
    pub(super) time: u32,
    pub(super) dwExtraInfo: usize,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct KEYBDINPUT {
    pub(super) wVk: u16,
    pub(super) wScan: u16,
    pub(super) dwFlags: u32,
    pub(super) time: u32,
    pub(super) dwExtraInfo: usize,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct HARDWAREINPUT {
    pub(super) uMsg: u32,
    pub(super) wParamL: u16,
    pub(super) wParamH: u16,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) union INPUT_UNION {
    pub(super) mi: MOUSEINPUT,
    pub(super) ki: KEYBDINPUT,
    pub(super) hi: HARDWAREINPUT,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct INPUT {
    pub(super) r#type: u32,
    pub(super) u: INPUT_UNION,
}

#[repr(C)]
pub(super) struct POINT {
    pub(super) x: i32,
    pub(super) y: i32,
}

#[repr(C)]
pub(super) struct MSG {
    pub(super) hwnd: HWND,
    pub(super) message: u32,
    pub(super) wParam: WPARAM,
    pub(super) lParam: LPARAM,
    pub(super) time: u32,
    pub(super) pt: POINT,
}

#[repr(C)]
pub(super) struct WNDCLASSW {
    pub(super) style: u32,
    pub(super) lpfnWndProc: Option<unsafe extern "system" fn(HWND, u32, WPARAM, LPARAM) -> LRESULT>,
    pub(super) cbClsExtra: i32,
    pub(super) cbWndExtra: i32,
    pub(super) hInstance: HINSTANCE,
    pub(super) hIcon: HICON,
    pub(super) hCursor: HICON,
    pub(super) hbrBackground: HBRUSH,
    pub(super) lpszMenuName: *const u16,
    pub(super) lpszClassName: *const u16,
}

#[repr(C)]
pub(super) struct NOTIFYICONDATAW {
    pub(super) cbSize: u32,
    pub(super) hWnd: HWND,
    pub(super) uID: u32,
    pub(super) uFlags: u32,
    pub(super) uCallbackMessage: u32,
    pub(super) hIcon: HICON,
    pub(super) szTip: [u16; 128],
    pub(super) dwState: u32,
    pub(super) dwStateMask: u32,
    pub(super) szInfo: [u16; 256],
    pub(super) uTimeoutOrVersion: u32,
    pub(super) szInfoTitle: [u16; 64],
    pub(super) dwInfoFlags: u32,
    pub(super) guidItem: [u8; 16],
    pub(super) hBalloonIcon: HICON,
}

#[repr(C)]
pub(super) struct ICONINFO {
    pub(super) fIcon: BOOL,
    pub(super) xHotspot: u32,
    pub(super) yHotspot: u32,
    pub(super) hbmMask: HBITMAP,
    pub(super) hbmColor: HBITMAP,
}

#[repr(C)]
pub(super) struct BITMAPINFOHEADER {
    pub(super) biSize: u32,
    pub(super) biWidth: i32,
    pub(super) biHeight: i32,
    pub(super) biPlanes: u16,
    pub(super) biBitCount: u16,
    pub(super) biCompression: u32,
    pub(super) biSizeImage: u32,
    pub(super) biXPelsPerMeter: i32,
    pub(super) biYPelsPerMeter: i32,
    pub(super) biClrUsed: u32,
    pub(super) biClrImportant: u32,
}

#[repr(C)]
pub(super) struct SERVICE_TABLE_ENTRYW {
    pub(super) lpServiceName: *mut u16,
    pub(super) lpServiceProc: Option<unsafe extern "system" fn(u32, *mut *mut u16)>,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct SERVICE_STATUS {
    pub(super) dwServiceType: u32,
    pub(super) dwCurrentState: u32,
    pub(super) dwControlsAccepted: u32,
    pub(super) dwWin32ExitCode: u32,
    pub(super) dwServiceSpecificExitCode: u32,
    pub(super) dwCheckPoint: u32,
    pub(super) dwWaitHint: u32,
}

#[repr(C)]
pub(super) struct STARTUPINFOW {
    pub(super) cb: u32,
    pub(super) lpReserved: *mut u16,
    pub(super) lpDesktop: *mut u16,
    pub(super) lpTitle: *mut u16,
    pub(super) dwX: u32,
    pub(super) dwY: u32,
    pub(super) dwXSize: u32,
    pub(super) dwYSize: u32,
    pub(super) dwXCountChars: u32,
    pub(super) dwYCountChars: u32,
    pub(super) dwFillAttribute: u32,
    pub(super) dwFlags: u32,
    pub(super) wShowWindow: u16,
    pub(super) cbReserved2: u16,
    pub(super) lpReserved2: *mut u8,
    pub(super) hStdInput: HANDLE,
    pub(super) hStdOutput: HANDLE,
    pub(super) hStdError: HANDLE,
}

#[repr(C)]
pub(super) struct PROCESS_INFORMATION {
    pub(super) hProcess: HANDLE,
    pub(super) hThread: HANDLE,
    pub(super) dwProcessId: u32,
    pub(super) dwThreadId: u32,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct RECT {
    pub(super) left: i32,
    pub(super) top: i32,
    pub(super) right: i32,
    pub(super) bottom: i32,
}

#[repr(C)]
pub(super) struct PAINTSTRUCT {
    pub(super) hdc: HDC,
    pub(super) fErase: BOOL,
    pub(super) rcPaint: RECT,
    pub(super) fRestore: BOOL,
    pub(super) fIncUpdate: BOOL,
    pub(super) rgbReserved: [u8; 32],
}

#[link(name = "user32")]
extern "system" {
    pub(super) fn SendInput(cInputs: u32, pInputs: *const INPUT, cbSize: i32) -> u32;
    pub(super) fn GetKeyState(nVirtKey: i32) -> i16;
    pub(super) fn OpenInputDesktop(dwFlags: u32, fInherit: BOOL, dwDesiredAccess: u32) -> HDESK;
    pub(super) fn SetThreadDesktop(hDesktop: HDESK) -> BOOL;
    pub(super) fn CloseDesktop(hDesktop: HDESK) -> BOOL;
    pub(super) fn RegisterClassW(lpWndClass: *const WNDCLASSW) -> u16;
    pub(super) fn RegisterWindowMessageW(lpString: *const u16) -> u32;
    pub(super) fn FindWindowW(lpClassName: *const u16, lpWindowName: *const u16) -> HWND;
    pub(super) fn CreateWindowExW(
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
    pub(super) fn DefWindowProcW(hWnd: HWND, msg: u32, wParam: WPARAM, lParam: LPARAM) -> LRESULT;
    pub(super) fn GetMessageW(lpMsg: *mut MSG, hWnd: HWND, wMsgFilterMin: u32, wMsgFilterMax: u32) -> BOOL;
    pub(super) fn TranslateMessage(lpMsg: *const MSG) -> BOOL;
    pub(super) fn DispatchMessageW(lpMsg: *const MSG) -> LRESULT;
    pub(super) fn PostQuitMessage(nExitCode: i32);
    pub(super) fn PostMessageW(hWnd: HWND, msg: u32, wParam: WPARAM, lParam: LPARAM) -> BOOL;
    pub(super) fn SendMessageW(hWnd: HWND, msg: u32, wParam: WPARAM, lParam: LPARAM) -> LRESULT;
    pub(super) fn DestroyWindow(hWnd: HWND) -> BOOL;
    pub(super) fn ShowWindow(hWnd: HWND, nCmdShow: i32) -> BOOL;
    pub(super) fn UpdateWindow(hWnd: HWND) -> BOOL;
    pub(super) fn SetWindowTextW(hWnd: HWND, lpString: *const u16) -> BOOL;
    pub(super) fn GetClientRect(hWnd: HWND, lpRect: *mut RECT) -> BOOL;
    pub(super) fn GetDlgItem(hDlg: HWND, nIDDlgItem: i32) -> HWND;
    pub(super) fn MoveWindow(hWnd: HWND, x: i32, y: i32, nWidth: i32, nHeight: i32, bRepaint: BOOL) -> BOOL;
    pub(super) fn GetSystemMetrics(nIndex: i32) -> i32;
    pub(super) fn InvalidateRect(hWnd: HWND, lpRect: *const RECT, bErase: BOOL) -> BOOL;
    pub(super) fn BeginPaint(hWnd: HWND, lpPaint: *mut PAINTSTRUCT) -> HDC;
    pub(super) fn EndPaint(hWnd: HWND, lpPaint: *const PAINTSTRUCT) -> BOOL;
    pub(super) fn FillRect(hDC: HDC, lprc: *const RECT, hbr: *mut c_void) -> i32;
    pub(super) fn DrawTextW(hdc: HDC, lpchText: *const u16, cchText: i32, lprc: *mut RECT, format: u32) -> i32;
    pub(super) fn SetTimer(hWnd: HWND, nIDEvent: usize, uElapse: u32, lpTimerFunc: Option<unsafe extern "system" fn(HWND, u32, usize, u32)>) -> usize;
    pub(super) fn KillTimer(hWnd: HWND, uIDEvent: usize) -> BOOL;
    pub(super) fn FlashWindow(hWnd: HWND, bInvert: BOOL) -> BOOL;
    pub(super) fn OpenClipboard(hWndNewOwner: HWND) -> BOOL;
    pub(super) fn EmptyClipboard() -> BOOL;
    pub(super) fn SetClipboardData(uFormat: u32, hMem: HANDLE) -> HANDLE;
    pub(super) fn CloseClipboard() -> BOOL;
    pub(super) fn CreatePopupMenu() -> HMENU;
    pub(super) fn AppendMenuW(hMenu: HMENU, uFlags: u32, uIDNewItem: usize, lpNewItem: *const u16) -> BOOL;
    pub(super) fn TrackPopupMenu(
        hMenu: HMENU,
        uFlags: u32,
        x: i32,
        y: i32,
        nReserved: i32,
        hWnd: HWND,
        prcRect: *const c_void,
    ) -> BOOL;
    pub(super) fn DestroyMenu(hMenu: HMENU) -> BOOL;
    pub(super) fn GetCursorPos(lpPoint: *mut POINT) -> BOOL;
    pub(super) fn SetForegroundWindow(hWnd: HWND) -> BOOL;
    pub(super) fn CreateIconIndirect(piconinfo: *const ICONINFO) -> HICON;
    pub(super) fn GetIconInfo(hIcon: HICON, piconinfo: *mut ICONINFO) -> BOOL;
    pub(super) fn DestroyIcon(hIcon: HICON) -> BOOL;
    pub(super) fn GetDC(hWnd: HWND) -> HDC;
    pub(super) fn ReleaseDC(hWnd: HWND, hDC: HDC) -> i32;
    pub(super) fn MessageBoxW(hWnd: HWND, lpText: *const u16, lpCaption: *const u16, uType: u32) -> i32;
    pub(super) fn LockWorkStation() -> BOOL;
}

#[link(name = "powrprof")]
extern "system" {
    pub(super) fn SetSuspendState(bHibernate: u8, bForce: u8, bWakeupEventsDisabled: u8) -> u8;
}

#[link(name = "gdi32")]
extern "system" {
    pub(super) fn CreateDIBSection(
        hdc: HDC,
        pbmi: *const BITMAPINFOHEADER,
        usage: u32,
        ppvBits: *mut *mut c_void,
        hSection: HANDLE,
        offset: u32,
    ) -> HBITMAP;
    pub(super) fn CreateBitmap(nWidth: i32, nHeight: i32, nPlanes: u32, nBitCount: u32, lpBits: *const c_void) -> HBITMAP;
    pub(super) fn CreateSolidBrush(color: u32) -> *mut c_void;
    pub(super) fn CreatePen(iStyle: i32, cWidth: i32, color: u32) -> *mut c_void;
    pub(super) fn CreateFontW(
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
    pub(super) fn SelectObject(hdc: HDC, h: *mut c_void) -> *mut c_void;
    pub(super) fn SetTextColor(hdc: HDC, color: u32) -> u32;
    pub(super) fn SetBkMode(hdc: HDC, mode: i32) -> i32;
    pub(super) fn RoundRect(hdc: HDC, left: i32, top: i32, right: i32, bottom: i32, width: i32, height: i32) -> BOOL;
    pub(super) fn DeleteObject(ho: *mut c_void) -> BOOL;
    pub(super) fn CreateCompatibleDC(hdc: HDC) -> HDC;
    pub(super) fn DeleteDC(hdc: HDC) -> BOOL;
    pub(super) fn GetObjectW(h: *mut c_void, c: i32, pv: *mut c_void) -> i32;
    pub(super) fn GetDIBits(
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
pub(super) struct BITMAP {
    pub(super) bmType: i32,
    pub(super) bmWidth: i32,
    pub(super) bmHeight: i32,
    pub(super) bmWidthBytes: i32,
    pub(super) bmPlanes: u16,
    pub(super) bmBitsPixel: u16,
    pub(super) bmBits: *mut c_void,
}

#[repr(C)]
pub(super) struct SHFILEINFOW {
    pub(super) hIcon: HICON,
    pub(super) iIcon: i32,
    pub(super) dwAttributes: u32,
    pub(super) szDisplayName: [u16; 260],
    pub(super) szTypeName: [u16; 80],
}

#[link(name = "ole32")]
extern "system" {
    pub(super) fn CoInitializeEx(pvReserved: *mut c_void, dwCoInit: u32) -> i32;
    pub(super) fn CoUninitialize();
}

#[link(name = "shell32")]
extern "system" {
    pub(super) fn Shell_NotifyIconW(dwMessage: u32, lpData: *const NOTIFYICONDATAW) -> BOOL;
    pub(super) fn SHQueryUserNotificationState(pquns: *mut u32) -> i32;
    pub(super) fn SHGetFileInfoW(
        pszPath: *const u16,
        dwFileAttributes: u32,
        psfi: *mut SHFILEINFOW,
        cbFileInfo: u32,
        uFlags: u32,
    ) -> usize;
    pub(super) fn ShellExecuteW(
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
    pub(super) fn WTSQueryUserToken(SessionId: u32, phToken: *mut HANDLE) -> BOOL;
}

#[link(name = "kernel32")]
extern "system" {
    pub(super) fn GetModuleHandleW(lpModuleName: *const u16) -> HINSTANCE;
    pub(super) fn GetCurrentProcess() -> HANDLE;
    pub(super) fn WTSGetActiveConsoleSessionId() -> u32;
    pub(super) fn CloseHandle(hObject: HANDLE) -> BOOL;
    pub(super) fn TerminateProcess(hProcess: HANDLE, uExitCode: u32) -> BOOL;
    pub(super) fn WaitForSingleObject(hHandle: HANDLE, dwMilliseconds: u32) -> u32;
    pub(super) fn SetPriorityClass(hProcess: HANDLE, dwPriorityClass: u32) -> BOOL;
    pub(super) fn SetProcessWorkingSetSize(
        hProcess: HANDLE,
        dwMinimumWorkingSetSize: usize,
        dwMaximumWorkingSetSize: usize,
    ) -> BOOL;
    pub(super) fn GlobalAlloc(uFlags: u32, dwBytes: usize) -> HANDLE;
    pub(super) fn GlobalLock(hMem: HANDLE) -> *mut c_void;
    pub(super) fn GlobalUnlock(hMem: HANDLE) -> BOOL;
    pub(super) fn GlobalFree(hMem: HANDLE) -> HANDLE;
}

/// Asks Windows to release cold startup/idle pages from this process's working set back to the
/// OS standby list, keeping resident RAM minimal without affecting hot input/network paths.
pub(crate) fn trim_working_set() {
    unsafe {
        SetProcessWorkingSetSize(GetCurrentProcess(), usize::MAX, usize::MAX);
    }
}

pub(super) const CREATE_UNICODE_ENVIRONMENT: u32 = 0x0000_0400;

#[link(name = "userenv")]
extern "system" {
    pub(super) fn CreateEnvironmentBlock(
        lpEnvironment: *mut *mut c_void,
        hToken: HANDLE,
        bInherit: BOOL,
    ) -> BOOL;
    pub(super) fn DestroyEnvironmentBlock(lpEnvironment: *mut c_void) -> BOOL;
}

#[link(name = "advapi32")]
extern "system" {
    pub(super) fn ImpersonateLoggedOnUser(hToken: HANDLE) -> BOOL;
    pub(super) fn RevertToSelf() -> BOOL;
    pub(super) fn OpenProcessToken(ProcessHandle: HANDLE, DesiredAccess: u32, TokenHandle: *mut HANDLE) -> BOOL;
    pub(super) fn DuplicateTokenEx(
        hExistingToken: HANDLE,
        dwDesiredAccess: u32,
        lpTokenAttributes: *const c_void,
        ImpersonationLevel: i32,
        TokenType: i32,
        phNewToken: *mut HANDLE,
    ) -> BOOL;
    pub(super) fn SetTokenInformation(
        TokenHandle: HANDLE,
        TokenInformationClass: i32,
        TokenInformation: *const c_void,
        TokenInformationLength: u32,
    ) -> BOOL;
    pub(super) fn CreateProcessAsUserW(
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
    pub(super) fn StartServiceCtrlDispatcherW(lpServiceStartTable: *const SERVICE_TABLE_ENTRYW) -> BOOL;
    pub(super) fn RegisterServiceCtrlHandlerW(
        lpServiceName: *const u16,
        lpHandlerProc: unsafe extern "system" fn(u32),
    ) -> SERVICE_STATUS_HANDLE;
    pub(super) fn SetServiceStatus(hServiceStatus: SERVICE_STATUS_HANDLE, lpServiceStatus: *const SERVICE_STATUS) -> BOOL;
    pub(super) fn OpenSCManagerW(lpMachineName: *const u16, lpDatabaseName: *const u16, dwDesiredAccess: u32) -> SC_HANDLE;
    pub(super) fn OpenServiceW(hSCManager: SC_HANDLE, lpServiceName: *const u16, dwDesiredAccess: u32) -> SC_HANDLE;
    pub(super) fn CreateServiceW(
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
    pub(super) fn StartServiceW(hService: SC_HANDLE, dwNumServiceArgs: u32, lpServiceArgVectors: *const *const u16) -> BOOL;
    pub(super) fn ControlService(hService: SC_HANDLE, dwControl: u32, lpServiceStatus: *mut SERVICE_STATUS) -> BOOL;
    pub(super) fn QueryServiceStatus(hService: SC_HANDLE, lpServiceStatus: *mut SERVICE_STATUS) -> BOOL;
    pub(super) fn DeleteService(hService: SC_HANDLE) -> BOOL;
    pub(super) fn CloseServiceHandle(hSCObject: SC_HANDLE) -> BOOL;
    pub(super) fn RegOpenKeyExW(hKey: HKEY, lpSubKey: *const u16, ulOptions: u32, samDesired: u32, phkResult: *mut HKEY) -> i32;
    pub(super) fn RegSetValueExW(
        hKey: HKEY,
        lpValueName: *const u16,
        Reserved: u32,
        dwType: u32,
        lpData: *const u8,
        cbData: u32,
    ) -> i32;
    pub(super) fn RegDeleteValueW(hKey: HKEY, lpValueName: *const u16) -> i32;
    pub(super) fn RegQueryValueExW(
        hKey: HKEY,
        lpValueName: *const u16,
        lpReserved: *mut u32,
        lpType: *mut u32,
        lpData: *mut u8,
        lpcbData: *mut u32,
    ) -> i32;
    pub(super) fn RegEnumKeyExW(
        hKey: HKEY,
        dwIndex: u32,
        lpName: *mut u16,
        lpcchName: *mut u32,
        lpReserved: *mut u32,
        lpClass: *mut u16,
        lpcchClass: *mut u32,
        lpftLastWriteTime: *mut c_void,
    ) -> i32;
    pub(super) fn RegCloseKey(hKey: HKEY) -> i32;
}

#[link(name = "shlwapi")]
extern "system" {
    pub(super) fn SHLoadIndirectString(
        pszSource: *const u16,
        pszOutBuf: *mut u16,
        cchOutBuf: u32,
        ppvReserved: *mut *mut c_void,
    ) -> i32;
}

pub(super) fn windows_root() -> std::path::PathBuf {
    std::env::var_os("SystemRoot")
        .map(std::path::PathBuf::from)
        .filter(|p| p.is_absolute())
        .unwrap_or_else(|| std::path::PathBuf::from(r"C:\Windows"))
}

pub(super) fn system32_exe(name: &str) -> std::path::PathBuf {
    windows_root().join("System32").join(name)
}

pub(crate) fn to_wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(core::iter::once(0)).collect()
}

pub(super) fn copy_wide_buf(dst: &mut [u16], src: &str) {
    dst.fill(0);
    for (i, u) in src.encode_utf16().take(dst.len().saturating_sub(1)).enumerate() {
        dst[i] = u;
    }
}

