package com.nic.lgpower.devices.androidtv

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Minimal Protobuf wire codec and message builders/parsers for the Android TV Remote v2 protocol
 * (pairing on port 6467 and remote control on port 6466).
 */
internal object ShieldProto {

    const val STATUS_OK = 200
    const val ENCODING_HEXADECIMAL = 3
    const val ROLE_INPUT = 1

    const val FEATURE_PING = 1
    const val FEATURE_KEY = 2
    const val FEATURE_IME = 4
    const val FEATURE_VOICE = 8
    const val FEATURE_POWER = 32
    const val FEATURE_VOLUME = 64
    const val FEATURE_APP_LINK = 512
    const val FEATURES_ALL =
        FEATURE_PING or FEATURE_KEY or FEATURE_IME or FEATURE_VOICE or FEATURE_POWER or FEATURE_VOLUME or FEATURE_APP_LINK
    // Same feature set without FEATURE_IME: used for one-shot commands and for NVIDIA Shield
    // when paired with native port-8987 SERVICE_IME so Android TV Remote Service never hijacks
    // the Shield's system keyboard into a sticky "Use the keyboard on your mobile device" state.
    const val FEATURES_NO_IME = FEATURES_ALL and FEATURE_IME.inv()

    const val DIR_START_LONG = 1
    const val DIR_END_LONG = 2
    const val DIR_SHORT = 3

    // Common Android KeyEvent keycodes matching RemoteKeyCode enum
    const val KEYCODE_HOME = 3
    const val KEYCODE_BACK = 4
    const val KEYCODE_0 = 7
    const val KEYCODE_STAR = 17
    const val KEYCODE_POUND = 18
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_DPAD_CENTER = 23
    const val KEYCODE_VOLUME_UP = 24
    const val KEYCODE_VOLUME_DOWN = 25
    const val KEYCODE_POWER = 26
    const val KEYCODE_A = 29
    const val KEYCODE_COMMA = 55
    const val KEYCODE_PERIOD = 56
    const val KEYCODE_SPACE = 62
    const val KEYCODE_ENTER = 66
    const val KEYCODE_DEL = 67
    const val KEYCODE_MINUS = 69
    const val KEYCODE_EQUALS = 70
    const val KEYCODE_LEFT_BRACKET = 71
    const val KEYCODE_RIGHT_BRACKET = 72
    const val KEYCODE_BACKSLASH = 73
    const val KEYCODE_SEMICOLON = 74
    const val KEYCODE_APOSTROPHE = 75
    const val KEYCODE_SLASH = 76
    const val KEYCODE_AT = 77
    const val KEYCODE_PLUS = 81
    const val KEYCODE_MENU = 82
    const val KEYCODE_SEARCH = 84
    const val KEYCODE_MEDIA_PLAY_PAUSE = 85
    const val KEYCODE_MEDIA_STOP = 86
    const val KEYCODE_MEDIA_REWIND = 89
    const val KEYCODE_MEDIA_FAST_FORWARD = 90
    const val KEYCODE_MOVE_END = 123
    const val KEYCODE_MEDIA_PLAY = 126
    const val KEYCODE_MEDIA_PAUSE = 127
    const val KEYCODE_VOLUME_MUTE = 164
    const val KEYCODE_INFO = 165
    const val KEYCODE_CHANNEL_UP = 166
    const val KEYCODE_CHANNEL_DOWN = 167
    const val KEYCODE_TV = 170
    const val KEYCODE_GUIDE = 172
    const val KEYCODE_CAPTIONS = 175
    const val KEYCODE_SETTINGS = 176
    const val KEYCODE_TV_INPUT = 178
    const val KEYCODE_TV_INPUT_HDMI_1 = 243
    const val KEYCODE_TV_INPUT_HDMI_2 = 244
    const val KEYCODE_TV_INPUT_HDMI_3 = 245
    const val KEYCODE_TV_INPUT_HDMI_4 = 246
    const val KEYCODE_PROG_RED = 183
    const val KEYCODE_PROG_GREEN = 184
    const val KEYCODE_PROG_YELLOW = 185
    const val KEYCODE_PROG_BLUE = 186
    const val KEYCODE_ASSIST = 219

    fun keyCodeForChar(c: Char): Int? = when (c) {
        in 'a'..'z' -> KEYCODE_A + (c - 'a')
        in 'A'..'Z' -> KEYCODE_A + (c - 'A')
        in '0'..'9' -> KEYCODE_0 + (c - '0')
        ' ' -> KEYCODE_SPACE
        '\n', '\r' -> KEYCODE_ENTER
        ',' -> KEYCODE_COMMA
        '.' -> KEYCODE_PERIOD
        '-' -> KEYCODE_MINUS
        '=' -> KEYCODE_EQUALS
        '[' -> KEYCODE_LEFT_BRACKET
        ']' -> KEYCODE_RIGHT_BRACKET
        '\\' -> KEYCODE_BACKSLASH
        ';' -> KEYCODE_SEMICOLON
        '\'' -> KEYCODE_APOSTROPHE
        '/' -> KEYCODE_SLASH
        '@' -> KEYCODE_AT
        '+' -> KEYCODE_PLUS
        '*' -> KEYCODE_STAR
        '#' -> KEYCODE_POUND
        else -> null
    }

    /**
     * Translates port-6466 (`virtual-remote`) keycodes when Kodi is the foreground Android TV app.
     *
     * Google's Android TV Remote Service (`virtual-remote`, VID:PID 18D1:0100) advertises
     * `SOURCE_GAMEPAD`, so Kodi's built-in `virtual-remote_23b.xml` joystick map intercepts:
     * - `KEYCODE_DPAD_CENTER` (23) -> Gamepad `<a>` (`Pause` instead of `OSD` in FullscreenVideo)
     * - `KEYCODE_BACK` (4)         -> Gamepad `<b>` (`Stop` instead of `Fullscreen` / Back)
     *
     * Substituting `KEYCODE_ENTER` (66) and `KEYCODE_DEL` (67, `<backspace>`) bypasses
     * `virtual-remote_23b.xml` completely and hits Kodi's native `keyboard.xml` bindings
     * (`Select`/`ContextMenu`, `OSD`/`PlayPause`, `Back`, `Fullscreen`/`Stop`) while keeping all
     * traffic on port 6466 so NVIDIA Shield never switches `default_input_method` to `BeyonderIME`.
     */
    fun isKodiPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return false
        return pkg.contains("kodi", ignoreCase = true) || pkg.startsWith("org.xbmc.", ignoreCase = true)
    }

    fun translateKeyCodeForForegroundApp(
        keyCode: Int,
        currentApp: String?,
        imeFieldActive: Boolean = false,
    ): Int {
        if (!isKodiPackage(currentApp)) return keyCode
        return when (keyCode) {
            KEYCODE_DPAD_CENTER -> KEYCODE_ENTER
            KEYCODE_BACK -> if (imeFieldActive) KEYCODE_BACK else KEYCODE_DEL
            else -> keyCode
        }
    }

    // ── Framing ───────────────────────────────────────────────────────────────

    fun writeFrame(out: OutputStream, payload: ByteArray) {
        val header = encodeVarint(payload.size.toLong())
        out.write(header)
        out.write(payload)
        out.flush()
    }

    fun readFrame(input: InputStream): ByteArray {
        val len = readRawVarint(input)
        if (len < 0 || len > 1_048_576) throw IllegalStateException("Invalid frame length: $len")
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) throw EOFException("Stream closed while reading frame")
            off += n
        }
        return buf
    }

    private fun readRawVarint(input: InputStream): Int {
        var shift = 0
        var result = 0
        while (shift < 32) {
            val b = input.read()
            if (b < 0) throw EOFException("Stream closed")
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IllegalStateException("Malformed varint")
    }

    // ── Wire primitives ───────────────────────────────────────────────────────

    class Writer {
        private val out = ByteArrayOutputStream()

        fun varint(field: Int, value: Long) {
            writeVarint(((field shl 3) or 0).toLong())
            writeVarint(value)
        }

        fun int32(field: Int, value: Int) = varint(field, value.toLong())

        fun bool(field: Int, value: Boolean) = varint(field, if (value) 1L else 0L)

        fun bytes(field: Int, value: ByteArray) {
            writeVarint(((field shl 3) or 2).toLong())
            writeVarint(value.size.toLong())
            out.write(value)
        }

        fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

        fun msg(field: Int, build: Writer.() -> Unit) {
            val nested = Writer().apply(build).toByteArray()
            bytes(field, nested)
        }

        private fun writeVarint(v0: Long) {
            var v = v0
            while ((v and 0x7FL.inv()) != 0L) {
                out.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
            out.write((v and 0x7FL).toInt())
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun encodeVarint(v0: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = v0
        while ((v and 0x7FL.inv()) != 0L) {
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7FL).toInt())
        return out.toByteArray()
    }

    data class Field(val number: Int, val wireType: Int, val varint: Long = 0L, val bytes: ByteArray = ByteArray(0))

    fun parseFields(data: ByteArray): List<Field> {
        val fields = ArrayList<Field>()
        var pos = 0
        fun nextVarint(): Long {
            var shift = 0
            var res = 0L
            while (pos < data.size && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                res = res or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return res
                shift += 7
            }
            throw IllegalStateException("Truncated varint")
        }
        while (pos < data.size) {
            val tag = nextVarint().toInt()
            val number = tag ushr 3
            val wireType = tag and 0x07
            when (wireType) {
                0 -> fields.add(Field(number, wireType, varint = nextVarint()))
                1 -> { pos += 8; fields.add(Field(number, wireType)) }
                2 -> {
                    val len = nextVarint().toInt().coerceAtLeast(0)
                    val end = (pos + len).coerceAtMost(data.size)
                    fields.add(Field(number, wireType, bytes = data.copyOfRange(pos, end)))
                    pos = end
                }
                5 -> { pos += 4; fields.add(Field(number, wireType)) }
                else -> return fields
            }
        }
        return fields
    }

    private fun List<Field>.int(field: Int): Int? = firstOrNull { it.number == field && it.wireType == 0 }?.varint?.toInt()
    private fun List<Field>.bytes(field: Int): ByteArray? = firstOrNull { it.number == field && it.wireType == 2 }?.bytes
    private fun List<Field>.has(field: Int): Boolean = any { it.number == field }

    // ── Pairing messages (port 6467) ──────────────────────────────────────────

    fun pairingRequest(serviceName: String = "tvpower", clientName: String): ByteArray = Writer().apply {
        int32(1, 2)
        int32(2, STATUS_OK)
        msg(10) {
            string(1, serviceName)
            string(2, clientName)
        }
    }.toByteArray()

    fun pairingOption(): ByteArray = Writer().apply {
        int32(1, 2)
        int32(2, STATUS_OK)
        msg(20) {
            msg(1) { // input_encodings
                int32(1, ENCODING_HEXADECIMAL)
                int32(2, 6)
            }
            int32(3, ROLE_INPUT)
        }
    }.toByteArray()

    fun pairingConfiguration(): ByteArray = Writer().apply {
        int32(1, 2)
        int32(2, STATUS_OK)
        msg(30) {
            msg(1) {
                int32(1, ENCODING_HEXADECIMAL)
                int32(2, 6)
            }
            int32(2, ROLE_INPUT)
        }
    }.toByteArray()

    fun pairingSecret(secretBytes: ByteArray): ByteArray = Writer().apply {
        int32(1, 2)
        int32(2, STATUS_OK)
        msg(40) {
            bytes(1, secretBytes)
        }
    }.toByteArray()

    data class ParsedPairing(
        val status: Int,
        val isRequestAck: Boolean,
        val isOption: Boolean,
        val isConfigAck: Boolean,
        val isSecretAck: Boolean,
    )

    fun parsePairing(payload: ByteArray): ParsedPairing {
        val f = parseFields(payload)
        return ParsedPairing(
            status = f.int(2) ?: 0,
            isRequestAck = f.has(11),
            isOption = f.has(20),
            isConfigAck = f.has(31),
            isSecretAck = f.has(41),
        )
    }

    /**
     * Computes the Polo / Android TV Remote v2 SHA-256 pairing secret and verifies the 1-byte
     * typo check against the first two hex chars of [pinHex]. Returns null if [pinHex] isn't
     * 6 valid hex digits or fails the check byte.
     */
    fun computePairingSecret(
        clientModulus: ByteArray,
        clientExponent: ByteArray,
        serverModulus: ByteArray,
        serverExponent: ByteArray,
        pinHex: String,
    ): ByteArray? {
        val clean = pinHex.trim()
        if (clean.length != 6) return null
        val codeBytes = runCatching {
            ByteArray(3) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }.getOrNull() ?: return null

        val md = MessageDigest.getInstance("SHA-256")
        md.update(clientModulus)
        md.update(clientExponent)
        md.update(serverModulus)
        md.update(serverExponent)
        md.update(codeBytes, 1, 2) // last 2 bytes (4 hex chars)
        val digest = md.digest()
        if (digest[0] != codeBytes[0]) return null
        return digest
    }

    // ── Remote control messages (port 6466) ───────────────────────────────────

    fun remoteConfigure(
        model: String,
        vendor: String,
        packageName: String,
        appVersion: String,
        features: Int = FEATURES_ALL,
    ): ByteArray = Writer().apply {
        msg(1) {
            int32(1, features)
            msg(2) {
                string(1, model)
                string(2, vendor)
                int32(3, 1)
                string(4, "1")
                string(5, packageName)
                string(6, appVersion)
            }
        }
    }.toByteArray()

    fun remoteSetActive(active: Int = FEATURES_ALL): ByteArray = Writer().apply {
        msg(2) {
            int32(1, active)
        }
    }.toByteArray()

    fun remotePingResponse(val1: Int): ByteArray = Writer().apply {
        msg(9) {
            int32(1, val1)
        }
    }.toByteArray()

    fun remoteKeyInject(keyCode: Int, direction: Int = DIR_SHORT): ByteArray = Writer().apply {
        msg(10) {
            int32(1, keyCode)
            int32(2, direction)
        }
    }.toByteArray()

    fun remoteAppLinkLaunch(appLink: String): ByteArray = Writer().apply {
        msg(90) {
            string(1, appLink)
        }
    }.toByteArray()

    fun remoteVoiceBegin(sessionId: Int): ByteArray = Writer().apply {
        msg(30) {
            int32(1, sessionId)
        }
    }.toByteArray()

    /**
     * Field 31 of `RemoteMessage` is raw `bytes` (not a nested submessage): wrapping it in a
     * submessage with `session_id` prepends 5 odd bytes to the PCM stream, misaligning every
     * 16-bit sample into static! Default `AtvRemote` voice format is 8 kHz, 16-bit PCM, mono.
     */
    fun remoteVoicePayload(@Suppress("UNUSED_PARAMETER") sessionId: Int, samples: ByteArray): ByteArray = Writer().apply {
        bytes(31, samples)
    }.toByteArray()

    fun remoteVoiceEnd(sessionId: Int): ByteArray = Writer().apply {
        msg(32) {
            int32(1, sessionId)
        }
    }.toByteArray()

    fun remoteImeBatchEdit(
        imeCounter: Int,
        fieldCounter: Int,
        start: Int,
        end: Int,
        value: String,
        insertOp: Int = 1,
    ): ByteArray = Writer().apply {
        msg(21) {
            if (imeCounter != 0) int32(1, imeCounter)
            if (fieldCounter != 0) int32(2, fieldCounter)
            msg(3) {
                if (insertOp != 0) int32(1, insertOp)
                msg(2) {
                    if (start != 0) int32(1, start)
                    if (end != 0) int32(2, end)
                    if (value.isNotEmpty()) string(3, value)
                }
            }
        }
    }.toByteArray()

    sealed class IncomingRemote {
        data class Configure(val features: Int) : IncomingRemote()
        data object SetActive : IncomingRemote()
        data class PingRequest(val val1: Int) : IncomingRemote()
        data class Start(val started: Boolean) : IncomingRemote()
        data class VolumeLevel(val max: Int, val level: Int, val muted: Boolean) : IncomingRemote()
        data class ImeKeyInject(
            val imeCounter: Int?,
            val currentApp: String,
            val fieldCounter: Int?,
            val value: String,
            val start: Int,
            val end: Int,
            val hasStatus: Boolean = true,
        ) : IncomingRemote()
        data class ImeBatchEdit(val imeCounter: Int?, val fieldCounter: Int?) : IncomingRemote()
        data class ImeState(
            val fieldCounter: Int,
            val value: String,
            val start: Int,
            val end: Int,
            val imeCounter: Int? = null,
        ) : IncomingRemote()
        data class VoiceBegin(val sessionId: Int, val packageName: String) : IncomingRemote()
        data class VoiceEnd(val sessionId: Int) : IncomingRemote()
        data class Error(val value: Boolean) : IncomingRemote()
        data object Other : IncomingRemote()
    }

    fun parseRemote(payload: ByteArray): IncomingRemote {
        val f = parseFields(payload)
        return when {
            f.has(1) -> {
                val inner = parseFields(f.bytes(1) ?: ByteArray(0))
                IncomingRemote.Configure(inner.int(1) ?: FEATURES_ALL)
            }
            f.has(2) -> IncomingRemote.SetActive
            f.has(8) -> {
                val inner = parseFields(f.bytes(8) ?: ByteArray(0))
                IncomingRemote.PingRequest(inner.int(1) ?: 0)
            }
            f.has(40) -> {
                val inner = parseFields(f.bytes(40) ?: ByteArray(0))
                IncomingRemote.Start((inner.int(1) ?: 0) != 0)
            }
            f.has(50) -> {
                val inner = parseFields(f.bytes(50) ?: ByteArray(0))
                IncomingRemote.VolumeLevel(
                    max = inner.int(6) ?: 0,
                    level = inner.int(7) ?: 0,
                    muted = (inner.int(8) ?: 0) != 0,
                )
            }
            f.has(20) -> {
                val outer = parseFields(f.bytes(20) ?: ByteArray(0))
                val appInfo = outer.bytes(1)?.let { parseFields(it) }
                val status = outer.bytes(2)?.let { parseFields(it) }
                val value = status?.bytes(2)?.toString(Charsets.UTF_8) ?: ""
                IncomingRemote.ImeKeyInject(
                    imeCounter = appInfo?.int(1),
                    currentApp = appInfo?.bytes(12)?.toString(Charsets.UTF_8) ?: "",
                    fieldCounter = status?.int(1),
                    value = value,
                    start = status?.int(3) ?: value.length,
                    end = status?.int(4) ?: value.length,
                    hasStatus = status != null,
                )
            }
            f.has(21) -> {
                val inner = parseFields(f.bytes(21) ?: ByteArray(0))
                IncomingRemote.ImeBatchEdit(
                    imeCounter = inner.int(1),
                    fieldCounter = inner.int(2),
                )
            }
            f.has(22) -> {
                val outer = parseFields(f.bytes(22) ?: ByteArray(0))
                // Only extract ime_counter when field 1 is a length-delimited RemoteAppInfo
                // submessage (wire type 2). NVIDIA Shield sends a varint flag `08 01` (wire type 0)
                // in field 1 of RemoteImeShowRequest; reading that varint as ime_counter overwrote
                // the real counter (e.g. 9, 13, 21) with 1 and caused Shield to drop all subsequent
                // RemoteImeBatchEdit packets!
                val imeCounter = outer.bytes(1)?.let { parseFields(it).int(1) }
                val statusBytes = outer.bytes(2)
                if (statusBytes != null) {
                    parseImeStatus(parseFields(statusBytes), imeCounter = imeCounter)
                } else {
                    // RemoteImeShowRequest with empty/default proto3 RemoteTextFieldStatus is
                    // still an active show request for an empty text field (never a hide event).
                    IncomingRemote.ImeState(
                        fieldCounter = 0,
                        value = "",
                        start = 0,
                        end = 0,
                        imeCounter = imeCounter,
                    )
                }
            }
            f.has(30) -> {
                val inner = parseFields(f.bytes(30) ?: ByteArray(0))
                IncomingRemote.VoiceBegin(
                    sessionId = inner.int(1) ?: 0,
                    packageName = inner.bytes(2)?.toString(Charsets.UTF_8) ?: "",
                )
            }
            f.has(31) -> {
                // Server -> Client uses field 31 for RemoteVoiceEnd (e.g. when Google Assistant
                // closes the audio pipe after FINAL_RESULT); Client -> Server uses field 31 for
                // raw PCM bytes and field 32 for RemoteVoiceEnd.
                val inner = parseFields(f.bytes(31) ?: ByteArray(0))
                IncomingRemote.VoiceEnd(sessionId = inner.int(1) ?: 0)
            }
            f.has(32) -> {
                val inner = parseFields(f.bytes(32) ?: ByteArray(0))
                IncomingRemote.VoiceEnd(sessionId = inner.int(1) ?: 0)
            }
            f.has(3) -> {
                val inner = parseFields(f.bytes(3) ?: ByteArray(0))
                IncomingRemote.Error((inner.int(1) ?: 0) != 0)
            }
            else -> IncomingRemote.Other
        }
    }

    private fun parseImeStatus(status: List<Field>, imeCounter: Int? = null): IncomingRemote.ImeState {
        val valBytes = status.bytes(2)
        val value = valBytes?.toString(Charsets.UTF_8) ?: ""
        return IncomingRemote.ImeState(
            fieldCounter = status.int(1) ?: 0,
            value = value,
            start = status.int(3) ?: value.length,
            end = status.int(4) ?: value.length,
            imeCounter = imeCounter,
        )
    }
}
