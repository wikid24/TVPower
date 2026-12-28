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
    @param:androidx.annotation.StringRes val defaultLabelRes: Int,
    @param:androidx.annotation.StringRes val defaultTitleRes: Int,
    @param:androidx.annotation.StringRes val descriptionRes: Int,
    val iconRes: Int,
) {
    SCREEN_OFF(
        id = "screen_off",
        defaultLabelRes = R.string.action_screen_short,
        defaultTitleRes = R.string.extra_screen_off_title,
        descriptionRes = R.string.extra_screen_off_desc,
        iconRes = R.drawable.ic_screen_off,
    ),
    PICTURE(
        id = "picture",
        defaultLabelRes = R.string.extra_picture_short,
        defaultTitleRes = R.string.remote_picture_mode,
        descriptionRes = R.string.extra_picture_desc,
        iconRes = R.drawable.ic_picture,
    ),
    SOUND(
        id = "sound",
        defaultLabelRes = R.string.extra_sound_short,
        defaultTitleRes = R.string.remote_sound_title,
        descriptionRes = R.string.extra_sound_desc,
        iconRes = R.drawable.ic_sound,
    ),
    SOUND_OUTPUT(
        id = "sound_output",
        defaultLabelRes = R.string.extra_sound_output_short,
        defaultTitleRes = R.string.lg_sound_output_title,
        descriptionRes = R.string.extra_sound_output_desc,
        iconRes = R.drawable.ic_headphones,
    ),
    MORE_ACTIONS(
        id = "more_actions",
        defaultLabelRes = R.string.common_more,
        defaultTitleRes = R.string.extra_more_actions_title,
        descriptionRes = R.string.extra_more_actions_desc,
        iconRes = R.drawable.ic_more_actions,
    ),
    AMBIENT(
        id = "ambient",
        defaultLabelRes = R.string.action_ambient_short,
        defaultTitleRes = R.string.action_ambient,
        descriptionRes = R.string.extra_ambient_desc,
        iconRes = R.drawable.ic_picture,
    ),
    GUIDE(
        id = "guide",
        defaultLabelRes = R.string.action_guide_short,
        defaultTitleRes = R.string.action_tv_guide,
        descriptionRes = R.string.extra_guide_desc,
        iconRes = R.drawable.ic_guide,
    ),
    CAPTIONS(
        id = "captions",
        defaultLabelRes = R.string.action_captions_short,
        defaultTitleRes = R.string.action_captions,
        descriptionRes = R.string.extra_captions_desc,
        iconRes = R.drawable.ic_captions,
    ),
    INFO(
        id = "info",
        defaultLabelRes = R.string.extra_info_short,
        defaultTitleRes = R.string.extra_info_title,
        descriptionRes = R.string.extra_info_desc,
        iconRes = R.drawable.ic_info,
    ),
    OSD(
        id = "osd",
        defaultLabelRes = R.string.extra_osd_short,
        defaultTitleRes = R.string.extra_osd_title,
        descriptionRes = R.string.extra_osd_desc,
        iconRes = R.drawable.ic_tune,
    ),
    STOP(
        id = "stop",
        defaultLabelRes = R.string.action_stop,
        defaultTitleRes = R.string.extra_stop_title,
        descriptionRes = R.string.extra_stop_desc,
        iconRes = R.drawable.ic_media_stop,
    ),
    AUDIO_TRACK(
        id = "audio_track",
        defaultLabelRes = R.string.extra_audio_short,
        defaultTitleRes = R.string.extra_audio_title,
        descriptionRes = R.string.extra_audio_desc,
        iconRes = R.drawable.ic_audio_track,
    ),
    EXIT(
        id = "exit",
        defaultLabelRes = R.string.common_exit,
        defaultTitleRes = R.string.common_exit,
        descriptionRes = R.string.extra_exit_desc,
        iconRes = R.drawable.ic_exit_to_app,
    ),
    INSTANT_REPLAY(
        id = "instant_replay",
        defaultLabelRes = R.string.action_replay_short,
        defaultTitleRes = R.string.action_instant_replay,
        descriptionRes = R.string.extra_replay_desc,
        iconRes = R.drawable.ic_replay,
    ),
    FIND_REMOTE(
        id = "find_remote",
        defaultLabelRes = R.string.action_find_short,
        defaultTitleRes = R.string.action_find_remote,
        descriptionRes = R.string.extra_find_remote_desc,
        iconRes = R.drawable.ic_find_remote,
    ),
    SEARCH(
        id = "search",
        defaultLabelRes = R.string.action_search,
        defaultTitleRes = R.string.action_search,
        descriptionRes = R.string.extra_search_desc,
        iconRes = R.drawable.ic_search,
    ),
    DEVICE_SETTINGS(
        id = "device_settings",
        defaultLabelRes = R.string.common_settings,
        defaultTitleRes = R.string.action_device_settings,
        descriptionRes = R.string.extra_device_settings_desc,
        iconRes = R.drawable.ic_settings,
    ),
    REWIND(
        id = "rewind",
        defaultLabelRes = R.string.remote_rewind,
        defaultTitleRes = R.string.remote_rewind,
        descriptionRes = R.string.extra_rewind_desc,
        iconRes = R.drawable.ic_rewind,
    ),
    PLAY_PAUSE(
        id = "play_pause",
        defaultLabelRes = R.string.remote_play_pause,
        defaultTitleRes = R.string.action_play_pause_spaced,
        descriptionRes = R.string.extra_play_pause_desc,
        iconRes = R.drawable.ic_play_pause,
    ),
    FAST_FORWARD(
        id = "fast_forward",
        defaultLabelRes = R.string.remote_forward,
        defaultTitleRes = R.string.action_fast_forward,
        descriptionRes = R.string.extra_fast_forward_desc,
        iconRes = R.drawable.ic_fast_forward,
    ),
    NUMPAD(
        id = "numpad",
        defaultLabelRes = R.string.extra_numpad_short,
        defaultTitleRes = R.string.extra_numpad_title,
        descriptionRes = R.string.extra_numpad_desc,
        iconRes = 0,
    ),
    COLORS(
        id = "colors",
        defaultLabelRes = R.string.extra_colors_short,
        defaultTitleRes = R.string.extra_colors_title,
        descriptionRes = R.string.extra_colors_desc,
        iconRes = R.drawable.ic_colors,
    );

    private fun isMediaTrackPlayer(deviceType: String): Boolean =
        deviceType == TvStore.TYPE_KODI || deviceType == TvStore.TYPE_PLEX || deviceType == TvStore.TYPE_JELLYFIN

    @androidx.annotation.StringRes
    fun labelResFor(deviceType: String): Int = when {
        this == CAPTIONS && isMediaTrackPlayer(deviceType) -> R.string.media_tracks_short
        else -> defaultLabelRes
    }

    @androidx.annotation.StringRes
    fun titleResFor(deviceType: String): Int = when {
        this == CAPTIONS && isMediaTrackPlayer(deviceType) -> R.string.media_tracks_title
        this == INFO && deviceType == TvStore.TYPE_SONY -> R.string.extra_info_sony_title
        else -> defaultTitleRes
    }

    @androidx.annotation.StringRes
    fun descriptionResFor(deviceType: String): Int = when {
        this == CAPTIONS && isMediaTrackPlayer(deviceType) -> R.string.media_tracks_extra_desc
        else -> descriptionRes
    }

    @androidx.annotation.DrawableRes
    fun iconResFor(deviceType: String): Int = when {
        this == CAPTIONS && isMediaTrackPlayer(deviceType) -> R.drawable.ic_media_tracks
        else -> iconRes
    }

    fun labelFor(context: android.content.Context, deviceType: String): String =
        context.getString(labelResFor(deviceType))

    fun titleFor(context: android.content.Context, deviceType: String): String =
        context.getString(titleResFor(deviceType))

    fun descriptionFor(context: android.content.Context, deviceType: String): String =
        context.getString(descriptionResFor(deviceType))

    companion object {
        private const val KEY_HIDDEN_PREFIX = "remote_extras_hidden_"
        private const val KEY_CONFIGURED_PREFIX = "remote_extras_configured_"

        fun fromId(id: String?): RemoteExtraButton? = entries.firstOrNull { it.id == id }

        /** Ordered list of all extra buttons supported by [deviceType]. */
        fun availableFor(deviceType: String): List<RemoteExtraButton> = when (deviceType) {
            TvStore.TYPE_WEBOS -> listOf(
                SCREEN_OFF, PICTURE, NUMPAD, COLORS, SOUND, SOUND_OUTPUT, MORE_ACTIONS, CAPTIONS,
            )
            TvStore.TYPE_SAMSUNG -> listOf(
                AMBIENT, NUMPAD, COLORS, GUIDE, CAPTIONS, EXIT,
            )
            TvStore.TYPE_ROKU -> listOf(
                REWIND, PLAY_PAUSE, FAST_FORWARD, INSTANT_REPLAY, FIND_REMOTE, SEARCH, NUMPAD,
            )
            TvStore.TYPE_VIZIO -> listOf(
                PICTURE, NUMPAD, SOUND, SOUND_OUTPUT, CAPTIONS, INFO, EXIT,
            )
            TvStore.TYPE_SONY -> listOf(
                SCREEN_OFF, NUMPAD, COLORS, SOUND_OUTPUT, GUIDE, CAPTIONS, INFO, EXIT,
            )
            TvStore.TYPE_KODI -> listOf(
                REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, INFO, OSD, CAPTIONS,
            )
            TvStore.TYPE_PLEX -> listOf(
                REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD, CAPTIONS,
            )
            TvStore.TYPE_JELLYFIN -> listOf(
                REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD, CAPTIONS, DEVICE_SETTINGS,
            )
            TvStore.TYPE_FIRE_TV -> listOf(
                REWIND, PLAY_PAUSE, FAST_FORWARD, DEVICE_SETTINGS,
            )
            TvStore.TYPE_APPLE_TV -> listOf(
                REWIND, PLAY_PAUSE, FAST_FORWARD, SEARCH, GUIDE, AMBIENT,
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
            TvStore.TYPE_VIZIO -> setOf(PICTURE, NUMPAD, SOUND, CAPTIONS, INFO, EXIT)
            TvStore.TYPE_SONY -> setOf(NUMPAD, COLORS, GUIDE, CAPTIONS, INFO)
            TvStore.TYPE_KODI -> setOf(REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD, CAPTIONS)
            TvStore.TYPE_PLEX -> setOf(REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD, CAPTIONS)
            TvStore.TYPE_JELLYFIN -> setOf(REWIND, PLAY_PAUSE, STOP, FAST_FORWARD, OSD, CAPTIONS)
            TvStore.TYPE_FIRE_TV -> setOf(REWIND, PLAY_PAUSE, FAST_FORWARD, DEVICE_SETTINGS)
            TvStore.TYPE_APPLE_TV -> setOf(REWIND, PLAY_PAUSE, FAST_FORWARD, SEARCH)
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

        /** Human-readable localized summary for the Settings Controls row. */
        fun summaryFor(
            context: android.content.Context,
            prefs: SharedPreferences,
            deviceId: String?,
            deviceType: String,
        ): String {
            val available = availableFor(deviceType)
            if (available.isEmpty()) return context.getString(R.string.common_none)
            val visible = visibleFor(prefs, deviceId, deviceType)
            return when {
                visible.isEmpty() -> context.getString(R.string.extra_summary_all_hidden)
                visible.size == available.size -> context.getString(R.string.extra_summary_all_shown_fmt, available.size)
                else -> context.getString(R.string.extra_summary_partial_fmt, visible.size, available.size)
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
