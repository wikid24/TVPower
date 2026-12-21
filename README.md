<img src="docs/screenshots/banner.png" width="100%" alt="TV Power — A fast, ad-free Android remote for LG, Samsung, Sony, Vizio, Roku, Fire TV, Android TV, NVIDIA Shield, Kodi, Plex, Jellyfin, and PCs over Wi-Fi & Bluetooth.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
</p>

**TV Power** is a free, open-source Android remote for **LG webOS**, **Samsung Tizen**, **Sony Bravia**, **Vizio SmartCast**, **Roku**, **Amazon Fire TV**, **Android TV / Google TV**, **NVIDIA Shield**, **Kodi**, **Plex**, **Jellyfin**, and **PCs (Wi-Fi & Bluetooth)**. Control every screen in your living room from one fast, clean app — no ads, no accounts, nothing tracked.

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

- **One Instant Remote for Every TV, Streamer & Media Center** — Control **LG webOS**, **Samsung Tizen**, **Sony Bravia**, **Vizio SmartCast**, **Roku**, **Amazon Fire TV**, **Android TV / Google TV**, **NVIDIA Shield**, **Kodi**, **Plex**, and **Jellyfin** from a single app. Every remote adapts strictly to that device's real capabilities — with instant switching, Wake-on-LAN, direct phone keyboard typing, live HDMI input & Jellyfin player pickers, compact bottom-sheet Numpad, brand-accurate icons, and customizable per-device extra buttons (long-press any extra button, use the header device menu, or open Settings to hide extras you don't use).
- **Adaptive Portrait, Landscape & Tablet Layouts** — Rotate any phone for a zero-scroll 2-column remote layout or side-by-side PC trackpad + keyboard dock, with tablet-proportioned margins and touch targets on large screens and foldables.
- **Home-Screen Widgets & Floating QuickPad** — Control any TV, streamer, Kodi, or PC straight from your home screen with live connection dots. Customize **Shortcut Button**, **Remote Bar**, and **3×3 D-Pad Remote** widgets on a live drag-and-drop preview with brand-specific 1-tap actions (`Screen Off`, `Ambient Mode`, `Find Remote`, `Instant Replay`, `Captions/Subtitles`, `TV Guide`, `Channel +/−`, `Stop`), or pop up a floating trackpad, swipe pad, or TV/PC keyboard overlay without opening the full app.
- **D-Pad, Touchpad & Eyes-Free Swipe Pad** — Switch on the fly between a classic D-pad, pointer touchpad (including LG webOS and NVIDIA Shield's native on-screen mouse cursor), and eyes-free Swipe Pad gestures.
- **PC Trackpad, Keyboard, App Launcher & TV HDMI Auto-Switch** — Turn your phone into a low-latency multi-touch trackpad and full PC keyboard (`Ctrl`, `Alt`, `Win`, `F1`–`F12`, phone volume keys) with live drag-and-drop shortcut organization. Connect over **Bluetooth** (Windows, macOS & Linux — no PC software needed) or over **Wi-Fi** with the lightweight [TV Power PC Server](pc-server/README.md) to launch Windows apps & Steam games and automatically switch your TV to your PC's HDMI input.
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

### Sony Bravia TV
1. On your Sony TV, go to **Settings › Network › Home Network › IP Control › Authentication** and set **Pre-Shared Key** (e.g., `0000`).
2. In TV Power, tap **Add Device**, select your Sony Bravia TV, and enter your Pre-Shared Key.

### Vizio SmartCast TV
1. Connect your phone and Vizio TV to the same Wi-Fi network.
2. In TV Power, tap **Add Device**, select your Vizio TV, and enter the 4-digit PIN displayed on your TV screen.

### Roku TV & Streaming Devices
1. Connect your phone and Roku device to the same Wi-Fi network.
2. Open TV Power, tap **Add Device**, and select your Roku — no pairing code required.
3. *(If not discovered)* Ensure **Control by mobile apps** is set to **Default** or **Permissive** in **Roku Settings › System › Advanced system settings**.

### Amazon Fire TV
1. On your Fire TV, enable **Settings › My Fire TV › Developer Options › ADB Debugging**.
2. In TV Power, tap **Add Device**, select your Fire TV, and choose **Always allow** on the TV debugging prompt.

### Android TV / Google TV & NVIDIA Shield
1. Connect your phone and TV or streaming box to the same Wi-Fi network.
2. Tap **Add Device**, select your device (NVIDIA Shield devices are automatically detected with mouse & app features enabled), and enter the 6-character pairing code shown on your TV.

### Kodi Media Center
1. In Kodi, enable **Settings › Services › Control › Allow remote control via HTTP** (default port `8080`, optional username & password).
2. In TV Power, tap **Add Device**, select your Kodi instance (or enter `IP:port` manually), and sign in if you configured a password.

### Plex Player
1. Open the **Plex** app on your TV, NVIDIA Shield, or PC and make sure **Advertise as player** is enabled in Plex settings (default port `32500`).
2. In TV Power, tap **Add Device** and select your Plex player (or enter `IP:port` manually) — no password or cloud login required.

### Jellyfin Client
1. In TV Power, tap **Add Device**, select your local **Jellyfin** server (or enter `IP:port` manually, default port `8096`), and sign in with your Jellyfin username/password or API key.
2. Open the Jellyfin app on any TV, Shield, or PC — use the **Player** button on the remote to switch between active Jellyfin players anytime.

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

TV Power is an independent hobby project and is not affiliated with, endorsed by, or connected to LG Electronics, Samsung Electronics, Sony, Vizio, Roku, Amazon, Google, NVIDIA, Kodi, Plex, Jellyfin, or Yeelight. All brand names and trademarks belong to their respective owners.
