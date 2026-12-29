package com.nic.lgpower.core

import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePrefKeysTest {

    @Test
    fun `removeForDevice clears flat and scoped keys without touching other devices`() {
        val prefs = InMemorySharedPreferences(
            mutableMapOf(
                "app_shortcuts_tv1" to "[]",
                "shortcuts_tv1" to "[]",
                "inputs_cache_tv1" to "[]",
                "lg_sound_tab_tv1" to "output",
                "lg_pic_range_tv1" to "HDR",
                "lg_pic_range_tv1_com.webos.app.hdmi2" to "HDR",
                "lg_pic_range_tv1_com.webos.app.hdmi1" to "SDR",
                "samsung_frame_tv1" to true,
                "air_mouse_enabled_tv1" to true,
                "air_mouse_sensitivity_tv1" to 1.4f,
                "air_mouse_scroll_side_tv1" to "left",
                "air_mouse_click_size_tv1" to "large",
                "show_channel_buttons_tv1" to false,
                "appletv_creds_tv1" to "aa:bb:cc:dd",
                AppPrefs.muteKeyForDevice("tv1") to true,
                // Another device's keys must remain untouched
                "app_shortcuts_tv2" to "[]",
                "shortcuts_tv2" to "[]",
                "lg_sound_tab_tv2" to "mode",
                "lg_pic_range_tv2_com.webos.app.hdmi2" to "HDR",
                "air_mouse_enabled_tv2" to false,
                "show_channel_buttons_tv2" to true,
            )
        )

        DevicePrefKeys.removeForDevice(prefs, "tv1")

        assertFalse(prefs.contains("app_shortcuts_tv1"))
        assertFalse(prefs.contains("shortcuts_tv1"))
        assertFalse(prefs.contains("inputs_cache_tv1"))
        assertFalse(prefs.contains("lg_sound_tab_tv1"))
        assertFalse(prefs.contains("lg_pic_range_tv1"))
        assertFalse(prefs.contains("lg_pic_range_tv1_com.webos.app.hdmi2"))
        assertFalse(prefs.contains("lg_pic_range_tv1_com.webos.app.hdmi1"))
        assertFalse(prefs.contains("samsung_frame_tv1"))
        assertFalse(prefs.contains("air_mouse_enabled_tv1"))
        assertFalse(prefs.contains("air_mouse_sensitivity_tv1"))
        assertFalse(prefs.contains("air_mouse_scroll_side_tv1"))
        assertFalse(prefs.contains("air_mouse_click_size_tv1"))
        assertFalse(prefs.contains("show_channel_buttons_tv1"))
        assertFalse(prefs.contains("appletv_creds_tv1"))
        assertFalse(prefs.contains(AppPrefs.muteKeyForDevice("tv1")))

        assertTrue(prefs.contains("app_shortcuts_tv2"))
        assertTrue(prefs.contains("shortcuts_tv2"))
        assertTrue(prefs.contains("lg_sound_tab_tv2"))
        assertTrue(prefs.contains("lg_pic_range_tv2_com.webos.app.hdmi2"))
        assertTrue(prefs.contains("air_mouse_enabled_tv2"))
        assertTrue(prefs.contains("show_channel_buttons_tv2"))
    }

    @Test
    fun `isExcludedFromBackup filters per-phone IDs, RSA keys, widget configs, update state, and demo flags`() {
        assertTrue(DevicePrefKeys.isExcludedFromBackup("plex_client_identifier"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("vizio_pair_device_id"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("shield_client_priv_b64"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("shield_client_cert_b64"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("shield_client_install_id"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("jellyfin_client_device_id"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("samsung_client_install_id"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("samsung_client_name_192.168.1.50"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("appletv_creds_tv1"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("wifi_pc_v2_pin_abcd1234"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("widget_cfg_v2_42"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("update_pending_install_version"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("update_pending_install_at_ms"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("dev_demo_mode"))
        assertTrue(DevicePrefKeys.isExcludedFromBackup("shortcuts_demo_webos"))
        assertFalse(DevicePrefKeys.isExcludedFromBackup("lg_sound_tab_tv1"))
        assertFalse(DevicePrefKeys.isExcludedFromBackup("show_channel_buttons_tv1"))
        assertFalse(DevicePrefKeys.isExcludedFromBackup("active_tv"))
    }
}
