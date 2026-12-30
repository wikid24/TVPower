# TV Power PC Server (Windows, Linux & macOS)

A tiny, zero-dependency native Rust companion server that lets **TV Power** control your Windows, Linux, or macOS computer's mouse and keyboard over Wi-Fi with sub-millisecond UDP pointer latency.

> Looking for the full Android + PC feature walkthrough (Trackpad gestures, Air Mouse, Couch Remote, HDMI Link, Widgets)? See the **[TV Power User Guide](../docs/USER_GUIDE.md)**.

## Highlights

- **Tiny & lightweight:** Single standalone native binary (~621 KB on Windows, zero runtime or framework dependencies, minimal RAM across User Mode and Windows Service processes).
- **Encrypted LAN transport:** Zero-dependency RFC 8439 **ChaCha20-Poly1305 AEAD** TCP encryption, HMAC-SHA256 challenge-response authentication with V2 downgrade pinning, and HMAC-authenticated UDP motion/gamepad datagrams (zero re-pairing required).
- **Encrypted Clipboard, Link & File Sharing (v2.7.0+):** Two-way plain-text clipboard sync (60 KB cap, never logs clipboard text), safe `http`/`https` URL opening, and SHA-256-verified multi-file transfers into a user-configurable Share Folder (defaults to `<Downloads>/TVPower`) with atomic `.part` writes, free-space headroom checks, dead-peer stall recovery, desktop notifications, and 1-click **Disable Sharing** (or `--disable-sharing` / `--share-dir <PATH>` CLI overrides).
- **Zero-admin by default:** Double-click `tvpower-server-windows-x86_64-<ver>.exe` (Windows) or run the `.AppImage` / desktop app (Linux) — sits quietly in the taskbar/system tray with no admin privileges required.
- **Optional One-Time Service Setup (Full System Control):**
  - **Windows:** Accept the brief first-run prompt or click the tray icon → **Install Windows Service (One-Time Setup)**. This asks for admin permission once and then runs automatically on every boot with no further prompts, allowing your phone to control apps that require administrator rights, UAC admin prompts, and the Windows login screen while automatically keeping the non-elevated taskbar tray icon alive via a built-in watchdog (with 1-click **Uninstall Windows Service**).
  - **Linux:** Native `.deb`, Arch `.pkg.tar.zst`, and `.rpm` packages install `/usr/lib/udev/rules.d/99-tvpower-uinput.rules` and `tvpower-server.service` — enable system-wide Wayland/X11 `/dev/uinput` support anytime with `sudo systemctl enable --now tvpower-server.service`.
- **Audio Output Switcher, Now Playing & Hybrid Gamepad:** Switch default Windows Core Audio / macOS CoreAudio / Linux PipeWire & PulseAudio playback outputs with live volume/mute sync, stream live Now Playing metadata (WinRT GSMTC on Windows, `playerctl` on Linux), and use your phone as a virtual Xbox 360 controller (optional ViGEmBus driver on Windows, built-in `/dev/uinput` on Linux) or zero-driver KB+Mouse gamepad (all OSes including macOS).
- **Hardware-level keyboard & fast text editing:** Uses PS/2 hardware scan codes (Windows), CoreGraphics `kVK_*` + Unicode injection (macOS), and `uinput`/`XTest` (Linux) with live Caps Lock & Scroll Lock state streaming, simultaneous key holds (`OP_KEY_STATE`), and paced batched cursor/backspace repeats (`OP_KEY_REPEAT`).
- **Tray Controls, Localization, Pairing Protection & Diagnostics:** Automatic English & French localization across Windows, macOS, and Linux, reorganized tray/menu-bar menus with PC IP & ViGEmBus status, auto-closing 6-digit PIN dialog with **Decline (15m)**, **Lock New Pairings**, per-IP rate limiting, fullscreen focus protection, Start/Stop Server, Allow/Remove Windows Firewall Rules, Start on Boot/Login, Check for Updates, and live Connection Logs viewer.

## Installing Prebuilt Packages

Download from the [GitHub Releases](https://github.com/wikid24/TVPower/releases/latest) page:

| Platform / Distro | Package | Install Command |
|---|---|---|
| **Windows 10/11** | `tvpower-server-windows-x86_64-<ver>.exe` | Double-click to run (no install needed) |
| **macOS 11+ (Apple Silicon & Intel, Beta)** | `TVPower-Server-<ver>-macos-universal.dmg` | Open `.dmg` and drag **TVPower Server.app** to **Applications** *(see macOS first-run notes below)* |
| **macOS CLI / Headless (Beta)** | `tvpower-server-macos-universal-<ver>.tar.gz` | Extract and run `./tvpower-server` or `./tvpower-server --headless` |
| **Ubuntu / Debian / Mint / Pop!_OS** | `tvpower-server_<ver>_amd64.deb` | `sudo apt install ./tvpower-server_*_amd64.deb` |
| **Arch / Manjaro / EndeavourOS** | `tvpower-server-<ver>-1-x86_64.pkg.tar.zst` | `sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst` *(or `makepkg -si` using [PKGBUILD](packaging/arch/PKGBUILD))* |
| **Fedora / openSUSE / RHEL** | `tvpower-server-<ver>-1.x86_64.rpm` | `sudo dnf install --nogpgcheck ./tvpower-server-*.rpm` |
| **Any Linux Distro (Portable)** | `TVPower-Server-<ver>-x86_64.AppImage` | `chmod +x TVPower-Server-*.AppImage && ./TVPower-Server-*.AppImage` |

### macOS First-Run Notes (Beta)
- **Gatekeeper (unsigned build):** Because the macOS Universal binary is ad-hoc signed rather than Apple-notarized, run `xattr -dr com.apple.quarantine "/Applications/TVPower Server.app"` (or Right-click → **Open** / **System Settings › Privacy & Security › Open Anyway**) the first time you launch it.
- **Accessibility Permission:** macOS requires explicit Accessibility permission before any app can move the cursor or type keys. On first launch, click the **TV Power** menu bar icon → **Open Accessibility Settings…** and enable **TVPower Server** under **System Settings › Privacy & Security › Accessibility**.
- **Local Network (macOS 15 Sequoia+):** Allow Local Network access when prompted so TV Power on your phone can discover your Mac over Wi-Fi.
- **Start at Login:** Click the menu bar icon → **Start at Login (Install Agent)** (or run `tvpower-server --install-service`) to register a user `launchd` LaunchAgent (`~/Library/LaunchAgents/com.nic.tvpower.server.plist`).
- **Feature notes:** Mouse, keyboard, Unicode text, media keys, system sleep/lock/display-off, CoreAudio volume & output switcher, and `/Applications` + Steam app launcher work natively. Virtual Xbox 360 gamepad emulation is not available on macOS (Apple restricts virtual HID gamepads to DriverKit entitlements); use **Keyboard + Mouse** gamepad mode instead.

**Windows Service location:** If you enable the optional Windows Service, the executable is installed to `C:\ProgramData\TVPowerServer\tvpower-server.exe` (registered as `TVPowerPcService`), and you can delete the downloaded `.exe` afterwards.

> **Why no Flatpak?** Flatpak's sandbox (`bwrap`) blocks kernel `/dev/uinput` virtual input devices and `systemd` login-screen service installation, which are required for Wayland, X11, and display-manager login screen control. Native `.deb`, `.pkg.tar.zst`, `.rpm`, and portable `.AppImage` packages work without sandbox restrictions.

## Building from Source

Requires Rust (`cargo`):

```bash
cd pc-server
cargo test
cargo build --release
```

To build all Linux packages locally on Ubuntu/Debian:
```bash
./packaging/build-linux-packages.sh 2.7.3 target/release/tvpower-server dist
```
