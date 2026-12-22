package com.nic.lgpower.core.network

import java.util.Locale

/**
 * Device-agnostic MAC address list parsing, UPnP UDN normalization, and log address redaction
 * shared across all network device drivers, [com.nic.lgpower.core.TvStore], and [WakeOnLan].
 */

/** Parses comma/semicolon/whitespace-separated MAC addresses (supports single or multi-NIC devices). */
fun macList(s: String): List<String> = s.split(Regex("[,;\\s]+")).filter { it.isNotEmpty() }

/** Compares UPnP UDNs ignoring `uuid:` prefix and letter case. */
fun sameUdn(a: String?, b: String?): Boolean {
    fun norm(s: String?) = s.orEmpty().trim().removePrefix("uuid:").removePrefix("UUID:").lowercase(Locale.ROOT)
    return norm(a).isNotEmpty() && norm(a) == norm(b)
}

private const val OCTET = """(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)"""
private const val V4 = """$OCTET(?:\.$OCTET){3}"""
private const val HEX = "[0-9A-Fa-f]{1,4}"

private val ipv6Regex = Regex(
    """(?<![\w:.])(?:(?:$HEX:){7}$HEX|(?:$HEX:){6}$V4|(?:$HEX(?::$HEX)*)?::(?:(?:$HEX:)*$V4|$HEX(?::$HEX)*)?)(?:%[\w.~-]+)?(?![\w:])"""
)
private val ipv4Regex = Regex("""(?<![\w.])$V4(?::\d{1,5})?(?![\w]|\.\d)""")
private val macRegex = Regex("""(?<![0-9A-Fa-f:\-])(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:\-])""")

/** Redacts IPv4, IPv6, and MAC addresses from diagnostic strings before logging. */
fun scrubAddresses(text: String?): String =
    (text ?: "none").replace(macRegex, "<mac>").replace(ipv6Regex, "<ip>").replace(ipv4Regex, "<ip>")
