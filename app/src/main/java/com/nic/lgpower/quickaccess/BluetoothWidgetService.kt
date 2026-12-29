package com.nic.lgpower.quickaccess

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.pc.BluetoothHidClient
import com.nic.lgpower.ui.widgets.WidgetActionReceiver
import com.nic.lgpower.ui.widgets.WidgetCommand
import com.nic.lgpower.ui.widgets.WidgetConnectionStatus
import com.nic.lgpower.ui.widgets.WidgetRenderer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * `connectedDevice` foreground service dedicated to executing Bluetooth HID PC commands from
 * home-screen widgets and the Lock Screen Remote with in-app-level reliability.
 *
 * Why this is required on Android 9–16 (including Pixel / GrapheneOS):
 * AOSP's system `HidDeviceService.registerApp()` rejects calls whenever the calling UID's process
 * importance is above `FOREGROUND_IMPORTANCE_CUTOFF` and automatically unregisters the HID profile
 * when the user leaves the app to the home screen.
 *
 * Supports two user-configurable modes via [QuickAccessPrefs.KEY_KEEP_BT_WIDGET_CONNECTED]:
 * - **Keep Connected (default ON):** Keeps the Bluetooth HID link alive in ultra-low-power Classic
 *   Sniff mode so widget taps execute in ~10 ms with zero Windows `hidbth.sys` re-enumeration.
 *   Displays a minimal silent `IMPORTANCE_MIN` status indicator with a 1-tap **Disconnect** action,
 *   and stops automatically whenever the PC sleeps/disconnects, Bluetooth turns off, or you walk
 *   out of range.
 * - **On-Demand (toggle OFF):** Uses `FOREGROUND_SERVICE_DEFERRED` (API 31+) with no action
 *   buttons and stops within Android's 10-second deferral window (~6.5–8.6 s) for zero notification
 *   visibility.
 */
class BluetoothWidgetService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = AtomicInteger(0)
    @Volatile private var lastStartId: Int = -1
    @Volatile private var startedAtMs: Long = 0L
    @Volatile private var foregroundActive: Boolean = false
    @Volatile private var keepConnectedMode: Boolean = false
    @Volatile private var lastTargetDeviceId: String = ""
    @Volatile private var lastTargetName: String = "Bluetooth PC"
    @Volatile private var lastTargetAddress: String = ""

    private val stopSelfRunnable = Runnable {
        if (inFlight.get() == 0) {
            // Never tear down a live BT HID session if the user opened MainActivity or QuickPadActivity
            val shouldDisconnect = !keepConnectedMode && !HeadlessIdleReaper.isUiForeground
            stopGracefully(disconnectHost = shouldDisconnect, useStartId = true)
        }
    }

    private val disconnectGraceRunnable = Runnable {
        val bt = if (BluetoothHidClient.isSupported()) BluetoothHidClient.peekInstance() else null
        if (inFlight.get() == 0 && (bt == null || !bt.isLiveConnectedTo(lastTargetAddress))) {
            stopGracefully(disconnectHost = false, useStartId = true)
        }
    }

    private var btListener: ((BluetoothHidClient.State) -> Unit)? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startedAtMs = System.currentTimeMillis()
        serviceRunning.set(true)
    }

    override fun onTimeout(startId: Int) {
        stopGracefully(disconnectHost = false)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopGracefully(disconnectHost = false)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(com.nic.lgpower.core.AppLocaleManager.wrapContext(newBase))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val appCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(this)
        val prefs = AppPrefs.get(appCtx)
        val action = intent?.action

        if (action == ACTION_DISCONNECT) {
            stopGracefully(disconnectHost = true)
            return START_NOT_STICKY
        }

        val targetId = intent?.getStringExtra(WidgetActionReceiver.EXTRA_TARGET_ID).orEmpty()
        val resolvedTarget = QuickAccessPrefs.resolveControllableDevice(prefs, targetId)
        val queueKey = targetId.ifBlank { resolvedTarget?.id ?: TvStore.activeId(prefs).orEmpty() }
        if (queueKey.isNotBlank()) lastTargetDeviceId = queueKey
        if (resolvedTarget != null && TvStore.isBtPc(resolvedTarget)) {
            lastTargetName = resolvedTarget.name
            lastTargetAddress = resolvedTarget.bluetoothAddress
        }

        keepConnectedMode = QuickAccessPrefs.isKeepBtWidgetConnected(prefs) &&
            (resolvedTarget == null || TvStore.isBtPc(resolvedTarget))

        // Android requires startForeground() promptly after startForegroundService().
        // Only enter connectedDevice foreground when API 28+ and BLUETOOTH_CONNECT is granted.
        val initiallyConnected = BluetoothHidClient.isSupported() &&
            lastTargetAddress.isNotBlank() &&
            BluetoothHidClient.getInstance(appCtx).isLiveConnectedTo(lastTargetAddress)
        if (!enterConnectedDeviceForeground(keepConnectedMode, lastTargetName, initiallyConnected)) {
            // Satisfy Android's mandatory startForeground() contract via shortService before stopping
            // so a revoked permission or stale widget PendingIntent never triggers ForegroundServiceDidNotStartInTimeException.
            enterFallbackShortServiceAndStop(appCtx)
            com.nic.lgpower.ui.widgets.WidgetRenderer.refreshAllAsync(appCtx)
            mainHandler.post {
                val msg = if (!BluetoothHidClient.isSupported()) {
                    appCtx.getString(R.string.qa_err_bt_android9)
                } else {
                    appCtx.getString(R.string.qa_err_bt_permission)
                }
                Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show()
            }
            return START_NOT_STICKY
        }

        attachBtStateListenerIfNeeded()

        if (action == null || action == ACTION_KEEP_ALIVE) {
            if (!keepConnectedMode) {
                scheduleIdleStop()
            } else if (initiallyConnected) {
                holdingPersistentConnection.set(true)
                if (lastTargetDeviceId.isNotBlank()) {
                    WidgetConnectionStatus.recordResult(appCtx, lastTargetDeviceId, connected = true)
                }
            } else {
                scheduleDisconnectGrace()
            }
            return START_NOT_STICKY
        }

        if (intent.getBooleanExtra(EXTRA_VIBRATE, true)) {
            runCatching {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    appCtx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    appCtx.getSystemService(Vibrator::class.java)
                }
                vibrator?.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }

        inFlight.incrementAndGet()
        mainHandler.removeCallbacks(stopSelfRunnable)
        mainHandler.removeCallbacks(disconnectGraceRunnable)
        HeadlessIdleReaper.onBackgroundCommandStarted(appCtx)

        AppExecutors.forDevice(queueKey) {
            var commandOk = false
            try {
                val errorMsg: String? = when (action) {
                    ACTION_BT_DEVICE_CMD -> {
                        val cmd = WidgetCommand.fromId(intent.getStringExtra(WidgetActionReceiver.EXTRA_CMD_ID))
                        val mini = cmd?.let { WidgetActionReceiver.toMiniAction(it) }
                        if (mini != null) {
                            val outcome = QuickActionExecutor.executeAction(appCtx, prefs, targetId, mini)
                            commandOk = outcome.ok
                            if (outcome.ok) null else outcome.message
                        } else null
                    }
                    ACTION_BT_MINI_ACTION -> {
                        val mini = QuickAccessPrefs.MiniAction.fromId(intent.getStringExtra(EXTRA_MINI_ACTION_ID))
                        if (mini != null) {
                            val outcome = QuickActionExecutor.executeAction(appCtx, prefs, targetId, mini)
                            commandOk = outcome.ok
                            if (outcome.ok) null else outcome.message
                        } else null
                    }
                    ACTION_BT_PC_SHORTCUT -> {
                        val spec = intent.getStringExtra(WidgetActionReceiver.EXTRA_SHORTCUT_SPEC).orEmpty()
                        val label = intent.getStringExtra(WidgetActionReceiver.EXTRA_SHORTCUT_LABEL).orEmpty()
                        if (spec.isNotBlank()) {
                            val outcome = QuickActionExecutor.executePcShortcut(appCtx, prefs, targetId, spec, label)
                            commandOk = outcome.ok
                            if (outcome.ok) null else outcome.message
                        } else null
                    }
                    else -> null
                }
                if (!errorMsg.isNullOrBlank()) {
                    mainHandler.post {
                        Toast.makeText(appCtx, errorMsg, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                HeadlessIdleReaper.onBackgroundCommandFinished(appCtx)
                val remaining = inFlight.decrementAndGet()
                val okResult = commandOk
                val stillWantKeepAlive = QuickAccessPrefs.isKeepBtWidgetConnected(prefs) &&
                    (resolvedTarget == null || TvStore.isBtPc(resolvedTarget))
                mainHandler.post {
                    if (!serviceRunning.get() || remaining > 0 || inFlight.get() > 0) return@post
                    keepConnectedMode = stillWantKeepAlive
                    if (stillWantKeepAlive && okResult) {
                        holdingPersistentConnection.set(true)
                        updateNotification(lastTargetName, connected = true)
                    } else if (stillWantKeepAlive) {
                        scheduleDisconnectGrace()
                    } else {
                        scheduleIdleStop()
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    private fun attachBtStateListenerIfNeeded() {
        if (btListener != null) return
        val bt = BluetoothHidClient.getInstance(applicationContext)
        val listener: (BluetoothHidClient.State) -> Unit = { st ->
            mainHandler.post {
                if (!serviceRunning.get()) return@post
                when (st) {
                    is BluetoothHidClient.State.Connected -> {
                        val matchesTarget = lastTargetAddress.isNotBlank() &&
                            st.address.equals(lastTargetAddress, ignoreCase = true)
                        if (matchesTarget) {
                            mainHandler.removeCallbacks(disconnectGraceRunnable)
                            if (keepConnectedMode) {
                                holdingPersistentConnection.set(true)
                                updateNotification(lastTargetName.ifBlank { st.name }, connected = true)
                            }
                            if (lastTargetDeviceId.isNotBlank()) {
                                WidgetConnectionStatus.recordResult(applicationContext, lastTargetDeviceId, connected = true)
                            }
                        }
                    }
                    BluetoothHidClient.State.BluetoothOff,
                    BluetoothHidClient.State.NeedsPermission,
                    BluetoothHidClient.State.Unsupported,
                    is BluetoothHidClient.State.NotPaired -> {
                        if (inFlight.get() == 0) {
                            stopGracefully(disconnectHost = false)
                        }
                    }
                    BluetoothHidClient.State.Disconnected -> {
                        if (keepConnectedMode && inFlight.get() == 0) {
                            holdingPersistentConnection.set(false)
                            updateNotification(lastTargetName, connected = false)
                            scheduleDisconnectGrace()
                        }
                    }
                    BluetoothHidClient.State.Connecting -> Unit
                }
            }
        }
        btListener = listener
        bt.addStateListener(listener)
    }

    private fun enterConnectedDeviceForeground(
        persistent: Boolean,
        deviceName: String,
        connected: Boolean,
    ): Boolean {
        if (!BluetoothHidClient.isSupported() || !BluetoothHidClient.hasConnectPermission(this)) return false
        val locCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(this)
        ensureChannel(locCtx)
        val notification = buildNotification(locCtx, persistent, deviceName, connected)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        return runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            foregroundActive = true
            if (persistent && connected) holdingPersistentConnection.set(true)
            true
        }.getOrDefault(false)
    }

    private fun enterFallbackShortServiceAndStop(appCtx: Context) {
        ensureChannel(appCtx)
        val notification = buildNotification(appCtx, persistent = false, deviceName = lastTargetName, connected = false)
        val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallbackType)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        foregroundActive = false
        stopSelf()
    }

    private fun updateNotification(deviceName: String, connected: Boolean) {
        mainHandler.post {
            if (!serviceRunning.get() || !foregroundActive || !keepConnectedMode) return@post
            try {
                val locCtx = com.nic.lgpower.core.AppLocaleManager.localizedAppContext(this)
                val notif = buildNotification(locCtx, persistent = true, deviceName = deviceName, connected = connected)
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notif)
            } catch (_: SecurityException) {
                // Notification permission revoked
            } catch (_: Exception) {
                // Service tearing down
            }
        }
    }

    private fun scheduleIdleStop() {
        mainHandler.removeCallbacks(stopSelfRunnable)
        val delay = computeIdleStopDelayMs(startedAtMs, System.currentTimeMillis())
        mainHandler.postDelayed(stopSelfRunnable, delay)
    }

    private fun scheduleDisconnectGrace() {
        mainHandler.removeCallbacks(disconnectGraceRunnable)
        mainHandler.postDelayed(disconnectGraceRunnable, DISCONNECT_AUTO_STOP_GRACE_MS)
    }

    private fun stopGracefully(disconnectHost: Boolean, useStartId: Boolean = false) {
        mainHandler.removeCallbacks(stopSelfRunnable)
        mainHandler.removeCallbacks(disconnectGraceRunnable)
        holdingPersistentConnection.set(false)
        val bt = if (BluetoothHidClient.isSupported()) BluetoothHidClient.peekInstance() else null
        if (disconnectHost) {
            // Send a clean HID disconnect before dropping foreground importance so Windows
            // hidbth.sys tears down cleanly instead of stalling on an abrupt OS unregisterApp().
            runCatching { bt?.disconnectHost() }
        }
        if (foregroundActive) {
            foregroundActive = false
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        }
        val devId = lastTargetDeviceId
        if (devId.isNotBlank()) {
            val stillLive = lastTargetAddress.isNotBlank() &&
                bt?.isLiveConnectedTo(lastTargetAddress) == true
            if (!stillLive) {
                WidgetConnectionStatus.recordResult(applicationContext, devId, connected = false)
            }
        }
        if (useStartId && lastStartId > 0) {
            stopSelf(lastStartId)
        } else {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(stopSelfRunnable)
        mainHandler.removeCallbacks(disconnectGraceRunnable)
        btListener?.let {
            if (BluetoothHidClient.isSupported()) {
                BluetoothHidClient.peekInstance()?.removeStateListener(it)
            }
        }
        btListener = null
        foregroundActive = false
        holdingPersistentConnection.set(false)
        serviceRunning.set(false)
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "tvpower_bt_widget_bridge"
        const val NOTIFICATION_ID = 4299

        const val ACTION_BT_DEVICE_CMD = "com.nic.lgpower.BT_WIDGET_DEVICE_CMD"
        const val ACTION_BT_MINI_ACTION = "com.nic.lgpower.BT_WIDGET_MINI_ACTION"
        const val ACTION_BT_PC_SHORTCUT = "com.nic.lgpower.BT_WIDGET_PC_SHORTCUT"
        const val ACTION_KEEP_ALIVE = "com.nic.lgpower.BT_WIDGET_KEEP_ALIVE"
        const val ACTION_DISCONNECT = "com.nic.lgpower.BT_WIDGET_DISCONNECT"

        const val EXTRA_MINI_ACTION_ID = "mini_action_id"
        const val EXTRA_VIBRATE = "vibrate"

        private val serviceRunning = AtomicBoolean(false)
        private val holdingPersistentConnection = AtomicBoolean(false)

        /** True while the service is actively keeping a Bluetooth PC widget link connected. */
        fun isHoldingConnection(): Boolean = serviceRunning.get() && holdingPersistentConnection.get()

        // On-demand mode (when Keep Connected toggle is OFF): stops before Android 12+'s 10 s
        // FOREGROUND_SERVICE_DEFERRED window so single taps & quick bursts show zero notification.
        internal const val IDLE_KEEPALIVE_MS = 6_500L
        internal const val DEFERRED_WINDOW_BUDGET_MS = 8_600L
        internal const val MIN_KEEPALIVE_MS = 1_500L
        internal const val POST_BURST_IDLE_MS = 3_500L

        // Persistent mode: auto-stops automatically if the PC sleeps/disconnects or goes out of range.
        internal const val DISCONNECT_AUTO_STOP_GRACE_MS = 12_000L

        internal fun computeIdleStopDelayMs(startedAtMs: Long, nowMs: Long): Long {
            val elapsed = (nowMs - startedAtMs).coerceAtLeast(0L)
            val remainingDeferredBudget = DEFERRED_WINDOW_BUDGET_MS - elapsed
            return if (remainingDeferredBudget >= MIN_KEEPALIVE_MS) {
                minOf(IDLE_KEEPALIVE_MS, remainingDeferredBudget)
            } else {
                POST_BURST_IDLE_MS
            }
        }

        /**
         * Seamless foreground-to-home handoff: when leaving MainActivity or QuickPadActivity while
         * already connected to a Bluetooth PC, starts this service before Android drops UID
         * importance so the Bluetooth HID link stays continuously connected for instant widget taps.
         */
        fun handoffFromForegroundIfConnected(
            context: Context,
            prefs: SharedPreferences,
            device: TvStore.Tv?,
        ) {
            if (device == null || !TvStore.isBtPc(device)) return
            if (!QuickAccessPrefs.isKeepBtWidgetConnected(prefs)) return
            val appCtx = context.applicationContext
            if (!BluetoothHidClient.isSupported() || !BluetoothHidClient.hasConnectPermission(appCtx)) return
            val bt = BluetoothHidClient.getInstance(appCtx)
            val isLiveOrConnecting = bt.isLiveConnectedTo(device.ip) ||
                (bt.state() is BluetoothHidClient.State.Connecting && bt.isHostBonded(device.ip))
            if (!isLiveOrConnecting) return
            if (!WidgetRenderer.hasAnyWidgets(appCtx) && !QuickAccessPrefs.isMiniRemoteEnabled(prefs)) return
            runCatching {
                val intent = Intent(appCtx, BluetoothWidgetService::class.java).apply {
                    action = ACTION_KEEP_ALIVE
                    putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, device.id)
                }
                ContextCompat.startForegroundService(appCtx, intent)
            }
        }

        /** Stops any running persistent Bluetooth widget bridge (e.g. when user toggles it OFF). */
        fun stopIfRunning(context: Context) {
            if (!serviceRunning.get()) return
            val appCtx = context.applicationContext
            runCatching {
                appCtx.startService(
                    Intent(appCtx, BluetoothWidgetService::class.java).apply {
                        action = ACTION_DISCONNECT
                    }
                )
            }.onFailure {
                runCatching { appCtx.stopService(Intent(appCtx, BluetoothWidgetService::class.java)) }
            }
        }

        fun createDeviceCmdIntent(
            context: Context,
            targetDeviceId: String,
            cmd: WidgetCommand,
            vibrate: Boolean = true,
        ): Intent = Intent(context.applicationContext, BluetoothWidgetService::class.java).apply {
            action = ACTION_BT_DEVICE_CMD
            putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
            putExtra(WidgetActionReceiver.EXTRA_CMD_ID, cmd.id)
            putExtra(EXTRA_VIBRATE, vibrate)
        }

        fun createMiniActionIntent(
            context: Context,
            targetDeviceId: String,
            miniAction: QuickAccessPrefs.MiniAction,
            vibrate: Boolean = false,
        ): Intent = Intent(context.applicationContext, BluetoothWidgetService::class.java).apply {
            action = ACTION_BT_MINI_ACTION
            putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
            putExtra(EXTRA_MINI_ACTION_ID, miniAction.id)
            putExtra(EXTRA_VIBRATE, vibrate)
        }

        fun createPcShortcutIntent(
            context: Context,
            targetDeviceId: String,
            spec: String,
            label: String,
            vibrate: Boolean = true,
        ): Intent = Intent(context.applicationContext, BluetoothWidgetService::class.java).apply {
            action = ACTION_BT_PC_SHORTCUT
            putExtra(WidgetActionReceiver.EXTRA_TARGET_ID, targetDeviceId)
            putExtra(WidgetActionReceiver.EXTRA_SHORTCUT_SPEC, spec)
            putExtra(WidgetActionReceiver.EXTRA_SHORTCUT_LABEL, label)
            putExtra(EXTRA_VIBRATE, vibrate)
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_bt_widget_channel_name),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = context.getString(R.string.notif_bt_widget_channel_desc)
                setShowBadge(false)
                enableVibration(false)
                enableLights(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }

        private fun buildNotification(
            context: Context,
            persistent: Boolean,
            deviceName: String,
            connected: Boolean,
        ): Notification {
            val title = if (connected) {
                context.getString(R.string.notif_bt_widget_connected_fmt, deviceName)
            } else {
                context.getString(R.string.quickpad_connecting_fmt, deviceName)
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_transport_bluetooth)
                .setContentTitle(title)
                .setContentText(
                    context.getString(
                        if (persistent) R.string.notif_bt_widget_ready_text
                        else R.string.notif_bt_widget_sending_text
                    )
                )
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(persistent)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)

            if (persistent) {
                val disconnectIntent = Intent(context.applicationContext, BluetoothWidgetService::class.java).apply {
                    action = ACTION_DISCONNECT
                }
                val disconnectPi = PendingIntent.getService(
                    context,
                    4298,
                    disconnectIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(0, context.getString(R.string.notif_bt_widget_disconnect), disconnectPi)
            }
            return builder.build()
        }
    }
}
