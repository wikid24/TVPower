package com.nic.lgpower.devices.common

import com.nic.lgpower.core.TvStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryCoordinatorTest {

    private data class Item(val ip: String, val name: String, val type: String)

    private fun newAcc() = DiscoveryAccumulator<Item>(
        keyOf = { "${it.type}|${it.ip}" },
        ipOf = { it.ip },
        typeOf = { it.type },
    )

    @Test
    fun `preserves arrival order and replaces Fire TV in place when Shield arrives later`() {
        val acc = newAcc()
        assertTrue(acc.record(listOf(Item("192.168.1.10", "LG TV", TvStore.TYPE_WEBOS))))
        assertTrue(acc.record(listOf(Item("192.168.1.20", "Fire TV", TvStore.TYPE_FIRE_TV))))
        assertTrue(acc.record(listOf(Item("192.168.1.30", "Roku", TvStore.TYPE_ROKU))))

        acc.markShieldFamilyIp("192.168.1.20")
        assertTrue(
            acc.record(
                listOf(Item("192.168.1.20", "SHIELD", TvStore.TYPE_SHIELD)),
                replaceFireTvIp = true,
            )
        )

        val snap = acc.snapshot()
        assertEquals(listOf("LG TV", "SHIELD", "Roku"), snap.map { it.name })
        // Duplicate identical record produces no redundant UI snapshot
        assertFalse(acc.record(listOf(Item("192.168.1.10", "LG TV", TvStore.TYPE_WEBOS))))
    }

    @Test
    fun `suppresses late Fire TV discovery on an IP already known to be Shield`() {
        val acc = newAcc()
        acc.markShieldFamilyIp("192.168.1.20")
        acc.record(listOf(Item("192.168.1.20", "SHIELD", TvStore.TYPE_SHIELD)), replaceFireTvIp = true)

        assertFalse(acc.record(listOf(Item("192.168.1.20", "Fire TV", TvStore.TYPE_FIRE_TV))))
        assertEquals(1, acc.snapshot().size)
        assertEquals(TvStore.TYPE_SHIELD, acc.snapshot()[0].type)
    }

    @Test
    fun `filters candidate hosts already matched by host or host-port`() {
        val acc = newAcc()
        acc.addCandidateHost("192.168.1.20")
        acc.addCandidateHost("192.168.1.30")
        acc.addCandidateHost("192.168.1.40")

        val unchecked = acc.uncheckedCandidateHosts(listOf("192.168.1.20:8080", "192.168.1.40"))
        assertEquals(listOf("192.168.1.30"), unchecked)
    }

    @Test
    fun `formats media app display names without redundant brand prefix`() {
        assertEquals("Plex", DiscoveryFormatting.formatMediaAppName("Plex", ""))
        assertEquals("Plex", DiscoveryFormatting.formatMediaAppName("Plex", "plex"))
        assertEquals("Plex (Shield)", DiscoveryFormatting.formatMediaAppName("Plex", "Shield"))
        assertEquals("Plex (Plex Living Room)", DiscoveryFormatting.formatMediaAppName("Plex", "Plex Living Room"))
        assertEquals("Plex (Shield)", DiscoveryFormatting.formatMediaAppName("Plex", "Plex (Shield)"))
        assertEquals("Jellyfin (beelink)", DiscoveryFormatting.formatMediaAppName("Jellyfin", "beelink"))
        assertEquals("Jellyfin (jellyfin-onedrive)", DiscoveryFormatting.formatMediaAppName("Jellyfin", "jellyfin-onedrive"))
        assertEquals("Jellyfin (jellyfin-onedrive)", DiscoveryFormatting.formatMediaAppName("Jellyfin", "Jellyfin (jellyfin-onedrive)"))
        assertEquals("Kodi (HTPC)", DiscoveryFormatting.formatMediaAppName("Kodi", "HTPC"))
        assertEquals("Kodi (HTPC)", DiscoveryFormatting.formatMediaAppName("Kodi", "Kodi (HTPC)"))
    }
}
