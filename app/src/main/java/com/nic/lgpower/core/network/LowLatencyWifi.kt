package com.nic.lgpower.core.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.nic.lgpower.core.AppExecutors

/**
 * Demand-driven Wi-Fi low-latency lock for responsive touchpad, Air Mouse, and key input without
 * keeping the Wi-Fi 6 RF chain permanently out of power-save while the remote is idle on screen
 * or while bulk file transfers are running.
 *
 * - Call [touchActivity] from touch/key dispatch: acquires `WIFI_MODE_FULL_LOW_LATENCY` off the
 *   UI thread and automatically releases it after [DEFAULT_IDLE_RELEASE_MS] (10 s) of inactivity.
 * - Continuous motion sources (e.g. Air Mouse) can hold a named lease via [acquire]/[release].
 */
object LowLatencyWifi {
    const val HOLDER_REMOTE = "remote"
    const val HOLDER_AIR_MOUSE = "airmouse"
    const val DEFAULT_IDLE_RELEASE_MS = 10_000L
    private const val TOUCH_DEBOUNCE_MS = 1_000L

    private val stateLock = Any()
    private val ipcLock = Any()
    private var lock: WifiManager.WifiLock? = null
    private var failureLogged = false
    private val holders = mutableSetOf<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var lastTouchUptimeMs: Long = 0L
    @Volatile private var remoteLeaseActive: Boolean = false

    private val idleReleaseRunnable = Runnable {
        release(HOLDER_REMOTE)
    }

    private val mode get() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF

    /**
     * Signals active user input on a Wi-Fi remote. Fast-path debounced (~5 ns volatile check during
     * 120 Hz touchpad swipes), acquires off the UI thread when idle, and auto-releases after
     * [idleTimeoutMs] of inactivity so the Wi-Fi modem can sleep and stay cool.
     */
    fun touchActivity(context: Context, idleTimeoutMs: Long = DEFAULT_IDLE_RELEASE_MS) {
        val now = SystemClock.uptimeMillis()
        if (remoteLeaseActive && (now - lastTouchUptimeMs) < TOUCH_DEBOUNCE_MS) return
        val appCtx = context.applicationContext
        val needsAcquire: Boolean
        synchronized(stateLock) {
            lastTouchUptimeMs = now
            mainHandler.removeCallbacks(idleReleaseRunnable)
            mainHandler.postDelayed(idleReleaseRunnable, idleTimeoutMs)
            needsAcquire = !remoteLeaseActive
            if (needsAcquire) {
                holders.add(HOLDER_REMOTE)
                remoteLeaseActive = true
            }
        }
        if (needsAcquire) {
            AppExecutors.io { ensureAcquiredIfNeeded(appCtx) }
        }
    }

    /** Several screens/features share the one lock, so it is only dropped when the last holder lets go. */
    fun acquire(context: Context, holder: String = HOLDER_REMOTE): Boolean {
        val appCtx = context.applicationContext
        synchronized(stateLock) {
            if (holder == HOLDER_REMOTE) {
                mainHandler.removeCallbacks(idleReleaseRunnable)
                remoteLeaseActive = true
            }
            holders.add(holder)
        }
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            AppExecutors.io { ensureAcquiredIfNeeded(appCtx) }
            true
        } else {
            ensureAcquiredIfNeeded(appCtx)
        }
    }

    fun release(holder: String = HOLDER_REMOTE) {
        val shouldRelease = synchronized(stateLock) {
            if (holder == HOLDER_REMOTE) {
                mainHandler.removeCallbacks(idleReleaseRunnable)
                remoteLeaseActive = false
                lastTouchUptimeMs = 0L
            }
            holders.remove(holder)
            holders.isEmpty()
        }
        if (!shouldRelease) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            AppExecutors.io { releaseIfStillEmpty() }
        } else {
            releaseIfStillEmpty()
        }
    }

    fun releaseAll() {
        synchronized(stateLock) {
            mainHandler.removeCallbacks(idleReleaseRunnable)
            remoteLeaseActive = false
            lastTouchUptimeMs = 0L
            holders.clear()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            AppExecutors.io { releaseIfStillEmpty() }
        } else {
            releaseIfStillEmpty()
        }
    }

    private fun ensureAcquiredIfNeeded(appContext: Context): Boolean = synchronized(ipcLock) {
        // Re-check holders under stateLock so a concurrent onPause/releaseAll never leaks the lock
        if (synchronized(stateLock) { holders.isEmpty() }) return@synchronized false
        acquireLocked(appContext)
    }

    private fun releaseIfStillEmpty() = synchronized(ipcLock) {
        if (synchronized(stateLock) { holders.isNotEmpty() }) return@synchronized
        releaseLocked()
    }

    private fun acquireLocked(appContext: Context): Boolean {
        try {
            val held = lock ?: (appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createWifiLock(mode, "lgpower:remote")
                ?.also { it.setReferenceCounted(false); lock = it }
                ?: return false
            if (!held.isHeld) held.acquire()
            return held.isHeld
        } catch (e: Exception) {
            if (!failureLogged) {
                failureLogged = true
                Log.w("LowLatencyWifi", "acquire failed: ${e.javaClass.simpleName}")
            }
            return false
        }
    }

    private fun releaseLocked() {
        try {
            lock?.takeIf { it.isHeld }?.release()
        } catch (e: Exception) {
            if (!failureLogged) {
                failureLogged = true
                Log.w("LowLatencyWifi", "release failed: ${e.javaClass.simpleName}")
            }
        }
    }
}
