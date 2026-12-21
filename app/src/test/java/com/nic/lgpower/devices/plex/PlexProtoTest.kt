package com.nic.lgpower.devices.plex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexProtoTest {

    @Test
    fun parseEndpoint_acceptsLanHostsAndPorts_rejectsPublic() {
        val def = PlexProto.parseEndpoint("192.168.1.40")
        assertNotNull(def)
        assertEquals("192.168.1.40", def!!.host)
        assertEquals(32500, def.port)
        assertEquals("192.168.1.40", def.formatted())

        val custom = PlexProto.parseEndpoint("http://10.0.0.15:32555/")
        assertNotNull(custom)
        assertEquals("10.0.0.15", custom!!.host)
        assertEquals(32555, custom.port)
        assertEquals("10.0.0.15:32555", custom.formatted())

        assertNull(PlexProto.parseEndpoint("8.8.8.8:32500"))
        assertNull(PlexProto.parseEndpoint("192.168.1.40:99999"))
        assertNull(PlexProto.parseEndpoint(""))
    }

    @Test
    fun urls_includeMonotonicCommandIdsAndClampedVolume() {
        val ep = PlexProto.Endpoint("192.168.1.40", 32500)
        assertEquals(
            "http://192.168.1.40:32500/player/navigation/moveUp?commandID=7",
            PlexProto.navigationUrl(ep, "moveUp", commandId = 7),
        )
        assertEquals(
            "http://192.168.1.40:32500/player/playback/setParameters?commandID=8&volume=100&type=video",
            PlexProto.setVolumeUrl(ep, 145, commandId = 8),
        )
        assertEquals(
            "http://192.168.1.40:32500/player/playback/setParameters?commandID=9&volume=0&type=video",
            PlexProto.setVolumeUrl(ep, -10, commandId = 9),
        )
        assertTrue(PlexProto.nextCommandId() < PlexProto.nextCommandId())
    }

    @Test
    fun parseGdmResponse_extractsPlayerMetadata() {
        val pkt = """
            HTTP/1.0 200 OK
            Name: Living Room Shield
            Port: 32500
            Product: Plex for Android (TV)
            Protocol: plex
            Resource-Identifier: shield-plex-uuid-42
        """.trimIndent()
        val player = PlexProto.parseGdmResponse(pkt, "192.168.1.77")
        assertNotNull(player)
        assertEquals("Living Room Shield", player!!.name)
        assertEquals(32500, player.port)
        assertEquals("shield-plex-uuid-42", player.resourceIdentifier)
        assertEquals("192.168.1.77", player.address)

        // Rejects non-LAN sender or non-Plex HTTP
        assertNull(PlexProto.parseGdmResponse(pkt, "1.1.1.1"))
        assertNull(PlexProto.parseGdmResponse("HTTP/1.0 200 OK\r\nName: Router\r\n", "192.168.1.1"))
    }

    @Test
    fun parseTimeline_prefersActiveTimelineAndParsesVolume() {
        val xml = """
            <MediaContainer commandID="1">
                <Timeline type="music" state="stopped" />
                <Timeline type="video" state="playing" volume="68" mute="0" />
                <Timeline type="photo" state="stopped" />
            </MediaContainer>
        """.trimIndent()
        val state = PlexProto.parseTimeline(xml)
        assertNotNull(state)
        assertTrue(state!!.isPlaying)
        assertEquals(68, state.volume)
        assertEquals(false, state.muted)
        assertEquals("video", state.mediaType)

        val paused = PlexProto.parseTimeline("""<MediaContainer><Timeline type="video" state="paused" volume="0" mute="1" /></MediaContainer>""")
        assertNotNull(paused)
        assertFalse(paused!!.isPlaying)
        assertEquals(0, paused.volume)
        assertEquals(true, paused.muted)
    }

    @Test
    fun parseResourcesNameAndId_parsesPlayerTag() {
        val xml = """<MediaContainer><Player title="Plex HTPC" machineIdentifier="htpc-99" product="Plex HTPC" /></MediaContainer>"""
        val parsed = PlexProto.parseResourcesNameAndId(xml)
        assertEquals("Plex HTPC" to "htpc-99", parsed)
    }
}
