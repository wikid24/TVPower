package com.nic.lgpower.devices.firetv

import com.nic.lgpower.core.DeviceApp

/**
 * Pure-Kotlin protocol definitions and shell-escaping helpers for Amazon Fire TV / Fire TV Stick
 * controlled over local LAN ADB (TCP port 5555).
 *
 * Zero Android dependencies — 100% JVM unit-testable.
 */
internal object FireTvProto {

    const val ADB_PORT = 5555

    // Standard Android / Fire OS KeyEvent codes sent via `input keyevent <code>`
    const val KEYCODE_HOME = 3
    const val KEYCODE_BACK = 4
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_DPAD_CENTER = 23
    const val KEYCODE_VOLUME_UP = 24
    const val KEYCODE_VOLUME_DOWN = 25
    const val KEYCODE_POWER = 26
    const val KEYCODE_MENU = 82
    const val KEYCODE_SEARCH = 84
    const val KEYCODE_MEDIA_PLAY_PAUSE = 85
    const val KEYCODE_MEDIA_STOP = 86
    const val KEYCODE_MEDIA_REWIND = 89
    const val KEYCODE_MEDIA_FAST_FORWARD = 90
    const val KEYCODE_VOLUME_MUTE = 164
    const val KEYCODE_CHANNEL_UP = 166
    const val KEYCODE_CHANNEL_DOWN = 167
    const val KEYCODE_SETTINGS = 176
    const val KEYCODE_SLEEP = 223
    const val KEYCODE_WAKEUP = 224

    data class DeviceInfo(
        val model: String,
        val manufacturer: String,
    ) {
        val isAmazon: Boolean
            get() = manufacturer.contains("amazon", ignoreCase = true) ||
                model.startsWith("AFT", ignoreCase = true) ||
                model.contains("Fire", ignoreCase = true)

        val displayName: String
            get() = when {
                model.isBlank() -> "Fire TV"
                model.startsWith("AFT", ignoreCase = true) -> "Fire TV ($model)"
                else -> model
            }
    }

    /** Parses output of `getprop ro.product.model; echo '---'; getprop ro.product.manufacturer`. */
    fun parseDeviceInfo(raw: String): DeviceInfo {
        val parts = raw.split("---", limit = 2)
        val model = parts.getOrNull(0)?.trim().orEmpty()
        val mfg = parts.getOrNull(1)?.trim().orEmpty()
        return DeviceInfo(model = model, manufacturer = mfg)
    }

    /**
     * Escapes arbitrary user text for safe execution in `input text <escaped>` on Fire OS `sh`.
     * Strips non-printable/control characters (newlines, null bytes) and escapes all POSIX shell
     * metacharacters so command injection is impossible.
     */
    fun escapeAdbInputText(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when {
                ch == ' ' -> sb.append("%s")
                ch.code !in 0x21..0x7E -> continue
                ch in SHELL_META_CHARS -> {
                    sb.append('\\')
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private val SHELL_META_CHARS = setOf(
        '\\', '"', '\'', '`', '$', '&', '|', ';', '(', ')',
        '<', '>', '*', '?', '[', ']', '~', '#', '!', '{', '}', '%',
    )

    val DEFAULT_SHORTCUTS: List<DeviceApp> = listOf(
        DeviceApp("com.amazon.avod", "Prime Video"),
        DeviceApp("com.amazon.firetv.youtube", "YouTube"),
        DeviceApp("com.netflix.ninja", "Netflix"),
        DeviceApp("com.disney.disneyplus", "Disney+"),
    )

    val POPULAR_APPS: List<DeviceApp> = listOf(
        DeviceApp("com.amazon.avod", "Prime Video"),
        DeviceApp("com.amazon.firetv.youtube", "YouTube"),
        DeviceApp("com.netflix.ninja", "Netflix"),
        DeviceApp("com.disney.disneyplus", "Disney+"),
        DeviceApp("com.hulu.plus", "Hulu"),
        DeviceApp("com.wbd.stream", "Max"),
        DeviceApp("com.apple.atve.amazon.appletv", "Apple TV"),
        DeviceApp("com.peacock.peacockfiretv", "Peacock"),
        DeviceApp("com.cbs.ott", "Paramount+"),
        DeviceApp("com.plexapp.android", "Plex"),
        DeviceApp("com.spotify.tv.android", "Spotify"),
        DeviceApp("tv.twitch.android.viewer", "Twitch"),
        DeviceApp("com.tubitv.ott", "Tubi"),
        DeviceApp("tv.pluto.android", "Pluto TV"),
        DeviceApp("org.xbmc.kodi", "Kodi"),
        DeviceApp("com.amazon.cloud9", "Silk Browser"),
    )
}
