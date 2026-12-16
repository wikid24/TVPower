# TV Power PC Server (Windows & Linux)

A tiny, zero-dependency native Rust companion server that lets **TV Power** control your Windows or Linux PC's mouse and keyboard over Wi-Fi with sub-millisecond UDP pointer latency.

## Highlights

- **Tiny & lightweight:** Single standalone native binary (~250 KB on Windows, zero runtime or framework dependencies, <5 MB RAM).
- **Zero-admin by default:** Double-click `tvpower-server.exe` (Windows) or run `./tvpower-server` (Linux) — sits quietly in the taskbar/system tray with no admin privileges required.
- **Optional Login Screen & UAC Support:**
  - **Windows:** Right-click the tray icon and choose **Enable Login Screen & UAC Support (Install Service)** (one-time UAC prompt). Installs a `LocalSystem` Windows Service (`TVPowerPcService`) that spawns a desktop input agent attached to both the `Default` and `Winlogon` secure desktops, so your phone works before you log in and on UAC prompts.
  - **Linux:** Run `sudo ./tvpower-server --install-service` to install a `systemd` service + `/dev/uinput` rule that works across Wayland, X11, and GDM/SDDM/LightDM login screens.
- **Zero-lag transport:**
  - UDP `47890` — LAN auto-discovery (no manual IP typing required).
  - TCP `47891` (`TCP_NODELAY`) — 6-digit PIN pairing, persistent token auth, reliable clicks, keyboard shortcuts, and Unicode text.
  - UDP `47892` — 20-byte authenticated mouse movement & scroll datagrams with monotonic sequence filtering.
- **Secure LAN pairing:** First connection displays a single-use **6-digit PIN** in the taskbar notification & tray menu. Once paired, your phone reconnects silently with a 256-bit random token.

## Building

Requires Rust (`cargo`):

```bash
cd pc-server
cargo test
cargo build --release
```

Output binary:
- Windows: `pc-server/target/release/tvpower-server.exe`
- Linux: `pc-server/target/release/tvpower-server`

## CLI Flags

- *(no flags)* — Starts taskbar/tray app (zero-admin). If the Windows Service is already installed, automatically runs as a lightweight tray status/PIN companion.
- `--install-service` — Installs and starts the background system service for Login Screen & UAC support (opens Windows Firewall ports `47890/47891/47892` on Windows; writes `/etc/udev/rules.d/99-tvpower-uinput.rules` + `tvpower-server.service` on Linux).
- `--uninstall-service` — Removes the background system service.
- `--headless` *(Linux)* — Runs without a desktop tray icon (used by `systemd`).
