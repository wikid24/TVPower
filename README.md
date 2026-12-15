<img src="screenshots/v6/banner.png" width="100%" alt="TV Power. A remote for LG webOS TVs, NVIDIA Shield, and Bluetooth PC.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
</p>

TV Power is a free, open source Android remote for **LG webOS TVs**, **NVIDIA Shield**, and **PCs over Bluetooth (Mouse & Keyboard)**. It controls your TV and Shield over your local network, wakes LG TVs from standby with Wake-on-LAN (with IR blaster fallback), and connects directly to Windows, macOS, or Linux PCs via native Bluetooth HID with no companion server required. No ads, no accounts, nothing tracked.

<p align="center">
  <img src="screenshots/v6/01_main_dark.png" width="24%" alt="The whole remote. One screen.">
  <img src="screenshots/v6/09_shield.png" width="24%" alt="NVIDIA Shield, right beside your TV.">
  <img src="screenshots/v6/10_pc_bluetooth.png" width="24%" alt="Bluetooth PC trackpad & keyboard.">
  <img src="screenshots/v6/02_tvs.png" width="24%" alt="Every TV, Shield, and PC in one place.">
</p>
<p align="center">
  <img src="screenshots/v6/03_touchpad.png" width="24%" alt="Swipe like a trackpad.">
  <img src="screenshots/v6/04_keyboard.png" width="24%" alt="Type with your phone.">
  <img src="screenshots/v6/05_media.png" width="24%" alt="Play, pause, skip. Right there.">
  <img src="screenshots/v6/07_main_light.png" width="24%" alt="Eight themes. Or make your own.">
</p>

## Features

- **LG webOS TVs, NVIDIA Shield & Bluetooth PC in one app**: Pair your TV, Shield, and PC, and switch between them with a single tap from the quick-switch bar below the title.
- **Bluetooth PC Mouse & Keyboard** (native Android Bluetooth HID Device Profile, API 28+ — no PC server software needed):
  - **Dedicated low-latency multi-touch trackpad**: Replaces all TV/Shield buttons with a full-area touchpad supporting 1-finger tap (left click), 2-finger tap (right click), 2-finger drag (vertical scroll & horizontal pan), pinch to zoom in/out (`Ctrl + Scroll`), and long-press drag-lock (move & drag, tap once to release). Uses unbuffered touch dispatch and active-mode keep-warm for immediate cursor response.
  - **Simultaneous touchpad + inline keyboard with modifiers & special keys**: Open the Android keyboard while keeping the touchpad fully active above it, with tappable/lockable **`Ctrl`**, **`Shift`**, **`Alt`**, **`Win`**, repeatable **`← ↑ ↓ →`**, **`Tab`**, **`Esc`**, **`Bksp`**, **`Del`**, **`↵`**, and a collapsible **`Fn`** drawer (`F1`–`F12`, `Home`, `End`, `PgUp`, `PgDn`, `Ins`, `PrtSc`, `ScrLk`, `Pause`, `Caps`, `Menu`).
  - **Resizable custom shortcut buttons**: Add, edit, and remove compact hotkey chips right above the touchpad (including a 1-tap picker for arrows, `F1`–`F12`, and navigation/system keys), with **Small / Medium / Large** sizing (`Aa` toggle or Settings).
- **Works on every LG webOS version**, including 2025 and 2026 sets (webOS 25 and 26).
- **NVIDIA Shield remote** (Android TV Remote v2 + native Shield companion port `8987`, no Network Debugging required): Power, Touchpad & D-pad (hold-to-repeat + long-press OK & reliable Back in Kodi), Home, Back, Android TV Settings, Volume/Mute, live Keyboard text entry, merged Play/Pause + Rewind/Forward media controls, and real installed app shortcuts.
- **App shortcuts (Compact Icons or Large Buttons)**: Up to eight shortcuts per TV or Shield, with Compact Icons or Large Buttons selectable in Settings.
- **Power & Volume controls**: Wake-on-LAN turns LG TVs on from standby (with long-press IR fallback). Volume buttons can be shown or hidden in Settings, and volume/brightness swipe can be toggled off to prevent accidental jumps.
- **Touchpad** (LG TV & NVIDIA Shield): Tap once to open a full-screen touchpad (or swap it in for the D-pad in Settings). On NVIDIA Shield, drives the native on-screen mouse cursor with multi-touch scroll, 2-finger right click, and Left/Right mouse buttons.
- **Media keys, Numpad & TV Controls**: LG TV color keys, full numpad, Picture/Sound/Input pickers, Screen Off, and Home screen widgets for Power, Screen Off, OK, and app shortcuts.
- **Themes**: Dark, Light, Nord, Dracula, Catppuccin, Monokai, One Light and Solarized Light, plus a custom theme editor with live preview.
- **Service remote** (LG TVs, Settings › Advanced): EZ-Adjust and IN-Start over IR or Wi-Fi.
- **Keep screen on** for a spare phone used as a dedicated remote, with an OLED burn-in warning.

## Download

Grab the latest APK from the [Releases](../../releases/latest) page (you may need to allow installing from unknown sources).

## Setup

### LG webOS TV
1. Put the phone on the same network as the TV (a TV connected to the phone's own hotspot works too).
2. Open the app — it discovers LG TVs automatically.
3. Tap your TV, accept the pairing prompt on the TV screen, and give it a name.

If the TV sits on another VLAN, use **Enter IP address manually** (TCP port `3001` must be reachable). For Wake-on-LAN, enable **Turn on via Wi-Fi** (Settings › General › Devices › External Devices › TV On With Mobile; on 2025+ sets Support › IP control settings › Wake on LAN) and Quick Start+ / Always Ready.

### NVIDIA Shield
1. Make sure your phone and NVIDIA Shield are on the same local network.
2. Tap the device name at the top (or **Settings › Add TV, Shield, or Bluetooth PC**) and select your Shield (or enter its IP manually with **NVIDIA Shield** selected).
3. Enter the 6-character pairing code shown on your TV screen and give it a name.
4. Accept the one-time **Enable Native Shield Controls** PIN prompt for native key events, mouse cursor, Settings launch, and installed app shortcuts.

No Developer Options or Network Debugging mode is required.

### PC over Bluetooth (Mouse & Keyboard)
1. Tap the device name at the top (or **Settings › Add TV, Shield, or Bluetooth PC**) and tap **Connect PC via Bluetooth (Mouse & Keyboard)**.
2. Tap **Scan for PCs** (or **Make Discoverable** and search for `TV Power Remote` from your PC's Bluetooth settings) and accept the pairing prompt on both devices.
3. Give your PC a name — Windows, macOS, or Linux will automatically install it as a standard Bluetooth Mouse & Keyboard with no extra PC software needed.

*(If your phone was previously paired to the PC via Android's system Bluetooth menu, remove/unpair it on both devices first and pair from inside TV Power so the PC installs the Mouse & Keyboard HID driver.)*

## Requirements

- **LG webOS TV** and/or **NVIDIA Shield** on the same local network, and/or a **Bluetooth-capable PC** (Windows 10/11, macOS, Linux) with an Android 9+ phone for Bluetooth HID Mouse & Keyboard mode.
- An IR blaster on the phone is optional; it backs the LG power fallback and IR service remote.

## Build from source

```bash
./gradlew assembleDebug
```

Requires JDK 17 or newer. `tools/faketv` is a fake webOS TV for developing against an emulator without a real set.

## Disclaimer

TV Power is an independent hobby project. It is not affiliated with, endorsed by, or connected to LG Electronics or NVIDIA. LG and webOS are trademarks of LG Electronics Inc.
