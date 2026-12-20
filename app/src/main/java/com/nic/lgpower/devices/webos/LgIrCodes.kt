package com.nic.lgpower.devices.webos

/**
 * Standard NEC IR pulse encoder and common LG TV IR patterns (38 kHz carrier).
 * Used as an optional IR fallback when a phone has an IR blaster and Wi-Fi / WoL is unavailable,
 * as well as by the IR Service Menu remote.
 */
object LgIrCodes {
    const val CARRIER_HZ = 38_000

    /** LG NEC power toggle: address=0x04, command=0x08 */
    val LG_POWER_PATTERN: IntArray = buildNecPattern(0x20DF10EFL)

    /** LG NEC OK / Enter: address=0x04, command=0x44 */
    val LG_OK_PATTERN: IntArray = buildNecPattern(0x20DF22DDL)

    /**
     * Build a standard NEC IR pulse pattern (microseconds) from a 32-bit bit-reversed code:
     * `0xAABBCCDD` where `AA = rev(addr)`, `BB = rev(~addr)`, `CC = rev(cmd)`, `DD = rev(~cmd)`.
     */
    fun buildNecPattern(code: Long): IntArray {
        val buf = ArrayList<Int>(68)
        buf += 9000
        buf += 4500
        for (byteIndex in 3 downTo 0) {
            val b = ((code shr (byteIndex * 8)) and 0xFF).toInt()
            for (bit in 7 downTo 0) {
                buf += 562
                buf += if ((b shr bit) and 1 == 1) 1687 else 562
            }
        }
        buf += 562
        buf += 562
        return buf.toIntArray()
    }
}
