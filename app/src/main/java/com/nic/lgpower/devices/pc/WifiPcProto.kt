package com.nic.lgpower.devices.pc

import com.nic.lgpower.core.DeviceApp
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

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
    const val UDP_TAG_LEN = 8
    const val UDP_AUTH_PACKET_LEN = UDP_PACKET_LEN + UDP_TAG_LEN
    const val UDP_GAMEPAD_MAGIC_0: Byte = 0x54 // 'T'
    const val UDP_GAMEPAD_MAGIC_1: Byte = 0x47 // 'G'
    const val UDP_GAMEPAD_PACKET_LEN = 26
    const val UDP_AUTH_GAMEPAD_PACKET_LEN = UDP_GAMEPAD_PACKET_LEN + UDP_TAG_LEN
    const val GAMEPAD_REPORT_LEN = 12

    // Client -> Server opcodes
    const val OP_PAIR_REQ = 0x01
    const val OP_PAIR_VERIFY = 0x02
    const val OP_AUTH = 0x03
    const val OP_AUTH_INIT = 0x04
    const val OP_AUTH_PROOF = 0x05
    const val OP_ENC_FRAME = 0x7E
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
    const val OP_KEY_STATE = 0x2B
    const val OP_GET_AUDIO = 0x2C
    const val OP_SET_AUDIO_DEVICE = 0x2D
    const val OP_SET_AUDIO_VOLUME = 0x2E
    const val OP_GET_NOW_PLAYING = 0x2F
    const val OP_PING = 0x30
    const val OP_GAMEPAD_ENABLE = 0x31
    const val OP_GAMEPAD_STATE = 0x32
    const val OP_GET_CLIPBOARD = 0x33
    const val OP_SET_CLIPBOARD = 0x34
    const val OP_OPEN_URL = 0x35
    const val OP_FILE_BEGIN = 0x36
    const val OP_FILE_CHUNK = 0x37
    const val OP_FILE_FINISH = 0x38
    const val OP_FILE_CANCEL = 0x39

    // Optional server capability bitmask in OP_AUTH_OK byte 8 (backwards-compatible)
    const val CAP_KEY_REPEAT = 0x01
    const val CAP_APP_LAUNCHER = 0x02
    const val CAP_AUDIO_CONTROL = 0x04
    const val CAP_NOW_PLAYING = 0x08
    const val CAP_GAMEPAD_XINPUT = 0x10
    const val CAP_KEY_HOLD = 0x20
    const val CAP_ENCRYPTED = 0x40
    const val CAP_SHARING = 0x80

    const val AUTH_MODE_CONTROL = 0x00
    const val AUTH_MODE_TRANSFER = 0x01

    const val CLIPBOARD_FLAG_PASTE_NOW = 0x01
    const val CLIPBOARD_STATUS_OK = 0
    const val CLIPBOARD_STATUS_EMPTY = 1
    const val CLIPBOARD_STATUS_DISABLED = 2
    const val CLIPBOARD_STATUS_TOO_LARGE = 3
    const val CLIPBOARD_STATUS_ERROR = 4

    const val SHARING_OK = 0
    const val SHARING_ERR_DISABLED = 1
    const val SHARING_ERR_NO_SPACE = 2
    const val SHARING_ERR_PERMISSION = 3
    const val SHARING_ERR_DIR_UNAVAILABLE = 4
    const val SHARING_ERR_INVALID = 5
    const val SHARING_ERR_CANCELLED_BY_PC = 6
    const val SHARING_ERR_CANCELLED_ALL_BY_PC = 7
    const val SHARING_ERR_INTEGRITY = 8
    const val SHARING_ERR_IO = 9
    const val SHARING_ERR_BUSY = 10

    const val MAX_CLIPBOARD_BYTES = 60 * 1024
    const val MAX_URL_BYTES = 2048
    const val FILE_CHUNK_SIZE = 60 * 1024

    // Audio volume mute modes for OP_SET_AUDIO_VOLUME
    const val AUDIO_MUTE_KEEP = 0
    const val AUDIO_MUTE_SET = 1
    const val AUDIO_MUTE_UNSET = 2
    const val AUDIO_MUTE_TOGGLE = 3
    const val AUDIO_VOLUME_KEEP = 255

    // Gamepad status codes for OP_GAMEPAD_STATUS
    const val GAMEPAD_STATUS_INACTIVE = 0
    const val GAMEPAD_STATUS_NATIVE_ACTIVE = 1
    const val GAMEPAD_STATUS_DRIVER_MISSING = 2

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
    const val OP_AUTH_CHALLENGE = 0x85
    const val OP_LED_STATE = 0x90
    const val OP_APP_LIST_CHUNK = 0x91
    const val OP_LAUNCH_RESULT = 0x92
    const val OP_APP_ICON_CHUNK = 0x93
    const val OP_AUDIO_STATE = 0x94
    const val OP_NOW_PLAYING_STATE = 0x95
    const val OP_GAMEPAD_STATUS = 0x96
    const val OP_SHARING_STATE = 0x97
    const val OP_CLIPBOARD_STATE = 0x98
    const val OP_SHARING_RESULT = 0x99
    const val OP_FILE_ACK = 0x9A
    const val OP_PONG = 0xB0

    const val MAX_FRAME_LEN = 4096
    const val MAX_AUTH_FRAME_LEN = 65_535

    data class ClipboardResponse(val status: Int, val text: String)
    data class SharingResult(val status: Int, val message: String) {
        val ok: Boolean get() = status == SHARING_OK
    }
    data class FileAck(val status: Int, val bytesReceived: Long, val message: String) {
        val ok: Boolean get() = status == SHARING_OK
    }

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

    data class PcAudioOutput(
        val id: String,
        val name: String,
        val type: String, // "speakers", "headphones", "hdmi", "bt", "other"
    )

    data class PcAudioState(
        val volume: Int, // 0..100
        val muted: Boolean,
        val activeId: String,
        val devices: List<PcAudioOutput>,
    )

    data class PcNowPlaying(
        val playing: Boolean,
        val title: String,
        val artist: String,
        val source: String,
        val canPrev: Boolean = true,
        val canNext: Boolean = true,
    ) {
        val hasTrack: Boolean get() = title.isNotBlank() || artist.isNotBlank()
    }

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
        require(frameLen <= MAX_AUTH_FRAME_LEN) { "Frame too large: $frameLen" }
        val out = ByteArray(2 + frameLen)
        out[0] = ((frameLen ushr 8) and 0xFF).toByte()
        out[1] = (frameLen and 0xFF).toByte()
        out[2] = (op and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, out, 3, payload.size)
        }
        return out
    }

    fun writeFrame(out: OutputStream, op: Int, payload: ByteArray = EMPTY, flush: Boolean = true) {
        out.write(encodeFrame(op, payload))
        if (flush) out.flush()
    }

    fun readFrame(input: InputStream, maxFrameLen: Int = MAX_AUTH_FRAME_LEN): Frame? {
        // Only a SocketTimeoutException BEFORE byte 0 of the 2-byte length header is a clean
        // idle keepalive trigger. Once byte 0 has been read, any subsequent timeout means the
        // TCP stream stalled mid-frame and must fail closed with IOException to avoid framing desync.
        val b0 = try {
            input.read()
        } catch (_: EOFException) {
            return null
        }
        if (b0 < 0) return null
        val b1 = try {
            input.read()
        } catch (e: java.net.SocketTimeoutException) {
            throw java.io.IOException("Wi-Fi PC stream timed out mid-header", e)
        } catch (_: EOFException) {
            return null
        }
        if (b1 < 0) return null
        val len = ((b0 and 0xFF) shl 8) or (b1 and 0xFF)
        if (len < 1 || len > maxFrameLen) return null
        val body = ByteArray(len)
        val ok = try {
            readExact(input, body, len)
        } catch (e: java.net.SocketTimeoutException) {
            throw java.io.IOException("Wi-Fi PC stream timed out mid-frame ($len bytes)", e)
        }
        if (!ok) return null
        val op = body[0].toInt() and 0xFF
        val payload = if (len > 1) body.copyOfRange(1, len) else EMPTY
        return Frame(op, payload)
    }

    fun encodeFileBegin(batchIndex: Int, batchTotal: Int, fileSize: Long, filename: String): ByteArray {
        val safeIdx = batchIndex.coerceIn(1, 0xFFFF)
        val safeTotal = batchTotal.coerceIn(safeIdx, 0xFFFF)
        val safeSize = fileSize.coerceAtLeast(0L)
        val clampedName = truncateUtf8Bytes(filename, 512)
        val out = ByteArray(14 + clampedName.size)
        out[0] = ((safeIdx ushr 8) and 0xFF).toByte()
        out[1] = (safeIdx and 0xFF).toByte()
        out[2] = ((safeTotal ushr 8) and 0xFF).toByte()
        out[3] = (safeTotal and 0xFF).toByte()
        for (i in 0 until 8) {
            out[4 + i] = ((safeSize ushr ((7 - i) * 8)) and 0xFF).toByte()
        }
        out[12] = ((clampedName.size ushr 8) and 0xFF).toByte()
        out[13] = (clampedName.size and 0xFF).toByte()
        System.arraycopy(clampedName, 0, out, 14, clampedName.size)
        return out
    }

    /** Truncates [text] to at most [maxBytes] UTF-8 bytes without splitting a multi-byte scalar or surrogate pair. */
    internal fun truncateUtf8Bytes(text: String, maxBytes: Int): ByteArray {
        val raw = text.toByteArray(StandardCharsets.UTF_8)
        if (raw.size <= maxBytes) return raw
        var end = maxBytes
        // Back off past UTF-8 continuation bytes (10xxxxxx)
        while (end > 0 && (raw[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return raw.copyOf(end)
    }

    fun parseFileAck(payload: ByteArray): FileAck? {
        if (payload.size < 9) return null
        val status = payload[0].toInt() and 0xFF
        var bytes = 0L
        for (i in 0 until 8) {
            bytes = (bytes shl 8) or (payload[1 + i].toLong() and 0xFFL)
        }
        val msg = if (payload.size > 9) {
            String(payload, 9, payload.size - 9, StandardCharsets.UTF_8)
        } else ""
        return FileAck(status, bytes, msg)
    }

    fun parseClipboardState(payload: ByteArray): ClipboardResponse {
        if (payload.isEmpty()) return ClipboardResponse(CLIPBOARD_STATUS_ERROR, "")
        val status = payload[0].toInt() and 0xFF
        val text = if (payload.size > 1) {
            String(payload, 1, payload.size - 1, StandardCharsets.UTF_8)
        } else ""
        return ClipboardResponse(status, text)
    }

    fun parseSharingResult(payload: ByteArray): SharingResult {
        if (payload.isEmpty()) return SharingResult(SHARING_ERR_IO, "")
        val status = payload[0].toInt() and 0xFF
        val msg = if (payload.size > 1) {
            String(payload, 1, payload.size - 1, StandardCharsets.UTF_8)
        } else ""
        return SharingResult(status, msg)
    }

    /** Returns trimmed `http://` or `https://` URL when [raw] is a single valid web URL. */
    fun extractHttpUrl(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.toByteArray(StandardCharsets.UTF_8).size > MAX_URL_BYTES) return null
        if (s.any { ch ->
                ch.code < 0x21 || ch.code > 0x7E ||
                    ch == '"' || ch == '\\' || ch == '<' || ch == '>' ||
                    ch == '`' || ch == '{' || ch == '}' || ch == '|' || ch == '^'
            }
        ) return null
        val lower = s.lowercase(java.util.Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val after = if (lower.startsWith("https://")) s.substring(8) else s.substring(7)
        val authority = after.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return null
        val first = authority[0]
        if (first == '@' || first == ':' || first == '.') return null
        val host = authority.substringAfterLast('@').substringBefore(':')
        if (host.isEmpty()) return null
        return s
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

    fun keyStatePayload(hidCode: Int, down: Boolean): ByteArray =
        byteArrayOf((hidCode and 0xFF).toByte(), if (down) 1 else 0)

    fun audioDevicePayload(deviceId: String): ByteArray =
        deviceId.trim().take(256).toByteArray(StandardCharsets.UTF_8)

    fun audioVolumePayload(volumePct: Int, muteMode: Int = AUDIO_MUTE_KEEP): ByteArray {
        val v = if (volumePct == AUDIO_VOLUME_KEEP) AUDIO_VOLUME_KEEP else volumePct.coerceIn(0, 100)
        return byteArrayOf((v and 0xFF).toByte(), (muteMode and 0xFF).toByte())
    }

    fun gamepadEnablePayload(enabled: Boolean): ByteArray =
        byteArrayOf(if (enabled) 1 else 0)

    fun encodeGamepadReport(
        buttons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        dst: ByteArray = ByteArray(GAMEPAD_REPORT_LEN),
        offset: Int = 0,
    ): ByteArray {
        val clx = lx.coerceIn(-32768, 32767)
        val cly = ly.coerceIn(-32768, 32767)
        val crx = rx.coerceIn(-32768, 32767)
        val cry = ry.coerceIn(-32768, 32767)
        dst[offset] = ((buttons ushr 8) and 0xFF).toByte()
        dst[offset + 1] = (buttons and 0xFF).toByte()
        dst[offset + 2] = lt.coerceIn(0, 255).toByte()
        dst[offset + 3] = rt.coerceIn(0, 255).toByte()
        dst[offset + 4] = ((clx shr 8) and 0xFF).toByte()
        dst[offset + 5] = (clx and 0xFF).toByte()
        dst[offset + 6] = ((cly shr 8) and 0xFF).toByte()
        dst[offset + 7] = (cly and 0xFF).toByte()
        dst[offset + 8] = ((crx shr 8) and 0xFF).toByte()
        dst[offset + 9] = (crx and 0xFF).toByte()
        dst[offset + 10] = ((cry shr 8) and 0xFF).toByte()
        dst[offset + 11] = (cry and 0xFF).toByte()
        return dst
    }

    /** Encodes a 26-byte UDP gamepad datagram directly into [dst] (zero allocation on hot path). */
    fun encodeUdpGamepad(
        udpKey: ByteArray,
        seq: Int,
        buttons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        dst: ByteArray = ByteArray(UDP_GAMEPAD_PACKET_LEN),
    ): ByteArray {
        require(udpKey.size == 8) { "udpKey must be 8 bytes" }
        require(dst.size >= UDP_GAMEPAD_PACKET_LEN) { "dst must be at least $UDP_GAMEPAD_PACKET_LEN bytes" }
        dst[0] = UDP_GAMEPAD_MAGIC_0
        dst[1] = UDP_GAMEPAD_MAGIC_1
        System.arraycopy(udpKey, 0, dst, 2, 8)
        dst[10] = ((seq ushr 24) and 0xFF).toByte()
        dst[11] = ((seq ushr 16) and 0xFF).toByte()
        dst[12] = ((seq ushr 8) and 0xFF).toByte()
        dst[13] = (seq and 0xFF).toByte()
        encodeGamepadReport(buttons, lt, rt, lx, ly, rx, ry, dst, offset = 14)
        return dst
    }

    fun parseAudioStateJson(raw: String): PcAudioState? {
        if (raw.isBlank()) return null
        return runCatching {
            val obj = org.json.JSONObject(raw)
            val vol = obj.optInt("v", 0).coerceIn(0, 100)
            val muted = obj.optBoolean("m", false)
            val activeId = obj.optString("a", "")
            val arr = obj.optJSONArray("d")
            val devices = ArrayList<PcAudioOutput>(arr?.length() ?: 0)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val d = arr.optJSONObject(i) ?: continue
                    val id = d.optString("i").trim()
                    val name = d.optString("n").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    val type = d.optString("t", "other").trim().ifEmpty { "other" }
                    devices.add(PcAudioOutput(id = id, name = name, type = type))
                }
            }
            PcAudioState(volume = vol, muted = muted, activeId = activeId, devices = devices)
        }.getOrNull()
    }

    fun parseNowPlayingJson(raw: String): PcNowPlaying? {
        if (raw.isBlank()) return null
        return runCatching {
            val obj = org.json.JSONObject(raw)
            PcNowPlaying(
                playing = obj.optBoolean("p", false),
                title = obj.optString("t", "").trim(),
                artist = obj.optString("a", "").trim(),
                source = obj.optString("s", "").trim(),
                canPrev = obj.optBoolean("pv", true),
                canNext = obj.optBoolean("nx", true),
            )
        }.getOrNull()
    }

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
     * Icons are fetched locally from `pc-server` over LAN via [OP_GET_APP_ICON] (never external CDNs).
     */
    fun parseAppListJson(raw: String): List<DeviceApp> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").trim()
                val name = o.optString("n").trim()
                if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
                DeviceApp(id = id, title = name, iconUrl = null)
            }
        }.getOrDefault(emptyList())
    }
}
