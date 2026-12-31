package com.nic.lgpower.devices.androidtv

import com.nic.lgpower.core.DeviceApp
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Protobuf wire codec for NVIDIA Shield TV's native virtual mouse/trackpad service
 * (`_nv_shield_remote._tcp`, default TLS port 8987).
 *
 * Unlike port 6466 (which prefixes frames with a varint length), this service writes
 * raw top-level `Envelope` protobuf fields (`service = 1`, `body = 2`) directly onto
 * the TLS stream.
 */
internal object ShieldMouseProto {

    const val DEFAULT_PORT = 8987
    const val SERVICE_TYPE = "_nv_shield_remote._tcp."

    // Envelope services
    const val SERVICE_HANDSHAKE = 1
    const val SERVICE_AUTH = 10
    const val SERVICE_VIRTUAL_INPUT = 1001
    const val SERVICE_IME = 1004
    const val SERVICE_APP = 1009

    const val CAPABILITIES_ALL = 0x13ffb

    // Native Shield IME commands (SERVICE_IME = 1004, wire tag 08 ec 07)
    const val IME_CMD_COMMIT_TEXT = 1
    const val IME_CMD_ACK = 3
    const val IME_CMD_QUERY_STATE = 6
    const val IME_CMD_STATE = 7
    const val IME_CMD_SET_TEXT = 8

    // Auth commands
    const val AUTH_ACCESS = 1000
    const val AUTH_REQUEST_PIN = 1101
    const val AUTH_PIN_CHALLENGE = 1103
    const val AUTH_SUBMIT_PIN = 1105
    const val AUTH_PAIR_RESULT = 2101

    const val ACCESS_GRANTED = 1000
    const val PAIR_OK = 1

    // App DB / launch commands (SERVICE_APP = 1009)
    const val APP_CMD_LIST = 0
    const val APP_RESPONSE_DB = 1
    const val APP_CMD_START = 2
    const val APP_RESPONSE_START = 3

    // Mouse / key virtual input constants (SERVICE_VIRTUAL_INPUT = 1001)
    const val ACCESSORY_REMOTE = 1
    const val ACCESSORY_MOUSE = 2
    const val MOUSE_SET_RANGE = 12
    const val MOUSE_COMMAND = 20

    const val INPUT_SUBMIT = 1
    const val INPUT_KEY = 10
    const val INPUT_BUTTON = 10
    const val INPUT_RELATIVE = 20
    const val INPUT_WHEEL = 22

    const val KEY_EVDEV_BACKSPACE = 14
    const val KEY_EVDEV_ENTER = 28
    const val KEY_EVDEV_UP = 103
    const val KEY_EVDEV_LEFT = 105
    const val KEY_EVDEV_RIGHT = 106
    const val KEY_EVDEV_DOWN = 108
    const val KEY_EVDEV_MENU = 139
    const val KEY_EVDEV_BACK = 158
    const val KEY_EVDEV_REWIND = 168
    const val KEY_EVDEV_HOME = 172
    const val KEY_EVDEV_FAST_FORWARD = 208
    const val KEY_EVDEV_PLAY_PAUSE = 315
    const val KEY_EVDEV_SELECT = 353

    fun evdevForAndroidKeyCode(keyCode: Int): Int? = when (keyCode) {
        ShieldProto.KEYCODE_DPAD_UP -> KEY_EVDEV_UP
        ShieldProto.KEYCODE_DPAD_DOWN -> KEY_EVDEV_DOWN
        ShieldProto.KEYCODE_DPAD_LEFT -> KEY_EVDEV_LEFT
        ShieldProto.KEYCODE_DPAD_RIGHT -> KEY_EVDEV_RIGHT
        ShieldProto.KEYCODE_DPAD_CENTER -> KEY_EVDEV_SELECT
        ShieldProto.KEYCODE_HOME -> KEY_EVDEV_HOME
        ShieldProto.KEYCODE_BACK -> KEY_EVDEV_BACK
        ShieldProto.KEYCODE_MENU -> KEY_EVDEV_MENU
        ShieldProto.KEYCODE_MEDIA_PLAY_PAUSE -> KEY_EVDEV_PLAY_PAUSE
        ShieldProto.KEYCODE_MEDIA_REWIND -> KEY_EVDEV_REWIND
        ShieldProto.KEYCODE_MEDIA_FAST_FORWARD -> KEY_EVDEV_FAST_FORWARD
        else -> null
    }

    const val BTN_LEFT = 272
    const val BTN_RIGHT = 273
    const val BTN_MIDDLE = 274

    const val STATE_DOWN = 1
    const val STATE_UP = 2

    private fun writeVarint(out: ByteArrayOutputStream, v0: Long) {
        var v = v0
        while ((v and 0x7FL.inv()) != 0L) {
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7FL).toInt())
    }

    private fun readVarint(inp: InputStream): Long {
        var value = 0L
        for (shift in 0 until 64 step 7) {
            val b = inp.read()
            if (b < 0) throw EOFException("Shield mouse stream closed")
            value = value or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return value
        }
        throw IllegalStateException("Invalid Shield mouse header varint")
    }

    private fun readExact(inp: InputStream, size: Int): ByteArray {
        val buf = ByteArray(size)
        var off = 0
        while (off < size) {
            val n = inp.read(buf, off, size - off)
            if (n < 0) throw EOFException("Shield mouse stream truncated")
            off += n
        }
        return buf
    }

    private fun skipExact(inp: InputStream, size: Int) {
        val scratch = ByteArray(minOf(size, 4096))
        var remaining = size
        while (remaining > 0) {
            val n = inp.read(scratch, 0, minOf(remaining, scratch.size))
            if (n < 0) throw EOFException("Shield mouse stream truncated")
            remaining -= n
        }
    }

    private class Writer {
        private val out = ByteArrayOutputStream()

        fun uint32(field: Int, value: Int) {
            if (value == 0) return
            uint32Always(field, value)
        }

        fun uint32Always(field: Int, value: Int) {
            writeVarint(out, ((field shl 3) or 0).toLong())
            writeVarint(out, value.toLong() and 0xFFFFFFFFL)
        }

        fun bytes(field: Int, value: ByteArray) {
            if (value.isEmpty()) return
            bytesAlways(field, value)
        }

        fun bytesAlways(field: Int, value: ByteArray) {
            writeVarint(out, ((field shl 3) or 2).toLong())
            writeVarint(out, value.size.toLong())
            out.write(value)
        }

        fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

        fun packedSint32(field: Int, values: IntArray) {
            if (values.isEmpty()) return
            val packed = ByteArrayOutputStream()
            for (v in values) {
                val zz = ((v.toLong() shl 1) xor (v.toLong() shr 31)) and 0xFFFFFFFFL
                writeVarint(packed, zz)
            }
            bytes(field, packed.toByteArray())
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    fun packet(service: Int, body: ByteArray): ByteArray = Writer().apply {
        uint32(1, service)
        bytes(2, body)
    }.toByteArray()

    fun writePacket(out: OutputStream, data: ByteArray) {
        out.write(data)
        out.flush()
    }

    fun readPacket(inp: InputStream, deadlineMs: Long = 0L): Pair<Int, ByteArray> {
        var service: Int? = null
        var skippedFields = 0
        while (true) {
            if (deadlineMs > 0L && System.currentTimeMillis() >= deadlineMs) {
                throw IllegalStateException("Timed out waiting for Shield packet")
            }
            val tagL = readVarint(inp)
            if (tagL < 0L || tagL > Int.MAX_VALUE.toLong()) {
                throw IllegalStateException("Unrecognized Shield framing tag: $tagL")
            }
            when (val tag = tagL.toInt()) {
                8 -> {
                    val svcL = readVarint(inp)
                    if (svcL < 0L || svcL > Int.MAX_VALUE.toLong()) {
                        throw IllegalStateException("Invalid Shield service id: $svcL")
                    }
                    service = svcL.toInt()
                    // Reset per-envelope unknown-field counter so consecutive bodyless keepalive
                    // frames (`08 00 28 <timestamp>`) never trip the malformed-stream guard.
                    skippedFields = 0
                }
                18 -> {
                    val s = service ?: throw IllegalStateException("Missing Shield service header")
                    val sizeL = readVarint(inp)
                    if (sizeL < 0L || sizeL > 2L * 1024L * 1024L) {
                        throw IllegalStateException("Shield message too large: $sizeL")
                    }
                    return s to readExact(inp, sizeL.toInt())
                }
                else -> {
                    if (++skippedFields > 64) {
                        throw IllegalStateException("Too many unknown Shield protobuf fields")
                    }
                    when (tag and 0x07) {
                        0 -> readVarint(inp)
                        1 -> skipExact(inp, 8)
                        2 -> {
                            val sizeL = readVarint(inp)
                            if (sizeL < 0L || sizeL > 2L * 1024L * 1024L) {
                                throw IllegalStateException("Shield field too large: $sizeL")
                            }
                            skipExact(inp, sizeL.toInt())
                        }
                        5 -> skipExact(inp, 4)
                        else -> throw IllegalStateException("Unrecognized Shield framing tag: $tag")
                    }
                }
            }
        }
    }

    fun helloPacket(
        name: String = "TV Power",
        capabilities: Int = CAPABILITIES_ALL,
        command: Int = 1,
    ): ByteArray {
        val body = Writer().apply {
            uint32(1, command)
            string(2, name)
            uint32(3, 1) // os
            if (capabilities > 0) uint32(5, capabilities) else uint32Always(5, 0)
        }.toByteArray()
        return packet(SERVICE_HANDSHAKE, body)
    }

    /** Sends a bare command ID on [service] (used by Developer Test Lab protocol probes). */
    fun simpleServiceCommandPacket(service: Int, command: Int): ByteArray {
        val body = Writer().apply {
            uint32Always(1, command)
        }.toByteArray()
        return packet(service, body)
    }

    /**
     * Exact keepalive packet sent periodically by the Shield TV protocol (080028fae0a6c0d130)
     * so the server keeps the port 8987 TLS session alive across idle gaps.
     */
    fun keepAlivePacket(): ByteArray = byteArrayOf(
        0x08, 0x00, 0x28,
        0xFA.toByte(), 0xE0.toByte(), 0xA6.toByte(),
        0xC0.toByte(), 0xD1.toByte(), 0x30
    )

    fun requestPinPacket(): ByteArray {
        val body = Writer().apply {
            uint32(1, AUTH_REQUEST_PIN)
        }.toByteArray()
        return packet(SERVICE_AUTH, body)
    }

    fun submitPinPacket(code: String, device: String): ByteArray {
        val pinBytes = Writer().apply {
            string(1, code)
            string(2, device)
        }.toByteArray()
        val body = Writer().apply {
            uint32(1, AUTH_SUBMIT_PIN)
            bytes(2, pinBytes)
        }.toByteArray()
        return packet(SERVICE_AUTH, body)
    }

    fun listAppsPacket(): ByteArray {
        val body = Writer().apply {
            uint32Always(1, APP_CMD_LIST)
        }.toByteArray()
        return packet(SERVICE_APP, body)
    }

    fun startAppPacket(packageName: String): ByteArray {
        val inner = Writer().apply {
            string(1, packageName)
        }.toByteArray()
        val body = Writer().apply {
            uint32(1, APP_CMD_START)
            bytes(2, inner)
        }.toByteArray()
        return packet(SERVICE_APP, body)
    }

    fun keyPacket(evdevCode: Int, state: Int): ByteArray {
        val body = Writer().apply {
            uint32(1, MOUSE_COMMAND)
            uint32(2, ACCESSORY_REMOTE)
            uint32(4, INPUT_KEY)
            uint32(5, state)
            packedSint32(6, intArrayOf(evdevCode))
        }.toByteArray()
        return packet(SERVICE_VIRTUAL_INPUT, body)
    }

    fun mousePacket(
        inputType: Int,
        vararg values: Int,
        state: Int = 0,
        request: Int = MOUSE_COMMAND,
    ): ByteArray {
        val body = Writer().apply {
            uint32(1, request)
            uint32(2, ACCESSORY_MOUSE)
            uint32(4, inputType)
            uint32(5, state)
            packedSint32(6, values)
        }.toByteArray()
        return packet(SERVICE_VIRTUAL_INPUT, body)
    }

    fun submitKeyPacket(): ByteArray {
        val body = Writer().apply {
            uint32(1, MOUSE_COMMAND)
            uint32(2, ACCESSORY_REMOTE)
            uint32(4, INPUT_SUBMIT)
            packedSint32(6, intArrayOf(KEY_EVDEV_ENTER))
        }.toByteArray()
        return packet(SERVICE_VIRTUAL_INPUT, body)
    }

    /** Commits [text] at the current cursor via NVIDIA Shield's native SERVICE_IME (1004). */
    fun imeCommitTextPacket(text: String, newCursorPos: Int = 1): ByteArray {
        val body = Writer().apply {
            uint32(1, IME_CMD_COMMIT_TEXT)
            string(2, text)
            uint32(3, newCursorPos)
        }.toByteArray()
        return packet(SERVICE_IME, body)
    }

    /** Sets the full text buffer and selection `[selStart, selEnd]` via SERVICE_IME (1004). */
    fun imeSetTextPacket(
        text: String,
        selStart: Int = text.length,
        selEnd: Int = text.length,
    ): ByteArray {
        val body = Writer().apply {
            uint32(1, IME_CMD_SET_TEXT)
            bytesAlways(2, text.toByteArray(Charsets.UTF_8))
            packedSint32(6, intArrayOf(selStart, selEnd))
        }.toByteArray()
        return packet(SERVICE_IME, body)
    }

    /** Queries current IME / active-app state from Shield over SERVICE_IME (1004). */
    fun imeQueryStatePacket(): ByteArray {
        val body = Writer().apply {
            uint32(1, IME_CMD_QUERY_STATE)
        }.toByteArray()
        return packet(SERVICE_IME, body)
    }

    sealed class ImeEvent {
        data class Show(val text: String, val packageName: String = "") : ImeEvent()
        data class TextUpdate(val text: String) : ImeEvent()
        data class Inactive(val packageName: String = "") : ImeEvent()
        data object Ack : ImeEvent()
        data class Other(val command: Int) : ImeEvent()
    }

    fun parseImeMessage(body: ByteArray): ImeEvent {
        val f = ShieldProto.parseFields(body)
        val cmd = f.firstOrNull { it.number == 1 && it.wireType == 0 }?.varint?.toInt()
            ?: return ImeEvent.Other(0)
        val bodyText = f.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes
            ?.toString(Charsets.UTF_8)
        val hasSelection = f.any { it.number == 6 && it.wireType == 2 }
        val editorBytes = f.firstOrNull { it.number == 4 && it.wireType == 2 }?.bytes
        val editorFields = editorBytes?.let { ShieldProto.parseFields(it) }.orEmpty()
        val pkgName = editorFields.firstOrNull { it.number == 8 && it.wireType == 2 }?.bytes
            ?.toString(Charsets.UTF_8).orEmpty()
        // When no textbox is focused (e.g. Home screen), Shield's SERVICE_IME cmd=7 EditorInfo
        // carries only locale (field 4) and packageName (field 8). When a textbox IS focused,
        // EditorInfo includes inputType/imeOptions/hint/fieldId (fields 1,2,3,5,6,7) or body
        // includes text/selection (fields 2 or 6).
        val editorHasActiveInput = editorFields.any { ef ->
            ef.number != 4 && ef.number != 8 && (
                (ef.wireType == 0 && ef.varint != 0L) ||
                    (ef.wireType == 2 && ef.bytes.isNotEmpty())
                )
        }
        return when (cmd) {
            IME_CMD_ACK -> ImeEvent.Ack
            IME_CMD_STATE -> {
                if (editorHasActiveInput || bodyText != null || hasSelection) {
                    ImeEvent.Show(text = bodyText.orEmpty(), packageName = pkgName)
                } else {
                    ImeEvent.Inactive(packageName = pkgName)
                }
            }
            IME_CMD_SET_TEXT -> ImeEvent.TextUpdate(text = bodyText.orEmpty())
            else -> when {
                editorHasActiveInput || bodyText != null || hasSelection ->
                    ImeEvent.Show(text = bodyText.orEmpty(), packageName = pkgName)
                cmd == 4 || cmd == 5 -> ImeEvent.Inactive(packageName = pkgName)
                else -> ImeEvent.Other(cmd)
            }
        }
    }

    data class AuthMsg(val command: Int, val detail: ByteArray)
    data class PairResultMsg(val result: Int, val keyDer: ByteArray, val certDer: ByteArray)

    sealed class AppResponse {
        data class AppList(val apps: List<DeviceApp>) : AppResponse()
        data class StartResult(val success: Boolean) : AppResponse()
        data object Other : AppResponse()
    }

    fun parseAuth(body: ByteArray): AuthMsg {
        val f = ShieldProto.parseFields(body)
        val cmd = f.firstOrNull { it.number == 1 && it.wireType == 0 }?.varint?.toInt() ?: 0
        val detail = f.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes ?: ByteArray(0)
        return AuthMsg(cmd, detail)
    }

    fun parseAccessLevel(detail: ByteArray): Int {
        val f = ShieldProto.parseFields(detail)
        return f.firstOrNull { it.number == 1 && it.wireType == 0 }?.varint?.toInt() ?: 0
    }

    fun parsePairResult(detail: ByteArray): PairResultMsg {
        val f = ShieldProto.parseFields(detail)
        val result = f.firstOrNull { it.number == 1 && it.wireType == 0 }?.varint?.toInt() ?: 0
        val key = f.firstOrNull { it.number == 3 && it.wireType == 2 }?.bytes ?: ByteArray(0)
        val cert = f.firstOrNull { it.number == 4 && it.wireType == 2 }?.bytes ?: ByteArray(0)
        return PairResultMsg(result, key, cert)
    }

    fun parseAppResponse(body: ByteArray): AppResponse {
        val f = ShieldProto.parseFields(body)
        val cmd = f.firstOrNull { it.number == 1 && it.wireType == 0 }?.varint?.toInt() ?: return AppResponse.Other
        return when (cmd) {
            APP_RESPONSE_DB -> {
                val listBytes = f.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes
                    ?: return AppResponse.AppList(emptyList())
                AppResponse.AppList(parseAppList(listBytes))
            }
            APP_RESPONSE_START -> {
                val errBytes = f.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes
                val errCode = errBytes?.let {
                    ShieldProto.parseFields(it).firstOrNull { ef -> ef.number == 1 && ef.wireType == 0 }?.varint?.toInt()
                }
                AppResponse.StartResult(errCode != 1)
            }
            else -> AppResponse.Other
        }
    }

    private fun parseAppList(listBytes: ByteArray): List<DeviceApp> {
        val byPkg = LinkedHashMap<String, DeviceApp>()
        val listFields = ShieldProto.parseFields(listBytes)
        for (item in listFields) {
            if (item.number != 1 || item.wireType != 2) continue
            val entry = extractAppEntry(item.bytes) ?: continue
            val (pkg, title, iconUrl) = entry
            if (ShieldAdbClient.isExcluded(pkg)) continue
            if (!byPkg.containsKey(pkg)) {
                val cleanTitle = title.ifBlank {
                    ShieldAdbClient.KNOWN_APPS[pkg]?.first ?: ShieldAdbClient.fallbackTitle(pkg)
                }
                byPkg[pkg] = DeviceApp(id = pkg, title = cleanTitle, iconUrl = iconUrl)
            }
        }
        return byPkg.values.sortedBy { it.title.lowercase() }
    }

    private fun extractAppEntry(entryBytes: ByteArray): Triple<String, String, String?>? {
        val ef = ShieldProto.parseFields(entryBytes)
        val f1 = ef.firstOrNull { it.number == 1 && it.wireType == 2 }?.bytes ?: return null
        if (!looksLikePackageName(f1)) {
            val nested = ShieldProto.parseFields(f1)
            val nf1 = nested.firstOrNull { it.number == 1 && it.wireType == 2 }?.bytes
            if (nf1 != null && looksLikePackageName(nf1)) {
                val pkg = nf1.toString(Charsets.UTF_8).trim()
                val title = (nested.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes
                    ?: ef.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes)
                    ?.toString(Charsets.UTF_8)?.trim().orEmpty()
                val iconUrl = extractLocalIconUrl(nested) ?: extractLocalIconUrl(ef)
                return Triple(pkg, title, iconUrl)
            }
            return null
        }
        val pkg = f1.toString(Charsets.UTF_8).trim()
        val title = ef.firstOrNull { it.number == 2 && it.wireType == 2 }?.bytes
            ?.toString(Charsets.UTF_8)?.trim().orEmpty()
        val iconUrl = extractLocalIconUrl(ef)
        return Triple(pkg, title, iconUrl)
    }

    /**
     * Extracts the NVIDIA Shield's native local HTTP icon URL (protobuf field 4, wire tag `0x22`,
     * e.g. `http://<shield-ip>:<port>/<package>`), restricting strictly to private LAN hosts.
     */
    private fun extractLocalIconUrl(fields: List<ShieldProto.Field>): String? {
        for (fieldNum in intArrayOf(4, 3)) {
            val raw = fields.firstOrNull { it.number == fieldNum && it.wireType == 2 }?.bytes
                ?.toString(Charsets.UTF_8)?.trim()
                ?: continue
            if (isLocalLanHttpUrl(raw)) return raw
        }
        return null
    }

    private fun isLocalLanHttpUrl(url: String): Boolean {
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) return false
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return false
        return com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(host)
    }

    private fun looksLikePackageName(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > 200) return false
        var hasDot = false
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c < 0x21 || c > 0x7E) return false
            if (c == '.'.code) hasDot = true
        }
        return hasDot
    }
}
