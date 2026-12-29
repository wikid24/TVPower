<img src="docs/screenshots/banner.png" width="100%" alt="TV Power — A fast, ad-free Android remote for LG, Samsung, Sony, Vizio, Roku, Fire TV, Android TV, NVIDIA Shield, Kodi, Plex, Jellyfin, and PCs over Wi-Fi & Bluetooth.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
  <a href="docs/USER_GUIDE.md"><img src="https://img.shields.io/badge/docs-User%20Guide-2563eb" alt="User Guide"></a>
  <a href="docs/PRIVACY.md"><img src="https://img.shields.io/badge/privacy-Policy-16a34a" alt="Privacy Policy"></a>
</p>

**TV Power** is a free, open-source Android remote for **LG webOS**, **Samsung Tizen**, **Sony Bravia**, **Vizio SmartCast**, **Roku**, **Amazon Fire TV**, **Apple TV *(Beta)***, **Android TV / Google TV**, **NVIDIA Shield**, **Kodi**, **Plex**, **Jellyfin**, and **PCs (Wi-Fi & Bluetooth)**. Control every screen in your living room from one fast, clean app — no ads, no accounts, nothing tracked.

📖 **New to TV Power?** Read the full **[User Guide](docs/USER_GUIDE.md)** for a complete walkthrough of Air Mouse, PC Trackpad & Couch Remote, Widgets, QuickPad, Lock Screen Remote, Smart Lights, Themes, and `.tvpower` Backups.

https://github.com/user-attachments/assets/d669edcf-9562-4189-a24e-74f538547014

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

- **All your TVs, streamers & media centers** — One app that adapts its buttons, inputs, apps, voice search (NVIDIA Shield), **in-app Library Browser** with pinned quick-launch library shortcuts, **live Now Playing with interactive scrubbing & draggable Expanded Player** (collapsible movie/episode details, ±10s/+30s, Repeat/Shuffle), and **Subtitles & Audio Track Picker** with Kodi ±1 s / ±100 ms sync offset (Kodi, Plex & Jellyfin with LAN posters, search & 1-tap playback), plus **Volume Passthrough** (route any remote's volume & mute to another saved TV or PC).
- **D-Pad, Touchpad, Swipe Pad & Air Mouse** — Switch anytime between classic navigation, native cursors with a dedicated one-handed mouse scroll wheel (Right/Left/Both/Off), eyes-free gestures, and gyroscope Air Mouse aiming (LG, Shield & PC) with orientation lock, resizable thumb-reach Left/Right click zones, and automatic pause while typing.
- **PC over Bluetooth or Wi-Fi** — Multi-touch trackpad with integrated laptop-style Left/Right click zone, full keyboard, Couch Remote layout, **encrypted Share** (two-way plain-text Clipboard, Paste on PC, Open Links & background multi-file transfers to your PC's Share Folder), app/Steam launcher, Wi-Fi Audio Output Switcher, live Now Playing strip, Hybrid Gamepad mode (Xbox 360 & KB+Mouse), and automatic TV HDMI switching (via Bluetooth or [TV Power PC Server](pc-server/README.md)).
- **Home-screen widgets & floating QuickPad** — Three customizable widget styles with live connection dots, plus a Lock Screen Remote.
- **Portrait, landscape & tablet layouts** — Zero-scroll 2-column landscape remote and swappable left/right PC landscape view with inline Shortcuts & Apps, built-in Desktop Numpad, full F1–F12/Nav deck, and 2-row non-scrolling modifiers.
- **Themes, per-device identity & localization** — Eight dark and light themes with custom device accents, hideable extra buttons, and English & French localization with an in-app Language switcher.
- **Offline encrypted backup** — Move all devices and shortcuts to a new phone via a single `.tvpower` file, no account needed.
- **Smart Home (Home Assistant & Yeelight LAN)** — Local Wi-Fi control for Home Assistant lights, thermostats (target temp & HVAC modes), fans (speed %), blinds (Close/Stop/Open & position slider), switches, plugs, and scenes (mDNS discovery + Long-Lived Access Token) as well as Yeelight LAN bulbs, dynamic multi-device room groups with floating drag-and-drop grouping, warm-to-cool Kelvin spectrum color temperature slider, RGB swatches, and unified inline lighting presets.

## Download

Grab the latest builds from the [Latest Release](../../releases/latest) page:

- **Android App:** `tvpower-android-<version>.apk`
- **Windows PC Server:** `tvpower-server-windows-x86_64-<version>.exe` *(run directly — no installer required)*
- **macOS PC Server *(Beta, Apple Silicon & Intel)*:** `TVPower-Server-<version>-macos-universal.dmg` *(drag `TVPower Server.app` to Applications; CLI tarball `tvpower-server-macos-universal-<version>.tar.gz` also included)*
- **Linux PC Server:**
  - **Ubuntu / Debian / Mint / Pop!_OS:** `.deb` (`sudo apt install ./tvpower-server_*_amd64.deb`)
  - **Arch / Manjaro / EndeavourOS:** `.pkg.tar.zst` (`sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst`)
  - **Fedora / openSUSE / RHEL:** `.rpm` (`sudo dnf install --nogpgcheck ./tvpower-server-*.rpm`)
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

### Apple TV *(Beta)*
1. Connect your phone and Apple TV to the same Wi-Fi network, and make sure **Settings › AirPlay and Apple Home › Access** allows **Everyone on the Same Network**.
2. In TV Power, tap **Add Device**, select your discovered **Apple TV (Beta)** (or enter its IP under **Enter IP address manually › Apple TV (Beta)**), and enter the 4-digit PIN displayed on your TV screen.
3. *(Beta note)* Supports Companion Link navigation, Swipe Pad, OK tap vs long-press, volume (CEC/eARC/AirPlay), media skip, wake/sleep, installed app shortcuts, and live keyboard input. Companion pairing keys stay local to each phone (excluded from `.tvpower` backups) so multiple phones can pair independently. Community testing feedback on tvOS hardware is welcome!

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
1. Download and run **TV Power PC Server** on your Windows, macOS *(Beta)*, or Linux computer (it sits quietly in your taskbar, menu bar, or system tray).
2. *(Recommended on Windows)* Accept the one-time **Install Windows Service** prompt so your phone can control elevated apps, UAC prompts, and the Windows login screen. *(On macOS, grant **Accessibility** permission when prompted via the menu bar icon.)*
3. In TV Power on your phone, tap **Add Device**, select your PC/Mac, and enter the 6-digit PIN shown on screen.

### Smart Home (Home Assistant & Yeelight LAN)
- **Home Assistant:** In TV Power, tap **Add Device** and select your discovered **Home Assistant** server (or enter `IP:8123` / `homeassistant.local:8123` manually), paste a **Long-Lived Access Token** from Home Assistant **Profile › Security**, and choose the lights, thermostats, fans, blinds, switches, plugs, or scenes to import.
- **Yeelight LAN:** In the **Yeelight** app, open each bulb › **Settings › LAN Control** and turn it on. In TV Power, tap **Add Device** and select **Smart Home** to discover your bulbs and organize devices into dynamic room groups.

## Build from Source

- **Android app** (JDK 17+): `./gradlew assembleDebug`
- **PC Server** (Rust): `cd pc-server && cargo build --release` *(see [pc-server/README.md](pc-server/README.md) for advanced options)*

## Credits & License

Originally forked from [Nicsilver/LGPower](https://github.com/Nicsilver/LGPower) by Nicolaj Jensen; licensed under [AGPL-3.0](LICENSE).
Promo video music: *"Lifelike"* by Alexi Action ([CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) via Wikimedia Commons).

## Disclaimer

TV Power is an independent hobby project and is not affiliated with, endorsed by, or connected to LG Electronics, Samsung Electronics, Sony, Vizio, Roku, Amazon, Google, NVIDIA, Kodi, Plex, Jellyfin, Home Assistant, or Yeelight. All brand names and trademarks belong to their respective owners.
