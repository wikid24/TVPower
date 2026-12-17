package com.nic.lgpower

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
        TvStore.updateShortcutStyle(prefs, lg.id, MainActivity.STYLE_BUTTONS)
        TvStore.updateAppearance(prefs, shield.id, accentColor = TvStore.ACCENT_OFF, themeId = "nord")

        val after = TvStore.list(prefs).associateBy { it.id }
        assertEquals(amber, after[lg.id]?.accentColor)
        assertEquals("custom_1", after[lg.id]?.themeId)
        assertEquals(true, after[lg.id]?.accentOkButton)
        assertEquals(MainActivity.STYLE_BUTTONS, after[lg.id]?.shortcutStyle)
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
        assertEquals(MainActivity.STYLE_BUTTONS, cleared[lg.id]?.shortcutStyle)
        assertEquals("nord", cleared[shield.id]?.themeId)
    }

    private fun testPrefs(): SharedPreferences = object : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String) = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = HashMap<String, Any?>()
            val removed = HashSet<String>()
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { removed.add(key) }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                removed.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
