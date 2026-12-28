package com.nic.lgpower.core.update

/**
 * Newest first (recent releases kept in-app to avoid bloating DEX strings; full release history
 * lives on GitHub Releases). Keep notes to one line each; the sheet shows them as single rows.
 */
object ReleaseNotes {

    data class Release(val code: Int, val name: String, val date: String, val notes: List<String>)

    fun since(lastSeenCode: Int) = all.filter { it.code > lastSeenCode }

    val all = listOf(
        Release(134, "1.76.0", "2026-12-28", listOf(
            "Added Apple TV (Beta) support over local Companion Link Wi-Fi (_companion-link._tcp.): Bonjour discovery (filtering out Macs & HomePods) with automatic ephemeral-port re-resolution after reboots, 4-digit PIN HAP SRP-6a pairing with Ed25519 signature verification, and encrypted ChaCha20-Poly1305 OPACK sessions",
            "Full Apple TV remote controls: D-Pad & Swipe Pad (tap OK vs. hold OK for context/edit menu, hold Home for Control Center), media skip, Siri button, wake/sleep, installed app shortcuts + custom bundle ID / URL deep links, live RTI keyboard input with focus detection & pre-fill/clear, TV HDMI Link, Volume Passthrough, QuickPad one-tap re-pair, and Demo Mode preview",
            "Stored Apple TV pairing keys per-phone (appletv_creds_<id>, excluded from .tvpower backups) so multiple phones pair independently without colliding and private keys stay local to each device",
        )),
        Release(133, "1.75.2", "2026-12-28", listOf(
            "Overhauled Smart Home room groups & lighting UX: dynamic group sliders shown only for device types present in the group (Lights, Blinds, Fans), drag-and-drop grouping with a floating drop dock for long device lists, 1-tap individual device toggle inside group cards, full Kelvin color-temperature spectrum slider, and unified inline lighting presets affecting only lights currently on",
        )),
        Release(132, "1.75.1", "2026-12-28", listOf(
            "Upgraded Home Assistant Smart Home UI with tailored controls & per-kind icons for every device type: Thermostats (climate.* target temperature stepper, dynamic HVAC mode pills & °C/°F auto-detection), Blinds/Covers (Open / Stop / Close & 0–100% position slider), Fans (0–100% speed slider), Switches & Plugs, and 1-tap Run buttons for stateless Scenes & Scripts",
            "Made mixed Smart Home profiles safer & clearer: Lights On / Lights Off targets only lights when plugs, blinds, thermostats, or scenes are also present, and section labels automatically adapt to DEVICES (+ Add) with a Climate filter in the Home Assistant import dialog",
        )),
        Release(131, "1.75.0", "2026-12-28", listOf(
            "Added local Home Assistant support: auto-discovers Home Assistant hubs via mDNS (_home-assistant._tcp.), authenticates with a Long-Lived Access Token over local HTTP/HTTPS (port 8123), and imports lights (brightness, Kelvin/mireds color temperature & RGB/HS color), switches, plugs, fans, blinds/covers, scenes, and scripts with searchable multi-select filtering and single-request batch state refresh across rooms, presets, widgets, and Lock Screen Remote",
            "Refactored internal remote drivers, media player controllers, Air Mouse pointer sink, LAN discovery coordinator, and per-device preference cleanup/backup exclusions for cleaner architecture and reliability across all supported devices",
        )),
        Release(130, "1.74.0", "2026-12-28", listOf(
            "Added LG webOS Audio Output Switcher (TV Speaker, HDMI ARC / eARC, Optical, Bluetooth, Wired Headphones, Line Out, and dual outputs) with live active detection inside the upgraded steady-height Output | Sound Mode sheet, plus an optional standalone Audio Out extra button",
            "Brought Sony Bravia TVs to parity with live Audio Output switching (TV Speakers / Audio System / HDMI), Screen Off (Picture Off) on both the remote and home-screen widgets, and post-drag volume refresh",
            "Brought Vizio SmartCast TVs to parity with an exact 0–100 volume slider (backed by LevelWriteQueue + live polling), live SDR/HDR Picture Mode picker, Audio Output (Speakers) & EQ sound picker, and per-phone vizio_pair_device_id backup exclusion",
        )),
        Release(129, "1.73.6", "2026-12-28", listOf(
            "Added SDR, HDR10, and Dolby Vision Picture Mode switching for LG webOS TVs: fixes Standard mode ID ('normal' instead of 'standard'), auto-detects the active dynamic range when exposed by the TV, and provides a steady-height SDR / HDR / Dolby Vision tab selector remembered per HDMI input, webOS app, and Live TV source when firmware blocks reading pictureMode",
            "Serialized LG Volume & Brightness slider writes (LevelWriteQueue) so rapid dragging sends clean latest-value updates without flooding the TV, cancels cleanly on interrupted gestures, refreshes brightness reliably after picture-mode switches, and resumes level polling consistently after returning from background",
            "Improved LG webOS 1.x compatibility and UI resilience: added 404 fallback on getPowerState, post-turnOff status grace, clean Screen Off reset + unsupported toast when a TV rejects screen power-off, Android 10+ left-edge back-gesture exclusion on touchpads, and lifecycle/device-switch guards on picker sheets",
        )),
        Release(128, "1.73.5", "2026-12-27", listOf(
            "Excluded per-phone Plex client identifier (plex_client_identifier) from .tvpower backups so cloning a backup onto a second phone keeps independent Plex commandID streams without affecting single-phone restores",
        )),
        Release(127, "1.73.4", "2026-12-26", listOf(
            "Fixed pairing multiple phones to the same NVIDIA Shield / Android TV at the same time: each installation now generates a unique persistent client TLS certificate Subject (CN=tvpower-<id>) and unique port-6467 / port-8987 client names (automatically rotating legacy shared CN=tvpower certs on re-pair) so pairing a second phone no longer overwrites the first phone's TrustStore entry",
            "Added unique per-install client IDs for Jellyfin (DeviceId), Samsung Smart TV (new pairings, preserving existing tokens), and Plex (X-Plex-Client-Identifier) so multiple phones can control the same media player or TV simultaneously without token or commandID collisions",
        )),
        Release(126, "1.73.3", "2026-12-26", listOf(
            "Fixed Kodi remote OK, D-Pad (Up/Down/Left/Right), Back, and Play/Pause buttons to match native Android TV remote behavior: routes OK, D-Pad, and Back through Kodi 19+'s Input.ButtonEvent (KB keymap) so OK opens the playback OSD during fullscreen video (and selects buttons when OSD or menus are open), D-Pad seeks/navigates via Kodi's active window keymap, Back closes OSD or exits fullscreen cleanly, and Play/Pause starts the highlighted menu item when idle — with automatic fallbacks for older Kodi (< 19)",
        )),
        Release(125, "1.73.2", "2026-12-26", listOf(
            "Fixed in-app Download & Install failing to open the Android package installer on the first try on low-RAM / Android Go tablets (such as Lenovo TB-7306F): switched to Android's native PackageInstaller.Session API with foreground-aware launch, automatic hardened ACTION_VIEW fallback, cached verified APK reuse, and automatic install resumption after granting 'Install unknown apps'",
            "Filtered the in-app update dialog's 'What's new' summary to show only Android App changes (hiding PC Server bullets and version headers) and reorganized GitHub Release notes so Android App changes appear above PC Server changes",
        )),
        Release(124, "1.73.1", "2026-12-26", listOf(
            "Fixed NVIDIA Shield / Android TV OK and Back buttons inside Kodi (OK now opens the Video OSD instead of pausing, tap Back exits fullscreen cleanly instead of stopping, and long-press Back holds Back to stop playback — while keeping port-6466 Gboard hygiene and instant mid-sentence typing intact)",
            "Improved bottom-sheet drawer resizing (Library, Tracks, and Expanded Now Playing): lowered minimum compact height and cushioned downward shrink drags so making drawers slightly smaller no longer triggers accidental dismissal",
        )),
        Release(123, "1.73.0", "2026-12-26", listOf(
            "Added draggable Expanded Now Playing sheet for Kodi, Plex, and Jellyfin (tap cover art or title): larger artwork, collapsible episode/movie Details (year, runtime, rating, genres & plot), precision scrubbing, Prev / −10s / Play-Pause / +30s / Next, and Tracks / Repeat / Shuffle / Stop",
            "Added Pinned Library Shortcuts (Recent, Movies, TV Shows, Music) in the idle top slot for Kodi, Plex, and Jellyfin, plus fast ±1 s and fine ±100 ms Subtitle & Audio Sync offset controls with 1-tap Reset inside Kodi's Tracks sheet",
            "Reorganized Settings and polished remote ergonomics: split PC Controls into Trackpad & Layout (with Touchpad Scroll Wheel & Swap Landscape Sides), Air Mouse, and Volume cards; separated Remote Layout and Bluetooth Widgets; added Plex Media Server editing in Device Detail; increased spacing between Volume/Brightness sliders and the D-pad across all screen sizes; auto-scrolled overloaded Settings & Remote device pill bars to keep the active device onscreen; and removed Customize extra buttons from the header device picker",
            "Added Kodi JSON-RPC 2.0 poll batching with adaptive idle backoff (65–80% less foreground Wi-Fi traffic) and completed a full stability & API 26–36 compatibility pass (malformed locale tag protection, dedicated poster loader pool, Plex IPv6 support, non-stacking Settings dividers, PC Couch Mode deduplication, and dialog/lifecycle hardening)",
        )),
        Release(122, "1.72.0", "2026-12-26", listOf(
            "Added interactive Subtitles & Audio Track Picker (Tracks button) for Kodi, Plex, and Jellyfin: pick Off or any subtitle/audio stream with language, codec, channels, and Forced / SDH / Default badges, a 2-tab Subtitles | Audio switcher with zero height jump, live filter search for large track lists (6+ tracks), and instant in-place track switching",
            "Upgraded the Tracks and Media Library bottom sheets to open cleanly at half-height by default and freely drag up or down to any height via the top grab handle without accidentally dismissing",
        )),
        Release(121, "1.71.0", "2026-12-26", listOf(
            "Added live Now Playing & interactive scrubbing for Kodi, Plex, and Jellyfin: displays cover art, title & episode/season subtitle, elapsed/total timestamps, Play/Pause & Stop controls, smooth 1-second local progress ticking, and exact drag-to-seek scrubbing over LAN",
            "Swapped the Now Playing bar cleanly into the top app-shortcuts slot in portrait mode with a fixed slot height so remote buttons never resize or shift when playback starts or stops (while keeping shortcuts and Now Playing side-by-side in landscape)",
        )),
        Release(120, "1.70.0", "2026-12-26", listOf(
            "Added In-App Media Library Browsing for Kodi, Plex, and Jellyfin: tap Library on your remote to browse Recent items, Movies, TV Shows (with Show → Season → Episode drill-down), and Music with local LAN poster thumbnails, live search, plot/metadata previews, 1-tap playback, and LAN auto-discovery for Plex Media Server",
            "Added Volume Passthrough / Separate Volume Target: route any device's Volume pill, Mute button, phone hardware volume keys, Home-Screen Widgets, Lock Screen Remote, and QuickPad to a different saved TV or PC (configured per device in Settings or by long-pressing Mute on the remote)",
        )),
        Release(119, "1.69.2", "2026-12-24", listOf(
            "Expanded Air Mouse Left & Right click buttons upward into natural thumb-reach distance whenever Air Mouse is active across PC Trackpad (portrait & landscape), Shield/PC Couch touchpad, fullscreen overlay, and floating QuickPad — with per-device Compact / Medium / Large / Extra Large sizing in Settings and live resizing by long-pressing the Air pill",
            "Automatically paused Air Mouse aiming while typing on the Android keyboard (with paused status indicator and smooth resume stabilization on keyboard close) and locked screen orientation while Air Mouse is active so aiming never triggers accidental portrait↔landscape rotations",
        )),
        Release(118, "1.69.1", "2026-12-24", listOf(
            "Fixed crash when rotating between landscape and portrait mode (resolved ScrollView/FrameLayout view-state ID collision and added automated cross-layout parity tests)",
            "Kept active PC, Shield, and TV connections warm across portrait↔landscape rotations (zero reconnect delay) and hardened key executor & voice sheet teardown during rapid orientation changes",
        )),
        Release(117, "1.69.0", "2026-12-24", listOf(
            "Added working NVIDIA Shield Voice Search via the phone microphone: fixed raw PCM field-31 framing, server-side VoiceEnd handling, and cold-connect warmup on port 6466, with a themed draggable listening sheet, live amplitude visualizer, silence auto-stop, and automatic join on TV-triggered voice prompts",
            "Redesigned the Landscape PC Remote with a ~43% / 57% split, 1-tap Left/Right side swap (saved per PC & backed up), zero outer scrolling so the trackpad and bottom keyboard dock stay fully visible, clean Shortcuts / Numpad / Fn tabs + More ▾, all More categories (including PC Apps & Games) scrollable inline, built-in 4×5 Desktop Numpad, 4-row F1–F12 & Nav deck with live Lock LEDs, and fixed 2-row non-scrolling modifiers & arrows",
        )),
        Release(116, "1.68.1", "2026-12-24", listOf(
            "Fixed .tvpower Backup exporting Developer Preview demo devices and demo shortcuts when Developer Preview Mode is turned on, and restored active_tv to the real active device automatically",
            "Prevented Fullscreen Touchpad Overlay hint text from overlapping visible Left/Right scroll wheels and aligned the PC Trackpad Left Click TalkBack accessibility label",
        )),
        Release(115, "1.68.0", "2026-12-24", listOf(
            "Fixed NVIDIA Shield getting stuck on \"Use the keyboard on your mobile device\" when switching to another device or closing TV Power: stopped sending port-8987 IME queries on connect and routed Shield D-pad and text input cleanly over Android TV Remote Protocol v2 (port 6466) so Gboard stays intact",
            "Rebuilt NVIDIA Shield & Android TV typing for instant response and consistent mid-sentence editing: fixed RemoteImeShowRequest counter parsing that caused dropped characters and delays, switched to atomic in-place range edits (~20–50 ms per edit) with zero UI debounce, kept automatic keyboard popup on Shield text fields, and moved IME sync to a dedicated worker lane",
            "UX/UI consistency & widget fixes: made all bottom-sheet drawers draggable by their top handle, restored PC Wi-Fi & Bluetooth device selection in Widget setup, aligned QuickPad LG/Shield touchpads with Air Mouse and scroll wheel controls, unified dialog/theme styling, and replaced the legacy About & Updates icon",
            "Expanded Developer Preview Mode with full PC remote controls (Audio Output Switcher, Now Playing, Air Mouse, scroll wheel, integrated click zone, Gamepad) and a draggable DEV Test Lab sheet for live connection inspection and protocol diagnostics",
        )),
        Release(114, "1.67.0", "2026-12-23", listOf(
            "Added end-to-end ChaCha20-Poly1305 AEAD encrypted Wi-Fi PC transport with HMAC-SHA256 challenge-response authentication, V2 downgrade pinning, verified MAC IP-heal, and 8-byte HMAC-SHA256 authenticated UDP motion & gamepad datagrams (zero re-pairing, backward-compatible with older PC Server <= v2.4.1)",
            "Added adaptive Wi-Fi PC keepalive (2.5 s while actively typing/moving, relaxing to 8 s when idle) and aligned 2 MB + 2 MB disk/RAM icon cache caps for lower radio wakeups and predictable memory footprint",
            "Hardened Android 15/16 compatibility & lifecycle hygiene: added display-cutout insets and narrow-screen button stacking in Gamepad Mode, fixed bottom-sheet/observer/audio-listener leaks, preserved lazy Air Mouse sensor init, tightened IPv6 URL bracketing & VPN routing, scoped Shield certificate pinning, blocked Samsung cleartext token downgrade, zeroized backup crypto buffers, and localized remaining device-picker labels",
        )),
        Release(113, "1.66.3", "2026-12-23", listOf(
            "Made Touchpad & Air Mouse scroll wheel visibility/side (Right / Left / Both / Off) per-device — defaulting to Right on Wi-Fi & Bluetooth PCs and Off on LG TV & NVIDIA Shield touchpads, with automatic .tvpower backup & device-deletion cleanup",
        )),
        Release(112, "1.66.2", "2026-12-23", listOf(
            "Added Tailscale & WireGuard VPN-aware socket routing and home-network reachability: Tailscale (100.64/10 & fd7a:115c:a1e0::/48) and off-subnet WireGuard / subnet-routed devices now route cleanly through the active VPN tunnel on both Wi-Fi and cellular without breaking local LAN TVs behind full-tunnel VPNs",
            "Decoupled the entire devices/ remote-driver package from ui/, quickaccess/, and Android R.string resources (introducing IconFileCache, RemoteAction, ActionOutcome, ProbeReason, PcDriverHelpers, and DeviceUiLabels) for cleaner architecture and easier third-party integration",
        )),
        Release(111, "1.66.1", "2026-12-23", listOf(
            "Fixed PC Trackpad scroll wheel and hint text jumping to the top when the Android keyboard opens — both now stay centered inside a dedicated middle zone between the top pills and bottom click area, with adaptive wheel sizing and clean overflow hiding when space is tight",
        )),
        Release(110, "1.66.0", "2026-12-23", listOf(
            "Added an integrated laptop-style Left / Right click zone inside the bottom of the PC Trackpad with true simultaneous multi-touch (hold Left or Right while dragging the cursor or using the scroll wheel; toggleable per PC under Settings › Controls & Gestures › PC Controls)",
            "Added Swap Volume & Right Pill under Settings › Appearance & Display so right-handed users can place the Volume pill on the right side of the D-Pad",
            "Upgraded offline .tvpower Backup & Restore to preserve App Language on Android 13+ via LocaleManager and refresh Lock Screen Remote monitors, driver connections, Bluetooth widget services, and widget status caches immediately on restore",
            "Stability pass across PC Trackpad, Inline Touchpad, and Fullscreen Touchpad Overlay multi-touch: prevented spurious clicks during button-held clutching, isolated concurrent drag/scroll Air Mouse pause sources, and ensured held mouse buttons and scroll wheels always release cleanly on pause or focus loss",
        )),
        Release(109, "1.65.0", "2026-12-23", listOf(
            "Added a Volume-pill-style vertical Mouse Scroll Wheel control on both regular Touchpad and Air Mouse surfaces (PC Trackpad, Inline Touchpad, and Fullscreen Touchpad Overlay across LG webOS, NVIDIA Shield, Wi-Fi PC, and Bluetooth PC) with smooth slide scrolling, tap/hold stepped scroll, and gyro stabilization while scrolling in Air Mouse mode",
            "Added a compact 4-state scroll-wheel toggle button next to the Air button to cycle Right → Left → Both → Off with one tap (remembered across sessions)",
            "Improved Gamepad Mode battery efficiency: switched the KB + Mouse right-stick aiming loop to event-driven (0 CPU wakeups/sec when idle or in Xbox 360 mode) and added immediate Wi-Fi PC socket cleanup when leaving the app directly from Gamepad",
        )),
        Release(108, "1.64.0", "2026-12-23", listOf(
            "Added Wi-Fi PC Audio Output Switcher & live volume/mute sync: tap the live volume pill on the PC trackpad to adjust master volume, toggle mute, or switch Windows/Linux audio playback outputs in one tap",
            "Added Wi-Fi PC Now Playing strip with fast track refresh on skip, Windows OSD-matched greyed-out Prev/Next buttons when unavailable, and a 3-way placement setting (Above Trackpad, In More Menu, or Off) plus toggles to show/hide the Audio and Gamepad pills under Settings › Controls & Gestures › PC Controls",
            "Added Wi-Fi PC Hybrid Gamepad Mode (full-screen landscape multi-touch controller): switch between native virtual Xbox 360 emulation (via ViGEmBus on Windows or built-in /dev/uinput on Linux) and zero-driver KB + Mouse mode with FPS/WASD, Platformer, Retro, and custom key remapping + Look Sensitivity",
            "Added full French localization for both the Android app and PC Server, an in-app Language picker under Settings › Appearance & Display, consolidated duplicate strings, and locked spatial controls (D-Pad, touchpads, gamepad, keyboard bars) to LTR for RTL languages",
        )),
        Release(107, "1.63.0", "2026-12-22", listOf(
            "Added post-pairing Quick Setup onboarding (live theme & accent gradient preview, Controls & Gestures, labeled TV HDMI Link, App Shortcuts, and + Pair Another Device), plus Skip-for-now zero-device preview mode and non-jumping device discovery lists",
            "Redesigned Settings into a unified 5-slot device hub with a persistent device switcher pill bar, grouped Controls & Gestures cards, inline Large text buttons toggle inside App Shortcuts, and Wi-Fi PC Re-pair option",
            "Switched NVIDIA Shield & PC app icons to 100% local LAN-only loading (removed all Google Play & Steam CDN requests), aspect-fitted wide Shield banners inside circular badges, and added an Automatically check for updates toggle in Settings › About & Updates",
            "Hardened PC Wi-Fi typing & connection recovery: faster half-open socket detection with auto-flush on reconnect, immediate Gboard autocorrect flush, bounded mid-sentence coalescing, pure-caret flush-on-tap, distinct Wi-Fi/Bluetooth pill icon colors, and neutral PC More button styling",
            "Major stability, Android 8–16 compatibility & architecture pass: fixed Android 13–16 Bluetooth broadcast receiver export flag, IPv6 Kodi/LAN host handling, same-origin Basic Auth checks, concurrent discovery snapshots, dialog lifecycle auto-dismiss, and consolidated driver/UI modules",
        )),
        Release(106, "1.62.1", "2026-12-22", listOf(
            "Prepared the app for multi-locale translation (extracted XML, Kotlin UI, manifest, and notification strings with Android <plurals>, BCP-47 localeFilters, per-app language config, and Locale.ROOT protocol safety)",
            "Hardened LAN & security controls: enforced private-LAN-only trust-all TLS with redirects disabled, verified stored Shield/Android TV certificates on port 6466, excluded credentials from Android 12+ device-to-device transfers, and moved APK update signature verification off the main thread",
            "Improved reliability, battery life, and UI polish: fixed Kodi/Plex/Jellyfin home-network detection, prevented socket/dialog/pairing leaks on rotation, made long picker sheets scrollable, moved icon decoding off the main thread, improved TalkBack/RTL support, and cleared all Android Lint errors",
        )),
        Release(105, "1.62.0", "2026-12-22", listOf(
            "Expanded TV HDMI Link & Auto-Switch HDMI beyond PCs to all external streaming and media devices (NVIDIA Shield, Amazon Fire TV, Kodi, Plex, Jellyfin, and Roku streaming sticks) via Settings › TV HDMI Link",
            "Fixed Auto-Switch TV HDMI not triggering from Home-Screen Widgets, the Lock Screen Remote, or floating QuickPad, with smart session deduplication, automatic reset when switching to the TV, and skip guards for PC Sleep/Shutdown/Lock actions",
            "Refactored graduated PC & HDMI modules into clean architecture boundaries (TvHdmiLink, PcModePrefs, RemotePrefs, core AirMouseEngine, PcKeyboardLogic, DpadHighlightView, SwipePadGesture, and LgTouchpadGesture)",
        )),
        Release(104, "1.61.1", "2026-12-22", listOf(
            "Fixed the PC Trackpad Air Mouse button disappearing after switching from PC Couch Remote back to the regular Trackpad layout",
            "Removed duplicate Show Air Mouse and Air Mouse Sensitivity rows from Settings › Controls & Gestures when a PC is in Couch Remote mode so PC Air Mouse settings always live in one place under PC Controls & Features",
        )),
        Release(103, "1.61.0", "2026-12-21", listOf(
            "Added gyroscope Air Mouse cursor aiming for LG webOS, NVIDIA Shield, Wi-Fi PC, and Bluetooth PC — with gravity-compensated natural couch aim, touch-clutch pause, click stabilization, per-device sensitivity presets (long-press the Air button), and a per-device Show Air Mouse toggle in Settings",
            "Promoted PC Couch Remote from Experimental to a standard feature under Settings › PC Controls & Features for both Wi-Fi and Bluetooth PCs",
            "Upgraded PC Couch Remote and floating QuickPad keyboards to responsive mid-string cursor editing so fixing words mid-sentence moves the cursor instead of erasing and retyping the whole line",
            "Hardened Air Mouse lifecycle and performance: zero-IPC cached display rotation across portrait & landscape flips, automatic pause when modal sheets or dialogs open, Back button to turn Air Mouse off, and full preference cleanup on device deletion",
        )),
        Release(102, "1.60.2", "2026-12-21", listOf(
            "Updated the TV Power app launcher icon with a new 45°-tilted midnight-slate remote emblem, crimson power dot, segmented D-Pad, and wireless signal waves",
            "Added a dedicated Android 13+ Material You monochrome themed icon and updated the Android Recents task icon to match",
        )),
        Release(101, "1.60.1", "2026-12-21", listOf(
            "Fixed NVIDIA Shield & Android TV on-screen keyboard Send button not dismissing the dialog or reporting typing errors, and fixed Jellyfin session cache eviction and duplicate 4-second polling",
            "Hardened LAN host validation, WebSocket/pointer socket host checks, icon redirect & auth scoping, updater URL validation, Jellyfin/Plex/Samsung header & path sanitization, and backup restore guards",
            "Improved Android 8–16 compatibility: prevented Bluetooth widget foreground service crashes when permission is revoked, added API 26–27 Bluetooth HID guards, added edge-to-edge bottom-sheet & QuickPad insets, enabled Predictive Back in Setup, and improved rotation/landscape layout handling",
            "Hardened NSD discovery shutdown against race crashes, cleaned up Fire TV pause lifecycle & compiler warnings, and expanded automated security & compatibility tests",
        )),
        Release(100, "1.60.0", "2026-12-21", listOf(
            "Added local-LAN Plex client remote (GDM UDP + TCP port 32500 discovery, D-Pad, Play/Pause/Stop/Rewind/FF, OSD, Context Menu, and exact 0–100 volume slider)",
            "Added local-LAN Jellyfin client remote (UDP 7359 + TCP 8096 discovery with Docker bridge IP handling, username/password or API key sign-in, live Player switcher, direct keyboard typing, exact 0–100 volume slider, and playback controls)",
            "Made manual IP entry available immediately during Setup without waiting for the Wi-Fi scan to finish, and kept the open manual entry card intact if scan results arrive",
            "Formatted default Plex and Jellyfin names consistently (\"Plex (device)\" / \"Jellyfin (server)\") and updated Add Device labels and Developer Preview Mode to cover all 14 ecosystems",
        )),
        Release(99, "1.59.0", "2026-12-21", listOf(
            "Added adaptive Landscape & Tablet layouts — rotate any phone for a zero-scroll 2-column remote or side-by-side PC trackpad + keyboard dock, with spacious tablet margins and touch targets on 600dp+ screens",
            "Matched the Menu/Settings button icon across the remote, widgets, and Lock Screen Remote to each brand's stock physical remote (Gear on LG/Samsung/Vizio, * Options on Roku, Hamburger on Shield/Android TV/Fire TV/Sony/Kodi)",
            "Added a \"Customize extra buttons…\" shortcut in the remote header device menu and a helpful toast hint if all extra buttons are hidden so users can always restore them in one tap",
            "Unified power, inputs, apps, and text dispatch onto RemoteDriver across all 8 TV/streamer ecosystems, split Settings XML into 10 per-page layouts, and extracted modular Setup/Main companion files",
            "Added GitHub Actions CI and Robolectric UI smoke tests covering all 12 ecosystems, portrait/landscape/tablet layouts, Pixel 8 zero-scroll landscape measurement, and every Settings sub-page",
        )),
        Release(98, "1.58.0", "2026-12-21", listOf(
            "Added local LAN support for Amazon Fire TV (ADB), Vizio SmartCast TVs (PIN pairing + live inputs), Sony Bravia TVs (Pre-Shared Key + exact volume + live inputs + apps), and Kodi Media Center (JSON-RPC 2.0 + 4-channel discovery + add-ons with thumbnails)",
            "Added customizable per-device Extra Remote Buttons (unified single bottom row with Stop/OSD/Subtitles/Audio for Kodi, Replay/Find/Search for Roku, CC/Info/Exit for Vizio & Sony, Settings for Fire TV) — hide or show any extra button per device via Settings or long-press",
            "Redesigned the 123 Numpad as a compact bottom sheet with inline digit echo, tap-outside/Close dismissal, and a clean TV channel utility strip",
            "Expanded Home-Screen Widgets & floating QuickPad with capability-gated Channel +/−, Rewind/Fast Forward, Stop, Captions/Subtitles, Ambient Mode, TV Guide, Instant Replay, Find Remote, Search, and a new TV/Streamer/Kodi Keyboard panel",
            "Added Developer Preview Mode (Settings › About & Updates) to test all 12 ecosystems offline with sample shortcuts and inputs without affecting real paired devices",
            "Fixed soft-keyboard scrolling on Android 8–16 across Setup, Device Details, Settings, and Widget Config, aligned remote icons (hamburger Menu, Roku * Options, Find Remote chime waves, 3×3 Apps grid, full-color RGBY dots), and extracted device-agnostic core utilities",
        )),
        Release(97, "1.57.1", "2026-12-21", listOf(
            "Fixed fullscreen Touchpad Overlay click buttons not responding and NVIDIA Shield / Android TV Numpad digits & controls not firing on tap",
            "Fixed volume slider dragging breaking after pausing or switching devices mid-drag, stale volume bars carrying across TVs, and rapid device-switch status/MAC races",
            "Fixed Android 8.0 (API 26) crash when opening the floating Remote Pad, plus improved deleted-device, keyboard dismissal, and Open App handoff handling",
            "Fixed newly saved widgets briefly flashing red due to main-thread probing, added BroadcastReceiver ANR timeout guards, prevented stale probes overwriting live taps, and stopped blind Wake-on-LAN from falsely marking devices connected",
            "Fixed Lock Screen Remote unlock race and process-restart recovery, prevented Bluetooth widget idle timers from disconnecting active in-app sessions, isolated pinned Samsung & Shield widget targets, and surfaced Roku ECP permission guidance on HTTP 403",
            "Completed device-agnostic RemoteDriver architecture across all 6 device ecosystems, cleaned up project layout, modernized Gradle for AGP 9/10, and expanded automated tests (264 Android + 23 PC Server tests)",
        )),
        Release(96, "1.57.0", "2026-12-21", listOf(
            "Fixed Bluetooth PC widgets failing in the background on Android 12–16 by adding a connectedDevice bridge service with a toggleable Keep Bluetooth Connected mode for ~10 ms taps, seamless app-to-home handoff, and verified HID delivery with retry",
            "Added live green/red connection status dots next to the device name on all home-screen widgets, widget live previews, and the floating widget popup overlay across every device type",
            "Fixed LG TV Touchpad and pinned-device widget switching by isolating pinned client keys, reusing live command/pointer sessions across device switches, recovering stale dead pointers immediately, and preventing parent scroll interception",
            "Added per-device FIFO command queues, warm pinned-session reuse across LG, Samsung, and Shield widgets, and verified action flushing so rapid widget taps stay instant and in order",
            "Refactored core architecture (unified AppPrefs, LanHostValidator, RemoteDriver registry, ActiveDeviceMode, and modular Smart Lights sheets) and hardened concurrency, TLS/LAN validation, and backup/restore coverage",
        )),
        Release(95, "1.56.5", "2026-12-20", listOf(
            "Fixed pinned LG webOS widgets and Wake-on-LAN passing swapped client-key/MAC arguments, plus Wi-Fi PC App Shortcuts failing to load in floating pads and widgets",
            "Fixed adding a second Samsung TV overwriting the active device's pairing key, leaked Samsung/LG WebSockets, Shield TLS socket leaks, and Roku Wake-on-LAN error toasts",
            "Fixed Android 14–16 Open Remote widgets, PendingIntent slot collisions, PC Keys widget target defaults, empty D-Pad bottom bars, multi-VLAN false Away, and Lock Screen Remote sticking unlocked",
            "Fixed same-type device switching (Lights/LG/Wi-Fi PC MAC backfill), stopped background Wi-Fi PC & Shield keepalives on switch/pause, and cleared Handler/dialog/hold leaks",
            "Fixed PC touchpad right-click/pinch-Ctrl edge cases, drag-and-drop shortcut sync on outside drop, SmartHomeController slider crashes, and SetupActivity first-run recovery",
        )),
        Release(94, "1.56.4", "2026-12-20", listOf(
            "Fixed pinned LG webOS widgets and Lock Screen Remote Prev/Next Track and Input buttons, added a pointer-socket drain so key presses aren't dropped, and tightened unreachable timeouts",
            "Fixed pinned Samsung TV Power widgets waking off/standby TVs in ~1 s via HTTP standby probe + Wake-on-LAN instead of waiting through WebSocket timeouts",
            "Fixed floating Inputs picker on pinned non-active Roku TV widgets querying the active device's IP instead of the pinned Roku TV",
            "Fixed multi-PC Wi-Fi widgets routing commands and Sleep to the exact pinned PC IP instead of reusing another connected PC's socket",
        )),
        Release(93, "1.56.3", "2026-12-20", listOf(
            "Fixed NVIDIA Shield D-Pad widget OK button not working and queuing subsequent widget taps until opening the app by routing OK through Shield Companion (port 8987)",
            "Added FLAG_RECEIVER_FOREGROUND and a 4.5 s goAsync watchdog to widget and Lock Screen Remote broadcasts so a slow network call can never stall Android's broadcast queue",
            "Updated pinned Shield widgets to use paired Shield Companion (port 8987) first for instant navigation/media keys and fixed the Shield D-Pad Menu/Settings button",
            "Strictly bounded Shield port 6466 per-frame timeouts and port 8987 auth handshake timeouts, and verified target IP matching across multi-Shield setups",
        )),
        Release(92, "1.56.2", "2026-12-20", listOf(
            "Fixed Bluetooth PC connection wedging at the OS level by replacing SERVICE_GUARANTEED L2CAP QoS with spec-safe SERVICE_BEST_EFFORT and automatic OS-default QoS fallback",
            "Added self-healing Bluetooth HID profile reset on manual reconnect, floating pad retry, and widget taps so stuck connections recover automatically without toggling system Bluetooth",
            "Fixed Bluetooth PC reachability check and stale connection-state detection after backgrounding",
        )),
        Release(91, "1.56.1", "2026-12-20", listOf(
            "Fixed NVIDIA Shield / Android TV \"Could not reach Shield\" errors in widgets and the remote by sharing one process-wide TLS session, fixing handshake race conditions, and adding Wake-on-LAN retry for sleeping devices",
            "Fixed LG webOS widgets pinned to a non-active TV failing to authenticate due to swapped MAC and client-key parameters",
            "Fixed Samsung TV and Shield / Android TV app shortcuts from pinned widgets and the floating panel launching on the wrong TV instead of the pinned target",
            "Improved Samsung TV widget reliability by reusing warm WebSocket sessions, draining commands before socket close, and falling back to port 8001 for legacy TVs",
            "Fixed Wi-Fi PC widget Power button sleeping an awake PC reliably even after idle disconnect (and waking via Wake-on-LAN when off), plus Bluetooth PC OK shortcut auto-connect",
        )),
        Release(90, "1.56.0", "2026-12-20", listOf(
            "Redesigned Widget Setup with interactive live previews — tap any button to edit, drag to reorder or swap 3×3 D-Pad slots, and customize all 9 D-Pad buttons plus the bottom bar",
            "Added Input Source as the default top-right D-Pad widget button across all TVs (LG, Samsung, Roku, and Android TV / Google TV) with a floating Inputs switcher for LG and Roku",
            "Home-screen widgets now adaptively show centered button labels when space permits and hide them cleanly when resized small, matching Light and Dark themes",
            "Made Lock Screen Remote strictly lock-screen-only so it appears automatically when locked and never clutters the notification drawer while using your phone",
            "Improved battery life and responsiveness by removing Wi-Fi RSSI Binder IPC wakeups, pooling background threads, coalescing async widget updates, and removing transient PC reconnect banner flashes",
        )),
        Release(89, "1.55.2", "2026-12-20", listOf(
            "Fixed Bluetooth PC widgets (Keyboard, Trackpad, Key Shortcuts, and media controls) failing with Not Connected by actively establishing the Bluetooth HID link with live status and tap-to-retry",
            "Replaced colored dots on home-screen widgets with Wi-Fi and Bluetooth transport icons matching the in-app device pill bar",
            "Fixed NVIDIA Shield in-app status dot showing red while connected and aligned connection status dots consistently across all devices",
            "Aligned D-Pad Remote widget and floating D-Pad corners with the in-app remote (Home top-left, Input/Source or Mute top-right, Back bottom-left, Menu/Options bottom-right)",
        )),
        Release(88, "1.55.1", "2026-12-20", listOf(
            "Removed Notification Drawer Controls (Quick Settings tiles) to simplify Settings, eliminate system-tile desyncs, and reduce APK size (~1.18 MB)",
            "Renamed the Settings Hub entry to Lock Screen Remote and improved active-device synchronization for Lock Screen Remote and Home-Screen Widgets",
            "Cleaned up repository structure and documentation",
        )),
        Release(87, "1.55.0", "2026-12-20", listOf(
            "Added full Roku TV and streaming device support (SSDP discovery, ECP remote, keyboard typing, app shortcuts, and HDMI switching)",
            "Redesigned Home-Screen Widgets (Shortcut Button, Remote Bar, D-Pad Remote) with floating Trackpad/Swipe/D-Pad/Keyboard overlay that never pulls the app to foreground",
            "Added optional Lock Screen Remote with device badges and automatic away-from-home hiding to save battery",
            "Added live drag-and-drop PC shortcut organization directly in the Top Bar and More sheet, with PC Apps & Steam Games as a first-class category",
            "Expanded Auto-Switch TV HDMI across LG, Samsung, Roku, and Android TV / Google TV, plus a reorganized 1-screen Settings Hub and ~17% smaller APK",
        )),
        Release(86, "1.54.1", "2026-12-19", listOf(
            "Improved Bluetooth PC mouse responsiveness with instant radio wake-on-touch, drift-free HID pacing, and 7.5 ms QoS negotiation",
            "Fixed LG TV app shortcut icons falling back to single-letter circles by upgrading public CDN URLs to HTTPS and retrying on connect",
        )),
        Release(85, "1.54.0", "2026-12-18", listOf(
            "Added portable Settings Backup & Restore (.tvpower file) with optional AES-256-GCM passphrase encryption — no account required",
            "Overhauled Bluetooth PC pairing & multi-phone reliability with native phone naming, 1-tap Re-pair, and clean HID unregistration",
            "Added 1-tap in-place Re-pair for NVIDIA Shield and Android TV / Google TV in Device Info",
            "Eliminated remote-switching delay with instant in-place switching, warm connections, cached shortcut views, and ART Baseline Profile",
        )),
    )
}
