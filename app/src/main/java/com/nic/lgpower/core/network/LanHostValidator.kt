package com.nic.lgpower.core.network

/**
 * Pure JVM LAN IPv4 / host validation helpers shared by device clients and setup forms.
 */
object LanHostValidator {

    /** Returns true if [raw] is a strict dotted-quad IPv4 address with each octet in 0..255. */
    fun isValidIpv4(raw: String?): Boolean {
        val parts = raw?.trim()?.split('.') ?: return false
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isEmpty() || part.length > 3) return false
            if (part.length > 1 && part[0] == '0') return false
            val n = part.toIntOrNull() ?: return false
            n in 0..255
        }
    }

    /**
     * Returns true if [raw] is a private RFC1918, link-local (169.254/16), CGNAT (100.64/10),
     * or loopback (127/8) IPv4 address suitable for local-network device control.
     */
    fun isPrivateIpv4(raw: String?): Boolean {
        if (!isValidIpv4(raw)) return false
        val octets = raw!!.trim().split('.').map { it.toInt() }
        val a = octets[0]
        val b = octets[1]
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127) ||
            a == 127
    }

    /** Returns true only for private RFC1918, loopback, link-local, CGNAT, IPv6 ULA/link-local, or mDNS `.local` hosts. */
    fun isPrivateLanHost(rawHost: String): Boolean {
        val h = rawHost.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (h.isEmpty()) return false
        if (h == "localhost" || h == "::1" || h.endsWith(".local")) return true
        if (h.contains(':') && (h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd"))) {
            return true
        }
        return isPrivateIpv4(h)
    }

    /** Strips whitespace, scheme prefixes, and path/port suffixes from user-entered host input. */
    fun sanitizeHost(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .trim()
    }
}
