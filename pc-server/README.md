# TV Power PC Server (Windows & Linux)

A tiny, zero-dependency native Rust companion server that lets **TV Power** control your Windows or Linux PC's mouse and keyboard over Wi-Fi with sub-millisecond UDP pointer latency.

## Highlights

- **Tiny & lightweight:** Single standalone native binary (~340 KB on Windows, zero runtime or framework dependencies, <5 MB RAM).
- **Zero-admin by default:** Double-click `tvpower-server-windows-x86_64.exe` (Windows) or run the `.AppImage` / desktop app (Linux) — sits quietly in the taskbar/system tray with no admin privileges required.
- **Optional Login Screen & UAC Support:**
  - **Windows:** Click the tray icon → **Enable Login Screen & UAC Support (Install Service)** (one-time UAC prompt). Installs `TVPowerPcService` (`LocalSystem`) with a console desktop agent attaching to both `Default` and `Winlogon` secure desktops so your phone works before login and on UAC prompts, while keeping the tray icon alive (with 1-click **Uninstall Login Screen & UAC Service**).
  - **Linux:** Native `.deb`, Arch `.pkg.tar.zst`, and `.rpm` packages install `/usr/lib/udev/rules.d/99-tvpower-uinput.rules` and `tvpower-server.service` — enable login-screen & Wayland `/dev/uinput` support anytime with `sudo systemctl enable --now tvpower-server.service`.
- **Tray Controls & Diagnostics (Windows):** Always-on-top 6-digit PIN dialog, Start/Stop Server, Allow/Remove Windows Firewall Rules, and live Connection Logs viewer.

## Installing Prebuilt Packages

Download from the [GitHub Releases](../../releases/latest) page:

| Platform / Distro | Package | Install Command |
|---|---|---|
| **Windows 10/11** | `tvpower-server-windows-x86_64.exe` | Double-click to run (no install needed) |
| **Ubuntu / Debian / Mint / Pop!_OS** | `tvpower-server_<ver>_amd64.deb` | `sudo apt install ./tvpower-server_*_amd64.deb` |
| **Arch / Manjaro / EndeavourOS** | `tvpower-server-<ver>-1-x86_64.pkg.tar.zst` | `sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst` *(or `makepkg -si` using [PKGBUILD](packaging/arch/PKGBUILD))* |
| **Fedora / openSUSE / RHEL** | `tvpower-server-<ver>-1.x86_64.rpm` | `sudo dnf install ./tvpower-server-*.rpm` |
| **Any Linux Distro (Portable)** | `TVPower-Server-<ver>-x86_64.AppImage` | `chmod +x TVPower-Server-*.AppImage && ./TVPower-Server-*.AppImage` |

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
./packaging/build-linux-packages.sh 1.45.1 target/release/tvpower-server dist
```
