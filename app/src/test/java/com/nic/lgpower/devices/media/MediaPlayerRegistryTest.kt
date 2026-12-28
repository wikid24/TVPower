package com.nic.lgpower.devices.media

import com.nic.lgpower.core.TvStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPlayerRegistryTest {

    @Test
    fun `resolves every rich media ecosystem with accurate capability flags`() {
        val kodi = MediaPlayerRegistry.forType(TvStore.TYPE_KODI)
        val plex = MediaPlayerRegistry.forType(TvStore.TYPE_PLEX)
        val jellyfin = MediaPlayerRegistry.forType(TvStore.TYPE_JELLYFIN)

        assertSame(KodiMediaController, kodi)
        assertSame(PlexMediaController, plex)
        assertSame(JellyfinMediaController, jellyfin)

        assertEquals("Kodi", kodi?.ecosystemLabel)
        assertEquals("Plex", plex?.ecosystemLabel)
        assertEquals("Jellyfin", jellyfin?.ecosystemLabel)

        assertTrue(kodi?.supportsSyncOffset == true)
        assertFalse(plex?.supportsSyncOffset == true)
        assertFalse(jellyfin?.supportsSyncOffset == true)

        assertTrue(kodi?.supportsShuffle == true)
        assertTrue(plex?.supportsShuffle == true)
        assertFalse(jellyfin?.supportsShuffle == true)

        assertNull(MediaPlayerRegistry.forType(TvStore.TYPE_WEBOS))
        assertNull(MediaPlayerRegistry.forType(null))
    }
}
