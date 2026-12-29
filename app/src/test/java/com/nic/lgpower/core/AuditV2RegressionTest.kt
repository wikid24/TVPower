package com.nic.lgpower.core

import com.nic.lgpower.core.network.LanHostValidator
import com.nic.lgpower.core.update.AppUpdater
import com.nic.lgpower.devices.plex.PlexClient
import com.nic.lgpower.devices.plex.PlexProto
import com.nic.lgpower.devices.smarthome.HomeAssistantDriver
import com.nic.lgpower.quickaccess.QuickAccessPrefs
import com.nic.lgpower.testutil.InMemorySharedPreferences
import com.nic.lgpower.ui.theme.ThemeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Regression tests for Audit v2 & v3 remediation (crypto, backup, discovery, networking, executors). */
class AuditV2RegressionTest {

    @Test
    fun lanHostValidator_acceptsValidPrivateIpv6AndRejectsNineGroupCompression() {
        assertTrue(LanHostValidator.isPrivateLanHost("::1"))
        assertTrue(LanHostValidator.isPrivateLanHost("0:0:0:0:0:0:0:1"))
        assertTrue(LanHostValidator.isPrivateLanHost("0::1"))
        assertTrue(LanHostValidator.isPrivateLanHost("fe80::1"))
        assertTrue(LanHostValidator.isPrivateLanHost("febf::1234"))
        assertTrue(LanHostValidator.isPrivateLanHost("fd7a:115c:a1e0::1"))
        assertFalse(LanHostValidator.isPrivateLanHost("fec0::1"))
        assertFalse(LanHostValidator.isPrivateLanHost("2001:4860:4860::8888"))
        // M3: `::` elides at least one group, so 8 explicit groups + `::` is invalid
        assertFalse(LanHostValidator.isPrivateLanHost("fe80::1:2:3:4:5:6:7"))
        assertFalse(LanHostValidator.isPrivateLanHost("fd00:1:2:3:4::5:6:7"))
    }

    @Test
    fun appExecutors_concurrentForDeviceAndEvictNeverThrowsRejectedExecution() {
        val err = AtomicReference<Throwable?>()
        val tasks = 80
        val latch = CountDownLatch(tasks)
        val pool = Executors.newFixedThreadPool(4)
        try {
            repeat(tasks) { i ->
                pool.submit {
                    try {
                        AppExecutors.forDevice("dev_race_test") {
                            latch.countDown()
                        }
                        if (i % 5 == 0) {
                            AppExecutors.evictDeviceQueue("dev_race_test")
                        }
                    } catch (t: Throwable) {
                        err.compareAndSet(null, t)
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(null, err.get())
        } finally {
            pool.shutdownNow()
            AppExecutors.evictDeviceQueue("dev_race_test")
        }
    }

    @Test
    fun tvStore_nextDefaultNameUsesDeviceCapabilitiesPrefixes() {
        val prefs = InMemorySharedPreferences()
        assertEquals("LG TV", TvStore.nextDefaultName(prefs, TvStore.TYPE_WEBOS))
        assertEquals("Apple TV", TvStore.nextDefaultName(prefs, TvStore.TYPE_APPLE_TV))
        assertEquals("NVIDIA Shield", TvStore.nextDefaultName(prefs, TvStore.TYPE_SHIELD))
        assertEquals("PC", TvStore.nextDefaultName(prefs, TvStore.TYPE_WIFI_PC))
        assertEquals("Smart Home", TvStore.nextDefaultName(prefs, TvStore.TYPE_SMART_HOME))
    }

    @Test
    fun tvStore_readIsolatesSingleCorruptEntry() {
        val prefs = InMemorySharedPreferences()
        val raw = """[
            {"id":"tv1","name":"Living Room","ip":"192.168.1.10","type":"webos"},
            {"broken_missing_id":true},
            {"id":"tv2","name":"Bedroom","ip":"192.168.1.11","type":"roku"}
        ]"""
        prefs.edit().putString("tvs", raw).commit()
        TvStore.invalidateCache()
        val list = TvStore.list(prefs)
        assertEquals(2, list.size)
        assertEquals("tv1", list[0].id)
        assertEquals("tv2", list[1].id)
    }

    @Test
    fun settingsBackup_preservesShortcutsCleared_remoteExtrasConfigured_andBlocksSsrfAndDemoLeak() {
        // Verify canonical key names are registered in CRITICAL_*_KEYS
        assertTrue(AppLocaleManager.PREF_APP_LANGUAGE in SettingsBackup.CRITICAL_STRING_KEYS)
        assertTrue(ThemeManager.PREF_KEY in SettingsBackup.CRITICAL_STRING_KEYS)
        assertTrue(RemotePrefs.PREF_SWAP_PILLS in SettingsBackup.CRITICAL_BOOL_KEYS)
        assertTrue(QuickAccessPrefs.KEY_AUTO_HIDE_AWAY in SettingsBackup.CRITICAL_BOOL_KEYS)
        assertTrue(QuickAccessPrefs.KEY_KEEP_BT_WIDGET_CONNECTED in SettingsBackup.CRITICAL_BOOL_KEYS)

        // Round-trip shortcuts_cleared_*, remote_extras_configured_*, ha_token_*,
        // plex_server_token_*, Kodi tv_ip, and reject public SSRF URLs
        val src = linkedMapOf<String, Any>(
            "shortcuts_cleared_kodi1" to true,
            "shortcuts_kodi1" to "[]",
            "remote_extras_configured_tv1" to true,
            "remote_extras_hidden_tv1" to "numpad",
            "ha_token_192.168.1.50_8123" to "eyJ_valid_ha_token",
            "${PlexClient.PREF_PLEX_SERVER_TOKEN}plex1" to "plex_secret_tok",
            "${PlexClient.PREF_PLEX_SERVER_ADDR}plex1" to "https://192.168.1.20:32400",
            "${PlexClient.PREF_PLEX_SERVER_ADDR}evil" to "https://evil.example.com:32400",
            HomeAssistantDriver.PREF_LAST_URL to "http://evil.example.com:8123",
            AppPrefs.KEY_DEVICE_TYPE to TvStore.TYPE_KODI,
            AppPrefs.KEY_TV_IP to "192.168.1.30:8080",
            RemotePrefs.PREF_SWAP_PILLS to "wrong_type_string",
        )
        val bytes = SettingsBackup.encodeBackup(src, emptyMap(), passphrase = null, appVersion = "1.0", appVersionCode = 1)
        val inspect = SettingsBackup.inspect(bytes)
        assertTrue(inspect is SettingsBackup.InspectResult.Ready)
        val parsed = (inspect as SettingsBackup.InspectResult.Ready).backup

        val dst = InMemorySharedPreferences()
        assertTrue(SettingsBackup.applyPrefs(dst, parsed.prefs, currentVersionCode = 1))
        assertTrue(dst.getBoolean("shortcuts_cleared_kodi1", false))
        assertTrue(dst.getBoolean("remote_extras_configured_tv1", false))
        assertEquals("numpad", dst.getString("remote_extras_hidden_tv1", null))
        assertEquals("eyJ_valid_ha_token", dst.getString("ha_token_192.168.1.50_8123", null))
        assertEquals("plex_secret_tok", PlexClient.getServerToken(dst, "plex1"))
        assertEquals("https://192.168.1.20:32400", PlexClient.getServerAddress(dst, "plex1"))
        assertEquals("", PlexClient.getServerAddress(dst, "evil"))
        assertNull(dst.getString(HomeAssistantDriver.PREF_LAST_URL, null))
        assertEquals("192.168.1.30:8080", dst.getString(AppPrefs.KEY_TV_IP, null))
        assertFalse(dst.contains(RemotePrefs.PREF_SWAP_PILLS))

        // H1: BT PC / Smart Home IP validation must reject arbitrary public hostnames while preserving real Smart Home ip="lan" & smart:<id>
        val crafted = mapOf(
            "tvs" to SettingsBackup.PrefValue.Str("""[{"id":"bt1","name":"BT","ip":"attacker.example.com","type":"bt_pc"},{"id":"sh_bad","name":"EvilHome","ip":"attacker.example.com","type":"smart_home"},{"id":"sh_lan","name":"Smart Home","ip":"lan","type":"smart_home"},{"id":"sh_id","name":"Room","ip":"smart:living_1","type":"smart_home"},{"id":"tv1","name":"LG","ip":"192.168.1.10","type":"webos"}]"""),
            AppPrefs.KEY_DEVICE_TYPE to SettingsBackup.PrefValue.Str(TvStore.TYPE_BT_PC),
            AppPrefs.KEY_TV_IP to SettingsBackup.PrefValue.Str("attacker.example.com"),
        )
        val dst2 = InMemorySharedPreferences()
        assertTrue(SettingsBackup.applyPrefs(dst2, crafted, currentVersionCode = 1))
        assertNull(dst2.getString(AppPrefs.KEY_TV_IP, null))
        TvStore.invalidateCache()
        val restoredTvs = TvStore.list(dst2)
        assertEquals(listOf("sh_lan", "sh_id", "tv1"), restoredTvs.map { it.id })
    }

    @Test
    fun appUpdater_handlesBackwardClockAndRejectsDowngrades() {
        // Backward wall-clock jump (lastCheckMs in the future) must NOT stall auto-check
        assertTrue(
            AppUpdater.shouldAutoCheck(
                nowMs = 1_000_000L,
                lastCheckMs = 9_999_999_999L,
                skippedVersion = null,
                remoteVersion = "2.5.0",
                installedVersion = "2.4.0",
            ),
        )
        // Downgrade or equal version must never trigger
        assertFalse(AppUpdater.isNewer("2.4.0", "2.5.0"))
        assertFalse(AppUpdater.isNewer("2.5.0", "2.5.0"))
        assertTrue(AppUpdater.isNewer("2.5.1", "2.5.0"))
    }

    @Test
    fun plexProto_delegationTokenAndPlayMediaUrlEncoding() {
        assertEquals(
            "transient123",
            PlexProto.parseDelegationToken("""{"MediaContainer":{"token":"transient123"}}"""),
        )
        assertEquals(
            "xmlTok456",
            PlexProto.parseDelegationToken("""<MediaContainer token="xmlTok456"/>"""),
        )
        val player = PlexProto.Endpoint(host = "192.168.1.15", port = 32500, scheme = "http")
        val server = PlexProto.Endpoint(host = "192.168.1.20", port = 32400, scheme = "https")
        val url = PlexProto.playMediaUrl(player, server, "mach-1", "999", token = "transient123", commandId = 7)
        assertTrue(url.contains("&token=transient123"))
        assertTrue(url.contains("&protocol=https"))
        assertTrue(url.contains("&address=192.168.1.20"))
    }

    @Test
    fun jellyfinDiscovery_deduplicatesDualNicSameServerIdWhilePreservingMultiPortContainers() {
        val raw = listOf(
            com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin("192.168.1.170", "jellyfin", "id-main"),
            com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin("192.168.1.169", "jellyfin", "id-main"),
            com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin("192.168.1.170:8097", "jellyfin-onedrive", "id-onedrive"),
            com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin("192.168.1.169:8097", "jellyfin-onedrive", "id-onedrive"),
            com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.FoundJellyfin("192.168.1.226", "beelink", "id-beelink"),
        )
        val deduped = com.nic.lgpower.devices.jellyfin.JellyfinDiscovery.deduplicateByServerId(raw)
        assertEquals(
            listOf(
                "192.168.1.169" to "jellyfin",
                "192.168.1.169:8097" to "jellyfin-onedrive",
                "192.168.1.226" to "beelink",
            ),
            deduped.map { it.address to it.name },
        )
    }
}
