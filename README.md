<img src="screenshots/v6/banner.png" width="100%" alt="TV Power. A remote for LG webOS TVs, NVIDIA Shield, and PCs over Wi-Fi & Bluetooth.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
</p>

TV Power is a free, open source Android remote for **LG webOS TVs**, **NVIDIA Shield**, and **PCs over Wi-Fi or Bluetooth (Mouse & Keyboard)**. It controls your TV and Shield over your local network, wakes LG TVs from standby with Wake-on-LAN (with IR blaster fallback), connects to Windows and Linux PCs over Wi-Fi via a tiny ~340 KB native taskbar tray server (with optional Login Screen & UAC support), and also connects directly to Windows, macOS, or Linux PCs via native Bluetooth HID with no companion software required. No ads, no accounts, nothing tracked.

<p align="center">
  <img src="screenshots/v6/01_main_dark.png" width="24%" alt="The whole remote. One screen.">
  <img src="screenshots/v6/09_shield.png" width="24%" alt="NVIDIA Shield, right beside your TV.">
  <img src="screenshots/v6/11_pc_wifi.png" width="24%" alt="PC over Wi-Fi with zero-lag UDP trackpad & keyboard.">
  <img src="screenshots/v6/10_pc_bluetooth.png" width="24%" alt="Bluetooth PC trackpad & keyboard.">
</p>
<p align="center">
  <img src="screenshots/v6/02_tvs.png" width="24%" alt="Every TV, Shield, and PC in one place.">
  <img src="screenshots/v6/03_touchpad.png" width="24%" alt="Swipe like a trackpad.">
  <img src="screenshots/v6/04_keyboard.png" width="24%" alt="Type with your phone.">
  <img src="screenshots/v6/07_main_light.png" width="24%" alt="Eight themes. Or make your own.">
</p>

## Features

- **LG webOS TVs, NVIDIA Shield & PCs (Wi-Fi + Bluetooth) in one app**: Pair multiple TVs, Shields, and PCs, and switch between them in one tap from the quick-switch bar below the title. Color-coded **Wi-Fi** (green) and **Bluetooth** (blue) badges and icons make it obvious at a glance which connection transport you're using.
- **PC Mouse & Keyboard over Wi-Fi (Windows & Linux)** via the lightweight native Rust [TV Power PC Server](pc-server/README.md) (~340 KB single executable, zero dependencies):
  - **Zero-admin by default**: Double-click `tvpower-server-windows-x86_64-<version>.exe` (Windows) or run the Linux `.AppImage` / `.deb` / `.pkg.tar.zst` / `.rpm` package — sits quietly in the taskbar/system tray with no admin rights required.
  - **Sub-millisecond UDP pointer & scroll**: Uses UDP `47890` for LAN auto-discovery, TCP `47891` (`TCP_NODELAY`) for pairing/clicks/shortcuts/Unicode text, and 20-byte authenticated UDP `47892` datagrams for silky-smooth cursor motion.
  - **Always-on-top 6-digit PIN pairing**: First connection pops a clear dark-themed PIN window that stays visible until pairing completes or you dismiss it, then saves a 256-bit token for silent reconnects.
  - **Optional Login Screen & UAC Prompt Support**: Right-click the Windows tray icon → **Enable Login Screen & UAC Support (Install Service)** (one-time UAC elevation) to install `TVPowerPcService`, letting your phone control the **Windows Login Screen** and **UAC Secure Desktop prompts** while keeping the tray icon visible — with 1-click **Uninstall Login Screen & UAC Service** anytime. On Linux, `sudo ./tvpower-server --install-service` installs a `systemd` unit + `/dev/uinput` rule supporting Wayland, X11, and GDM/SDDM/LightDM login screens.
  - **Tray Controls & Diagnostics**: Start/Stop server directly from the tray menu, 1-click **Allow / Remove Windows Firewall Rules** (with automatic block detection), **Check for Updates…** (1-click self-update on Windows & Linux), and a live auto-refreshing **Connection Logs** viewer.
- **PC Mouse & Keyboard over Bluetooth** (native Android Bluetooth HID Device Profile, API 28+ — zero PC software required):
  - Connects directly to Windows, macOS, or Linux as a standard wireless Mouse & Keyboard.
- **Shared PC Remote Controls (both Wi-Fi & Bluetooth)**:
  - **Dedicated low-latency multi-touch trackpad**: Replaces TV/Shield controls with a full-area touchpad supporting 1-finger tap (left click), 2-finger tap (right click), 2-finger drag (vertical scroll & horizontal pan), pinch to zoom in/out (`Ctrl + Scroll`), and long-press drag-lock (move & drag, tap once to release).
  - **Simultaneous touchpad + inline keyboard with modifiers & special keys**: Keep the touchpad active above the Android keyboard, with tappable/lockable **`Ctrl`**, **`Shift`**, **`Alt`**, **`Win`**, repeatable **`← ↑ ↓ →`**, **`Tab`**, **`Esc`**, **`Bksp`**, **`Del`**, **`↵`**, and a collapsible **`Fn`** drawer (`F1`–`F12`, `Home`, `End`, `PgUp`, `PgDn`, `Ins`, `PrtSc`, `ScrLk`, `Pause`, `Caps`, `Menu`).
  - **Categorized shortcut bar (Custom Categories, Hide/Show & Drag-to-Reorder)**: Organized into **Shortcuts**, **Media** (`Prev`, `Play/Pause`, `Next`, `Mute`, `Vol+/Vol-`), **Display** (`PC Only`, `Duplicate`, `Extend`, `2nd Screen`), **Power** (`Wake on LAN` with auto MAC discovery, `Lock`, `Sleep`, `Screen Off`, `Reboot`, `Power Off`), plus any custom categories you create — with per-category **Hide/Show**, collapsible indented shortcut management and drag-to-reorder categories & shortcuts across categories in Settings, **Reset Default Categories**, 1-tap collapse for a full-screen trackpad, and **Small / Medium / Large** button sizing.
- **Works on every LG webOS version**, including 2025 and 2026 sets (webOS 25 and 26).
- **NVIDIA Shield remote** (Android TV Remote v2 + native Shield companion port `8987`, no Network Debugging required): Power, Touchpad & D-pad (hold-to-repeat + long-press OK & reliable Back in Kodi), Home, Back, Android TV Settings, Volume/Mute, live Keyboard text entry, merged Play/Pause + Rewind/Forward media controls, and real installed app shortcuts.
- **App shortcuts (Compact Icons or Large Buttons)**: Up to eight shortcuts per TV or Shield, with Compact Icons or Large Buttons selectable in Settings.
- **Power, Volume & Brightness controls**: Wake-on-LAN turns LG TVs on from standby (with long-press IR fallback). Volume buttons and the LG TV brightness slider can each be shown or hidden in Settings, and volume/brightness swipe can be toggled off to prevent accidental jumps.
- **Touchpad** (LG TV & NVIDIA Shield): Tap once to open a full-screen touchpad (or swap it in for the D-pad in Settings). On NVIDIA Shield, drives the native on-screen mouse cursor with multi-touch scroll, 2-finger right click, and Left/Right mouse buttons.
- **Media keys, Numpad & TV Controls**: LG TV color keys, full numpad, Picture/Sound/Input pickers, Screen Off, and Home screen widgets for Power, Screen Off, OK, and app shortcuts.
- **Themes**: Dark, Light, Nord, Dracula, Catppuccin, Monokai, One Light and Solarized Light, plus a custom theme editor with live preview.
- **Service remote** (LG TVs, Settings › Advanced): EZ-Adjust and IN-Start over IR or Wi-Fi.
- **Built-in update checker**: Check for new GitHub Releases and download/install updates directly inside the Android app (**Settings › Check for updates**) and from the Windows/Linux PC Server tray menu or `--update` CLI flag.
- **Keep screen on** for a spare phone used as a dedicated remote, with an OLED burn-in warning.

## Download

Grab the latest builds from the [Latest Release](../../releases/latest) page *(each release bundles both the Android app `v1.x` and PC Server `v2.x` together, while each app's auto-updater tracks only its own independent version)*:

- **Android App:** `tvpower-android-<version>.apk` (you may need to allow installing from unknown sources).
- **Windows PC Server:** `tvpower-server-windows-x86_64-<version>.exe` (single standalone executable, no installer or admin rights needed).
- **Linux PC Server:**
  - **Ubuntu / Debian / Mint / Pop!_OS:** `tvpower-server_<version>_amd64.deb` (`sudo apt install ./tvpower-server_*_amd64.deb`)
  - **Arch / Manjaro / EndeavourOS:** `tvpower-server-<version>-1-x86_64.pkg.tar.zst` (`sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst`) — or build with [PKGBUILD](pc-server/packaging/arch/PKGBUILD)
  - **Fedora / openSUSE / RHEL:** `tvpower-server-<version>-1.x86_64.rpm` (`sudo dnf install ./tvpower-server-*.rpm`)
  - **Any Linux Distro (portable, zero-admin):** `TVPower-Server-<version>-x86_64.AppImage` (`chmod +x` and run)

## Setup

### PC over Wi-Fi (Windows & Linux)
1. **Windows:** Download and run `tvpower-server-windows-x86_64-<version>.exe`. A TV Power remote icon appears in your taskbar tray (no admin rights needed).
   - *Windows Firewall:* Allow access if prompted, or click the tray icon → **Allow Through Windows Firewall** (and **Remove Windows Firewall Rules** anytime).
   - *Optional Login Screen & UAC support:* Click the tray icon → **Enable Login Screen & UAC Support (Install Service)** (uninstallable anytime from the tray menu).
2. **Linux:** Install the package for your distro (`.deb`, `.pkg.tar.zst`, `.rpm`) and launch **TV Power PC Server** from your application menu, or run the portable `.AppImage` with no root required.
   - *Optional Login Screen & Wayland `/dev/uinput` service:* Run `sudo systemctl enable --now tvpower-server.service` (installed automatically by the `.deb`, `.pkg.tar.zst`, and `.rpm` packages).
3. In TV Power on your phone, tap the device name at the top (or **Settings › Add TV, Shield, or PC**). Your PC appears automatically in the network scan (or enter its IP manually with **PC (Wi-Fi)** selected).
4. Enter the **6-digit PIN** shown in the popup window on your PC and give the PC a name.

### PC over Bluetooth (Mouse & Keyboard)
1. Tap the device name at the top (or **Settings › Add TV, Shield, or PC**) and tap **Connect PC via Bluetooth**.
2. Tap **Scan for PCs** (or **Make Discoverable** and search for `TV Power Remote` from your PC's Bluetooth settings) and accept the pairing prompt on both devices.
3. Give your PC a name — Windows, macOS, or Linux will automatically install it as a standard Bluetooth Mouse & Keyboard with no extra PC software needed.

*(If your phone was previously paired to the PC via Android's system Bluetooth menu, remove/unpair it on both devices first and pair from inside TV Power so the PC installs the Mouse & Keyboard HID driver.)*

### LG webOS TV
1. Put the phone on the same network as the TV (a TV connected to the phone's own hotspot works too).
2. Open the app — it discovers LG TVs automatically.
3. Tap your TV, accept the pairing prompt on the TV screen, and give it a name.

If the TV sits on another VLAN, use **Enter IP address manually** (TCP port `3001` must be reachable). For Wake-on-LAN, enable **Turn on via Wi-Fi** (Settings › General › Devices › External Devices › TV On With Mobile; on 2025+ sets Support › IP control settings › Wake on LAN) and Quick Start+ / Always Ready.

### NVIDIA Shield
1. Make sure your phone and NVIDIA Shield are on the same local network.
2. Tap the device name at the top (or **Settings › Add TV, Shield, or PC**) and select your Shield (or enter its IP manually with **Shield** selected).
3. Enter the 6-character pairing code shown on your TV screen and give it a name.
4. Accept the one-time **Enable Native Shield Controls** PIN prompt for native key events, mouse cursor, Settings launch, and installed app shortcuts.

No Developer Options or Network Debugging mode is required.

## Requirements

- **LG webOS TV** and/or **NVIDIA Shield** on the same local network.
- **Wi-Fi PC mode:** Windows 10/11 or Linux PC running `tvpower-server` on the same local network.
- **Bluetooth PC mode:** Bluetooth-capable PC (Windows 10/11, macOS, Linux) with an Android 9+ phone.
- An IR blaster on the phone is optional; it backs the LG power fallback and IR service remote.

## Build from source

### Android app
```bash
./gradlew assembleDebug
```
Requires JDK 17 or newer. `tools/faketv` is a fake webOS TV for developing against an emulator without a real set.

### PC Companion Server (Windows & Linux)
```bash
cd pc-server
cargo test
cargo build --release
```
Requires Rust (`cargo`). Outputs a standalone zero-dependency binary at `pc-server/target/release/tvpower-server` (`.exe` on Windows). See [pc-server/README.md](pc-server/README.md) for CLI flags and service setup.

## Disclaimer

TV Power is an independent hobby project. It is not affiliated with, endorsed by, or connected to LG Electronics or NVIDIA. LG and webOS are trademarks of LG Electronics Inc.
