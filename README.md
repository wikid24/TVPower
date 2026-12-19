<img src="screenshots/v6/banner.png" width="100%" alt="TV Power — A remote for LG webOS TVs, Samsung Smart TVs, Android TV / Google TV, NVIDIA Shield, PCs, and Smart Lights over Wi-Fi & Bluetooth.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
</p>

**TV Power** is a free, open-source Android remote for **LG webOS TVs**, **Samsung Smart TVs**, **Android TV / Google TV**, **NVIDIA Shield**, **PCs (mouse & keyboard over Wi-Fi or Bluetooth)**, and **Smart Lights (Yeelight LAN, built on an extensible local smart-home architecture)**. Control all of your devices from one clean app — no ads, no accounts, nothing tracked.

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

- **All your devices in one app** — Pair multiple LG TVs, Samsung TVs, Android TVs / Google TVs, NVIDIA Shields, PCs, and Smart Lights, drag to reorder them left-to-right in Settings, hide or show individual devices on the top quick-switch pill bar, and switch between remotes instantly in one tap without flicker.
- **Portable Backup & Restore** — Back up all devices, shortcuts, smart lights, groups, presets, and custom themes to a single `.tvpower` file (with optional AES-256-GCM passphrase encryption) — no account or cloud login needed. Save or share the file, then restore from Setup, Settings, or by tapping any `.tvpower` file on a new phone, with 1-tap in-place re-pairing for Bluetooth PCs, NVIDIA Shield, and Android TV.
- **Smart Lights & Groups (Extensible Local Smart Home)** — Fast, 1-tap control for **Yeelight Wi-Fi bulbs** (UDP multicast auto-discovery + pooled local TCP control, no cloud or account required) built on a driver-based architecture ready for future local smart-home protocols.
  - Create groups instantly with default names, **drag & drop lights** into groups, between groups, or out of groups, and collapse the individual lights list once grouped.
  - Exposed **Brightness** and **Color Temperature (`1700K–6500K`)** sliders right on every group card, plus **per-group editable presets** (tap to apply, long-press to customize brightness/warmth/RGB color with live preview, or `+` to save your current look) and 1-tap inline renaming.
- **PC Mouse & Keyboard (Wi-Fi or Bluetooth)** — Use your phone as a responsive multi-touch trackpad (left/right click, two-finger scroll, pinch to zoom, long-press to drag, phone volume buttons for PC volume) with a keyboard that includes `Ctrl`, `Shift`, `Alt`, `Win`, arrow keys, `F1`–`F12`, live Caps Lock / Scroll Lock indicators, and fast cursor-aware mid-sentence editing.
  - **Over Wi-Fi (Windows & Linux):** Pairs with the lightweight [TV Power PC Server](pc-server/README.md) tray app for fast wireless control, display switching, and power actions.
  - **Over Bluetooth (Windows, macOS & Linux):** Connects directly as a wireless mouse and keyboard with no PC software needed.
- **Customizable PC Shortcuts** — Compact, hideable **Top Bar** paired with a draggable **`More ▾`** quick sheet containing **Media**, **Miscellaneous** (`Alt+Tab`, `Alt+F4`, `Task Mgr`, `Win+D`), **Display** (PC Only, Duplicate, Extend, Second Screen), **Power** (Wake-on-LAN, Lock, Sleep, Screen Off, Reboot, Power Off), and your own custom categories — all organized with one drag-to-move sheet and resizable buttons (`Small / Medium / Large`).
- **LG TV Remote** — Works across LG webOS TVs (including 2025/2026 models) with power on from standby, per-device volume and brightness controls, cycling **D-pad / Touchpad / Swipe Pad** navigation, keyboard, More Actions (`...`), media & numpad keys, labeled app shortcuts, and home screen widgets.
- **Samsung Smart TV Remote** — Works across Samsung Tizen TVs (2016–2026) with automatic discovery, one-tap pairing, Wake-on-LAN, Frame TV long-press full power-off, D-pad & **Swipe Pad** navigation, Source, Ambient/Art Mode, TV Guide, Channel +/-, Media, Colors, Numpad, Keyboard typing, and labeled app shortcuts.
- **Android TV / Google TV Remote** — Works out of the box with Google TV Streamer, Sony Bravia, Walmart Onn, Chromecast with Google TV, and other Android TV devices (D-pad & **Swipe Pad**, Power, Input, Volume, Channel +/-, live keyboard, playback controls, Settings, and labeled native app shortcuts — no companion app required).
- **NVIDIA Shield Remote** — Everything in Android TV plus Shield-exclusive native on-screen mouse cursor touchpad (cycling **D-pad / Touchpad / Swipe Pad**), full installed-app discovery, and direct package launching.
- **Themes & Per-Device Identity** — 8 built-in themes plus a streamlined custom theme creator with 1-tap presets and live preview, per-device controls (including independent Touchpad & Swipe Pad vibration toggles), themes, and accent colors (with optional OK button accent ring), organized Device vs. App Settings with an in-Settings profile switcher, interactive guided tour for every device type, and built-in update checks.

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

### Smart Lights (Yeelight LAN)
1. In the **Yeelight** app, open each bulb › **Settings › LAN Control** and turn it on.
2. In TV Power, tap the device name at the top → **Add TV, Shield, PC, or Lights** and tap the discovered **Smart Lights** entry (or tap **Add Smart Lights (Wi-Fi)** to scan or enter a bulb's IP on port `55443`).
3. Tap **`+ Group`** to create a room group, drag **`≡`** from any light onto the group card, and tap **`LIGHTS ▾`** to collapse the individual list when done.

### PC over Wi-Fi
1. Download and run **TV Power PC Server** on your Windows or Linux PC (it sits quietly in your taskbar/system tray).
2. *(Recommended on Windows)* Accept the one-time **Install Windows Service** prompt (or choose it anytime from the tray icon) so your phone can control apps that require administrator rights, UAC prompts, and the Windows login screen without ever asking for admin rights again.
3. In TV Power on your phone, tap the device name at the top → **Add TV, Shield, PC, or Lights** and select your PC.
4. Enter the 6-digit PIN shown on your PC and give it a name.

### PC over Bluetooth
1. Tap the device name at the top → **Add TV, Shield, PC, or Lights** → **Connect PC via Bluetooth**.
2. Tap **Scan for PCs** (or make your phone discoverable from your PC's Bluetooth settings) and accept the pairing prompt on both devices.

*(If your phone was previously paired to the PC in Android's Bluetooth settings, unpair it on both devices first and pair from inside TV Power.)*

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
2. Tap **Add TV, Shield, PC, or Lights**, select your device (NVIDIA Shield devices are automatically detected with mouse & app features enabled; Google TV Streamer, Sony Bravia, Onn, and others pair as Android TV), and enter the 6-character pairing code shown on your TV.

## Build from Source

- **Android app** (JDK 17+): `./gradlew assembleDebug`
- **PC Server** (Rust): `cd pc-server && cargo build --release` *(see [pc-server/README.md](pc-server/README.md) for advanced options)*

## Disclaimer

TV Power is an independent hobby project and is not affiliated with, endorsed by, or connected to LG Electronics, Samsung Electronics, Google, Sony, NVIDIA, or Yeelight. LG, webOS, Samsung, Tizen, Android TV, Google TV, NVIDIA Shield, and Yeelight are trademarks of their respective owners.
