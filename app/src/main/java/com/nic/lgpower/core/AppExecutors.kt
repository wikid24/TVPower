package com.nic.lgpower.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared daemon thread pools for network, disk, LAN scan, and scheduled work.
 *
 * Centralizing pools prevents ad-hoc `Executors.newFixedThreadPool(50)` spikes and ensures
 * idle worker threads are reclaimed automatically when the app is idle in the background.
 */
object AppExecutors {

    private val ioId = AtomicInteger(1)
    private val discoveryId = AtomicInteger(1)
    private val scanId = AtomicInteger(1)
    private val schedId = AtomicInteger(1)

    val io: ExecutorService = ThreadPoolExecutor(
        24,
        24,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "tvpower-io-${ioId.getAndIncrement()}").apply {
            isDaemon = true
        }
    }.apply {
        allowCoreThreadTimeOut(true)
    }

    /**
     * Dedicated pool for top-level Setup discovery coordinators so outer brand-probe latches
     * never compete for or starve child I/O tasks running on [io].
     */
    val discovery: ExecutorService by lazy {
        ThreadPoolExecutor(
            24,
            24,
            15L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
        ) { runnable ->
            Thread(runnable, "tvpower-disc-${discoveryId.getAndIncrement()}").apply {
                isDaemon = true
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }
    }

    /**
     * Bounded pool for parallel LAN discovery / subnet probing / app-icon enrichment.
     * Lazily initialized so normal remote use never allocates discovery pool overhead.
     */
    val scan: ExecutorService by lazy {
        ThreadPoolExecutor(
            256,
            256,
            15L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
        ) { runnable ->
            Thread(runnable, "tvpower-scan-${scanId.getAndIncrement()}").apply {
                isDaemon = true
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }
    }

    /** Shared lightweight scheduler for debounced tasks and keepalives (threads expire when idle). */
    val scheduled: ScheduledExecutorService by lazy {
        java.util.concurrent.ScheduledThreadPoolExecutor(2) { runnable ->
            Thread(runnable, "tvpower-sched-${schedId.getAndIncrement()}").apply {
                isDaemon = true
            }
        }.apply {
            setKeepAliveTime(30L, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }
    }

    fun io(block: () -> Unit) {
        io.execute(block)
    }

    fun discovery(block: () -> Unit) {
        discovery.execute(block)
    }

    private val deviceQueueLock = Any()
    private val deviceQueues = HashMap<String, ExecutorService>()

    /**
     * Runs [block] on a per-device single-threaded FIFO queue (idle thread reclaimed after 30 s).
     * Ensures rapid home-screen widget taps to the same device execute in tap order and reuse the
     * warm socket opened by the first tap instead of racing on parallel TLS/HID handshakes.
     */
    fun forDevice(deviceKey: String, block: () -> Unit) {
        val key = deviceKey.ifBlank { "_active" }
        synchronized(deviceQueueLock) {
            var exec = deviceQueues[key]
            if (exec == null || exec.isShutdown) {
                exec = ThreadPoolExecutor(
                    1,
                    1,
                    30L,
                    TimeUnit.SECONDS,
                    LinkedBlockingQueue(),
                ) { runnable ->
                    Thread(runnable, "tvpower-dev-${ioId.getAndIncrement()}").apply {
                        isDaemon = true
                    }
                }.apply {
                    allowCoreThreadTimeOut(true)
                }
                deviceQueues[key] = exec
            }
            exec.execute(block)
        }
    }

    /** Shuts down and removes a deleted device's FIFO queue so idle executors don't accumulate. */
    fun evictDeviceQueue(deviceKey: String) {
        if (deviceKey.isBlank()) return
        val removed = synchronized(deviceQueueLock) { deviceQueues.remove(deviceKey) }
        removed?.shutdown()
    }

    /**
     * Fans out [items] across the shared bounded [scan] pool with per-caller concurrency capping
     * ([maxConcurrency]) so multiple simultaneous `/24` brand scans run fairly in parallel from
     * `t = 0` instead of starving later brands behind a 1,500+ task FIFO queue.
     */
    fun <T> runParallel(
        items: Collection<T>,
        timeoutMs: Long,
        maxConcurrency: Int = 32,
        task: (T) -> Unit,
    ) {
        if (items.isEmpty() || timeoutMs <= 0L) return
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        val sem = java.util.concurrent.Semaphore(maxConcurrency.coerceAtLeast(1))
        val latch = CountDownLatch(items.size)
        val futures = ArrayList<java.util.concurrent.Future<*>>(items.size)
        var submitted = 0
        var interrupted = false
        for (item in items) {
            val rem = deadlineMs - System.currentTimeMillis()
            if (rem <= 0L) break
            val acquired = try {
                sem.tryAcquire(rem, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                interrupted = true
                break
            }
            if (!acquired) break
            try {
                futures.add(
                    scan.submit {
                        try {
                            task(item)
                        } finally {
                            sem.release()
                            latch.countDown()
                        }
                    },
                )
                submitted++
            } catch (_: Throwable) {
                sem.release()
            }
        }
        val unsubmitted = items.size - submitted
        repeat(unsubmitted) { latch.countDown() }
        val remAfterSubmit = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val finished = if (!interrupted && remAfterSubmit > 0L) {
            try {
                latch.await(remAfterSubmit, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                interrupted = true
                false
            }
        } else {
            latch.count == 0L
        }
        if (interrupted) Thread.currentThread().interrupt()
        if (!finished || unsubmitted > 0) {
            for (f in futures) {
                if (!f.isDone) f.cancel(true)
            }
        }
    }
}
