package com.nic.lgpower.ui.setup

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.androidtv.ShieldClient
import com.nic.lgpower.devices.androidtv.ShieldDiscovery
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.pc.WifiPcClient
import com.nic.lgpower.devices.pc.WifiPcDiscovery
import com.nic.lgpower.devices.pc.WifiPcProto
import com.nic.lgpower.devices.roku.RokuClient
import com.nic.lgpower.devices.roku.RokuDiscovery
import com.nic.lgpower.devices.samsung.SamsungDiscovery
import com.nic.lgpower.devices.samsung.SamsungProto
import com.nic.lgpower.devices.smarthome.SmartDiscoveredDevice
import com.nic.lgpower.devices.smarthome.HomeAssistantDriver
import com.nic.lgpower.devices.smarthome.HomeAssistantProto
import com.nic.lgpower.devices.smarthome.SmartDriverRegistry
import com.nic.lgpower.devices.smarthome.SmartHomeStore
import com.nic.lgpower.devices.smarthome.YeelightDriver
import com.nic.lgpower.devices.smarthome.YeelightProto
import com.nic.lgpower.ui.smarthome.SmartHomeUi
import com.nic.lgpower.ui.smarthome.showHomeAssistantConnectDialog
import com.nic.lgpower.devices.webos.WebOsClient
import com.nic.lgpower.devices.webos.WebOsDiscovery
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.settings.SettingsBackupUi
import com.nic.lgpower.ui.theme.ColorUtil
import com.nic.lgpower.ui.theme.SystemBars
import com.nic.lgpower.ui.theme.ThemeConfig
import com.nic.lgpower.ui.theme.ThemeManager
import com.nic.lgpower.ui.views.showWarningSheet
import com.nic.lgpower.ui.setup.SetupActivity.DiscoveredDevice
import com.nic.lgpower.ui.setup.SetupActivity.Screen


/** Network device discovery (SSDP/mDNS/UDP), results list, manual IP entry, and Smart Lights entry. */

/** Formats media-app names like `"Jellyfin (HomeServer)"` / `"Plex (Shield)"` (matching Kodi). */
internal fun formatMediaAppName(brand: String, rawName: String?): String =
    com.nic.lgpower.devices.common.DiscoveryFormatting.formatMediaAppName(brand, rawName)

private fun DiscoveredDevice.stableKey(): String = "$type|$ip"

// ── Discovery ─────────────────────────────────────────────────────────────

internal fun SetupActivity.startDiscovery() {
    val scanGen = discoveryGen.incrementAndGet()
    shownDiscoveryKeys.clear()
    shownDiscoveryCard = null
    showScreen(Screen.SEARCHING)
    AppExecutors.discovery {
        val isCancelled: () -> Boolean = {
            discoveryGen.get() != scanGen || isFinishing || isDestroyed
        }
        val accumulator = com.nic.lgpower.devices.common.DiscoveryAccumulator<DiscoveredDevice>(
            keyOf = { it.stableKey() },
            ipOf = { it.ip },
            typeOf = { it.type },
        )
        val kodiFound = java.util.concurrent.ConcurrentHashMap<String, com.nic.lgpower.devices.kodi.KodiDiscovery.FoundKodi>()
        val plexFound = java.util.concurrent.ConcurrentHashMap<String, com.nic.lgpower.devices.plex.PlexDiscovery.FoundPlex>()
        val jellyfinFound = java.util.concurrent.ConcurrentHashMap<String, com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin>()
        val jellyfinSeenIds = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val seenWebOsIps = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val seenSamsungIps = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val seenRokuIps = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val seenShieldIps = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val seenVizioIps = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val seenFireTvIps = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val phase1Hosts = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val scanFinished = java.util.concurrent.atomic.AtomicBoolean(false)

        fun publishSnapshot(scanning: Boolean) {
            if (isCancelled()) return
            val snapshot = accumulator.snapshot()
            if (scanning && snapshot.isEmpty()) return
            runOnUiThread {
                if (!isCancelled() &&
                    (currentScreen == Screen.SEARCHING || currentScreen == Screen.TV_LIST)
                ) {
                    showTvList(snapshot, scanning = scanning)
                }
            }
        }

        fun recordDevices(items: List<DiscoveredDevice>, replaceFireTvIp: Boolean = false) {
            if (isCancelled()) return
            if (accumulator.record(items, replaceFireTvIp = replaceFireTvIp)) {
                publishSnapshot(scanning = !scanFinished.get())
            }
        }

        fun noteHost(rawAddr: String) {
            val h = com.nic.lgpower.core.network.LanHostValidator.sanitizeHost(rawAddr)
            if (h.isNotBlank() && com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(h)) {
                phase1Hosts.add(h)
            }
        }

        fun recordJellyfinItems(items: List<com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin>) {
            val fresh = ArrayList<DiscoveredDevice>()
            for (j in com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.deduplicateByServerId(items)) {
                val sid = j.serverId.trim()
                if (sid.isNotEmpty() && !jellyfinSeenIds.add(sid)) continue
                if (jellyfinFound.putIfAbsent(j.address, j) == null) {
                    noteHost(j.address)
                    fresh.add(
                        DiscoveredDevice(
                            j.address,
                            formatMediaAppName("Jellyfin", j.name),
                            sid.ifBlank { null },
                            TvStore.TYPE_JELLYFIN,
                        ),
                    )
                }
            }
            if (fresh.isNotEmpty()) recordDevices(fresh)
        }

        // ── Phase 1: Zero-storm multicast / SSDP / mDNS / UDP broadcast probes ──
        // Each brand skips its independent /24 TCP sweep so we never flood the Wi-Fi router with
        // 9 simultaneous 254-host SYN storms.
        val phase1Latch = java.util.concurrent.CountDownLatch(12)
        fun launchPhase1(block: () -> Unit) {
            AppExecutors.discovery {
                try {
                    if (!isCancelled()) block()
                } finally {
                    phase1Latch.countDown()
                }
            }
        }
        launchPhase1 {
            val found = WebOsDiscovery.discoverDetailed(this, includeSubnetScan = false)
            found.forEach { seenWebOsIps.add(it.ip); noteHost(it.ip) }
            recordDevices(found.map { f ->
                f.udn?.let { udns[f.ip] = it }
                DiscoveredDevice(f.ip, "LG TV", f.udn, TvStore.TYPE_WEBOS)
            })
        }
        launchPhase1 {
            val found = SamsungDiscovery.discover(this, includeSubnetScan = false)
            found.forEach { seenSamsungIps.add(it.ip); noteHost(it.ip) }
            recordDevices(found.map { s ->
                samsungInfos[s.ip] = s.info
                val udn = s.info.udn.ifBlank { null }
                udn?.let { udns[s.ip] = it }
                DiscoveredDevice(s.ip, s.info.name.ifBlank { "Samsung TV" }, udn, TvStore.TYPE_SAMSUNG)
            })
        }
        launchPhase1 {
            val found = RokuDiscovery.discover(this, includeSubnetScan = false)
            found.forEach { seenRokuIps.add(it.ip); noteHost(it.ip) }
            recordDevices(found.map { r ->
                rokuInfos[r.ip] = r
                val udn = r.udn.ifBlank { null }
                udn?.let { udns[r.ip] = it }
                DiscoveredDevice(r.ip, r.name.ifBlank { "Roku" }, udn, TvStore.TYPE_ROKU)
            })
        }
        launchPhase1 {
            val found = ShieldDiscovery.discover(this, includeSubnetScan = false)
            found.forEach {
                seenShieldIps.add(it.ip)
                accumulator.markShieldFamilyIp(it.ip)
                noteHost(it.ip)
            }
            recordDevices(
                found.map { s ->
                    val type = if (s.isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_ANDROID_TV
                    val fallbackName = if (s.isShield) "NVIDIA Shield" else "Android TV"
                    DiscoveredDevice(s.ip, s.name ?: fallbackName, s.serviceName, type)
                },
                replaceFireTvIp = true,
            )
        }
        launchPhase1 {
            val found = com.nic.lgpower.devices.appletv.AppleTvDiscovery.discover(this)
            found.forEach { noteHost(it.ip) }
            recordDevices(found.map { a ->
                udns[a.hostPort] = a.serviceName
                DiscoveredDevice(a.hostPort, a.name, a.serviceName, TvStore.TYPE_APPLE_TV)
            })
        }
        launchPhase1 {
            val found = com.nic.lgpower.devices.sony.SonyDiscovery.discover(this)
            found.forEach { noteHost(it.ip) }
            recordDevices(found.map { s ->
                DiscoveredDevice(s.ip, s.name.ifBlank { "Sony Bravia" }, null, TvStore.TYPE_SONY)
            })
        }
        launchPhase1 {
            val found = com.nic.lgpower.devices.kodi.KodiDiscovery.discover(this, includeSubnetScan = false)
            found.forEach { kodiFound[it.ip] = it; noteHost(it.ip) }
            recordDevices(found.map { k ->
                DiscoveredDevice(k.ip, formatMediaAppName("Kodi", k.name), null, TvStore.TYPE_KODI)
            })
        }
        launchPhase1 {
            val found = com.nic.lgpower.devices.plex.PlexDiscovery.discover(this, includeSubnetScan = false)
            found.forEach { plexFound[it.address] = it; noteHost(it.address) }
            recordDevices(found.map { p ->
                if (p.resourceId.isNotBlank()) plexResourceIds[p.address] = p.resourceId
                DiscoveredDevice(
                    p.address,
                    formatMediaAppName("Plex", p.name),
                    p.resourceId.ifBlank { null },
                    TvStore.TYPE_PLEX,
                )
            })
        }
        launchPhase1 {
            val found = com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.discover(this, includeSubnetScan = false)
            recordJellyfinItems(found)
        }
        launchPhase1 {
            val found = WifiPcDiscovery.discover(this)
            found.forEach { accumulator.addCandidateHost(it.ip); noteHost(it.ip) }
            recordDevices(found.map { p ->
                val label = p.hostname.ifBlank { "PC" }
                if (p.mac.isNotBlank()) pcMacs[p.ip] = p.mac
                if (p.os.isNotBlank()) pcOses[p.ip] = p.os
                DiscoveredDevice(p.ip, label, null, TvStore.TYPE_WIFI_PC)
            })
        }
        launchPhase1 {
            val foundLights = SmartDriverRegistry.discoverAll(this, timeoutMs = 2200L)
            discoveredSmartLights = foundLights
            if (foundLights.isNotEmpty()) {
                val countLabel = resources.getQuantityString(R.plurals.setup_lights_found_count, foundLights.size, foundLights.size)
                recordDevices(listOf(DiscoveredDevice("lan", getString(R.string.setup_lights_row_title_fmt, countLabel), null, TvStore.TYPE_SMART_HOME)))
            }
        }
        launchPhase1 {
            val haHubs = HomeAssistantDriver.discoverHubs(this, timeoutMs = 2200L)
            haHubs.forEach { noteHost(it.endpoint.host) }
            if (haHubs.isNotEmpty()) {
                recordDevices(haHubs.map { hub ->
                    DiscoveredDevice(hub.endpoint.baseUrl, hub.name, null, TvStore.TYPE_SMART_HOME)
                })
            }
        }

        // ── Phase 2A: Single paced /24 live-host & Jellyfin-8096 sweep (48 sockets max) ──
        // Starts after a brief 250 ms stagger so Phase 1 multicast/UDP packets leave cleanly first.
        val sweepRef = java.util.concurrent.atomic.AtomicReference<com.nic.lgpower.devices.common.UnifiedLanScanner.LiveSweepResult>()
        val sweepLatch = java.util.concurrent.CountDownLatch(1)
        AppExecutors.discovery {
            try {
                runCatching { Thread.sleep(250L) }
                if (!isCancelled()) {
                    sweepRef.set(
                        com.nic.lgpower.devices.common.UnifiedLanScanner.sweepLiveHosts(
                            context = this,
                            primaryPort = com.nic.lgpower.devices.jellyfin.JellyfinProto.DEFAULT_PORT,
                            connectTimeoutMs = 340,
                            budgetMs = 3_600L,
                            isCancelled = isCancelled,
                        ),
                    )
                }
            } finally {
                sweepLatch.countDown()
            }
        }

        phase1Latch.await(6_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
        sweepLatch.await(4_200L, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (isCancelled()) return@discovery

        // ── Phase 3: Targeted multi-port verification on confirmed live hosts only ──
        val sweep = sweepRef.get()
        val allLiveHosts = LinkedHashSet<String>()
        sweep?.liveHosts?.let { allLiveHosts.addAll(it) }
        allLiveHosts.addAll(phase1Hosts)
        runCatching {
            TvStore.list(prefs).forEach { tv ->
                val h = tv.hostAddress
                if (h.isNotBlank() && com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(h)) {
                    allLiveHosts.add(h)
                }
            }
        }

        val multiPorts = intArrayOf(
            8096, 8097, 8098, 8099, // Jellyfin (default + multi-instance Docker ports)
            8080, 8081, 80, 8090,   // Kodi
            com.nic.lgpower.devices.plex.PlexProto.DEFAULT_PORT, // Plex (32500)
            ShieldDiscovery.REMOTE_PORT, // Shield / Android TV (6466) — checked before ADB 5555
            com.nic.lgpower.devices.firetv.FireTvProto.ADB_PORT, // Fire TV (5555)
            com.nic.lgpower.devices.vizio.VizioProto.PORT_PRIMARY, // Vizio (7345)
            3001,                   // LG webOS
            SamsungProto.PORT_WS,   // Samsung (8001)
            com.nic.lgpower.devices.roku.RokuProto.ECP_PORT, // Roku (8060)
        )
        val openByPort = com.nic.lgpower.devices.common.UnifiedLanScanner.probeOpenPortsOnHosts(
            context = this,
            hosts = allLiveHosts,
            ports = multiPorts,
            connectTimeoutMs = 350,
            budgetMs = 2_000L,
            isCancelled = isCancelled,
        ).toMutableMap()
        if (sweep != null && sweep.primaryOpenHosts.isNotEmpty()) {
            val merged = LinkedHashSet<String>(openByPort[8096].orEmpty())
            merged.addAll(sweep.primaryOpenHosts)
            openByPort[8096] = merged
        }
        if (isCancelled()) return@discovery

        // Shared ADB-5555 guard: always re-check Shield/Android TV port 6466 before classifying a
        // 5555-only host as generic Fire TV so an Android TV/Shield with ADB enabled is never mislabeled.
        fun verifyFireTvOrShield(host: String) {
            if (host in seenShieldIps) return
            val net = com.nic.lgpower.core.network.LanNetwork.networkForTarget(this, host)
            val hasShieldPort = com.nic.lgpower.devices.common.UnifiedLanScanner.probeTcp(
                network = net,
                host = host,
                port = ShieldDiscovery.REMOTE_PORT,
                timeoutMs = 300,
            ) == com.nic.lgpower.devices.common.UnifiedLanScanner.ConnectOutcome.OPEN
            if (hasShieldPort) {
                if (seenShieldIps.add(host)) {
                    val s = ShieldDiscovery.probeHost(this, host)
                    accumulator.markShieldFamilyIp(s.ip)
                    val type = if (s.isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_ANDROID_TV
                    val fallbackName = if (s.isShield) "NVIDIA Shield" else "Android TV"
                    recordDevices(listOf(DiscoveredDevice(s.ip, s.name ?: fallbackName, s.serviceName, type)), replaceFireTvIp = true)
                }
            } else if (host !in seenShieldIps && seenFireTvIps.add(host)) {
                recordDevices(listOf(DiscoveredDevice(host, "Fire TV", null, TvStore.TYPE_FIRE_TV)))
            }
        }

        // Verify Jellyfin endpoints in their own fast batch BEFORE the general brand batch so:
        // 1) dual-NIC servers (e.g. Ethernet .169 + Wi-Fi .170 with identical serverId) are
        //    deduplicated deterministically together via `deduplicateByServerId`, and
        // 2) slow Vizio/Roku/Kodi probes cannot delay or time out fast Jellyfin HTTP probes.
        val jfEndpoints = ArrayList<String>()
        for (port in com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.EXTRA_PORTS) {
            for (host in openByPort[port].orEmpty()) {
                val formatted = com.nic.lgpower.devices.jellyfin.JellyfinProto.Endpoint(host = host, port = port).formatted()
                if (!jellyfinFound.containsKey(formatted)) jfEndpoints.add(formatted)
            }
        }
        if (jfEndpoints.isNotEmpty() && !isCancelled()) {
            val jfClient = com.nic.lgpower.devices.jellyfin.JellyfinClient(this)
            val verifiedJellyfin = java.util.Collections.synchronizedList(
                ArrayList<com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin>(),
            )
            AppExecutors.runParallel(jfEndpoints.sorted(), timeoutMs = 1_500L, maxConcurrency = 16) { addr ->
                if (isCancelled()) return@runParallel
                val info = jfClient.probePublicInfo(addr) ?: return@runParallel
                verifiedJellyfin.add(
                    com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin(
                        address = addr,
                        name = info.first,
                        serverId = info.second,
                    ),
                )
            }
            if (verifiedJellyfin.isNotEmpty() && !isCancelled()) {
                recordJellyfinItems(synchronized(verifiedJellyfin) { verifiedJellyfin.toList() })
            }
        }

        // Verify remaining open brand ports in a single flat parallel pass (never nesting
        // runParallel inside a scan-pool worker, avoiding pool starvation/deadlock).
        val verifyTasks = ArrayList<() -> Unit>()

        // Kodi (multi-port per host)
        for (port in intArrayOf(8080, 8081, 80, 8090)) {
            for (host in openByPort[port].orEmpty()) {
                val addr = com.nic.lgpower.devices.kodi.KodiProto.formatAddress(host, port)
                if (kodiFound.containsKey(addr)) continue
                verifyTasks.add {
                    com.nic.lgpower.devices.kodi.KodiDiscovery.probe(this, addr)?.let { hit ->
                        if (kodiFound.putIfAbsent(hit.ip, hit) == null) {
                            recordDevices(listOf(DiscoveredDevice(hit.ip, formatMediaAppName("Kodi", hit.name), null, TvStore.TYPE_KODI)))
                        }
                    }
                }
            }
        }

        // Plex
        for (host in openByPort[com.nic.lgpower.devices.plex.PlexProto.DEFAULT_PORT].orEmpty()) {
            val alreadyPlex = plexFound.keys.any {
                com.nic.lgpower.core.network.LanHostValidator.sanitizeHost(it) == host
            }
            if (alreadyPlex) continue
            verifyTasks.add {
                com.nic.lgpower.devices.plex.PlexDiscovery.probeHost(this, host)?.let { hit ->
                    if (plexFound.putIfAbsent(hit.address, hit) == null) {
                        if (hit.resourceId.isNotBlank()) plexResourceIds[hit.address] = hit.resourceId
                        recordDevices(
                            listOf(
                                DiscoveredDevice(
                                    hit.address,
                                    formatMediaAppName("Plex", hit.name),
                                    hit.resourceId.ifBlank { null },
                                    TvStore.TYPE_PLEX,
                                ),
                            ),
                        )
                    }
                }
            }
        }

        // Shield / Android TV (takes precedence over generic Fire TV on the same IP)
        for (host in openByPort[ShieldDiscovery.REMOTE_PORT].orEmpty()) {
            if (!seenShieldIps.add(host)) continue
            verifyTasks.add {
                val s = ShieldDiscovery.probeHost(this, host)
                accumulator.markShieldFamilyIp(s.ip)
                val type = if (s.isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_ANDROID_TV
                val fallbackName = if (s.isShield) "NVIDIA Shield" else "Android TV"
                recordDevices(listOf(DiscoveredDevice(s.ip, s.name ?: fallbackName, s.serviceName, type)), replaceFireTvIp = true)
            }
        }

        // Fire TV (on live hosts — re-verify port 6466 before classifying as Fire TV)
        for (host in openByPort[com.nic.lgpower.devices.firetv.FireTvProto.ADB_PORT].orEmpty()) {
            if (host in seenShieldIps) continue
            verifyTasks.add { verifyFireTvOrShield(host) }
        }

        // Vizio
        for (host in openByPort[com.nic.lgpower.devices.vizio.VizioProto.PORT_PRIMARY].orEmpty()) {
            if (!seenVizioIps.add(host)) continue
            verifyTasks.add {
                com.nic.lgpower.devices.vizio.VizioDiscovery.probe(this, host)?.let { v ->
                    recordDevices(listOf(DiscoveredDevice(v.ip, v.name.ifBlank { "Vizio TV" }, null, TvStore.TYPE_VIZIO)))
                }
            }
        }

        // LG webOS fallback (if SSDP was blocked)
        for (host in openByPort[3001].orEmpty()) {
            if (!seenWebOsIps.add(host)) continue
            verifyTasks.add {
                val udn = WebOsDiscovery.fingerprint(this, host)
                udn?.let { udns[host] = it }
                recordDevices(listOf(DiscoveredDevice(host, "LG TV", udn, TvStore.TYPE_WEBOS)))
            }
        }

        // Samsung fallback (if SSDP was blocked)
        for (host in openByPort[SamsungProto.PORT_WS].orEmpty()) {
            if (!seenSamsungIps.add(host)) continue
            verifyTasks.add {
                SamsungDiscovery.probe(this, host)?.let { s ->
                    samsungInfos[s.ip] = s.info
                    val udn = s.info.udn.ifBlank { null }
                    udn?.let { udns[s.ip] = it }
                    recordDevices(listOf(DiscoveredDevice(s.ip, s.info.name.ifBlank { "Samsung TV" }, udn, TvStore.TYPE_SAMSUNG)))
                }
            }
        }

        // Roku fallback (if SSDP was blocked)
        for (host in openByPort[com.nic.lgpower.devices.roku.RokuProto.ECP_PORT].orEmpty()) {
            if (!seenRokuIps.add(host)) continue
            verifyTasks.add {
                RokuDiscovery.probe(this, host)?.let { r ->
                    rokuInfos[r.ip] = r
                    val udn = r.udn.ifBlank { null }
                    udn?.let { udns[r.ip] = it }
                    recordDevices(listOf(DiscoveredDevice(r.ip, r.name.ifBlank { "Roku" }, udn, TvStore.TYPE_ROKU)))
                }
            }
        }

        if (verifyTasks.isNotEmpty() && !isCancelled()) {
            AppExecutors.runParallel(verifyTasks, timeoutMs = 2_600L, maxConcurrency = 16) { task ->
                if (!isCancelled()) task()
            }
        }

        // ── Phase 2B: Unified paced stealth-firewall fallback on non-live IPs ──
        // Covers every TCP-discoverable brand (Shield/Android TV, Fire TV, Vizio, LG webOS,
        // Samsung, Roku, Kodi, Plex) in a single socket-capped sweep so hosts that drop SYNs on
        // closed port 8096 AND sit behind multicast-blocking routers are still found cleanly.
        val subnets = sweep?.scannedSubnets?.takeIf { it.isNotEmpty() }
            ?: com.nic.lgpower.devices.common.UnifiedLanScanner.collectSubnets(this, lanOnly = false)
        if (subnets.isNotEmpty() && !isCancelled()) {
            val fallbackPorts = intArrayOf(
                ShieldDiscovery.REMOTE_PORT,                             // Shield / Android TV (6466)
                com.nic.lgpower.devices.firetv.FireTvProto.ADB_PORT,     // Fire TV (5555)
                com.nic.lgpower.devices.vizio.VizioProto.PORT_PRIMARY,   // Vizio (7345)
                3001,                                                    // LG webOS
                SamsungProto.PORT_WS,                                    // Samsung (8001)
                com.nic.lgpower.devices.roku.RokuProto.ECP_PORT,         // Roku (8060)
                com.nic.lgpower.devices.kodi.KodiProto.DEFAULT_PORT,     // Kodi (8080)
                com.nic.lgpower.devices.plex.PlexProto.DEFAULT_PORT,     // Plex (32500)
            )
            val fallbackOpen = com.nic.lgpower.devices.common.UnifiedLanScanner.sweepRemainingHostsForPorts(
                subnets = subnets,
                ports = fallbackPorts,
                excludeHosts = allLiveHosts,
                connectTimeoutMs = 200,
                perSubnetBudgetMs = 8_600L,
                maxConcurrency = 56,
                isCancelled = isCancelled,
            )
            val fallbackTasks = ArrayList<() -> Unit>()

            // Shield / Android TV first so it always takes precedence over ADB port 5555.
            val shieldFallbackHosts = fallbackOpen[ShieldDiscovery.REMOTE_PORT].orEmpty()
            for (host in shieldFallbackHosts.sorted()) {
                if (!seenShieldIps.add(host)) continue
                fallbackTasks.add {
                    val s = ShieldDiscovery.probeHost(this, host)
                    accumulator.markShieldFamilyIp(s.ip)
                    val type = if (s.isShield) TvStore.TYPE_SHIELD else TvStore.TYPE_ANDROID_TV
                    val fallbackName = if (s.isShield) "NVIDIA Shield" else "Android TV"
                    recordDevices(listOf(DiscoveredDevice(s.ip, s.name ?: fallbackName, s.serviceName, type)), replaceFireTvIp = true)
                }
            }

            // Fire TV (5555) — uses shared Shield-6466 re-check guard before labeling as Fire TV.
            for (host in fallbackOpen[com.nic.lgpower.devices.firetv.FireTvProto.ADB_PORT].orEmpty().sorted()) {
                if (host in seenShieldIps || host in shieldFallbackHosts) continue
                fallbackTasks.add { verifyFireTvOrShield(host) }
            }

            // Vizio
            for (host in fallbackOpen[com.nic.lgpower.devices.vizio.VizioProto.PORT_PRIMARY].orEmpty().sorted()) {
                if (!seenVizioIps.add(host)) continue
                fallbackTasks.add {
                    com.nic.lgpower.devices.vizio.VizioDiscovery.probe(this, host)?.let { v ->
                        recordDevices(listOf(DiscoveredDevice(v.ip, v.name.ifBlank { "Vizio TV" }, null, TvStore.TYPE_VIZIO)))
                    }
                }
            }

            // LG webOS
            for (host in fallbackOpen[3001].orEmpty().sorted()) {
                if (!seenWebOsIps.add(host)) continue
                fallbackTasks.add {
                    val udn = WebOsDiscovery.fingerprint(this, host)
                    udn?.let { udns[host] = it }
                    recordDevices(listOf(DiscoveredDevice(host, "LG TV", udn, TvStore.TYPE_WEBOS)))
                }
            }

            // Samsung
            for (host in fallbackOpen[SamsungProto.PORT_WS].orEmpty().sorted()) {
                if (!seenSamsungIps.add(host)) continue
                fallbackTasks.add {
                    SamsungDiscovery.probe(this, host)?.let { s ->
                        samsungInfos[s.ip] = s.info
                        val udn = s.info.udn.ifBlank { null }
                        udn?.let { udns[s.ip] = it }
                        recordDevices(listOf(DiscoveredDevice(s.ip, s.info.name.ifBlank { "Samsung TV" }, udn, TvStore.TYPE_SAMSUNG)))
                    }
                }
            }

            // Roku
            for (host in fallbackOpen[com.nic.lgpower.devices.roku.RokuProto.ECP_PORT].orEmpty().sorted()) {
                if (!seenRokuIps.add(host)) continue
                fallbackTasks.add {
                    RokuDiscovery.probe(this, host)?.let { r ->
                        rokuInfos[r.ip] = r
                        val udn = r.udn.ifBlank { null }
                        udn?.let { udns[r.ip] = it }
                        recordDevices(listOf(DiscoveredDevice(r.ip, r.name.ifBlank { "Roku" }, udn, TvStore.TYPE_ROKU)))
                    }
                }
            }

            // Kodi
            for (host in fallbackOpen[com.nic.lgpower.devices.kodi.KodiProto.DEFAULT_PORT].orEmpty().sorted()) {
                val addr = com.nic.lgpower.devices.kodi.KodiProto.formatAddress(host, com.nic.lgpower.devices.kodi.KodiProto.DEFAULT_PORT)
                if (kodiFound.containsKey(addr)) continue
                fallbackTasks.add {
                    com.nic.lgpower.devices.kodi.KodiDiscovery.probe(this, addr)?.let { hit ->
                        if (kodiFound.putIfAbsent(hit.ip, hit) == null) {
                            recordDevices(listOf(DiscoveredDevice(hit.ip, formatMediaAppName("Kodi", hit.name), null, TvStore.TYPE_KODI)))
                        }
                    }
                }
            }

            // Plex
            for (host in fallbackOpen[com.nic.lgpower.devices.plex.PlexProto.DEFAULT_PORT].orEmpty().sorted()) {
                val alreadyPlex = plexFound.keys.any {
                    com.nic.lgpower.core.network.LanHostValidator.sanitizeHost(it) == host
                }
                if (alreadyPlex) continue
                fallbackTasks.add {
                    com.nic.lgpower.devices.plex.PlexDiscovery.probeHost(this, host)?.let { hit ->
                        if (plexFound.putIfAbsent(hit.address, hit) == null) {
                            if (hit.resourceId.isNotBlank()) plexResourceIds[hit.address] = hit.resourceId
                            recordDevices(
                                listOf(
                                    DiscoveredDevice(
                                        hit.address,
                                        formatMediaAppName("Plex", hit.name),
                                        hit.resourceId.ifBlank { null },
                                        TvStore.TYPE_PLEX,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }

            if (fallbackTasks.isNotEmpty() && !isCancelled()) {
                AppExecutors.runParallel(fallbackTasks, timeoutMs = 2_400L, maxConcurrency = 16) { task ->
                    if (!isCancelled()) task()
                }
            }
        }

        scanFinished.set(true)
        publishSnapshot(scanning = false)
    }
}

internal fun SetupActivity.showTvList(devices: List<DiscoveredDevice>, scanning: Boolean = false) {
    showScreen(Screen.TV_LIST)
    val theme = ThemeManager.getActiveTheme(this)
    val d = resources.displayMetrics.density

    val label = findViewById<TextView>(R.id.tv_list_label)
    label.setTextColor(theme.sectionLabel)

    val container = findViewById<LinearLayout>(R.id.tv_items_container)
    val noTvs = findViewById<View>(R.id.no_tvs_layout)

    if (devices.isEmpty()) {
        label.text = ""
        noTvs.visibility = View.VISIBLE
        shownDiscoveryKeys.clear()
        shownDiscoveryCard = null
        container.removeAllViews()
        applyButton(
            findViewById(R.id.btn_search_again), theme,
            accent = false
        )
        findViewById<View>(R.id.btn_search_again).setOnClickListener { startDiscovery() }
        return
    }

    label.isAllCaps = true
    label.text = if (scanning) {
        getString(R.string.setup_devices_scanning)
    } else {
        resources.getQuantityString(R.plurals.setup_devices_found, devices.size, devices.size)
    }
    noTvs.visibility = View.GONE

    fun buildDeviceRow(dev: DiscoveredDevice): LinearLayout {
        val already = if (dev.type == TvStore.TYPE_SMART_HOME) null else TvStore.match(prefs, dev.ip, dev.udn, dev.type)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = already == null; isFocusable = already == null
            alpha = if (already == null) 1f else 0.55f
            setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (60 * d).toInt()
            )
            if (already == null) {
                com.nic.lgpower.ui.views.UiKit.applyRipple(this, theme, radiusDp = 0f)
                setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    // Freeze the scan immediately on tap so late arrivals can't interfere or double-trigger
                    discoveryGen.incrementAndGet()
                    val isHaHub = dev.type == TvStore.TYPE_SMART_HOME &&
                        (dev.ip.startsWith("http://") || dev.ip.startsWith("https://"))
                    when (dev.type) {
                        TvStore.TYPE_SMART_HOME -> if (isHaHub) openHomeAssistantSetup(dev.ip) else openSmartLightsSetup(discoveredSmartLights)
                        TvStore.TYPE_SAMSUNG -> selectSamsung(dev.ip, dev.name)
                        TvStore.TYPE_ROKU -> selectRoku(dev.ip, dev.name)
                        TvStore.TYPE_FIRE_TV -> selectFireTv(dev.ip, dev.name)
                        TvStore.TYPE_APPLE_TV -> selectAppleTv(dev.ip, dev.name)
                        TvStore.TYPE_VIZIO -> selectVizio(dev.ip, dev.name)
                        TvStore.TYPE_SONY -> selectSony(dev.ip, dev.name)
                        TvStore.TYPE_KODI -> selectKodi(dev.ip, dev.name)
                        TvStore.TYPE_PLEX -> selectPlex(dev.ip, dev.name)
                        TvStore.TYPE_JELLYFIN -> selectJellyfin(dev.ip, dev.name)
                        TvStore.TYPE_SHIELD -> selectShield(dev.ip, dev.name, TvStore.TYPE_SHIELD)
                        TvStore.TYPE_ANDROID_TV -> selectShield(dev.ip, dev.name, TvStore.TYPE_ANDROID_TV)
                        TvStore.TYPE_WIFI_PC -> selectWifiPc(dev.ip, dev.name)
                        else -> selectTv(dev.ip)
                    }
                }
            }
        }
        val isHaHubRow = dev.type == TvStore.TYPE_SMART_HOME &&
            (dev.ip.startsWith("http://") || dev.ip.startsWith("https://"))
        val typeTag = when (dev.type) {
            TvStore.TYPE_SMART_HOME -> if (isHaHubRow) "Home Assistant" else "Yeelight LAN"
            TvStore.TYPE_SAMSUNG -> "Samsung TV"
            TvStore.TYPE_ROKU -> if (rokuInfos[dev.ip]?.isTv == true) "Roku TV" else "Roku"
            TvStore.TYPE_FIRE_TV -> "Amazon Fire TV"
            TvStore.TYPE_APPLE_TV -> "Apple TV (Beta)"
            TvStore.TYPE_VIZIO -> "Vizio SmartCast TV"
            TvStore.TYPE_SONY -> "Sony Bravia TV"
            TvStore.TYPE_KODI -> "Kodi Media Center"
            TvStore.TYPE_PLEX -> "Plex Player"
            TvStore.TYPE_JELLYFIN -> "Jellyfin Server"
            TvStore.TYPE_SHIELD -> "NVIDIA Shield"
            TvStore.TYPE_ANDROID_TV -> "Android TV / Google TV"
            TvStore.TYPE_WIFI_PC -> "Wi-Fi PC"
            else -> "LG TV"
        }
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@showTvList).apply {
                text = already?.name ?: dev.name
                textSize = 16f
                setTextColor(theme.primaryText)
            })
            addView(TextView(this@showTvList).apply {
                text = when {
                    dev.type == TvStore.TYPE_SMART_HOME && !isHaHubRow -> getString(R.string.setup_lights_row_sub_fmt, typeTag)
                    else -> "$typeTag · ${dev.ip}"
                }
                textSize = 13f
                setTextColor(theme.secondaryText)
            })
        })
        if (already != null) {
            row.addView(TextView(this).apply {
                text = getString(R.string.setup_device_already_added)
                textSize = 11.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(theme.secondaryText)
                background = com.nic.lgpower.ui.views.UiKit.roundedBg(
                    fillColor = theme.windowBg,
                    radiusPx = 99f * d,
                    strokeWidthPx = (1f * d).toInt(),
                    strokeColor = theme.btnGhostBorder,
                )
                setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            })
        }
        return row
    }

    fun appendRowToCard(card: LinearLayout, dev: DiscoveredDevice) {
        if (card.childCount > 0) {
            card.addView(View(this).apply {
                setBackgroundColor(theme.divider)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1
                ).also { it.marginStart = (16 * d).toInt() }
            })
        }
        card.addView(buildDeviceRow(dev))
    }

    // Never re-sort or tear down existing rows when new devices arrive — strictly append at the bottom
    // so an item the user is reaching to tap stays at the exact same position and touch never cancels.
    val existingCard = shownDiscoveryCard
    val canAppendOnly = existingCard != null &&
        existingCard.parent === container &&
        devices.size >= shownDiscoveryKeys.size &&
        shownDiscoveryKeys.indices.all { idx -> devices[idx].stableKey() == shownDiscoveryKeys[idx] }

    if (canAppendOnly) {
        for (i in shownDiscoveryKeys.size until devices.size) {
            val dev = devices[i]
            appendRowToCard(existingCard, dev)
            shownDiscoveryKeys.add(dev.stableKey())
        }
        return
    }

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(theme.surfaceBg)
            cornerRadius = 14 * d
        }
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }
    shownDiscoveryKeys.clear()
    devices.forEach { dev ->
        appendRowToCard(card, dev)
        shownDiscoveryKeys.add(dev.stableKey())
    }
    shownDiscoveryCard = card

    container.removeAllViews()
    container.addView(card)
}

internal fun SetupActivity.setupManualEntry(theme: ThemeConfig, d: Float) {
    val toggle = findViewById<android.widget.Button>(R.id.btn_manual_ip)
    val card = findViewById<LinearLayout>(R.id.manual_ip_card)
    val field = findViewById<android.widget.EditText>(R.id.edit_manual_ip)
    val connect = findViewById<android.widget.Button>(R.id.btn_manual_connect)
    val btnTv = findViewById<android.widget.Button>(R.id.btn_manual_type_tv)
    val btnSamsung = findViewById<android.widget.Button>(R.id.btn_manual_type_samsung)
    val btnRoku = findViewById<android.widget.Button>(R.id.btn_manual_type_roku)
    val btnAndroidTv = findViewById<android.widget.Button>(R.id.btn_manual_type_android_tv)
    val btnFireTv = findViewById<android.widget.Button>(R.id.btn_manual_type_fire_tv)
    val btnVizio = findViewById<android.widget.Button>(R.id.btn_manual_type_vizio)
    val btnSony = findViewById<android.widget.Button>(R.id.btn_manual_type_sony)
    val btnKodi = findViewById<android.widget.Button>(R.id.btn_manual_type_kodi)
    val btnPlex = findViewById<android.widget.Button>(R.id.btn_manual_type_plex)
    val btnJellyfin = findViewById<android.widget.Button>(R.id.btn_manual_type_jellyfin)
    val btnShield = findViewById<android.widget.Button>(R.id.btn_manual_type_shield)
    val btnAppleTv = findViewById<android.widget.Button>(R.id.btn_manual_type_apple_tv)
    val btnWifiPc = findViewById<android.widget.Button>(R.id.btn_manual_type_wifi_pc)
    val btnLights = findViewById<android.widget.Button>(R.id.btn_manual_type_lights)
    val hint = findViewById<TextView>(R.id.manual_ip_hint)
    val pcServerLink = TextView(this).apply {
        text = getString(R.string.setup_get_pc_server_link)
        textSize = 12.5f
        setTextColor(theme.btnAccentBg)
        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        setPadding(0, (8 * d).toInt(), 0, (4 * d).toInt())
        visibility = View.GONE
        setOnClickListener {
            runCatching {
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/wikid24/TVPower/releases/latest"),
                    )
                )
            }
        }
    }
    val hintIdx = card.indexOfChild(hint)
    if (hintIdx >= 0) card.addView(pcServerLink, hintIdx + 1)

    fun refreshManualType() {
        applyButton(btnTv, theme, accent = manualType == TvStore.TYPE_WEBOS)
        applyButton(btnSamsung, theme, accent = manualType == TvStore.TYPE_SAMSUNG)
        applyButton(btnRoku, theme, accent = manualType == TvStore.TYPE_ROKU)
        applyButton(btnAndroidTv, theme, accent = manualType == TvStore.TYPE_ANDROID_TV)
        applyButton(btnFireTv, theme, accent = manualType == TvStore.TYPE_FIRE_TV)
        applyButton(btnVizio, theme, accent = manualType == TvStore.TYPE_VIZIO)
        applyButton(btnSony, theme, accent = manualType == TvStore.TYPE_SONY)
        applyButton(btnKodi, theme, accent = manualType == TvStore.TYPE_KODI)
        applyButton(btnPlex, theme, accent = manualType == TvStore.TYPE_PLEX)
        applyButton(btnJellyfin, theme, accent = manualType == TvStore.TYPE_JELLYFIN)
        applyButton(btnShield, theme, accent = manualType == TvStore.TYPE_SHIELD)
        applyButton(btnAppleTv, theme, accent = manualType == TvStore.TYPE_APPLE_TV)
        applyButton(btnWifiPc, theme, accent = manualType == TvStore.TYPE_WIFI_PC)
        applyButton(btnLights, theme, accent = manualType == TvStore.TYPE_SMART_HOME)
        when (manualType) {
            TvStore.TYPE_KODI -> {
                field.hint = "192.168.1.x or 192.168.1.x:8080"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.:")
            }
            TvStore.TYPE_PLEX -> {
                field.hint = "192.168.1.x or 192.168.1.x:32500"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.:")
            }
            TvStore.TYPE_JELLYFIN -> {
                field.hint = "192.168.1.x or 192.168.1.x:8096"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.:")
            }
            TvStore.TYPE_APPLE_TV -> {
                field.hint = "192.168.1.x or 192.168.1.x:49152"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.:")
            }
            TvStore.TYPE_SMART_HOME -> {
                field.hint = "192.168.1.x or 192.168.1.x:8123"
                field.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            }
            else -> {
                field.hint = "192.168.1.x"
                field.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.")
            }
        }
        field.error = null
        hint.text = getString(when (manualType) {
            TvStore.TYPE_SMART_HOME -> R.string.setup_manual_hint_lights
            TvStore.TYPE_SAMSUNG -> R.string.setup_manual_hint_samsung
            TvStore.TYPE_ROKU -> R.string.setup_manual_hint_roku
            TvStore.TYPE_ANDROID_TV -> R.string.setup_manual_hint_android_tv
            TvStore.TYPE_FIRE_TV -> R.string.setup_manual_hint_fire_tv
            TvStore.TYPE_VIZIO -> R.string.setup_manual_hint_vizio
            TvStore.TYPE_SONY -> R.string.setup_manual_hint_sony
            TvStore.TYPE_KODI -> R.string.setup_manual_hint_kodi
            TvStore.TYPE_PLEX -> R.string.setup_manual_hint_plex
            TvStore.TYPE_JELLYFIN -> R.string.setup_manual_hint_jellyfin
            TvStore.TYPE_SHIELD -> R.string.setup_manual_hint_shield
            TvStore.TYPE_APPLE_TV -> R.string.setup_manual_hint_apple_tv
            TvStore.TYPE_WIFI_PC -> R.string.setup_manual_hint_wifi_pc
            else -> R.string.setup_manual_ip_help
        })
        pcServerLink.visibility = if (manualType == TvStore.TYPE_WIFI_PC) View.VISIBLE else View.GONE
    }
    refreshManualType()
    btnTv.setOnClickListener { manualType = TvStore.TYPE_WEBOS; refreshManualType() }
    btnSamsung.setOnClickListener { manualType = TvStore.TYPE_SAMSUNG; refreshManualType() }
    btnRoku.setOnClickListener { manualType = TvStore.TYPE_ROKU; refreshManualType() }
    btnAndroidTv.setOnClickListener { manualType = TvStore.TYPE_ANDROID_TV; refreshManualType() }
    btnFireTv.setOnClickListener { manualType = TvStore.TYPE_FIRE_TV; refreshManualType() }
    btnVizio.setOnClickListener { manualType = TvStore.TYPE_VIZIO; refreshManualType() }
    btnSony.setOnClickListener { manualType = TvStore.TYPE_SONY; refreshManualType() }
    btnKodi.setOnClickListener { manualType = TvStore.TYPE_KODI; refreshManualType() }
    btnPlex.setOnClickListener { manualType = TvStore.TYPE_PLEX; refreshManualType() }
    btnJellyfin.setOnClickListener { manualType = TvStore.TYPE_JELLYFIN; refreshManualType() }
    btnShield.setOnClickListener { manualType = TvStore.TYPE_SHIELD; refreshManualType() }
    btnAppleTv.setOnClickListener { manualType = TvStore.TYPE_APPLE_TV; refreshManualType() }
    btnWifiPc.setOnClickListener { manualType = TvStore.TYPE_WIFI_PC; refreshManualType() }
    btnLights.setOnClickListener { manualType = TvStore.TYPE_SMART_HOME; refreshManualType() }

    applyButton(toggle, theme, accent = false)
    applyButton(connect, theme, accent = true)
    card.background = GradientDrawable().apply { setColor(theme.surfaceBg); cornerRadius = 14 * d }
    findViewById<TextView>(R.id.manual_ip_label).setTextColor(theme.sectionLabel)
    hint.setTextColor(theme.secondaryText)
    field.setTextColor(theme.primaryText)
    field.setHintTextColor(ColorUtil.withAlpha(theme.secondaryText, 0x78))
    field.background = GradientDrawable().apply {
        setColor(theme.windowBg); cornerRadius = 10 * d
        setStroke((1f * d).toInt(), theme.btnGhostBorder)
    }

    card.visibility = View.GONE
    toggle.visibility = View.VISIBLE
    toggle.setOnClickListener {
        toggle.visibility = View.GONE
        card.visibility = View.VISIBLE
        field.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        scrollToReveal(connect)
    }
    val go = {
        val ip = field.text.toString().trim()
        val validHost = when (manualType) {
            TvStore.TYPE_KODI -> com.nic.lgpower.devices.kodi.KodiProto.parseEndpoint(ip) != null
            TvStore.TYPE_PLEX -> com.nic.lgpower.devices.plex.PlexProto.parseEndpoint(ip) != null
            TvStore.TYPE_JELLYFIN -> com.nic.lgpower.devices.jellyfin.JellyfinProto.parseEndpoint(ip) != null
            TvStore.TYPE_APPLE_TV -> {
                val (h, p) = com.nic.lgpower.devices.appletv.AppleTvCredentialsStore.parseHostPort(ip)
                com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(h) && (p == 0 || p in 1..65535)
            }
            TvStore.TYPE_SMART_HOME -> HomeAssistantProto.parseEndpoint(ip) != null || com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)
            else -> com.nic.lgpower.core.network.LanHostValidator.isPrivateLanHost(ip)
        }
        if (validHost) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(field.windowToken, 0)
            when (manualType) {
                TvStore.TYPE_SMART_HOME -> addManualSmartLight(ip, field)
                TvStore.TYPE_SAMSUNG -> selectSamsung(ip, null)
                TvStore.TYPE_ROKU -> selectRoku(ip, null)
                TvStore.TYPE_FIRE_TV -> selectFireTv(ip, null)
                TvStore.TYPE_APPLE_TV -> selectAppleTv(ip, null)
                TvStore.TYPE_VIZIO -> selectVizio(ip, null)
                TvStore.TYPE_SONY -> selectSony(ip, null)
                TvStore.TYPE_KODI -> selectKodi(ip, null)
                TvStore.TYPE_PLEX -> selectPlex(ip, null)
                TvStore.TYPE_JELLYFIN -> selectJellyfin(ip, null)
                TvStore.TYPE_ANDROID_TV -> selectShield(ip, null, TvStore.TYPE_ANDROID_TV)
                TvStore.TYPE_SHIELD -> selectShield(ip, null, TvStore.TYPE_SHIELD)
                TvStore.TYPE_WIFI_PC -> selectWifiPc(ip, null)
                else -> selectTv(ip)
            }
        } else {
            val portAllowed = manualType == TvStore.TYPE_KODI ||
                manualType == TvStore.TYPE_PLEX ||
                manualType == TvStore.TYPE_JELLYFIN ||
                manualType == TvStore.TYPE_APPLE_TV ||
                manualType == TvStore.TYPE_SMART_HOME
            field.error = getString(if (portAllowed) R.string.setup_err_valid_lan_ip_port else R.string.setup_err_valid_ipv4)
        }
    }
    connect.setOnClickListener { go() }
    field.setOnEditorActionListener { _, _, _ -> go(); true }
}

internal fun SetupActivity.openHomeAssistantSetup(serverUrl: String?) {
    if (addCancelled) return
    val profile = SmartHomeStore.ensureLightsProfile(prefs, "Smart Home")
    SmartHomeUi.showHomeAssistantConnectDialog(
        activity = this,
        prefs = prefs,
        profileId = profile.id,
        initialServerUrl = serverUrl,
        onSaved = {
            if (addCancelled || isFinishing || isDestroyed) return@showHomeAssistantConnectDialog
            showPairingScreen("Home Assistant", connecting = false, deviceType = TvStore.TYPE_SMART_HOME)
            showSuccess("lan", TvStore.TYPE_SMART_HOME, profile.name, alreadySavedDevice = profile)
        },
    )
}

internal fun SetupActivity.openSmartLightsSetup(found: List<SmartDiscoveredDevice>) {
    if (addCancelled) return
    val profile = SmartHomeStore.ensureLightsProfile(prefs, "Smart Home")
    if (found.isNotEmpty()) {
        SmartHomeStore.upsertDevices(prefs, profile.id, found.map { it.device })
        Toast.makeText(
            this,
            resources.getQuantityString(R.plurals.lights_added_count, found.size, found.size),
            Toast.LENGTH_SHORT,
        ).show()
    }
    showPairingScreen("Yeelight LAN", connecting = false, deviceType = TvStore.TYPE_SMART_HOME)
    showSuccess("lan", TvStore.TYPE_SMART_HOME, profile.name, alreadySavedDevice = profile)
}

internal fun SetupActivity.addManualSmartLight(ip: String, field: android.widget.EditText) {
    val clean = ip.trim()
    val looksLikeHa = clean.contains("://") || clean.contains(':') || !YeelightProto.isPrivateIpv4(clean)
    if (looksLikeHa && HomeAssistantProto.parseEndpoint(clean) != null) {
        openHomeAssistantSetup(clean)
        return
    }
    if (!YeelightProto.isPrivateIpv4(clean)) {
        field.error = getString(R.string.setup_err_local_lan_ipv4)
        return
    }
    Toast.makeText(this, getString(R.string.setup_connecting_yeelight_fmt, clean), Toast.LENGTH_SHORT).show()
    AppExecutors.io {
        YeelightDriver.bindContext(this)
        val probed = YeelightDriver.probeManual(clean)
        runOnUiThread {
            if (addCancelled || isFinishing || isDestroyed) return@runOnUiThread
            if (probed != null) {
                openSmartLightsSetup(listOf(probed))
            } else {
                field.error = getString(R.string.lights_err_no_yeelight_fmt, clean)
            }
        }
    }
}

