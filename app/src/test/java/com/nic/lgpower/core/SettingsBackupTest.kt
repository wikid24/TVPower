package com.nic.lgpower.core

import android.content.SharedPreferences
import com.nic.lgpower.core.update.AppUpdater
import com.nic.lgpower.ui.gestures.AirMouseEngine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class SettingsBackupTest {

    @Test
    fun unencryptedRoundTrip_preservesAllPrefTypesCustomThemesAndSummary() {
        val tvs = JSONArray()
            .put(JSONObject().put("id", "d1").put("name", "Living Room").put("type", TvStore.TYPE_WEBOS))
            .put(JSONObject().put("id", "d2").put("name", "Gaming PC").put("type", TvStore.TYPE_BT_PC))
            .put(JSONObject().put("id", "d3").put("name", "Lights").put("type", TvStore.TYPE_SMART_HOME))
        val lights = JSONArray()
            .put(JSONObject().put("id", "l1").put("name", "Lamp"))
            .put(JSONObject().put("id", "l2").put("name", "Strip"))

        val sourcePrefs = mapOf(
            "tvs" to tvs.toString(),
            "active_tv" to "d1",
            "client_key" to "super-secret-lg-key",
            "smart_devices_d3" to lights.toString(),
            "keep_screen_on" to true,
            "some_int" to 42,
            "some_long" to 9_876_543_210L,
            "some_float" to 1.75f,
            "some_set" to setOf("alpha", "beta"),
            // Ephemeral keys that must be excluded
            "update_last_check_ms" to 123456L,
            "update_skipped_version" to "1.52.0",
            "tour_pending" to true,
            "tour_settings_pending" to true,
            "last_seen_version" to 80,
        )
        val themes = mapOf(
            "custom_1" to JSONObject().put("id", "custom_1").put("name", "Midnight").put("bg", "#000000"),
            "../escape" to JSONObject().put("id", "bad"),
        )

        val bytes = SettingsBackup.encodeBackup(
            prefsAll = sourcePrefs,
            customThemes = themes,
            passphrase = null,
            appVersion = "1.53.0",
            appVersionCode = 84,
            createdAtMs = 1797622000000L,
        )

        val inspected = SettingsBackup.inspect(bytes)
        assertTrue(inspected is SettingsBackup.InspectResult.Ready)
        val parsed = (inspected as SettingsBackup.InspectResult.Ready).backup

        // Ephemeral keys excluded
        assertFalse(parsed.prefs.containsKey("update_last_check_ms"))
        assertFalse(parsed.prefs.containsKey("update_skipped_version"))
        assertFalse(parsed.prefs.containsKey("tour_pending"))
        assertFalse(parsed.prefs.containsKey("tour_settings_pending"))
        assertFalse(parsed.prefs.containsKey("last_seen_version"))

        // Path traversal theme ID excluded
        assertEquals(setOf("custom_1"), parsed.customThemes.keys)

        // Summary counts
        assertEquals(3, parsed.summary.deviceCount)
        assertEquals(2, parsed.summary.smartLightCount)
        assertEquals(1, parsed.summary.customThemeCount)
        assertTrue(parsed.summary.hasBluetoothPc)
        assertFalse(parsed.summary.encrypted)

        // Apply onto destination prefs with stale existing data
        val destPrefs = memoryPrefs(mutableMapOf("stale_key" to "must-be-cleared"))
        assertTrue(SettingsBackup.applyPrefs(destPrefs, parsed.prefs, currentVersionCode = 90))

        assertFalse(destPrefs.contains("stale_key"))
        assertEquals("super-secret-lg-key", destPrefs.getString("client_key", null))
        assertEquals(true, destPrefs.getBoolean("keep_screen_on", false))
        assertEquals(42, destPrefs.getInt("some_int", 0))
        assertEquals(9_876_543_210L, destPrefs.getLong("some_long", 0L))
        assertEquals(1.75f, destPrefs.getFloat("some_float", 0f), 0.0001f)
        assertEquals(setOf("alpha", "beta"), destPrefs.getStringSet("some_set", emptySet()))
        assertEquals(90, destPrefs.getInt("last_seen_version", 0))
        assertFalse(destPrefs.getBoolean("tour_pending", true))
        assertFalse(destPrefs.getBoolean("tour_settings_pending", true))
    }

    @Test
    fun encryptedRoundTrip_hidesSecretsRejectsWrongPassphraseAndDetectsTampering() {
        val secretToken = "pc-wifi-secret-token-9f8e7d6c"
        val bytes = SettingsBackup.encodeBackup(
            prefsAll = mapOf(
                "tvs" to JSONArray().put(JSONObject().put("id", "pc1").put("type", TvStore.TYPE_WIFI_PC)).toString(),
                "wifi_pc_token_pc1" to secretToken,
            ),
            customThemes = emptyMap(),
            passphrase = "correct horse battery",
            appVersion = "1.53.0",
            appVersionCode = 84,
            createdAtMs = 1797622000000L,
            iterations = 20_000, // fast for unit tests while exercising full PBKDF2 + AES-GCM path
        )

        val rawText = String(bytes, StandardCharsets.UTF_8)
        assertFalse("Ciphertext must not contain plaintext token", rawText.contains(secretToken))

        val inspected = SettingsBackup.inspect(bytes)
        assertTrue(inspected is SettingsBackup.InspectResult.NeedsPassphrase)
        val envelope = (inspected as SettingsBackup.InspectResult.NeedsPassphrase).envelope

        assertTrue(SettingsBackup.decrypt(envelope, "wrong-pass") is SettingsBackup.DecryptResult.WrongPassphrase)
        assertTrue(SettingsBackup.decrypt(envelope, "") is SettingsBackup.DecryptResult.WrongPassphrase)

        val unlocked = SettingsBackup.decrypt(envelope, "correct horse battery")
        assertTrue(unlocked is SettingsBackup.DecryptResult.Ready)
        val parsed = (unlocked as SettingsBackup.DecryptResult.Ready).backup
        assertEquals(
            SettingsBackup.PrefValue.Str(secretToken),
            parsed.prefs["wifi_pc_token_pc1"],
        )
        assertTrue(parsed.summary.encrypted)
        assertEquals(1, parsed.summary.deviceCount)
        assertFalse(parsed.summary.hasBluetoothPc)

        // Tampering with envelope iterations breaks GCM AAD check
        val tampered = envelope.copy(iterations = envelope.iterations + 1)
        assertTrue(SettingsBackup.decrypt(tampered, "correct horse battery") is SettingsBackup.DecryptResult.WrongPassphrase)
    }

    @Test
    fun inspect_handlesInvalidCorruptUnsupportedVersionAndOversizedFiles() {
        assertTrue(SettingsBackup.inspect(ByteArray(0)) is SettingsBackup.InspectResult.Invalid)
        assertTrue(SettingsBackup.inspect("not json".toByteArray()) is SettingsBackup.InspectResult.Invalid)
        assertTrue(SettingsBackup.inspect("{\"magic\":\"other\"}".toByteArray()) is SettingsBackup.InspectResult.Invalid)

        val newer = JSONObject()
            .put("magic", SettingsBackup.MAGIC)
            .put("format", SettingsBackup.FORMAT_VERSION + 1)
            .toString()
            .toByteArray()
        val res = SettingsBackup.inspect(newer)
        assertTrue(res is SettingsBackup.InspectResult.UnsupportedVersion)
        assertEquals(SettingsBackup.FORMAT_VERSION + 1, (res as SettingsBackup.InspectResult.UnsupportedVersion).format)

        var threw = false
        try {
            SettingsBackup.readBoundedBytes(ByteArrayInputStream(ByteArray(SettingsBackup.MAX_FILE_BYTES + 1)))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected bounded reader to reject oversized stream", threw)
    }

    @Test
    fun backupIncludesRokuAndQuickAccess_andExcludesPerPhoneWidgetIds() {
        val rawPrefs = mapOf(
            "tvs" to """[{"id":"rk1","name":"Bedroom Roku","ip":"192.168.1.50","mac":"","clientKey":"","type":"roku"}]""",
            "qs_tiles_enabled" to true,
            "qs_tile_power_target_id" to "rk1",
            "mini_remote_enabled" to true,
            "mini_remote_buttons" to "power,mute,vol_down,vol_up",
            "mini_remote_lockscreen" to true,
            "widget_cfg_v2_42" to """{"kind":"quick_action"}""",
            "shortcut_widget_7_id" to "youtube",
        )
        val bytes = SettingsBackup.encodeBackup(
            prefsAll = rawPrefs,
            customThemes = emptyMap(),
            passphrase = null,
            appVersion = "1.55.0",
            appVersionCode = 87,
        )
        val inspected = SettingsBackup.inspect(bytes) as SettingsBackup.InspectResult.Ready
        val backup = inspected.backup

        assertEquals(1, backup.summary.deviceCount)
        assertTrue(backup.summary.hasMiniRemoteEnabled)
        assertFalse("Retired QS tile keys must not be exported", "qs_tiles_enabled" in backup.prefs)
        assertFalse("Retired QS tile keys must not be exported", "qs_tile_power_target_id" in backup.prefs)
        assertTrue("mini_remote_enabled" in backup.prefs)
        assertTrue("mini_remote_buttons" in backup.prefs)
        assertFalse("Per-phone widget IDs must not be exported", "widget_cfg_v2_42" in backup.prefs)
        assertFalse("Legacy widget IDs must not be exported", "shortcut_widget_7_id" in backup.prefs)

        // Restoring onto a phone that already has its own local widget preserves that local widget
        val targetPrefs = memoryPrefs(
            mutableMapOf(
                "widget_cfg_v2_99" to """{"kind":"mini_remote"}""",
                "update_last_check_ms" to 123456789L,
                "shortcut_widget_flag" to true,
            )
        )
        assertTrue(SettingsBackup.applyPrefs(targetPrefs, backup.prefs, currentVersionCode = 87))
        assertEquals("""{"kind":"mini_remote"}""", targetPrefs.getString("widget_cfg_v2_99", null))
        assertEquals(123456789L, targetPrefs.getLong("update_last_check_ms", 0L))
        assertEquals(true, targetPrefs.getBoolean("shortcut_widget_flag", false))
        assertEquals("power,mute,vol_down,vol_up", targetPrefs.getString("mini_remote_buttons", null))
    }

    @Test
    fun backupPreservesModernFeaturesAndLanguage_andExcludesSkippedSetupFlag() {
        val rawPrefs = mapOf(
            "tvs" to """[{"id":"pc1","name":"Desktop","ip":"192.168.1.20","mac":"AA:BB:CC:DD:EE:FF","clientKey":"tok","type":"wifi_pc","themeId":"nord","accentColor":"#3B82F6","accentOkButton":true}]""",
            AppLocaleManager.PREF_APP_LANGUAGE to "fr",
            AirMouseEngine.PREF_SCROLL_WHEEL_SIDE to "both",
            "${AirMouseEngine.PREF_SCROLL_WHEEL_SIDE}_pc1" to "left",
            "${AirMouseEngine.PREF_SCROLL_WHEEL_SIDE}_lg1" to "off",
            AppUpdater.PREF_AUTO_CHECK_UPDATES to false,
            "pc_now_playing_loc_pc1" to "more_menu",
            "pc_show_audio_pc1" to false,
            "pc_show_gamepad_pc1" to true,
            "pc_gamepad_mode" to "xbox360",
            "pc_gamepad_preset" to "custom",
            "pc_gamepad_custom_map" to """{"A":"key:4"}""",
            "pc_gamepad_look_sens" to 22,
            "tv_hdmi_link_tv_pc1" to "lg1",
            "tv_hdmi_link_input_pc1" to "HDMI_2",
            "tv_hdmi_link_auto_pc1" to true,
            "skipped_first_run_setup" to true,
        )

        val bytes = SettingsBackup.encodeBackup(
            prefsAll = rawPrefs,
            customThemes = emptyMap(),
            passphrase = null,
            appVersion = "1.65.0",
            appVersionCode = 109,
        )
        val parsed = (SettingsBackup.inspect(bytes) as SettingsBackup.InspectResult.Ready).backup

        assertFalse("Device-local onboarding skip flag must not be exported", "skipped_first_run_setup" in parsed.prefs)
        val dest = memoryPrefs()
        assertTrue(SettingsBackup.applyPrefs(dest, parsed.prefs, currentVersionCode = 109))

        assertEquals("fr", dest.getString(AppLocaleManager.PREF_APP_LANGUAGE, ""))
        assertEquals("both", dest.getString(AirMouseEngine.PREF_SCROLL_WHEEL_SIDE, ""))
        assertEquals("left", dest.getString("${AirMouseEngine.PREF_SCROLL_WHEEL_SIDE}_pc1", ""))
        assertEquals("off", dest.getString("${AirMouseEngine.PREF_SCROLL_WHEEL_SIDE}_lg1", ""))
        assertFalse(dest.getBoolean(AppUpdater.PREF_AUTO_CHECK_UPDATES, true))
        assertEquals("more_menu", dest.getString("pc_now_playing_loc_pc1", ""))
        assertFalse(dest.getBoolean("pc_show_audio_pc1", true))
        assertTrue(dest.getBoolean("pc_show_gamepad_pc1", false))
        assertEquals("xbox360", dest.getString("pc_gamepad_mode", ""))
        assertEquals("custom", dest.getString("pc_gamepad_preset", ""))
        assertEquals("""{"A":"key:4"}""", dest.getString("pc_gamepad_custom_map", ""))
        assertEquals(22, dest.getInt("pc_gamepad_look_sens", 0))
        assertEquals("lg1", dest.getString("tv_hdmi_link_tv_pc1", ""))
        assertEquals("HDMI_2", dest.getString("tv_hdmi_link_input_pc1", ""))
        assertTrue(dest.getBoolean("tv_hdmi_link_auto_pc1", false))
    }

    @Test
    fun backupExcludesDeveloperPreviewDemoDevicesAndDemoPrefs() {
        val rawPrefs = mapOf(
            "tvs" to """[{"id":"real1","name":"Living Room LG","ip":"192.168.1.10","mac":"","clientKey":"k","type":"webos"},{"id":"demo_webos","name":"Demo · LG OLED","ip":"192.0.2.10","mac":"","clientKey":"demo","type":"webos"},{"id":"demo_shield","name":"Demo · Shield","ip":"192.0.2.13","mac":"","clientKey":"demo","type":"shield"}]""",
            "active_tv" to "demo_shield",
            "dev_demo_mode_enabled" to true,
            "dev_demo_prev_active_id" to "real1",
            "app_shortcuts_real1" to """[{"id":"netflix","title":"Netflix"}]""",
            "app_shortcuts_demo_webos" to """[{"id":"demo.youtube","title":"YouTube"}]""",
            "app_shortcuts_demo_shield" to """[{"id":"demo.netflix","title":"Netflix"}]""",
            "air_mouse_scroll_side_demo_shield" to "right",
        )

        val bytes = SettingsBackup.encodeBackup(
            prefsAll = rawPrefs,
            customThemes = emptyMap(),
            passphrase = null,
            appVersion = "1.68.0",
            appVersionCode = 115,
        )
        val parsed = (SettingsBackup.inspect(bytes) as SettingsBackup.InspectResult.Ready).backup

        assertEquals(1, parsed.summary.deviceCount)
        assertFalse("dev_demo_mode_enabled" in parsed.prefs)
        assertFalse("app_shortcuts_demo_webos" in parsed.prefs)
        assertFalse("app_shortcuts_demo_shield" in parsed.prefs)
        assertFalse("air_mouse_scroll_side_demo_shield" in parsed.prefs)
        assertTrue("app_shortcuts_real1" in parsed.prefs)

        val dest = memoryPrefs()
        assertTrue(SettingsBackup.applyPrefs(dest, parsed.prefs, currentVersionCode = 115))
        assertEquals("real1", dest.getString("active_tv", ""))
        val restoredTvs = dest.getString("tvs", "") ?: ""
        assertTrue(restoredTvs.contains("real1"))
        assertFalse(restoredTvs.contains("demo_webos"))
        assertFalse(restoredTvs.contains("demo_shield"))
    }

    @Test
    fun backupExcludesPerPhonePlexClientIdentifier() {
        val bytes = SettingsBackup.encodeBackup(
            prefsAll = mapOf(
                "plex_client_identifier" to "tvpower-android-phone1",
                "vizio_pair_device_id" to "tvpower-vizio1",
                "active_tv" to "plex1",
            ),
            customThemes = emptyMap(),
            passphrase = null,
            appVersion = "1.73.4",
            appVersionCode = 127,
        )
        val parsed = (SettingsBackup.inspect(bytes) as SettingsBackup.InspectResult.Ready).backup
        assertFalse("plex_client_identifier" in parsed.prefs)
        assertFalse("vizio_pair_device_id" in parsed.prefs)

        val dest = memoryPrefs(
            mutableMapOf(
                "plex_client_identifier" to "tvpower-android-phone2",
                "vizio_pair_device_id" to "tvpower-vizio2",
            )
        )
        assertTrue(SettingsBackup.applyPrefs(dest, parsed.prefs, currentVersionCode = 127))
        assertEquals("tvpower-android-phone2", dest.getString("plex_client_identifier", ""))
        assertEquals("tvpower-vizio2", dest.getString("vizio_pair_device_id", ""))
    }

    @Test
    fun backupExcludesShieldMouseKeysAndColorCachesAndBlocksTypeConfusionAndPublicHostSsrf() {
        val bytes = SettingsBackup.encodeBackup(
            prefsAll = mapOf(
                "shield_mouse_key_192.168.1.5" to "secret-rsa",
                "shield_mouse_cert_192.168.1.5" to "cert",
                "shield_mouse_fp_192.168.1.5" to "fp",
                "color_com.netflix.ninja" to -65536,
                "active_tv" to "lg1",
            ),
            customThemes = emptyMap(),
            passphrase = null,
            appVersion = "1.77.2",
            appVersionCode = 140,
        )
        val parsed = (SettingsBackup.inspect(bytes) as SettingsBackup.InspectResult.Ready).backup
        assertFalse("shield_mouse_key_192.168.1.5" in parsed.prefs)
        assertFalse("shield_mouse_cert_192.168.1.5" in parsed.prefs)
        assertFalse("shield_mouse_fp_192.168.1.5" in parsed.prefs)
        assertFalse("color_com.netflix.ninja" in parsed.prefs)

        // Malicious restore with wrong type for `tvs` and public SSRF hosts in `tv_ip`/`smart_devices_*`
        val crafted = LinkedHashMap<String, SettingsBackup.PrefValue>().apply {
            put("tvs", SettingsBackup.PrefValue.IntVal(999))
            put("tv_ip", SettingsBackup.PrefValue.Str("8.8.8.8"))
            put(
                "smart_devices_sh1",
                SettingsBackup.PrefValue.Str(
                    """[{"id":"l1","host":"192.168.1.50","port":55443},{"id":"evil","host":"1.1.1.1","port":80}]""",
                ),
            )
            put("home_lan_fingerprints", SettingsBackup.PrefValue.Str("wrong-type"))
        }
        val dest = memoryPrefs()
        assertTrue(SettingsBackup.applyPrefs(dest, crafted, currentVersionCode = 140))
        // TvStore.read() must not throw ClassCastException and returns empty list safely
        assertTrue(TvStore.list(dest).isEmpty())
        assertEquals(null, dest.getString("tv_ip", null))
        val restoredSmart = dest.getString("smart_devices_sh1", "") ?: ""
        assertTrue(restoredSmart.contains("192.168.1.50"))
        assertFalse(restoredSmart.contains("1.1.1.1"))
    }

    @Test
    fun backupRestorePrioritizesTvsAbove2000EntryCap() {
        val entries = LinkedHashMap<String, SettingsBackup.PrefValue>()
        for (i in 0 until 2100) {
            entries["aaa_dummy_%04d".format(i)] = SettingsBackup.PrefValue.IntVal(i)
        }
        entries["tvs"] = SettingsBackup.PrefValue.Str(
            """[{"id":"lg1","name":"Living Room","ip":"192.168.1.10","type":"webos"}]""",
        )
        entries["active_tv"] = SettingsBackup.PrefValue.Str("lg1")
        val dest = memoryPrefs()
        assertTrue(SettingsBackup.applyPrefs(dest, entries, currentVersionCode = 140))
        assertEquals("lg1", dest.getString("active_tv", ""))
        assertEquals(1, TvStore.list(dest).size)
    }

    private fun memoryPrefs(initial: MutableMap<String, Any?> = LinkedHashMap()): SharedPreferences =
        com.nic.lgpower.testutil.InMemorySharedPreferences(initial)
}
