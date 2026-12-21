package com.nic.lgpower.core

import com.nic.lgpower.devices.samsung.SamsungTvClient
import com.nic.lgpower.devices.webos.WebOsClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeOnLanAndLanHostTest {

    @Test
    fun parseMacBytes_handlesColonsHyphensAndBareHex() {
        val expected = byteArrayOf(
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(),
            0x11.toByte(), 0x22.toByte(), 0x33.toByte(),
        )
        assertArrayEquals(expected, WakeOnLan.parseMacBytes("aa:bb:cc:11:22:33"))
        assertArrayEquals(expected, WakeOnLan.parseMacBytes("AA-BB-CC-11-22-33"))
        assertArrayEquals(expected, WakeOnLan.parseMacBytes("AABBCC112233"))
        assertNull(WakeOnLan.parseMacBytes("AA:BB:CC"))
        assertNull(WakeOnLan.parseMacBytes("ZZ:BB:CC:11:22:33"))
        assertNull(WakeOnLan.parseMacBytes(""))
    }

    @Test
    fun buildMagicPacket_isStandard102BytesWith6FFAnd16Repeats() {
        val mac = WakeOnLan.parseMacBytes("DE:AD:BE:EF:01:02")
        assertNotNull(mac)
        val pkt = WakeOnLan.buildMagicPacket(mac!!)
        assertEquals(102, pkt.size)
        for (i in 0 until 6) {
            assertEquals(0xFF.toByte(), pkt[i])
        }
        for (rep in 0 until 16) {
            val slice = pkt.copyOfRange(6 + rep * 6, 6 + (rep + 1) * 6)
            assertArrayEquals(mac, slice)
        }
    }

    @Test
    fun lanHostValidator_validatesStrictIpv4PrivateRangesAndSanitizes() {
        assertTrue(LanHostValidator.isValidIpv4("192.168.1.42"))
        assertTrue(LanHostValidator.isValidIpv4("0.0.0.0"))
        assertTrue(LanHostValidator.isValidIpv4("255.255.255.255"))
        assertFalse(LanHostValidator.isValidIpv4("192.168.1.256"))
        assertFalse(LanHostValidator.isValidIpv4("192.168.01.5"))
        assertFalse(LanHostValidator.isValidIpv4("192.168.1"))
        assertFalse(LanHostValidator.isValidIpv4("not-an-ip"))

        assertTrue(LanHostValidator.isPrivateIpv4("10.0.0.1"))
        assertTrue(LanHostValidator.isPrivateIpv4("172.16.0.1"))
        assertTrue(LanHostValidator.isPrivateIpv4("172.31.255.254"))
        assertTrue(LanHostValidator.isPrivateIpv4("192.168.50.10"))
        assertTrue(LanHostValidator.isPrivateIpv4("169.254.10.20"))
        assertTrue(LanHostValidator.isPrivateIpv4("100.64.0.1"))
        assertTrue(LanHostValidator.isPrivateIpv4("127.0.0.1"))
        assertFalse(LanHostValidator.isPrivateIpv4("172.32.0.1"))
        assertFalse(LanHostValidator.isPrivateIpv4("8.8.8.8"))
        assertFalse(LanHostValidator.isPrivateIpv4("1.1.1.1"))

        assertEquals("192.168.1.50", LanHostValidator.sanitizeHost("  http://192.168.1.50:8060/query  "))
        assertEquals("192.168.1.50", LanHostValidator.sanitizeHost("https://192.168.1.50/api?foo=1"))
        assertEquals("", LanHostValidator.sanitizeHost("   "))
    }

    @Test
    fun commandResult_mapsWebOsAndSamsungResultsConsistently() {
        assertTrue(WebOsClient.Result.Success.toCommandResult().isSuccess)
        assertNull(WebOsClient.Result.Success.toCommandResult().errorMessageOrNull("LG"))
        assertEquals(
            "LG needs pairing — open the app",
            WebOsClient.Result.NeedsPairing.toCommandResult().errorMessageOrNull("LG"),
        )
        assertEquals(
            "Timed out",
            WebOsClient.Result.Error("Timed out").toCommandResult().errorMessageOrNull("LG"),
        )
        assertTrue(SamsungTvClient.Result.Success.toCommandResult().isSuccess)
        assertEquals(
            "Could not reach Samsung",
            SamsungTvClient.Result.Error("").toCommandResult().errorMessageOrNull("Samsung"),
        )
    }

    @Test
    fun deviceCapabilitiesAndTvStoreAccentsStayInSync() {
        for (caps in DeviceCapabilities.ALL) {
            assertEquals(
                "Accent mismatch for ${caps.type}",
                caps.defaultAccentColor,
                TvStore.defaultAccentForType(caps.type),
            )
        }
    }

    @Test
    fun appPrefs_muteKeyFallsBackFromLegacyIpAndPersistsByStableId() {
        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()
        prefs.edit().putBoolean("muted_192.168.1.44", true).apply()
        assertTrue(AppPrefs.getMuted(prefs, deviceId = "tv-1", legacyIp = "192.168.1.44"))
        AppPrefs.setMuted(prefs, deviceId = "tv-1", muted = false)
        assertFalse(AppPrefs.getMuted(prefs, deviceId = "tv-1", legacyIp = "192.168.1.44"))
        // Stable even after DHCP IP change
        assertFalse(AppPrefs.getMuted(prefs, deviceId = "tv-1", legacyIp = "192.168.1.99"))
    }

    @Test
    fun remoteDriverRegistry_coversEveryControllableDeviceType() {
        for (caps in DeviceCapabilities.ALL) {
            val tv = TvStore.Tv("id-${caps.type}", caps.displayLabel, "192.168.1.10", "", "", type = caps.type)
            val driver = com.nic.lgpower.devices.RemoteDriverRegistry.forDevice(tv)
            if (caps.isControllableRemote) {
                assertNotNull("Expected driver for ${caps.type}", driver)
            } else {
                assertNull("SmartHome should not map to RemoteDriver", driver)
            }
        }
    }

    @Test
    fun appExecutorsForDevice_preservesStrictFifoOrderForSameDevice() {
        val observed = java.util.Collections.synchronizedList(ArrayList<Int>())
        val done = java.util.concurrent.CountDownLatch(10)
        for (i in 0 until 10) {
            AppExecutors.forDevice("test-device-fifo") {
                if (i == 0) Thread.sleep(20)
                observed.add(i)
                done.countDown()
            }
        }
        assertTrue(done.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals((0 until 10).toList(), observed)
    }
}
