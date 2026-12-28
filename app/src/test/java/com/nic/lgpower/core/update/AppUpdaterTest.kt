package com.nic.lgpower.core.update

import com.nic.lgpower.core.cache.AppIconCache
import com.nic.lgpower.core.network.LanHostValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun trustedGitHubUrlValidationRejectsUntrustedHostsAndHttp() {
        assertTrue(AppUpdater.isTrustedGitHubUrl(AppUpdater.LATEST_RELEASE_API))
        assertTrue(AppUpdater.isTrustedGitHubUrl("https://github.com/wikid24/TVPower/releases/download/v2026.12.3/tvpower-android-1.46.10.apk"))
        assertTrue(AppUpdater.isTrustedGitHubUrl("https://objects.githubusercontent.com/github-production-release-asset/12345"))
        assertFalse(AppUpdater.isTrustedGitHubUrl("http://github.com/wikid24/TVPower"))
        assertFalse(AppUpdater.isTrustedGitHubUrl("https://github.com.evil.com/tvpower.apk"))
        assertFalse(AppUpdater.isTrustedGitHubUrl("https://github.com@evil.com/tvpower.apk"))
        assertFalse(AppUpdater.isTrustedGitHubUrl("https://evil.com\\.githubusercontent.com/tvpower.apk"))
        assertFalse(AppUpdater.isTrustedGitHubUrl("https://github.com/wikid24/TVPower/releases/download/v1/a b.apk"))
        assertFalse(AppUpdater.isTrustedGitHubUrl("https://example.com/tvpower-android-1.46.0.apk"))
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
                  "browser_download_url": "https://github.com/wikid24/TVPower/releases/download/v1.46.0/server.exe"
                },
                {
                  "name": "tvpower-android-1.46.0.apk",
                  "size": 5765060,
                  "browser_download_url": "https://github.com/wikid24/TVPower/releases/download/v1.46.0/tvpower-android-1.46.0.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdater.parseLatestRelease(sample)
        assertNotNull(parsed)
        assertEquals("1.46.0", parsed!!.version)
        assertEquals("v1.46.0", parsed.tag)
        assertEquals("https://github.com/wikid24/TVPower/releases/download/v1.46.0/tvpower-android-1.46.0.apk", parsed.apkUrl)
        assertEquals(5765060L, parsed.apkSizeBytes)
    }

    @Test
    fun parseLatestReleaseDropsUntrustedAssetUrls() {
        val sample = """
            {
              "tag_name": "v1.46.99",
              "html_url": "https://evil.example/fake",
              "body": "Android App: v1.46.99",
              "assets": [
                {
                  "name": "tvpower-android-1.46.99.apk",
                  "size": 5000000,
                  "browser_download_url": "https://evil.example/malware.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdater.parseLatestRelease(sample)
        assertNotNull(parsed)
        assertNull(parsed!!.apkUrl)
        assertEquals(AppUpdater.RELEASES_URL, parsed.htmlUrl)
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
                  "browser_download_url": "https://github.com/wikid24/TVPower/releases/download/v1.46.4-s2.1.0/tvpower-android-1.46.4.apk"
                },
                {
                  "name": "tvpower-server-windows-x86_64-2.1.0.exe",
                  "size": 380000,
                  "browser_download_url": "https://github.com/wikid24/TVPower/releases/download/v1.46.4-s2.1.0/tvpower-server-windows-x86_64-2.1.0.exe"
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

    @Test
    fun webOsPrivateLanHostClassificationAndBoundedRead() {
        assertTrue(LanHostValidator.isPrivateLanHost("192.168.1.42"))
        assertTrue(LanHostValidator.isPrivateLanHost("10.0.0.5"))
        assertTrue(LanHostValidator.isPrivateLanHost("172.16.0.1"))
        assertTrue(LanHostValidator.isPrivateLanHost("172.31.255.254"))
        assertTrue(LanHostValidator.isPrivateLanHost("127.0.0.1"))
        assertTrue(LanHostValidator.isPrivateLanHost("lgwebostv.local"))
        assertFalse(LanHostValidator.isPrivateLanHost("play-lh.googleusercontent.com"))
        assertFalse(LanHostValidator.isPrivateLanHost("172.32.0.1"))
        assertFalse(LanHostValidator.isPrivateLanHost("8.8.8.8"))
        assertFalse(LanHostValidator.isPrivateLanHost("evil.com"))

        val small = ByteArray(100) { it.toByte() }
        assertEquals(100, AppIconCache.readBounded(small.inputStream(), 100)?.size)
        assertNull(AppIconCache.readBounded(small.inputStream(), 99))
    }

    @Test
    fun shouldAutoCheck_respects24HourCooldownAndSkippedVersion() {
        val dayMs = 24L * 60L * 60L * 1000L
        assertTrue(
            AppUpdater.shouldAutoCheck(
                nowMs = 1_000_000L + dayMs,
                lastCheckMs = 1_000_000L,
                skippedVersion = null,
                remoteVersion = "1.57.0",
                installedVersion = "1.56.5",
            )
        )
        assertFalse(
            AppUpdater.shouldAutoCheck(
                nowMs = 1_000_000L + dayMs - 1L,
                lastCheckMs = 1_000_000L,
                skippedVersion = null,
                remoteVersion = "1.57.0",
                installedVersion = "1.56.5",
            )
        )
        assertFalse(
            AppUpdater.shouldAutoCheck(
                nowMs = 1_000_000L + dayMs,
                lastCheckMs = 1_000_000L,
                skippedVersion = "1.57.0",
                remoteVersion = "1.57.0",
                installedVersion = "1.56.5",
            )
        )
        assertFalse(
            AppUpdater.shouldAutoCheck(
                nowMs = 1_000_000L + dayMs,
                lastCheckMs = 1_000_000L,
                skippedVersion = null,
                remoteVersion = "1.56.5",
                installedVersion = "1.56.5",
            )
        )
    }

    @Test
    fun apkFileNameForVersion_sanitizesAndPreventsPathTraversal() {
        assertEquals("tvpower-update-1.73.2.apk", AppUpdater.apkFileNameForVersion("1.73.2"))
        assertEquals("tvpower-update-v1.74.0-rc1.apk", AppUpdater.apkFileNameForVersion("v1.74.0-rc1"))
        assertEquals("tvpower-update.apk", AppUpdater.apkFileNameForVersion(null))
        assertEquals("tvpower-update.apk", AppUpdater.apkFileNameForVersion("   "))
        val sanitized = AppUpdater.apkFileNameForVersion("../../etc/passwd")
        assertFalse(sanitized.contains("/"))
        assertFalse(sanitized.contains("\\"))
        assertTrue(sanitized.startsWith("tvpower-update-") && sanitized.endsWith(".apk"))
    }

    @Test
    fun pendingInstall_tracksFreshNewerVersionAndClearsExpiredOrInstalled() {
        val prefs = com.nic.lgpower.testutil.InMemorySharedPreferences()
        val t0 = 1_000_000L
        AppUpdater.savePendingInstall(prefs, "1.74.0", nowMs = t0)

        assertEquals(
            "1.74.0",
            AppUpdater.getPendingInstallVersion(prefs, nowMs = t0 + 60_000L, installedVersion = "1.73.1"),
        )
        // Already updated -> returns null and clears prefs
        assertNull(
            AppUpdater.getPendingInstallVersion(prefs, nowMs = t0 + 60_000L, installedVersion = "1.74.0"),
        )
        assertNull(prefs.getString(AppUpdater.PREF_PENDING_INSTALL_VERSION, null))

        // Expired (> 10 minutes) -> returns null and clears prefs
        AppUpdater.savePendingInstall(prefs, "1.74.0", nowMs = t0)
        assertNull(
            AppUpdater.getPendingInstallVersion(
                prefs,
                nowMs = t0 + AppUpdater.PENDING_INSTALL_TTL_MS + 1L,
                installedVersion = "1.73.1",
            ),
        )
        assertNull(prefs.getString(AppUpdater.PREF_PENDING_INSTALL_VERSION, null))

        // Manual clear
        AppUpdater.savePendingInstall(prefs, "1.74.0", nowMs = t0)
        AppUpdater.clearPendingInstall(prefs)
        assertNull(AppUpdater.getPendingInstallVersion(prefs, nowMs = t0 + 1_000L, installedVersion = "1.73.1"))
    }

    @Test
    fun extractAndroidWhatsNewBullets_onlyIncludesAndroidSection() {
        val unifiedNotes = """
            ## TV Power — Android v1.73.2 & PC Server v2.5.0

            - **Android App:** v1.73.2
            - **PC Server:** v2.5.0

            ### Android App v1.73.2 (2026-12-26)
            - Fixed first-try APK install on Android Go tablets
            - Reorganized release notes

            ### PC Server v2.5.0 (2026-12-23)
            - Windows Service tray watchdog
            - Encrypted transport

            ### Downloads
            - **Android App (v1.73.2):** `tvpower-android-1.73.2.apk`
        """.trimIndent()

        assertEquals(
            listOf(
                "- Fixed first-try APK install on Android Go tablets",
                "- Reorganized release notes",
            ),
            AppUpdater.extractAndroidWhatsNewBullets(unifiedNotes),
        )

        // Also works even when an older release listed PC Server before Android App
        val legacyOrder = """
            ## TV Power — Android v1.73.1 & PC Server v2.5.0

            - **Android App:** v1.73.1
            - **PC Server:** v2.5.0

            ### PC Server v2.5.0 (2026-12-23)
            - Server bullet 1

            ### Android App v1.73.1 (2026-12-26)
            - Shield Kodi OK fix
        """.trimIndent()

        assertEquals(
            listOf("- Shield Kodi OK fix"),
            AppUpdater.extractAndroidWhatsNewBullets(legacyOrder),
        )
    }
}
