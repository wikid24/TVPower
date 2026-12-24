package com.nic.lgpower.core.network

import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.toCommandResult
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
        assertTrue(CommandResult.Success.isSuccess)
        assertEquals(
            "Could not reach Samsung",
            CommandResult.Error("").errorMessageOrNull("Samsung"),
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

    @Test
    fun lanHostValidator_isPrivateLanHost_rejectsPublicFcFdDomainsAndLeadingZeroIpv4() {
        assertFalse(LanHostValidator.isPrivateLanHost("fdic.gov"))
        assertFalse(LanHostValidator.isPrivateLanHost("fcbarcelona.com"))
        assertFalse(LanHostValidator.isPrivateLanHost("fe80example.com"))
        assertFalse(LanHostValidator.isPrivateLanHost("192.168.01.1"))
        assertFalse(LanHostValidator.isPrivateLanHost("8.8.8.8"))
        assertFalse(LanHostValidator.isPrivateLanHost(""))
        // SSRF bypass attempts smuggling .local or private prefix via URL delimiters
        assertFalse(LanHostValidator.isPrivateLanHost("evil.com?x=.local"))
        assertFalse(LanHostValidator.isPrivateLanHost("evil.com#a.local"))
        assertFalse(LanHostValidator.isPrivateLanHost("192.168.1.1@evil.com"))
        assertFalse(LanHostValidator.isPrivateLanHost("evil.com/foo.local"))
        assertFalse(LanHostValidator.isPrivateLanHost("evil.com\\foo.local"))
        assertFalse(LanHostValidator.isPrivateLanHost("fc00::not-hex!"))

        assertTrue(LanHostValidator.isPrivateLanHost("192.168.1.42"))
        assertTrue(LanHostValidator.isPrivateLanHost("100.64.0.10"))
        assertTrue(LanHostValidator.isPrivateLanHost("localhost"))
        assertTrue(LanHostValidator.isPrivateLanHost("tv.local"))
        assertTrue(LanHostValidator.isPrivateLanHost("living-room.tv.local"))
        assertTrue(LanHostValidator.isPrivateLanHost("::1"))
        assertTrue(LanHostValidator.isPrivateLanHost("[fd12:3456::1]"))
        assertTrue(LanHostValidator.isPrivateLanHost("fc00::42"))
        assertTrue(LanHostValidator.isPrivateLanHost("fe80::1"))

        assertEquals("192.168.1.50", LanHostValidator.sanitizeHost("http://192.168.1.50:8080/path"))
        assertEquals("fd00::1", LanHostValidator.sanitizeHost("http://[fd00::1]:8080/jsonrpc"))
        assertEquals("fd00::1", LanHostValidator.sanitizeHost("fd00::1"))
    }

    @Test
    fun appPrefs_deviceMuteFallbackAndRemovalCleanup() {
        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()
        val shield = TvStore.Tv("sh-1", "Shield", "192.168.1.50", "", "", type = TvStore.TYPE_SHIELD)
        val samsung = TvStore.Tv("sm-1", "Samsung", "192.168.1.51", "", "", type = TvStore.TYPE_SAMSUNG)
        val roku = TvStore.Tv("rk-1", "Roku", "192.168.1.52", "", "", type = TvStore.TYPE_ROKU)

        prefs.edit()
            .putBoolean("shield_last_muted_192.168.1.50", true)
            .putBoolean("samsung_last_muted_192.168.1.51", true)
            .putBoolean("roku_last_muted_192.168.1.52", true)
            .putBoolean("samsung_frame_sm-1", true)
            .apply()

        assertTrue(AppPrefs.getMuted(prefs, shield))
        assertTrue(AppPrefs.getMuted(prefs, samsung))
        assertTrue(AppPrefs.getMuted(prefs, roku))

        AppPrefs.setMuted(prefs, shield, false)
        assertFalse(AppPrefs.getMuted(prefs, shield))
        assertTrue(AppPrefs.getMuted(prefs, samsung))

        // Saving and removing Samsung TV cleans up its device_muted_* and samsung_frame_* prefs
        AppPrefs.setMuted(prefs, samsung, true)
        TvStore.remove(prefs, samsung.id)
        assertFalse(prefs.contains(AppPrefs.muteKeyForDevice(samsung.id)))
        assertFalse(prefs.contains("samsung_frame_${samsung.id}"))
    }

    @Test
    fun tailscaleAndWireGuardRoutingDecisionsBypassRawWifiBindingAppropriately() {
        // Tailscale CGNAT IPv4 and ULA IPv6 detection
        assertTrue(LanHostValidator.isTailscaleAddress("100.64.0.1"))
        assertTrue(LanHostValidator.isTailscaleAddress("100.127.255.254"))
        assertTrue(LanHostValidator.isTailscaleAddress("fd7a:115c:a1e0::1234"))
        assertFalse(LanHostValidator.isTailscaleAddress("100.63.255.254"))
        assertFalse(LanHostValidator.isTailscaleAddress("100.128.0.1"))
        assertFalse(LanHostValidator.isTailscaleAddress("192.168.1.50"))

        val localWifi = listOf("192.168.1.42" to 24)

        // 1. Plain local Wi-Fi without VPN -> bind to Wi-Fi
        assertFalse(LanNetwork.shouldBypassLanBinding("192.168.1.50", hasActiveVpn = false, lanSubnets = localWifi))

        // 2. Tailscale IP -> ALWAYS bypass raw Wi-Fi binding so packets enter the Tailscale tunnel
        assertTrue(LanNetwork.shouldBypassLanBinding("100.88.12.34", hasActiveVpn = false, lanSubnets = localWifi))
        assertTrue(LanNetwork.shouldBypassLanBinding("100.88.12.34", hasActiveVpn = true, lanSubnets = localWifi))
        assertTrue(LanNetwork.shouldBypassLanBinding("fd7a:115c:a1e0::ab12", hasActiveVpn = true, lanSubnets = localWifi))

        // 3. WireGuard / commercial VPN active + local Wi-Fi TV -> stay bound to Wi-Fi so local TV works
        assertFalse(LanNetwork.shouldBypassLanBinding("192.168.1.50", hasActiveVpn = true, lanSubnets = localWifi))

        // 4. WireGuard / Tailscale subnet-router active + off-subnet remote device -> leave unbound so VPN routes it
        assertTrue(LanNetwork.shouldBypassLanBinding("10.66.66.2", hasActiveVpn = true, lanSubnets = localWifi))
        assertTrue(LanNetwork.shouldBypassLanBinding("192.168.50.10", hasActiveVpn = true, lanSubnets = localWifi))

        // 5. Tethered hotspot -> always leave unbound
        assertTrue(LanNetwork.shouldBypassLanBinding("192.168.43.10", hasActiveVpn = false, lanSubnets = localWifi, isTethered = true))
    }
}
