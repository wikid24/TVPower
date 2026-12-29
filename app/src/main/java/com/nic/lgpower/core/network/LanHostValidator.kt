package com.nic.lgpower.core.network

import java.util.Locale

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

    private val MDNS_LOCAL_HOST_RE =
        Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*\\.local$")
    private val IPV6_HEX_COLON_RE = Regex("^[0-9a-f:]{2,39}$")

    /**
     * Returns true if [rawHost] is a Tailscale CGNAT IPv4 (`100.64.0.0/10`) or Tailscale ULA
     * IPv6 (`fd7a:115c:a1e0::/48`) address. These addresses are only reachable via the Tailscale
     * VPN tunnel and must never be bound directly to a raw Wi-Fi interface.
     */
    fun isTailscaleAddress(rawHost: String?): Boolean {
        val h = sanitizeHost(rawHost).lowercase(Locale.ROOT)
        if (h.isEmpty()) return false
        if (h.contains(':')) {
            return h.startsWith("fd7a:115c:a1e0:")
        }
        if (!isValidIpv4(h)) return false
        val octets = h.split('.').map { it.toInt() }
        return octets[0] == 100 && octets[1] in 64..127
    }

    /** Returns true only for private RFC1918, loopback, link-local, CGNAT, IPv6 ULA/link-local, or valid mDNS `.local` hosts. */
    fun isPrivateLanHost(rawHost: String): Boolean {
        val h = rawHost.trim().lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
        if (h.isEmpty()) return false
        // Reject any URL authority/path/query/fragment/whitespace delimiters to prevent SSRF bypasses
        if (h.any { it.isWhitespace() || it == '@' || it == '/' || it == '\\' || it == '?' || it == '#' }) {
            return false
        }
        if (h == "localhost" || h == "::1") return true
        if (h.endsWith(".local")) return h.length <= 253 && MDNS_LOCAL_HOST_RE.matches(h)
        if (h.contains(':')) {
            val addr = h.substringBefore('%')
            val zone = if (h.contains('%')) h.substringAfter('%') else null
            if (zone != null && (zone.isEmpty() || zone.length > 32 || !zone.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' })) {
                return false
            }
            if (!IPV6_HEX_COLON_RE.matches(addr)) return false
            val doubleColon = addr.indexOf("::")
            if (doubleColon != addr.lastIndexOf("::")) return false
            if (addr.startsWith(":") && !addr.startsWith("::")) return false
            if (addr.endsWith(":") && !addr.endsWith("::")) return false
            val groups = addr.split(':').filter { it.isNotEmpty() }
            if (groups.isEmpty() || groups.size > 8) return false
            if (doubleColon < 0 && groups.size != 8) return false
            // `::` always elides at least one 16-bit group, so 8 explicit groups + `::` is invalid.
            if (doubleColon >= 0 && groups.size >= 8) return false
            if (groups.any { it.length > 4 }) return false
            // Accept expanded or compressed IPv6 loopback (e.g. 0:0:0:0:0:0:0:1, 0::1)
            if (groups.last().toIntOrNull(16) == 1 &&
                groups.dropLast(1).all { it.toIntOrNull(16) == 0 } &&
                !addr.endsWith("::")
            ) {
                return true
            }
            val firstVal = addr.substringBefore(':').takeIf { it.isNotEmpty() }?.toIntOrNull(16) ?: return false
            // RFC 4291 link-local fe80::/10 (0xFE80..0xFEBF) and RFC 4193 ULA fc00::/7 (0xFC00..0xFDFF)
            return (firstVal and 0xFFC0) == 0xFE80 || (firstVal and 0xFE00) == 0xFC00
        }
        return isPrivateIpv4(h)
    }

    /** Formats [rawHost] for use inside a URL authority, bracketing literal IPv6 addresses. */
    fun formatUrlHost(rawHost: String): String {
        val h = rawHost.trim().removePrefix("[").removeSuffix("]")
        return if (h.contains(':')) "[$h]" else h
    }

    /** Strips whitespace, scheme prefixes, and path/port suffixes from user-entered host input. */
    fun sanitizeHost(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val trimmed = raw.trim()
        val withoutScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
            else -> trimmed
        }
        val authority = withoutScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .trim()
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close > 1) return authority.substring(1, close).trim()
        }
        val firstColon = authority.indexOf(':')
        // Preserve bare IPv6 literals (multiple colons); only strip `:port` when there is a single colon.
        return if (firstColon >= 0 && firstColon == authority.lastIndexOf(':')) {
            authority.substring(0, firstColon).trim()
        } else {
            authority
        }
    }
}
