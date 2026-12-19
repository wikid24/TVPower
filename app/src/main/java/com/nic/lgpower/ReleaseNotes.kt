package com.nic.lgpower

/**
 * Newest first. `code` is the versionCode that shipped the release; everything before
 * 1.22.0 shipped as versionCode 1, which is fine because [since] only ever filters
 * against codes from 1.30.0 onwards (the first release that stored a marker).
 * Keep notes to one line each; the sheet shows them as single rows.
 */
object ReleaseNotes {

    data class Release(val code: Int, val name: String, val date: String, val notes: List<String>)

    fun since(lastSeenCode: Int) = all.filter { it.code > lastSeenCode }

    val all = listOf(
        Release(86, "1.54.1", "2026-12-19", listOf(
            "Improved Bluetooth PC mouse responsiveness: restored instant radio wake-on-touch, removed per-move preference lookups, ensured Active-mode keep-warm starts immediately on reconnect, eliminated sender-loop cadence drift, and added 7.5 ms guaranteed HID QoS negotiation with graceful fallback",
            "Fixed LG TV app shortcut icons falling back to single-letter circles by upgrading public HTTP CDN icon URLs to HTTPS, supporting relative LAN icon paths, preventing mid-switch icon updates from being dropped, and retrying automatically once the TV connects",
            "Overhauled Copy connection report in Settings to run live diagnostics for every device type (LG TV, Samsung TV, Android TV / NVIDIA Shield, Wi-Fi PC, Bluetooth PC, and Smart Lights), fixed Android 12+ Wi-Fi status detection, added MAC address scrubbing, and added copy confirmation feedback",
        )),
        Release(85, "1.54.0", "2026-12-18", listOf(
            "Added portable Settings Backup & Restore (.tvpower file) with optional AES-256-GCM passphrase encryption — save via Files/Drive or Share Sheet, and restore from Setup, Settings, or by tapping any .tvpower file with no account or login required",
            "Overhauled Bluetooth PC pairing & multi-phone reliability: uses your phone's native Bluetooth name, adds 1-tap in-place Re-pair (preserving shortcuts & settings), forces Classic BR/EDR bonding, deduplicates multi-MAC scans, adds 1-tap Unpair on paired PCs, and cleanly unregisters HID when removing a Bluetooth PC",
            "Added 1-tap in-place Re-pair for NVIDIA Shield and Android TV / Google TV in Device Info when restoring onto a new phone or recovering a stale pairing",
            "Eliminated remote-switching delay and screen flicker by replacing Activity recreation with instant in-place switching in both the remote and Settings, keeping live connections warm, caching per-device shortcut views & pill highlights, pre-warming PC Trackpad and Smart Lights on idle, and offloading all disk/socket/Bluetooth work off the UI thread",
            "Reduced release APK size with full R8 code & resource shrinking, added an ART Baseline Profile for faster startup and smoother gestures, consolidated background threads into shared executors, and added an in-memory icon cache",
        )),
        Release(84, "1.53.0", "2026-12-18", listOf(
            "Added a Swipe Pad across all TV-style remotes (LG TV, Samsung TV, Android TV / Google TV, and NVIDIA Shield): swipe in any direction for a single crisp D-pad press, tap for OK, or press and hold for OK hold",
            "Updated the top Touchpad button to cycle smoothly between D-pad, Touchpad, and Swipe Pad (or D-pad and Swipe Pad on TVs without a pointer cursor) with live directional swipe feedback",
            "Added a per-device Swipe Pad Vibration toggle under Device Settings › Controls (off by default)",
            "Experimental (opt-in): PC Apps & Steam Games launcher now also discovers Microsoft Store / UWP apps (such as Spotify) with native icons alongside Steam games and Start Menu apps (requires PC Server v2.2.1)",
        )),
        Release(83, "1.52.1", "2026-12-18", listOf(
            "Fixed Bluetooth PC media and volume keys (Play/Pause, Previous, Next, Mute, Volume Up/Down) by restoring standard 2-byte Consumer Control HID reports compatible with Windows' cached Bluetooth descriptors",
            "Unified Hide/Show toggles across the app with consistent eye icons (Settings › Devices, Organize PC Shortcuts, PC More menu, and Smart Lights)",
            "Unified Smart Lights On/Off controls with consistent circular power icon buttons across light cards, group cards, and control sheets",
        )),
        Release(82, "1.52.0", "2026-12-18", listOf(
            "Added Smart Lights support (Yeelight LAN Control via UDP auto-discovery and pooled local TCP) built on a driver-based local smart-home architecture ready for future protocols",
            "Built a fast, OLED-friendly Lights & Groups screen: 1-tap All On/Off, instant default-named groups, drag-and-drop lights into/out of groups (and between groups), collapsible individual Lights list, exposed Brightness & Color Temperature sliders on every group card, and 1-tap inline renaming with instant keyboard",
            "Added customizable per-group Light Presets (tap to apply to a group, long-press to edit brightness, color temperature, or RGB color with live bulb preview, or tap + to save your current settings; also manageable in Settings)",
            "Added Hide/Show on Device Pill Bar: toggle which saved devices appear on the top quick-switch bar via the eye icon in Settings › Devices, the Edit Info toggle, or long-pressing any device pill (hidden devices remain accessible from the top title menu)",
        )),
        Release(81, "1.51.1", "2026-12-17", listOf(
            "Security hardening: made in-app APK signature verification fail-closed (validating exact package name and SHA-256 certificate digest, deleting unverified APKs, and purging stale cached updates)",
            "Security hardening: restricted self-signed icon TLS strictly to private LAN TV hosts while enforcing standard HTTPS verification and a 2 MiB size cap on external icon downloads",
            "Security hardening: validated widget provider ownership on exported widget config, enforced immutable PendingIntents, hardened Linux PC Server token storage against /tmp symlink attacks (PC Server v2.1.7), and removed dead legacy shortcut code",
        )),
        Release(80, "1.51.0", "2026-12-17", listOf(
            "Redesigned PC shortcuts into a compact, hideable Top Bar paired with a free-dragging More ▾ bottom sheet (inline ≡ Organize, Size S/M/L, Show/Hide) and a new default Miscellaneous category (Alt+Tab, Alt+F4, Task Mgr, Win+D) below Media; hiding the Top Bar moves its shortcuts into More while keeping More ▾ available",
            "Consolidated PC shortcut management in Settings and the remote into one unified drag-to-move Organize Shortcuts sheet, applied Small/Medium/Large sizing to both Top Bar and More buttons, unified monochrome media icons (including Mute and Stop), added Ctrl+Y / Ctrl+Shift+Z presets, and improved Add Shortcut scrolling",
            "Scoped all Device Controls per device profile (Touchpad instead of D-pad, Fullscreen Touchpad, Touchpad Vibration off by default, Volume/Brightness visibility & swipe, and PC Shortcut Button Size) and made the in-place D-pad touchpad toggle the default on TV remotes",
            "Fixed PC textbox double-typing after minimizing or switching remotes, auto-cleared the PC textbox on mouse clicks, and upgraded Bluetooth HID Consumer Control to a standard Variable bitmask for reliable Windows Mute & media keys",
        )),
        Release(79, "1.50.0", "2026-12-17", listOf(
            "Resized the TV remote layout for better ergonomics: made Power, Touchpad, and Keyboard more compact while enlarging the D-pad, OK button, directional arrows, Volume/Brightness pills, and surrounding navigation buttons",
            "Added per-device appearance customization: pick an optional accent color (off by default, with a per-device Accent Color on OK Button toggle), a per-device Remote Theme override, and a per-device TV Shortcut Style",
            "Reorganized Settings into clear Saved Devices, Device Settings (with an instant in-Settings device switcher showing Wi-Fi/Bluetooth icons), and App Settings sections, and added Device Type to Edit info",
            "Overhauled Create Custom Theme with 1-tap mood presets, Dark/Light background tones, an accent swatch grid, a live mini-remote preview, and optional collapsible fine-tuning",
        )),
        Release(78, "1.49.0", "2026-12-17", listOf(
            "Added a More Actions (...) button to the LG TV remote to open the TV's More Actions overlay (Quit App, Sound Bar Power, TV Functions)",
            "Added app name labels below every app shortcut icon across LG TV, Samsung TV, Android TV / Google TV, and NVIDIA Shield remotes",
            "Fixed Android Back while the Numpad or remote overlays are open so pressing Back returns to the remote instead of minimizing the app",
        )),
        Release(77, "1.48.1", "2026-12-16", listOf(
            "Fixed the TV keyboard overlay so pressing Android Back (or dismissing the soft keyboard) immediately returns to the remote in one step across LG TV, Samsung TV, Android TV, and NVIDIA Shield",
            "Styled the PC keyboard Fn drawer button as an accent-tinted pill with a disclosure chevron (Fn ▴ / Fn ▾) and long-press tooltip so the expandable F1–F12 and special keys drawer is easier to spot",
        )),
        Release(76, "1.48.0", "2026-12-16", listOf(
            "Added generic Android TV / Google TV support (Google TV Streamer, Sony Bravia, Walmart Onn, Chromecast with Google TV, etc.) with Input, Channel +/-, live keyboard, playback controls, and native app shortcuts — while preserving all NVIDIA Shield–specific mouse/touchpad and installed-app features for Shield devices",
            "Added drag-to-reorder (≡) for saved devices in Settings so you can arrange their exact left-to-right order on the remote",
            "Fixed a first-tap race condition when loading installed apps from NVIDIA Shield in Settings",
        )),
        Release(75, "1.47.1", "2026-12-16", listOf(
            "Fixed slow cascading backspaces and re-typing when editing mid-sentence in the PC remote textbox: now tracks the PC caret and coalesces rapid corrections into one minimal edit without touching the rest of the sentence",
            "Changed the ✕ button on the PC keyboard bar to clear only the textbox while keeping the keyboard open",
        )),
        Release(74, "1.47.0", "2026-12-16", listOf(
            "Added full Samsung Smart TV (Tizen 2016–2026) support with automatic SSDP/LAN discovery, one-tap pairing, Wake-on-LAN, and Frame TV long-press full power-off",
            "Tailored the Samsung TV remote layout with Source, Ambient/Art Mode, TV Guide, Channel +/- pill, Media, Colors, Numpad, Keyboard typing, and Samsung app shortcuts",
            "Refactored and simplified Android widgets, PC shortcut UI, and PC Server helpers",
        )),
        Release(73, "1.46.11", "2026-12-16", listOf(
            "Security hardening: restricted SettingsActivity to internal-only access and enforced HTTPS-only GitHub domains via network_security_config.xml",
            "Hardened the in-app updater to validate official GitHub HTTPS URLs across metadata and redirects, block SSL downgrade redirects, cap APK size, and verify APK archive headers before installing",
        )),
        Release(72, "1.46.10", "2026-12-16", listOf(
            "Added live Caps Lock & Scroll Lock state indicators on the PC remote (highlights Caps ● / ScrLk ● in the Fn drawer, Fn ● badge when collapsed, and CAPS/SCRLK ON in the input box) across both Bluetooth PC and Wi-Fi PC — including toggles from a physical PC keyboard",
            "PC Server v2.1.0: streams live host lock-key state (Windows & Linux) and cleans up the Windows tray menu (Install/Uninstall Windows Service, Start on Windows Boot when service is not installed, Clear All Paired Devices, and mutually exclusive Firewall option)",
        )),
        Release(71, "1.46.9", "2026-12-16", listOf(
            "Kept the PC keyboard text box and modifier/special-key bar always visible below the touchpad (removed the extra Keyboard button step)",
            "Enabled swipe/glide typing, autocorrect, and live visible text in the PC keyboard text box",
            "Fixed PC modifier keys (Win, Ctrl, Alt, Shift) so 2 taps cleanly trigger a standalone press (Down + Up); long-press locks",
            "Added drift tolerance (10dp) to PC touchpad long-press drag-lock so slight finger settling no longer cancels long-press",
        )),
        Release(70, "1.46.8", "2026-12-15", listOf(
            "Updated Show the Tour to support NVIDIA Shield, Wi-Fi PC, and Bluetooth PC in addition to LG TV, with tailored remote and Settings walkthroughs",
            "Added a Show brightness slider toggle in Settings for LG TVs (matching Show volume buttons)",
            "Unified Mute, Back, Keyboard, and Settings button icons across LG TV, NVIDIA Shield, PC, and Touchpad Overlay",
            "Made PC touchpad gesture instructions clearer and centered, and removed the redundant Wi-Fi/Bluetooth header row for more trackpad space",
        )),
        Release(69, "1.46.7", "2026-12-15", listOf(
            "Simplified PC Shortcuts in Settings: categories start collapsed with distinct elevated cards and left accent bars, while shortcuts are indented with a vertical guide rail in compact single-line rows",
            "Removed the shortcut color picker to keep the Add/Edit PC Shortcut dialog clean and uncluttered",
            "Kept Add Shortcut, Add Custom Category, Shortcut Button Size, and Reset Default Categories immediately visible below the collapsed categories",
        )),
        Release(68, "1.46.6", "2026-12-15", listOf(
            "Added custom user-created PC shortcut categories (add, rename, delete, show/hide, and reorder alongside built-in categories)",
            "Added per-shortcut custom color picker (10 accent colors + default) rendered in Settings and on PC remote chips",
            "Supported dragging PC shortcuts directly across categories in Settings (including into empty or custom categories)",
            "Added Reset Default Categories in Settings to restore built-in Shortcuts, Media, Display, and Power categories while keeping custom categories",
        )),
        Release(67, "1.46.5", "2026-12-15", listOf(
            "Organized PC shortcuts in Settings into collapsible category cards (Shortcuts, Media, Display, Power) with 1-tap Shown/Hidden toggles and per-category + buttons",
            "Added drag-to-reorder handles (≡) in Settings for both categories and individual shortcuts, reflected immediately on the PC remote screen",
        )),
        Release(66, "1.46.4", "2026-12-15", listOf(
            "Unified GitHub Releases bundle both Android and PC Server (now on its own v2.0.0+ version schema) while each auto-updater checks only its own component version",
            "Fixed Windows PC Server self-update file lock error (os error 32) when updating in Windows Service mode",
        )),
        Release(65, "1.46.3", "2026-12-15", listOf(
            "Decoupled Android app and PC Server releases: the Android updater now tracks only Android releases and ignores PC-server-only updates",
        )),
        Release(64, "1.46.2", "2026-12-15", listOf(
            "Fixed PC trackpad two-finger vertical scroll direction: dragging down now scrolls down and dragging up scrolls up (both Wi-Fi PC and Bluetooth PC)",
        )),
        Release(63, "1.46.1", "2026-12-15", listOf(
            "Organized PC shortcuts into clean categories (Shortcuts, Media, Display, Power) with a compact top tab strip, 1-tap Hide/Show category picker, and collapsible bar",
            "Added Media presets (Previous Track, Play/Pause, Next Track, Stop, Mute, Vol+/Vol-)",
            "Added Windows & Linux Display presets (PC Screen Only, Duplicate, Extend, 2nd Screen Only) via PC Server",
            "Added PC Power & System actions (Wake-on-LAN with automatic MAC discovery, Lock Screen, Sleep, Screen Off, Reboot, Power Off with safety confirmations)",
            "First persistently signed Release APK for seamless in-app updates, plus a clear pre-install signature check in AppUpdater",
        )),
        Release(62, "1.46.0", "2026-12-15", listOf(
            "Added in-app version update checking & APK installation on Android (Settings › Check for updates, plus a quiet daily check)",
            "Added built-in version update checking & self-update to TV Power PC Server on Windows (tray menu, User & Service mode) and Linux (tray menu + --check-update / --update)",
            "Updated Contact in Settings to open a prefilled GitHub Issue on wikid24/TVPower",
            "Removed the Google Play Tip Jar and Play Billing library dependency",
        )),
        Release(61, "1.45.2", "2026-12-15", listOf(
            "Standardized GitHub Release Android package naming to tvpower-android-<version>.apk to align with the Windows and Linux companion server packages",
        )),
        Release(60, "1.45.1", "2026-12-15", listOf(
            "Added native installable Linux packages for TV Power PC Server: Ubuntu/Debian (.deb), Arch Linux (.pkg.tar.zst + PKGBUILD), Fedora/openSUSE (.rpm), and universal portable .AppImage",
            "Included TV Power remote SVG icon, desktop launcher entry, /dev/uinput udev rule, and systemd login-screen service unit in all Linux packages",
        )),
        Release(59, "1.45.0", "2026-12-15", listOf(
            "Added Wi-Fi PC Mouse & Keyboard mode with ultra-low-latency UDP pointer/scroll transport, LAN auto-discovery, and 6-digit PIN pairing",
            "Added lightweight native Rust TV Power PC Server for Windows (~340 KB) and Linux — runs zero-admin in the taskbar tray by default",
            "PC Server includes optional 1-click Windows Service install (Login Screen & UAC prompt support) and Linux systemd + /dev/uinput support, plus clean uninstall",
            "PC Server features a matching TV Power remote tray icon, always-on-top 6-digit PIN window, Start/Stop controls, Windows Firewall allow/remove controls, and a live Connection Logs viewer",
            "Added clear color-coded Wi-Fi (green) vs Bluetooth (blue) badges & icons across the remote header, quick-switch bar, and Settings device list",
            "Cleaned up Setup & Settings device copy for multi-device TV, Shield, Wi-Fi PC, and Bluetooth PC setups",
        )),
        Release(58, "1.44.1", "2026-12-15", listOf(
            "Added PC arrow keys (← ↑ ↓ →), Backspace, and a space-saving collapsible Fn drawer (F1–F12, Home, End, PgUp, PgDn, Ins, PrtSc, ScrLk, Pause, Caps, Menu) to the inline keyboard bar",
            "Added a 1-tap special-key picker (Arrows, F1–F12, Nav/System keys) inside the PC Custom Shortcut creator",
            "Prevented accidental keystrokes (such as Delete) while horizontally scrolling the PC special-key rows",
        )),
        Release(57, "1.44.0", "2026-12-15", listOf(
            "Added Bluetooth PC Mouse & Keyboard mode (native Android Bluetooth HID, no PC companion software required)",
            "PC remote replaces TV controls with a low-latency multi-touch touchpad: 1-tap left click, 2-tap right click, 2-finger scroll/pan, pinch to zoom, and long-press drag-lock (tap once to release)",
            "Added inline PC keyboard dock with tappable/lockable Ctrl, Shift, Alt, Win, Tab, Esc, and Del keys while keeping the touchpad active above it",
            "Added resizable custom PC keyboard shortcut chips (e.g. Alt+F4, Win+Shift+Left) with Small/Medium/Large sizing and auto '+' modifier entry",
            "Cleaned up Settings and Bluetooth PC pairing UI with in-app PC scanning and device-specific Settings sections",
        )),
        Release(56, "1.43.5", "2026-12-14", listOf(
            "Settings: added a Show volume buttons toggle (on by default) to show or hide the volume up & down buttons on the remote",
        )),
        Release(55, "1.43.4", "2026-12-14", listOf(
            "Fixed Shield app shortcuts to list and launch apps actually installed on your NVIDIA Shield",
            "Fixed Shield Menu button to reliably open Android TV Settings",
            "Fixed long-press hold/release reliability across buttons and volume/channel pills on the Shield remote",
            "Fixed Back button responsiveness after long-pressing OK (e.g. Kodi context menus) with native 8987 key events, keepalive, and pairing prompt",
        )),
        Release(54, "1.43.3", "2026-12-14", listOf(
            "Fixed Shield mute button visual toggle state even when volume slider level is unavailable",
            "Merged Play and Pause into a single Play/Pause button on the NVIDIA Shield remote",
            "Improved Shield connection handshake and retry recovery so Menu/Settings presses don't drop after resume",
        )),
        Release(53, "1.43.2", "2026-12-14", listOf(
            "Added native NVIDIA Shield mouse cursor trackpad with multi-touch scrolling and Left/Right mouse buttons",
            "Touchpad now opens immediately on a single tap for both NVIDIA Shield and LG TV",
            "Removed Network Debugging (ADB) connections so the Shield never prompts for debugging permissions",
            "Disabled the non-working Shield search button",
        )),
        Release(52, "1.43.1", "2026-12-14", listOf(
            "NVIDIA Shield Search now streams voice audio from your phone microphone (with a live mic indicator)",
            "NVIDIA Shield Keyboard now types live as you press keys, fixing IME counter sync and adding keycode fallback",
            "NVIDIA Shield Menu button now opens Android TV Settings (long-press sends Menu)",
            "Re-added Touchpad and Touchpad-instead-of-D-pad support for NVIDIA Shield",
        )),
        Release(51, "1.43.0", "2026-12-14", listOf(
            "Renamed app from LG Power to TV Power",
            "Added NVIDIA Shield remote control over Wi-Fi (pairing, D-pad, media, search, keyboard, volume, and app shortcuts)",
            "Quick 1-tap switcher below the title when you have both a TV and NVIDIA Shield saved",
            "Shield remote uses standard Android icons and hides TV-only buttons",
            "Shield app shortcuts load real Play Store names and icons without requiring Network Debugging",
            "New Compact Icons mode for app shortcuts on the remote (with a prompt to choose Compact Icons or Large Buttons)",
        )),
        Release(50, "1.42.0", "2026-12-09", listOf(
            "If your router gives the TV a new address, the app now finds it again by itself and keeps your pairing",
        )),
        Release(49, "1.41.0", "2026-11-15", listOf(
            "Settings: new switches to turn off swiping to change the volume or brightness, so the pills can't jump by accident. Taps still work",
        )),
        Release(48, "1.40.1", "2026-10-28", listOf(
            "Arrow keys show one press highlight again instead of two",
        )),
        Release(47, "1.40.0", "2026-10-26", listOf(
            "Service menu over Wi-Fi, works on phones without an IR blaster. The IR service menu has its own page",
            "New option: touchpad instead of the D-pad, with a D-pad button to swap the arrows back in",
            "Buttons show a ripple when pressed, and you can tap anywhere on a settings row to toggle it",
            "Keyboard: clearer messages, and on newer LG TVs that block typing, Send searches on the TV instead",
            "Touchpad no longer jumps or freezes when the connection hiccups",
            "Faster, smoother d-pad and touchpad on slow TVs or Wi-Fi; the first press after coming back to the app is near-instant",
            "Settings > About > Copy connection report",
        )),
        Release(46, "1.39.1", "2026-10-16", listOf(
            "The remote fits on phones around 400dp wide instead of cutting off the right-hand buttons",
            "Removed a stray dot on the channel-up button",
            "Phones with an IR blaster can skip setup and go straight to the IR service remote",
        )),
        Release(45, "1.39.0", "2026-10-11", listOf(
            "Wake-on-LAN wakes the TV whether it's on Wi-Fi or a network cable, and the TV screen in Settings shows both addresses",
        )),
        Release(44, "1.38.0", "2026-10-04", listOf(
            "Settings > About shows the app version up top, with an optional tip if you like the app. It doesn't unlock anything",
        )),
        Release(43, "1.37.1", "2026-09-18", listOf(
            "Volume slider works with a receiver or soundbar on HDMI ARC or optical, by stepping the volume keys",
        )),
        Release(42, "1.37.0", "2026-09-17", listOf(
            "Power: when the TV doesn't answer a wake, a hint names the two TV settings it needs",
        )),
        Release(41, "1.36.1", "2026-09-13", listOf(
            "The after-wake picker lists the TV's inputs even while the TV is off, from the last connection",
        )),
        Release(40, "1.36.0", "2026-09-13", listOf(
            "Choose what the TV shows after waking it: Home, leave as is, an input or one of your shortcuts (Settings › Controls)",
            "Volume slider: the level you let go at is checked against the TV and corrected if a set ignored it",
        )),
        Release(39, "1.35.0", "2026-09-12", listOf(
            "Several TVs: tap the name at the top to switch or add; Settings › TVs to rename or remove",
            "Media keys: rewind, play, pause and forward behind a new Media button under the d-pad",
            "Up to 8 app shortcuts in two rows",
            "OK and Live TV keys on the numpad page",
            "Channel buttons can replace the brightness slider (Settings › Controls)",
            "Guided tour of the remote after setup, replayable from Settings › About",
            "Theme editor: Light/Dark swaps the base palette, the preview is interactive",
            "Finds a TV connected to the phone's own hotspot",
            "Wake-on-LAN also sent directly to the TV's address, for TVs on another VLAN",
        )),
        Release(38, "1.34.0", "2026-09-11", listOf(
            "Settings gear and status dot no longer hide under the status bar on Android 15",
        )),
        Release(37, "1.33.0", "2026-09-11", listOf(
            "Keep screen on toggle in Settings, for a phone used as a dedicated remote",
        )),
        Release(36, "1.32.0", "2026-09-11", listOf(
            "Enter the TV's IP address by hand in setup, for TVs on another VLAN or wired through a dongle",
        )),
        Release(35, "1.31.2", "2026-09-11", listOf(
            "Touchpad lock grows out of the button, 0.6 s hold",
            "Touchpad overlay follows light themes",
        )),
        Release(34, "1.31.1", "2026-09-11", listOf(
            "Locked to portrait",
            "Picker rows light up when tapped",
            "No flash of the old theme when switching themes",
        )),
        Release(33, "1.31.0", "2026-09-10", listOf(
            "Power widget works over Wi-Fi and Wake-on-LAN, IR only as a fallback",
            "Widgets no longer say LG C4 in the widget picker",
        )),
        Release(32, "1.30.0", "2026-09-07", listOf(
            "Connection dot follows the TV's real power state, no more flicker",
            "Power button works when the TV is in standby",
            "TV shows as off the instant you turn it off",
            "Release notes in Settings › About",
        )),
        Release(31, "1.29.1", "2026-09-07", listOf(
            "Brightness and picture mode work again on webOS 25 and 26",
        )),
        Release(30, "1.29.0", "2026-09-01", listOf(
            "Numpad mode behind the 123 button",
        )),
        Release(29, "1.28.1", "2026-08-31", listOf(
            "Main remote fits 360dp screens",
            "Pairing screen gives up after 30 seconds instead of spinning forever",
        )),
        Release(28, "1.28.0", "2026-08-31", listOf(
            "Pairing fixed on webOS 25 and 26",
            "Netflix replaces Stremio as a default shortcut",
        )),
        Release(27, "1.27.0", "2026-08-31", listOf(
            "IR service remote for factory menus, under Settings › Advanced",
        )),
        Release(26, "1.26.0", "2026-08-31", listOf(
            "TV traffic always goes over Wi-Fi, even if the phone prefers mobile data",
            "Fixed a crash, discovery matching other devices, and the IP saving too early",
        )),
        Release(25, "1.25.0", "2026-08-31", listOf(
            "Color button row stays open for repeated presses",
        )),
        Release(24, "1.24.0", "2026-07-22", listOf(
            "Under the hood only: automatic Play Store publishing",
        )),
        Release(23, "1.23.0", "2026-07-21", listOf(
            "Targets Android 16",
        )),
        Release(22, "1.22.0", "2026-07-14", listOf(
            "First Google Play release",
            "Theme editor and more built-in themes",
        )),
        Release(1, "1.21.0", "2026-05-11", listOf(
            "First-time setup: find, pick and pair your TV",
        )),
        Release(1, "1.20.0", "2026-05-11", listOf(
            "One persistent connection, snappier commands",
            "Faster on/off detection",
            "Redesigned picker sheets",
        )),
        Release(1, "1.19.0", "2026-05-10", listOf(
            "Keyboard no longer pushes the remote around",
        )),
        Release(1, "1.18.0", "2026-05-10", listOf(
            "Press animations on the d-pad, pills and buttons",
            "Monochrome icon for themed icons on Android 13 and up",
            "Light theme fixes for mute and screen-off",
        )),
        Release(1, "1.17.0", "2026-05-08", listOf(
            "Themes: light, dark and Darcula",
        )),
        Release(1, "1.16.0", "2026-05-08", listOf(
            "Redesigned settings screen",
            "IR power moved to a long-press on Power",
            "Color buttons",
            "Long-press Back sends Exit",
        )),
        Release(1, "1.15.0", "2026-05-05", listOf(
            "Sound mode picker",
        )),
        Release(1, "1.14.0", "2026-05-04", listOf(
            "Wake on LAN: Power and shortcuts turn the TV on",
            "Home button above the d-pad",
            "Channel up/down as an alternative to brightness",
            "Fixed a crash when no TV IP was set",
        )),
        Release(1, "1.13.0", "2026-04-13", listOf(
            "Picture mode picker with the current mode highlighted",
            "Back and Menu moved below the d-pad",
        )),
        Release(1, "1.12.0", "2026-04-13", listOf(
            "Two-finger scroll in locked touchpad mode",
        )),
        Release(1, "1.11.0", "2026-04-13", listOf(
            "New keyboard sheet",
            "Screen-off and input icons match LG's",
        )),
        Release(1, "1.10.0", "2026-04-12", listOf(
            "Long-press Power turns the TV off over Wi-Fi",
            "More accurate connection dot",
            "Touchpad: tap to click, faster lock, smoother tracking",
        )),
        Release(1, "1.9.0", "2026-04-12", listOf(
            "Volume and brightness pills drag like sliders, with haptic ticks",
            "Mute and screen-off buttons show their state",
            "Input source picker",
            "Last volume and brightness restored on open",
        )),
        Release(1, "1.8.0", "2026-04-12", listOf(
            "Volume and brightness levels shown in the pills",
        )),
        Release(1, "1.7.0", "2026-04-10", listOf(
            "Connection dot refreshes while the app is open",
        )),
        Release(1, "1.6.0", "2026-04-10", listOf(
            "Connection status dot",
            "TV found automatically on startup",
        )),
        Release(1, "1.5.0", "2026-04-10", listOf(
            "Fixed the app switcher icon",
        )),
        Release(1, "1.4.0", "2026-04-10", listOf(
            "Phone volume keys control the TV",
            "New app icon",
        )),
        Release(1, "1.3.0", "2026-04-09", listOf(
            "Brightness up and down buttons",
        )),
        Release(1, "1.2.0", "2026-04-09", listOf(
            "Widget icons dimmed to match system icons",
        )),
        Release(1, "1.1.0", "2026-04-09", listOf(
            "Home screen widgets for app shortcuts",
        )),
        Release(1, "1.0.0", "2026-04-09", listOf(
            "First release: d-pad, volume, touchpad, keyboard and app shortcuts over Wi-Fi",
            "IR power, OK and screen-off widgets",
            "Finds the TV on your network automatically",
        )),
    )
}
