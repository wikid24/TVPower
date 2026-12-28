package com.nic.lgpower.core

/**
 * Serialized, latest-value-wins write queue for volume & brightness sliders.
 *
 * Ensures strictly one write is in flight at a time so concurrent drags can never
 * finish out of order and leave the TV on an older level than where the user let go.
 * Intermediate drag values are coalesced, cancelled drags drop queued levels, and
 * device switches (`gen` mismatch) discard stale writes before they hit the network.
 */
internal class LevelWriteQueue(
    private val currentGen: () -> Int,
    private val runAsync: (() -> Unit) -> Unit = AppExecutors::io,
) {
    private val lock = Any()
    private var inFlight = false
    private var pendingLevel: Int? = null
    private var pendingGen: Int = 0
    private var pendingWriter: ((Int) -> Unit)? = null
    private var lastSubmittedAtMs: Long = 0L

    /** Returns true while a write is actively executing or queued to run next. */
    fun isBusy(): Boolean = synchronized(lock) { inFlight || pendingLevel != null }

    /**
     * Returns true while a write is active or within [settleWindowMs] of the last submission,
     * allowing periodic polls to avoid overwriting the UI while the TV's state is settling.
     */
    fun isSettling(nowMs: Long = System.currentTimeMillis(), settleWindowMs: Long = 900L): Boolean =
        synchronized(lock) { inFlight || pendingLevel != null || (nowMs - lastSubmittedAtMs) < settleWindowMs }

    /** Queues [level] for [gen]. Supersedes any previously waiting level. */
    fun submit(level: Int, gen: Int, write: (Int) -> Unit) {
        val startNow: Boolean
        synchronized(lock) {
            if (gen != currentGen()) return
            pendingLevel = level
            pendingGen = gen
            pendingWriter = write
            lastSubmittedAtMs = System.currentTimeMillis()
            if (inFlight) {
                startNow = false
            } else {
                inFlight = true
                startNow = true
            }
        }
        if (startNow) {
            runAsync { drain() }
        }
    }

    /** Drops any queued (not yet started) write — e.g. on drag cancel, pause, or TV switch. */
    fun dropPending() {
        synchronized(lock) {
            pendingLevel = null
            pendingWriter = null
        }
    }

    private fun drain() {
        while (true) {
            val level: Int
            val gen: Int
            val writer: (Int) -> Unit
            synchronized(lock) {
                val nextLevel = pendingLevel
                val nextWriter = pendingWriter
                val nextGen = pendingGen
                if (nextLevel == null || nextWriter == null || nextGen != currentGen()) {
                    pendingLevel = null
                    pendingWriter = null
                    inFlight = false
                    return
                }
                level = nextLevel
                gen = nextGen
                writer = nextWriter
                pendingLevel = null
                pendingWriter = null
            }
            if (gen == currentGen()) {
                runCatching { writer(level) }
                synchronized(lock) { lastSubmittedAtMs = System.currentTimeMillis() }
            }
        }
    }
}
