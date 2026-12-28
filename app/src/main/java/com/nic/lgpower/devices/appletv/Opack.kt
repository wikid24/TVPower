package com.nic.lgpower.devices.appletv

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

internal class OpackException(message: String) : Exception(message)

/** Explicit unsigned 64-bit integer for OPACK (handles IDs like `_sid` where bit 63 may be set). */
internal data class OpackUInt64(val value: Long)

/**
 * Apple OPACK binary serialization codec matching `pyatv/support/opack.py`.
 *
 * Supported Kotlin types: `null`, [Boolean], non-negative [Byte]/[Short]/[Int]/[Long],
 * [Float], [Double], [String], [ByteArray], [List], [Map], and [UUID].
 */
internal object Opack {

    private const val MAX_DEPTH = 64

    fun pack(data: Any?): ByteArray = packInternal(data, mutableListOf())

    fun unpack(data: ByteArray): Pair<Any?, ByteArray> {
        val objectList = mutableListOf<Any?>()
        val (value, offset) = unpackInternal(data, 0, objectList, 0)
        return value to data.copyOfRange(offset, data.size)
    }

    private fun packInternal(data: Any?, objectList: MutableList<ByteArray>): ByteArray {
        var packed: ByteArray = when (data) {
            null -> byteArrayOf(0x04)
            is Boolean -> byteArrayOf(if (data) 0x01 else 0x02)
            is UUID -> ByteBuffer.allocate(17)
                .put(0x05)
                .putLong(data.mostSignificantBits)
                .putLong(data.leastSignificantBits)
                .array()
            is Byte -> packLong(data.toLong())
            is Short -> packLong(data.toLong())
            is Int -> packLong(data.toLong())
            is Long -> packLong(data)
            is OpackUInt64 -> byteArrayOf(0x33) + leBytes(data.value, 8)
            is Float -> ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                .put(0x35).putFloat(data).array()
            is Double -> ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                .put(0x36).putDouble(data).array()
            is String -> packString(data)
            is ByteArray -> packBytes(data)
            is List<*> -> {
                var out = byteArrayOf((0xD0 + minOf(data.size, 0xF)).toByte())
                for (item in data) out += packInternal(item, objectList)
                if (data.size >= 0xF) out += 0x03
                out
            }
            is Map<*, *> -> {
                var out = byteArrayOf((0xE0 + minOf(data.size, 0xF)).toByte())
                for ((k, v) in data) out += packInternal(k, objectList) + packInternal(v, objectList)
                if (data.size >= 0xF) out += 0x03
                out
            }
            else -> throw OpackException("Unsupported OPACK type: ${data::class}")
        }

        // Containers are never entered in Apple/pyatv's decoder object table, so skip them here
        // to prevent shifting subsequent leaf back-reference indices.
        if (data !is List<*> && data !is Map<*, *>) {
            val index = objectList.indexOfFirst { it.contentEquals(packed) }
            if (index >= 0) {
                packed = when {
                    index < 0x21 -> byteArrayOf((0xA0 + index).toByte())
                    index <= 0xFF -> byteArrayOf(0xC1.toByte()) + leBytes(index.toLong(), 1)
                    index <= 0xFFFF -> byteArrayOf(0xC2.toByte()) + leBytes(index.toLong(), 2)
                    else -> byteArrayOf(0xC3.toByte()) + leBytes(index.toLong(), 4)
                }
            } else if (packed.size > 1) {
                objectList.add(packed)
            }
        }
        return packed
    }

    private fun packLong(value: Long): ByteArray = when {
        value < 0 -> throw OpackException("Negative integers are not supported by OPACK")
        value < 0x28 -> byteArrayOf((value + 8).toByte())
        value <= 0xFF -> byteArrayOf(0x30) + leBytes(value, 1)
        value <= 0xFFFF -> byteArrayOf(0x31) + leBytes(value, 2)
        value <= 0xFFFFFFFFL -> byteArrayOf(0x32) + leBytes(value, 4)
        else -> byteArrayOf(0x33) + leBytes(value, 8)
    }

    private fun packString(value: String): ByteArray {
        val encoded = value.toByteArray(Charsets.UTF_8)
        return when {
            encoded.size <= 0x20 -> byteArrayOf((0x40 + encoded.size).toByte()) + encoded
            encoded.size <= 0xFF -> byteArrayOf(0x61) + leBytes(encoded.size.toLong(), 1) + encoded
            encoded.size <= 0xFFFF -> byteArrayOf(0x62) + leBytes(encoded.size.toLong(), 2) + encoded
            encoded.size <= 0xFFFFFF -> byteArrayOf(0x63) + leBytes(encoded.size.toLong(), 3) + encoded
            else -> byteArrayOf(0x64) + leBytes(encoded.size.toLong(), 4) + encoded
        }
    }

    private fun packBytes(value: ByteArray): ByteArray = when {
        value.size <= 0x20 -> byteArrayOf((0x70 + value.size).toByte()) + value
        value.size <= 0xFF -> byteArrayOf(0x91.toByte()) + leBytes(value.size.toLong(), 1) + value
        value.size <= 0xFFFF -> byteArrayOf(0x92.toByte()) + leBytes(value.size.toLong(), 2) + value
        value.size <= 0xFFFFFFFFL -> byteArrayOf(0x93.toByte()) + leBytes(value.size.toLong(), 4) + value
        else -> byteArrayOf(0x94.toByte()) + leBytes(value.size.toLong(), 8) + value
    }

    private fun unpackInternal(
        data: ByteArray,
        offset: Int,
        objectList: MutableList<Any?>,
        depth: Int,
    ): Pair<Any?, Int> {
        if (depth > MAX_DEPTH) throw OpackException("OPACK nesting depth exceeded")
        if (offset >= data.size) throw OpackException("Unexpected end of OPACK data")
        val tag = data[offset].toInt() and 0xFF
        var addToObjectList = true
        val value: Any?
        var next: Int

        fun requireBytes(start: Int, count: Int) {
            if (count < 0 || start < 0 || start.toLong() + count.toLong() > data.size.toLong()) {
                throw OpackException("Truncated OPACK payload at offset $start (need $count bytes)")
            }
        }

        when {
            tag == 0x01 -> { value = true; next = offset + 1; addToObjectList = false }
            tag == 0x02 -> { value = false; next = offset + 1; addToObjectList = false }
            tag == 0x04 -> { value = null; next = offset + 1; addToObjectList = false }
            tag == 0x05 -> {
                requireBytes(offset + 1, 16)
                val buf = ByteBuffer.wrap(data, offset + 1, 16)
                value = UUID(buf.long, buf.long)
                next = offset + 17
            }
            tag == 0x06 -> {
                requireBytes(offset + 1, 8)
                value = leLong(data, offset + 1, 8)
                next = offset + 9
            }
            tag in 0x08..0x2F -> { value = (tag - 8).toLong(); next = offset + 1; addToObjectList = false }
            tag == 0x35 -> {
                requireBytes(offset + 1, 4)
                value = ByteBuffer.wrap(data, offset + 1, 4).order(ByteOrder.LITTLE_ENDIAN).float
                next = offset + 5
            }
            tag == 0x36 -> {
                requireBytes(offset + 1, 8)
                value = ByteBuffer.wrap(data, offset + 1, 8).order(ByteOrder.LITTLE_ENDIAN).double
                next = offset + 9
            }
            (tag and 0xF0) == 0x30 -> {
                val shift = tag and 0xF
                if (shift > 3) throw OpackException("Unsupported OPACK int tag: 0x${tag.toString(16)}")
                val size = 1 shl shift
                requireBytes(offset + 1, size)
                value = leLong(data, offset + 1, size)
                next = offset + 1 + size
            }
            tag in 0x40..0x60 -> {
                val length = tag - 0x40
                requireBytes(offset + 1, length)
                value = String(data, offset + 1, length, Charsets.UTF_8)
                next = offset + 1 + length
                if (length == 0) addToObjectList = false
            }
            tag in 0x61..0x64 -> {
                val sizeBytes = tag and 0xF
                requireBytes(offset + 1, sizeBytes)
                val lengthLong = leLong(data, offset + 1, sizeBytes)
                if (lengthLong < 0 || lengthLong > data.size) throw OpackException("Invalid OPACK string length")
                val length = lengthLong.toInt()
                requireBytes(offset + 1 + sizeBytes, length)
                value = String(data, offset + 1 + sizeBytes, length, Charsets.UTF_8)
                next = offset + 1 + sizeBytes + length
            }
            tag in 0x70..0x90 -> {
                val length = tag - 0x70
                requireBytes(offset + 1, length)
                value = data.copyOfRange(offset + 1, offset + 1 + length)
                next = offset + 1 + length
                if (length == 0) addToObjectList = false
            }
            tag in 0x91..0x94 -> {
                val sizeBytes = 1 shl ((tag and 0xF) - 1)
                requireBytes(offset + 1, sizeBytes)
                val lengthLong = leLong(data, offset + 1, sizeBytes)
                if (lengthLong < 0 || lengthLong > data.size) throw OpackException("Invalid OPACK bytes length")
                val length = lengthLong.toInt()
                requireBytes(offset + 1 + sizeBytes, length)
                value = data.copyOfRange(offset + 1 + sizeBytes, offset + 1 + sizeBytes + length)
                next = offset + 1 + sizeBytes + length
            }
            (tag and 0xF0) == 0xD0 -> {
                val count = tag and 0xF
                val output = mutableListOf<Any?>()
                var ptr = offset + 1
                if (count == 0xF) {
                    while (true) {
                        if (ptr >= data.size) throw OpackException("Unterminated OPACK list")
                        if ((data[ptr].toInt() and 0xFF) == 0x03) break
                        val (item, newPtr) = unpackInternal(data, ptr, objectList, depth + 1)
                        output.add(item)
                        ptr = newPtr
                    }
                    ptr += 1
                } else {
                    repeat(count) {
                        val (item, newPtr) = unpackInternal(data, ptr, objectList, depth + 1)
                        output.add(item)
                        ptr = newPtr
                    }
                }
                value = output
                next = ptr
                addToObjectList = false
            }
            (tag and 0xF0) == 0xE0 -> {
                val count = tag and 0xF
                val output = LinkedHashMap<Any?, Any?>()
                var ptr = offset + 1
                if (count == 0xF) {
                    while (true) {
                        if (ptr >= data.size) throw OpackException("Unterminated OPACK dict")
                        if ((data[ptr].toInt() and 0xFF) == 0x03) break
                        val (k, afterKey) = unpackInternal(data, ptr, objectList, depth + 1)
                        val (v, afterValue) = unpackInternal(data, afterKey, objectList, depth + 1)
                        output[k] = v
                        ptr = afterValue
                    }
                    ptr += 1
                } else {
                    repeat(count) {
                        val (k, afterKey) = unpackInternal(data, ptr, objectList, depth + 1)
                        val (v, afterValue) = unpackInternal(data, afterKey, objectList, depth + 1)
                        output[k] = v
                        ptr = afterValue
                    }
                }
                value = output
                next = ptr
                addToObjectList = false
            }
            tag in 0xA0..0xC0 -> {
                val idx = tag - 0xA0
                if (idx >= objectList.size) throw OpackException("OPACK back-reference out of range: $idx")
                value = objectList[idx]
                next = offset + 1
                addToObjectList = false
            }
            tag in 0xC1..0xC4 -> {
                val length = 1 shl (tag - 0xC1)
                requireBytes(offset + 1, length)
                val uidLong = leLong(data, offset + 1, length)
                if (uidLong < 0L || uidLong >= objectList.size.toLong()) {
                    throw OpackException("OPACK UID out of range: $uidLong")
                }
                value = objectList[uidLong.toInt()]
                next = offset + 1 + length
                addToObjectList = false
            }
            else -> throw OpackException("Unsupported OPACK tag: 0x${tag.toString(16)}")
        }

        if (addToObjectList && !containsValue(objectList, value)) {
            objectList.add(value)
        }
        return value to next
    }

    private fun containsValue(list: List<Any?>, value: Any?): Boolean = list.any { item ->
        if (item is ByteArray && value is ByteArray) item.contentEquals(value) else item == value
    }

    private fun leBytes(value: Long, size: Int): ByteArray {
        val out = ByteArray(size)
        for (i in 0 until size) out[i] = ((value ushr (8 * i)) and 0xFF).toByte()
        return out
    }

    private fun leLong(data: ByteArray, offset: Int, size: Int): Long {
        var out = 0L
        for (i in 0 until size) out = out or ((data[offset + i].toLong() and 0xFF) shl (8 * i))
        return out
    }
}
