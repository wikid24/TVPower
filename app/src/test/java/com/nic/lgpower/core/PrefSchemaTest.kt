package com.nic.lgpower.core

import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefSchemaTest {

    @Test
    fun schemaHasNoDuplicateExactKeysOrPrefixes() {
        val exactKeys = PrefSchema.EXACT_RULES.map { it.key }
        assertEquals("Duplicate exact keys in PrefSchema", exactKeys.size, exactKeys.toSet().size)

        val prefixes = PrefSchema.PREFIX_RULES.map { it.prefix }
        assertEquals("Duplicate prefixes in PrefSchema", prefixes.size, prefixes.toSet().size)
    }

    @Test
    fun longestPrefixWinsStructurallyOverShorterPrefixes() {
        assertEquals(PrefSchema.ValueType.BOOLEAN, PrefSchema.expectedTypeFor("shortcuts_cleared_kodi1"))
        assertEquals(PrefSchema.ValueType.STRING, PrefSchema.expectedTypeFor("shortcuts_kodi1"))
        assertEquals(PrefSchema.ValueType.BOOLEAN, PrefSchema.expectedTypeFor("remote_extras_configured_tv1"))
        assertEquals(PrefSchema.ValueType.STRING, PrefSchema.expectedTypeFor("remote_extras_hidden_tv1"))
        assertEquals(PrefSchema.ValueType.BOOLEAN, PrefSchema.expectedTypeFor("device_muted_tv1"))
        assertEquals(PrefSchema.ValueType.STRING, PrefSchema.expectedTypeFor("ha_token_192.168.1.50_8123"))
    }

    @Test
    fun removeForDeviceCleansAllDeclaredPerDeviceKeysIncludingRemoteExtrasAndScoped() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putBoolean("shortcuts_cleared_tv1", true)
            .putBoolean("remote_extras_configured_tv1", true)
            .putString("remote_extras_hidden_tv1", "numpad")
            .putBoolean("device_muted_tv1", true)
            .putString("lg_pic_range_tv1_sdr", "0..100")
            .putString("remote_extras_hidden_tv2", "keep_other_device")
            .apply()

        DevicePrefKeys.removeForDevice(prefs, "tv1")

        assertFalse(prefs.contains("shortcuts_cleared_tv1"))
        assertFalse(prefs.contains("remote_extras_configured_tv1"))
        assertFalse(prefs.contains("remote_extras_hidden_tv1"))
        assertFalse(prefs.contains("device_muted_tv1"))
        assertFalse(prefs.contains("lg_pic_range_tv1_sdr"))
        assertTrue(prefs.contains("remote_extras_hidden_tv2"))
    }

    @Test
    fun backupPoliciesAndCriticalKeySetsStayConsistent() {
        assertTrue(PrefSchema.isPriorityRestoreKey("tvs"))
        assertTrue(PrefSchema.isPriorityRestoreKey("ha_token_192.168.1.50_8123"))
        assertFalse(PrefSchema.isPriorityRestoreKey("keep_screen_on"))

        assertTrue(PrefSchema.isExcludedFromBackup("shield_client_priv_b64"))
        assertTrue(PrefSchema.isExcludedFromBackup("wifi_pc_v2_pin_pc1"))
        assertTrue(PrefSchema.isExcludedFromBackup("shortcuts_demo_tv"))
        assertFalse(PrefSchema.isExcludedFromBackup("shortcuts_tv1"))

        assertTrue(AppPrefs.KEY_LAST_VOLUME in PrefSchema.criticalKeysOf(PrefSchema.ValueType.INT))
        assertTrue("home_lan_fingerprints" in PrefSchema.criticalKeysOf(PrefSchema.ValueType.STRING_SET))
    }
}
