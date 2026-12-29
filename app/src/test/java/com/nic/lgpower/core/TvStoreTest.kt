package com.nic.lgpower.core

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.nic.lgpower.devices.pc.PcShortcutStore
import com.nic.lgpower.devices.smarthome.SmartHomeStore

class TvStoreTest {

    @Test
    fun reorderList_reordersByIdsAndPreservesUnlistedItems() {
        val lg = TvStore.Tv("1", "LG TV", "192.168.1.10", "", "", type = TvStore.TYPE_WEBOS)
        val shield = TvStore.Tv("2", "Shield", "192.168.1.20", "", "", type = TvStore.TYPE_SHIELD)
        val samsung = TvStore.Tv("3", "Samsung", "192.168.1.30", "", "", type = TvStore.TYPE_SAMSUNG)
        val pc = TvStore.Tv("4", "PC", "192.168.1.40", "", "", type = TvStore.TYPE_WIFI_PC)

        val reordered = TvStore.reorderList(listOf(lg, shield, samsung, pc), listOf("4", "2", "1", "3"))
        assertEquals(listOf("4", "2", "1", "3"), reordered.map { it.id })

        // Partial list, duplicates, and unknown IDs are handled safely without dropping any device
        val partial = TvStore.reorderList(listOf(lg, shield, samsung, pc), listOf("3", "unknown", "3", "1"))
        assertEquals(listOf("3", "1", "2", "4"), partial.map { it.id })
    }

    @Test
    fun defaultAccents_areDistinctAcrossDeviceTypes() {
        val accents = listOf(
            TvStore.TYPE_WEBOS,
            TvStore.TYPE_SHIELD,
            TvStore.TYPE_SAMSUNG,
            TvStore.TYPE_ANDROID_TV,
            TvStore.TYPE_WIFI_PC,
            TvStore.TYPE_BT_PC,
        ).map { TvStore.defaultAccentForType(it) }
        assertEquals(accents.size, accents.toSet().size)
        assertNotEquals(TvStore.defaultAccentForType(TvStore.TYPE_WEBOS), TvStore.defaultAccentForType(TvStore.TYPE_SHIELD))
    }

    @Test
    fun effectiveAccent_isOffByDefaultAndReturnsChosenColorWhenSet() {
        val shieldDefault = TvStore.Tv("1", "Shield", "192.168.1.20", "", "", type = TvStore.TYPE_SHIELD)
        assertNull(TvStore.effectiveAccent(shieldDefault))

        val shieldOff = shieldDefault.copy(accentColor = TvStore.ACCENT_OFF)
        assertNull(TvStore.effectiveAccent(shieldOff))

        val customColor = 0xFFF59E0B.toInt()
        val shieldCustom = shieldDefault.copy(accentColor = customColor)
        assertEquals(customColor, TvStore.effectiveAccent(shieldCustom))
    }

    @Test
    fun updateAppearance_andClearThemeReference_persistCleanly() {
        val prefs = testPrefs()
        prefs.edit().putString("tv_ip", "192.168.1.10").apply()
        val lg = TvStore.addFromLive(prefs, "Living Room", type = TvStore.TYPE_WEBOS)
        prefs.edit().putString("tv_ip", "192.168.1.20").apply()
        val shield = TvStore.addFromLive(prefs, "Shield", type = TvStore.TYPE_SHIELD)

        val amber = 0xFFF59E0B.toInt()
        TvStore.updateAppearance(prefs, lg.id, accentColor = amber, themeId = "custom_1")
        TvStore.updateAccentOkButton(prefs, lg.id, true)
        TvStore.updateShortcutStyle(prefs, lg.id, RemotePrefs.STYLE_BUTTONS)
        TvStore.updateAppearance(prefs, shield.id, accentColor = TvStore.ACCENT_OFF, themeId = "nord")

        val after = TvStore.list(prefs).associateBy { it.id }
        assertEquals(amber, after[lg.id]?.accentColor)
        assertEquals("custom_1", after[lg.id]?.themeId)
        assertEquals(true, after[lg.id]?.accentOkButton)
        assertEquals(RemotePrefs.STYLE_BUTTONS, after[lg.id]?.shortcutStyle)
        assertEquals(TvStore.ACCENT_OFF, after[shield.id]?.accentColor)
        assertEquals("nord", after[shield.id]?.themeId)
        assertEquals(false, after[shield.id]?.accentOkButton)
        assertNull(after[shield.id]?.shortcutStyle)
        assertEquals("PC (Bluetooth)", TvStore.deviceTypeLabel(TvStore.TYPE_BT_PC))
        assertEquals("NVIDIA Shield (Wi-Fi)", TvStore.deviceTypeLabel(TvStore.TYPE_SHIELD))

        // Deleting custom_1 clears only the device referencing it
        TvStore.clearThemeReference(prefs, "custom_1")
        val cleared = TvStore.list(prefs).associateBy { it.id }
        assertNull(cleared[lg.id]?.themeId)
        assertEquals(amber, cleared[lg.id]?.accentColor)
        assertEquals(true, cleared[lg.id]?.accentOkButton)
        assertEquals(RemotePrefs.STYLE_BUTTONS, cleared[lg.id]?.shortcutStyle)
        assertEquals("nord", cleared[shield.id]?.themeId)
    }

    @Test
    fun deviceControls_areIsolatedPerDeviceProfile() {
        val prefs = testPrefs()
        prefs.edit().putString("tv_ip", "192.168.1.10").apply()
        val lg = TvStore.addFromLive(prefs, "LG TV", type = TvStore.TYPE_WEBOS)
        prefs.edit().putString("tv_ip", "192.168.1.20").apply()
        val shield = TvStore.addFromLive(prefs, "Shield", type = TvStore.TYPE_SHIELD)
        prefs.edit().putString("tv_ip", "192.168.1.30").apply()
        val pc = TvStore.addFromLive(prefs, "PC", type = TvStore.TYPE_WIFI_PC)

        // Configure Shield with touchpad default, haptic enabled, volume hidden
        TvStore.switchTo(prefs, shield.id)
        TvStore.setDevBool(prefs, RemotePrefs.PREF_PAD_INSTEAD_OF_DPAD, true)
        TvStore.setDevBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, true)
        TvStore.setDevBool(prefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, false)

        // Configure LG with channel pill, channel buttons hidden, and brightness slider hidden
        TvStore.switchTo(prefs, lg.id)
        RightPill.set(prefs, RightPill.CHANNEL)
        TvStore.setDevBool(prefs, RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, false)
        TvStore.setDevBool(prefs, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, false)

        // Configure PC with Large shortcut buttons
        TvStore.switchTo(prefs, pc.id)
        PcShortcutStore.setButtonSize(prefs, PcShortcutStore.ButtonSize.LARGE)

        // Verify LG settings did not bleed from Shield
        TvStore.switchTo(prefs, lg.id)
        assertEquals(false, TvStore.devBool(prefs, RemotePrefs.PREF_PAD_INSTEAD_OF_DPAD, false))
        assertEquals(false, TvStore.devBool(prefs, RemotePrefs.PREF_FULLSCREEN_TOUCHPAD, false))
        assertEquals(false, TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false))
        assertEquals(true, TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true))
        assertEquals(RightPill.CHANNEL, RightPill.get(prefs))
        assertEquals(false, TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, true))
        assertEquals(false, TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, true))

        // Verify Shield kept its own settings independently
        TvStore.switchTo(prefs, shield.id)
        assertEquals(true, TvStore.devBool(prefs, RemotePrefs.PREF_PAD_INSTEAD_OF_DPAD, false))
        assertEquals(true, TvStore.devBool(prefs, RemotePrefs.PREF_TOUCHPAD_HAPTIC, false))
        assertEquals(false, TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_VOLUME_BUTTONS, true))
        assertEquals(RightPill.BRIGHTNESS, RightPill.get(prefs))
        assertEquals(true, TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_CHANNEL_BUTTONS, true))
        assertEquals(true, TvStore.devBool(prefs, RemotePrefs.PREF_SHOW_BRIGHTNESS_SLIDER, true))

        // Verify PC button size is per-device
        TvStore.switchTo(prefs, pc.id)
        assertEquals(PcShortcutStore.ButtonSize.LARGE, PcShortcutStore.getButtonSize(prefs))
    }

    @Test
    fun pcShortcutTopBarIsHideableWhileExcludedFromMoreCategories() {
        val prefs = testPrefs()
        prefs.edit().putString("tv_ip", "192.168.1.50").apply()
        val pc = TvStore.addFromLive(prefs, "My PC", type = TvStore.TYPE_WIFI_PC)
        TvStore.switchTo(prefs, pc.id)

        // Top Bar defaults to visible, can be toggled hidden, and is excluded from More Actions categories
        assertEquals(true, PcShortcutStore.isCategoryVisible(prefs, PcShortcutStore.Category.CUSTOM.key))
        PcShortcutStore.setCategoryVisible(prefs, PcShortcutStore.Category.CUSTOM.key, false)
        assertEquals(false, PcShortcutStore.isCategoryVisible(prefs, PcShortcutStore.Category.CUSTOM.key))
        PcShortcutStore.setCategoryVisible(prefs, PcShortcutStore.Category.CUSTOM.key, true)
        assertEquals(true, PcShortcutStore.isCategoryVisible(prefs, PcShortcutStore.Category.CUSTOM.key))
        assertEquals(
            false,
            PcShortcutStore.moreCategories(prefs).any { it.key == PcShortcutStore.Category.CUSTOM.key },
        )

        // Hiding a More Actions category removes it from visibleMoreCategories
        PcShortcutStore.setCategoryVisible(prefs, "display", false)
        assertEquals(false, PcShortcutStore.visibleMoreCategories(prefs).any { it.key == "display" })
        assertEquals(true, PcShortcutStore.moreCategories(prefs).any { it.key == "display" })

        // Default Mute shortcut uses clean "Mute" label (no mismatched emoji)
        val mute = PcShortcutStore.list(prefs).first { it.spec.equals("Mute", ignoreCase = true) }
        assertEquals("Mute", mute.label)

        // Miscellaneous sits right below Media and owns Alt+Tab, Alt+F4, Task Mgr, and Win+D
        // (Send Files now lives inside the unified Share sheet).
        assertEquals(
            listOf("media", "misc", "display", "power"),
            PcShortcutStore.moreCategories(prefs).map { it.key },
        )
        assertEquals(
            listOf("Alt+Tab", "Alt+F4", "Task Mgr", "Win+D"),
            PcShortcutStore.listForCategory(prefs, PcShortcutStore.Category.MISC).map { it.label },
        )
        assertEquals(
            listOf("Ctrl+C", "Ctrl+V", "Share"),
            PcShortcutStore.listForCategory(prefs, PcShortcutStore.Category.CUSTOM).map { it.label },
        )
    }

    @Test
    fun devicePillVisibility_andSmartHomeTypePersistCleanly() {
        val prefs = testPrefs()
        prefs.edit().putString("tv_ip", "192.168.1.10").apply()
        val lg = TvStore.addFromLive(prefs, "LG TV", type = TvStore.TYPE_WEBOS)
        prefs.edit().putString("tv_ip", "192.168.1.20").apply()
        val shield = TvStore.addFromLive(prefs, "Shield", type = TvStore.TYPE_SHIELD)
        val lights = SmartHomeStore.ensureLightsProfile(prefs, "Lights")

        assertEquals(TvStore.TYPE_SMART_HOME, lights.type)
        assertEquals("Smart Home (Wi-Fi)", TvStore.deviceTypeLabel(TvStore.TYPE_SMART_HOME))
        assertEquals(3, TvStore.visibleInPills(TvStore.list(prefs)).size)

        // Hide Shield from the quick-switch pill bar; it remains saved in TvStore.list
        TvStore.setHiddenFromPills(prefs, shield.id, true)
        val all = TvStore.list(prefs)
        assertEquals(3, all.size)
        assertEquals(listOf(lg.id, lights.id), TvStore.visibleInPills(all).map { it.id })

        // Re-show Shield
        TvStore.setHiddenFromPills(prefs, shield.id, false)
        assertEquals(3, TvStore.visibleInPills(TvStore.list(prefs)).size)
    }

    @Test
    fun fullLifecycle_migrateSyncSwitchBeginCancelAddHealAndRemove() {
        val prefs = testPrefs()
        // Legacy pre-multi-TV install migrates flat prefs into a single LG TV
        prefs.edit()
            .putString("tv_ip", "192.168.1.10")
            .putString("tv_mac", "AA:BB:CC:DD:EE:FF")
            .putString("client_key", "key-lg-1")
            .apply()
        val migrated = TvStore.list(prefs)
        assertEquals(1, migrated.size)
        val lg = migrated.first()
        assertEquals("192.168.1.10", lg.ip)
        assertEquals("key-lg-1", lg.clientKey)
        assertEquals(lg.id, TvStore.activeId(prefs))

        // beginAdd clears live prefs, cancelAdd restores active TV live prefs cleanly
        TvStore.beginAdd(prefs)
        assertEquals("", prefs.getString("tv_ip", ""))
        TvStore.cancelAdd(prefs)
        assertEquals("192.168.1.10", prefs.getString("tv_ip", ""))
        assertEquals("key-lg-1", prefs.getString("client_key", ""))

        // Add second TV, verify switchTo syncs live changes back to previous TV
        TvStore.beginAdd(prefs)
        prefs.edit().putString("tv_ip", "192.168.1.25").putString("client_key", "tok-sam").apply()
        val sam = TvStore.addFromLive(prefs, "Bedroom Samsung", type = TvStore.TYPE_SAMSUNG)
        assertEquals(sam.id, TvStore.activeId(prefs))

        // Mutate live client_key on Samsung, then switch back to LG; Samsung retains updated key
        prefs.edit().putString("client_key", "tok-sam-v2").apply()
        TvStore.switchTo(prefs, lg.id)
        assertEquals("192.168.1.10", prefs.getString("tv_ip", ""))
        assertEquals("tok-sam-v2", TvStore.list(prefs).first { it.id == sam.id }.clientKey)

        // healIp updates inactive Samsung without changing active LG's live tv_ip
        assertEquals(true, TvStore.healIp(prefs, sam.id, "192.168.1.25", "192.168.1.99"))
        assertEquals("192.168.1.10", prefs.getString("tv_ip", ""))
        assertEquals("192.168.1.99", TvStore.list(prefs).first { it.id == sam.id }.ip)

        // Removing active LG promotes remaining Samsung as active
        TvStore.remove(prefs, lg.id)
        assertEquals(sam.id, TvStore.activeId(prefs))
        assertEquals("192.168.1.99", prefs.getString("tv_ip", ""))

        // Removing last TV clears active & live prefs
        TvStore.remove(prefs, sam.id)
        assertNull(TvStore.activeId(prefs))
        assertEquals(0, TvStore.list(prefs).size)
        assertNull(prefs.getString("tv_ip", null))
    }

    private fun testPrefs(): SharedPreferences = com.nic.lgpower.testutil.InMemorySharedPreferences()
}
