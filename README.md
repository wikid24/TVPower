<img src="screenshots/v6/banner.png" width="100%" alt="TV Power. A remote for LG webOS TVs and NVIDIA Shield.">

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/wikid24/TVPower?label=release&color=e63946" alt="Latest release"></a>
  <a href="https://play.google.com/store/apps/details?id=com.nic.lgpower"><img src="https://img.shields.io/badge/Google%20Play-Download-e63946?logo=googleplay&logoColor=white" alt="Get it on Google Play"></a>
</p>

TV Power is a free, open source Android remote for **LG webOS TVs** and **NVIDIA Shield**. It controls your devices over your local network, wakes LG TVs from standby with Wake-on-LAN, and falls back to the phone's IR blaster when the network can't reach the TV. No ads, no accounts, nothing tracked.

<p align="center">
  <img src="screenshots/v6/01_main_dark.png" width="24%" alt="The whole remote. One screen.">
  <img src="screenshots/v6/09_shield.png" width="24%" alt="NVIDIA Shield, right beside your TV.">
  <img src="screenshots/v6/02_tvs.png" width="24%" alt="Every TV and Shield in the house.">
  <img src="screenshots/v6/03_touchpad.png" width="24%" alt="Swipe like a trackpad.">
</p>
<p align="center">
  <img src="screenshots/v6/04_keyboard.png" width="24%" alt="Type with your phone.">
  <img src="screenshots/v6/05_media.png" width="24%" alt="Play, pause, skip. Right there.">
  <img src="screenshots/v6/06_numpad.png" width="24%" alt="Numbers, guide and Live TV.">
  <img src="screenshots/v6/07_main_light.png" width="24%" alt="Eight themes. Or make your own.">
</p>

<p align="center">
  <a href="https://www.youtube.com/watch?v=PsDJb3oJZoY"><img src="screenshots/v6/teaser.webp" width="80%" alt="TV Power in action"></a><br>
  <a href="https://www.youtube.com/watch?v=PsDJb3oJZoY">Watch the 30 second promo with sound</a>
</p>

## Features

- **LG webOS TVs & NVIDIA Shield in one app**: Pair both your TV and your Shield, and switch between them with a single tap from the quick-switch bar below the title.
- **Works on every webOS version**, including the 2025 and 2026 sets (webOS 25 and 26) that quietly broke pairing for most remote apps.
- **NVIDIA Shield remote** (Android TV Remote v2 over TLS port `6466`): Power, D-pad (hold-to-repeat + long-press OK), Home, Back, Menu, Search, Volume/Mute, IME Keyboard text entry, direct Media playback controls (Rewind, Play, Pause, Forward), and app shortcuts — using standard Android icons and hiding TV-only buttons.
- **App shortcuts (Compact Icons or Large Buttons)**: Up to eight shortcuts per device. Choose **Compact Icons** to save vertical space with real circular app icons, or **Large Buttons** for full-width labeled pills (prompted on the remote and switchable anytime in Settings). Shield shortcuts fetch real names and icons without requiring Network Debugging.
- **Power** over the network: Wake-on-LAN turns LG TVs on from standby, and the status dot follows the real power state. Long-press sends the IR power code for when Wi-Fi can't reach the TV.
- **D-pad, OK, Back, Home, Input, Mute**, with hold-to-repeat on the d-pad. Volume and brightness are sliders you can also tap; the brightness slider can be swapped for channel buttons.
- **Touchpad** (LG TV): Tap and drag straight from the button to move the pointer, or hold it to lock a full-screen cursor pad.
- **Keyboard**: Type on the phone and send directly to your LG TV or NVIDIA Shield.
- **Media keys & Numpad**: Rewind, play, pause and forward; LG TV color keys and full numpad with channel rocker, Guide, Info, subtitles, Exit and Live TV.
- **Picture mode, sound mode and input** pickers, and Screen Off for LG TVs.
- **Home screen widgets** for Power, Screen Off, OK and any app shortcut.
- **Themes**: Dark, Light, Nord, Dracula, Catppuccin, Monokai, One Light and Solarized Light, plus an editor for your own with a live preview.
- **Service remote** (Settings › Advanced): EZ-Adjust and IN-Start over IR for phones with a blaster. Careful in there.
- **Keep screen on** for a spare phone used as a dedicated remote, with a warning about OLED burn-in.
- A short **guided tour** after setup, replayable from Settings › About.

## Download

Grab the latest APK from the [Releases](../../releases/latest) page (you may need to allow installing from unknown sources), or install the original LG TV version from [Google Play](https://play.google.com/store/apps/details?id=com.nic.lgpower).

## Setup

### LG webOS TV
1. Put the phone on the same network as the TV (a TV connected to the phone's own hotspot works too).
2. Open the app — it discovers LG TVs automatically.
3. Tap your TV, accept the pairing prompt on the TV screen, and give it a name.

If the TV sits on another VLAN, use **Enter IP address manually** (TCP port `3001` must be reachable). For Wake-on-LAN, enable **Turn on via Wi-Fi** (Settings › General › Devices › External Devices › TV On With Mobile; on 2025+ sets Support › IP control settings › Wake on LAN) and Quick Start+ / Always Ready.

### NVIDIA Shield
1. Make sure your phone and NVIDIA Shield are on the same local network.
2. Tap the device name at the top (or **Settings › Add a TV or NVIDIA Shield**) and select your Shield (or enter its IP manually with **NVIDIA Shield** selected).
3. Enter the 6-character pairing code shown on your TV screen and give it a name.

No Developer Options or Network Debugging mode is required.

## Requirements

- An LG webOS TV (confirmed on C3, C4, C6, G5 and older LCD sets) and/or an NVIDIA Shield (Android TV Remote Service v2 on TCP ports `6466` / `6467`) on the same local network.
- An IR blaster on the phone is optional; it backs the LG power fallback and service remote.

## Build from source

```bash
./gradlew assembleDebug
```

Requires JDK 17 or newer. `tools/faketv` is a fake webOS TV for developing against an emulator without a real set.

## Disclaimer

TV Power is an independent hobby project. It is not affiliated with, endorsed by, or connected to LG Electronics or NVIDIA. LG and webOS are trademarks of LG Electronics Inc.
