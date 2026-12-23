package com.nic.lgpower.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLocaleManagerTest {

    @Test
    fun normalizeTag_handlesRegionalVariantsAndUnknownTags() {
        assertEquals(AppLocaleManager.TAG_SYSTEM, AppLocaleManager.normalizeTag(null))
        assertEquals(AppLocaleManager.TAG_SYSTEM, AppLocaleManager.normalizeTag(""))
        assertEquals(AppLocaleManager.TAG_SYSTEM, AppLocaleManager.normalizeTag("   "))
        assertEquals("en", AppLocaleManager.normalizeTag("en"))
        assertEquals("en", AppLocaleManager.normalizeTag("en-US"))
        assertEquals("en", AppLocaleManager.normalizeTag("EN_GB"))
        assertEquals("fr", AppLocaleManager.normalizeTag("fr"))
        assertEquals("fr", AppLocaleManager.normalizeTag("fr-CA"))
        assertEquals("fr", AppLocaleManager.normalizeTag("fr_FR"))
        assertEquals(AppLocaleManager.TAG_SYSTEM, AppLocaleManager.normalizeTag("de-DE"))
    }

    @Test
    fun supportedLanguages_includeEnglishAndFrenchWithNativeNames() {
        val map = AppLocaleManager.SUPPORTED_LANGUAGES.associate { it.tag to it.nativeName }
        assertEquals("English", map["en"])
        assertEquals("Français", map["fr"])
        assertTrue(map.size >= 2)
    }
}
