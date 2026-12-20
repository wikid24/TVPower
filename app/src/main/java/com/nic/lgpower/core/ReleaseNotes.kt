package com.nic.lgpower.core

/**
 * Newest first (recent releases kept in-app to avoid bloating DEX strings; full release history
 * lives on GitHub Releases). Keep notes to one line each; the sheet shows them as single rows.
 */
object ReleaseNotes {

    data class Release(val code: Int, val name: String, val date: String, val notes: List<String>)

    fun since(lastSeenCode: Int) = all.filter { it.code > lastSeenCode }

    val all = listOf(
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
        Release(84, "1.53.0", "2026-12-18", listOf(
            "Added a Swipe Pad across all TV-style remotes (LG, Samsung, Android TV, and NVIDIA Shield) with directional swipe feedback",
            "Updated the Touchpad button to cycle between D-pad, Touchpad, and Swipe Pad, plus a per-device Swipe Pad Vibration toggle",
            "PC Apps & Steam Games launcher now discovers Microsoft Store / UWP apps (such as Spotify) with native icons (PC Server v2.2.1)",
        )),
    )
}
