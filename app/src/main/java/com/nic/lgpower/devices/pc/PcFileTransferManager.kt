package com.nic.lgpower.devices.pc

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.nic.lgpower.R
import com.nic.lgpower.core.AppExecutors
import com.nic.lgpower.core.TvStore
import java.net.Socket
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide observable state & queue manager for background-resilient Wi-Fi PC file transfers.
 *
 * Decouples transfer state from [android.app.Activity] lifecycles so minimizing the app,
 * rotating the phone, or switching active devices never interrupts an ongoing upload, while
 * strictly isolating batches by `(deviceId, batchGen)` so files can never cross to another PC.
 */
object PcFileTransferManager {

    enum class FileStatus {
        QUEUED,
        PREPARING,
        SENDING,
        SENT,
        FAILED,
        CANCELLED,
    }

    data class FileItem(
        val id: String = UUID.randomUUID().toString(),
        val uriString: String,
        val displayName: String,
        val sizeBytes: Long,
        val status: FileStatus = FileStatus.QUEUED,
        val bytesSent: Long = 0L,
        val savedName: String? = null,
        val errorMessage: String? = null,
        val retryable: Boolean = true,
        val persistedReadGrant: Boolean = false,
    ) {
        val percent: Int
            get() = when {
                status == FileStatus.SENT -> 100
                sizeBytes <= 0L -> if (status == FileStatus.SENDING) 100 else 0
                else -> ((bytesSent * 100L) / sizeBytes).toInt().coerceIn(0, 100)
            }
    }

    data class BatchState(
        val batchGen: Long = 0L,
        val deviceId: String = "",
        val deviceName: String = "",
        val ip: String = "",
        val mac: String = "",
        val token: String = "",
        val items: List<FileItem> = emptyList(),
        val running: Boolean = false,
        val bytesPerSec: Long = 0L,
        val fatalError: String? = null,
        val fatalRetryable: Boolean = false,
        val completedCleanlyCount: Int = 0,
        val completionSeq: Long = 0L,
    ) {
        val totalCount: Int get() = items.size
        val sentCount: Int get() = items.count { it.status == FileStatus.SENT }
        val failedCount: Int get() = items.count { it.status == FileStatus.FAILED }
        val queuedCount: Int get() = items.count { it.status == FileStatus.QUEUED }
        val remainingRetryableCount: Int
            get() = items.count {
                it.status == FileStatus.QUEUED || (it.status == FileStatus.FAILED && it.retryable)
            }
        val activeItem: FileItem?
            get() = items.firstOrNull {
                it.status == FileStatus.SENDING || it.status == FileStatus.PREPARING
            }
        val activeIndex1Based: Int
            get() {
                val idx = items.indexOfFirst {
                    it.status == FileStatus.SENDING || it.status == FileStatus.PREPARING
                }
                return if (idx >= 0) idx + 1 else (sentCount + 1).coerceAtMost(totalCount.coerceAtLeast(1))
            }
        val hasMultipleRemaining: Boolean
            get() = items.count {
                it.status == FileStatus.QUEUED || it.status == FileStatus.PREPARING || it.status == FileStatus.SENDING
            } > 1
        val hasVisibleBanner: Boolean
            get() = items.isNotEmpty() && (running || fatalError != null || failedCount > 0)
    }

    private val lock = Any()
    @Volatile private var state: BatchState = BatchState()
    private val listeners = CopyOnWriteArraySet<(BatchState) -> Unit>()

    internal val cancelCurrentRequested = AtomicBoolean(false)
    internal val cancelAllRequested = AtomicBoolean(false)
    internal val workerActive = AtomicBoolean(false)
    @Volatile internal var activeSocket: Socket? = null

    fun currentState(): BatchState = state

    /** Returns true when no active upload is running, or the active upload targets [deviceId]. */
    fun canEnqueueFor(deviceId: String): Boolean {
        val cur = state
        return !cur.running || cur.deviceId.isBlank() || cur.deviceId == deviceId
    }

    fun addListener(listener: (BatchState) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (BatchState) -> Unit) {
        listeners.remove(listener)
    }

    internal fun updateState(transform: (BatchState) -> BatchState): BatchState {
        val next = synchronized(lock) {
            val updated = transform(state)
            state = updated
            updated
        }
        listeners.forEach { it(next) }
        return next
    }

    /**
     * Asynchronously resolves ContentResolver metadata for [uris] off the main thread, enqueues
     * them into the active or fresh batch for [device], and launches [PcFileTransferService].
     * Returns false immediately if an upload to a *different* PC is already running.
     */
    fun enqueueUris(
        context: Context,
        device: TvStore.Tv,
        uris: List<Uri>,
        persistedGrantUris: Set<String> = emptySet(),
        onRejectedBusy: ((activeDeviceName: String) -> Unit)? = null,
    ): Boolean {
        if (uris.isEmpty()) return false
        val appCtx = context.applicationContext
        val cur = state
        if (cur.running && cur.deviceId.isNotBlank() && cur.deviceId != device.id) {
            releasePersistedUris(appCtx, persistedGrantUris)
            onRejectedBusy?.invoke(cur.deviceName)
            return false
        }
        AppExecutors.io {
            val items = uris.map { uri ->
                val (name, size) = queryUriMetadata(appCtx, uri)
                val uriStr = uri.toString()
                FileItem(
                    uriString = uriStr,
                    displayName = name,
                    sizeBytes = size,
                    persistedReadGrant = uriStr in persistedGrantUris,
                )
            }
            val accepted = enqueueItems(
                deviceId = device.id,
                deviceName = device.name,
                ip = device.ip,
                mac = device.mac,
                token = device.clientKey,
                newItems = items,
            )
            if (!accepted) {
                releasePersistedUris(appCtx, persistedGrantUris)
                onRejectedBusy?.invoke(state.deviceName)
                return@io
            }
            startServiceSafely(appCtx, uris)
        }
        return true
    }

    /**
     * Pure state transition used by [enqueueUris] and unit tests.
     * Refuses cross-device enqueue while another PC's transfer is actively running so files can
     * never be silently redirected to the wrong computer.
     */
    internal fun enqueueItems(
        deviceId: String,
        deviceName: String,
        ip: String,
        mac: String,
        token: String,
        newItems: List<FileItem>,
    ): Boolean {
        if (newItems.isEmpty()) return false
        var accepted = false
        updateState { cur ->
            if (cur.running && cur.deviceId.isNotBlank() && cur.deviceId != deviceId) {
                return@updateState cur
            }
            accepted = true
            if (cur.running && cur.deviceId == deviceId) {
                cur.copy(
                    items = cur.items + newItems,
                    fatalError = null,
                    fatalRetryable = false,
                )
            } else {
                cancelCurrentRequested.set(false)
                cancelAllRequested.set(false)
                BatchState(
                    batchGen = cur.batchGen + 1L,
                    deviceId = deviceId,
                    deviceName = deviceName,
                    ip = ip,
                    mac = mac,
                    token = token,
                    items = newItems,
                    running = true,
                    bytesPerSec = 0L,
                    fatalError = null,
                    fatalRetryable = false,
                    completedCleanlyCount = 0,
                    completionSeq = cur.completionSeq,
                )
            }
        }
        return accepted
    }

    /** Resets only failed & remaining queued items back to QUEUED (skipping already-sent files). */
    fun retryRemaining(context: Context): Boolean {
        val next = prepareRetryState() ?: return false
        if (next.running) {
            val uris = next.items
                .filter { it.status == FileStatus.QUEUED }
                .mapNotNull { runCatching { Uri.parse(it.uriString) }.getOrNull() }
            startServiceSafely(context.applicationContext, uris)
        }
        return true
    }

    /** Pure state transition for retrying failed/queued files without re-uploading sent files. */
    internal fun prepareRetryState(): BatchState? {
        var prepared: BatchState? = null
        updateState { cur ->
            if (cur.running || cur.items.isEmpty()) return@updateState cur
            val hasWork = cur.items.any {
                it.status == FileStatus.QUEUED || (it.status == FileStatus.FAILED && it.retryable)
            }
            if (!hasWork) return@updateState cur
            cancelCurrentRequested.set(false)
            cancelAllRequested.set(false)
            val updatedItems = cur.items.map { item ->
                if (item.status == FileStatus.FAILED && item.retryable) {
                    item.copy(status = FileStatus.QUEUED, bytesSent = 0L, errorMessage = null)
                } else {
                    item
                }
            }
            cur.copy(
                batchGen = cur.batchGen + 1L,
                items = updatedItems,
                running = true,
                bytesPerSec = 0L,
                fatalError = null,
                fatalRetryable = false,
            ).also { prepared = it }
        }
        return prepared
    }

    private fun startServiceSafely(appCtx: Context, uris: List<Uri>) {
        val expectedGen = currentState().batchGen
        try {
            PcFileTransferService.start(appCtx, uris)
        } catch (_: Throwable) {
            val reason = appCtx.getString(R.string.pc_xfer_err_service_start_failed)
            updateState { cur ->
                // Never clobber an active batch if another start succeeded concurrently or the
                // transfer service is already preparing/connecting/sending items.
                if (cur.batchGen != expectedGen ||
                    cur.sentCount > 0 ||
                    workerActive.get() ||
                    activeSocket != null ||
                    cur.items.any {
                        it.status == FileStatus.PREPARING ||
                            it.status == FileStatus.SENDING ||
                            it.status == FileStatus.SENT
                    }
                ) {
                    return@updateState cur
                }
                cur.copy(
                    running = false,
                    bytesPerSec = 0L,
                    fatalError = reason,
                    fatalRetryable = true,
                )
            }
        }
    }

    /** Cancels only the active file and moves on to the next queued file (if any). */
    fun cancelCurrentFile() {
        cancelCurrentRequested.set(true)
    }

    /** Cancels the entire active transfer queue and aborts the active socket immediately. */
    fun cancelAll() {
        cancelAllRequested.set(true)
        cancelCurrentRequested.set(true)
        runCatching { activeSocket?.close() }
    }

    /** Clears finished/error banner state when no transfer is actively running, releasing any URI grants. */
    fun dismiss(context: Context? = null) {
        var toRelease: List<FileItem> = emptyList()
        updateState { cur ->
            if (cur.running) cur
            else {
                toRelease = cur.items
                BatchState(batchGen = cur.batchGen, completionSeq = cur.completionSeq)
            }
        }
        if (context != null && toRelease.isNotEmpty()) {
            releaseItemGrants(context.applicationContext, toRelease)
        }
    }

    internal fun releaseItemGrant(context: Context, item: FileItem) {
        if (!item.persistedReadGrant) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(item.uriString),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    internal fun releaseItemGrants(context: Context, items: List<FileItem>) {
        items.forEach { releaseItemGrant(context, it) }
    }

    private fun releasePersistedUris(context: Context, uriStrings: Set<String>) {
        uriStrings.forEach { raw ->
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(raw),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }

    /** Resets all state for deterministic unit tests. */
    internal fun resetForTest() {
        cancelCurrentRequested.set(false)
        cancelAllRequested.set(false)
        activeSocket = null
        synchronized(lock) {
            state = BatchState()
        }
    }

    private fun queryUriMetadata(context: Context, uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        if (size < 0L) {
            runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length >= 0L) size = afd.length
                }
            }
        }
        val rawName = name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "shared_file"
        val cleanName = rawName
            .replace('/', '_')
            .replace('\\', '_')
            .filter { ch -> ch.code >= 0x20 && ch.code != 0x7F }
            .trim()
            .trimStart('.')
            .ifBlank { "shared_file" }
        return cleanName to size
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "…"
        val b = bytes.toDouble()
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            b >= gb -> String.format(Locale.US, "%.1f GB", b / gb)
            b >= mb -> String.format(Locale.US, "%.1f MB", b / mb)
            b >= kb -> String.format(Locale.US, "%.0f KB", b / kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec.coerceAtLeast(0L))}/s"
}
