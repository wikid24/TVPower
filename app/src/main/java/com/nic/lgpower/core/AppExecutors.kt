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
    private val scanId = AtomicInteger(1)
    private val schedId = AtomicInteger(1)

    val io: ExecutorService = ThreadPoolExecutor(
        16,
        16,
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
     * Bounded pool for parallel LAN discovery / subnet probing / app-icon enrichment.
     * Lazily initialized so normal remote use never allocates discovery pool overhead.
     */
    val scan: ExecutorService by lazy {
        ThreadPoolExecutor(
            32,
            32,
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

    private val deviceQueues = java.util.concurrent.ConcurrentHashMap<String, ExecutorService>()

    /**
     * Runs [block] on a per-device single-threaded FIFO queue (idle thread reclaimed after 30 s).
     * Ensures rapid home-screen widget taps to the same device execute in tap order and reuse the
     * warm socket opened by the first tap instead of racing on parallel TLS/HID handshakes.
     */
    fun forDevice(deviceKey: String, block: () -> Unit) {
        val key = deviceKey.ifBlank { "_active" }
        val exec = deviceQueues.computeIfAbsent(key) {
            ThreadPoolExecutor(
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
        }
        exec.execute(block)
    }

    /** Shuts down and removes a deleted device's FIFO queue so idle executors don't accumulate. */
    fun evictDeviceQueue(deviceKey: String) {
        if (deviceKey.isBlank()) return
        deviceQueues.remove(deviceKey)?.shutdown()
    }

    /**
     * Fans out [items] across the shared bounded [scan] pool and waits up to [timeoutMs]
     * for all tasks to finish, cancelling any tasks still pending/running past the timeout.
     */
    fun <T> runParallel(
        items: Collection<T>,
        timeoutMs: Long,
        task: (T) -> Unit,
    ) {
        if (items.isEmpty()) return
        val latch = CountDownLatch(items.size)
        val futures = ArrayList<java.util.concurrent.Future<*>>(items.size)
        for (item in items) {
            futures.add(
                scan.submit {
                    try {
                        task(item)
                    } finally {
                        latch.countDown()
                    }
                },
            )
        }
        val finished = runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) {
            for (f in futures) {
                if (!f.isDone) f.cancel(true)
            }
        }
    }
}
