package com.nic.lgpower.devices.pc

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import com.nic.lgpower.devices.webos.WebOsClient

/**
 * Wire protocol for the TV Power Wi-Fi PC Mouse & Keyboard server (matching pc-server/src/protocol.rs).
 *
 * - UDP 47890: LAN discovery ("TVPOWER_PC_DISCOVER" -> "TVPOWER_PC_HERE|<host>|<os>|47891|47892|1")
 * - TCP 47891: Framed control & reliable input ([u16 BE len][u8 op][payload])
 * - UDP 47892: 20-byte authenticated mouse movement & scroll datagram
 *              [0x54, 0x50][udpKey: 8][seq: u32 BE][dx: i16 BE][dy: i16 BE][wheel: i8][pan: i8]
 */
object WifiPcProto {
    const val DISCOVERY_PORT = 47890
    const val TCP_PORT = 47891
    const val UDP_PORT = 47892
    const val PROTOCOL_VERSION = 1

    const val DISCOVERY_MAGIC = "TVPOWER_PC_DISCOVER"
    const val DISCOVERY_REPLY_PREFIX = "TVPOWER_PC_HERE|"

    const val UDP_MAGIC_0: Byte = 0x54 // 'T'
    const val UDP_MAGIC_1: Byte = 0x50 // 'P'
    const val UDP_PACKET_LEN = 20

    // Client -> Server opcodes
    const val OP_PAIR_REQ = 0x01
    const val OP_PAIR_VERIFY = 0x02
    const val OP_AUTH = 0x03
    const val OP_MOUSE_MOVE = 0x10
    const val OP_MOUSE_BTN = 0x11
    const val OP_MOUSE_CLICK = 0x12
    const val OP_KEY_MOD = 0x20
    const val OP_KEY_TAP = 0x21
    const val OP_KEY_COMBO = 0x22
    const val OP_TEXT_UTF8 = 0x23
    const val OP_CONSUMER_TAP = 0x24
    const val OP_RELEASE_ALL = 0x25
    const val OP_SYS_ACTION = 0x26
    const val OP_KEY_REPEAT = 0x27
    const val OP_LIST_APPS = 0x28
    const val OP_LAUNCH_APP = 0x29
    const val OP_GET_APP_ICON = 0x2A
    const val OP_PING = 0x30

    // Optional server capability bitmask in OP_AUTH_OK byte 8 (backwards-compatible)
    const val CAP_KEY_REPEAT = 0x01
    const val CAP_APP_LAUNCHER = 0x02

    // System action IDs for OP_SYS_ACTION (matching pc-server/src/protocol.rs)
    const val SYS_DISPLAY_INTERNAL = 0x01 // PC Screen Only
    const val SYS_DISPLAY_CLONE = 0x02    // Duplicate
    const val SYS_DISPLAY_EXTEND = 0x03   // Extend
    const val SYS_DISPLAY_EXTERNAL = 0x04 // Second Screen Only
    const val SYS_LOCK = 0x10             // Lock Screen
    const val SYS_SLEEP = 0x11            // Sleep
    const val SYS_SHUTDOWN = 0x12         // Power Off
    const val SYS_REBOOT = 0x13           // Reboot
    const val SYS_MONITOR_OFF = 0x14      // Turn Display Off

    // Server -> Client opcodes
    const val OP_PAIR_CHALLENGE = 0x81
    const val OP_PAIR_OK = 0x82
    const val OP_AUTH_ERR = 0x83
    const val OP_AUTH_OK = 0x84
    const val OP_LED_STATE = 0x90
    const val OP_APP_LIST_CHUNK = 0x91
    const val OP_LAUNCH_RESULT = 0x92
    const val OP_APP_ICON_CHUNK = 0x93
    const val OP_PONG = 0xB0

    const val MAX_FRAME_LEN = 4096

    data class DiscoveredPc(
        val ip: String,
        val hostname: String,
        val os: String,
        val tcpPort: Int = TCP_PORT,
        val udpPort: Int = UDP_PORT,
        val version: Int = PROTOCOL_VERSION,
        val mac: String = "",
    )

    data class UdpMotion(
        val udpKey: ByteArray,
        val seq: Int,
        val dx: Int,
        val dy: Int,
        val wheel: Int,
        val pan: Int,
    )

    data class Frame(val op: Int, val payload: ByteArray)

    fun parseDiscoveryReply(raw: String, senderIp: String): DiscoveredPc? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(DISCOVERY_REPLY_PREFIX)) return null
        val parts = trimmed.split('|')
        if (parts.size < 3) return null
        val host = parts[1].trim().ifEmpty { "PC" }
        val os = parts[2].trim().ifEmpty { "pc" }
        val tcpPort = parts.getOrNull(3)?.toIntOrNull() ?: TCP_PORT
        val udpPort = parts.getOrNull(4)?.toIntOrNull() ?: UDP_PORT
        val ver = parts.getOrNull(5)?.toIntOrNull() ?: PROTOCOL_VERSION
        val mac = parts.getOrNull(6)?.trim().orEmpty()
        return DiscoveredPc(senderIp, host, os, tcpPort, udpPort, ver, mac)
    }

    /** Encodes a 20-byte UDP motion datagram directly into [dst] (zero allocations on hot path). */
    fun encodeUdpMotion(
        udpKey: ByteArray,
        seq: Int,
        dx: Int,
        dy: Int,
        wheel: Int,
        pan: Int,
        dst: ByteArray = ByteArray(UDP_PACKET_LEN),
    ): ByteArray {
        require(udpKey.size == 8) { "udpKey must be 8 bytes" }
        require(dst.size >= UDP_PACKET_LEN) { "dst must be at least $UDP_PACKET_LEN bytes" }
        dst[0] = UDP_MAGIC_0
        dst[1] = UDP_MAGIC_1
        System.arraycopy(udpKey, 0, dst, 2, 8)
        dst[10] = ((seq ushr 24) and 0xFF).toByte()
        dst[11] = ((seq ushr 16) and 0xFF).toByte()
        dst[12] = ((seq ushr 8) and 0xFF).toByte()
        dst[13] = (seq and 0xFF).toByte()
        val cdx = dx.coerceIn(-32768, 32767)
        val cdy = dy.coerceIn(-32768, 32767)
        dst[14] = ((cdx shr 8) and 0xFF).toByte()
        dst[15] = (cdx and 0xFF).toByte()
        dst[16] = ((cdy shr 8) and 0xFF).toByte()
        dst[17] = (cdy and 0xFF).toByte()
        dst[18] = wheel.coerceIn(-127, 127).toByte()
        dst[19] = pan.coerceIn(-127, 127).toByte()
        return dst
    }

    fun parseUdpMotion(buf: ByteArray, length: Int = buf.size): UdpMotion? {
        if (length != UDP_PACKET_LEN) return null
        if (buf[0] != UDP_MAGIC_0 || buf[1] != UDP_MAGIC_1) return null
        val key = buf.copyOfRange(2, 10)
        val seq = ((buf[10].toInt() and 0xFF) shl 24) or
            ((buf[11].toInt() and 0xFF) shl 16) or
            ((buf[12].toInt() and 0xFF) shl 8) or
            (buf[13].toInt() and 0xFF)
        val dx = ((buf[14].toInt() shl 8) or (buf[15].toInt() and 0xFF)).toShort().toInt()
        val dy = ((buf[16].toInt() shl 8) or (buf[17].toInt() and 0xFF)).toShort().toInt()
        val wheel = buf[18].toInt()
        val pan = buf[19].toInt()
        return UdpMotion(key, seq, dx, dy, wheel, pan)
    }

    fun encodeFrame(op: Int, payload: ByteArray = EMPTY): ByteArray {
        val frameLen = 1 + payload.size
        require(frameLen <= MAX_FRAME_LEN) { "Frame too large: $frameLen" }
        val out = ByteArray(2 + frameLen)
        out[0] = ((frameLen ushr 8) and 0xFF).toByte()
        out[1] = (frameLen and 0xFF).toByte()
        out[2] = (op and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, out, 3, payload.size)
        }
        return out
    }

    fun writeFrame(out: OutputStream, op: Int, payload: ByteArray = EMPTY) {
        out.write(encodeFrame(op, payload))
        out.flush()
    }

    fun readFrame(input: InputStream): Frame? {
        val hdr = ByteArray(2)
        if (!readExact(input, hdr, 2)) return null
        val len = ((hdr[0].toInt() and 0xFF) shl 8) or (hdr[1].toInt() and 0xFF)
        if (len < 1 || len > MAX_FRAME_LEN) return null
        val body = ByteArray(len)
        if (!readExact(input, body, len)) return null
        val op = body[0].toInt() and 0xFF
        val payload = if (len > 1) body.copyOfRange(1, len) else EMPTY
        return Frame(op, payload)
    }

    private fun readExact(input: InputStream, buf: ByteArray, count: Int): Boolean {
        var off = 0
        while (off < count) {
            val n = try {
                input.read(buf, off, count - off)
            } catch (_: EOFException) {
                return false
            }
            if (n <= 0) return false
            off += n
        }
        return true
    }

    // ---- Payload builders ----

    val EMPTY = ByteArray(0)

    fun pairReqPayload(clientName: String): ByteArray =
        clientName.trim().ifEmpty { "Android" }.take(64).toByteArray(StandardCharsets.UTF_8)

    fun pairVerifyPayload(pin: String): ByteArray =
        pin.trim().toByteArray(StandardCharsets.UTF_8)

    fun authPayload(token: String): ByteArray =
        token.trim().toByteArray(StandardCharsets.UTF_8)

    fun mouseMovePayload(dx: Int, dy: Int, wheel: Int, pan: Int): ByteArray {
        val cdx = dx.coerceIn(-32768, 32767)
        val cdy = dy.coerceIn(-32768, 32767)
        return byteArrayOf(
            ((cdx shr 8) and 0xFF).toByte(),
            (cdx and 0xFF).toByte(),
            ((cdy shr 8) and 0xFF).toByte(),
            (cdy and 0xFF).toByte(),
            wheel.coerceIn(-127, 127).toByte(),
            pan.coerceIn(-127, 127).toByte(),
        )
    }

    fun mouseBtnPayload(buttonBit: Int, down: Boolean): ByteArray =
        byteArrayOf((buttonBit and 0xFF).toByte(), if (down) 1 else 0)

    fun mouseClickPayload(buttonBit: Int): ByteArray =
        byteArrayOf((buttonBit and 0xFF).toByte())

    fun keyModPayload(modBit: Int, down: Boolean): ByteArray =
        byteArrayOf((modBit and 0xFF).toByte(), if (down) 1 else 0)

    /** Wire format matches pc-server/src/protocol.rs OP_KEY_TAP: [mods: u8][hid_code: u8]. */
    fun keyTapPayload(hidCode: Int, modifiers: Int): ByteArray =
        byteArrayOf((modifiers and 0xFF).toByte(), (hidCode and 0xFF).toByte())

    /** Wire format for OP_KEY_REPEAT: [mods: u8][hid_code: u8][count: u16 BE]. */
    fun keyRepeatPayload(hidCode: Int, count: Int, modifiers: Int = 0): ByteArray {
        val c = count.coerceIn(0, 1024)
        return byteArrayOf(
            (modifiers and 0xFF).toByte(),
            (hidCode and 0xFF).toByte(),
            ((c ushr 8) and 0xFF).toByte(),
            (c and 0xFF).toByte(),
        )
    }

    fun keyComboPayload(modifiers: Int, keyCodes: IntArray): ByteArray {
        val count = keyCodes.size.coerceAtMost(6)
        val out = ByteArray(2 + count)
        out[0] = (modifiers and 0xFF).toByte()
        out[1] = count.toByte()
        for (i in 0 until count) {
            out[2 + i] = (keyCodes[i] and 0xFF).toByte()
        }
        return out
    }

    fun textPayload(text: String): ByteArray = text.toByteArray(StandardCharsets.UTF_8)

    fun consumerTapPayload(usage: Int): ByteArray =
        byteArrayOf(((usage ushr 8) and 0xFF).toByte(), (usage and 0xFF).toByte())

    fun sysActionPayload(actionId: Int): ByteArray =
        byteArrayOf((actionId and 0xFF).toByte())

    fun launchAppPayload(appId: String): ByteArray =
        appId.trim().take(128).toByteArray(StandardCharsets.UTF_8)

    /**
     * Parses the JSON app & Steam game list returned by `pc-server` over [OP_APP_LIST_CHUNK].
     * Steam games get official Steam HTTPS capsule artwork URLs automatically.
     */
    fun parseAppListJson(raw: String): List<WebOsClient.TvApp> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").trim()
                val name = o.optString("n").trim()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                val steamAppId = o.optString("s").trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                val iconUrl = steamAppId?.let {
                    "https://shared.fastly.steamstatic.com/store_item_assets/steam/apps/$it/capsule_184x69.jpg"
                }
                WebOsClient.TvApp(id = id, title = name, iconUrl = iconUrl)
            }
        }.getOrDefault(emptyList())
    }
}
