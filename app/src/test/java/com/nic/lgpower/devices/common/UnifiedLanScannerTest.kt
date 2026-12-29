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
    fun sweepRemainingHostsForPort_respectsCancellationImmediately() {
        val local = InetAddress.getByName("127.0.0.1") as java.net.Inet4Address
        val found = UnifiedLanScanner.sweepRemainingHostsForPort(
            subnets = listOf(local to null),
            port = 8096,
            excludeHosts = emptySet(),
            connectTimeoutMs = 50,
            budgetMs = 1_000L,
            isCancelled = { true },
        )
        assertTrue(found.isEmpty())
    }
}
