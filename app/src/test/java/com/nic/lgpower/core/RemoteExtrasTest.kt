package com.nic.lgpower.core

import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteExtrasTest {

    @Test
    fun deviceSpecificExtrasMatchEachEcosystem() {
        val kodi = RemoteExtraButton.availableFor(TvStore.TYPE_KODI)
        assertTrue(RemoteExtraButton.REWIND in kodi && RemoteExtraButton.PLAY_PAUSE in kodi && RemoteExtraButton.FAST_FORWARD in kodi)
        assertTrue(RemoteExtraButton.STOP in kodi && RemoteExtraButton.OSD in kodi && RemoteExtraButton.CAPTIONS in kodi)
        assertFalse(RemoteExtraButton.AUDIO_TRACK in kodi)
        assertEquals(com.nic.lgpower.R.string.media_tracks_short, RemoteExtraButton.CAPTIONS.labelResFor(TvStore.TYPE_KODI))
        assertEquals(com.nic.lgpower.R.string.media_tracks_title, RemoteExtraButton.CAPTIONS.titleResFor(TvStore.TYPE_KODI))
        assertEquals(com.nic.lgpower.R.drawable.ic_media_tracks, RemoteExtraButton.CAPTIONS.iconResFor(TvStore.TYPE_KODI))

        val plex = RemoteExtraButton.availableFor(TvStore.TYPE_PLEX)
        assertTrue(RemoteExtraButton.CAPTIONS in plex)
        assertFalse(RemoteExtraButton.AUDIO_TRACK in plex)
        assertEquals(com.nic.lgpower.R.string.media_tracks_short, RemoteExtraButton.CAPTIONS.labelResFor(TvStore.TYPE_PLEX))
        assertEquals(com.nic.lgpower.R.drawable.ic_media_tracks, RemoteExtraButton.CAPTIONS.iconResFor(TvStore.TYPE_PLEX))

        val jellyfin = RemoteExtraButton.availableFor(TvStore.TYPE_JELLYFIN)
        assertTrue(RemoteExtraButton.CAPTIONS in jellyfin)
        assertFalse(RemoteExtraButton.AUDIO_TRACK in jellyfin)
        assertEquals(com.nic.lgpower.R.string.media_tracks_short, RemoteExtraButton.CAPTIONS.labelResFor(TvStore.TYPE_JELLYFIN))
        assertEquals(com.nic.lgpower.R.drawable.ic_media_tracks, RemoteExtraButton.CAPTIONS.iconResFor(TvStore.TYPE_JELLYFIN))
        // TV remotes keep standard Captions icon & label
        assertEquals(com.nic.lgpower.R.drawable.ic_captions, RemoteExtraButton.CAPTIONS.iconResFor(TvStore.TYPE_WEBOS))

        val roku = RemoteExtraButton.availableFor(TvStore.TYPE_ROKU)
        assertTrue(RemoteExtraButton.REWIND in roku && RemoteExtraButton.PLAY_PAUSE in roku && RemoteExtraButton.FAST_FORWARD in roku)
        assertTrue(RemoteExtraButton.INSTANT_REPLAY in roku && RemoteExtraButton.FIND_REMOTE in roku && RemoteExtraButton.SEARCH in roku)
        assertFalse(RemoteExtraButton.SCREEN_OFF in roku)

        val vizio = RemoteExtraButton.availableFor(TvStore.TYPE_VIZIO)
        assertEquals(
            listOf(
                RemoteExtraButton.PICTURE,
                RemoteExtraButton.NUMPAD,
                RemoteExtraButton.SOUND,
                RemoteExtraButton.SOUND_OUTPUT,
                RemoteExtraButton.CAPTIONS,
                RemoteExtraButton.INFO,
                RemoteExtraButton.EXIT,
            ),
            vizio,
        )

        val sony = RemoteExtraButton.availableFor(TvStore.TYPE_SONY)
        assertTrue(
            RemoteExtraButton.SCREEN_OFF in sony &&
                RemoteExtraButton.SOUND_OUTPUT in sony &&
                RemoteExtraButton.GUIDE in sony &&
                RemoteExtraButton.CAPTIONS in sony &&
                RemoteExtraButton.INFO in sony
        )
        assertFalse(RemoteExtraButton.AMBIENT in sony)

        val fire = RemoteExtraButton.availableFor(TvStore.TYPE_FIRE_TV)
        assertEquals(
            listOf(
                RemoteExtraButton.REWIND,
                RemoteExtraButton.PLAY_PAUSE,
                RemoteExtraButton.FAST_FORWARD,
                RemoteExtraButton.DEVICE_SETTINGS,
            ),
            fire,
        )

        // Shield has only Rew / Play-Pause / FF (no Colors, no 123 Numpad, no voice-only Search, no redundant Settings)
        val shield = RemoteExtraButton.availableFor(TvStore.TYPE_SHIELD)
        assertEquals(
            listOf(
                RemoteExtraButton.REWIND,
                RemoteExtraButton.PLAY_PAUSE,
                RemoteExtraButton.FAST_FORWARD,
            ),
            shield,
        )
        val atv = RemoteExtraButton.availableFor(TvStore.TYPE_ANDROID_TV)
        assertFalse(RemoteExtraButton.DEVICE_SETTINGS in atv)
        assertFalse(RemoteExtraButton.SEARCH in atv)
        assertFalse(RemoteExtraButton.COLORS in atv)
        assertTrue(RemoteExtraButton.GUIDE in atv && RemoteExtraButton.NUMPAD in atv)

        assertTrue(RemoteExtraButton.availableFor(TvStore.TYPE_WIFI_PC).isEmpty())
        assertTrue(RemoteExtraButton.availableFor(TvStore.TYPE_SMART_HOME).isEmpty())
    }

    @Test
    fun perDeviceHideShowAndResetAreIsolatedByDeviceId() {
        val prefs = InMemorySharedPreferences()

        // Default unconfigured state returns curated 6-button defaults on Kodi
        val defaultKodi = RemoteExtraButton.visibleFor(prefs, "kodi-1", TvStore.TYPE_KODI)
        assertEquals(6, defaultKodi.size)

        // Hide everything except Rewind, Play/Pause, Stop on kodi-1 only
        RemoteExtraButton.setVisibleFor(
            prefs,
            "kodi-1",
            TvStore.TYPE_KODI,
            setOf(RemoteExtraButton.REWIND, RemoteExtraButton.PLAY_PAUSE, RemoteExtraButton.STOP),
        )
        assertEquals(
            listOf(RemoteExtraButton.REWIND, RemoteExtraButton.PLAY_PAUSE, RemoteExtraButton.STOP),
            RemoteExtraButton.visibleFor(prefs, "kodi-1", TvStore.TYPE_KODI),
        )

        // A second Kodi instance remains untouched with its defaults
        assertEquals(6, RemoteExtraButton.visibleFor(prefs, "kodi-2", TvStore.TYPE_KODI).size)

        // Hide all collapses cleanly to empty
        RemoteExtraButton.setVisibleFor(prefs, "kodi-1", TvStore.TYPE_KODI, emptySet())
        assertTrue(RemoteExtraButton.visibleFor(prefs, "kodi-1", TvStore.TYPE_KODI).isEmpty())

        // Reset restores curated defaults
        RemoteExtraButton.resetToDefaults(prefs, "kodi-1")
        assertEquals(6, RemoteExtraButton.visibleFor(prefs, "kodi-1", TvStore.TYPE_KODI).size)
    }
}
