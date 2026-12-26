# TV Power — Complete User Guide

Welcome to **TV Power**, a fast, ad-free, open-source Android remote for every TV, streaming box, media center, PC, and Yeelight smart light in your home — with zero accounts, zero cloud servers, and zero tracking.

---

## Table of Contents

1. [Getting Started & Adding Devices](#1-getting-started--adding-devices)
2. [Navigating TVs, Streamers & Media Centers](#2-navigating-tvs-streamers--media-centers)
3. [Gyroscope Air Mouse](#3-gyroscope-air-mouse)
4. [Controlling Your PC (Wi-Fi & Bluetooth)](#4-controlling-your-pc-wi-fi--bluetooth)
5. [TV Power PC Server (Windows & Linux)](#5-tv-power-pc-server-windows--linux)
6. [Home-Screen Widgets, QuickPad & Lock Screen Remote](#6-home-screen-widgets-quickpad--lock-screen-remote)
7. [Smart Lights (Yeelight LAN)](#7-smart-lights-yeelight-lan)
8. [Layouts, Themes & Customization](#8-layouts-themes--customization)
9. [Offline Backup & Restore (`.tvpower`)](#9-offline-backup--restore-tvpower)
10. [Troubleshooting & Battery Tips](#10-troubleshooting--battery-tips)

---

## 1. Getting Started & Adding Devices

### First Launch, Quick Setup & Adding More Devices
1. Connect your Android phone and your TV, streamer, or PC to the **same local Wi-Fi network** (for Bluetooth PC, no Wi-Fi is required).
2. On first launch, TV Power automatically scans your Wi-Fi network for supported devices in a stable, non-jumping list so you never mistap while devices are discovered.
   - **Explore first without pairing:** Tap **Skip for now** on the setup screen to preview Settings, Themes, and Developer Preview Mode before adding any real devices.
   - **Quick Setup after pairing:** Right after pairing a device, an optional Quick Setup screen lets you pick a theme & accent color (with live gradient preview), adjust Controls & Gestures, link a TV HDMI input (with live HDMI labels), pick App Shortcuts, or immediately tap **+ Pair Another Device** — all editable later in Device Settings.
3. To add more devices later, tap the **device name in the top header** → **Add Device**, or open **Settings (⚙) › Manage Devices › Add Device**.
4. **Manual IP entry anytime:** You never need to wait for the Wi-Fi scan to finish — tap **Enter IP address manually** immediately if a device is on a different subnet, behind Docker, or asleep.

### Switching & Managing Devices
- **Quick-switch pill bar:** Tap any device pill below the header to switch remotes instantaneously with zero flicker.
- **Long-press any device pill** (or open **Settings › Manage Devices**) to rename a device, edit its IP/MAC address, re-pair, reorder devices, or delete it.
- **Header dropdown:** Tap the device title at the top to switch devices or add a new device.

### Connection Status Dot
The small colored dot next to the Settings gear shows the active device's live status:

| Color | Meaning | Tip |
|---|---|---|
| **Green** | Connected and ready | Commands send immediately |
| **Orange** | Searching or waiting for pairing | Check your TV/PC screen for an Allow / PIN prompt |
| **Gray** | Checking connection | Brief startup probe |
| **Red** | Offline or disconnected | **Tap the dot** anytime to reconnect immediately |

### Supported Devices & Pairing Requirements

| Ecosystem | Discovery | Pairing / Prep | Special Capabilities |
|---|---|---|---|
| **LG webOS TV** | Auto (SSDP) | Accept prompt on TV | Native pointer cursor, Air Mouse, exact volume & OLED brightness sliders, Screen Off, live inputs, apps, Wake-on-LAN |
| **Samsung Tizen TV** | Auto (SSDP) | Tap **Allow** on TV | Ambient/Art Mode, Frame TV full power-off (long-press Power), Numpad, colors, apps, Wake-on-LAN |
| **Sony Bravia TV** | Auto (SSDP) | Set **Pre-Shared Key** in TV IP Control settings | Exact 0–100 volume slider, live inputs, apps, Wake-on-LAN |
| **Vizio SmartCast TV** | Auto (LAN port `7345`) | Enter 4-digit PIN shown on TV | Live inputs, apps, numpad, captions, info, exit |
| **Roku TV / Stick / Box** | Auto (SSDP) | None *(ensure Mobile App Control is enabled)* | Live inputs (Roku TV), channels/apps, Instant Replay, Find Remote chime, Search |
| **Amazon Fire TV** | Auto (ADB port `5555`) | Enable **ADB Debugging** & accept prompt | D-Pad, media controls, installed apps, Settings shortcut |
| **NVIDIA Shield** | Auto (mDNS) | 6-char Android TV PIN + optional **Shield Companion** pairing | Voice Search via phone mic, native mouse cursor, Air Mouse, hold-OK/Home, installed apps with icons, live typing |
| **Android TV / Google TV** | Auto (mDNS) | 6-char pairing code on TV | D-Pad, Swipe Pad, live typing, apps & custom deep-link shortcuts |
| **Kodi Media Center** | Auto (mDNS + SSDP + scan) | Enable **HTTP Remote Control** (`8080`, optional login) | **In-App Library Browser** (Movies/Shows/Music/Search), **live Now Playing & scrubbing**, **Subtitles & Audio Track Picker**, exact 0–100 volume slider, add-ons with thumbnails, Playback OSD |
| **Plex Player** | Auto (GDM `32412` / `32500`) | Enable **Advertise as player** in Plex app | **In-App Library Browser** (with LAN Plex Server auto-discovery & casting), **live Now Playing & scrubbing**, **Subtitles & Audio Track Picker**, D-Pad, exact volume slider, Play/Pause/Stop/Rewind/FF, OSD, Context Menu |
| **Jellyfin Client** | Auto (UDP `7359` / `8096`) | Sign in with Jellyfin username/password or API key | **In-App Library Browser**, **live Now Playing & scrubbing**, **Subtitles & Audio Track Picker**, live **Player switcher** (control Shield/TV/PC Jellyfin clients), exact volume slider, direct typing, OSD |
| **PC over Wi-Fi** | Auto (UDP `47890`) | Run **TV Power PC Server** + 6-digit PIN | Sub-ms trackpad, Air Mouse, full keyboard, Couch Remote, App/Steam launcher, Wake-on-LAN, auto DHCP IP heal, TV HDMI Link |
| **PC over Bluetooth** | Scan / Pair | Pair directly from TV Power (no PC software needed) | Native Bluetooth HID trackpad, Air Mouse, full keyboard, Couch Remote |
| **Smart Lights (Yeelight)** | Auto (LAN) | Enable **LAN Control** in Yeelight app | Individual bulbs, Room Groups, custom Presets/Scenes, brightness, color temp & RGB |

---

## 2. Navigating TVs, Streamers & Media Centers

### Navigation Modes: D-Pad, Touchpad & Swipe Pad
Tap the **navigation mode button** (top-center next to Power and Keyboard) to cycle between available navigation pads:

- **D-Pad:** Classic directional ring with press-and-hold repeat for fast scrolling through long menus.
- **Touchpad** *(LG webOS, NVIDIA Shield, PC Couch Remote)*: Smooth relative cursor movement on screen — drag to move, tap to click, or use the dedicated Left/Right click buttons.
- **Swipe Pad** *(all TVs, streamers & media centers)*: Eyes-free gesture pad — swipe Up/Down/Left/Right to navigate without looking at your phone, tap center for OK, and long-press center on NVIDIA Shield for context menus.

**Touchpad & Pad Settings (`Settings › Controls & Gestures`):**
- **Default navigation pad:** Pick whether your remote opens in D-Pad, Touchpad, or Swipe Pad per device.
- **Fullscreen touchpad:** When D-Pad is your default on LG/Shield/PC Couch, enable this so pressing and holding the Touchpad button opens a full-screen cursor surface (hold until the border fills to lock it open; tap **Exit** or press **Back** to close).
- **Vibration feedback:** Toggle **Touchpad vibration** and **Swipe Pad vibration** independently per device.

### Volume, Brightness & Channel Pills (and Volume Passthrough)
- **Tap** the top or bottom of a vertical pill to step up/down, or **drag smoothly** along the pill.
- **Physical phone volume buttons** always control the active TV, streamer, or PC's volume while the app is open.
- **Separate Volume Target (Volume Passthrough):** Controlling NVIDIA Shield, Kodi, Plex, Jellyfin, Fire TV, or a PC connected to your TV? Pick a different saved TV or PC under **Settings › Controls & Gestures › Volume Target** (or **Settings › PC Controls & Features › Volume Target**, or **long-press Mute** directly on the remote) so the Volume pill, Mute button, hardware volume keys, Home-Screen Widgets, Lock Screen Remote, and QuickPad all adjust your target TV/PC automatically.
- **LG webOS Right Pill:** Defaults to OLED **Brightness** slider. Switch it to **Channel +/−** anytime via **Settings › Controls & Gestures › Channel buttons instead of brightness**.
- **Minimal layout:** Hide the Volume pill, Brightness slider, or disable swipe gestures per device in **Settings › Controls & Gestures**.

### Power & Useful Long-Press Shortcuts
- **Tap Power:** Powers off an awake TV, or wakes a sleeping TV using Wake-on-LAN + automatic retry.
- **Long-press Power:**
  - **LG webOS:** Fires an LG IR power signal if your phone has an IR blaster.
  - **Samsung TV:** Performs a **full power-off** on Frame TVs (instead of toggling Art Mode), or fires a Samsung IR power signal (falling back to full power-off) on standard Samsung TVs.
  - **PC Couch Remote (Wi-Fi):** Sends **Wake-on-LAN** to wake a sleeping PC *(tapping Power when the PC is offline also sends Wake-on-LAN)*.
- **Long-press Back:** Sends device-specific long-back / Exit / Escape actions.
- **Menu / Settings button:** Automatically matches each brand's stock remote icon (**Gear** on LG/Samsung/Vizio, **\*** on Roku, **Hamburger** on Shield/Android TV/Fire TV/Sony/Kodi/Plex/Jellyfin).

### In-App Media Library Browser, Now Playing & Track Picker *(Kodi, Plex & Jellyfin)*
- **Live Now Playing, Scrubbing & Expanded Player:** Whenever Kodi, Plex, or Jellyfin is playing media, a live **Now Playing** bar automatically displays LAN cover art, title & episode/artist subtitle, Play/Pause & Stop controls, elapsed/total timestamps with smooth 1-second ticking, and an accent-tinted scrub bar to jump to any timestamp. Tap the poster or title to open the draggable **Expanded Now Playing** sheet with larger artwork, collapsible episode/movie **Details** (year, runtime, rating, genres, plot), **Prev / −10s / Play-Pause / +30s / Next**, and **Tracks / Repeat / Shuffle / Stop**. In portrait mode the compact bar cleanly swaps into the top shortcuts slot without shifting or resizing any remote buttons; in landscape it stays visible alongside your shortcuts.
- **Pinned Library Shortcuts:** When nothing is playing on Kodi, Plex, or Jellyfin, the top shortcut slot displays quick-launch **Recent · Movies · TV Shows · Music** library shortcuts (customizable per device under **Settings › Library & Add-ons** / **Library Shortcuts**), opening the Library Browser straight to that section.
- **Subtitles & Audio Track Picker (`Tracks`) & Kodi Sync Offset:** Tap **Tracks** on the bottom row to open a half-height draggable sheet (drag the top handle up or down to any height) with **Subtitles** and **Audio** tabs. Pick **Off** or any available track with language, codec/channels, and **Forced / SDH / Default** badges; when a video includes 6+ tracks, a live filter bar appears automatically. On **Kodi**, a built-in sync bar lets you nudge subtitle or audio timing in fast **±1 s** or fine **±100 ms** steps with a 1-tap **Reset**.
- **Library Browser:** Tap the **Library** button (centered directly below the D-Pad/Touchpad) on any **Kodi**, **Plex**, or **Jellyfin** remote to open a half-height draggable media browser right on your phone:
  - **Browse & drill down:** Switch between **Recent**, **Movies**, **TV Shows** (drill into **Seasons → Episodes**), and **Music** (or your real Plex/Jellyfin library views) with local LAN poster artwork.
  - **Live search & details:** Filter your library instantly from the search bar, tap any movie/episode for plot overview & runtime/rating details, or tap **▶** for instant playback on the active player (also triggering **Auto-switch TV HDMI** when linked).
  - **Plex Media Server setup:** TV Power automatically scans your LAN via UDP GDM (`port 32414`) and checks your player host (`port 32400`). Tap **Server** in the Library header — or **Plex Media Server** under **Settings › Manage Devices › [Plex]** — anytime to edit or clear a custom LAN IP (IPv4/IPv6) or optional `X-Plex-Token`.

### Voice Search *(NVIDIA Shield)*
- Tap the **Voice** microphone button (upper-right next to Home & Mute) to stream your phone's microphone directly to Google Assistant and in-app voice search (Play Store, SmartTube, YouTube, Home) over Android TV Remote Protocol v2 (`port 6466`).
- A themed draggable listening sheet displays a live audio level visualizer, stops automatically on trailing silence or as soon as Shield finishes recognizing speech, and releases the microphone immediately on dismiss or pause.
- Once microphone permission is granted, TV Power also automatically joins TV-initiated voice prompts (such as clicking an in-app microphone icon on Shield).

### 123 Numpad Bottom Sheet
On TVs that support numeric channel entry (LG, Samsung, Vizio, Sony, Android TV), tap **123** to open a compact bottom sheet with:
- A thumb-friendly `0–9`, Dash (`–`), and `OK` (Enter) dialer with live digit echo preview.
- A TV channel utility strip (**`Ch −`**, **`Ch +`**, **`List`**, and **`Live TV`**).
- Dismiss instantly by tapping the **Close (✕)** button, tapping outside the sheet, or pressing Back.

### App Shortcuts & Add-ons
- Open **Settings › App Shortcuts** (or **Apps & Shortcuts** on PC) and tap **Load Apps** (or **Load Kodi Add-ons**) to pick which apps appear in the top shortcut strip on your remote. All app icons are loaded directly from your devices over your local LAN — never from Google Play or cloud CDNs.
- **Display style:** Toggle **Large text buttons** right inside **App Shortcuts** (or during Quick Setup) to switch between circular icons and large text buttons per device.
- **Reorder:** Drag and drop shortcuts inside Settings to arrange them in your preferred order.
- **Manual Android TV / Shield apps:** Add any app by package name (e.g. `com.plexapp.android`) or deep-link URL (e.g. `plex://`).

### Customizable Extra Remote Buttons
Every TV, streamer, and media center exposes device-specific extra buttons along the bottom row — such as LG's **Screen Off / Picture / Sound / More**, Samsung's **Ambient / Guide**, Roku's **Replay / Find Remote / Search**, Kodi/Plex/Jellyfin's **Stop / OSD / Audio / Subtitles**, or Fire TV's **Settings**.

You can hide any buttons you don't use (or hide all of them for a clean, minimal remote) per device in two ways:
1. **Long-press any extra button** directly on the remote.
2. Open **Settings › Controls & Gestures › Extra Remote Buttons**.

### On-Screen Keyboard
Available on LG, Samsung, Sony, Roku, Fire TV, Shield, Android TV, Kodi, Jellyfin, and PCs *(Vizio and Plex do not expose text input)* — tap **Keyboard** to type using your phone's full keyboard:
- **NVIDIA Shield, Android TV & PC Couch Remote:** Streams keystrokes live as you type with instant in-place mid-sentence editing, autocorrect, Backspace (including on an empty field), and Enter to submit. On NVIDIA Shield and Android TV, TV Power also auto-opens the keyboard dialog whenever a TV text field gains focus while keeping the TV's own on-screen Gboard intact when you switch away.
- **LG webOS, Samsung, Sony, Roku, Fire TV, Kodi & Jellyfin:** Type your phrase and tap **Send**. *(On newer webOS 25/26 TVs that restrict third-party typing, TV Power automatically falls back to opening your text as a TV web search.)*

---

## 3. Gyroscope Air Mouse

Turn your phone into an **LG Magic Remote–style pointer** using its built-in gyroscope — available on **LG webOS**, **NVIDIA Shield**, **Wi-Fi PC**, and **Bluetooth PC**. *(Automatically hidden on phones without a gyroscope.)*

### How to Use Air Mouse
1. Open any pointer surface:
   - **LG / Shield / PC Couch Remote:** Switch to **Touchpad** mode (or open the **Fullscreen Touchpad** overlay) and tap the **Air** / **Air Mouse** pill.
   - **PC Trackpad:** Tap the **Air** pill in the top-right corner of the trackpad.
2. **Aim naturally from the couch:** Gravity compensation aligns movement to true horizontal yaw and vertical pitch whether you hold your phone flat, tilted at a relaxed angle, upright, or in landscape. Screen orientation automatically locks while Air Mouse is active so tilting your phone to aim never triggers an accidental portrait↔landscape switch.
3. **Ergonomic thumb-reach click buttons:** Whenever Air Mouse is active on a device with Left/Right click buttons (PC Trackpad, Shield/PC Couch inline touchpad, fullscreen overlay, or QuickPad), the Left & Right click zones expand upward into comfortable thumb-reach distance and automatically shrink back when Air Mouse turns off. Built-in **120 ms click stabilization** freezes micro-jerk the moment your thumb taps so the cursor stays locked on target.
4. **Touch-clutch & typing auto-pause:** Press and hold your finger on the touchpad to pause Air Mouse while repositioning your wrist (or drag for pixel-precise fine adjustment). Air Mouse also **automatically pauses while the Android keyboard is open or typing** (showing a paused indicator and compact click strip) and resumes smoothly the instant you close the keyboard.
5. **Turn off anytime:** Tap the **Air** pill again or press Android's **Back** button. Air Mouse also **auto-pauses** whenever a dialog or sheet opens and **stops completely** when you lock your screen, switch apps, or switch devices — ensuring **0% idle battery drain**.

### One-Handed Mouse Scroll Wheel (Touchpad & Air Mouse)
Every pointer surface (**PC Trackpad**, **Inline Touchpad**, and **Fullscreen Touchpad Overlay** on LG webOS, NVIDIA Shield, Wi-Fi PC, and Bluetooth PC) includes a Volume-pill-style vertical **mouse scroll wheel**:
- **Slide up / down** anywhere on the wheel for smooth continuous scrolling with rolling notch feedback and detent haptics, or **tap / press-and-hold** the top (`▲`) or bottom (`▼`) half for stepped wheel clicks.
- **Right / Left / Both / Off toggle (per device):** Tap the small scroll-side icon button next to the **Air** pill to cycle between **Right side**, **Left side**, **Both sides**, or **Off** — saved independently per device (defaults to **Right** on Wi-Fi & Bluetooth PCs, and **Off** on LG webOS & NVIDIA Shield touchpads).
- **Steady Air Mouse scrolling:** Touching the scroll wheel pauses Air Mouse gyro aiming until you lift your thumb so the cursor stays pinned over the scrollable pane.

### Adjusting Sensitivity, Button Size & Hiding Air Mouse
- **Live Air Mouse Options sheet:** **Long-press the `Air` button** directly on the touchpad to open the **Air Mouse Options** sheet — adjust **Sensitivity** (`Low (Precise)`, `Balanced (Default)`, `Fast`, `Very Fast`, `Ultra`) and **Air Mouse Click Buttons** (`Compact (Standard)`, `Medium`, `Large (Thumb Reach)`, `Extra Large`) with live real-time preview behind the sheet. Both settings are saved **independently per device** and included in `.tvpower` backups (PCs use a faster default cursor gain tuned for desktop/4K/multi-monitor screens).
- **Configure or hide per device:** Open **Settings › Controls & Gestures** (for TVs/Shield) or **Settings › PC Controls & Features** (for PCs) to toggle **Show Air Mouse**, adjust **Air Mouse Sensitivity**, or pick your **Air Mouse Click Buttons** size.

---

## 4. Controlling Your PC (Wi-Fi & Bluetooth)

TV Power supports two ways to control Windows and Linux PCs:

| Feature | Wi-Fi PC *(with PC Server)* | Bluetooth PC *(zero software)* |
|---|---|---|
| Sub-millisecond trackpad & Air Mouse | Yes (UDP) | Yes (Bluetooth HID) |
| Full keyboard, modifiers & `Fn` keys | Yes | Yes |
| Responsive mid-string cursor editing | Yes | Yes |
| PC Couch Remote layout | Yes | Yes |
| Custom PC keyboard shortcuts & categories | Yes | Yes |
| Live Caps Lock / Scroll Lock indicators | Yes | Yes |
| Audio Output Switcher & live volume/mute sync | **Yes** | — |
| Live Now Playing strip (track info & controls) | **Yes** | — |
| Hybrid Gamepad Mode (Xbox 360 & KB+Mouse) | **Yes** | — |
| Pin & launch PC Apps & Steam Games | **Yes** | — |
| Sleep / Wake-on-LAN | **Yes** | — |
| Works at OS Login / UAC / Elevated Apps | With Windows/Linux Service | Yes (native OS BT HID) |
| Works without Wi-Fi (travel/offline) | — | **Yes** |

### Multi-Touch PC Trackpad Gestures
| Gesture | Action |
|---|---|
| **1-finger drag** | Move mouse cursor |
| **1-finger tap** | Left click |
| **2-finger tap** | Right click |
| **2-finger drag** | Smooth vertical / horizontal scroll |
| **Scroll wheel pill** | One-handed continuous slide or tap/hold scroll (toggle Right / Left / Both / Off) |
| **Bottom click zone** | Integrated laptop-style Left / Right click (hold + drag cursor or scroll simultaneously; toggle in *PC Controls*) |
| **Pinch in / out** | Zoom in / out (`Ctrl + Scroll`) |
| **Long-press & drag** | Click & drag (shows Drag Lock badge; tap to release) |
| **Phone volume buttons** | Adjust PC system volume |

### Inline Keyboard, Responsive Cursor Editing & Modifier Dock
- **Type directly** in the dock below the trackpad with full Android keyboard predictions, autocorrect, and swipe typing.
- **Responsive mid-string editing:** Need to fix a typo earlier in a sentence? Tap mid-word in the phone's text box and edit — TV Power computes the minimal cursor movement (`Left`/`Right` + `Backspace` + insert) so it fixes only the changed characters instead of erasing and retyping the whole line. Works in the **PC Trackpad dock**, **PC Couch Remote keyboard dialog**, and **Floating QuickPad**.
- **Modifier keys (`Ctrl`, `Shift`, `Alt`, `Win`):**
  - **Short tap:** Arms the modifier as **one-shot** for the next key press (or tap again to cancel / send a standalone `Win` press).
  - **Long-press:** **Locks** the modifier on across multiple keys or clicks (e.g. lock `Ctrl` while clicking multiple files); tap again to release.
- **Quick keys & `Fn ▴` drawer:** Arrow keys (`← ↑ ↓ →`), `Tab`, `Esc`, `Bksp`, and `Del` sit directly on the main bar (press and hold to repeat). Tap **`Fn ▴`** to expand **`F1`–`F12`** plus **`Home`, `End`, `PgUp`, `PgDn`, `Ins`, `PrtSc`, `ScrLk`, `Pause`, `Caps`, and `Menu`**.

### PC Shortcuts, Categories & Apps/Steam Launcher
- **Top Bar & `More` sheet:** Frequently used shortcuts sit on the Top Bar above the trackpad, while **Media**, **Display**, **Power**, and your custom categories live in the **More** bottom sheet.
- **In-place visual organization:** Open **More → ≡ Organize** (or **Settings › PC Keyboard Shortcuts › Organize Shortcuts**) to drag & drop shortcuts between categories, create custom keyboard combos (e.g. `Ctrl+Shift+T`, `Win+D`, `Alt+F4`), adjust chip sizes (**Small / Medium / Large**), or hide categories.
- **Apps & Steam Games *(Wi-Fi PC)*:** Open **Settings › PC Apps & Games** (or tap **Apps** inside QuickPad) to browse installed Windows/Linux apps and Steam games with icons and pin one-tap launchers to your remote or widgets.

### Audio Output Switcher & Now Playing Strip *(Wi-Fi PC)*
- **Audio Output Switcher:** Tap the live **`🔊 72%`** (or **`Muted`**) pill in the top-left corner of the PC trackpad to open the Audio Output sheet. Drag the master volume slider, tap the mute toggle, or switch default playback devices (Speakers, Headphones, HDMI TV, Bluetooth headset) in one tap on Windows (Core Audio) and Linux (PipeWire/PulseAudio).
- **Now Playing Strip:** Automatically appears whenever your PC is playing media (Windows GSMTC / Linux `playerctl`) with track title, artist, and Prev / Play-Pause / Next controls. Skip buttons automatically grey out and disable when the active player doesn't support skipping — matching the Windows media overlay — and track text refreshes immediately after skipping.
- **Customize Trackpad & Placement:** Open **Settings › Controls & Gestures › PC Controls** to choose where the **Now Playing Bar** appears (**Above Trackpad**, **In More Menu**, or **Off**) and toggle **Show Audio & Volume Button** or **Show Gamepad Button** on/off per PC.

### Hybrid Gamepad Mode *(Wi-Fi PC)*
Tap the **Gamepad** icon pill on the PC trackpad to open a full-screen landscape multi-touch controller:
- **Xbox 360 Mode:** Emulates a native Xbox 360 controller over low-latency UDP (`L/R` analog sticks, `LT/RT`, `LB/RB`, D-Pad, `A/B/X/Y`, Back, Start, Guide). Works natively out of the box on Linux via `/dev/uinput`; on Windows, install the optional free **ViGEmBus** driver (easily checked or downloaded from the PC Server tray menu).
- **KB + Mouse Mode *(zero extra drivers)*:** Works immediately on any Windows or Linux PC with built-in **FPS / WASD**, **Platformer**, and **Retro** presets, adjustable **Look Sensitivity**, and full **Custom** per-button key remapping.

### PC Couch Remote
Prefer a TV-style living-room remote for your HTPC or gaming PC?
1. Enable **Settings › PC Controls & Features › Couch Remote**.
2. Your PC switches to a clean D-Pad / Touchpad / Swipe Pad / Air Mouse layout with Volume/Mute, Play/Pause/Prev/Next, Keyboard, and Power controls (when connected, tap Power for the PC power menu; when offline or on long-press for Wi-Fi PC, sends Wake-on-LAN).
3. Tap the **Menu** button to open your **More** PC shortcuts sheet, or **long-press Menu** anytime to jump straight back to the full PC Trackpad & Keyboard layout.

### Re-pairing & Automatic IP Recovery *(Wi-Fi PC)*
- **Re-pair in place:** If you clear paired devices on the PC Server, you don't need to delete the PC or rebuild your shortcuts. Re-pair with a fresh 6-digit PIN from **Settings › Manage Devices › [PC] › Re-pair Wi-Fi PC**, by **long-pressing the PC's device pill**, by tapping the **orange banner or status dot** (in Trackpad or Couch Mode), or by tapping the **QuickPad status header**.
- **Automatic DHCP IP healing:** If your router assigns your PC a new local IP address, TV Power automatically probes your LAN by the PC's saved MAC address, updates the saved IP silently, and reconnects without re-pairing.

### TV HDMI Link (Auto-Switch TV Input)
If your PC or external streaming/media device (**NVIDIA Shield, Amazon Fire TV, Kodi, Plex, Jellyfin, or Roku streaming stick**) is plugged into an LG, Samsung, Sony, Vizio, Roku, or Android TV / Google TV:
1. Open **Settings › PC Controls & Features** (for PCs) or **Settings › TV HDMI Link** (for streaming/media devices).
2. Pick your **Linked TV** and its **TV HDMI Input** (e.g., `HDMI 2`).
3. Toggle **Auto-switch TV HDMI** on — on your first button press, app launch, or trackpad/Air Mouse input from the main app, **Home-Screen Widgets**, **Lock Screen Remote**, or **QuickPad**, TV Power automatically switches the linked TV to that HDMI port (skipping the switch on LG/Roku if the TV is already on that input, and skipping PC sleep/shutdown/lock actions).

---

## 5. TV Power PC Server (Windows & Linux)

The lightweight standalone native Rust companion server (zero runtime dependencies, minimal memory footprint) enables ultra-low-latency Wi-Fi PC control, app/Steam launching, and Wake-on-LAN.

### Installing
Download from the [GitHub Releases](../../releases/latest) page:
- **Windows 10/11:** Run `tvpower-server-windows-x86_64-<ver>.exe` directly — no installer or admin rights required.
- **Ubuntu / Debian / Mint / Pop!_OS:** `sudo apt install ./tvpower-server_*_amd64.deb`
- **Arch / Manjaro / EndeavourOS:** `sudo pacman -U ./tvpower-server-*-x86_64.pkg.tar.zst`
- **Fedora / openSUSE / RHEL:** `sudo dnf install ./tvpower-server-*.rpm`
- **Any Linux Distro (Portable):** `chmod +x TVPower-Server-*-x86_64.AppImage && ./TVPower-Server-*-x86_64.AppImage`

**Windows Service location:** If you enable the optional Windows Service, the executable is installed to `C:\ProgramData\TVPowerServer\tvpower-server.exe` (registered as `TVPowerPcService` with automatic restart recovery and a built-in watchdog that automatically restores the non-elevated taskbar tray icon if it ever closes), and you can delete the downloaded `.exe` afterwards. *(In Windows Service mode, Windows Session 0 isolation uses three small processes — the Session 0 network service, a Session 1 input agent for desktop/UAC control, and the taskbar tray companion — totaling ~4–5 MB of memory; standard User Mode runs as a single ~1–2 MB process.)*

**Encrypted LAN transport:** Wi-Fi PC connections automatically negotiate **ChaCha20-Poly1305 AEAD** TCP encryption, HMAC-SHA256 challenge-response authentication (with V2 downgrade pinning), and HMAC-authenticated UDP motion/gamepad packets — with zero re-pairing needed.

### Windows Tray Icon, Pairing Protection & Full System Control
The tray icon shows live server health at a glance:
- **Normal icon:** Server running and ready (hover to see live LAN IP and connected phone name).
- **Dimmed/Stopped badge:** Server paused.
- **Alert badge:** Windows Firewall is blocking incoming connections.

Right-click (or click) the tray icon to access the grouped menu *(automatically localized in English and French)*:
- **Status:** Live server status, connected device count, and **Xbox 360 Gamepad Driver (ViGEmBus)** status — displays read-only *(Installed)* when ready, or opens the official ViGEmBus Releases page in one click if not yet installed.
- **Server:** **Start / Stop Server**, **Install / Uninstall Windows Service (One-Time Setup)** (lets your phone control Administrator apps, UAC prompts, and the Windows login screen automatically on every boot), **Start on Windows Boot**, and **Fix Windows Firewall**.
- **Security & Pairing:** **Show Pairing PIN** (with **Dismiss**, **Decline (15m)**, per-IP rate limiting, and fullscreen focus protection), **Lock New Pairings** (appears once a device is paired to reject new pairing attempts on shared Wi-Fi), and **Clear All Paired Devices**.
- **Tools:** **View Connection Logs…**, **Check for Updates…**, and **Quit**.

### Linux Wayland / X11 System Service
Native `.deb`, `.pkg.tar.zst`, and `.rpm` packages install `/usr/lib/udev/rules.d/99-tvpower-uinput.rules` and `tvpower-server.service`. Enable system-wide Wayland, X11, and login-screen input support anytime with:
```bash
sudo systemctl enable --now tvpower-server.service
```

---

## 6. Home-Screen Widgets, QuickPad & Lock Screen Remote

### Three Customizable Home-Screen Widgets
Add widgets from your Android launcher's widget picker under **TV Power**:

1. **Quick Action (`1×1` / `2×1`):** A single-tap tile bound to any command (Power, Mute, Screen Off, Input, Play/Pause), an App Shortcut, a Smart Lights toggle/scene, or opening a specific device.
2. **Mini Remote (`4×1` / `4×2`):** A resizable 1-to-5 button remote bar pinned to a specific device or following your active device.
3. **D-Pad Remote (`3×3` / `4×3`):** A full directional pad plus a customizable bottom row (e.g., Back, Home, Volume, Input, Pad, Keyboard).

**Interactive Widget Setup:**
- Tap any slot in the live preview to change its action (filtered automatically to commands supported by the chosen device).
- **Drag and drop** slots to reorder or swap buttons on the D-Pad or Mini Remote.
- Each widget displays a live **connection dot**, device badge with transport icon (Wi-Fi/Bluetooth), and adapts its labels automatically to Light/Dark themes and widget size.

### Floating QuickPad
Tap the **Pad**, **Keyboard**, **Keys**, **Apps**, or **Inputs** button on any widget or the Lock Screen Remote to pop open **QuickPad** — a lightweight floating bottom sheet over your current app without launching the full remote.

Tabs adapt automatically to the target device:
- **PCs:** `Trackpad`, `Keyboard` *(with mid-string cursor editing + Esc/Tab/Win/Arrows)*, `Keys` *(saved PC shortcuts)*, and `Apps` *(pinned PC apps & Steam games)*.
- **TVs / Streamers:** `Touchpad` *(LG/Shield)*, `Swipe Pad`, `D-Pad`, `Keyboard`, `Apps`, and `Inputs`.

### Lock Screen Remote
Control your TV or PC straight from the Android lock screen without unlocking your phone:
1. Open **Settings › Lock Screen Remote** and turn it on.
2. Customize which buttons appear and whether **Target Device** follows your active device or stays pinned to one device.
3. **Lock-screen-only & Away From Home awareness:** Appears automatically when your phone locks and hides when unlocked. Enable **Hide When Away From Home** to automatically hide the lock screen remote and pause home-screen widgets when you leave your home Wi-Fi.
4. **Keep Bluetooth Connected for Widgets *(optional)*:** Keeps Bluetooth PCs connected for instant widget taps (showing a minimal silent notification with a **Disconnect** button) and stops automatically when the PC disconnects.

---

## 7. Smart Lights (Yeelight LAN)

Control local Wi-Fi **Yeelight** bulbs right inside TV Power with zero cloud delay:
1. Open the official **Yeelight** app → select each bulb → **Settings › LAN Control** → turn **On**.
2. In TV Power, tap **Add Device → Smart Lights** to create a Smart Lights profile.
3. Open **Settings › Smart Lights** (or the Smart Lights screen) to:
   - **Scan & Add Bulbs:** Discover all LAN-enabled Yeelight bulbs on your Wi-Fi.
   - **Control Bulbs:** Tap to toggle power, adjust brightness, warm/cool color temperature, or full RGB color.
   - **Create Room Groups:** Group multiple bulbs (e.g., *Living Room*, *TV Bias Lights*) to dim or toggle them together.
   - **Save Presets / Scenes:** Capture custom lighting moods (e.g., *Movie Night*, *Bright*, *Warm Dim*) and trigger them in one tap from the app or a **Quick Action** home-screen widget.

---

## 8. Layouts, Themes & Customization

### Adaptive Portrait, Landscape & Tablet Layouts
- **Portrait:** Ergonomic one-handed remote with thumb-reachable D-Pad, volume/brightness pills, and customizable bottom extras.
- **Landscape (Phones):** Automatically rearranges into a **zero-scroll 2-column remote** so every control fits on screen without scrolling the outer layout. On **PC remotes**, landscape uses a ~43% Trackpad / ~57% Control split with a 1-tap **Swap Sides (`⇄`)** button (saved per PC and included in `.tvpower` backups), a clean **`Shortcuts` · `Numpad` · `Fn`** + **`More ▾`** bar (with all More categories including PC Apps & Games scrolling smoothly inline), a built-in **4×5 Desktop Numpad**, a **4-row F1–F12 & Nav deck** with live CapsLock/ScrollLock LEDs, and a fixed **2-row non-scrolling modifier & arrow key deck**.
- **Tablets (`600dp+`):** Expands spacing, margins, and touch targets cleanly for larger screens.

### Built-in Themes & Per-Device Identity
Open **Settings › Appearance & Display** (app-wide) or **Settings › Theme & Accent** (per device):
- **8 Built-in Themes:** **Dark**, **Light**, **Nord**, **Dracula**, **Monokai**, **One Light**, **Catppuccin**, and **Solarized Light**.
- **Per-Device Identity:** Assign a unique theme, custom accent color (with full RGB/hex color picker), and optional **Accent OK Button** to each device so you know at a glance which room/device you're controlling.
- **Keep Screen On:** Enable in **Settings › Appearance & Display** if you use a phone as a dedicated coffee-table remote.
- **Swap Volume & Right Pill:** Enable under **Settings › Appearance & Display › Remote Layout** to move the Volume slider to the right side of the D-Pad for easier right-handed reach.
- **App Language:** Switch between **System Default**, **English**, and **Français** anytime under **Settings › Appearance & Display › Language** (supported on Android 8–16; spatial layouts such as the D-Pad, touchpads, gamepad, and keyboard rows remain ergonomically LTR in RTL locales).

### Unified Settings & Grouped Controls
- **Persistent auto-scrolling device switcher:** Switch between any paired device from the pill bar at the top of the Settings Hub or any device-scoped sub-page (**Controls & Gestures**, **App Shortcuts / Library & Add-ons**, **TV HDMI Link**, **Theme & Accent**) — opening Settings automatically centers the currently selected device onscreen even when many devices are saved.
- **Grouped Controls & Gestures:** Options are organized into clean cards (**Trackpad & Layout**, **Air Mouse**, and **Volume** on PCs; **Navigation & Pointer**, **Volume / Volume & Brightness / Volume & Channels**, **Buttons & Haptics**, and **Power** on TVs & media players), automatically showing only controls supported by the selected device.
- **Dedicated global sections:** **Remote Layout** (under **Appearance & Display**) and **Bluetooth Widgets** (under **Lock Screen Remote**, shown whenever a Bluetooth PC is paired) keep global options logically separated.
- **100% LAN-only privacy option:** Toggle **Automatically check for updates** off in **Settings › About & Updates** if you prefer zero outbound internet checks (all remote controls and app icons already stay strictly on your local LAN).

### Developer Preview Mode
Want to preview how another TV brand, streamer, or PC remote looks before pairing?
Open **Settings › About & Updates › Developer Preview Mode** to add offline demo remotes for any of the 14 supported device ecosystems — including full PC controls (Audio Output Switcher, Now Playing, Air Mouse, scroll wheel, click zone, and Gamepad) with live toast feedback. Enabling Developer Preview Mode also reveals a top-left **DEV** pill opening the draggable **Developer Test Lab** for live connection status, protocol isolation switches, and shareable diagnostics.

---

## 9. Offline Backup & Restore (`.tvpower`)

Move your entire setup to a new phone or keep an offline backup with zero cloud accounts:
1. Open **Settings › Backup & Restore**.
2. Tap **Backup Settings** to save or share a single `.tvpower` file.
   - Optionally enter a passphrase to encrypt the file with **AES-256-GCM** (PBKDF2-HMAC-SHA256) — recommended because backups include TV pairing tokens and PC keys.
3. To restore on any phone, tap **Restore Settings** inside Settings — or simply **tap the `.tvpower` file** in your phone's Files app or messaging app and open it with TV Power.

**What's included:** All saved devices, pairing keys/tokens/certs, app shortcuts, PC keyboard shortcuts & categories, PC media/trackpad & Hybrid Gamepad mappings, TV HDMI Link rules, Air Mouse & scroll wheel preferences, per-device themes & accents, Smart Lights & scenes, Lock Screen Remote preferences, and App Language.

*(Note: Android home-screen widgets are assigned phone-specific IDs by your launcher and must be re-placed after restoring, and Bluetooth PCs require a quick re-pair with the new phone's Bluetooth radio.)*

---

## 10. Troubleshooting & Battery Tips

### Common Setup Fixes
- **TV won't wake from standby:** Enable **Wake on LAN / Turn on via Wi-Fi + Quick Start+** (LG), **Power On with Mobile** (Samsung), or **IP Control** (Sony) in your TV's Network settings.
- **NVIDIA Shield trackpad or installed app list not working:** Accept the one-time **Shield Companion** pairing prompt (port `8987`) when switching to Touchpad or opening Apps on Shield.
- **Bluetooth PC fails to connect:** If your phone was previously paired to the PC in Android's system Bluetooth settings, **unpair/forget the device on both your phone and PC**, then pair directly from inside **TV Power › Add Device › Connect PC via Bluetooth**.
- **Wi-Fi PC not discovered or won't connect:** Check the PC Server tray icon — if it shows an alert badge, click **Fix Windows Firewall**. Ensure your phone and PC are on the same LAN/subnet (guest Wi-Fi with AP isolation blocks local connections). If the PC's pairing was cleared, tap the orange status banner/dot or **Settings › Manage Devices › [PC] › Re-pair Wi-Fi PC**; if you see *"Pairing is locked"*, uncheck **Lock New Pairings** in the PC tray menu.
- **Jellyfin or Kodi not auto-discovered:** Tap **Enter IP address manually** (no need to wait for the scan) and enter your server's LAN `IP:port` (default `8096` for Jellyfin, `8080` for Kodi). This is especially helpful when Jellyfin runs inside Docker on a bridge network.
- **Roku not discovered:** On your Roku, set **Settings › System › Advanced system settings › Control by mobile apps** to **Default** or **Permissive**.

### Battery Life Design
TV Power is engineered for **near-zero idle battery drain**:
- **Automatic idle socket reaper:** All LAN WebSocket/TCP sessions stay warm while you're actively tapping and tear down cleanly ~25 seconds after backgrounding or after headless widget taps.
- **On-demand gyroscope:** Air Mouse registers hardware sensors **only while toggled ON** in the foreground and unregisters immediately on stop, pause, or device switch.
- **Zero background polling:** No background services run unless you explicitly enable Lock Screen Remote or Bluetooth PC Keep Connected — and even then, Home-Wi-Fi detection automatically pauses them when you leave home.
