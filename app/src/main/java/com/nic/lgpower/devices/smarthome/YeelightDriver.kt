package com.nic.lgpower.devices.smarthome

import android.content.Context
import android.net.wifi.WifiManager
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.network.LanNetwork

/**
 * Yeelight LAN Control [SmartDeviceDriver] implementation.
 *
 * Uses SSDP-like UDP multicast (`239.255.255.250:1982`) for auto-discovery and maintains
 * a lightweight pooled TCP socket per bulb (`port 55443`, `TCP_NODELAY`) so toggling
 * individual lights or groups executes in a few milliseconds without TCP handshake overhead.
 */
object YeelightDriver : SmartDeviceDriver {

    override val driverId: String = YeelightProto.DRIVER_ID
    override val displayName: String = "Yeelight (LAN Control)"
    override val defaultPort: Int = YeelightProto.DEFAULT_TCP_PORT
    override val supportedKinds: Set<SmartDeviceKind> = setOf(SmartDeviceKind.LIGHT)
    override val setupHint: String =
        "Open the Yeelight app, select each bulb › Settings › LAN Control, and turn it on."

    private const val CONNECT_TIMEOUT_MS = 1400
    private const val READ_TIMEOUT_MS = 1200
    private const val MAX_RESPONSE_BYTES = 4096

    @Volatile private var appContext: Context? = null
    private val nextRequestId = AtomicInteger(1)
    private val pool = ConcurrentHashMap<String, PooledConnection>()

    private class PooledConnection(
        val socket: Socket,
        val input: BufferedInputStream,
        val output: OutputStream,
    ) {
        @Synchronized
        fun closeQuietly() {
            runCatching { socket.close() }
        }
    }

    override fun bindContext(context: Context) {
        appContext = context.applicationContext
    }

    override fun discover(context: Context, timeoutMs: Long): List<SmartDiscoveredDevice> {
        bindContext(context)
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching {
            wifi?.createMulticastLock("tvpower_yeelight_disc")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val found = LinkedHashMap<String, SmartDiscoveredDevice>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 350
            }
            LanNetwork.get(context)?.let { net ->
                runCatching { net.bindSocket(socket) }
            }
            val groupAddr = InetAddress.getByName(YeelightProto.MULTICAST_HOST)
            val payload = YeelightProto.MSEARCH_PAYLOAD.toByteArray(StandardCharsets.UTF_8)
            val probe = DatagramPacket(payload, payload.size, groupAddr, YeelightProto.MULTICAST_PORT)

            val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(600L, 6000L)
            var secondSendAt = System.currentTimeMillis() + 450L
            runCatching { socket.send(probe) }

            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < deadline) {
                if (secondSendAt > 0L && System.currentTimeMillis() >= secondSendAt) {
                    secondSendAt = 0L
                    runCatching { socket.send(probe) }
                }
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(pkt)
                    val text = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8)
                    val parsed = YeelightProto.parseDiscoveryPacket(text, pkt.address?.hostAddress)
                    if (parsed != null) {
                        found[parsed.device.id] = parsed
                    }
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { socket?.close() }
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
        return found.values.sortedBy { it.device.name.lowercase() }
    }

    override fun probeManual(host: String, port: Int): SmartDiscoveredDevice? {
        val cleanHost = host.trim()
        val cleanPort = port.takeIf { it in 1..65535 } ?: defaultPort
        if (!YeelightProto.isPrivateIpv4(cleanHost)) return null
        val tempDevice = SmartDevice(
            id = "${YeelightProto.DRIVER_ID}:$cleanHost:$cleanPort",
            name = YeelightProto.friendlyModelName("", cleanHost),
            driverId = driverId,
            kind = SmartDeviceKind.LIGHT,
            host = cleanHost,
            port = cleanPort,
            capabilities = setOf(
                SmartCapability.POWER,
                SmartCapability.BRIGHTNESS,
                SmartCapability.COLOR_TEMP,
                SmartCapability.COLOR_RGB,
            ),
        )
        val state = fetchState(tempDevice) ?: return null
        return SmartDiscoveredDevice(tempDevice, state)
    }

    override fun fetchState(device: SmartDevice): SmartDeviceState? {
        if (!YeelightProto.isPrivateIpv4(device.host)) return null
        val reqId = nextRequestId.getAndIncrement()
        val line = exchangeLine(device.host, device.port, YeelightProto.buildGetPropJson(reqId), reqId)
            ?: return null
        return YeelightProto.parseGetPropResponse(line)
    }

    override fun sendCommand(device: SmartDevice, command: SmartCommand): Boolean {
        if (!YeelightProto.isPrivateIpv4(device.host)) return false
        val baseId = nextRequestId.getAndAdd(2)
        val payloads = YeelightProto.buildCommandJson(baseId, command, device)
        var allOk = true
        payloads.forEachIndexed { idx, payload ->
            val reqId = baseId + idx
            val resp = exchangeLine(device.host, device.port, payload, reqId)
            if (!YeelightProto.isSuccessResponse(resp)) allOk = false
        }
        return allOk
    }

    override fun closeAll() {
        val toClose = ArrayList<PooledConnection>()
        for (k in pool.keys.toList()) {
            pool.remove(k)?.let { toClose.add(it) }
        }
        if (toClose.isNotEmpty()) {
            AppExecutors.io { toClose.forEach { it.closeQuietly() } }
        }
    }

    /**
     * Sends [payload] over a pooled TCP socket to [host]:[port] and reads the JSON-RPC
     * reply matching [expectedId] (skipping asynchronous `{"method":"props",...}` notices).
     * Retries once with a fresh socket if the pooled socket was closed by the bulb.
     */
    private fun exchangeLine(host: String, port: Int, payload: String, expectedId: Int): String? {
        val key = "$host:$port"
        val bytes = payload.toByteArray(StandardCharsets.UTF_8)
        for (attempt in 0..1) {
            val conn = getOrOpenConnection(key, host, port) ?: return null
            val result = synchronized(conn) {
                try {
                    conn.output.write(bytes)
                    conn.output.flush()
                    readMatchingReply(conn.input, expectedId)
                } catch (_: Exception) {
                    null
                }
            }
            if (result != null) return result
            // Socket may have gone stale or been closed by the bulb; drop and retry once
            pool.remove(key, conn)
            conn.closeQuietly()
            if (attempt == 1) return null
        }
        return null
    }

    // Fixed-size lock stripe table avoids unbounded per-host map growth
    private val openLockStripes = Array(16) { Any() }

    private fun getOrOpenConnection(key: String, host: String, port: Int): PooledConnection? {
        if (!com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(host) || port !in 1..65535) {
            return null
        }
        val existing = pool[key]
        if (existing != null && !existing.socket.isClosed && existing.socket.isConnected) {
            return existing
        }
        val keyLock = openLockStripes[(key.hashCode() and 0x7FFF_FFFF) % openLockStripes.size]
        synchronized(keyLock) {
            val again = pool[key]
            if (again != null && !again.socket.isClosed && again.socket.isConnected) {
                return again
            }
            if (again != null) {
                pool.remove(key, again)
                again.closeQuietly()
            }
            var sock: Socket? = null
            return try {
                sock = Socket()
                val ctx = appContext
                if (ctx != null) {
                    LanNetwork.networkForTarget(ctx, host)?.let { net -> runCatching { net.bindSocket(sock) } }
                }
                sock.tcpNoDelay = true
                sock.soTimeout = READ_TIMEOUT_MS
                sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                val conn = PooledConnection(
                    socket = sock,
                    input = BufferedInputStream(sock.getInputStream()),
                    output = sock.getOutputStream(),
                )
                pool[key] = conn
                conn
            } catch (_: Exception) {
                runCatching { sock?.close() }
                null
            }
        }
    }

    private fun readMatchingReply(input: BufferedInputStream, expectedId: Int): String? {
        // Bulbs can emit unsolicited {"method":"props",...} lines between commands; read up to 6 lines
        for (i in 0 until 6) {
            val line = readLineBounded(input) ?: return null
            if (line.isEmpty()) continue
            val parsedId = runCatching { org.json.JSONObject(line).optInt("id", Int.MIN_VALUE) }
                .getOrDefault(Int.MIN_VALUE)
            if (parsedId == expectedId) return line
            // Accept any non-notification JSON-RPC result/error only when no conflicting id is present
            if (parsedId == Int.MIN_VALUE && (line.contains("\"result\"") || line.contains("\"error\""))) {
                if (!line.contains("\"method\"")) return line
            }
        }
        return null
    }

    private fun readLineBounded(input: BufferedInputStream): String? {
        val out = ByteArray(MAX_RESPONSE_BYTES)
        var count = 0
        while (count < MAX_RESPONSE_BYTES) {
            val b = input.read()
            if (b == -1) return if (count == 0) null else String(out, 0, count, StandardCharsets.UTF_8).trim()
            if (b == '\n'.code) {
                return String(out, 0, count, StandardCharsets.UTF_8).trim()
            }
            if (b != '\r'.code) {
                out[count++] = b.toByte()
            }
        }
        // Oversized line without newline would leave unread remainder in the pooled stream;
        // return null so exchangeLine drops and replaces the socket cleanly.
        return null
    }
}
