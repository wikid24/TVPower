# TV Power — User Guide

Fast, ad-free, open-source Android remote for your TVs, streamers, media centers, PCs, Home Assistant, and Yeelight smart lights — 100% local LAN/Bluetooth with zero accounts or tracking.

## Table of Contents

1. [Quick Start](#1-quick-start)
2. [TVs & Streamers](#2-tvs--streamers)
3. [Kodi, Plex & Jellyfin](#3-kodi-plex--jellyfin)
4. [Air Mouse & Scroll Wheel](#4-air-mouse--scroll-wheel)
5. [PC Control (Wi-Fi & Bluetooth)](#5-pc-control-wi-fi--bluetooth)
6. [PC Server (Windows, macOS & Linux)](#6-pc-server-windows-macos--linux)
7. [Widgets, QuickPad & Lock Screen](#7-widgets-quickpad--lock-screen)
8. [Smart Home (Home Assistant & Yeelight LAN)](#8-smart-home-home-assistant--yeelight-lan)
9. [Settings, Themes & Backup](#9-settings-themes--backup)
10. [Troubleshooting & Battery](#10-troubleshooting--battery)

---

## 1. Quick Start

1. **Connect to the same Wi-Fi** as your TV, streamer, or PC *(Bluetooth PC requires no Wi-Fi)*.
2. **Pair automatically:** Open TV Power and pick a discovered device (or tap **Enter IP address manually** anytime for another subnet, Docker, or a sleeping device). Tap **Skip for now** if you want to explore Settings or Demo Mode first.
3. **Optional Quick Setup:** Right after pairing, pick a theme/accent, default pad, TV HDMI Link, or app shortcuts — all editable later in Settings.

### Switching Devices & Status Dot
- **Switch remotes:** Tap any device pill below the header, or tap the device title at the top.
- **Manage a device:** **Long-press a device pill** (or open **Settings › Manage Devices**) to rename, edit IP/MAC/credentials, re-pair, reorder, or delete.
- **Status dot** *(next to the Settings gear)*: **Green** = connected · **Orange** = searching/pairing · **Gray** = checking · **Red** = offline *(tap the dot to reconnect)*.

<details>
<summary><strong>Supported Devices & Pairing Requirements (15 Ecosystems)</strong></summary>

| Device | Discovery | Pairing / Prep | Key Features |
|---|---|---|---|
| **LG webOS TV** | SSDP | Accept TV prompt | Pointer cursor, Air Mouse, exact volume & OLED brightness sliders, SDR/HDR/Dolby Vision picture modes, Audio Output & sound modes, Screen Off, live inputs, apps, WoL |
| **Samsung Tizen TV** | SSDP | Tap **Allow** on TV | Ambient/Art Mode, Frame full power-off, Numpad, colors, apps, WoL |
| **Sony Bravia TV** | SSDP | Set **Pre-Shared Key** in TV IP Control | Exact 0–100 volume slider, Audio Output switcher, Screen Off, live inputs, apps, WoL |
| **Vizio SmartCast TV** | Port `7345` | Enter 4-digit TV PIN | Exact 0–100 volume slider, live Picture Mode, Sound & Audio Output, live inputs, apps, numpad, captions, info, exit |
| **Roku TV / Stick** | SSDP | Enable **Mobile App Control** | Live inputs (Roku TV), apps, Replay, Find Remote, Search |
| **Amazon Fire TV** | ADB `5555` | Enable **ADB Debugging** & allow | D-Pad, media controls, installed apps, Settings |
| **Apple TV *(Beta)*** | Bonjour (`_companion-link._tcp.`) | 4-digit TV PIN (*AirPlay & Home › Same Network*) | D-Pad, Swipe Pad, OK tap/long-press, media skip, Siri, wake/sleep, installed apps, live RTI keyboard |
| **NVIDIA Shield** | mDNS | 6-char PIN + optional **Companion** (`8987`) | Voice Search (phone mic), mouse cursor, Air Mouse, live typing, apps |
| **Android TV / Google TV** | mDNS | 6-char TV PIN | D-Pad, Swipe Pad, live typing, apps & custom deep links |
| **Kodi** | mDNS / SSDP | Enable **HTTP Remote** (`8080`, optional login) | Library Browser, Now Playing & Expanded Player, Tracks + sync offset, exact volume, add-ons |
| **Plex Player** | GDM `32412`/`32500` | Enable **Advertise as player** in Plex | Library Browser (LAN PMS discovery), Now Playing & Expanded Player, Tracks, exact volume |
| **Jellyfin** | UDP `7359`/`8096` | Sign in (password or API key) | Library Browser, Now Playing & Expanded Player, Tracks, live **Player** switcher, exact volume |
| **PC over Wi-Fi** | UDP `47890` | Run **PC Server** + 6-digit PIN | Sub-ms trackpad, Air Mouse, keyboard, Audio Switcher, Now Playing, Gamepad, Apps/Steam, WoL, HDMI Link |
| **PC over Bluetooth** | BT Scan | Pair from inside TV Power | Native Bluetooth HID trackpad, Air Mouse, keyboard, Couch Remote *(works offline)* |
| **Yeelight Lights** | LAN | Enable **LAN Control** in Yeelight app | Bulbs, room groups, brightness, color temp, RGB & scenes |
| **Home Assistant** | mDNS `_home-assistant._tcp.` | **Long-Lived Access Token** (`8123`) | Lights (brightness, color temp, RGB), thermostats (`climate.*` target temp & HVAC modes), fans (speed %), blinds (Open/Stop/Close + position %), switches/plugs, scenes & scripts with single-request batch refresh |

</details>

---

## 2. TVs & Streamers

### Navigation Modes
Tap the top-center mode button to cycle pads (set your default per device in **Settings › Controls & Gestures**):
- **D-Pad:** Directional ring with press-and-hold repeat.
- **Touchpad** *(LG, Shield, PC Couch)*: Native on-screen cursor; optional **Fullscreen Touchpad** on press-and-hold.
- **Swipe Pad** *(all TVs/media)*: Eyes-free directional swipes; tap center for OK.

### Volume, Brightness & Volume Passthrough
- **Tap** top/bottom of a pill to step, **drag** for smooth adjustment, or use your **phone's physical volume buttons**.
- **Volume Passthrough:** Using a Shield, Kodi, Plex, Jellyfin, Fire TV, or PC wired to your TV? Pick your TV under **Settings › Controls & Gestures › Volume Target** *(or **long-press Mute**)* to route Volume, Mute, hardware keys, widgets, Lock Screen Remote, and QuickPad to that TV.
- **LG Right Pill:** Defaults to OLED **Brightness**; switch to **Channel +/−** under **Settings › Controls & Gestures**.

### Useful Shortcuts & Gestures
| Action | What It Does |
|---|---|
| **Long-press Mute** | Quick-switch **Volume Target** (Volume Passthrough) |
| **Long-press Power** | **LG:** IR power · **Samsung:** Full power-off (Frame TV) / IR · **Wi-Fi PC:** Wake-on-LAN |
| **Long-press Back** | Device-specific Exit / Escape / long-back |
| **Long-press any bottom extra button** | Show/hide optional extra buttons per device *(also in Settings › Controls & Gestures)* |

### Voice Search, Numpad, Keyboard & App Shortcuts
- **Voice Search *(NVIDIA Shield)*:** Tap the **Voice** mic button (upper-right) to speak directly into Google Assistant and in-app search over LAN. Auto-stops on silence and joins TV-triggered voice prompts automatically.
- **123 Numpad:** Opens a compact `0–9` dialer with `Ch −`, `Ch +`, `List`, and `Live TV` on supported TVs.
- **Keyboard:** Live mid-sentence typing on **Shield, Android TV & PC** (auto-pops when a Shield or Apple TV text box focuses without hijacking Gboard); type-and-send on LG, Samsung, Sony, Roku, Fire TV, Apple TV (Beta), Kodi & Jellyfin.
- **App Shortcuts:** Configure under **Settings › App Shortcuts** (drag to reorder, toggle **Large text buttons**). All icons load strictly from your local LAN.

---

## 3. Kodi, Plex & Jellyfin

- **Now Playing & Scrubbing:** Automatically swaps into the top shortcut slot in portrait (without shifting remote buttons) whenever media is playing — showing LAN artwork, title/episode, Play/Pause, Stop, and drag-to-seek scrubbing.
- **Expanded Now Playing Sheet:** Tap the cover art or title on the Now Playing bar to open a draggable sheet with larger artwork, collapsible **Details** *(year, runtime, rating, genres, plot)*, **Prev / −10s / Play-Pause / +30s / Next**, and **Tracks / Repeat / Shuffle / Stop**.
- **Pinned Library Shortcuts:** When idle, the top shortcut slot shows quick-launch **Recent · Movies · TV Shows · Music** pills (customizable under **Settings › Library & Add-ons** / **Library Shortcuts**).
- **Library Browser (`Library`):** Half-height draggable sheet to browse **Recent**, **Movies**, **TV Shows** *(Seasons → Episodes)*, and **Music** with LAN posters, live search, metadata previews, and 1-tap playback.
  - *Plex Server:* Auto-discovered via LAN GDM (`32414`) or player host (`32400`). Edit custom LAN IP (IPv4/IPv6) or `X-Plex-Token` via **Server** in the Library header or **Settings › Manage Devices › [Plex] › Plex Media Server**.
- **Subtitles & Audio (`Tracks`) + Kodi Sync:** Half-height draggable sheet with **Subtitles** and **Audio** tabs, language/codec/channel & **Forced / SDH / Default** badges, and auto-search when 6+ tracks are present. On **Kodi**, nudge subtitle or audio sync in **±1 s** or **±100 ms** steps with 1-tap **Reset**.

---

## 4. Air Mouse & Scroll Wheel

Available on **LG webOS**, **NVIDIA Shield**, **Wi-Fi PC**, and **Bluetooth PC** *(auto-hidden without a gyroscope)*.

- **Start / Stop:** Open any Touchpad and tap **Air** (tap again or press **Back** to stop). Screen rotation locks automatically while aiming, and Air Mouse stops completely when switching apps or locking your phone (**0% idle drain**).
- **Precision aids:** Gravity-compensated aiming works at any hold angle. Touch-and-hold the pad to clutch/reposition, 120 ms tap stabilization keeps clicks steady, Left/Right click zones expand upward for natural thumb reach, and aiming **auto-pauses while typing** on the Android keyboard.
- **One-Handed Scroll Wheel:** Slide the vertical scroll pill for smooth scrolling or tap/hold `▲`/`▼` for stepped clicks. Tap the scroll icon next to **Air** to cycle **Right / Left / Both / Off** per device *(also in Settings › Controls & Gestures)*.
- **Live Tuning:** **Long-press `Air`** to adjust **Sensitivity** (`Low` → `Ultra`) and **Click Button Size** (`Compact` → `Extra Large`) with live preview.

---

## 5. PC Control (Wi-Fi & Bluetooth)

| Capability | Wi-Fi PC *(PC Server)* | Bluetooth PC *(zero software)* |
|---|---|---|
| Trackpad, Air Mouse, full keyboard, Couch Remote & custom shortcuts | Yes (UDP) | Yes (BT HID) |
| Encrypted Share (Clipboard, Links & Multi-File Transfer), Audio Switcher, Now Playing, Hybrid Gamepad, Apps/Steam & WoL | **Yes** | — |
| Works at OS Login / UAC / Elevated Apps | With System Service | Yes (native BT) |
| Works without Wi-Fi (offline/travel) | — | **Yes** |

### Trackpad Gestures
| Gesture | Action |
|---|---|
| **1-finger drag / tap** | Move cursor / Left click |
| **2-finger tap / drag** | Right click / Vertical & horizontal scroll |
| **Pinch in / out** | Zoom (`Ctrl + Scroll`) |
| **Long-press & drag** | Drag Lock (tap to release) |
| **Bottom click bar** | Laptop-style Left / Right click with multi-touch drag |
| **Scroll wheel pill** | One-handed continuous or stepped scroll |

### Keyboard, Shortcuts & Media Tools
- **Inline Keyboard:** Supports swipe typing, autocorrect, and **mid-sentence cursor editing**. Tap `Ctrl`/`Shift`/`Alt`/`Win` *(automatically adapts to `Opt`/`Cmd` on macOS)* for one-shot; **long-press** to lock. Tap **`Fn ▴`** for `F1`–`F12`, `Home/End/PgUp/PgDn`, `PrtSc`, `Caps`, `Menu`.
- **Shortcuts & Apps:** Frequent keys sit on the Top Bar; categories live under **More** (**More › ≡ Organize** to drag/create custom combos). macOS Wi-Fi PCs automatically seed macOS `Cmd` shortcuts and hide unsupported Display-switching presets. Pin PC apps & Steam games under **Settings › Apps & Shortcuts**.
- **Share — Clipboard, Links & Files *(Wi-Fi, PC Server v2.7.0+)*:** Tap **Share** on the Top Bar to view both clipboards (with unobtrusive character/line counts when text overflows), **Paste on PC**, **Send to PC Clipboard**, **Send to Phone Clipboard**, **Open Link** on either device, or **Choose Files to Send…** to stream photos, videos, or documents over encrypted Wi-Fi directly to your PC's Share Folder (`Downloads/TVPower` by default). Transfers run in an Android Foreground Service with a compact, non-blocking progress bar so you can keep using other remotes or minimize the app, and can be cancelled from either your phone or the PC tray menu.
- **Audio Output Switcher *(Wi-Fi)*:** Tap the top-left volume pill (`🔊 72%`) to adjust master volume, mute, or switch Windows/macOS/Linux audio outputs.
- **Now Playing *(Wi-Fi)*:** Shows active PC media controls; place **Above Trackpad**, **In More Menu**, or **Off** in Settings.
- **Hybrid Gamepad *(Wi-Fi)*:** Tap the **Gamepad** pill for a full-screen landscape controller supporting **Xbox 360** *(native Linux `/dev/uinput`, optional Windows **ViGEmBus**)* or zero-driver **KB + Mouse** *(FPS/WASD, Platformer, Retro & custom remapping; automatically selected on macOS)*.
- **PC Couch Remote:** Enable **Settings › Controls & Gestures › Couch Remote** for a TV-style D-Pad/Touchpad layout (**long-press Menu** anytime to jump back to Trackpad).
- **TV HDMI Link:** Under **Settings › TV HDMI Link** *(PCs, Apple TV, Shield, Fire TV, Kodi, Plex, Jellyfin, Roku)*, pick a linked TV & HDMI input to auto-switch inputs on your first tap.
- **Re-pair & DHCP Healing *(Wi-Fi)*:** Re-pair in place from the orange status banner/dot or **Manage Devices** without losing shortcuts; IP changes heal automatically via MAC address.

---

## 6. PC Server (Windows, macOS & Linux)

Download the standalone Rust companion from [GitHub Releases](https://github.com/wikid24/TVPower/releases/latest) *(~1–2 MB RAM; automatic ChaCha20-Poly1305 AEAD encryption)*:

- **Windows 10/11:** Run `tvpower-server-windows-x86_64-<ver>.exe` directly *(no installer needed)*.
  - **Recommended:** Accept the one-time **Install Windows Service** prompt (or enable it from the tray menu) so TV Power starts automatically on boot and can control **elevated/Administrator apps, UAC prompts, and the Windows login screen**.
- **macOS 11+ *(Beta, Apple Silicon & Intel)*:** Open `TVPower-Server-<ver>-macos-universal.dmg` and drag **TVPower Server.app** to **Applications** *(ad-hoc signed: on first launch use Right-click → Open or `xattr -dr com.apple.quarantine "/Applications/TVPower Server.app"`, then grant **Accessibility** permission via the menu bar icon; see [pc-server/README.md](../pc-server/README.md))*.
- **Ubuntu / Debian / Mint:** `sudo apt install ./tvpower-server_*_amd64.deb`
- **Arch / Manjaro:** `sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst`
- **Fedora / openSUSE:** `sudo dnf install --nogpgcheck ./tvpower-server-*.rpm`
- **Portable Linux:** `chmod +x TVPower-Server-*.AppImage && ./TVPower-Server-*.AppImage`

<details>
<summary><strong>Windows Service, Tray Menu & Linux Systemd Details</strong></summary>

- **Windows Service & Tray Menu:** Right-click the tray icon for status & **PC IP**, **Start/Stop**, **Lock New Pairings**, **Clear Paired Devices**, **Open / Choose Share Folder**, **Disable Sharing**, live transfer cancellation, **Install / Uninstall Windows Service** *(installs to `C:\ProgramData\TVPowerServer\tvpower-server.exe` with auto-recovery and tray watchdog; you can delete the downloaded `.exe` afterwards)*, **Fix Windows Firewall**, **ViGEmBus** status, **View Connection Logs**, or **Check for Updates**.
- **Tray icon badges:** Normal = running · Dimmed = paused · Alert = Windows Firewall blocking.
- **Linux System Service** *(Wayland, X11 & login screen)*:
  ```bash
  sudo systemctl enable --now tvpower-server.service
  ```

</details>

---

## 7. Widgets, QuickPad & Lock Screen

- **Home-Screen Widgets:** Add **Quick Action** (`1×1`/`2×1`), **Mini Remote** (`4×1`/`4×2`), or **D-Pad Remote** (`3×3`/`4×3`). Tap slots in the live preview to customize actions and drag-and-drop to reorder.
- **Floating QuickPad:** Tapping **Pad**, **Keyboard**, **Keys**, **Apps**, or **Inputs** on a widget or Lock Screen Remote opens a compact floating sheet over your current app.
- **Lock Screen Remote (`Settings › Lock Screen Remote`):** Shows controls strictly on the lock screen (auto-hides when unlocked). Optional **Hide When Away From Home** pauses lock screen controls & widgets outside home Wi-Fi; **Keep Bluetooth Connected** keeps BT PC widget taps instant and auto-stops when the PC disconnects.

---

## 8. Smart Home (Home Assistant & Yeelight LAN)

### Home Assistant
1. In Home Assistant, open **Profile › Security › Long-lived access tokens** and create a token for TV Power.
2. In TV Power, tap **Add Device** and select your discovered **Home Assistant** server *(or open **Add Smart Home Devices › Connect Home Assistant** / enter `IP:8123` manually)*.
3. Paste your token, tap **Connect**, filter or search your entities, and import the lights, thermostats (`climate.*`), fans, blinds/covers, switches, plugs, scenes, or scripts you want to control.
4. Each device kind renders tailored controls:
   - **Lights:** High-contrast power button, brightness slider, plus White Warmth (warm-to-cool Kelvin spectrum slider with live swatch preview) & RGB color swatches in the device's settings sheet (`⚙`).
   - **Thermostats:** Live current temperature badge, `− / +` target temperature stepper, and HVAC mode pills (`Off`, `Heat`, `Cool`, `Auto`). Thermostats stay standalone and cannot be dragged into power groups.
   - **Blinds / Covers:** `Close | Stop | Open` aligned left-to-right above the `0%–100%` position slider.
   - **Fans:** Power button and `0%–100%` fan speed slider.
   - **Scenes & Scripts:** 1-tap **Run** button *(configured in Home Assistant; standalone, not groupable)*.
5. **Dynamic Room Groups & Drag-and-Drop:** Drag `≡` on any groupable device (or group member chip) to reveal the **Floating Group Drop Dock** at the top of the screen — drop onto any group, `+ New Group`, or **Remove from Group** even when scrolled far down a long list. Group cards dynamically expose sliders and controls matching their members (lights brightness/warmth/presets, blinds `Close | Stop | Open` + position, fan speed); brightness, color temp, fan speed, and lighting presets only affect lights and fans that are currently **ON**, and tapping any member chip toggles that individual device on/off.
6. **Lighting Presets:** Tap any preset chip (`Movie Night`, `Daylight`, etc.) under a light group's controls to apply it to currently-ON lights, or tap **Edit** to manage, create, live-preview, and customize presets in one inline sheet.
7. **Lights On / Lights Off** at the top safely targets only lights in mixed profiles. You can also try all Smart Home device types offline via **Settings › Demo Mode (`Demo · Smart Home`)**.

### Yeelight LAN
1. In the **Yeelight** app, open each bulb › **Settings › LAN Control** → **On**.
2. In TV Power, tap **Add Device › Smart Home** and scan for bulbs.
3. Toggle bulbs, adjust brightness, warm-to-cool Kelvin color temperature, and RGB color, organize **Room Groups** via drag-and-drop, and save 1-tap **Lighting Presets** *(also triggerable from Quick Action widgets and Lock Screen Remote)*.

---

## 9. Settings, Themes & Backup

### Settings Reference
The top device pill bar auto-scrolls to keep your active device centered when browsing per-device pages. Options automatically adapt to show only controls supported by the selected device.

#### Per-Device Settings
| Page | What You Can Configure |
|---|---|
| **Controls & Gestures** *(TVs & Media)* | **Navigation & Pointer:** Default pad (D-Pad / Touchpad / Swipe Pad), Fullscreen Touchpad on hold, Touchpad Scroll Wheel side, Air Mouse toggle/sensitivity/button size.<br>**Volume / Brightness / Channels:** Show or hide Volume/Brightness pills, swipe-to-adjust, LG Brightness vs Channel pill toggle, and **Volume Target** (Volume Passthrough).<br>**Buttons & Haptics:** Extra remote buttons (show/hide bottom row), touchpad/swipe vibration feedback.<br>**Power:** Wake action on TVs that support Wake-on-LAN. |
| **Controls & Gestures** *(PCs)* | **Trackpad & Layout:** Couch Remote mode, Left/Right Click Bar, Touchpad Scroll Wheel side, Swap Landscape Sides, Audio Output button, Gamepad button, and Now Playing Bar placement.<br>**Air Mouse:** Show Air Mouse, sensitivity, and click button size.<br>**Volume:** Route PC volume & mute to another saved TV/device (**Volume Target**). |
| **App Shortcuts / Library & Add-ons / Apps & Shortcuts** | Load & pin LAN TV apps, Kodi Library sections + add-ons, Plex/Jellyfin library sections, or PC apps & Steam games; drag to reorder; toggle **Large text buttons**; organize PC keyboard shortcuts. |
| **TV HDMI Link** | Pick a **Linked TV** and its **HDMI Input** (e.g., `HDMI 2`) and toggle **Auto-switch TV HDMI** on first input. *(Shown for PCs, Shield, Fire TV, Apple TV, Kodi, Plex, Jellyfin & Roku.)* |
| **Theme & Accent** | Override the app theme per device, pick a custom accent color (with full RGB/hex picker), and toggle **Highlight OK Button** on TV/streamer remotes. |
| **Connection & Device Info** | Rename the device, edit IP/MAC address, toggle visibility on the quick-switch pill bar, re-pair, or edit credentials (**Kodi Login**, **Plex Media Server & Token**, **Jellyfin API Key**, **Sony Pre-Shared Key**). |

#### App-Wide Settings
| Page | What You Can Configure |
|---|---|
| **Manage Devices** | Add new devices, drag to reorder the device pill bar, open any device's details, or delete saved devices. |
| **Lock Screen Remote** | Turn the lock-screen-only remote on/off, choose target device & buttons, enable **Hide When Away From Home**, and toggle **Keep Bluetooth Connected** under **Bluetooth Widgets** *(when a Bluetooth PC is paired)*. |
| **Appearance & Display** | **Theme:** Choose from 8 built-in themes *(Dark, Light, Nord, Dracula, Monokai, One Light, Catppuccin, Solarized Light)*.<br>**General:** App **Language** *(System Default, English, Français)* and **Keep Screen On**.<br>**Remote Layout:** **Swap Volume & Right Pill** to put Volume on the right side of the D-Pad. |
| **Backup & Restore** | Export or restore all devices, keys, shortcuts, themes, and preferences via a single `.tvpower` file. |
| **About & Updates** | View app version & release notes, check for updates manually, toggle **Auto-Check Updates** off for 100% LAN-only operation, or enable **Developer Preview Mode** *(adds offline demo remotes for all 15 ecosystems + the **DEV** Test Lab)*. |

### Adaptive Layouts
- **Landscape (Phones):** Zero-scroll 2-column remote. On PCs, a 43%/57% split with 1-tap **Swap Sides (`⇄`)**, inline **Shortcuts / Numpad / Fn** tabs + **More**, and a fixed 2-row modifier/arrow bar.
- **Tablets (`600dp+`):** Expanded margins and larger touch targets.

### Offline `.tvpower` Backup & Restore
Open **Settings › Backup & Restore** to export all devices, keys/tokens, shortcuts, themes, Gamepad/Air Mouse prefs, Smart Lights, and Language into one **AES-256-GCM** encrypted `.tvpower` file. Restore from Settings or by tapping the `.tvpower` file directly. *(Home-screen widgets and Bluetooth PCs must be re-placed/re-paired on a new phone.)*

---

## 10. Troubleshooting & Battery

| Issue | Quick Fix |
|---|---|
| **TV won't wake** | Enable **Wake on LAN / Turn on via Wi-Fi + Quick Start+** (LG), **Power On with Mobile** (Samsung), or **IP Control** (Sony). |
| **Shield touchpad / apps missing** | Accept the one-time **Shield Companion** (`8987`) pairing prompt when opening Touchpad or Apps. |
| **Bluetooth PC won't connect** | Unpair/forget the PC in Android's system Bluetooth settings (and on the PC), then pair from inside TV Power. |
| **Wi-Fi PC not connecting** | Check PC tray icon for Firewall alert (**Fix Windows Firewall**), ensure same subnet, or uncheck **Lock New Pairings** if pairing is locked. |
| **Kodi / Jellyfin not discovered** | Tap **Enter IP address manually** and enter `IP:port` (`8080` Kodi / `8096` Jellyfin — common when running in Docker). |
| **Roku not discovered** | Set **Roku Settings › System › Advanced › Control by mobile apps** to **Default** or **Permissive**. |

**Battery Design:** Near-zero idle drain — all persistent LAN sockets tear down automatically ~25 s after backgrounding or widget taps, Air Mouse sensors register only while toggled ON in the foreground, Kodi foreground polls batch JSON-RPC calls with idle backoff, and no background services run unless Lock Screen Remote or Bluetooth Keep Connected is enabled.
