package com.nic.lgpower.devices.pc

import com.nic.lgpower.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcShortcutStoreTest {

    private fun setupActiveWifiPc(prefs: InMemorySharedPreferences): String {
        val id = "pc-1"
        prefs.edit().putString("active_tv", id).apply()
        return id
    }

    @Test
    fun `isValidSpec accepts valid HID shortcuts and system actions and rejects garbage`() {
        assertTrue(PcShortcutStore.isValidSpec("Alt+Tab"))
        assertTrue(PcShortcutStore.isValidSpec("Ctrl+Shift+Esc"))
        assertTrue(PcShortcutStore.isValidSpec("action:lock"))
        assertTrue(PcShortcutStore.isValidSpec("action:wol"))
        assertFalse(PcShortcutStore.isValidSpec(""))
        assertFalse(PcShortcutStore.isValidSpec("   "))
        assertFalse(PcShortcutStore.isValidSpec("NotARealKey+Bogus"))
    }

    @Test
    fun `button size cycles cleanly through small medium large`() {
        val prefs = InMemorySharedPreferences()
        setupActiveWifiPc(prefs)
        assertEquals(PcShortcutStore.ButtonSize.MEDIUM, PcShortcutStore.getButtonSize(prefs))
        assertEquals(PcShortcutStore.ButtonSize.LARGE, PcShortcutStore.cycleButtonSize(prefs))
        assertEquals(PcShortcutStore.ButtonSize.SMALL, PcShortcutStore.cycleButtonSize(prefs))
        assertEquals(PcShortcutStore.ButtonSize.MEDIUM, PcShortcutStore.cycleButtonSize(prefs))
    }

    @Test
    fun `custom category CRUD, visibility, and resetDefaultCategories preserve custom categories`() {
        val prefs = InMemorySharedPreferences()
        setupActiveWifiPc(prefs)

        val custom = PcShortcutStore.addCustomCategory(prefs, "Streaming")
        assertNotNull(custom)
        assertFalse(custom!!.isBuiltIn)
        assertEquals("Streaming", custom.label)

        assertTrue(PcShortcutStore.renameCustomCategory(prefs, custom.key, "OBS & Stream"))
        assertEquals("OBS & Stream", PcShortcutStore.getCustomCategories(prefs).first().label)

        // Add shortcut inside custom category
        val added = PcShortcutStore.add(prefs, "Mute Mic", "Ctrl+Shift+M", custom.key)
        assertNotNull(added)
        assertEquals(1, PcShortcutStore.listForCategoryKey(prefs, custom.key).size)

        // Reset defaults preserves user custom category and its shortcut
        PcShortcutStore.resetDefaultCategories(prefs)
        assertEquals(1, PcShortcutStore.getCustomCategories(prefs).size)
        assertEquals(1, PcShortcutStore.listForCategoryKey(prefs, custom.key).size)

        // Visibility toggle
        assertTrue(PcShortcutStore.isCategoryVisible(prefs, custom.key))
        PcShortcutStore.setCategoryVisible(prefs, custom.key, false)
        assertFalse(PcShortcutStore.isCategoryVisible(prefs, custom.key))

        // Removing custom category removes it cleanly
        assertTrue(PcShortcutStore.removeCustomCategory(prefs, custom.key))
        assertTrue(PcShortcutStore.getCustomCategories(prefs).isEmpty())
    }

    @Test
    fun `moveShortcutToIndex and moveItemByIdToIndex reorder deterministically`() {
        val items = listOf(
            PcShortcutStore.Shortcut("1", "A", "Alt+Tab", PcShortcutStore.Category.CUSTOM.key),
            PcShortcutStore.Shortcut("2", "B", "Win+D", PcShortcutStore.Category.CUSTOM.key),
            PcShortcutStore.Shortcut("3", "C", "Ctrl+C", PcShortcutStore.Category.CUSTOM.key),
        )
        val moved = PcShortcutStore.moveShortcutToIndex(items, "3", PcShortcutStore.Category.CUSTOM.key, 0)
        assertEquals(listOf("3", "1", "2"), moved.map { it.id })

        val movedGeneric = PcShortcutStore.moveItemByIdToIndex(items, "1", 2) { it.id }
        assertEquals(listOf("2", "3", "1"), movedGeneric.map { it.id })
    }

    @Test
    fun `invalid shortcut spec returns null on add and removeForDevice cleans up prefs`() {
        val prefs = InMemorySharedPreferences()
        val pcId = setupActiveWifiPc(prefs)
        assertNull(PcShortcutStore.add(prefs, "Bad", "totally_invalid_spec", PcShortcutStore.Category.CUSTOM.key))

        PcShortcutStore.add(prefs, "Switch", "Alt+Tab", PcShortcutStore.Category.CUSTOM.key)
        PcShortcutStore.addCustomCategory(prefs, "Work")
        assertTrue(PcShortcutStore.listForDevice(prefs, pcId).isNotEmpty())

        PcShortcutStore.removeForDevice(prefs, pcId)
        assertFalse(prefs.contains("pc_shortcuts_$pcId"))
        assertFalse(prefs.contains("pc_custom_cats_$pcId"))
    }

    @Test
    fun `PcModePrefs landscape swap and active tab persist per device and clean up on remove`() {
        val prefs = InMemorySharedPreferences()
        val pc1 = setupActiveWifiPc(prefs)
        val pc2 = "pc-2"

        assertFalse(PcModePrefs.isLandscapeSwapped(prefs, pc1))
        assertEquals(PcShortcutStore.Category.CUSTOM.key, PcModePrefs.getLandscapeTab(prefs, pc1))

        PcModePrefs.setLandscapeSwapped(prefs, pc1, true)
        PcModePrefs.setLandscapeTab(prefs, pc1, "__numpad")

        assertTrue(PcModePrefs.isLandscapeSwapped(prefs, pc1))
        assertFalse(PcModePrefs.isLandscapeSwapped(prefs, pc2))
        assertEquals("__numpad", PcModePrefs.getLandscapeTab(prefs, pc1))
        assertEquals(PcShortcutStore.Category.CUSTOM.key, PcModePrefs.getLandscapeTab(prefs, pc2))

        // Included in Backup & Restore (not excluded)
        assertFalse(com.nic.lgpower.core.SettingsBackup.isExcludedKey("pc_landscape_swapped_$pc1"))
        assertFalse(com.nic.lgpower.core.SettingsBackup.isExcludedKey("pc_landscape_tab_$pc1"))

        PcModePrefs.removeForDevice(prefs, pc1)
        assertFalse(PcModePrefs.isLandscapeSwapped(prefs, pc1))
        assertEquals(PcShortcutStore.Category.CUSTOM.key, PcModePrefs.getLandscapeTab(prefs, pc1))
    }
}
