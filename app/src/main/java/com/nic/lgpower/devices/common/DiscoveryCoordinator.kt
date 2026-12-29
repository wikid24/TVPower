package com.nic.lgpower.devices.common

import com.nic.lgpower.core.TvStore

/**
 * Pure-Kotlin, thread-safe aggregator for LAN device discovery results.
 *
 * Enforces three UX invariants across all 12+ parallel discovery probes:
 * 1. **Strict arrival order:** Rows are append-only (`"$type|$ip"`), so items never jump under the
 *    user's thumb while scanning continues.
 * 2. **Shield / Android TV precedence over Fire TV:** Both expose ADB on port 5555, so if a Shield
 *    or Android TV is seen on an IP, any generic Fire TV entry on that IP is suppressed — or
 *    replaced in-place at the exact same slot if Fire TV arrived first.
 * 3. **Candidate host tracking:** Tracks discovered Shield / Android TV / Fire TV / PC hosts so
 *    secondary probes (Kodi, Plex) only check hosts not already discovered directly.
 */
class DiscoveryAccumulator<T>(
    private val keyOf: (T) -> String,
    private val ipOf: (T) -> String,
    private val typeOf: (T) -> String,
) {
    private val lock = Any()
    private val ordered = LinkedHashMap<String, T>()
    private val shieldFamilyIps = HashSet<String>()
    private val candidateHosts = LinkedHashSet<String>()

    /** Marks [ip] as belonging to a Shield/Android TV (suppressing generic Fire TV matches on the same IP). */
    fun markShieldFamilyIp(ip: String) {
        if (ip.isBlank()) return
        synchronized(lock) {
            shieldFamilyIps.add(ip)
            candidateHosts.add(ip)
        }
    }

    /** Records a host IP worth secondary-probing for running media-center apps (Kodi / Plex). */
    fun addCandidateHost(ip: String) {
        if (ip.isBlank()) return
        synchronized(lock) {
            candidateHosts.add(ip)
        }
    }

    /**
     * Merges [items] into the arrival-ordered list. Returns `true` if the snapshot changed.
     * When [replaceFireTvIp] is `true`, an existing generic Fire TV row on the same IP is replaced
     * in-place without shifting surrounding rows.
     */
    fun record(items: List<T>, replaceFireTvIp: Boolean = false): Boolean {
        if (items.isEmpty()) return false
        var changed = false
        synchronized(lock) {
            for (item in items) {
                val ip = ipOf(item)
                val type = typeOf(item)
                if (type == TvStore.TYPE_FIRE_TV && ip in shieldFamilyIps) continue
                if (replaceFireTvIp) {
                    val fireKey = "${TvStore.TYPE_FIRE_TV}|$ip"
                    if (ordered.containsKey(fireKey)) {
                        val rebuilt = LinkedHashMap<String, T>(ordered.size)
                        for ((k, v) in ordered) {
                            if (k == fireKey) rebuilt[keyOf(item)] = item else rebuilt[k] = v
                        }
                        ordered.clear()
                        ordered.putAll(rebuilt)
                        changed = true
                        continue
                    }
                }
                val key = keyOf(item)
                val existing = ordered[key]
                if (existing == null || existing != item) {
                    ordered[key] = item
                    changed = true
                }
            }
        }
        return changed
    }

    /** Returns an immutable arrival-ordered snapshot of all discovered items so far. */
    fun snapshot(): List<T> = synchronized(lock) { ordered.values.toList() }

    /** Returns candidate hosts not yet covered by [alreadyFoundAddresses] (`host`, `host:port`, or `scheme://host:port`). */
    fun uncheckedCandidateHosts(alreadyFoundAddresses: Collection<String>): List<String> = synchronized(lock) {
        candidateHosts.filter { host ->
            alreadyFoundAddresses.none { addr ->
                addr == host ||
                    addr.startsWith("$host:") ||
                    com.nic.lgpower.core.network.LanHostValidator.sanitizeHost(addr) == host
            }
        }
    }
}

object DiscoveryFormatting {
    /**
     * Uniformly formats media-app names as `"Brand (ServerName)"` across Jellyfin, Plex, and Kodi
     * (falling back to `"Brand"` when blank or identical to the brand), while remaining idempotent
     * if already formatted as `"Brand (...)"`.
     */
    fun formatMediaAppName(brand: String, rawName: String?): String {
        val clean = rawName?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals(brand, ignoreCase = true)) return brand
        if (clean.startsWith("$brand (", ignoreCase = true) && clean.endsWith(")")) {
            val inner = clean.substring(brand.length + 2, clean.length - 1).trim()
            return if (inner.isEmpty() || inner.equals(brand, ignoreCase = true)) brand else "$brand ($inner)"
        }
        return "$brand ($clean)"
    }
}
