package com.nic.lgpower.devices.appletv

import java.io.ByteArrayOutputStream

/**
 * HAP TLV8 encoder/decoder used by Companion Link Pair-Setup and Pair-Verify.
 *
 * Values longer than 255 bytes are split across consecutive items with the same tag
 * on write and concatenated back together on read.
 */
internal object Tlv8 {

    fun read(data: ByteArray): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArray>()
        var pos = 0
        while (pos < data.size) {
            if (pos + 2 > data.size) throw IllegalArgumentException("Truncated TLV8 header at offset $pos")
            val tag = data[pos].toInt() and 0xFF
            val length = data[pos + 1].toInt() and 0xFF
            if (pos + 2 + length > data.size) {
                throw IllegalArgumentException("Truncated TLV8 value for tag 0x${tag.toString(16)} at offset $pos")
            }
            val value = data.copyOfRange(pos + 2, pos + 2 + length)
            val prev = result[tag]
            result[tag] = if (prev == null) value else prev + value
            pos += 2 + length
        }
        return result
    }

    fun write(data: Map<Int, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((tag, value) in data) {
            if (value.isEmpty()) {
                out.write(tag)
                out.write(0)
                continue
            }
            var pos = 0
            while (pos < value.size) {
                val size = minOf(value.size - pos, 255)
                out.write(tag)
                out.write(size)
                out.write(value, pos, size)
                pos += size
            }
        }
        return out.toByteArray()
    }
}

/** HAP TLV8 tag numbers. */
internal object TlvTag {
    const val METHOD = 0x00
    const val IDENTIFIER = 0x01
    const val SALT = 0x02
    const val PUBLIC_KEY = 0x03
    const val PROOF = 0x04
    const val ENCRYPTED_DATA = 0x05
    const val SEQ_NO = 0x06
    const val ERROR = 0x07
    const val BACK_OFF = 0x08
    const val CERTIFICATE = 0x09
    const val SIGNATURE = 0x0A
    const val PERMISSIONS = 0x0B
    const val FRAGMENT_DATA = 0x0C
    const val FRAGMENT_LAST = 0x0D
    const val NAME = 0x11
    const val FLAGS = 0x13
}

/** HAP pairing error codes returned in [TlvTag.ERROR]. */
internal object TlvErrorCode {
    const val UNKNOWN = 0x01
    const val AUTHENTICATION = 0x02
    const val BACK_OFF = 0x03
    const val MAX_PEERS = 0x04
    const val MAX_TRIES = 0x05
    const val UNAVAILABLE = 0x06
    const val BUSY = 0x07

    fun describe(code: Int): String = when (code) {
        AUTHENTICATION -> "Authentication failed (wrong PIN or revoked pairing)"
        BACK_OFF -> "Too many attempts — wait and try again"
        MAX_PEERS -> "Maximum paired remotes reached on Apple TV"
        MAX_TRIES -> "Maximum PIN attempts exceeded"
        UNAVAILABLE -> "Pairing unavailable on Apple TV"
        BUSY -> "Apple TV is busy pairing another device"
        else -> "HAP error 0x${code.toString(16)}"
    }
}
