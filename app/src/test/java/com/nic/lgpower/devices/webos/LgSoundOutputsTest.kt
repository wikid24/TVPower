package com.nic.lgpower.devices.webos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LgSoundOutputsTest {

    private val labels = LgSoundOutputs.Labels(
        tvSpeaker = "TV Speaker",
        hdmiArc = "HDMI ARC / eARC",
        optical = "Optical",
        bluetooth = "Bluetooth",
        headphones = "Wired Headphones",
        lineOut = "Audio Out (Line Out)",
        tvAndOptical = "TV Speaker + Optical",
        tvAndHeadphones = "TV Speaker + Headphones",
        tvAndBluetooth = "TV Speaker + Bluetooth",
    )

    @Test
    fun `normalizes known webOS aliases to canonical output IDs`() {
        assertEquals("external_arc", LgSoundOutputs.canonicalId("external_earc"))
        assertEquals("external_arc", LgSoundOutputs.canonicalId("hdmi_arc"))
        assertEquals("external_optical", LgSoundOutputs.canonicalId("optical"))
        assertEquals("bt_soundbar", LgSoundOutputs.canonicalId("bluetooth"))
        assertEquals("headphone", LgSoundOutputs.canonicalId("wired_headphone"))
        assertEquals("tv_speaker", LgSoundOutputs.canonicalId("tv_speaker"))
        assertNull(LgSoundOutputs.canonicalId("   "))
        assertNull(LgSoundOutputs.canonicalId(null))
    }

    @Test
    fun `marks active output including aliases and preserves unknown TV outputs`() {
        val arcItems = LgSoundOutputs.itemsFor("external_earc", labels)
        assertEquals(9, arcItems.size)
        assertEquals(1, arcItems.count { it.third })
        assertTrue(arcItems.any { it.first == "external_arc" && it.second == "HDMI ARC / eARC" && it.third })

        val unknownItems = LgSoundOutputs.itemsFor("external_wisa", labels)
        assertEquals(10, unknownItems.size)
        assertTrue(unknownItems.last().let { it.first == "external_wisa" && it.second == "External WiSA" && it.third })
    }

    @Test
    fun `provides fallback IDs for firmware-sensitive outputs`() {
        assertEquals(listOf("optical"), LgSoundOutputs.fallbackIdsFor("external_optical"))
        assertEquals(listOf("bluetooth"), LgSoundOutputs.fallbackIdsFor("bt_soundbar"))
        assertEquals(listOf("wired_headphone"), LgSoundOutputs.fallbackIdsFor("headphone"))
        assertTrue(LgSoundOutputs.fallbackIdsFor("tv_speaker").isEmpty())
    }
}
