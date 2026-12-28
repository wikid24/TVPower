package com.nic.lgpower.devices.webos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LgPictureModesTest {

    private val labels = LgPictureModes.Labels(
        vivid = "Vivid",
        standard = "Standard",
        eco = "Eco",
        cinemaHome = "Cinema Home",
        cinema = "Cinema",
        expertBright = "Expert (Bright Room)",
        expertDark = "Expert (Dark Room)",
        game = "Game Optimizer",
        filmmaker = "Filmmaker Mode",
        sports = "Sports",
    )

    @Test
    fun `detects SDR, HDR10, and Dolby Vision ranges accurately`() {
        assertEquals(LgPictureModes.SignalRange.SDR, LgPictureModes.detectSignalRange(null))
        assertEquals(LgPictureModes.SignalRange.SDR, LgPictureModes.detectSignalRange("normal"))
        assertEquals(LgPictureModes.SignalRange.SDR, LgPictureModes.detectSignalRange("game"))
        assertEquals(LgPictureModes.SignalRange.SDR, LgPictureModes.detectSignalRange("hdrEffect"))

        assertEquals(LgPictureModes.SignalRange.HDR, LgPictureModes.detectSignalRange("hdrStandard"))
        assertEquals(LgPictureModes.SignalRange.HDR, LgPictureModes.detectSignalRange("hdrGame"))
        assertEquals(LgPictureModes.SignalRange.HDR, LgPictureModes.detectSignalRange("hdrCinemaBright"))

        assertEquals(LgPictureModes.SignalRange.DOLBY_VISION, LgPictureModes.detectSignalRange("dolbyHdrCinema"))
        assertEquals(LgPictureModes.SignalRange.DOLBY_VISION, LgPictureModes.detectSignalRange("dolbyHdrGame"))
    }

    @Test
    fun `detects dynamic range from webOS dimension strings`() {
        assertEquals(LgPictureModes.SignalRange.SDR, LgPictureModes.detectSignalRangeFromDimension("sdr"))
        assertEquals(LgPictureModes.SignalRange.HDR, LgPictureModes.detectSignalRangeFromDimension("hdr"))
        assertEquals(LgPictureModes.SignalRange.HDR, LgPictureModes.detectSignalRangeFromDimension("hdr10"))
        assertEquals(LgPictureModes.SignalRange.HDR, LgPictureModes.detectSignalRangeFromDimension("hlg"))
        assertEquals(LgPictureModes.SignalRange.DOLBY_VISION, LgPictureModes.detectSignalRangeFromDimension("dolbyHdr"))
        assertEquals(LgPictureModes.SignalRange.DOLBY_VISION, LgPictureModes.detectSignalRangeFromDimension("dolby-vision"))
        assertNull(LgPictureModes.detectSignalRangeFromDimension(null))
        assertNull(LgPictureModes.detectSignalRangeFromDimension(""))
    }

    @Test
    fun `resolves initial range with currentMode then dimension then remembered fallback`() {
        assertEquals(
            LgPictureModes.SignalRange.HDR,
            LgPictureModes.resolveInitialRange("hdrGame", "sdr", LgPictureModes.SignalRange.SDR),
        )
        assertEquals(
            LgPictureModes.SignalRange.HDR,
            LgPictureModes.resolveInitialRange(null, "hdr10", LgPictureModes.SignalRange.SDR),
        )
        assertEquals(
            LgPictureModes.SignalRange.HDR,
            LgPictureModes.resolveInitialRange(null, null, LgPictureModes.SignalRange.HDR),
        )
        assertEquals(
            LgPictureModes.SignalRange.SDR,
            LgPictureModes.resolveInitialRange(null, null, null),
        )
    }

    @Test
    fun `returns matching mode IDs for each range and preserves unknown current mode`() {
        val hdr = LgPictureModes.modesFor("hdrGame", labels)
        assertEquals(LgPictureModes.SignalRange.HDR, hdr.range)
        assertEquals(
            listOf("hdrVivid", "hdrStandard", "hdrCinemaBright", "hdrCinema", "hdrGame", "hdrFilmMaker"),
            hdr.modes.map { it.first },
        )

        val dv = LgPictureModes.modesFor("dolbyHdrCinemaBright", labels)
        assertEquals(LgPictureModes.SignalRange.DOLBY_VISION, dv.range)
        assertTrue(dv.modes.any { it.first == "dolbyHdrCinemaBright" && it.second == "Cinema Home" })

        val sdr = LgPictureModes.modesFor("normal", labels)
        assertEquals(LgPictureModes.SignalRange.SDR, sdr.range)
        assertTrue(sdr.modes.any { it.first == "normal" && it.second == "Standard" })
        assertTrue(sdr.modes.none { it.first == "standard" })

        // Unknown mode from the TV is appended only to its matching range tab
        val customHdr = LgPictureModes.modesForRange(LgPictureModes.SignalRange.HDR, "hdrPersonalized", labels)
        assertTrue(customHdr.any { it.first == "hdrPersonalized" && it.second == "Personalized" })
        val sdrWithCustomHdr = LgPictureModes.modesForRange(LgPictureModes.SignalRange.SDR, "hdrPersonalized", labels)
        assertTrue(sdrWithCustomHdr.none { it.first == "hdrPersonalized" })
    }
}
