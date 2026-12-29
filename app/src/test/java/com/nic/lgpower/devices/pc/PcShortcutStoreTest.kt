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

    @Test
    fun `PcModePrefs HostOs parses wire strings, persists per device, survives backup, and cleans up`() {
        val prefs = InMemorySharedPreferences()
        val macId = "pc-mac"
        val winId = "pc-win"
        val linuxId = "pc-linux"

        assertEquals(PcModePrefs.HostOs.UNKNOWN, PcModePrefs.getHostOs(prefs, macId))
        assertEquals(PcModePrefs.HostOs.MACOS, PcModePrefs.HostOs.fromKey("macOS"))
        assertEquals(PcModePrefs.HostOs.MACOS, PcModePrefs.HostOs.fromKey("darwin"))
        assertEquals(PcModePrefs.HostOs.WINDOWS, PcModePrefs.HostOs.fromKey("windows"))
        assertEquals(PcModePrefs.HostOs.LINUX, PcModePrefs.HostOs.fromKey("Linux"))
        assertEquals(PcModePrefs.HostOs.UNKNOWN, PcModePrefs.HostOs.fromKey(""))

        PcModePrefs.setHostOsFromWire(prefs, macId, "macos")
        PcModePrefs.setHostOsFromWire(prefs, winId, "windows")
        PcModePrefs.setHostOsFromWire(prefs, linuxId, "linux")
        // Unknown wire strings must not overwrite a known OS
        PcModePrefs.setHostOsFromWire(prefs, macId, "")

        assertEquals(PcModePrefs.HostOs.MACOS, PcModePrefs.getHostOs(prefs, macId))
        assertTrue(PcModePrefs.getHostOs(prefs, macId).isMacOs)
        assertFalse(PcModePrefs.getHostOs(prefs, macId).supportsDisplaySwitching)
        assertFalse(PcModePrefs.getHostOs(prefs, macId).supportsNativeGamepad)

        assertEquals(PcModePrefs.HostOs.WINDOWS, PcModePrefs.getHostOs(prefs, winId))
        assertTrue(PcModePrefs.getHostOs(prefs, winId).supportsDisplaySwitching)
        assertTrue(PcModePrefs.getHostOs(prefs, winId).supportsNativeGamepad)

        assertEquals(PcModePrefs.HostOs.LINUX, PcModePrefs.getHostOs(prefs, linuxId))
        assertTrue(PcModePrefs.getHostOs(prefs, linuxId).supportsDisplaySwitching)
        assertTrue(PcModePrefs.getHostOs(prefs, linuxId).supportsNativeGamepad)

        assertFalse(com.nic.lgpower.core.SettingsBackup.isExcludedKey("pc_host_os_$macId"))

        PcModePrefs.removeForDevice(prefs, macId)
        assertEquals(PcModePrefs.HostOs.UNKNOWN, PcModePrefs.getHostOs(prefs, macId))
    }

    @Test
    fun `macOS HostOs omits Display category and seeds valid Cmd shortcuts while Windows keeps Display`() {
        val prefs = InMemorySharedPreferences()
        val macId = "pc-mac"
        prefs.edit().putString("active_tv", macId).apply()
        PcModePrefs.setHostOs(prefs, macId, PcModePrefs.HostOs.MACOS)

        // All macOS presets & defaults must parse cleanly
        PcShortcutStore.presetsFor(PcModePrefs.HostOs.MACOS).forEach { p ->
            assertTrue("macOS preset '${p.spec}' should be valid", PcShortcutStore.isValidSpec(p.spec))
            assertFalse("macOS presets must omit Display category", p.category == PcShortcutStore.Category.DISPLAY)
        }
        PcShortcutStore.defaultShortcutsFor(PcModePrefs.HostOs.MACOS).forEach { p ->
            assertTrue("macOS default '${p.spec}' should be valid", PcShortcutStore.isValidSpec(p.spec))
            assertFalse("macOS defaults must omit Display category", p.category == PcShortcutStore.Category.DISPLAY)
        }

        // Seeded categories & shortcuts on macOS omit Display and include Cmd+C / Cmd+Q
        val macCats = PcShortcutStore.allCategories(prefs)
        assertFalse(macCats.any { it.key == PcShortcutStore.Category.DISPLAY.key })
        val macItems = PcShortcutStore.list(prefs)
        assertFalse(macItems.any { it.category == PcShortcutStore.Category.DISPLAY })
        assertTrue(macItems.any { it.spec == "Cmd+C" })
        assertTrue(macItems.any { it.spec == "Cmd+Q" })
        assertTrue(macItems.any { it.spec == "Cmd+Space" })

        // Reset defaults on macOS keeps macOS shortcuts and omits Display
        PcShortcutStore.resetDefaultCategories(prefs)
        val resetMacItems = PcShortcutStore.list(prefs)
        assertFalse(resetMacItems.any { it.category == PcShortcutStore.Category.DISPLAY })
        assertTrue(resetMacItems.any { it.spec == "Cmd+Tab" })

        // Compact labels format Opt/Cmd on macOS and Alt/Win on Windows
        assertEquals("Cmd+Opt+Esc", PcShortcutStore.defaultLabelFor("Cmd+Opt+Esc", PcModePrefs.HostOs.MACOS))
        assertEquals("Win+Alt+Esc", PcShortcutStore.defaultLabelFor("Cmd+Opt+Esc", PcModePrefs.HostOs.WINDOWS))

        // Windows PC keeps Display category and Alt+Tab / Win+D defaults
        val winId = "pc-win"
        prefs.edit().putString("active_tv", winId).apply()
        PcModePrefs.setHostOs(prefs, winId, PcModePrefs.HostOs.WINDOWS)
        assertTrue(PcShortcutStore.allCategories(prefs).any { it.key == PcShortcutStore.Category.DISPLAY.key })
        val winItems = PcShortcutStore.list(prefs)
        assertTrue(winItems.any { it.category == PcShortcutStore.Category.DISPLAY })
        assertTrue(winItems.any { it.spec == "Alt+Tab" })
    }
}
