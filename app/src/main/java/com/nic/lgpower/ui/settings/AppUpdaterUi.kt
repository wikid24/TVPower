package com.nic.lgpower.ui.settings

import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
import com.nic.lgpower.core.update.AppUpdater
import com.nic.lgpower.ui.views.dp
import com.nic.lgpower.ui.views.isAlive
import com.nic.lgpower.ui.views.showManagedDialog
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call

/**
 * UI coordinator (dialogs, download progress, and package installer handoff) for [AppUpdater].
 * Keeps all Android UI widgets out of `core/AppUpdater.kt`.
 */
object AppUpdaterUi {

    private const val SESSION_PROMPT_TIMEOUT_MS = 6_000L

    private val checkInFlight = AtomicBoolean(false)
    private val downloadInFlight = AtomicBoolean(false)
    private val nextCommitToken = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeSessionRef = AtomicReference<ActiveSession?>(null)

    private class ActiveSession(
        val token: Long,
        val activityRef: WeakReference<ComponentActivity>,
        val dialogRef: WeakReference<AlertDialog>,
        val apkFile: File,
        @Volatile var sessionId: Int = -1,
        @Volatile var userPromptShown: Boolean = false,
        @Volatile var watchdog: Runnable? = null,
        val finished: AtomicBoolean = AtomicBoolean(false),
    )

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
        if (AppUpdater.isWithinAutoCheckCooldown(now, last)) return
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

    /**
     * Automatically resumes a pending in-app update after the user returns from Android's
     * "Install unknown apps" settings screen (including across Android 11+ process restarts).
     */
    fun resumePendingInstallIfReady(activity: ComponentActivity, prefs: SharedPreferences) {
        val pendingVersion = AppUpdater.getPendingInstallVersion(prefs) ?: return
        if (!activity.packageManager.canRequestPackageInstalls()) return
        AppUpdater.clearPendingInstall(prefs)
        if (!downloadInFlight.compareAndSet(false, true)) return

        val appCtx = activity.applicationContext
        val cancelled = AtomicBoolean(false)
        val (dialog, _, _) = showProgressDialog(
            activity = activity,
            title = activity.getString(R.string.updater_downloading_title_fmt, pendingVersion),
            initialStatus = activity.getString(R.string.updater_preparing_installer),
            onCancel = {
                cancelled.set(true)
                cancelActiveSession(appCtx)
            },
        ) ?: run {
            downloadInFlight.set(false)
            return
        }

        attachCancelOnDestroy(activity, dialog, cancelled, activeCallRef = null)

        AppExecutors.io {
            var handedOffToSession = false
            try {
                val cached = AppUpdater.findCachedApk(appCtx, pendingVersion)
                val sigMatches = cached != null && !cancelled.get() && AppUpdater.hasMatchingSignature(appCtx, cached)
                if (cached == null || !sigMatches) {
                    if (cached != null) runCatching { cached.delete() }
                    activity.runOnUiThread { dismissSafely(dialog) }
                    return@io
                }
                handedOffToSession = stageAndCommitInstallSession(
                    activity = activity,
                    dialog = dialog,
                    apkFile = cached,
                    cancelled = cancelled,
                )
            } finally {
                if (!handedOffToSession) {
                    downloadInFlight.set(false)
                }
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
            val bullets = AppUpdater.extractAndroidWhatsNewBullets(info.notes, maxBullets = 5)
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
                    startDownloadAndInstall(activity, prefs, info)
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

    private fun startDownloadAndInstall(
        activity: ComponentActivity,
        prefs: SharedPreferences,
        info: AppUpdater.ReleaseInfo,
    ) {
        val apkUrl = info.apkUrl ?: run {
            openUrl(activity, info.htmlUrl)
            return
        }
        if (!downloadInFlight.compareAndSet(false, true)) {
            Toast.makeText(activity, activity.getString(R.string.updater_already_downloading), Toast.LENGTH_SHORT).show()
            return
        }

        val cancelled = AtomicBoolean(false)
        val activeCallRef = AtomicReference<Call?>(null)
        val appCtx = activity.applicationContext
        val (dialog, bar, status) = showProgressDialog(
            activity = activity,
            title = activity.getString(R.string.updater_downloading_title_fmt, info.version),
            initialStatus = activity.getString(R.string.updater_connecting_github),
            onCancel = {
                cancelled.set(true)
                runCatching { activeCallRef.get()?.cancel() }
                cancelActiveSession(appCtx)
            },
        ) ?: run {
            downloadInFlight.set(false)
            return
        }

        attachCancelOnDestroy(activity, dialog, cancelled, activeCallRef)

        var lastUiUpdateMs = 0L
        var lastPct = -1
        AppExecutors.io {
            var handedOffToSession = false
            try {
                // Reuse an already-downloaded, signature-verified APK for this exact release if present
                val verifiedCached = AppUpdater.findCachedApk(appCtx, info.version, info.apkSizeBytes)
                    ?.takeIf { !cancelled.get() && AppUpdater.hasMatchingSignature(appCtx, it) }

                val file: File?
                val sigMatches: Boolean
                var downloadError: String? = null
                if (verifiedCached != null) {
                    file = verifiedCached
                    sigMatches = true
                } else {
                    val res = AppUpdater.downloadApk(
                        context = appCtx,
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
                        version = info.version,
                    )
                    file = res.getOrNull()
                    downloadError = res.exceptionOrNull()?.message
                    // Verify signing certificates off the main thread before invoking the installer UI
                    sigMatches = file != null && !cancelled.get() && AppUpdater.hasMatchingSignature(appCtx, file)
                    if (file != null && !sigMatches) {
                        runCatching { file.delete() }
                    }
                }

                if (cancelled.get()) {
                    activity.runOnUiThread { dismissSafely(dialog) }
                    return@io
                }
                if (file == null) {
                    activity.runOnUiThread {
                        dismissSafely(dialog)
                        if (!activity.isAlive()) return@runOnUiThread
                        val errMsg = downloadError ?: activity.getString(R.string.updater_unknown_error)
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.updater_download_failed_fmt, errMsg),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    return@io
                }
                if (!sigMatches) {
                    activity.runOnUiThread {
                        dismissSafely(dialog)
                        if (activity.isAlive()) showReinstallDialog(activity)
                    }
                    return@io
                }
                if (!appCtx.packageManager.canRequestPackageInstalls()) {
                    AppUpdater.savePendingInstall(prefs, info.version)
                    activity.runOnUiThread {
                        dismissSafely(dialog)
                        if (activity.isAlive()) showAllowInstallsDialog(activity, prefs)
                    }
                    return@io
                }

                // Update progress dialog while streaming directly into PackageInstaller.Session
                activity.runOnUiThread {
                    if (dialog.isShowing) {
                        bar.isIndeterminate = true
                        status.text = activity.getString(R.string.updater_preparing_installer)
                    }
                }
                handedOffToSession = stageAndCommitInstallSession(
                    activity = activity,
                    dialog = dialog,
                    apkFile = file,
                    cancelled = cancelled,
                )
            } finally {
                if (!handedOffToSession) {
                    downloadInFlight.set(false)
                }
            }
        }
    }

    /**
     * Stages [apkFile] into a native [android.content.pm.PackageInstaller.Session] and commits it.
     * Returns `true` if the session was committed and ownership of [downloadInFlight] transferred
     * to [activeSessionRef] (completed by [UpdateInstallReceiver] or the watchdog), or `false` if
     * it fell back immediately to `ACTION_VIEW`.
     */
    private fun stageAndCommitInstallSession(
        activity: ComponentActivity,
        dialog: AlertDialog,
        apkFile: File,
        cancelled: AtomicBoolean,
    ): Boolean {
        val appCtx = activity.applicationContext
        val token = nextCommitToken.incrementAndGet()
        val session = ActiveSession(
            token = token,
            activityRef = WeakReference(activity),
            dialogRef = WeakReference(dialog),
            apkFile = apkFile,
        )
        activeSessionRef.set(session)

        val watchdog = Runnable {
            val current = activeSessionRef.get()
            if (current !== session || !session.finished.compareAndSet(false, true)) return@Runnable
            activeSessionRef.compareAndSet(session, null)
            downloadInFlight.set(false)
            if (session.sessionId >= 0) {
                runCatching { appCtx.packageManager.packageInstaller.abandonSession(session.sessionId) }
            }
            dismissSafely(session.dialogRef.get())
            val act = session.activityRef.get()
            if (act != null && act.isAlive() && !cancelled.get()) {
                launchApkInstallerViaActionView(act, session.apkFile)
            }
        }
        session.watchdog = watchdog
        mainHandler.postDelayed(watchdog, SESSION_PROMPT_TIMEOUT_MS)

        val stageRes = AppUpdater.stageInstallSession(
            context = appCtx,
            apkFile = apkFile,
            statusReceiver = UpdateInstallReceiver::class.java,
            commitToken = token,
            extraTokenKey = UpdateInstallReceiver.EXTRA_COMMIT_TOKEN,
        )
        val sessionId = stageRes.getOrNull()
        if (sessionId == null || cancelled.get()) {
            mainHandler.removeCallbacks(watchdog)
            activeSessionRef.compareAndSet(session, null)
            session.finished.set(true)
            if (sessionId != null) {
                runCatching { appCtx.packageManager.packageInstaller.abandonSession(sessionId) }
            }
            activity.runOnUiThread {
                dismissSafely(dialog)
                if (!cancelled.get() && activity.isAlive()) {
                    launchApkInstallerViaActionView(activity, apkFile)
                }
            }
            return false
        }
        session.sessionId = sessionId
        return true
    }

    internal fun onSessionUserAction(appCtx: Context, token: Long, confirmIntent: Intent?) {
        mainHandler.post {
            val session = activeSessionRef.get()
            if (session == null || session.token != token || session.finished.get()) return@post
            session.watchdog?.let { mainHandler.removeCallbacks(it) }
            session.userPromptShown = true
            downloadInFlight.set(false)
            dismissSafely(session.dialogRef.get())

            val activity = session.activityRef.get()
            if (confirmIntent == null) {
                if (activity != null && activity.isAlive()) {
                    launchApkInstallerViaActionView(activity, session.apkFile)
                }
                return@post
            }
            if (activity != null && activity.isAlive()) {
                launchWhenResumed(activity) { resumedActivity ->
                    val launched = runCatching {
                        resumedActivity.startActivity(confirmIntent)
                        true
                    }.getOrDefault(false) || runCatching {
                        resumedActivity.startActivity(Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    }.getOrDefault(false)
                    if (!launched) {
                        launchApkInstallerViaActionView(resumedActivity, session.apkFile)
                    }
                }
            } else {
                runCatching {
                    appCtx.startActivity(Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }

    internal fun onSessionFinished(token: Long, success: Boolean, aborted: Boolean, message: String?) {
        mainHandler.post {
            val session = activeSessionRef.get()
            if (session == null || session.token != token) return@post
            if (!session.finished.compareAndSet(false, true)) return@post
            session.watchdog?.let { mainHandler.removeCallbacks(it) }
            activeSessionRef.compareAndSet(session, null)
            downloadInFlight.set(false)
            dismissSafely(session.dialogRef.get())

            if (success || aborted) return@post
            val activity = session.activityRef.get()
            if (activity == null || !activity.isAlive()) return@post
            if (!session.userPromptShown) {
                // Session failed before the user ever saw the prompt (e.g. OEM quirk); fall back
                launchApkInstallerViaActionView(activity, session.apkFile)
            } else {
                val toastText = if (!message.isNullOrBlank()) {
                    "${activity.getString(R.string.updater_installer_error)}: $message"
                } else {
                    activity.getString(R.string.updater_installer_error)
                }
                Toast.makeText(activity, toastText, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun cancelActiveSession(appCtx: Context) {
        val session = activeSessionRef.getAndSet(null) ?: return
        session.finished.set(true)
        session.watchdog?.let { mainHandler.removeCallbacks(it) }
        downloadInFlight.set(false)
        if (session.sessionId >= 0) {
            runCatching { appCtx.packageManager.packageInstaller.abandonSession(session.sessionId) }
        }
    }

    private fun showProgressDialog(
        activity: ComponentActivity,
        title: String,
        initialStatus: String,
        onCancel: () -> Unit,
    ): Triple<AlertDialog, ProgressBar, TextView>? {
        val theme = com.nic.lgpower.ui.theme.ThemeManager.getActiveTheme(activity)
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val status = TextView(activity).apply {
            text = initialStatus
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
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(content)
            .setCancelable(false)
            .setNegativeButton(R.string.common_cancel) { _, _ -> onCancel() }
            .create()
        if (!activity.showManagedDialog(dialog)) return null
        com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
        return Triple(dialog, bar, status)
    }

    private fun attachCancelOnDestroy(
        activity: ComponentActivity,
        dialog: AlertDialog,
        cancelled: AtomicBoolean,
        activeCallRef: AtomicReference<Call?>?,
    ) {
        val appCtx = activity.applicationContext
        val destroyObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                cancelled.set(true)
                runCatching { activeCallRef?.get()?.cancel() }
                cancelActiveSession(appCtx)
                dismissSafely(dialog)
            }
        }
        activity.lifecycle.addObserver(destroyObserver)
        dialog.setOnDismissListener { activity.lifecycle.removeObserver(destroyObserver) }
    }

    private fun showReinstallDialog(activity: ComponentActivity) {
        val theme = com.nic.lgpower.ui.theme.ThemeManager.getActiveTheme(activity)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.updater_reinstall_title)
            .setMessage(R.string.updater_reinstall_msg)
            .setPositiveButton(R.string.updater_open_github_release) { _, _ -> openUrl(activity, AppUpdater.RELEASES_URL) }
            .setNegativeButton(R.string.common_close, null)
            .create()
        activity.showManagedDialog(dialog)
        com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
    }

    private fun showAllowInstallsDialog(activity: ComponentActivity, prefs: SharedPreferences) {
        val theme = com.nic.lgpower.ui.theme.ThemeManager.getActiveTheme(activity)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.updater_allow_installs_title)
            .setMessage(R.string.updater_allow_installs_msg)
            .setPositiveButton(R.string.updater_open_settings) { _, _ ->
                // Attach a one-shot ON_RESUME observer so returning from Settings automatically
                // resumes installation even from Activities that don't hook onResume directly.
                var leftActivity = false
                val resumeObserver = object : LifecycleEventObserver {
                    override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: Lifecycle.Event) {
                        when (event) {
                            Lifecycle.Event.ON_PAUSE -> leftActivity = true
                            Lifecycle.Event.ON_RESUME -> if (leftActivity) {
                                activity.lifecycle.removeObserver(this)
                                resumePendingInstallIfReady(activity, prefs)
                            }
                            Lifecycle.Event.ON_DESTROY -> activity.lifecycle.removeObserver(this)
                            else -> Unit
                        }
                    }
                }
                activity.lifecycle.addObserver(resumeObserver)
                runCatching {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}"),
                    )
                    activity.startActivity(intent)
                }.onFailure {
                    activity.lifecycle.removeObserver(resumeObserver)
                }
            }
            .setNegativeButton(R.string.common_cancel) { _, _ ->
                AppUpdater.clearPendingInstall(prefs)
            }
            .create()
        activity.showManagedDialog(dialog)
        com.nic.lgpower.ui.views.UiKit.styleAlertDialog(dialog, theme)
    }

    /**
     * Hardened `ACTION_VIEW` fallback used only if [android.content.pm.PackageInstaller.Session]
     * fails or times out. Sets [ClipData], explicitly grants URI permission to all resolved
     * installer packages (for `InstallStart -> InstallStaging` trampolines), waits until the
     * host Activity is resumed & dialog teardown settles, and starts in-task without
     * `FLAG_ACTIVITY_NEW_TASK` first to avoid Android 10/11 cold-start drops.
     */
    private fun launchApkInstallerViaActionView(activity: ComponentActivity, apkFile: File) {
        launchWhenResumed(activity) { resumedActivity ->
            val uri = runCatching {
                FileProvider.getUriForFile(
                    resumedActivity,
                    "${resumedActivity.packageName}.fileprovider",
                    apkFile,
                )
            }.getOrNull() ?: run {
                Toast.makeText(resumedActivity, resumedActivity.getString(R.string.updater_installer_error), Toast.LENGTH_LONG).show()
                return@launchWhenResumed
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri(null, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                val handlers = resumedActivity.packageManager.queryIntentActivities(
                    intent,
                    PackageManager.MATCH_DEFAULT_ONLY,
                )
                for (info in handlers) {
                    resumedActivity.grantUriPermission(
                        info.activityInfo.packageName,
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            val launched = runCatching {
                resumedActivity.startActivity(intent)
                true
            }.getOrDefault(false) || runCatching {
                resumedActivity.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (!launched) {
                Toast.makeText(resumedActivity, resumedActivity.getString(R.string.updater_installer_error), Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Runs [action] once [activity] is actively resumed and after a single frame post so any
     * dismissed progress dialog finishes tearing down its window before launching the installer.
     * Prevents Android 10+ background-activity-launch (BAL) silent drops when the screen dimmed
     * or focus momentarily shifted during download.
     */
    private fun launchWhenResumed(activity: ComponentActivity, action: (ComponentActivity) -> Unit) {
        if (!activity.isAlive()) return
        val dispatchOnNextFrame: () -> Unit = {
            if (activity.isAlive()) {
                val decor = activity.window?.decorView
                if (decor != null) {
                    decor.post {
                        if (!activity.isAlive()) return@post
                        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            action(activity)
                        } else {
                            launchWhenResumed(activity, action)
                        }
                    }
                } else if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    action(activity)
                }
            }
        }
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            dispatchOnNextFrame()
            return
        }
        val observer = object : LifecycleEventObserver {
            override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        activity.lifecycle.removeObserver(this)
                        dispatchOnNextFrame()
                    }
                    Lifecycle.Event.ON_DESTROY -> activity.lifecycle.removeObserver(this)
                    else -> Unit
                }
            }
        }
        activity.lifecycle.addObserver(observer)
    }

    private fun dismissSafely(dialog: AlertDialog?) {
        if (dialog != null && dialog.isShowing) {
            runCatching { dialog.dismiss() }
        }
    }

    private fun openUrl(activity: ComponentActivity, url: String) {
        val safeUrl = if (AppUpdater.isTrustedGitHubUrl(url)) url else AppUpdater.RELEASES_URL
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
        }
    }
}
