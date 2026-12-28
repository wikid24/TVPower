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
    )
}
