package com.nic.lgpower.quickaccess

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.DeviceCapabilities
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.core.network.HomeNetworkDetector
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.ui.main.MainActivity
import com.nic.lgpower.ui.quickpad.QuickPadActivity
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional Lock Screen Remote (OFF by default).
 *
 * Strictly lock-screen-only:
 * - Never clutters the notification drawer while the phone is unlocked or while the app is open.
 * - Listens via a zero-battery dynamic broadcast receiver for [Intent.ACTION_SCREEN_OFF] and
 *   [Intent.ACTION_USER_PRESENT]: posts the silent remote notification when the phone locks
 *   (if home Wi-Fi / target is reachable) and cancels it immediately when the phone unlocks.
 */
object NotificationMiniRemote {

    private const val LEGACY_CHANNEL_ID = "tvpower_mini_remote"
    const val CHANNEL_ID = "tvpower_mini_remote_v2"
    const val NOTIFICATION_ID = 4201

    const val ACTION_MINI_COMMAND = "com.nic.lgpower.ACTION_MINI_REMOTE_CMD"
    const val EXTRA_ACTION_ID = "action_id"

    private val receiverLock = Any()
    private val lockReceiverRegistered = AtomicBoolean(false)
    @Volatile private var lockScreenReceiver: BroadcastReceiver? = null
    // Starts true so the first cancel() after process start clears any stale notification;
    // subsequent cancel() calls while unlocked become 0-IPC no-ops.
    private val maybePosted = AtomicBoolean(true)
    private val notifyLock = Any()
    private val cancelGen = AtomicLong(0L)

    private val BTN_CONTAINER_IDS = intArrayOf(
        R.id.mini_btn_0, R.id.mini_btn_1, R.id.mini_btn_2, R.id.mini_btn_3, R.id.mini_btn_4,
    )
    private val BTN_ICON_IDS = intArrayOf(
        R.id.mini_icon_0, R.id.mini_icon_1, R.id.mini_icon_2, R.id.mini_icon_3, R.id.mini_icon_4,
    )
    private val BTN_LABEL_IDS = intArrayOf(
        R.id.mini_label_0, R.id.mini_label_1, R.id.mini_label_2, R.id.mini_label_3, R.id.mini_label_4,
    )

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** Returns true when the phone's lock screen is active or the display is currently off. */
    fun isPhoneLocked(context: Context): Boolean {
        val km = context.getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) return true
        val pm = context.getSystemService(PowerManager::class.java)
        return pm != null && !pm.isInteractive
    }

    internal fun syncLockScreenMonitor(context: Context, prefs: SharedPreferences) {
        // Always register/unregister dynamic receivers on the singleton Application context so
        // ReceiverRestrictedContext (API 33+) or ephemeral ConfigurationContext instances never
        // throw or mismatch LoadedApk receiver identity.
        val regCtx = context.applicationContext ?: context
        val want = QuickAccessPrefs.isMiniRemoteEnabled(prefs) && hasNotificationPermission(regCtx)
        synchronized(receiverLock) {
            if (!want) {
                if (lockReceiverRegistered.compareAndSet(true, false)) {
                    val r = lockScreenReceiver
                    lockScreenReceiver = null
                    if (r != null) runCatching { regCtx.unregisterReceiver(r) }
                }
                return
            }
            if (lockReceiverRegistered.get()) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent?) {
                    val ctx = context.applicationContext
                    val p = AppPrefs.get(ctx)
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_OFF -> {
                            val gen = cancelGen.get()
                            AppExecutors.io {
                                sync(ctx, p, allowQuickProbe = false, forceShowForLock = true, expectedGen = gen)
                            }
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            // Handles Smart Lock / Extend Unlock / no-keyguard / quick-wake before lock delay
                            // where ACTION_USER_PRESENT is never broadcast by Android.
                            val km = ctx.getSystemService(KeyguardManager::class.java)
                            if (km?.isKeyguardLocked != true) {
                                cancel(ctx)
                            }
                        }
                        Intent.ACTION_USER_PRESENT -> {
                            cancel(ctx)
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            try {
                ContextCompat.registerReceiver(
                    regCtx,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                lockScreenReceiver = receiver
                lockReceiverRegistered.set(true)
            } catch (_: Exception) {
                lockScreenReceiver = null
                lockReceiverRegistered.set(false)
            }
        }
    }

    /**
     * Synchronizes the Lock Screen Remote:
     * - When disabled or lacking permission: unregisters listeners and cancels any notification.
     * - When the phone is unlocked (e.g., app in focus): cancels any notification so it never
     *   clutters the notification drawer while using the phone.
     * - When the phone locks ([forceShowForLock] or [isPhoneLocked]): posts the silent lock-screen
     *   remote if the target device is reachable on home Wi-Fi / Bluetooth.
     */
    fun sync(
        context: Context,
        prefs: SharedPreferences,
        allowQuickProbe: Boolean = false,
        forceShowForLock: Boolean = false,
        expectedGen: Long = cancelGen.get(),
    ) {
        val startGen = expectedGen
        val appCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(context)
        if (cancelGen.get() != startGen) return
        syncLockScreenMonitor(appCtx, prefs)
        if (!QuickAccessPrefs.isMiniRemoteEnabled(prefs) || !hasNotificationPermission(appCtx)) {
            cancel(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            return
        }
        val target = QuickAccessPrefs.resolveControllableDevice(
            prefs,
            QuickAccessPrefs.getMiniRemoteTargetId(prefs),
        )
        if (target == null) {
            cancel(appCtx)
            HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)
            return
        }

        // Keep lightweight event-driven network callback registered while Lock Screen Remote is enabled
        HomeNetworkDetector.syncNetworkMonitor(appCtx, prefs)

        // Strict lock-screen-only behavior: never display in the notification drawer while unlocked
        if (!forceShowForLock && !isPhoneLocked(appCtx)) {
            cancel(appCtx)
            return
        }

        // Hide completely when away from home Wi-Fi / unreachable to keep screen clutter-free & save battery
        val reachability = HomeNetworkDetector.checkTargetReachability(
            appCtx,
            prefs,
            target,
            allowQuickProbe = allowQuickProbe,
        )
        if (!reachability.isAvailable) {
            cancel(appCtx)
            if (!allowQuickProbe && HomeNetworkDetector.needsAsyncProbe(appCtx, prefs, target)) {
                val probeGen = cancelGen.get()
                AppExecutors.io {
                    val probed = HomeNetworkDetector.checkTargetReachability(
                        appCtx,
                        prefs,
                        target,
                        allowQuickProbe = true,
                    )
                    if (probed.isAvailable && isPhoneLocked(appCtx) && cancelGen.get() == probeGen) {
                        sync(appCtx, prefs, allowQuickProbe = false, forceShowForLock = true, expectedGen = probeGen)
                    }
                }
            }
            return
        }

        ensureChannel(appCtx)

        val targetId = QuickAccessPrefs.getMiniRemoteTargetId(prefs)
        val caps = DeviceCapabilities.forDevice(target)
        val accentColor = TvStore.effectiveAccent(target) ?: DeviceCapabilities.badgeColor(target)
        val buttons = QuickAccessPrefs.MiniAction.effectiveButtonsFor(
            QuickAccessPrefs.getMiniRemoteButtons(prefs),
            target,
        )
        // Only show TV D-Pad (Back/Home/Arrows/OK) on TVs & streaming boxes, never on PCs
        val showDpad = QuickAccessPrefs.isMiniRemoteShowDpad(prefs) && caps.supportsTvNav

        // Compact horizontal icon bar for collapsed shade & lock screen (fits cleanly without expanding)
        val compactViews = RemoteViews(appCtx.packageName, R.layout.notification_mini_remote_compact)
        // Expanded view: either quick buttons with labels, or quick buttons + D-Pad + Pad launcher
        val expandedViews = RemoteViews(
            appCtx.packageName,
            if (showDpad) R.layout.notification_mini_remote_dpad else R.layout.notification_mini_remote,
        )

        // Color-coded 3dp leading accent stripe for instant visual device recognition (0dp extra height)
        compactViews.setInt(R.id.mini_accent_bar, "setColorFilter", accentColor)
        expandedViews.setInt(R.id.mini_accent_bar, "setColorFilter", accentColor)

        val preferredPad = QuickAccessPrefs.getInAppPreferredPadMode(prefs, target)
        for (slot in BTN_CONTAINER_IDS.indices) {
            if (slot < buttons.size) {
                val action = buttons[slot]
                val pi = buildActionPendingIntent(appCtx, action, slot, targetId, target)
                val isOpenPad = action == QuickAccessPrefs.MiniAction.OPEN_PAD
                val iconRes = if (isOpenPad) QuickAccessPrefs.padModeIcon(preferredPad) else action.iconFor(caps)
                val actionLabel = if (isOpenPad) QuickAccessPrefs.padModeFullLabel(appCtx, preferredPad, caps) else action.labelFor(appCtx, caps)
                val shortLabel = if (isOpenPad) QuickAccessPrefs.padModeShortLabel(appCtx, preferredPad, caps) else action.shortLabelFor(appCtx, caps)

                compactViews.setViewVisibility(BTN_CONTAINER_IDS[slot], View.VISIBLE)
                compactViews.setImageViewResource(BTN_ICON_IDS[slot], iconRes)
                compactViews.setContentDescription(BTN_CONTAINER_IDS[slot], actionLabel)
                compactViews.setOnClickPendingIntent(BTN_CONTAINER_IDS[slot], pi)

                expandedViews.setViewVisibility(BTN_CONTAINER_IDS[slot], View.VISIBLE)
                expandedViews.setImageViewResource(BTN_ICON_IDS[slot], iconRes)
                if (!showDpad) {
                    expandedViews.setTextViewText(BTN_LABEL_IDS[slot], shortLabel)
                }
                expandedViews.setContentDescription(BTN_CONTAINER_IDS[slot], actionLabel)
                expandedViews.setOnClickPendingIntent(BTN_CONTAINER_IDS[slot], pi)
            } else {
                compactViews.setViewVisibility(BTN_CONTAINER_IDS[slot], View.GONE)
                expandedViews.setViewVisibility(BTN_CONTAINER_IDS[slot], View.GONE)
            }
        }

        if (showDpad) {
            val overlayPad = QuickAccessPrefs.preferredOverlayPadForDpadWidget(prefs, target)
            expandedViews.setImageViewResource(R.id.mini_dpad_pad_icon, QuickAccessPrefs.padModeIcon(overlayPad))
            val dpadBindings = listOf(
                R.id.mini_dpad_back to QuickAccessPrefs.MiniAction.BACK,
                R.id.mini_dpad_up to QuickAccessPrefs.MiniAction.UP,
                R.id.mini_dpad_home to QuickAccessPrefs.MiniAction.HOME,
                R.id.mini_dpad_pad to QuickAccessPrefs.MiniAction.OPEN_PAD,
                R.id.mini_dpad_left to QuickAccessPrefs.MiniAction.LEFT,
                R.id.mini_dpad_ok to QuickAccessPrefs.MiniAction.OK,
                R.id.mini_dpad_right to QuickAccessPrefs.MiniAction.RIGHT,
                R.id.mini_dpad_down to QuickAccessPrefs.MiniAction.DOWN,
            )
            dpadBindings.forEachIndexed { idx, (viewId, act) ->
                if (viewId == R.id.mini_dpad_pad) {
                    expandedViews.setContentDescription(viewId, QuickAccessPrefs.padModeFullLabel(appCtx, overlayPad, caps))
                    expandedViews.setOnClickPendingIntent(
                        viewId,
                        buildActionPendingIntent(appCtx, act, 20 + idx, targetId, target, overrideStartMode = overlayPad),
                    )
                } else {
                    expandedViews.setContentDescription(viewId, appCtx.getString(act.labelRes))
                    expandedViews.setOnClickPendingIntent(
                        viewId,
                        buildActionPendingIntent(appCtx, act, 20 + idx, targetId, target),
                    )
                }
            }
        }

        val openAppIntent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            appCtx,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_remote)
            .setColor(accentColor)
            .setSubText(caps.shortLabel)
            .setContentTitle(target.name)
            .setContentText(appCtx.getString(R.string.notif_lock_screen_content))
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(compactViews)
            .setCustomBigContentView(expandedViews)
            .setContentIntent(openPending)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(false)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .build()

        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                synchronized(notifyLock) {
                    // Abort if cancel() ran while we were probing/rendering, or if phone is now unlocked
                    if (cancelGen.get() != startGen) return
                    if (!forceShowForLock && !isPhoneLocked(appCtx)) return
                    NotificationManagerCompat.from(appCtx).notify(NOTIFICATION_ID, notification)
                    maybePosted.set(true)
                }
            }
        } catch (_: SecurityException) {
            // Permission revoked concurrently
        }
    }

    /** Cancels the Lock Screen Remote notification if currently displayed (0-IPC no-op otherwise). */
    fun cancel(context: Context) {
        synchronized(notifyLock) {
            cancelGen.incrementAndGet()
            if (!maybePosted.compareAndSet(true, false)) return
            runCatching {
                NotificationManagerCompat.from(context.applicationContext).cancel(NOTIFICATION_ID)
            }
        }
    }

    /**
     * Called when [MainActivity] stops: if the phone just locked, show the Lock Screen Remote
     * immediately; if the phone is still unlocked (user switched to another app), keep the
     * notification drawer clean.
     */
    fun onAppBackgrounded(context: Context, prefs: SharedPreferences) {
        val appCtx = context.applicationContext
        if (!QuickAccessPrefs.isMiniRemoteEnabled(prefs)) {
            cancel(appCtx)
            return
        }
        if (isPhoneLocked(appCtx)) {
            val gen = cancelGen.get()
            AppExecutors.io { sync(appCtx, prefs, forceShowForLock = true, expectedGen = gen) }
        } else {
            cancel(appCtx)
        }
    }

    private fun buildActionPendingIntent(
        context: Context,
        action: QuickAccessPrefs.MiniAction,
        requestCode: Int,
        targetDeviceId: String,
        resolvedTarget: TvStore.Tv? = null,
        overrideStartMode: QuickAccessPrefs.PadStartMode? = null,
    ): PendingIntent {
        if (action.opensQuickPad) {
            val startMode = overrideStartMode ?: when (action) {
                QuickAccessPrefs.MiniAction.KEYBOARD -> QuickAccessPrefs.PadStartMode.KEYBOARD
                QuickAccessPrefs.MiniAction.KEY_SHORTCUTS -> QuickAccessPrefs.PadStartMode.SHORTCUTS
                QuickAccessPrefs.MiniAction.APP_SHORTCUTS -> QuickAccessPrefs.PadStartMode.APPS
                else -> QuickAccessPrefs.PadStartMode.AUTO
            }
            val padIntent = QuickPadActivity.createIntent(context, targetDeviceId, startMode)
            return PendingIntent.getActivity(
                context,
                4250 + requestCode,
                padIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        if (resolvedTarget != null && TvStore.isBtPc(resolvedTarget) &&
            BluetoothHidClient.isSupported() && BluetoothHidClient.hasConnectPermission(context)
        ) {
            val svcIntent = BluetoothWidgetService.createMiniActionIntent(context, targetDeviceId, action)
            return PendingIntent.getForegroundService(
                context,
                4210 + requestCode,
                svcIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val intent = Intent(context, MiniRemoteActionReceiver::class.java).apply {
            this.action = ACTION_MINI_COMMAND
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra(EXTRA_ACTION_ID, action.id)
        }
        return PendingIntent.getBroadcast(
            context,
            4210 + requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        // Clean up legacy IMPORTANCE_LOW channel (which Android/GrapheneOS categorized under Silent & hid from lock screen)
        runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.settings_hub_lock_screen),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notif_lock_screen_channel_desc)
            setShowBadge(false)
            enableVibration(false)
            enableLights(false)
            setSound(null, null)
            lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }
}

/**
 * Non-exported internal broadcast receiver that executes button taps from the Notification
 * Mini-Remote in the background via [goAsync] + [AppExecutors.io].
 */
class MiniRemoteActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != NotificationMiniRemote.ACTION_MINI_COMMAND) return
        val actionId = intent.getStringExtra(NotificationMiniRemote.EXTRA_ACTION_ID)
        val miniAction = QuickAccessPrefs.MiniAction.fromId(actionId) ?: return
        val appCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(context)
        val prefs = AppPrefs.get(appCtx)
        if (!QuickAccessPrefs.isMiniRemoteEnabled(prefs)) return
        // Re-register lock/unlock receiver if the app process was restarted while locked
        NotificationMiniRemote.syncLockScreenMonitor(appCtx, prefs)

        val targetId = QuickAccessPrefs.getMiniRemoteTargetId(prefs)
        val resolved = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
        if (resolved != null && TvStore.isBtPc(resolved) &&
            BluetoothHidClient.isSupported() && BluetoothHidClient.hasConnectPermission(appCtx)
        ) {
            val forwarded = runCatching {
                ContextCompat.startForegroundService(
                    appCtx,
                    BluetoothWidgetService.createMiniActionIntent(appCtx, targetId, miniAction),
                )
                true
            }.getOrDefault(false)
            if (forwarded) return
        }

        val pending = goAsync()
        val finished = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val finishBroadcast = Runnable {
            if (finished.compareAndSet(false, true)) {
                runCatching { pending.finish() }
            }
        }
        val deadlineMs = System.currentTimeMillis() + 4_500L
        mainHandler.postDelayed(finishBroadcast, 4_500L)
        val queueKey = targetId.ifBlank { TvStore.activeId(prefs).orEmpty() }
        AppExecutors.forDevice(queueKey) {
            try {
                val outcome = QuickActionExecutor.executeAction(appCtx, prefs, targetId, miniAction, deadlineMs)
                if (!outcome.ok && outcome.message != null) {
                    mainHandler.post {
                        Toast.makeText(appCtx, outcome.message, Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                mainHandler.removeCallbacks(finishBroadcast)
                finishBroadcast.run()
            }
        }
    }
}
