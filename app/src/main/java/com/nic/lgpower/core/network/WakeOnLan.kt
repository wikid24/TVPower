package com.nic.lgpower.core.network

import android.content.Context
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Shared Wake-on-LAN (UDP port 9) magic packet sender used by LG webOS, Samsung Tizen,
 * Roku, and Wi-Fi PC devices.
 *
 * Binds explicitly to the Wi-Fi/Ethernet [LanNetwork] when not tethered so Android never
 * routes WoL packets over cellular data, and sends to limited broadcast (`255.255.255.255`),
 * directed subnet broadcast (`x.x.x.255`), and optional unicast target IP across one socket.
 */
object WakeOnLan {

    /** Parses a single colon/hyphen-separated MAC or 12-hex-digit MAC into 6 bytes, or null. */
    internal fun parseMacBytes(raw: String): ByteArray? {
        val hex = raw.replace(":", "").replace("-", "").trim()
        if (hex.length != 12) return null
        return runCatching {
            ByteArray(6) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }.getOrNull()
    }

    /** Builds the standard 102-byte WoL magic packet (6×0xFF + 16×MAC). */
    internal fun buildMagicPacket(macBytes: ByteArray): ByteArray {
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (i in 0 until 16) System.arraycopy(macBytes, 0, packet, 6 + i * 6, 6)
        return packet
    }

    /**
     * Sends WoL magic packets for every valid MAC in [macStr] (comma/space-separated or single).
     * Returns true if at least one packet was transmitted.
     */
    fun send(
        context: Context,
        ip: String,
        macStr: String,
        repeats: Int = 1,
        repeatDelayMs: Long = 50L,
    ): Boolean {
        val macs = macList(macStr).ifEmpty {
            if (parseMacBytes(macStr) != null) listOf(macStr.trim()) else emptyList()
        }
        if (macs.isEmpty()) return false

        val trimmedIp = ip.trim()
        val targets = buildList {
            runCatching { add(InetAddress.getByName("255.255.255.255")) }
            if (LanHostValidator.isPrivateIpv4(trimmedIp)) {
                val parts = trimmedIp.split('.')
                runCatching { add(InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255")) }
                runCatching { add(InetAddress.getByName(trimmedIp)) }
            }
        }
        if (targets.isEmpty()) return false

        val appCtx = context.applicationContext
        val lan = if (ip.isBlank()) LanNetwork.get(appCtx) else LanNetwork.networkForTarget(appCtx, ip)
        var sentAny = false

        runCatching {
            DatagramSocket().use { socket ->
                runCatching { lan?.bindSocket(socket) }
                socket.broadcast = true
                for (mac in macs) {
                    val macBytes = parseMacBytes(mac) ?: continue
                    val packet = buildMagicPacket(macBytes)
                    repeat(repeats.coerceAtLeast(1)) { attempt ->
                        for (addr in targets) {
                            runCatching {
                                socket.send(DatagramPacket(packet, packet.size, addr, 9))
                                sentAny = true
                            }
                        }
                        if (attempt + 1 < repeats && repeatDelayMs > 0L) {
                            runCatching { Thread.sleep(repeatDelayMs) }
                        }
                    }
                }
            }
        }
        return sentAny
    }
}
