package com.nic.lgpower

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

    // Auth commands
    const val AUTH_ACCESS = 1000
    const val AUTH_REQUEST_PIN = 1101
    const val AUTH_PIN_CHALLENGE = 1103
    const val AUTH_SUBMIT_PIN = 1105
    const val AUTH_PAIR_RESULT = 2101

    const val ACCESS_GRANTED = 1000
    const val PAIR_OK = 1

    // Mouse virtual input constants
    const val ACCESSORY_MOUSE = 2
    const val MOUSE_SET_RANGE = 12
    const val MOUSE_COMMAND = 20

    const val INPUT_BUTTON = 10
    const val INPUT_RELATIVE = 20
    const val INPUT_WHEEL = 22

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

    private class Writer {
        private val out = ByteArrayOutputStream()

        fun uint32(field: Int, value: Int) {
            if (value == 0) return
            writeVarint(out, ((field shl 3) or 0).toLong())
            writeVarint(out, value.toLong() and 0xFFFFFFFFL)
        }

        fun bytes(field: Int, value: ByteArray) {
            if (value.isEmpty()) return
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

    fun readPacket(inp: InputStream): Pair<Int, ByteArray> {
        var service: Int? = null
        while (true) {
            val tag = readVarint(inp).toInt()
            when (tag) {
                8 -> service = readVarint(inp).toInt()
                24, 40 -> readVarint(inp)
                18 -> {
                    val s = service ?: throw IllegalStateException("Missing Shield service header")
                    val size = readVarint(inp).toInt()
                    if (size < 0 || size > 256 * 1024) throw IllegalStateException("Shield message too large: $size")
                    return s to readExact(inp, size)
                }
                else -> throw IllegalStateException("Unrecognized Shield mouse framing tag: $tag")
            }
        }
    }

    fun helloPacket(name: String = "TV Power"): ByteArray {
        val body = Writer().apply {
            uint32(1, 1) // command
            string(2, name)
            uint32(3, 1) // os
            uint32(5, 1) // capabilities
        }.toByteArray()
        return packet(SERVICE_HANDSHAKE, body)
    }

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

    data class AuthMsg(val command: Int, val detail: ByteArray)
    data class PairResultMsg(val result: Int, val keyDer: ByteArray, val certDer: ByteArray)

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
}
