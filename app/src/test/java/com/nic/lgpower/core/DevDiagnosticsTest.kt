package com.nic.lgpower.core

import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DevDiagnosticsTest {

    @Before
    fun setUp() {
        DevDiagnostics.clear()
    }

    @Test
    fun ringBufferCapsEntriesAndNotifiesListeners() {
        var notifications = 0
        val listener: () -> Unit = { notifications++ }
        DevDiagnostics.addListener(listener)
        try {
            repeat(300) { i ->
                DevDiagnostics.log("Test", "msg-$i")
            }
            val lines = DevDiagnostics.entries()
            assertEquals(250, lines.size)
            assertTrue(lines.first().endsWith("[Test] msg-50"))
            assertTrue(lines.last().endsWith("[Test] msg-299"))
            assertEquals(300, notifications)
        } finally {
            DevDiagnostics.removeListener(listener)
        }
    }

    @Test
    fun overridesAreGatedByDemoModeExcludedFromBackupAndClearedOnDisable() {
        val prefs = InMemorySharedPreferences()

        // While DemoMode is off, overrides must evaluate to false even if toggled
        DevDiagnostics.setShield6466Blocked(prefs, true)
        DevDiagnostics.setShield8987Blocked(prefs, true)
        DevDiagnostics.setShield6466ImeDisabled(prefs, true)
        assertFalse(DevDiagnostics.isShield6466Blocked(prefs))
        assertFalse(DevDiagnostics.isShield8987Blocked(prefs))
        assertFalse(DevDiagnostics.isShield6466ImeDisabled(prefs))
        assertEquals("none", DevDiagnostics.activeOverridesSummary(prefs))

        // Enabling Developer Preview Mode activates the overrides
        DemoMode.setEnabled(prefs, true)
        assertTrue(DevDiagnostics.isShield6466Blocked(prefs))
        assertTrue(DevDiagnostics.isShield8987Blocked(prefs))
        assertTrue(DevDiagnostics.isShield6466ImeDisabled(prefs))
        assertTrue(DevDiagnostics.activeOverridesSummary(prefs).contains("block6466"))
        assertTrue(DevDiagnostics.activeOverridesSummary(prefs).contains("block8987"))
        assertTrue(DevDiagnostics.activeOverridesSummary(prefs).contains("disable6466Ime"))

        // All dev_demo_* override keys must be excluded from SettingsBackup
        assertTrue(SettingsBackup.isExcludedKey(DevDiagnostics.PREF_SHIELD_BLOCK_6466))
        assertTrue(SettingsBackup.isExcludedKey(DevDiagnostics.PREF_SHIELD_BLOCK_8987))
        assertTrue(SettingsBackup.isExcludedKey(DevDiagnostics.PREF_SHIELD_DISABLE_6466_IME))

        // Disabling Developer Preview Mode clears all override preferences
        DemoMode.setEnabled(prefs, false)
        assertFalse(prefs.contains(DevDiagnostics.PREF_SHIELD_BLOCK_6466))
        assertFalse(prefs.contains(DevDiagnostics.PREF_SHIELD_BLOCK_8987))
        assertFalse(prefs.contains(DevDiagnostics.PREF_SHIELD_DISABLE_6466_IME))
    }
}
