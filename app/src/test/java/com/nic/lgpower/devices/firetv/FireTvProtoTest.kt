package com.nic.lgpower.devices.firetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FireTvProtoTest {

    @Test
    fun `escapeAdbInputText encodes spaces and neutralizes shell injection characters`() {
        assertEquals("hello%sworld", FireTvProto.escapeAdbInputText("hello world"))
        assertEquals("a\\;rm%s-rf%s/", FireTvProto.escapeAdbInputText("a;rm -rf /"))
        assertEquals("\\$\\(whoami\\)\\`id\\`\\|\\&", FireTvProto.escapeAdbInputText("\$(whoami)`id`|&"))
        // Control characters / newlines are stripped completely
        assertEquals("line1line2", FireTvProto.escapeAdbInputText("line1\n\r\u0000line2"))
        assertEquals("", FireTvProto.escapeAdbInputText(""))
    }

    @Test
    fun `parseDeviceInfo recognizes Amazon Fire TV models and formats friendly names`() {
        val stick4k = FireTvProto.parseDeviceInfo("AFTMM\n---\nAmazon\n")
        assertTrue(stick4k.isAmazon)
        assertEquals("Fire TV (AFTMM)", stick4k.displayName)

        val generic = FireTvProto.parseDeviceInfo("Fire TV Cube\n---\nAmazon")
        assertTrue(generic.isAmazon)
        assertEquals("Fire TV Cube", generic.displayName)

        val nonAmazon = FireTvProto.parseDeviceInfo("SHIELD Android TV\n---\nNVIDIA")
        assertFalse(nonAmazon.isAmazon)
        assertEquals("SHIELD Android TV", nonAmazon.displayName)

        val empty = FireTvProto.parseDeviceInfo("")
        assertEquals("Fire TV", empty.displayName)
    }

    @Test
    fun `default shortcuts and popular apps contain Prime Video and Netflix`() {
        assertTrue(FireTvProto.DEFAULT_SHORTCUTS.any { it.id == "com.amazon.avod" })
        assertTrue(FireTvProto.POPULAR_APPS.any { it.id == "com.netflix.ninja" })
        assertEquals(FireTvProto.POPULAR_APPS.size, FireTvProto.POPULAR_APPS.map { it.id }.toSet().size)
    }
}
