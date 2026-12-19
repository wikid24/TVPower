<img src="screenshots/v6/banner.png" width="100%" alt="TV Power — A remote for LG webOS TVs, Samsung Smart TVs, Android TV / Google TV, NVIDIA Shield, PCs, and Smart Lights over Wi-Fi & Bluetooth.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
</p>

**TV Power** is a free, open-source Android remote for **LG webOS TVs**, **Samsung Smart TVs**, **Android TV / Google TV**, **NVIDIA Shield**, **PCs (Wi-Fi & Bluetooth)**, and **Yeelight Smart Lights**. Control all of your devices from one fast, clean app — no ads, no accounts, nothing tracked.

<p align="center">
  <img src="screenshots/v6/01_main_dark.png" width="24%" alt="LG TV remote">
  <img src="screenshots/v6/12_samsung.png" width="24%" alt="Samsung Smart TV remote">
  <img src="screenshots/v6/09_shield.png" width="24%" alt="NVIDIA Shield remote">
  <img src="screenshots/v6/13_lights.png" width="24%" alt="Smart Lights & Groups">
</p>
<p align="center">
  <img src="screenshots/v6/11_pc_wifi.png" width="24%" alt="PC over Wi-Fi">
  <img src="screenshots/v6/10_pc_bluetooth.png" width="24%" alt="PC over Bluetooth">
  <img src="screenshots/v6/03_touchpad.png" width="24%" alt="Touchpad">
  <img src="screenshots/v6/07_main_light.png" width="24%" alt="Light and custom themes">
</p>

## Features

- **One instant remote for every device** — Pair multiple TVs, streaming boxes, and PCs, reorder or hide pills on the top quick-switch bar, and jump between remotes in a single tap with zero flicker.
- **LG & Samsung Smart TV Remotes** — Full Wi-Fi control for LG webOS (including 2025/2026 models) and Samsung Tizen (2016–2026) TVs with Wake-on-LAN, volume & brightness/channel sliders, keyboard typing, media & numpad keys, labeled app shortcuts, and home screen widgets.
- **Android TV, Google TV & NVIDIA Shield** — Works out of the box with Google TV Streamer, Sony Bravia, Onn, Chromecast, and NVIDIA Shield — plus Shield's native on-screen mouse cursor touchpad and full installed-app discovery.
- **D-pad, Touchpad & Swipe Pad** — Cycle on the fly between a classic D-pad, pointer touchpad, and eyes-free Swipe Pad gestures on any TV remote.
- **PC Mouse, Keyboard & Shortcuts (Bluetooth or Wi-Fi)** — Turn your phone into a responsive multi-touch trackpad and full PC keyboard (`Ctrl`, `Alt`, `Win`, `F1`–`F12`, phone volume buttons) with customizable shortcuts for media, display switching, and power actions. Connects directly over **Bluetooth** (Windows, macOS & Linux — no PC software needed) or over **Wi-Fi** with the lightweight [TV Power PC Server](pc-server/README.md).
- **Themes & Per-Device Identity** — 8 built-in themes plus a custom theme creator, per-device accent colors, and per-device layout preferences so you can tell which remote you're holding at a glance.
- **Account-Free Backup & Restore** — Export all devices, shortcuts, and custom themes to a portable `.tvpower` file (with optional AES-256-GCM passphrase encryption) to restore on any phone without an account or cloud login.
- **Smart Lights (Yeelight LAN)** — Optional local Wi-Fi control for Yeelight bulbs with room groups, brightness & color temperature sliders, and custom presets.

## Download

Grab the latest builds from the [Latest Release](../../releases/latest) page:

- **Android App:** `tvpower-android-<version>.apk`
- **Windows PC Server:** `tvpower-server-windows-x86_64-<version>.exe` *(run directly — no installer required)*
- **Linux PC Server:**
  - **Ubuntu / Debian / Mint / Pop!_OS:** `.deb` (`sudo apt install ./tvpower-server_*_amd64.deb`)
  - **Arch / Manjaro / EndeavourOS:** `.pkg.tar.zst` (`sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst`)
  - **Fedora / openSUSE / RHEL:** `.rpm` (`sudo dnf install ./tvpower-server-*.rpm`)
  - **Portable (any distro):** `.AppImage` (`chmod +x` and run)

## Quick Setup

### LG webOS TV
1. Connect your phone and TV to the same Wi-Fi network.
2. Open TV Power, tap your TV, and accept the pairing prompt on the TV screen.
3. *(Optional)* To turn the TV on from standby, enable **Turn on via Wi-Fi** (or **Wake on LAN**) and **Quick Start+** in your TV's settings.

### Samsung Smart TV
1. Connect your phone and Samsung TV to the same Wi-Fi network.
2. Open TV Power, tap your Samsung TV (or enter its IP under **Enter IP address manually › Samsung**), and select **Allow** on the TV screen.
3. *(Optional)* To wake the TV from standby, enable **Power On with Mobile** in your Samsung TV's Network settings.

### Android TV / Google TV & NVIDIA Shield
1. Connect your phone and TV or streaming box to the same Wi-Fi network.
2. Tap **Add TV, Shield, PC, or Lights**, select your device (NVIDIA Shield devices are automatically detected with mouse & app features enabled), and enter the 6-character pairing code shown on your TV.

### PC over Bluetooth
1. Tap the device name at the top → **Add TV, Shield, PC, or Lights** → **Connect PC via Bluetooth**.
2. Tap **Scan for PCs** (or make your phone discoverable from your PC's Bluetooth settings) and accept the pairing prompt on both devices.

*(If your phone was previously paired to the PC in Android's Bluetooth settings, unpair it on both devices first and pair from inside TV Power.)*

### PC over Wi-Fi
1. Download and run **TV Power PC Server** on your Windows or Linux PC (it sits quietly in your taskbar/system tray).
2. *(Recommended on Windows)* Accept the one-time **Install Windows Service** prompt so your phone can control elevated apps, UAC prompts, and the Windows login screen.
3. In TV Power on your phone, tap **Add TV, Shield, PC, or Lights**, select your PC, and enter the 6-digit PIN shown on your PC.

### Smart Lights (Yeelight LAN)
1. In the **Yeelight** app, open each bulb › **Settings › LAN Control** and turn it on.
2. In TV Power, tap **Add TV, Shield, PC, or Lights** and select **Smart Lights** to discover your bulbs and organize them into room groups.

## Build from Source

- **Android app** (JDK 17+): `./gradlew assembleDebug`
- **PC Server** (Rust): `cd pc-server && cargo build --release` *(see [pc-server/README.md](pc-server/README.md) for advanced options)*

## Disclaimer

TV Power is an independent hobby project and is not affiliated with, endorsed by, or connected to LG Electronics, Samsung Electronics, Google, Sony, NVIDIA, or Yeelight. LG, webOS, Samsung, Tizen, Android TV, Google TV, NVIDIA Shield, and Yeelight are trademarks of their respective owners.
