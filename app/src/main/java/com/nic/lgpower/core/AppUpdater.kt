package com.nic.lgpower.core

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.core.network.AppHttp
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Request
import org.json.JSONObject

/**
 * Checks GitHub Releases for newer versions of TV Power, downloads the matching
 * `tvpower-android-<version>.apk` with live progress, and hands it to Android's package installer.
 */
object AppUpdater {

    const val LATEST_RELEASE_API = "https://api.github.com/repos/wikid24/TVPower/releases/latest"
    const val RELEASES_URL = "https://github.com/wikid24/TVPower/releases"

    private const val PREF_LAST_CHECK_MS = "update_last_check_ms"
    private const val PREF_SKIPPED_VERSION = "update_skipped_version"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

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

    private val checkInFlight = AtomicBoolean(false)
    private val downloadInFlight = AtomicBoolean(false)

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

    /** Manual check invoked from Settings › Check for updates. */
    fun checkInteractive(
        activity: AppCompatActivity,
        prefs: SharedPreferences,
        onDone: (() -> Unit)? = null,
    ) {
        if (!checkInFlight.compareAndSet(false, true)) {
            onDone?.invoke()
            return
        }
        Toast.makeText(activity, activity.getString(R.string.updater_checking), Toast.LENGTH_SHORT).show()
        AppExecutors.io {
            try {
                val res = fetchLatest()
                if (res.isSuccess) {
                    prefs.edit().putLong(PREF_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                }
                activity.runOnUiThread {
                    onDone?.invoke()
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    val info = res.getOrNull()
                    if (info == null) {
                        val err = res.exceptionOrNull()?.message ?: "Could not reach GitHub"
                        Toast.makeText(activity, activity.getString(R.string.updater_check_failed_fmt, err), Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    if (isNewer(info.version, BuildConfig.VERSION_NAME)) {
                        showUpdateDialog(activity, prefs, info, allowSkip = false)
                    } else {
                        Toast.makeText(
                            activity,
                            "TV Power v${BuildConfig.VERSION_NAME} is up to date",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            } finally {
                checkInFlight.set(false)
            }
        }
    }

    /** Gentle once-per-24h background check on app launch; never nags for a skipped version. */
    fun checkSilentlyIfDue(activity: AppCompatActivity, prefs: SharedPreferences) {
        val now = System.currentTimeMillis()
        val last = prefs.getLong(PREF_LAST_CHECK_MS, 0L)
        if (now - last < AUTO_CHECK_INTERVAL_MS) return
        if (!checkInFlight.compareAndSet(false, true)) return

        AppExecutors.io {
            try {
                val info = fetchLatest().getOrNull() ?: return@io
                // Stamp last-check timestamp only after a successful fetch so offline launches retry later
                prefs.edit().putLong(PREF_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                if (!shouldAutoCheck(
                        nowMs = now,
                        lastCheckMs = last,
                        skippedVersion = prefs.getString(PREF_SKIPPED_VERSION, null),
                        remoteVersion = info.version,
                        installedVersion = BuildConfig.VERSION_NAME,
                    )
                ) return@io
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    showUpdateDialog(activity, prefs, info, allowSkip = true)
                }
            } finally {
                checkInFlight.set(false)
            }
        }
    }

    private fun showUpdateDialog(
        activity: AppCompatActivity,
        prefs: SharedPreferences,
        info: ReleaseInfo,
        allowSkip: Boolean,
    ) {
        val sizeText = if (info.apkSizeBytes > 0) {
            val mb = info.apkSizeBytes / (1024.0 * 1024.0)
            String.format(java.util.Locale.US, " (%.1f MB)", mb)
        } else ""

        val summary = buildString {
            append("Installed: v").append(BuildConfig.VERSION_NAME)
            append("\nAvailable: v").append(info.version).append(sizeText)
            val bullets = info.notes
                .lines()
                .map { it.trim() }
                .filter { it.startsWith("-") || it.startsWith("*") }
                .take(5)
            if (bullets.isNotEmpty()) {
                append("\n\nWhat's new:\n")
                append(bullets.joinToString("\n"))
            }
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.updater_available_title_fmt, info.version))
            .setMessage(summary)
            .setPositiveButton(if (info.apkUrl != null) R.string.updater_download_install else R.string.updater_open_release) { _, _ ->
                if (info.apkUrl != null) {
                    startDownloadAndInstall(activity, info)
                } else {
                    openUrl(activity, info.htmlUrl)
                }
            }
            .setNegativeButton(R.string.updater_later, null)

        if (allowSkip) {
            builder.setNeutralButton(activity.getString(R.string.updater_skip_version_fmt, info.version)) { _, _ ->
                prefs.edit().putString(PREF_SKIPPED_VERSION, info.version).apply()
            }
        } else {
            builder.setNeutralButton(R.string.updater_view_github) { _, _ ->
                openUrl(activity, info.htmlUrl)
            }
        }
        builder.show()
    }

    private fun startDownloadAndInstall(activity: AppCompatActivity, info: ReleaseInfo) {
        val apkUrl = info.apkUrl ?: run {
            openUrl(activity, info.htmlUrl)
            return
        }
        if (!downloadInFlight.compareAndSet(false, true)) {
            Toast.makeText(activity, activity.getString(R.string.updater_already_downloading), Toast.LENGTH_SHORT).show()
            return
        }
        val d = activity.resources.displayMetrics.density
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val status = TextView(activity).apply {
            text = activity.getString(R.string.updater_connecting_github)
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * d).toInt()
            setPadding(pad, (16 * d).toInt(), pad, (8 * d).toInt())
            addView(bar)
            addView(status)
        }

        val cancelled = AtomicBoolean(false)
        val activeCallRef = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.updater_downloading_title_fmt, info.version))
            .setView(content)
            .setCancelable(false)
            .setNegativeButton(R.string.common_cancel) { _, _ ->
                cancelled.set(true)
                runCatching { activeCallRef.get()?.cancel() }
            }
            .show()

        val destroyObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                cancelled.set(true)
                runCatching { activeCallRef.get()?.cancel() }
                if (dialog.isShowing) runCatching { dialog.dismiss() }
            }
        }
        activity.lifecycle.addObserver(destroyObserver)
        dialog.setOnDismissListener { activity.lifecycle.removeObserver(destroyObserver) }

        var lastUiUpdateMs = 0L
        var lastPct = -1
        AppExecutors.io {
            try {
                val res = downloadApk(
                    context = activity.applicationContext,
                    url = apkUrl,
                    onProgress = { dl, total ->
                        val now = System.currentTimeMillis()
                        val effTotal = if (total > 0) total else info.apkSizeBytes
                        val pct = if (effTotal > 0) ((dl * 100L) / effTotal).toInt().coerceIn(0, 100) else -1
                        if (now - lastUiUpdateMs < 100L && pct == lastPct && pct < 100) return@downloadApk
                        lastUiUpdateMs = now
                        lastPct = pct
                        activity.runOnUiThread {
                            if (!dialog.isShowing) return@runOnUiThread
                            if (effTotal > 0) {
                                bar.isIndeterminate = false
                                bar.progress = pct
                                val dlMb = dl / (1024.0 * 1024.0)
                                val totMb = effTotal / (1024.0 * 1024.0)
                                status.text = activity.getString(R.string.updater_progress_mb_fmt, dlMb, totMb)
                            } else {
                                val dlMb = dl / (1024.0 * 1024.0)
                                status.text = activity.getString(R.string.updater_downloaded_mb_fmt, dlMb)
                            }
                        }
                    },
                    isCancelled = { cancelled.get() },
                    activeCallRef = activeCallRef,
                )
                val file = res.getOrNull()
                // Verify signing certificates off the main thread before invoking the installer UI
                val sigMatches = file != null && !cancelled.get() && hasMatchingSignature(activity.applicationContext, file)
                if (file != null && !sigMatches) {
                    runCatching { file.delete() }
                }
                activity.runOnUiThread {
                    if (dialog.isShowing) dialog.dismiss()
                    if (cancelled.get() || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (file == null) {
                        Toast.makeText(
                            activity,
                            "Download failed: ${res.exceptionOrNull()?.message ?: "unknown error"}",
                            Toast.LENGTH_LONG,
                        ).show()
                        return@runOnUiThread
                    }
                    launchApkInstaller(activity, file, sigMatches)
                }
            } finally {
                downloadInFlight.set(false)
            }
        }
    }

    private fun launchApkInstaller(activity: AppCompatActivity, apkFile: File, sigMatches: Boolean) {
        if (!sigMatches) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.updater_reinstall_title)
                .setMessage(
                    "This release was signed with a different key than your currently installed build " +
                        "(e.g. switching from an unsigned/debug build to a signed release).\n\n" +
                        "Uninstall TV Power once and install the release APK from GitHub — " +
                        "every update after that will install seamlessly in-place."
                )
                .setPositiveButton(R.string.updater_open_github_release) { _, _ -> openUrl(activity, RELEASES_URL) }
                .setNegativeButton(R.string.common_close, null)
                .show()
            return
        }

        if (!activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.updater_allow_installs_title)
                .setMessage(
                    "Android needs permission for TV Power to install its own updates.\n\n" +
                        "Enable \"Allow from this source\", then tap Install again."
                )
                .setPositiveButton(R.string.updater_open_settings) { _, _ ->
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}"),
                        )
                        activity.startActivity(intent)
                    }
                }
                .setNegativeButton(R.string.common_cancel, null)
                .show()
            return
        }

        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { activity.startActivity(intent) }.onFailure {
            Toast.makeText(activity, activity.getString(R.string.updater_installer_error), Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Fails closed: requires the downloaded APK to declare our exact [Context.getPackageName]
     * and carry the exact same set of signing certificates as our installed app.
     */
    @Suppress("DEPRECATION")
    private fun hasMatchingSignature(context: Context, apkFile: File): Boolean = runCatching {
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

    private fun openUrl(activity: AppCompatActivity, url: String) {
        val safeUrl = if (isTrustedGitHubUrl(url)) url else RELEASES_URL
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
        }
    }
}
