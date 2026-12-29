package com.nic.lgpower.devices.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.SocketTimeoutException

class UnifiedLanScannerTest {

    @Test
    fun classifyConnectError_distinguishesLiveRefusedFromTimeoutsAndUnreachable() {
        assertEquals(
            UnifiedLanScanner.ConnectOutcome.LIVE_REFUSED,
            UnifiedLanScanner.classifyConnectError(ConnectException("failed to connect to /192.168.1.50 (port 8096): connect failed: ECONNREFUSED (Connection refused)")),
        )
        assertEquals(
            UnifiedLanScanner.ConnectOutcome.LIVE_REFUSED,
            UnifiedLanScanner.classifyConnectError(ConnectException("Connection refused: connect")),
        )
        assertEquals(
            UnifiedLanScanner.ConnectOutcome.TIMEOUT_OR_UNREACHABLE,
            UnifiedLanScanner.classifyConnectError(ConnectException("Network is unreachable (ENETUNREACH)")),
        )
        assertEquals(
            UnifiedLanScanner.ConnectOutcome.TIMEOUT_OR_UNREACHABLE,
            UnifiedLanScanner.classifyConnectError(NoRouteToHostException("No route to host")),
        )
        assertEquals(
            UnifiedLanScanner.ConnectOutcome.TIMEOUT_OR_UNREACHABLE,
            UnifiedLanScanner.classifyConnectError(SocketTimeoutException("connect timed out")),
        )
    }

    @Test
    fun probeTcp_detectsOpenLoopbackPortAndRejectsPublicHosts() {
        // Public hosts must be rejected immediately without network I/O
        assertEquals(
            UnifiedLanScanner.ConnectOutcome.TIMEOUT_OR_UNREACHABLE,
            UnifiedLanScanner.probeTcp(null, "example.com", 80, timeoutMs = 200),
        )
        assertEquals(
            UnifiedLanScanner.ConnectOutcome.TIMEOUT_OR_UNREACHABLE,
            UnifiedLanScanner.probeTcp(null, "127.0.0.1", 0, timeoutMs = 200),
        )

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            assertEquals(
                UnifiedLanScanner.ConnectOutcome.OPEN,
                UnifiedLanScanner.probeTcp(null, "127.0.0.1", port, timeoutMs = 500),
            )
        }
    }

    @Test
    fun isPrivateResolvedAddress_allowsPrivateLanAndBlocksPublicAddresses() {
        assertTrue(UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("192.168.1.50")))
        assertTrue(UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("10.0.0.5")))
        assertTrue(UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("fe80::1")))
        assertTrue(UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("fd00::1")))
        assertTrue(!UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(!UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(!UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("2001:4860:4860::8888")))
        assertTrue(!UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("0.0.0.0")))
        assertTrue(!UnifiedLanScanner.isPrivateResolvedAddress(InetAddress.getByName("::")))
    }

    @Test
    fun orderResolvedHosts_preservesCallerPriorityOrder() {
        val ordered = listOf("192.168.1.10", "192.168.1.20", "192.168.1.99", "192.168.1.5")
        val resolvedMap = linkedMapOf(
            "192.168.1.5" to (InetAddress.getByName("192.168.1.5") to null),
            "192.168.1.20" to (InetAddress.getByName("192.168.1.20") to null),
            "192.168.1.10" to (InetAddress.getByName("192.168.1.10") to null),
        )
        val result = UnifiedLanScanner.orderResolvedHosts(ordered, resolvedMap)
        assertEquals(listOf("192.168.1.10", "192.168.1.20", "192.168.1.5"), result.map { it.first })
    }

    @Test
    fun sweepRemainingHostsForPorts_findsOpenPortRespectsExcludeHostsAndSkipsPublicSubnets() {
        // Public subnet must be rejected immediately without network I/O
        val publicLocal = InetAddress.getByName("8.8.8.1") as java.net.Inet4Address
        val publicFound = UnifiedLanScanner.sweepRemainingHostsForPorts(
            subnets = listOf(publicLocal to null),
            ports = intArrayOf(80, 443),
            excludeHosts = emptySet(),
            connectTimeoutMs = 50,
            perSubnetBudgetMs = 500L,
        )
        assertTrue(publicFound.isEmpty())

        // Loopback discovery + excludeHosts check
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val local = InetAddress.getByName("127.0.0.2") as java.net.Inet4Address
            val excludeOthers = (3..254).map { "127.0.0.$it" }.toSet()

            val found = UnifiedLanScanner.sweepRemainingHostsForPorts(
                subnets = listOf(local to null),
                ports = intArrayOf(port),
                excludeHosts = excludeOthers,
                connectTimeoutMs = 200,
                perSubnetBudgetMs = 1_500L,
            )
            assertEquals(setOf("127.0.0.1"), found[port])

            val excluded = UnifiedLanScanner.sweepRemainingHostsForPorts(
                subnets = listOf(local to null),
                ports = intArrayOf(port),
                excludeHosts = excludeOthers + "127.0.0.1",
                connectTimeoutMs = 200,
                perSubnetBudgetMs = 1_500L,
            )
            assertTrue(excluded.isEmpty())
        }
    }

    @Test
    fun sweepRemainingHostsForPorts_respectsCancellationImmediately() {
        val local = InetAddress.getByName("127.0.0.1") as java.net.Inet4Address
        val found = UnifiedLanScanner.sweepRemainingHostsForPorts(
            subnets = listOf(local to null),
            ports = intArrayOf(6466, 5555, 3001),
            excludeHosts = emptySet(),
            connectTimeoutMs = 50,
            perSubnetBudgetMs = 1_000L,
            isCancelled = { true },
        )
        assertTrue(found.isEmpty())
    }
}
