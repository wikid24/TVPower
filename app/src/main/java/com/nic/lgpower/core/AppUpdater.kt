package com.nic.lgpower.core

import android.content.Context
import android.os.Build
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.core.network.AppHttp
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import okhttp3.Request
import org.json.JSONObject

/**
 * Pure update-check, GitHub release parsing, HTTPS APK download, and signing-certificate
 * verification engine. All UI dialogs & installer prompts live in
 * `com.nic.lgpower.ui.settings.AppUpdaterUi`.
 */
object AppUpdater {

    const val LATEST_RELEASE_API = "https://api.github.com/repos/wikid24/TVPower/releases/latest"
    const val RELEASES_URL = "https://github.com/wikid24/TVPower/releases"

    internal const val PREF_LAST_CHECK_MS = "update_last_check_ms"
    internal const val PREF_SKIPPED_VERSION = "update_skipped_version"
    const val PREF_AUTO_CHECK_UPDATES = "auto_check_updates"
    internal const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    fun isAutoCheckEnabled(prefs: android.content.SharedPreferences): Boolean =
        prefs.getBoolean(PREF_AUTO_CHECK_UPDATES, true)

    fun setAutoCheckEnabled(prefs: android.content.SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_AUTO_CHECK_UPDATES, enabled).apply()
    }

    private val APK_VERSION_REGEX =
        Regex("""tvpower-android-v?(\d+(?:\.\d+)+)\.apk""", RegexOption.IGNORE_CASE)
    private val BODY_ANDROID_VERSION_REGEX =
        Regex("""Android(?:\s+App)?\s*:\**\s*v?(\d+(?:\.\d+)+)""", RegexOption.IGNORE_CASE)

    data class ReleaseInfo(
        val version: String,
        val tag: String,
        val notes: String,
        val apkUrl: String?,
        val apkSizeBytes: Long,
        val htmlUrl: String,
    )

    private const val MAX_APK_BYTES = 50L * 1024L * 1024L // 50 MiB

    private val http by lazy {
        AppHttp.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false) // Never allow HTTPS -> HTTP redirect downgrade
            .addNetworkInterceptor { chain ->
                val urlStr = chain.request().url.toString()
                if (!isTrustedGitHubUrl(urlStr)) {
                    throw java.io.IOException("Blocked untrusted redirect host")
                }
                chain.proceed(chain.request())
            }
            .build()
    }

    private val VALID_HOST_RE = Regex("^[a-z0-9.-]+$")

    /** Returns true only for HTTPS URLs hosted on official GitHub domains (no userinfo/backslashes/non-443 ports). */
    fun isTrustedGitHubUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
        if (!trimmed.startsWith("https://")) return false
        val rest = trimmed.removePrefix("https://")
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || authority.contains('@') || authority.contains('\\')) {
            return false
        }
        val host: String
        val colon = authority.lastIndexOf(':')
        if (colon >= 0) {
            val port = authority.substring(colon + 1)
            if (port != "443") return false
            host = authority.substring(0, colon)
        } else {
            host = authority
        }
        val lower = host.lowercase(java.util.Locale.US)
        if (!VALID_HOST_RE.matches(lower) || lower.contains("..")) return false
        return lower == "github.com" ||
            lower == "api.github.com" ||
            lower.endsWith(".githubusercontent.com")
    }

    /** Returns true if [remoteVersion] (e.g. "v1.46.4") is strictly newer than [currentVersion]. */
    fun isNewer(remoteVersion: String, currentVersion: String): Boolean {
        val r = parseSemver(remoteVersion)
        val c = parseSemver(currentVersion)
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun parseSemver(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-').substringBefore('+')
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split('.').map { it.toIntOrNull() ?: 0 }
    }

    /**
     * Parses a unified GitHub Release JSON payload and extracts Android's own version
     * independently of the PC Server version or release tag:
     *   1. `tvpower-android-<ver>.apk` asset filename
     *   2. `Android App: v<ver>` line in release notes
     *   3. Fallback to `tag_name`
     */
    fun parseLatestRelease(json: String): ReleaseInfo? = runCatching {
        val obj = JSONObject(json)
        val tag = obj.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val notes = obj.optString("body").trim()
        val rawHtmlUrl = obj.optString("html_url").trim()
        val htmlUrl = if (isTrustedGitHubUrl(rawHtmlUrl)) rawHtmlUrl else RELEASES_URL

        var preferredName: String? = null
        var preferredUrl: String? = null
        var preferredSize = 0L
        var fallbackName: String? = null
        var fallbackUrl: String? = null
        var fallbackSize = 0L

        val assets = obj.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                val size = a.optLong("size", 0L)
                if (!name.endsWith(".apk", ignoreCase = true) || !isTrustedGitHubUrl(url)) continue
                if (name.startsWith("tvpower-android", ignoreCase = true)) {
                    preferredName = name
                    preferredUrl = url
                    preferredSize = size
                    break
                } else if (fallbackUrl == null) {
                    fallbackName = name
                    fallbackUrl = url
                    fallbackSize = size
                }
            }
        }

        val apkName = preferredName ?: fallbackName
        val versionFromApk = apkName?.let { APK_VERSION_REGEX.find(it)?.groupValues?.getOrNull(1) }
        val versionFromBody = BODY_ANDROID_VERSION_REGEX.find(notes)?.groupValues?.getOrNull(1)
        val version = versionFromApk
            ?: versionFromBody
            ?: tag.removePrefix("v").removePrefix("V")

        ReleaseInfo(
            version = version,
            tag = tag,
            notes = notes,
            apkUrl = preferredUrl ?: fallbackUrl,
            apkSizeBytes = if (preferredUrl != null) preferredSize else fallbackSize,
            htmlUrl = htmlUrl,
        )
    }.getOrNull()

    fun fetchLatest(): Result<ReleaseInfo> = runCatching {
        val req = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "TVPower-Android/${BuildConfig.VERSION_NAME}")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("GitHub returned HTTP ${resp.code}")
            val body = AppHttp.readBoundedUtf8(resp.body, 512 * 1024)
                ?: error("Release response missing or too large")
            parseLatestRelease(body) ?: error("Invalid release response")
        }
    }

    internal fun shouldAutoCheck(
        nowMs: Long,
        lastCheckMs: Long,
        skippedVersion: String?,
        remoteVersion: String,
        installedVersion: String,
    ): Boolean {
        if (nowMs - lastCheckMs < AUTO_CHECK_INTERVAL_MS) return false
        if (!isNewer(remoteVersion, installedVersion)) return false
        return skippedVersion != remoteVersion
    }

    fun downloadApk(
        context: Context,
        url: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        isCancelled: () -> Boolean,
        activeCallRef: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>? = null,
        allowLoopbackForTest: Boolean = false,
    ): Result<File> = runCatching {
        if (!allowLoopbackForTest && !isTrustedGitHubUrl(url)) error("Untrusted update download URL")
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Remove any stale cached APK artifacts before downloading a fresh release
        dir.listFiles()?.forEach { it.delete() }
        val tmp = File(dir, "tvpower-update.apk.part")
        val out = File(dir, "tvpower-update.apk")

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "TVPower-Android/${BuildConfig.VERSION_NAME}")
            .build()
        val call = http.newCall(req)
        activeCallRef?.set(call)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                val finalUrl = resp.request.url.toString()
                if (!allowLoopbackForTest && !isTrustedGitHubUrl(finalUrl)) error("Redirected to untrusted host")
                val body = resp.body ?: error("Empty APK response")
                val total = body.contentLength()
                if (total > MAX_APK_BYTES) error("APK exceeds maximum allowed size")
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { fos ->
                        val buf = ByteArray(16 * 1024)
                        val magic = ByteArray(4)
                        var magicCount = 0
                        var downloaded = 0L
                        var headerChecked = false
                        while (true) {
                            if (isCancelled()) {
                                tmp.delete()
                                error("Cancelled")
                            }
                            val n = input.read(buf)
                            if (n <= 0) break
                            if (!headerChecked) {
                                val take = (4 - magicCount).coerceAtMost(n)
                                System.arraycopy(buf, 0, magic, magicCount, take)
                                magicCount += take
                                if (magicCount >= 4) {
                                    if (magic[0] != 0x50.toByte() || magic[1] != 0x4B.toByte()) {
                                        tmp.delete()
                                        error("Downloaded file is not a valid APK archive")
                                    }
                                    headerChecked = true
                                }
                            }
                            downloaded += n
                            if (downloaded > MAX_APK_BYTES) {
                                tmp.delete()
                                error("APK exceeds maximum allowed size")
                            }
                            fos.write(buf, 0, n)
                            onProgress(downloaded, total)
                        }
                        if (!headerChecked) {
                            tmp.delete()
                            error("Downloaded file is not a valid APK archive")
                        }
                        fos.flush()
                    }
                }
            }
        } finally {
            activeCallRef?.compareAndSet(call, null)
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        out
    }

    /**
     * Fails closed: requires the downloaded APK to declare our exact [Context.getPackageName]
     * and carry the exact same set of signing certificates as our installed app.
     */
    @Suppress("DEPRECATION")
    internal fun hasMatchingSignature(context: Context, apkFile: File): Boolean = runCatching {
        val pm = context.packageManager
        val installedSigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners
        } else {
            pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNATURES).signatures
        } ?: return false

        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, android.content.pm.PackageManager.GET_SIGNATURES)
        } ?: return false

        if (archiveInfo.packageName != context.packageName) return false

        val archiveSigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.signingInfo?.apkContentsSigners
        } else {
            archiveInfo.signatures
        } ?: return false

        if (installedSigs.isEmpty() || archiveSigs.isEmpty()) return false
        fun sha256Hex(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
        val installedDigests = installedSigs.map { sha256Hex(it.toByteArray()) }.toSet()
        val archiveDigests = archiveSigs.map { sha256Hex(it.toByteArray()) }.toSet()
        installedDigests == archiveDigests
    }.getOrDefault(false)
}
