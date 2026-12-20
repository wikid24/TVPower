package com.nic.lgpower.core

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared daemon thread pool for short-lived network, disk, and crypto operations.
 * Reuses warm worker threads across rapid remote presses, volume/brightness drags,
 * icon loads, and LAN discovery instead of allocating a new OS thread per action.
 */
object AppExecutors {

    private val threadId = AtomicInteger(1)

    val io: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "tvpower-io-${threadId.getAndIncrement()}").apply {
            isDaemon = true
        }
    }

    fun io(block: () -> Unit) {
        io.execute(block)
    }
}
