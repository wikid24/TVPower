package com.nic.lgpower

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun semverComparisonHandlesVPrefixAndMultiDigitVersions() {
        assertTrue(AppUpdater.isNewer("v1.46.0", "1.45.2"))
        assertTrue(AppUpdater.isNewer("1.45.10", "1.45.2"))
        assertTrue(AppUpdater.isNewer("2.0.0", "1.99.99"))
        assertFalse(AppUpdater.isNewer("v1.45.2", "1.45.2"))
        assertFalse(AppUpdater.isNewer("1.45.1", "1.45.2"))
        assertFalse(AppUpdater.isNewer("v1.44.9", "1.45.2"))
    }

    @Test
    fun parseLatestReleasePrefersNamedAndroidApkAsset() {
        val sample = """
            {
              "tag_name": "v1.46.0",
              "html_url": "https://github.com/wikid24/TVPower/releases/tag/v1.46.0",
              "body": "## TV Power 1.46.0\n- Added updater",
              "assets": [
                {
                  "name": "tvpower-server-windows-x86_64.exe",
                  "size": 350000,
                  "browser_download_url": "https://example.com/server.exe"
                },
                {
                  "name": "tvpower-android-1.46.0.apk",
                  "size": 5765060,
                  "browser_download_url": "https://example.com/tvpower-android-1.46.0.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdater.parseLatestRelease(sample)
        assertNotNull(parsed)
        assertEquals("1.46.0", parsed!!.version)
        assertEquals("v1.46.0", parsed.tag)
        assertEquals("https://example.com/tvpower-android-1.46.0.apk", parsed.apkUrl)
        assertEquals(5765060L, parsed.apkSizeBytes)
    }

    @Test
    fun unifiedReleaseWithOnlyServerUpdateDoesNotTriggerAndroidUpdate() {
        val unified = """
            {
              "tag_name": "v1.46.4-s2.1.0",
              "html_url": "https://github.com/wikid24/TVPower/releases/tag/v1.46.4-s2.1.0",
              "body": "Android App: v1.46.4\nPC Server: v2.1.0",
              "assets": [
                {
                  "name": "tvpower-android-1.46.4.apk",
                  "size": 1421191,
                  "browser_download_url": "https://example.com/tvpower-android-1.46.4.apk"
                },
                {
                  "name": "tvpower-server-windows-x86_64-2.1.0.exe",
                  "size": 380000,
                  "browser_download_url": "https://example.com/tvpower-server-windows-x86_64-2.1.0.exe"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdater.parseLatestRelease(unified)
        assertNotNull(parsed)
        assertEquals("1.46.4", parsed!!.version)
        assertFalse(AppUpdater.isNewer(parsed.version, "1.46.4"))
        assertTrue(AppUpdater.isNewer(parsed.version, "1.46.3"))
    }
}
