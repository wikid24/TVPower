package com.nic.lgpower.devices.appletv

import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap

internal data class PlistUid(val value: Long)

internal class PlistException(message: String) : Exception(message)

/**
 * Minimal binary property list (`bplist00`) codec and `NSKeyedArchiver` helper
 * for Apple TV Companion Link RTI (Remote Text Input) payloads.
 *
 * Byte-compatible with `pyatv`'s `plistlib` writer so RTI insert/clear payloads match
 * Apple TV's `RTIKeyedArchiver` expectations without external plist dependencies.
 */
internal object BinaryPlist {

    private val HEADER = "bplist00".toByteArray(Charsets.US_ASCII)

    fun encode(root: Any?): ByteArray {
        val objectList = mutableListOf<Any?>()
        val scalarTable = HashMap<Any, Int>()
        val identityTable = IdentityHashMap<Any, Int>()

        fun scalarKey(value: Any?): Any? = when (value) {
            is String -> "s" to value
            is Boolean -> "b" to value
            is Long -> "i" to value
            is Int -> "i" to value.toLong()
            is Double -> "d" to value
            is ByteArray -> "y" to value.toList()
            null -> "n"
            else -> null
        }

        fun flatten(value: Any?) {
            val key = scalarKey(value)
            if (key != null) {
                if (key in scalarTable) return
                scalarTable[key] = objectList.size
                objectList.add(value)
                return
            }
            if (value in identityTable) return
            identityTable[value] = objectList.size
            objectList.add(value)
            when (value) {
                is Map<*, *> -> {
                    for (k in value.keys) {
                        if (k !is String) throw PlistException("BinaryPlist dict keys must be strings")
                        flatten(k)
                    }
                    for (v in value.values) flatten(v)
                }
                is List<*> -> for (item in value) flatten(item)
                is PlistUid -> Unit
                else -> throw PlistException("Unsupported BinaryPlist type: ${value?.let { it::class }}")
            }
        }

        fun refOf(value: Any?): Int {
            val key = scalarKey(value)
            return if (key != null) scalarTable.getValue(key) else identityTable.getValue(value)
        }

        flatten(root)

        val refSize = sizeForCount(objectList.size.toLong())
        val out = ByteArrayOutputStream()
        out.write(HEADER)
        val offsets = LongArray(objectList.size)

        fun writeBe(value: Long, size: Int) {
            for (i in size - 1 downTo 0) out.write(((value ushr (8 * i)) and 0xFF).toInt())
        }

        fun writeSize(token: Int, size: Int) {
            if (size < 15) {
                out.write(token or size)
            } else {
                out.write(token or 0xF)
                when {
                    size < 0x100 -> { out.write(0x10); writeBe(size.toLong(), 1) }
                    size < 0x10000 -> { out.write(0x11); writeBe(size.toLong(), 2) }
                    else -> { out.write(0x12); writeBe(size.toLong(), 4) }
                }
            }
        }

        fun writeRef(value: Any?) = writeBe(refOf(value).toLong(), refSize)

        for ((index, value) in objectList.withIndex()) {
            offsets[index] = out.size().toLong()
            when (value) {
                null -> out.write(0x00)
                is Boolean -> out.write(if (value) 0x09 else 0x08)
                is Int, is Long -> {
                    val v = (value as Number).toLong()
                    when {
                        v < 0 -> { out.write(0x13); writeBe(v, 8) }
                        v < 0x100 -> { out.write(0x10); writeBe(v, 1) }
                        v < 0x10000 -> { out.write(0x11); writeBe(v, 2) }
                        v < 0x100000000L -> { out.write(0x12); writeBe(v, 4) }
                        else -> { out.write(0x13); writeBe(v, 8) }
                    }
                }
                is Double -> {
                    out.write(0x23)
                    writeBe(java.lang.Double.doubleToLongBits(value), 8)
                }
                is ByteArray -> {
                    writeSize(0x40, value.size)
                    out.write(value)
                }
                is String -> {
                    val isAscii = value.all { it.code < 0x80 }
                    if (isAscii) {
                        writeSize(0x50, value.length)
                        out.write(value.toByteArray(Charsets.US_ASCII))
                    } else {
                        val encoded = value.toByteArray(Charsets.UTF_16BE)
                        writeSize(0x60, encoded.size / 2)
                        out.write(encoded)
                    }
                }
                is PlistUid -> {
                    val v = value.value
                    val size = when {
                        v < 0x100 -> 1
                        v < 0x10000 -> 2
                        v < 0x100000000L -> 4
                        else -> 8
                    }
                    out.write(0x80 or (size - 1))
                    writeBe(v, size)
                }
                is List<*> -> {
                    writeSize(0xA0, value.size)
                    for (item in value) writeRef(item)
                }
                is Map<*, *> -> {
                    writeSize(0xD0, value.size)
                    for (k in value.keys) writeRef(k)
                    for (v in value.values) writeRef(v)
                }
                else -> throw PlistException("Unsupported BinaryPlist type: ${value::class}")
            }
        }

        val tableOffset = out.size().toLong()
        val offsetSize = sizeForCount(tableOffset)
        for (offset in offsets) writeBe(offset, offsetSize)

        out.write(ByteArray(6))
        out.write(offsetSize)
        out.write(refSize)
        writeBe(objectList.size.toLong(), 8)
        writeBe(0, 8)
        writeBe(tableOffset, 8)
        return out.toByteArray()
    }

    fun decode(data: ByteArray): Any? {
        if (data.size < 40 || !data.copyOfRange(0, 8).contentEquals(HEADER)) {
            throw PlistException("Not a valid bplist00 archive")
        }
        val trailerStart = data.size - 32
        val offsetSize = data[trailerStart + 6].toInt() and 0xFF
        val refSize = data[trailerStart + 7].toInt() and 0xFF
        val numObjectsLong = readBe(data, trailerStart + 8, 8)
        val topObjectLong = readBe(data, trailerStart + 16, 8)
        val tableOffset = readBe(data, trailerStart + 24, 8)

        if (offsetSize !in 1..8 || refSize !in 1..8) throw PlistException("Invalid bplist sizes")
        if (numObjectsLong <= 0 || numObjectsLong > 65536) throw PlistException("Invalid bplist object count")
        val numObjects = numObjectsLong.toInt()
        if (topObjectLong < 0 || topObjectLong >= numObjects) throw PlistException("Invalid bplist top object")
        val tableBytes = numObjects.toLong() * offsetSize.toLong()
        if (tableOffset < 8L || tableOffset > trailerStart.toLong() || tableBytes > trailerStart.toLong() - tableOffset) {
            throw PlistException("Invalid bplist offset table")
        }

        val offsets = LongArray(numObjects) {
            readBe(data, (tableOffset + it.toLong() * offsetSize).toInt(), offsetSize)
        }
        val memo = arrayOfNulls<Any?>(numObjects)
        val done = BooleanArray(numObjects)
        val visiting = BooleanArray(numObjects)

        fun readRefChecked(offset: Int): Int {
            val raw = readBe(data, offset, refSize)
            if (raw < 0L || raw >= numObjects.toLong()) throw PlistException("bplist ref out of range: $raw")
            return raw.toInt()
        }

        fun readObject(ref: Int, depth: Int): Any? {
            if (depth > 64) throw PlistException("bplist nesting depth exceeded")
            if (ref < 0 || ref >= numObjects) throw PlistException("bplist ref out of range: $ref")
            if (done[ref]) return memo[ref]
            if (visiting[ref]) throw PlistException("Cyclic bplist object reference: $ref")
            visiting[ref] = true

            val rawPos = offsets[ref]
            if (rawPos < 8L || rawPos >= tableOffset) throw PlistException("bplist object offset out of range")
            var pos = rawPos.toInt()
            val marker = data[pos].toInt() and 0xFF
            pos += 1
            val nibble = marker and 0x0F

            fun readCount(): Int {
                if (nibble != 0xF) return nibble
                if (pos >= tableOffset) throw PlistException("Truncated bplist size marker")
                val intMarker = data[pos].toInt() and 0xFF
                if ((intMarker and 0xF0) != 0x10) throw PlistException("Bad bplist size int")
                val size = 1 shl (intMarker and 0xF)
                if (size > 8 || pos + 1 + size > tableOffset) throw PlistException("Truncated bplist size int")
                val count = readBe(data, pos + 1, size)
                pos += 1 + size
                if (count < 0 || count > data.size) throw PlistException("Invalid bplist element count")
                return count.toInt()
            }

            val value: Any? = when (marker and 0xF0) {
                0x00 -> when (marker) {
                    0x00 -> null
                    0x08 -> false
                    0x09 -> true
                    else -> throw PlistException("Unsupported bplist marker 0x${marker.toString(16)}")
                }
                0x10 -> {
                    val size = 1 shl nibble
                    if (size > 8 || pos + size > tableOffset) throw PlistException("Truncated bplist int")
                    readBe(data, pos, size)
                }
                0x20 -> when (marker) {
                    0x22 -> {
                        if (pos + 4 > tableOffset) throw PlistException("Truncated bplist float32")
                        java.lang.Float.intBitsToFloat(readBe(data, pos, 4).toInt()).toDouble()
                    }
                    0x23 -> {
                        if (pos + 8 > tableOffset) throw PlistException("Truncated bplist float64")
                        java.lang.Double.longBitsToDouble(readBe(data, pos, 8))
                    }
                    else -> throw PlistException("Unsupported bplist real 0x${marker.toString(16)}")
                }
                0x30 -> {
                    if (pos + 8 > tableOffset) throw PlistException("Truncated bplist date")
                    java.lang.Double.longBitsToDouble(readBe(data, pos, 8))
                }
                0x40 -> {
                    val count = readCount()
                    if (pos + count > tableOffset) throw PlistException("Truncated bplist data")
                    data.copyOfRange(pos, pos + count)
                }
                0x50 -> {
                    val count = readCount()
                    if (pos + count > tableOffset) throw PlistException("Truncated bplist ASCII string")
                    String(data, pos, count, Charsets.US_ASCII)
                }
                0x60 -> {
                    val count = readCount()
                    if (pos + count * 2 > tableOffset) throw PlistException("Truncated bplist UTF-16 string")
                    String(data, pos, count * 2, Charsets.UTF_16BE)
                }
                0x80 -> {
                    val size = nibble + 1
                    if (size > 8 || pos + size > tableOffset) throw PlistException("Truncated bplist UID")
                    PlistUid(readBe(data, pos, size))
                }
                0xA0, 0xC0 -> {
                    val count = readCount()
                    if (pos + count.toLong() * refSize > tableOffset) throw PlistException("Truncated bplist array")
                    val refs = IntArray(count) { readRefChecked(pos + it * refSize) }
                    val list = mutableListOf<Any?>()
                    memo[ref] = list
                    done[ref] = true
                    visiting[ref] = false
                    for (r in refs) list.add(readObject(r, depth + 1))
                    return list
                }
                0xD0 -> {
                    val count = readCount()
                    if (pos + count.toLong() * 2L * refSize > tableOffset) throw PlistException("Truncated bplist dict")
                    val keyRefs = IntArray(count) { readRefChecked(pos + it * refSize) }
                    val valueRefs = IntArray(count) { readRefChecked(pos + (count + it) * refSize) }
                    val map = LinkedHashMap<Any?, Any?>()
                    memo[ref] = map
                    done[ref] = true
                    visiting[ref] = false
                    for (i in 0 until count) map[readObject(keyRefs[i], depth + 1)] = readObject(valueRefs[i], depth + 1)
                    return map
                }
                else -> throw PlistException("Unsupported bplist marker 0x${marker.toString(16)}")
            }
            memo[ref] = value
            done[ref] = true
            visiting[ref] = false
            return value
        }

        return readObject(topObjectLong.toInt(), 0)
    }

    private fun sizeForCount(count: Long): Int = when {
        count < 0x100 -> 1
        count < 0x10000 -> 2
        count < 0x100000000L -> 4
        else -> 8
    }

    private fun readBe(data: ByteArray, offset: Int, size: Int): Long {
        var out = 0L
        for (i in 0 until size) out = (out shl 8) or (data[offset + i].toLong() and 0xFF)
        return out
    }
}

/** Reads `NSKeyedArchiver` property paths by following `$top` → `$objects` [PlistUid] references. */
internal object KeyedArchiver {

    fun readArchiveProperties(archive: ByteArray, vararg paths: List<String>): List<Any?> {
        val root = runCatching { BinaryPlist.decode(archive) }.getOrNull() as? Map<*, *>
            ?: return paths.map { null }
        val objects = root["\$objects"] as? List<Any?> ?: return paths.map { null }
        return paths.map { path ->
            var element: Any? = root["\$top"]
            try {
                for (key in path) {
                    element = (element as Map<*, *>)[key] ?: return@map null
                    if (element is PlistUid) {
                        val rawIdx = element.value
                        if (rawIdx < 0L || rawIdx >= objects.size.toLong()) return@map null
                        element = objects[rawIdx.toInt()]
                    }
                }
                element
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** Fixed `RTIKeyedArchiver` payloads used to clear or insert text on tvOS. */
internal object RtiPayloads {

    fun clearTextPayload(sessionUuid: ByteArray): ByteArray = BinaryPlist.encode(
        linkedMapOf(
            "\$version" to 100000L,
            "\$archiver" to "RTIKeyedArchiver",
            "\$top" to linkedMapOf("textOperations" to PlistUid(1)),
            "\$objects" to listOf(
                "\$null",
                linkedMapOf(
                    "\$class" to PlistUid(7),
                    "targetSessionUUID" to PlistUid(5),
                    "keyboardOutput" to PlistUid(2),
                    "textToAssert" to PlistUid(4),
                ),
                linkedMapOf("\$class" to PlistUid(3)),
                classDict("TIKeyboardOutput"),
                "",
                linkedMapOf("NS.uuidbytes" to sessionUuid, "\$class" to PlistUid(6)),
                classDict("NSUUID"),
                classDict("RTITextOperations"),
            ),
        ),
    )

    fun inputTextPayload(sessionUuid: ByteArray, text: String): ByteArray = BinaryPlist.encode(
        linkedMapOf(
            "\$version" to 100000L,
            "\$archiver" to "RTIKeyedArchiver",
            "\$top" to linkedMapOf("textOperations" to PlistUid(1)),
            "\$objects" to listOf(
                "\$null",
                linkedMapOf(
                    "keyboardOutput" to PlistUid(2),
                    "\$class" to PlistUid(7),
                    "targetSessionUUID" to PlistUid(5),
                ),
                linkedMapOf(
                    "insertionText" to PlistUid(3),
                    "\$class" to PlistUid(4),
                ),
                text,
                classDict("TIKeyboardOutput"),
                linkedMapOf("NS.uuidbytes" to sessionUuid, "\$class" to PlistUid(6)),
                classDict("NSUUID"),
                classDict("RTITextOperations"),
            ),
        ),
    )

    private fun classDict(name: String) = linkedMapOf(
        "\$classname" to name,
        "\$classes" to listOf(name, "NSObject"),
    )
}
