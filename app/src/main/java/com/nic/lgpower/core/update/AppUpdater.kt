package com.nic.lgpower.core.update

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
    internal const val PREF_PENDING_INSTALL_VERSION = "update_pending_install_version"
    internal const val PREF_PENDING_INSTALL_AT_MS = "update_pending_install_at_ms"
    const val PREF_AUTO_CHECK_UPDATES = "auto_check_updates"
    internal const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    internal const val PENDING_INSTALL_TTL_MS = 10L * 60L * 1000L

    fun isAutoCheckEnabled(prefs: android.content.SharedPreferences): Boolean =
        prefs.getBoolean(PREF_AUTO_CHECK_UPDATES, true)

    fun setAutoCheckEnabled(prefs: android.content.SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_AUTO_CHECK_UPDATES, enabled).apply()
    }

    internal fun savePendingInstall(
        prefs: android.content.SharedPreferences,
        version: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        prefs.edit()
            .putString(PREF_PENDING_INSTALL_VERSION, version)
            .putLong(PREF_PENDING_INSTALL_AT_MS, nowMs)
            .apply()
    }

    internal fun clearPendingInstall(prefs: android.content.SharedPreferences) {
        prefs.edit()
            .remove(PREF_PENDING_INSTALL_VERSION)
            .remove(PREF_PENDING_INSTALL_AT_MS)
            .apply()
    }

    /**
     * Returns the pending update version waiting for `REQUEST_INSTALL_PACKAGES` approval, or
     * `null` if none is pending, expired (> 10 min), or already installed.
     */
    internal fun getPendingInstallVersion(
        prefs: android.content.SharedPreferences,
        nowMs: Long = System.currentTimeMillis(),
        installedVersion: String = BuildConfig.VERSION_NAME,
    ): String? {
        val version = prefs.getString(PREF_PENDING_INSTALL_VERSION, null)?.trim().orEmpty()
        if (version.isEmpty()) return null
        val savedAt = prefs.getLong(PREF_PENDING_INSTALL_AT_MS, 0L)
        val age = nowMs - savedAt
        if (savedAt <= 0L || age < 0L || age > PENDING_INSTALL_TTL_MS || !isNewer(version, installedVersion)) {
            clearPendingInstall(prefs)
            return null
        }
        return version
    }

    internal fun apkFileNameForVersion(version: String?): String {
        val safe = version.orEmpty().trim()
            .replace(Regex("[^0-9A-Za-z._-]"), "")
            .trim('.')
            .take(32)
        return if (safe.isEmpty()) "tvpower-update.apk" else "tvpower-update-$safe.apk"
    }

    internal fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    /**
     * Returns a previously downloaded APK for [version] if present and non-empty (and matching
     * [expectedSizeBytes] when known). Callers MUST still verify [hasMatchingSignature] off-thread.
     */
    internal fun findCachedApk(
        context: Context,
        version: String,
        expectedSizeBytes: Long = 0L,
    ): File? {
        val file = File(updatesDir(context), apkFileNameForVersion(version))
        if (!file.exists() || !file.isFile) return null
        val len = file.length()
        if (len <= 0L || len > MAX_APK_BYTES) return null
        if (expectedSizeBytes > 0L && len != expectedSizeBytes) return null
        return file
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
        if (!VALID_HOST_RE.matches(lower) || lower.contains("..") || lower.startsWith('.') || lower.endsWith('.')) {
            return false
        }
        return lower == "github.com" ||
            lower == "api.github.com" ||
            (lower.endsWith(".githubusercontent.com") && lower.length > ".githubusercontent.com".length)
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

    private val ANDROID_SECTION_HEADING_RE = Regex("""^#+\s+Android(?:\s+App)?\b.*""", RegexOption.IGNORE_CASE)
    private val SKIPPED_SECTION_HEADING_RE = Regex("""^#+\s+(?:PC\s+Server|Downloads?)\b.*""", RegexOption.IGNORE_CASE)
    private val VERSION_SUMMARY_BULLET_RE = Regex("""^[-*]\s+\*{0,2}(?:Android(?:\s+App)?|PC\s+Server)\s*:\*{0,2}\s*v?\d.*""", RegexOption.IGNORE_CASE)

    /**
     * Extracts only the Android App changelog bullets from a unified GitHub Release body for the
     * in-app "What's new" prompt—excluding PC Server notes, Downloads links, and version-summary
     * header bullets.
     */
    internal fun extractAndroidWhatsNewBullets(notes: String, maxBullets: Int = 5): List<String> {
        val trimmedLines = notes.lines().map { it.trim() }
        val androidHeadingIdx = trimmedLines.indexOfFirst { ANDROID_SECTION_HEADING_RE.matches(it) }
        if (androidHeadingIdx >= 0) {
            val out = mutableListOf<String>()
            for (i in (androidHeadingIdx + 1) until trimmedLines.size) {
                val line = trimmedLines[i]
                if (line.startsWith("#")) break
                if (line.startsWith("- ") || line.startsWith("* ")) {
                    out += line
                    if (out.size >= maxBullets) break
                }
            }
            return out
        }
        // Fallback for older/custom releases without an explicit "### Android App" heading
        val out = mutableListOf<String>()
        var skippingSection = false
        for (line in trimmedLines) {
            if (line.startsWith("#")) {
                skippingSection = SKIPPED_SECTION_HEADING_RE.matches(line)
                continue
            }
            if (skippingSection) continue
            if ((line.startsWith("- ") || line.startsWith("* ")) && !VERSION_SUMMARY_BULLET_RE.matches(line)) {
                out += line
                if (out.size >= maxBullets) break
            }
        }
        return out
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

    internal fun isWithinAutoCheckCooldown(nowMs: Long, lastCheckMs: Long): Boolean {
        val elapsed = nowMs - lastCheckMs
        // If wall-clock jumped backward (`elapsed < 0`), do not stall auto-update checks indefinitely.
        return elapsed in 0 until AUTO_CHECK_INTERVAL_MS
    }

    internal fun shouldAutoCheck(
        nowMs: Long,
        lastCheckMs: Long,
        skippedVersion: String?,
        remoteVersion: String,
        installedVersion: String,
    ): Boolean {
        if (isWithinAutoCheckCooldown(nowMs, lastCheckMs)) return false
        if (!isNewer(remoteVersion, installedVersion)) return false
        return skippedVersion != remoteVersion
    }

    fun downloadApk(
        context: Context,
        url: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        isCancelled: () -> Boolean,
        activeCallRef: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>? = null,
        version: String? = null,
    ): Result<File> = runCatching {
        if (!isTrustedGitHubUrl(url)) error("Untrusted update download URL")
        val dir = updatesDir(context).apply { mkdirs() }
        // Remove any stale cached APK artifacts before downloading a fresh release
        dir.listFiles()?.forEach { it.delete() }
        val tmp = File(dir, "tvpower-update.apk.part")
        val out = File(dir, apkFileNameForVersion(version))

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
                if (!isTrustedGitHubUrl(finalUrl)) error("Redirected to untrusted host")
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
                        runCatching { fos.fd.sync() }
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
     * Streams a verified APK directly into Android's [android.content.pm.PackageInstaller.Session]
     * and commits it so `system_server` immediately delivers `STATUS_PENDING_USER_ACTION` with a
     * direct confirmation Intent — bypassing the `FileProvider` + `InstallStart` + `InstallStaging`
     * cold-start trampoline that frequently stalls on low-RAM Android Go / OEM tablets.
     */
    internal fun stageInstallSession(
        context: Context,
        apkFile: File,
        statusReceiver: Class<out android.content.BroadcastReceiver>,
        commitToken: Long,
        extraTokenKey: String,
    ): Result<Int> = runCatching {
        require(apkFile.exists() && apkFile.isFile && apkFile.length() > 0L) {
            "APK file missing or empty"
        }
        val appCtx = context.applicationContext
        val installer = appCtx.packageManager.packageInstaller
        // Clean up any stale uncommitted sessions owned by us before creating a new one
        runCatching {
            installer.mySessions.forEach { info ->
                runCatching { installer.abandonSession(info.sessionId) }
            }
        }
        val params = android.content.pm.PackageInstaller.SessionParams(
            android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL,
        ).apply {
            setSize(apkFile.length())
            setAppPackageName(appCtx.packageName)
            setInstallReason(android.content.pm.PackageManager.INSTALL_REASON_USER)
        }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0L, apkFile.length()).use { out ->
                    apkFile.inputStream().use { input ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    session.fsync(out)
                }
                val callbackIntent = android.content.Intent(appCtx, statusReceiver).apply {
                    putExtra(extraTokenKey, commitToken)
                }
                val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_MUTABLE
                } else {
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = android.app.PendingIntent.getBroadcast(
                    appCtx,
                    sessionId,
                    callbackIntent,
                    piFlags,
                )
                session.commit(pendingIntent.intentSender)
                committed = true
            }
        } finally {
            if (!committed) {
                runCatching { installer.abandonSession(sessionId) }
            }
        }
        sessionId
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

        val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            archiveInfo.versionCode.toLong()
        }
        if (archiveVersionCode <= BuildConfig.VERSION_CODE.toLong()) return false
        if (!BuildConfig.DEBUG) {
            val appFlags = archiveInfo.applicationInfo?.flags ?: return false
            if ((appFlags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return false
        }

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
