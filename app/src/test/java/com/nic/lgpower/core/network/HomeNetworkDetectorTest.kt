package com.nic.lgpower.core.network

import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeNetworkDetectorTest {

    @Test
    fun parseIpv4AndSubnetMatching() {
        assertNull(HomeNetworkDetector.parseIpv4ToInt(""))
        assertNull(HomeNetworkDetector.parseIpv4ToInt("192.168.1.999"))
        assertNull(HomeNetworkDetector.parseIpv4ToInt("not.an.ip.addr"))

        assertTrue(HomeNetworkDetector.isSameSubnet("192.168.1.20", 24, "192.168.1.45"))
        assertFalse(HomeNetworkDetector.isSameSubnet("192.168.2.20", 24, "192.168.1.45"))
        assertTrue(HomeNetworkDetector.isSameSubnet("192.168.2.20", 16, "192.168.1.45"))
        assertFalse(HomeNetworkDetector.isSameSubnet("10.0.0.15", 8, "192.168.1.45"))
        assertEquals("192.168.1.0/24", HomeNetworkDetector.formatSubnet("192.168.1.45", 24))
    }

    @Test
    fun buildNetworkFingerprintNormalizesDnsAndGateway() {
        val fp1 = HomeNetworkDetector.buildNetworkFingerprint(
            subnet = "192.168.1.0/24",
            gatewayIp = "192.168.1.1",
            dnsIps = listOf("8.8.8.8", "1.1.1.1", "fe80::1"),
        )
        val fp2 = HomeNetworkDetector.buildNetworkFingerprint(
            subnet = "192.168.1.0/24",
            gatewayIp = "192.168.1.1",
            dnsIps = listOf("1.1.1.1", "8.8.8.8", "1.1.1.1"),
        )
        assertEquals(fp1, fp2)
        assertEquals("sub=192.168.1.0/24|gw=192.168.1.1|dns=1.1.1.1,8.8.8.8", fp1)
    }

    @Test
    fun evaluateLanReachability_autoHideDisabledAlwaysAvailable() {
        val r = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = false,
            hasWifi = false,
            wifiSubnets = emptyList(),
            currentFingerprint = null,
            savedHomeFingerprints = setOf("sub=192.168.1.0/24|gw=192.168.1.1|dns=1.1.1.1"),
            targetIps = listOf("192.168.1.45"),
        )
        assertEquals(HomeNetworkDetector.Reachability.AVAILABLE, r)
    }

    @Test
    fun evaluateLanReachability_cellularReturnsAwayNoWifi() {
        val r = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = false,
            wifiSubnets = emptyList(),
            currentFingerprint = null,
            savedHomeFingerprints = emptySet(),
            targetIps = listOf("192.168.1.45"),
        )
        assertEquals(HomeNetworkDetector.Reachability.AWAY_NO_WIFI, r)
    }

    @Test
    fun evaluateLanReachability_tetheredHotspotIsAvailable() {
        val r = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = false,
            wifiSubnets = emptyList(),
            currentFingerprint = null,
            savedHomeFingerprints = setOf("sub=192.168.1.0/24|gw=192.168.1.1|dns=1.1.1.1"),
            targetIps = listOf("192.168.43.10"),
            isTethered = true,
        )
        assertEquals(HomeNetworkDetector.Reachability.AVAILABLE, r)
    }

    @Test
    fun evaluateLanReachability_differentWifiSubnetSkipsProbeAndReturnsAway() {
        var probed = false
        val r = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = true,
            wifiSubnets = listOf("10.12.0.55" to 24),
            currentFingerprint = "sub=10.12.0.0/24|gw=10.12.0.1|dns=10.12.0.1",
            savedHomeFingerprints = setOf("sub=192.168.1.0/24|gw=192.168.1.1|dns=192.168.1.1"),
            targetIps = listOf("192.168.1.45"),
            probeReachable = { probed = true; true },
        )
        assertEquals(HomeNetworkDetector.Reachability.AWAY_DIFFERENT_NETWORK, r)
        assertFalse("Should never run TCP probe on a mismatched subnet", probed)
    }

    @Test
    fun evaluateLanReachability_recognizedHomeFingerprintAllowsStandbyTvWithoutProbe() {
        var probed = false
        val homeFp = "sub=192.168.1.0/24|gw=192.168.1.1|dns=192.168.1.1"
        val r = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = true,
            wifiSubnets = listOf("192.168.1.10" to 24),
            currentFingerprint = homeFp,
            savedHomeFingerprints = setOf(homeFp),
            targetIps = listOf("192.168.1.45"),
            probeReachable = { probed = true; false },
        )
        assertEquals(HomeNetworkDetector.Reachability.AVAILABLE, r)
        assertFalse("Recognized home Wi-Fi should not need TCP probe (standby TV support)", probed)
    }

    @Test
    fun evaluateLanReachability_sameSubnetForeignWifiUsesProbeFallback() {
        val homeFp = "sub=192.168.1.0/24|gw=192.168.1.1|dns=192.168.1.1"
        val cafeFp = "sub=192.168.1.0/24|gw=192.168.1.254|dns=8.8.8.8"

        // Cafe network where probe finds no home devices -> AWAY
        val away = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = true,
            wifiSubnets = listOf("192.168.1.88" to 24),
            currentFingerprint = cafeFp,
            savedHomeFingerprints = setOf(homeFp),
            targetIps = listOf("192.168.1.45"),
            probeReachable = { false },
        )
        assertEquals(HomeNetworkDetector.Reachability.AWAY_DIFFERENT_NETWORK, away)

        // New home router on same subnet where probe reaches TV -> AVAILABLE
        val newRouter = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = true,
            wifiSubnets = listOf("192.168.1.88" to 24),
            currentFingerprint = cafeFp,
            savedHomeFingerprints = setOf(homeFp),
            targetIps = listOf("192.168.1.45"),
            probeReachable = { true },
        )
        assertEquals(HomeNetworkDetector.Reachability.AVAILABLE, newRouter)
    }

    @Test
    fun compactDeviceTagAndBadgeColor() {
        val lg = TvStore.Tv(id = "1", name = "Living Room", ip = "192.168.1.10", clientKey = "", mac = "", type = TvStore.TYPE_WEBOS)
        assertEquals("Living Room · LG", DeviceCapabilities.compactDeviceTag(lg))
        assertEquals(DeviceCapabilities.WEBOS.defaultAccentColor, DeviceCapabilities.badgeColor(lg))

        val namedLg = TvStore.Tv(id = "2", name = "LG C3 OLED", ip = "192.168.1.11", clientKey = "", mac = "", type = TvStore.TYPE_WEBOS)
        assertEquals("LG C3 OLED", DeviceCapabilities.compactDeviceTag(namedLg))

        val customAccent = 0xFF00C853.toInt()
        val rokuCustom = TvStore.Tv(
            id = "3",
            name = "Bedroom",
            ip = "192.168.1.12",
            clientKey = "",
            mac = "",
            type = TvStore.TYPE_ROKU,
            accentColor = customAccent,
        )
        assertEquals("Bedroom · Roku", DeviceCapabilities.compactDeviceTag(rokuCustom))
        assertEquals(customAccent, DeviceCapabilities.badgeColor(rokuCustom))

        val btPc = TvStore.Tv(id = "4", name = "Gaming PC", ip = "", clientKey = "", mac = "", type = TvStore.TYPE_BT_PC)
        assertEquals("Gaming PC · BT", DeviceCapabilities.compactDeviceTag(btPc))
    }

    @Test
    fun savedHomeFingerprintWinsOnMultiVlanHomeNetwork() {
        val homeFp = "sub=192.168.1.0/24|gw=192.168.1.1|dns=192.168.1.1"
        val multiVlan = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = true,
            wifiSubnets = listOf("192.168.1.50" to 24),
            currentFingerprint = homeFp,
            savedHomeFingerprints = setOf(homeFp),
            targetIps = listOf("192.168.20.45"), // TV on routed IoT VLAN
        )
        assertEquals(HomeNetworkDetector.Reachability.AVAILABLE, multiVlan)
    }

    @Test
    fun tailscaleAndWireGuardVpnTargetsRemainReachableAwayFromHome() {
        val homeFp = "sub=192.168.1.0/24|gw=192.168.1.1|dns=192.168.1.1"
        val hotelFp = "sub=172.20.0.0/16|gw=172.20.0.1|dns=8.8.8.8"

        // Tailscale 100.64/10 target on cellular + VPN -> AVAILABLE immediately
        val tsCellular = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = false,
            wifiSubnets = emptyList(),
            currentFingerprint = null,
            savedHomeFingerprints = setOf(homeFp),
            targetIps = listOf("100.90.10.20"),
            hasVpn = true,
        )
        assertEquals(HomeNetworkDetector.Reachability.AVAILABLE, tsCellular)

        // WireGuard remote LAN target on hotel Wi-Fi + VPN with passing VPN TCP probe -> AVAILABLE
        val wgHotelOk = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = true,
            wifiSubnets = listOf("172.20.1.5" to 16),
            currentFingerprint = hotelFp,
            savedHomeFingerprints = setOf(homeFp),
            targetIps = listOf("192.168.1.50"),
            hasVpn = true,
            probeReachable = { true },
        )
        assertEquals(HomeNetworkDetector.Reachability.AVAILABLE, wgHotelOk)

        // Commercial VPN on cellular where home target is NOT reachable -> still AWAY_NO_WIFI
        val commercialVpnAway = HomeNetworkDetector.evaluateLanReachability(
            autoHideEnabled = true,
            hasWifi = false,
            wifiSubnets = emptyList(),
            currentFingerprint = null,
            savedHomeFingerprints = setOf(homeFp),
            targetIps = listOf("192.168.1.50"),
            hasVpn = true,
            probeReachable = { false },
        )
        assertEquals(HomeNetworkDetector.Reachability.AWAY_NO_WIFI, commercialVpnAway)
    }
}
