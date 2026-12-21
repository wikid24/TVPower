<img src="docs/screenshots/banner.png" width="100%" alt="TV Power — A fast, ad-free Android remote for LG, Samsung, Roku, Android TV, NVIDIA Shield, and PCs over Wi-Fi & Bluetooth.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
</p>

**TV Power** is a free, open-source Android remote for **LG webOS TVs**, **Samsung Smart TVs**, **Roku TVs & Streamers**, **Android TV / Google TV**, **NVIDIA Shield**, and **PCs (Wi-Fi & Bluetooth)**. Control every screen in your living room from one fast, clean app — no ads, no accounts, nothing tracked.

<p align="center">
  <img src="docs/screenshots/01_lg_remote.png" width="24%" alt="LG TV remote">
  <img src="docs/screenshots/02_samsung_remote.png" width="24%" alt="Samsung Smart TV remote">
  <img src="docs/screenshots/03_shield_remote.png" width="24%" alt="NVIDIA Shield and Android TV remote">
  <img src="docs/screenshots/04_widgets.png" width="24%" alt="Home-screen widgets and lock screen controls">
</p>
<p align="center">
  <img src="docs/screenshots/05_pc_wifi.png" width="24%" alt="PC over Wi-Fi">
  <img src="docs/screenshots/06_pc_bluetooth.png" width="24%" alt="PC over Bluetooth">
  <img src="docs/screenshots/07_touchpad.png" width="24%" alt="Touchpad and Swipe Pad">
  <img src="docs/screenshots/08_themes_light.png" width="24%" alt="Eight built-in themes and per-device accents">
</p>

## Features

- **One Instant Remote for Every TV & Streamer** — Control **LG webOS**, **Samsung Tizen**, **Roku**, **Android TV / Google TV** (Sony Bravia, Onn, Chromecast, Google TV Streamer), and **NVIDIA Shield** from a single app. Jump between devices in one tap with zero flicker, wake TVs over Wi-Fi (Wake-on-LAN), type directly from your phone keyboard, and launch apps with labeled shortcuts.
- **Home-Screen Widgets & Lock Screen Remote** — Control your TV or PC without even opening the app. Customize **Shortcut Button**, **Remote Bar**, and **3×3 D-Pad Remote** widgets right on a live drag-and-drop preview with adaptive button labels and instant TV input switching, pop up a floating trackpad/swipe pad/keyboard overlay over your launcher, or enable the strictly lock-screen-only **Lock Screen Remote** — which automatically hides when you leave home to save battery.
- **D-Pad, Touchpad & Eyes-Free Swipe Pad** — Switch on the fly between a classic D-pad, pointer touchpad (including NVIDIA Shield's native on-screen mouse cursor), and eyes-free Swipe Pad gestures. Your preferred pad automatically syncs to your widgets and quick controls.
- **PC Trackpad, Keyboard, App Launcher & TV HDMI Auto-Switch** — Turn your phone into a low-latency multi-touch trackpad and full PC keyboard (`Ctrl`, `Alt`, `Win`, `F1`–`F12`, phone volume keys) with live drag-and-drop shortcut organization. Connect over **Bluetooth** (Windows, macOS & Linux — no PC software needed) or over **Wi-Fi** with the lightweight [TV Power PC Server](pc-server/README.md) to also launch Windows apps & Steam games and automatically switch your TV to your PC's HDMI input.
- **Clean Themes & Per-Device Identity** — Choose from 8 built-in dark and light themes with per-device accent colors and layout preferences so you always know which remote you're holding at a glance.
- **Account-Free Backup & Restore** — Export your saved devices, shortcuts, and preferences to a portable `.tvpower` file (with optional AES-256-GCM passphrase encryption) to restore on any phone without an account or cloud login.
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

### Roku TV & Streaming Devices
1. Connect your phone and Roku device to the same Wi-Fi network.
2. Open TV Power, tap **Add Device**, and select your Roku — no pairing code required.
3. *(If not discovered)* Ensure **Control by mobile apps** is set to **Default** or **Permissive** in **Roku Settings › System › Advanced system settings**.

### Android TV / Google TV & NVIDIA Shield
1. Connect your phone and TV or streaming box to the same Wi-Fi network.
2. Tap **Add Device**, select your device (NVIDIA Shield devices are automatically detected with mouse & app features enabled), and enter the 6-character pairing code shown on your TV.

### PC over Bluetooth
1. Tap the device name at the top → **Add Device** → **Connect PC via Bluetooth**.
2. Tap **Scan for PCs** (or make your phone discoverable from your PC's Bluetooth settings) and accept the pairing prompt on both devices.

*(If your phone was previously paired to the PC in Android's Bluetooth settings, unpair it on both devices first and pair from inside TV Power.)*

### PC over Wi-Fi
1. Download and run **TV Power PC Server** on your Windows or Linux PC (it sits quietly in your taskbar/system tray).
2. *(Recommended on Windows)* Accept the one-time **Install Windows Service** prompt so your phone can control elevated apps, UAC prompts, and the Windows login screen.
3. In TV Power on your phone, tap **Add Device**, select your PC, and enter the 6-digit PIN shown on your PC.

### Smart Lights (Yeelight LAN)
1. In the **Yeelight** app, open each bulb › **Settings › LAN Control** and turn it on.
2. In TV Power, tap **Add Device** and select **Smart Lights** to discover your bulbs and organize them into room groups.

## Build from Source

- **Android app** (JDK 17+): `./gradlew assembleDebug`
- **PC Server** (Rust): `cd pc-server && cargo build --release` *(see [pc-server/README.md](pc-server/README.md) for advanced options)*

## Disclaimer

TV Power is an independent hobby project and is not affiliated with, endorsed by, or connected to LG Electronics, Samsung Electronics, Roku, Google, Sony, NVIDIA, or Yeelight. LG, webOS, Samsung, Tizen, Roku, Android TV, Google TV, NVIDIA Shield, and Yeelight are trademarks of their respective owners.
