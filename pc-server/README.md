# TV Power PC Server (Windows & Linux)

A tiny, zero-dependency native Rust companion server that lets **TV Power** control your Windows or Linux PC's mouse and keyboard over Wi-Fi with sub-millisecond UDP pointer latency.

> Looking for the full Android + PC feature walkthrough (Trackpad gestures, Air Mouse, Couch Remote, HDMI Link, Widgets)? See the **[TV Power User Guide](../docs/USER_GUIDE.md)**.

## Highlights

- **Tiny & lightweight:** Single standalone native binary (~527 KB on Windows, zero runtime or framework dependencies, minimal RAM across User Mode and Windows Service processes).
- **Encrypted LAN transport:** Zero-dependency RFC 8439 **ChaCha20-Poly1305 AEAD** TCP encryption, HMAC-SHA256 challenge-response authentication with V2 downgrade pinning, and HMAC-authenticated UDP motion/gamepad datagrams (zero re-pairing required).
- **Zero-admin by default:** Double-click `tvpower-server-windows-x86_64-<ver>.exe` (Windows) or run the `.AppImage` / desktop app (Linux) — sits quietly in the taskbar/system tray with no admin privileges required.
- **Optional One-Time Service Setup (Full System Control):**
  - **Windows:** Accept the brief first-run prompt or click the tray icon → **Install Windows Service (One-Time Setup)**. This asks for admin permission once and then runs automatically on every boot with no further prompts, allowing your phone to control apps that require administrator rights, UAC admin prompts, and the Windows login screen while automatically keeping the non-elevated taskbar tray icon alive via a built-in watchdog (with 1-click **Uninstall Windows Service**).
  - **Linux:** Native `.deb`, Arch `.pkg.tar.zst`, and `.rpm` packages install `/usr/lib/udev/rules.d/99-tvpower-uinput.rules` and `tvpower-server.service` — enable system-wide Wayland/X11 `/dev/uinput` support anytime with `sudo systemctl enable --now tvpower-server.service`.
- **Audio Output Switcher, Now Playing & Hybrid Gamepad:** Switch default Windows Core Audio / Linux PipeWire & PulseAudio playback outputs with live volume/mute sync, stream live Now Playing metadata (WinRT GSMTC on Windows, `playerctl` on Linux), and use your phone as a virtual Xbox 360 controller (optional ViGEmBus driver on Windows, built-in `/dev/uinput` on Linux) or zero-driver KB+Mouse gamepad.
- **Hardware-level keyboard & fast text editing:** Uses PS/2 hardware scan codes (Windows) and `uinput`/`XTest` (Linux) with live Caps Lock & Scroll Lock state streaming, simultaneous key holds (`OP_KEY_STATE`), and paced batched cursor/backspace repeats (`OP_KEY_REPEAT`).
- **Tray Controls, Localization, Pairing Protection & Diagnostics (Windows):** Automatic English & French localization, reorganized tray menu with ViGEmBus driver detection & download link, auto-closing 6-digit PIN dialog with **Decline (15m)**, **Lock New Pairings**, per-IP rate limiting, fullscreen focus protection, Start/Stop Server, Allow/Remove Windows Firewall Rules, Start on Windows Boot, Check for Updates, and live Connection Logs viewer.

## Installing Prebuilt Packages

Download from the [GitHub Releases](../../releases/latest) page:

| Platform / Distro | Package | Install Command |
|---|---|---|
| **Windows 10/11** | `tvpower-server-windows-x86_64-<ver>.exe` | Double-click to run (no install needed) |
| **Ubuntu / Debian / Mint / Pop!_OS** | `tvpower-server_<ver>_amd64.deb` | `sudo apt install ./tvpower-server_*_amd64.deb` |
| **Arch / Manjaro / EndeavourOS** | `tvpower-server-<ver>-1-x86_64.pkg.tar.zst` | `sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst` *(or `makepkg -si` using [PKGBUILD](packaging/arch/PKGBUILD))* |
| **Fedora / openSUSE / RHEL** | `tvpower-server-<ver>-1.x86_64.rpm` | `sudo dnf install --nogpgcheck ./tvpower-server-*.rpm` |
| **Any Linux Distro (Portable)** | `TVPower-Server-<ver>-x86_64.AppImage` | `chmod +x TVPower-Server-*.AppImage && ./TVPower-Server-*.AppImage` |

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
./packaging/build-linux-packages.sh 2.5.2 target/release/tvpower-server dist
```
