package com.nic.lgpower.core

import android.content.SharedPreferences
import com.nic.lgpower.R

/**
 * Declarative registry and per-device visibility preferences for optional extra buttons
 * shown on the bottom bar of TV, streaming box, and Kodi remotes.
 *
 * Users can hide any unwanted extra button (or hide them all for a clean, minimal remote)
 * independently per saved device from Settings or by long-pressing any extra button on the remote.
 */
enum class RemoteExtraButton(
    val id: String,
    val defaultLabel: String,
    val defaultTitle: String,
    val description: String,
    val iconRes: Int,
) {
    SCREEN_OFF(
        id = "screen_off",
        defaultLabel = "Screen",
        defaultTitle = "Screen Off",
        description = "Turn off the OLED panel while audio keeps playing",
        iconRes = R.drawable.ic_screen_off,
    ),
    PICTURE(
        id = "picture",
        defaultLabel = "Picture",
        defaultTitle = "Picture Mode",
        description = "Switch LG picture presets (Cinema, Game, Filmmaker…)",
        iconRes = R.drawable.ic_picture,
    ),
    SOUND(
        id = "sound",
        defaultLabel = "Sound",
        defaultTitle = "Sound Mode",
        description = "Switch LG sound presets (Standard, Movie, AI Sound+…)",
        iconRes = R.drawable.ic_sound,
    ),
    MORE_ACTIONS(
        id = "more_actions",
        defaultLabel = "More",
        defaultTitle = "More Actions (…)",
        description = "Open the LG Magic Remote on-screen actions menu",
        iconRes = R.drawable.ic_more_actions,
    ),
    AMBIENT(
        id = "ambient",
        defaultLabel = "Ambient",
        defaultTitle = "Ambient / Art Mode",
        description = "Toggle Samsung Ambient or Frame Art Mode",
        iconRes = R.drawable.ic_picture,
    ),
    GUIDE(
        id = "guide",
        defaultLabel = "Guide",
        defaultTitle = "TV Guide",
        description = "Open the live TV program guide",
        iconRes = R.drawable.ic_guide,
    ),
    CAPTIONS(
        id = "captions",
        defaultLabel = "CC",
        defaultTitle = "Closed Captions (CC)",
        description = "Toggle subtitles or closed captions",
        iconRes = R.drawable.ic_captions,
    ),
    INFO(
        id = "info",
        defaultLabel = "Info",
        defaultTitle = "Info / Details",
        description = "Show program, stream, or media details",
        iconRes = R.drawable.ic_info,
    ),
    OSD(
        id = "osd",
        defaultLabel = "OSD",
        defaultTitle = "Playback OSD",
        description = "Open Kodi's on-screen playback menu",
        iconRes = R.drawable.ic_tune,
    ),
    STOP(
        id = "stop",
        defaultLabel = "Stop",
        defaultTitle = "Stop Playback",
        description = "Fully stop active media playback",
        iconRes = R.drawable.ic_media_stop,
    ),
    AUDIO_TRACK(
        id = "audio_track",
        defaultLabel = "Audio",
        defaultTitle = "Audio Track",
        description = "Cycle audio tracks / languages during playback",
        iconRes = R.drawable.ic_audio_track,
    ),
    EXIT(
        id = "exit",
        defaultLabel = "Exit",
        defaultTitle = "Exit",
        description = "Close open TV menus or apps immediately",
        iconRes = R.drawable.ic_exit_to_app,
    ),
    INSTANT_REPLAY(
        id = "instant_replay",
        defaultLabel = "Replay",
        defaultTitle = "Instant Replay",
        description = "Jump back ~10 seconds on Roku",
        iconRes = R.drawable.ic_replay,
    ),
    FIND_REMOTE(
        id = "find_remote",
        defaultLabel = "Find",
        defaultTitle = "Find Remote",
        description = "Chime your physical Roku voice remote",
        iconRes = R.drawable.ic_find_remote,
    ),
    SEARCH(
        id = "search",
        defaultLabel = "Search",
        defaultTitle = "Search",
        description = "Jump straight to search on the device",
        iconRes = R.drawable.ic_search,
    ),
    DEVICE_SETTINGS(
        id = "device_settings",
        defaultLabel = "Settings",
        defaultTitle = "Device Settings",
        description = "Open system settings directly",
        iconRes = R.drawable.ic_settings,
    ),
    REWIND(
        id = "rewind",
        defaultLabel = "Rewind",
        defaultTitle = "Rewind",
        description = "Seek or rewind media playback",
        iconRes = R.drawable.ic_rewind,
    ),
    PLAY_PAUSE(
        id = "play_pause",
        defaultLabel = "Play/Pause",
        defaultTitle = "Play / Pause",
        description = "Play or pause current media",
        iconRes = R.drawable.ic_play_pause,
    ),
    FAST_FORWARD(
        id = "fast_forward",
        defaultLabel = "Forward",
        defaultTitle = "Fast Forward",
        description = "Seek or fast-forward media playback",
        iconRes = R.drawable.ic_fast_forward,
    ),
    NUMPAD(
        id = "numpad",
        defaultLabel = "Numpad",
        defaultTitle = "123 Numpad",
        description = "Open the 0–9 channel number pad",
        iconRes = 0,
    ),
    COLORS(
        id = "colors",
        defaultLabel = "Colors",
        defaultTitle = "Color Buttons",
        description = "Show the Red / Green / Yellow / Blue quick row",
        iconRes = R.drawable.ic_colors,
    );

    fun labelFor(deviceType: String): String = when {
        this == CAPTIONS && deviceType == TvStore.TYPE_KODI -> "Subs"
        else -> defaultLabel
    }

    fun titleFor(deviceType: String): String = when {
        this == CAPTIONS && deviceType == TvStore.TYPE_KODI -> "Subtitles"
        this == INFO && deviceType == TvStore.TYPE_SONY -> "Info / Display"
        else -> defaultTitle
    }

    fun descriptionFor(deviceType: String): String = when {
        this == CAPTIONS && deviceType == TvStore.TYPE_KODI -> "Cycle subtitle tracks in Kodi"
        this == DEVICE_SETTINGS && deviceType == TvStore.TYPE_FIRE_TV -> "Open Fire TV system settings"
        this == DEVICE_SETTINGS && deviceType == TvStore.TYPE_SHIELD -> "Open Shield system settings"
        this == DEVICE_SETTINGS && deviceType == TvStore.TYPE_ANDROID_TV -> "Open Android TV system settings"
        this == DEVICE_SETTINGS && deviceType == TvStore.TYPE_JELLYFIN -> "Open Jellyfin client settings"
        else -> description
    }

    companion object {
        private const val KEY_HIDDEN_PREFIX = "remote_extras_hidden_"
        private const val KEY_CONFIGURED_PREFIX = "remote_extras_configured_"

        fun fromId(id: String?): RemoteExtraButton? = entries.firstOrNull { it.id == id }

        /** Ordered list of all extra buttons supported by [deviceType]. */
        fun availableFor(deviceType: String): List<RemoteExtraButton> = when (deviceType) {
            TvStore.TYPE_WEBOS -> listOf(
                SCREEN_OFF, PICTURE, NUMPAD, COLORS, SOUND, MORE_ACTIONS, CAPTIONS,
            )
            TvStore.TYPE_SAMSUNG -> listOf(
                AMBIENT, NUMPAD, COLORS, GUIDE, CAPTIONS, EXIT,
            )
            TvStore.TYPE_ROKU -> listOf(
                REWIND, PLAY_PAUSE, FAST_FORWARD, INSTANT_REPLAY, FIND_REMOTE, SEARCH, NUMPAD,
            )
            TvStore.TYPE_VIZIO -> listOf(
                NUMPAD, CAPTIONS, INFO, EXIT,
            )
            TvStore.TYPE_SONY -> listOf(
                NUMPAD, COLORS, GUIDE, CAPTIONS, INFO, EXIT,
            )
            TvStore.TYPE_KODI -> listOf(
                REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, INFO, OSD, CAPTIONS, AUDIO_TRACK,
            )
            TvStore.TYPE_PLEX -> listOf(
                REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD,
            )
            TvStore.TYPE_JELLYFIN -> listOf(
                REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD, DEVICE_SETTINGS,
            )
            TvStore.TYPE_FIRE_TV -> listOf(
                REWIND, PLAY_PAUSE, FAST_FORWARD, DEVICE_SETTINGS,
            )
            TvStore.TYPE_SHIELD -> listOf(
                REWIND, PLAY_PAUSE, FAST_FORWARD,
            )
            TvStore.TYPE_ANDROID_TV -> listOf(
                REWIND, PLAY_PAUSE, FAST_FORWARD, GUIDE, NUMPAD,
            )
            else -> emptyList()
        }

        /** Curated defaults enabled out of the box so remotes stay uncluttered until customized. */
        fun defaultVisibleFor(deviceType: String): Set<RemoteExtraButton> = when (deviceType) {
            TvStore.TYPE_WEBOS -> setOf(SCREEN_OFF, PICTURE, NUMPAD, COLORS, SOUND, MORE_ACTIONS)
            TvStore.TYPE_SAMSUNG -> setOf(AMBIENT, NUMPAD, COLORS, GUIDE)
            TvStore.TYPE_ROKU -> setOf(REWIND, PLAY_PAUSE, FAST_FORWARD, INSTANT_REPLAY, FIND_REMOTE)
            TvStore.TYPE_VIZIO -> setOf(NUMPAD, CAPTIONS, INFO, EXIT)
            TvStore.TYPE_SONY -> setOf(NUMPAD, COLORS, GUIDE, CAPTIONS, INFO)
            TvStore.TYPE_KODI -> setOf(REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD, CAPTIONS)
            TvStore.TYPE_PLEX -> setOf(REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD)
            TvStore.TYPE_JELLYFIN -> setOf(REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD)
            TvStore.TYPE_FIRE_TV -> setOf(REWIND, PLAY_PAUSE, FAST_FORWARD, DEVICE_SETTINGS)
            TvStore.TYPE_SHIELD -> setOf(REWIND, PLAY_PAUSE, FAST_FORWARD)
            TvStore.TYPE_ANDROID_TV -> setOf(REWIND, PLAY_PAUSE, FAST_FORWARD, GUIDE)
            else -> emptySet()
        }

        /** Returns the ordered extra buttons currently visible on the remote for [deviceId] / [deviceType]. */
        fun visibleFor(
            prefs: SharedPreferences,
            deviceId: String?,
            deviceType: String,
        ): List<RemoteExtraButton> {
            val available = availableFor(deviceType)
            if (available.isEmpty()) return emptyList()
            val id = deviceId?.takeIf { it.isNotBlank() }
                ?: return available.filter { it in defaultVisibleFor(deviceType) }
            val configured = prefs.getBoolean("$KEY_CONFIGURED_PREFIX$id", false)
            if (!configured) {
                val defaults = defaultVisibleFor(deviceType)
                return available.filter { it in defaults }
            }
            val hiddenIds = prefs.getString("$KEY_HIDDEN_PREFIX$id", "").orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            return available.filter { it.id !in hiddenIds }
        }

        /** Persists the exact set of visible extra buttons for [deviceId]. */
        fun setVisibleFor(
            prefs: SharedPreferences,
            deviceId: String,
            deviceType: String,
            visible: Set<RemoteExtraButton>,
        ) {
            val available = availableFor(deviceType)
            val hidden = available.filter { it !in visible }.joinToString(",") { it.id }
            prefs.edit()
                .putBoolean("$KEY_CONFIGURED_PREFIX$deviceId", true)
                .putString("$KEY_HIDDEN_PREFIX$deviceId", hidden)
                .apply()
        }

        /** Restores curated default visibility for [deviceId]. */
        fun resetToDefaults(prefs: SharedPreferences, deviceId: String) {
            prefs.edit()
                .remove("$KEY_CONFIGURED_PREFIX$deviceId")
                .remove("$KEY_HIDDEN_PREFIX$deviceId")
                .apply()
        }

        /** Human-readable summary for the Settings Controls row (e.g. `"4 of 6 shown"` or `"All hidden"`). */
        fun summaryFor(
            prefs: SharedPreferences,
            deviceId: String?,
            deviceType: String,
        ): String {
            val available = availableFor(deviceType)
            if (available.isEmpty()) return "None"
            val visible = visibleFor(prefs, deviceId, deviceType)
            return when {
                visible.isEmpty() -> "All hidden"
                visible.size == available.size -> "All ${available.size} shown"
                else -> "${visible.size} of ${available.size} shown"
            }
        }

        /**
         * Canonical Menu/Settings/Options button icon matching each ecosystem's stock physical remote:
         * - Gear (`ic_settings`): LG Magic Remote, Samsung Smart/SolarCell, Vizio SmartCast
         * - Asterisk (`ic_roku_options`): Roku (`*` Options)
         * - Hamburger (`ic_menu`): NVIDIA Shield, Android TV, Fire TV, Sony Bravia (Options), Kodi (Context Menu)
         */
        fun menuIconFor(deviceType: String?): Int = when (deviceType) {
            TvStore.TYPE_WEBOS,
            TvStore.TYPE_SAMSUNG,
            TvStore.TYPE_VIZIO,
            -> R.drawable.ic_settings
            TvStore.TYPE_ROKU -> R.drawable.ic_roku_options
            else -> R.drawable.ic_menu
        }
    }
}
