package com.nic.lgpower.devices.pc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nic.lgpower.R
import com.nic.lgpower.core.AppLocaleManager
import com.nic.lgpower.core.HeadlessIdleReaper
import com.nic.lgpower.core.network.LanNetwork
import com.nic.lgpower.ui.main.MainActivity
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * `dataSync` Foreground Service executing encrypted Wi-Fi PC file transfers reliably even while
 * the app is minimized or the screen is off.
 *
 * Guarantees:
 * - Holds scoped `PARTIAL_WAKE_LOCK` (renewed periodically during long uploads) + high-perf `WifiLock`; released in `finally`.
 * - Tracks the exact bound Wi-Fi `Network` via `ConnectivityManager.NetworkCallback` so Wi-Fi loss
 *   aborts within ~1 s without false-positive aborts on unrelated secondary networks.
 * - Uses `OP_PING`/`OP_PONG` stream synchronization after any single-file cancel or per-file error
 *   so multi-file batches never desync.
 * - Handles Android 14/15+ `dataSync` `onTimeout` cleanly, marking remaining files retryable.
 * - Stops itself safely via `stopSelfResult(lastStartId)` with zero idle background battery.
 */
class PcFileTransferService : Service() {

    companion object {
        const val ACTION_START = "com.nic.lgpower.action.PC_FILE_TRANSFER_START"
        const val ACTION_CANCEL_ALL = "com.nic.lgpower.action.PC_FILE_TRANSFER_CANCEL_ALL"

        private const val CHANNEL_ID = "tvpower_file_transfer"
        private const val NOTIF_ID_PROGRESS = 4201
        private const val NOTIF_ID_RESULT = 4202
        private const val STALL_TIMEOUT_MS = 15_000L
        private const val STREAM_BUFFER_BYTES = 256 * 1024
        private const val SOCKET_BUFFER_BYTES = 512 * 1024
        private const val ACK_WINDOW_BYTES = 8L * 1024L * 1024L
        private const val WAKE_LOCK_LEASE_MS = 10L * 60L * 1000L
        private const val WAKE_LOCK_RENEW_MS = 2L * 60L * 1000L
        private const val MAX_FINISH_ACK_DRAIN = 64
        private const val MAX_PING_DRAIN = 128

        fun start(context: Context, uris: List<Uri> = emptyList()) {
            val intent = Intent(context, PcFileTransferService::class.java).setAction(ACTION_START)
            if (uris.isNotEmpty()) {
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val clip = ClipData.newRawUri("tvpower_files", uris.first())
                for (i in 1 until uris.size) {
                    clip.addItem(ClipData.Item(uris[i]))
                }
                intent.clipData = clip
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private val serviceStateLock = Any()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val workerRunning = AtomicBoolean(false)
    private val wifiLost = AtomicBoolean(false)
    private val timedOut = AtomicBoolean(false)
    private val pingSeq = AtomicInteger(1)
    @Volatile private var lastStartId: Int = -1
    @Volatile private var lastNotifUpdateMs = 0L
    @Volatile private var lastNotifSig = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(serviceStateLock) {
            lastStartId = startId
        }
        if (intent?.action == ACTION_CANCEL_ALL) {
            PcFileTransferManager.cancelAll()
            val shouldStop = synchronized(serviceStateLock) { !workerRunning.get() }
            if (shouldStop) {
                PcFileTransferManager.dismiss(applicationContext)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val initialNotif = buildProgressNotification(PcFileTransferManager.currentState())
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID_PROGRESS,
                    initialNotif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIF_ID_PROGRESS, initialNotif)
            }
        } catch (_: Throwable) {
            failBatchConnectionWide(getString(R.string.pc_xfer_err_service_start_failed), retryable = true)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        spawnWorkerIfIdle()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (workerRunning.get()) {
            PcFileTransferManager.cancelAll()
            runCatching { PcFileTransferManager.activeSocket?.close() }
        }
        super.onDestroy()
    }

    // Android 14+ (API 34) and Android 15+ (API 35) `dataSync` foreground service timeout callbacks
    override fun onTimeout(startId: Int) {
        handleSystemFgsTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleSystemFgsTimeout(startId)
    }

    private fun handleSystemFgsTimeout(startId: Int) {
        timedOut.set(true)
        runCatching { PcFileTransferManager.activeSocket?.close() }
        failBatchConnectionWide(
            getString(R.string.pc_xfer_err_timeout_resumable),
            retryable = true,
        )
        postFailureSummaryNotification(PcFileTransferManager.currentState())
        stopForegroundCompat()
        stopSelf(startId)
    }

    private fun spawnWorkerIfIdle() {
        synchronized(serviceStateLock) {
            if (workerRunning.compareAndSet(false, true)) {
                PcFileTransferManager.workerActive.set(true)
                Thread({ runTransferWorker() }, "tvp-file-xfer").apply {
                    isDaemon = true
                    start()
                }
            }
        }
    }

    private fun runTransferWorker() {
        HeadlessIdleReaper.onBackgroundCommandStarted(applicationContext)
        wifiLost.set(false)
        timedOut.set(false)
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm?.cancel(NOTIF_ID_RESULT) }

        val pm = getSystemService(PowerManager::class.java)
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvpower:pc_file_transfer")?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_LEASE_MS)
            }
        }.getOrNull()

        // Drop any idle remote low-latency lock as the bulk upload begins so the Wi-Fi 6 radio
        // stays in cooler HIGH_PERF mode unless the user actively steers the cursor mid-transfer.
        com.nic.lgpower.core.network.LowLatencyWifi.release(com.nic.lgpower.core.network.LowLatencyWifi.HOLDER_REMOTE)

        // Use WIFI_MODE_FULL_HIGH_PERF (NOT WIFI_MODE_FULL_LOW_LATENCY): keeps Wi-Fi awake during
        // screen-off bulk uploads without locking the Wi-Fi 6 RF chain into gaming-latency mode,
        // significantly lowering modem power draw and phone heat.
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        val wifiLock = runCatching {
            wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvpower:pc_file_transfer")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val initialSnap = PcFileTransferManager.currentState()
        val sessionDeviceId = initialSnap.deviceId
        val sessionBatchGen = initialSnap.batchGen
        val boundNetwork: Network? = if (initialSnap.ip.isNotBlank()) {
            LanNetwork.networkForTarget(applicationContext, initialSnap.ip)
        } else null

        val cm = getSystemService(ConnectivityManager::class.java)
        val netCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                val matchesActive = when {
                    boundNetwork != null -> network == boundNetwork
                    else -> cm?.activeNetwork == null
                }
                if (matchesActive) {
                    wifiLost.set(true)
                    runCatching { PcFileTransferManager.activeSocket?.close() }
                }
            }
        }
        val netRegistered = runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm?.registerNetworkCallback(req, netCallback)
            cm != null
        }.getOrDefault(false)

        var sock: Socket? = null
        var cipher: WifiPcCrypto.SessionCipher? = null

        try {
            if (initialSnap.items.none { it.status == PcFileTransferManager.FileStatus.QUEUED }) {
                return
            }

            val (openedSock, openedCipher, sharingEnabled) = try {
                WifiPcClient.getInstance(applicationContext).openTransferSession(
                    deviceId = initialSnap.deviceId,
                    initialIp = initialSnap.ip,
                    mac = initialSnap.mac,
                    token = initialSnap.token,
                    onSocketCreated = { created ->
                        PcFileTransferManager.activeSocket = created
                        if (PcFileTransferManager.cancelAllRequested.get() || wifiLost.get() || timedOut.get()) {
                            runCatching { created.close() }
                        }
                    },
                )
            } catch (e: Exception) {
                if (PcFileTransferManager.cancelAllRequested.get()) {
                    markRemainingCancelled()
                    return
                }
                val reason = if (wifiLost.get()) {
                    getString(R.string.pc_xfer_err_wifi_lost)
                } else {
                    e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.pc_xfer_err_connect_failed)
                }
                failBatchConnectionWide(reason, retryable = true)
                return
            }

            sock = openedSock
            cipher = openedCipher
            PcFileTransferManager.activeSocket = openedSock

            if (PcFileTransferManager.cancelAllRequested.get()) {
                markRemainingCancelled()
                return
            }

            if (!sharingEnabled) {
                failBatchConnectionWide(
                    getString(R.string.pc_sharing_disabled_toast_fmt, initialSnap.deviceName),
                    retryable = true,
                )
                return
            }

            openedSock.soTimeout = STALL_TIMEOUT_MS.toInt()
            runCatching {
                openedSock.sendBufferSize = SOCKET_BUFFER_BYTES
                openedSock.receiveBufferSize = STREAM_BUFFER_BYTES
            }
            val input = BufferedInputStream(openedSock.getInputStream(), STREAM_BUFFER_BYTES)
            val output = BufferedOutputStream(openedSock.getOutputStream(), STREAM_BUFFER_BYTES)

            while (true) {
                if (timedOut.get()) break
                if (PcFileTransferManager.cancelAllRequested.get()) {
                    sendCancelSafe(output, openedCipher, cancelAll = true)
                    markRemainingCancelled()
                    break
                }
                if (wifiLost.get()) {
                    failBatchConnectionWide(getString(R.string.pc_xfer_err_wifi_lost), retryable = true)
                    break
                }

                // Atomically pull next QUEUED item strictly for this (deviceId, batchGen)
                var nextItem: PcFileTransferManager.FileItem? = null
                var batchIndex = 1
                var batchTotal = 1
                var finishedBatch = false
                PcFileTransferManager.updateState { cur ->
                    if (cur.deviceId != sessionDeviceId || cur.batchGen != sessionBatchGen) {
                        finishedBatch = true
                        return@updateState cur
                    }
                    val idx = cur.items.indexOfFirst { it.status == PcFileTransferManager.FileStatus.QUEUED }
                    if (idx < 0) {
                        finishedBatch = true
                        val cleanSent = if (cur.fatalError == null && cur.failedCount == 0 && cur.sentCount > 0 && !PcFileTransferManager.cancelAllRequested.get()) {
                            cur.sentCount
                        } else 0
                        cur.copy(
                            running = false,
                            bytesPerSec = 0L,
                            completedCleanlyCount = cleanSent,
                            completionSeq = if (cleanSent > 0) cur.completionSeq + 1 else cur.completionSeq,
                        )
                    } else {
                        nextItem = cur.items[idx]
                        batchIndex = idx + 1
                        batchTotal = cur.items.size
                        cur
                    }
                }
                if (finishedBatch || nextItem == null) break

                val item = nextItem ?: break
                renewWakeLock(wakeLock)
                PcFileTransferManager.cancelCurrentRequested.set(false)
                val outcome = streamSingleFile(
                    item = item,
                    batchIndex = batchIndex,
                    batchTotal = batchTotal,
                    input = input,
                    output = output,
                    cipher = openedCipher,
                    wakeLock = wakeLock,
                )
                when (outcome) {
                    FileOutcome.CONTINUE -> Unit
                    FileOutcome.STOP_BATCH -> break
                }
            }

            // Finalize state cleanly (handles early breaks on cancel/fatal error)
            val finalState = PcFileTransferManager.updateState { cur ->
                if (!cur.running || cur.deviceId != sessionDeviceId || cur.batchGen != sessionBatchGen) {
                    return@updateState cur
                }
                val cleanSent = if (cur.fatalError == null && cur.failedCount == 0 && cur.sentCount > 0 && !PcFileTransferManager.cancelAllRequested.get()) {
                    cur.sentCount
                } else 0
                cur.copy(
                    running = false,
                    bytesPerSec = 0L,
                    completedCleanlyCount = cleanSent,
                    completionSeq = if (cleanSent > 0) cur.completionSeq + 1 else cur.completionSeq,
                )
            }
            if (finalState.fatalError != null || finalState.failedCount > 0) {
                postFailureSummaryNotification(finalState)
            } else if (finalState.completedCleanlyCount > 0 || finalState.items.all { it.status == PcFileTransferManager.FileStatus.CANCELLED }) {
                PcFileTransferManager.dismiss(applicationContext)
            }
        } finally {
            PcFileTransferManager.activeSocket = null
            runCatching { sock?.close() }
            runCatching { cipher?.zeroize() }
            if (netRegistered) {
                runCatching { cm?.unregisterNetworkCallback(netCallback) }
            }
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
            runCatching { if (wifiLock?.isHeld == true) wifiLock.release() }
            PcFileTransferManager.updateState { cur ->
                if (cur.running && cur.deviceId == sessionDeviceId && cur.batchGen == sessionBatchGen) {
                    cur.copy(running = false, bytesPerSec = 0L)
                } else cur
            }
            var respawn = false
            var stopId = -1
            synchronized(serviceStateLock) {
                workerRunning.set(false)
                PcFileTransferManager.workerActive.set(false)
                val latest = PcFileTransferManager.currentState()
                if (!timedOut.get() && latest.running && latest.items.any { it.status == PcFileTransferManager.FileStatus.QUEUED }) {
                    respawn = true
                } else {
                    stopId = lastStartId
                }
            }
            HeadlessIdleReaper.onBackgroundCommandFinished(applicationContext)

            // Guard worker-exit vs new-enqueue race atomically on the main thread so
            // stopForegroundCompat() can never interleave with a fresh onStartCommand() startForeground().
            if (respawn) {
                spawnWorkerIfIdle()
            } else {
                mainHandler.post {
                    val stillIdle = synchronized(serviceStateLock) { !workerRunning.get() && lastStartId == stopId }
                    if (stillIdle) {
                        stopForegroundCompat()
                        if (stopId >= 0) {
                            stopSelfResult(stopId)
                        } else {
                            stopSelf()
                        }
                    }
                }
            }
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun renewWakeLock(wakeLock: PowerManager.WakeLock?) {
        runCatching { wakeLock?.acquire(WAKE_LOCK_LEASE_MS) }
    }

    private enum class FileOutcome { CONTINUE, STOP_BATCH }

    private fun streamSingleFile(
        item: PcFileTransferManager.FileItem,
        batchIndex: Int,
        batchTotal: Int,
        input: BufferedInputStream,
        output: BufferedOutputStream,
        cipher: WifiPcCrypto.SessionCipher,
        wakeLock: PowerManager.WakeLock?,
    ): FileOutcome {
        PcFileTransferManager.updateState { cur ->
            cur.copy(
                items = cur.items.map {
                    if (it.id == item.id) it.copy(status = PcFileTransferManager.FileStatus.PREPARING, bytesSent = 0L, errorMessage = null)
                    else it
                },
            )
        }
        updateProgressNotificationThrottled(force = true)

        val uri = Uri.parse(item.uriString)
        val resolvedSize = if (item.sizeBytes >= 0L) {
            item.sizeBytes
        } else {
            measureStreamSize(uri) ?: run {
                markItemFailed(item, getString(R.string.pc_xfer_err_source_unreadable), retryable = false)
                return FileOutcome.CONTINUE
            }
        }

        if (PcFileTransferManager.cancelAllRequested.get()) {
            sendCancelSafe(output, cipher, cancelAll = true)
            markRemainingCancelled()
            return FileOutcome.STOP_BATCH
        }
        if (PcFileTransferManager.cancelCurrentRequested.get()) {
            PcFileTransferManager.cancelCurrentRequested.set(false)
            markItemCancelled(item)
            return FileOutcome.CONTINUE
        }

        val srcStream = try {
            contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        }
        if (srcStream == null) {
            markItemFailed(item, getString(R.string.pc_xfer_err_source_unreadable), retryable = false)
            return FileOutcome.CONTINUE
        }

        srcStream.use { source ->
            try {
                // 1. Send OP_FILE_BEGIN and wait for PC pre-flight OK (disk space, permissions, share dir)
                val beginPayload = WifiPcProto.encodeFileBegin(
                    batchIndex = batchIndex,
                    batchTotal = batchTotal,
                    fileSize = resolvedSize,
                    filename = item.displayName,
                )
                sendEncrypted(output, cipher, WifiPcProto.OP_FILE_BEGIN, beginPayload)
                val beginAck = readEncryptedAck(input, cipher)
                    ?: return handleLostConnection()

                if (!beginAck.ok) {
                    return handleServerAckError(item, beginAck, input, output, cipher, needSync = false)
                }

                // 2. Stream encrypted 32 KB chunks with SHA-256 hashing & periodic ACK verification
                PcFileTransferManager.updateState { cur ->
                    cur.copy(
                        items = cur.items.map {
                            if (it.id == item.id) {
                                it.copy(
                                    status = PcFileTransferManager.FileStatus.SENDING,
                                    sizeBytes = resolvedSize,
                                    bytesSent = 0L,
                                )
                            } else it
                        },
                    )
                }
                updateProgressNotificationThrottled(force = true)

                val digest = MessageDigest.getInstance("SHA-256")
                // Zero-allocation reusable buffers: read directly into plainScratch[1..], encrypt
                // in-place into frameScratch[3..], eliminating ~180 KB of Large Object Space GC
                // churn per 60 KB chunk (~340 MB per 112 MB upload).
                val plainScratch = ByteArray(1 + WifiPcProto.FILE_CHUNK_SIZE)
                val frameScratch = ByteArray(3 + 1 + WifiPcProto.FILE_CHUNK_SIZE + WifiPcCrypto.AEAD_TAG_LEN)
                var sent = 0L
                var lastAckConfirmedBytes = 0L
                var lastUiUpdateMs = System.currentTimeMillis()
                var lastSpeedMs = lastUiUpdateMs
                var lastWakeRenewMs = lastUiUpdateMs
                var lastSpeedBytes = 0L
                var smoothedBps = 0L

                try {
                    while (sent < resolvedSize) {
                        if (timedOut.get()) return FileOutcome.STOP_BATCH
                        if (PcFileTransferManager.cancelAllRequested.get()) {
                            sendCancelSafe(output, cipher, cancelAll = true)
                            markRemainingCancelled()
                            return FileOutcome.STOP_BATCH
                        }
                        if (PcFileTransferManager.cancelCurrentRequested.get()) {
                            PcFileTransferManager.cancelCurrentRequested.set(false)
                            sendCancelSafe(output, cipher, cancelAll = false)
                            markItemCancelled(item)
                            return if (syncStreamWithPing(input, output, cipher)) FileOutcome.CONTINUE else FileOutcome.STOP_BATCH
                        }
                        if (wifiLost.get()) {
                            return handleLostConnection()
                        }

                        // Drain any unsolicited PC-side ACK / cancel / disk-full frame right away
                        while (input.available() > 0) {
                            val ack = readEncryptedAck(input, cipher) ?: return handleLostConnection()
                            if (!ack.ok) {
                                return handleServerAckError(item, ack, input, output, cipher, needSync = true)
                            }
                            lastAckConfirmedBytes = ack.bytesReceived
                        }

                        val toRead = minOf(WifiPcProto.FILE_CHUNK_SIZE.toLong(), resolvedSize - sent).toInt()
                        val n = source.read(plainScratch, 1, toRead)
                        if (n <= 0) {
                            // Source file shrank unexpectedly mid-read
                            sendCancelSafe(output, cipher, cancelAll = false)
                            markItemFailed(item, getString(R.string.pc_xfer_err_source_unreadable), retryable = false)
                            return if (syncStreamWithPing(input, output, cipher)) FileOutcome.CONTINUE else FileOutcome.STOP_BATCH
                        }
                        digest.update(plainScratch, 1, n)
                        // Zero-allocation encrypt + frame write directly into BufferedOutputStream (256 KB)
                        val frameLen = cipher.encryptFrameInto(WifiPcProto.OP_FILE_CHUNK, plainScratch, n, frameScratch)
                        output.write(frameScratch, 0, frameLen)
                        sent += n

                        // Every ~8 MiB ahead of confirmed disk writes, flush & read a PC ACK so a stalled
                        // link or PC-side cancel is noticed promptly without choking healthy Wi-Fi bursts.
                        if (sent - lastAckConfirmedBytes >= ACK_WINDOW_BYTES) {
                            output.flush()
                            val ack = readEncryptedAck(input, cipher) ?: return handleLostConnection()
                            if (!ack.ok) {
                                return handleServerAckError(item, ack, input, output, cipher, needSync = true)
                            }
                            lastAckConfirmedBytes = ack.bytesReceived
                        }

                        val now = System.currentTimeMillis()
                        if (now - lastWakeRenewMs >= WAKE_LOCK_RENEW_MS) {
                            lastWakeRenewMs = now
                            renewWakeLock(wakeLock)
                        }
                        if (now - lastUiUpdateMs >= 400L || sent == resolvedSize) {
                            val dtMs = (now - lastSpeedMs).coerceAtLeast(1L)
                            if (dtMs >= 500L) {
                                val instantBps = ((sent - lastSpeedBytes) * 1000L) / dtMs
                                smoothedBps = if (smoothedBps == 0L) instantBps else (smoothedBps * 7 + instantBps * 3) / 10
                                lastSpeedBytes = sent
                                lastSpeedMs = now
                            }
                            lastUiUpdateMs = now
                            PcFileTransferManager.updateState { cur ->
                                cur.copy(
                                    bytesPerSec = smoothedBps,
                                    items = cur.items.map {
                                        if (it.id == item.id) it.copy(bytesSent = sent) else it
                                    },
                                )
                            }
                            updateProgressNotificationThrottled(force = false)
                        }
                    }
                } finally {
                    plainScratch.fill(0)
                }

                // 3. Send OP_FILE_FINISH with SHA-256 checksum & wait for final commit ACK
                val sha256 = digest.digest()
                sendEncrypted(output, cipher, WifiPcProto.OP_FILE_FINISH, sha256)
                var finalAck: WifiPcProto.FileAck? = null
                // Drain bounded intermediate progress ACKs (empty message) until final commit ACK
                repeat(MAX_FINISH_ACK_DRAIN) {
                    if (finalAck != null) return@repeat
                    val ack = readEncryptedAck(input, cipher) ?: return handleLostConnection()
                    if (!ack.ok) {
                        return handleServerAckError(item, ack, input, output, cipher, needSync = false)
                    }
                    if (ack.message.isNotEmpty()) {
                        finalAck = ack
                    }
                }
                if (finalAck == null) {
                    failBatchConnectionWide(getString(R.string.pc_xfer_err_stalled), retryable = true)
                    return FileOutcome.STOP_BATCH
                }
                val savedName = finalAck.message.takeIf { it.isNotBlank() } ?: item.displayName
                PcFileTransferManager.updateState { cur ->
                    cur.copy(
                        items = cur.items.map {
                            if (it.id == item.id) {
                                it.copy(
                                    status = PcFileTransferManager.FileStatus.SENT,
                                    bytesSent = resolvedSize,
                                    savedName = savedName,
                                )
                            } else it
                        },
                    )
                }
                PcFileTransferManager.releaseItemGrant(applicationContext, item)
                updateProgressNotificationThrottled(force = true)
                return FileOutcome.CONTINUE
            } catch (_: SocketTimeoutException) {
                failBatchConnectionWide(getString(R.string.pc_xfer_err_stalled), retryable = true)
                return FileOutcome.STOP_BATCH
            } catch (_: IOException) {
                if (PcFileTransferManager.cancelAllRequested.get()) {
                    markRemainingCancelled()
                    return FileOutcome.STOP_BATCH
                }
                return handleLostConnection()
            } catch (e: Exception) {
                sendCancelSafe(output, cipher, cancelAll = false)
                markItemFailed(item, e.message ?: getString(R.string.pc_xfer_err_generic), retryable = true)
                return if (syncStreamWithPing(input, output, cipher)) FileOutcome.CONTINUE else FileOutcome.STOP_BATCH
            }
        }
    }

    /**
     * Synchronizes the TCP stream after a single-file cancel or mid-stream error by sending a
     * tagged `OP_PING` barrier and draining all stale in-flight progress/cancel ACKs until the
     * matching `OP_PONG` arrives. Still honors fatal batch-level errors (`DISABLED`, `CANCELLED_ALL`).
     */
    private fun syncStreamWithPing(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        cipher: WifiPcCrypto.SessionCipher,
    ): Boolean {
        val seq = pingSeq.getAndIncrement()
        val nonce = byteArrayOf(
            ((seq ushr 24) and 0xFF).toByte(),
            ((seq ushr 16) and 0xFF).toByte(),
            ((seq ushr 8) and 0xFF).toByte(),
            (seq and 0xFF).toByte(),
        )
        return try {
            sendEncrypted(output, cipher, WifiPcProto.OP_PING, nonce)
            for (i in 0 until MAX_PING_DRAIN) {
                val frame = readEncryptedFrame(input, cipher) ?: run {
                    handleLostConnection()
                    return false
                }
                when (frame.op) {
                    WifiPcProto.OP_PONG -> {
                        if (frame.payload.contentEquals(nonce)) return true
                    }
                    WifiPcProto.OP_FILE_ACK -> {
                        val ack = WifiPcProto.parseFileAck(frame.payload)
                        if (ack != null && !ack.ok) {
                            when (ack.status) {
                                WifiPcProto.SHARING_ERR_DISABLED -> {
                                    failBatchConnectionWide(
                                        ack.message.ifBlank { getString(R.string.pc_sharing_disabled_generic) },
                                        retryable = true,
                                    )
                                    return false
                                }
                                WifiPcProto.SHARING_ERR_CANCELLED_ALL_BY_PC -> {
                                    markRemainingCancelled()
                                    failBatchConnectionWide(
                                        getString(R.string.pc_xfer_err_cancelled_by_pc),
                                        retryable = false,
                                    )
                                    return false
                                }
                            }
                        }
                    }
                }
            }
            failBatchConnectionWide(getString(R.string.pc_xfer_err_stalled), retryable = true)
            false
        } catch (_: Exception) {
            handleLostConnection()
            false
        }
    }

    private fun handleServerAckError(
        item: PcFileTransferManager.FileItem,
        ack: WifiPcProto.FileAck,
        input: BufferedInputStream,
        output: BufferedOutputStream,
        cipher: WifiPcCrypto.SessionCipher,
        needSync: Boolean,
    ): FileOutcome {
        val msg = ack.message.takeIf { it.isNotBlank() }
        return when (ack.status) {
            WifiPcProto.SHARING_ERR_DISABLED -> {
                failBatchConnectionWide(
                    msg ?: getString(R.string.pc_sharing_disabled_generic),
                    retryable = true,
                )
                FileOutcome.STOP_BATCH
            }
            WifiPcProto.SHARING_ERR_CANCELLED_ALL_BY_PC -> {
                markRemainingCancelled()
                failBatchConnectionWide(
                    getString(R.string.pc_xfer_err_cancelled_by_pc),
                    retryable = false,
                )
                FileOutcome.STOP_BATCH
            }
            WifiPcProto.SHARING_ERR_CANCELLED_BY_PC -> {
                markItemCancelled(item)
                if (needSync && !syncStreamWithPing(input, output, cipher)) FileOutcome.STOP_BATCH
                else FileOutcome.CONTINUE
            }
            WifiPcProto.SHARING_ERR_PERMISSION,
            WifiPcProto.SHARING_ERR_DIR_UNAVAILABLE,
            WifiPcProto.SHARING_ERR_BUSY -> {
                failBatchConnectionWide(
                    msg ?: getString(R.string.pc_xfer_err_generic),
                    retryable = true,
                )
                FileOutcome.STOP_BATCH
            }
            else -> {
                // Per-file error (e.g., disk space for one giant video, integrity mismatch): skip & continue batch
                markItemFailed(item, msg ?: getString(R.string.pc_xfer_err_generic), retryable = true)
                if (needSync && !syncStreamWithPing(input, output, cipher)) FileOutcome.STOP_BATCH
                else FileOutcome.CONTINUE
            }
        }
    }

    private fun handleLostConnection(): FileOutcome {
        val msg = if (wifiLost.get()) {
            getString(R.string.pc_xfer_err_wifi_lost)
        } else {
            getString(R.string.pc_xfer_err_connection_dropped)
        }
        failBatchConnectionWide(msg, retryable = true)
        return FileOutcome.STOP_BATCH
    }

    private fun failBatchConnectionWide(reason: String, retryable: Boolean) {
        PcFileTransferManager.updateState { cur ->
            cur.copy(
                running = false,
                bytesPerSec = 0L,
                fatalError = reason,
                fatalRetryable = retryable,
                items = cur.items.map { item ->
                    when (item.status) {
                        PcFileTransferManager.FileStatus.SENDING,
                        PcFileTransferManager.FileStatus.PREPARING ->
                            item.copy(
                                status = PcFileTransferManager.FileStatus.FAILED,
                                errorMessage = reason,
                                retryable = retryable,
                            )
                        else -> item
                    }
                },
            )
        }
    }

    private fun markItemFailed(item: PcFileTransferManager.FileItem, reason: String, retryable: Boolean) {
        PcFileTransferManager.updateState { cur ->
            cur.copy(
                items = cur.items.map {
                    if (it.id == item.id) {
                        it.copy(
                            status = PcFileTransferManager.FileStatus.FAILED,
                            errorMessage = reason,
                            retryable = retryable,
                        )
                    } else it
                },
            )
        }
        if (!retryable) {
            PcFileTransferManager.releaseItemGrant(applicationContext, item)
        }
    }

    private fun markItemCancelled(item: PcFileTransferManager.FileItem) {
        PcFileTransferManager.updateState { cur ->
            cur.copy(
                items = cur.items.map {
                    if (it.id == item.id) {
                        it.copy(status = PcFileTransferManager.FileStatus.CANCELLED, errorMessage = null)
                    } else it
                },
            )
        }
        PcFileTransferManager.releaseItemGrant(applicationContext, item)
    }

    private fun markRemainingCancelled() {
        var cancelled: List<PcFileTransferManager.FileItem> = emptyList()
        PcFileTransferManager.updateState { cur ->
            val updated = cur.items.map { item ->
                when (item.status) {
                    PcFileTransferManager.FileStatus.QUEUED,
                    PcFileTransferManager.FileStatus.PREPARING,
                    PcFileTransferManager.FileStatus.SENDING -> {
                        cancelled = cancelled + item
                        item.copy(status = PcFileTransferManager.FileStatus.CANCELLED, errorMessage = null)
                    }
                    else -> item
                }
            }
            cur.copy(items = updated)
        }
        PcFileTransferManager.releaseItemGrants(applicationContext, cancelled)
    }

    private fun measureStreamSize(uri: Uri): Long? {
        return runCatching {
            contentResolver.openInputStream(uri)?.use { stream ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    if (PcFileTransferManager.cancelAllRequested.get() || PcFileTransferManager.cancelCurrentRequested.get()) {
                        return null
                    }
                    val n = stream.read(buf)
                    if (n <= 0) break
                    total += n
                }
                total
            }
        }.getOrNull()
    }

    private fun sendEncrypted(
        output: BufferedOutputStream,
        cipher: WifiPcCrypto.SessionCipher,
        op: Int,
        payload: ByteArray,
        flush: Boolean = true,
    ) {
        val sealed = cipher.encryptFrame(op, payload)
        WifiPcProto.writeFrame(output, WifiPcProto.OP_ENC_FRAME, sealed, flush = flush)
    }

    private fun sendCancelSafe(
        output: BufferedOutputStream,
        cipher: WifiPcCrypto.SessionCipher,
        cancelAll: Boolean,
    ) {
        runCatching {
            sendEncrypted(output, cipher, WifiPcProto.OP_FILE_CANCEL, byteArrayOf(if (cancelAll) 1 else 0))
        }
    }

    private fun readEncryptedFrame(
        input: BufferedInputStream,
        cipher: WifiPcCrypto.SessionCipher,
    ): WifiPcProto.Frame? {
        val raw = WifiPcProto.readFrame(input) ?: return null
        if (raw.op != WifiPcProto.OP_ENC_FRAME) return null
        return cipher.decryptFrame(raw.payload)
    }

    private fun readEncryptedAck(
        input: BufferedInputStream,
        cipher: WifiPcCrypto.SessionCipher,
    ): WifiPcProto.FileAck? {
        val dec = readEncryptedFrame(input, cipher) ?: return null
        if (dec.op != WifiPcProto.OP_FILE_ACK) return null
        return WifiPcProto.parseFileAck(dec.payload)
    }

    // ── Notifications ────────────────────────────────────────────────────────

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.pc_xfer_notif_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateProgressNotificationThrottled(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifUpdateMs < 1_200L) return
        val st = PcFileTransferManager.currentState()
        val active = st.activeItem
        val sig = "${st.activeIndex1Based}|${st.totalCount}|${active?.id}|${active?.status}|${active?.percent}|${st.bytesPerSec / (256 * 1024)}"
        if (!force && sig == lastNotifSig) return
        lastNotifUpdateMs = now
        lastNotifSig = sig
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.notify(NOTIF_ID_PROGRESS, buildProgressNotification(st))
        }
    }

    private fun buildProgressNotification(st: PcFileTransferManager.BatchState): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PcFileTransferService::class.java).setAction(ACTION_CANCEL_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val active = st.activeItem
        val title = if (active != null) {
            getString(
                R.string.pc_xfer_notif_title_fmt,
                st.activeIndex1Based,
                st.totalCount.coerceAtLeast(1),
                st.deviceName.ifBlank { getString(R.string.pc_default_name) },
            )
        } else {
            getString(R.string.pc_xfer_notif_preparing_fmt, st.deviceName.ifBlank { getString(R.string.pc_default_name) })
        }
        val text = if (active != null) {
            val speed = if (st.bytesPerSec > 0L) " · ${PcFileTransferManager.formatSpeed(st.bytesPerSec)}" else ""
            "${active.displayName} (${PcFileTransferManager.formatBytes(active.bytesSent)} / ${PcFileTransferManager.formatBytes(active.sizeBytes)}$speed)"
        } else ""

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .setProgress(100, active?.percent ?: 0, active == null || active.status == PcFileTransferManager.FileStatus.PREPARING)
            .addAction(0, getString(R.string.common_cancel), cancelIntent)
            .build()
    }

    private fun postFailureSummaryNotification(st: PcFileTransferManager.BatchState) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val openIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = getString(R.string.pc_xfer_notif_interrupted_title_fmt, st.sentCount, st.totalCount)
        val body = st.fatalError ?: st.items.firstOrNull { it.status == PcFileTransferManager.FileStatus.FAILED }?.errorMessage.orEmpty()
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        runCatching { nm.notify(NOTIF_ID_RESULT, notif) }
    }
}
