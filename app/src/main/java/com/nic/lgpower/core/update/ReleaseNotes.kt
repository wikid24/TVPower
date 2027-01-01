package com.nic.lgpower.core.update

/**
 * Newest first (recent releases kept in-app to avoid bloating DEX strings; full release history
 * lives on GitHub Releases). Keep notes to one line each; the sheet shows them as single rows.
 */
object ReleaseNotes {

    data class Release(val code: Int, val name: String, val date: String, val notes: List<String>)

    fun since(lastSeenCode: Int) = all.filter { it.code > lastSeenCode }

    val all = listOf(
        Release(144, "1.77.6", "2027-01-01", listOf(
            "Dismisses the Android IME keyboard immediately when switching remotes (device picker sheet, quick-switch pills, pill bar scroll, and in-place device switches) and prevents the PC inline text field from re-grabbing focus or keeping the keyboard open across switches",
        )),
        Release(143, "1.77.5", "2027-01-01", listOf(
            "Fixed Air Mouse freezing after closing the keyboard or performing edge back gestures: cleared orphaned touch-clutch and scroll-wheel holds on keyboard dismiss, Predictive Back, focus changes, and touch boundaries across MainActivity and QuickPadActivity, synced IME visibility on resume across device switches, and made AirMouseEngine.setPaused idempotent so UI refreshes never drop gyro samples",
        )),
        Release(142, "1.77.4", "2026-12-30", listOf(
            "Fixed NVIDIA Shield TV native trackpad mouse reliability (port 8987): reset per-envelope unknown-field limits on keepalive frames so long-lived sessions never drop, added bounded auto-reconnect and port-6466 reconnect triggers, surfaced certificate-mismatch and revoked-pairing errors instead of silently falling back to D-pad, locked gesture dispatch on touch-down to eliminate mid-drag cursor jumps and phantom D-pad taps, and ensured QuickPad and inline click buttons reconnect automatically",
        )),
        Release(141, "1.77.3", "2026-12-29", listOf(
            "Overhauled LAN device discovery into a router-friendly 3-phase scanner (UnifiedLanScanner): detects multiple Docker/port instances of Jellyfin, Kodi, and Plex reliably on the first scan, prevents Android TV / NVIDIA Shield with ADB enabled from being misclassified as Fire TV, and standardizes discovered media server names to consistent Brand (ServerName) formatting",
            "Security, backup & stability hardening: routed the last remaining raw HttpURLConnection callers (Samsung & LG webOS) through AppHttp.lanClientFor with post-DNS private-LAN validation across UnifiedLanScanner, unified preference type/backup/cleanup rules in PrefSchema (fixing remote_extras cleanup on device deletion), prevented public cellular /24 sweeps when Wi-Fi is off, and preserved deterministic dual-NIC Jellyfin IP selection",
        )),
        Release(140, "1.77.2", "2026-12-28", listOf(
            "Added subtle category icons next to built-in PC shortcut headers (Top Bar, PC Apps & Games, Media, Miscellaneous, Display, Power) across More, Organize Shortcuts, and Landscape views, plus full French localization for built-in PC category headers",
            "Security & backup hardening: disabled off-LAN redirects and `.local` DNS rebinding across all LAN HTTP clients, excluded Shield/Fire TV RSA keys and per-install Jellyfin/Samsung IDs from `.tvpower` backups, fixed `app_shortcuts` cleanup on device removal, enforced strict Home Assistant `entity_id` path validation, verified widget provider ownership, and added APK anti-downgrade verification",
            "Stability, battery & UX polish: eliminated continuous background Wi-Fi RSSI churn in HomeNetworkDetector, fixed PcFileTransferService stop/cancel races, fixed Shield/QuickPad static callback leaks and dialog lifecycle guards, removed the dead Input/Media buttons on Apple TV, fixed Android 8–10 keyboard input overlap and Android 15+ double inset padding on Smart Home's drop dock, enlarged the top-right status dot touch target to 48dp, fixed Light theme chevron/error contrast & Lock Screen custom accents, and added IPv6 LAN URL formatting across 7 drivers + RFC 5054 Apple TV SRP/atvId hardening + target-device QuickPad theming",
        )),
        Release(139, "1.77.1", "2026-12-28", listOf(
            "Fixed crash (ConcurrentModificationException in ViewGroup.dispatchDragEvent) when dragging shortcuts or categories in PC Organize Shortcuts (Top Bar, More › Organize, Landscape, and Settings › Keyboard Shortcuts)",
        )),
        Release(138, "1.77.0", "2026-12-28", listOf(
            "Added encrypted PC Share (Clipboard, Links & Multi-File Transfer) for Wi-Fi PCs (requires PC Server v2.7.0+): tap the new Share shortcut (with Share icon) on the Top Bar to Paste on PC, Send to PC Clipboard, Send to Phone Clipboard, Open Links on either device, or Choose Files to Send — with strict plain-text-only clipboard handling, unobtrusive char/line counts on overflowing previews, an in-flow non-blocking progress bar, and a background Foreground Service so uploads survive minimizing the app or locking the screen",
            "Battery & thermal optimizations: zero-allocation native Conscrypt ChaCha20-Poly1305 file streaming, demand-driven LowLatencyWifi (auto-releases after 10 s idle and drops during bulk uploads in favor of cooler HIGH_PERF Wi-Fi), cached 120 Hz UDP HMAC tags, and throttled transfer UI/notification updates",
        )),
        Release(137, "1.76.3", "2026-12-28", listOf(
            "Wi-Fi PC remote UI now adapts automatically to the detected PC host OS (Windows, Linux, or macOS): macOS PCs display Opt / Cmd modifier keys across the main keyboard bar, QuickPad, and shortcut editor, seed macOS-native Cmd shortcuts, hide unsupported Display-switching presets, and default Gamepad mode directly to zero-driver Keyboard + Mouse (hiding the Xbox 360 toggle); Linux PCs show Linux /dev/uinput guidance if native gamepad access is missing",
        )),
        Release(136, "1.76.2", "2026-12-28", listOf(
            "Added a per-device Show channel buttons hide/show toggle under Controls & Gestures (matching Show volume buttons) for TVs and streaming devices, defaulting ON for TVs (LG Channel mode, Samsung, Vizio, Sony, Roku, Android TV) and opt-in OFF for streaming boxes (Apple TV, NVIDIA Shield, and Fire TV with ADB channel keycodes wired)",
        )),
        Release(135, "1.76.1", "2026-12-28", listOf(
            "Hardened Apple TV Companion Link stability & compatibility: fixed OPACK back-reference table alignment and unsigned 64-bit session ID (_sid) encoding on disconnect, enforced RFC 7748 X25519 low-order key rejection and constant-time SRP verification, hardened BinaryPlist bounds/recursion checks, added Android 14+ IPv4-preferred Bonjour resolution & bracketed IPv6 host:port support, and added single-flight reconnects with automatic port re-resolution after Apple TV reboots",
            "Fixed Setup, Main, QuickPad, and Settings edge cases: preserved Apple TV pairing state across rotation, fixed Quick Setup default shortcuts for Plex, Jellyfin, and Vizio, fixed QuickPad Inputs tab for Jellyfin & Demo Mode, isolated Demo Mode from accidental LAN requests, excluded transient app-update keys from .tvpower backups, and prevented touch drag-out misfires on dual-press OK/Home buttons",
            "Reduced release APK size & improved internal abstractions: extracted shared ChaCha20-Poly1305 AEAD, unified Settings app/shortcut loading through RemoteDriverRegistry, pruned bundled crypto classes & tuned R8 rules with R8-safe diagnostic labels",
        )),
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
    )
}
