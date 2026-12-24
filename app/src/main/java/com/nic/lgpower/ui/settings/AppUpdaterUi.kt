package com.nic.lgpower.ui.settings

import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.nic.lgpower.BuildConfig
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppUpdater
import com.nic.lgpower.ui.views.dp
import com.nic.lgpower.ui.views.isAlive
import com.nic.lgpower.ui.views.showManagedDialog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call

/**
 * UI coordinator (dialogs, download progress, and package installer handoff) for [AppUpdater].
 * Keeps all Android UI widgets out of `core/AppUpdater.kt`.
 */
object AppUpdaterUi {

    private val checkInFlight = AtomicBoolean(false)
    private val downloadInFlight = AtomicBoolean(false)

    /** Manual check invoked from Settings › Check for updates. */
    fun checkInteractive(
        activity: ComponentActivity,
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
                val res = AppUpdater.fetchLatest()
                if (res.isSuccess) {
                    prefs.edit().putLong(AppUpdater.PREF_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                }
                activity.runOnUiThread {
                    onDone?.invoke()
                    if (!activity.isAlive()) return@runOnUiThread
                    val info = res.getOrNull()
                    if (info == null) {
                        val err = res.exceptionOrNull()?.message ?: activity.getString(R.string.updater_could_not_reach)
                        Toast.makeText(activity, activity.getString(R.string.updater_check_failed_fmt, err), Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    if (AppUpdater.isNewer(info.version, BuildConfig.VERSION_NAME)) {
                        showUpdateDialog(activity, prefs, info, allowSkip = false)
                    } else {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.updater_up_to_date_fmt, BuildConfig.VERSION_NAME),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            } finally {
                checkInFlight.set(false)
            }
        }
    }

    /** Gentle once-per-24h background check on app launch; respects the auto-check toggle. */
    fun checkSilentlyIfDue(activity: ComponentActivity, prefs: SharedPreferences) {
        if (!AppUpdater.isAutoCheckEnabled(prefs)) return
        val now = System.currentTimeMillis()
        val last = prefs.getLong(AppUpdater.PREF_LAST_CHECK_MS, 0L)
        if (now - last < AppUpdater.AUTO_CHECK_INTERVAL_MS) return
        if (!checkInFlight.compareAndSet(false, true)) return

        AppExecutors.io {
            try {
                val info = AppUpdater.fetchLatest().getOrNull() ?: return@io
                // Stamp last-check timestamp only after a successful fetch so offline launches retry later
                prefs.edit().putLong(AppUpdater.PREF_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                if (!AppUpdater.shouldAutoCheck(
                        nowMs = now,
                        lastCheckMs = last,
                        skippedVersion = prefs.getString(AppUpdater.PREF_SKIPPED_VERSION, null),
                        remoteVersion = info.version,
                        installedVersion = BuildConfig.VERSION_NAME,
                    )
                ) return@io
                activity.runOnUiThread {
                    if (!activity.isAlive()) return@runOnUiThread
                    showUpdateDialog(activity, prefs, info, allowSkip = true)
                }
            } finally {
                checkInFlight.set(false)
            }
        }
    }

    private fun showUpdateDialog(
        activity: ComponentActivity,
        prefs: SharedPreferences,
        info: AppUpdater.ReleaseInfo,
        allowSkip: Boolean,
    ) {
        val summary = buildString {
            if (info.apkSizeBytes > 0) {
                val mb = info.apkSizeBytes / (1024.0 * 1024.0)
                append(
                    activity.getString(
                        R.string.updater_installed_available_size_fmt,
                        BuildConfig.VERSION_NAME,
                        info.version,
                        mb,
                    ),
                )
            } else {
                append(
                    activity.getString(
                        R.string.updater_installed_available_fmt,
                        BuildConfig.VERSION_NAME,
                        info.version,
                    ),
                )
            }
            val bullets = info.notes
                .lines()
                .map { it.trim() }
                .filter { it.startsWith("-") || it.startsWith("*") }
                .take(5)
            if (bullets.isNotEmpty()) {
                append(activity.getString(R.string.updater_whats_new_header))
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
                prefs.edit().putString(AppUpdater.PREF_SKIPPED_VERSION, info.version).apply()
            }
        } else {
            builder.setNeutralButton(R.string.updater_view_github) { _, _ ->
                openUrl(activity, info.htmlUrl)
            }
        }
        val dialog = builder.create()
        activity.showManagedDialog(dialog)
        com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, com.nic.lgpower.ui.theme.ThemeManager.getActiveTheme(activity))
    }

    private fun startDownloadAndInstall(activity: ComponentActivity, info: AppUpdater.ReleaseInfo) {
        val apkUrl = info.apkUrl ?: run {
            openUrl(activity, info.htmlUrl)
            return
        }
        if (!downloadInFlight.compareAndSet(false, true)) {
            Toast.makeText(activity, activity.getString(R.string.updater_already_downloading), Toast.LENGTH_SHORT).show()
            return
        }
        val theme = com.nic.lgpower.ui.theme.ThemeManager.getActiveTheme(activity)
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val status = TextView(activity).apply {
            text = activity.getString(R.string.updater_connecting_github)
            setTextColor(theme.secondaryText)
            setPadding(0, activity.dp(8), 0, 0)
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = activity.dp(20)
            setPadding(pad, activity.dp(16), pad, activity.dp(8))
            addView(bar)
            addView(status)
        }

        val cancelled = AtomicBoolean(false)
        val activeCallRef = AtomicReference<Call?>(null)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.updater_downloading_title_fmt, info.version))
            .setView(content)
            .setCancelable(false)
            .setNegativeButton(R.string.common_cancel) { _, _ ->
                cancelled.set(true)
                runCatching { activeCallRef.get()?.cancel() }
            }
            .show()
        com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)

        val destroyObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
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
                val res = AppUpdater.downloadApk(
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
                val sigMatches = file != null && !cancelled.get() && AppUpdater.hasMatchingSignature(activity.applicationContext, file)
                if (file != null && !sigMatches) {
                    runCatching { file.delete() }
                }
                activity.runOnUiThread {
                    if (dialog.isShowing) dialog.dismiss()
                    if (cancelled.get() || !activity.isAlive()) return@runOnUiThread
                    if (file == null) {
                        val errMsg = res.exceptionOrNull()?.message ?: activity.getString(R.string.updater_unknown_error)
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.updater_download_failed_fmt, errMsg),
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

    private fun launchApkInstaller(activity: ComponentActivity, apkFile: File, sigMatches: Boolean) {
        val theme = com.nic.lgpower.ui.theme.ThemeManager.getActiveTheme(activity)
        if (!sigMatches) {
            val dialog = AlertDialog.Builder(activity)
                .setTitle(R.string.updater_reinstall_title)
                .setMessage(R.string.updater_reinstall_msg)
                .setPositiveButton(R.string.updater_open_github_release) { _, _ -> openUrl(activity, AppUpdater.RELEASES_URL) }
                .setNegativeButton(R.string.common_close, null)
                .create()
            activity.showManagedDialog(dialog)
            com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
            return
        }

        if (!activity.packageManager.canRequestPackageInstalls()) {
            val dialog = AlertDialog.Builder(activity)
                .setTitle(R.string.updater_allow_installs_title)
                .setMessage(R.string.updater_allow_installs_msg)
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
                .create()
            activity.showManagedDialog(dialog)
            com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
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

    private fun openUrl(activity: ComponentActivity, url: String) {
        val safeUrl = if (AppUpdater.isTrustedGitHubUrl(url)) url else AppUpdater.RELEASES_URL
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
        }
    }
}
