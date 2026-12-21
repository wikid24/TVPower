package com.nic.lgpower.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadlessIdleReaperTest {

    @Test
    fun backgroundTapsDebounceAndReapOnceIdle() {
        var scheduled: Runnable? = null
        var scheduleCount = 0
        var cancelCount = 0
        var reapCount = 0

        val coord = IdleReaperCoordinator(
            delayMs = 8_000L,
            scheduleTask = { _, r -> scheduleCount++; scheduled = r },
            cancelTask = { cancelCount++; if (scheduled === it) scheduled = null },
            onReap = { reapCount++ },
        )

        coord.touchBackgroundActivity()
        coord.touchBackgroundActivity()
        coord.touchBackgroundActivity()
        assertEquals(3, scheduleCount)
        assertEquals(3, cancelCount)
        assertEquals(0, reapCount)

        // Simulate idle timeout firing
        scheduled?.run()
        assertEquals(1, reapCount)
    }

    @Test
    fun returningToForegroundCancelsReapAndBlocksExecution() {
        var scheduled: Runnable? = null
        var reapCount = 0

        val coord = IdleReaperCoordinator(
            delayMs = 8_000L,
            scheduleTask = { _, r -> scheduled = r },
            cancelTask = { if (scheduled === it) scheduled = null },
            onReap = { reapCount++ },
        )

        coord.onUiStarted()
        assertTrue(coord.isForeground)
        coord.touchBackgroundActivity()
        assertEquals(null, scheduled)

        // Leave app -> schedules reap
        coord.onUiStopped()
        assertFalse(coord.isForeground)
        val pending = scheduled
        assertTrue(pending != null)

        // Return to foreground before timeout -> cancels & guards reap
        coord.onUiStarted()
        assertEquals(null, scheduled)
        pending?.run() // even if a stale runnable fired, foreground guard blocks it
        assertEquals(0, reapCount)
    }

    @Test
    fun multipleActivitiesOnlyReapWhenLastStops() {
        var scheduled: Runnable? = null
        var reapCount = 0

        val coord = IdleReaperCoordinator(
            delayMs = 8_000L,
            scheduleTask = { _, r -> scheduled = r },
            cancelTask = { if (scheduled === it) scheduled = null },
            onReap = { reapCount++ },
        )

        coord.onUiStarted() // MainActivity
        coord.onUiStarted() // SettingsActivity
        coord.onUiStopped() // MainActivity stops while Settings is still open
        assertTrue(coord.isForeground)
        assertEquals(null, scheduled)

        coord.onUiStopped() // SettingsActivity stops -> app is now backgrounded
        assertFalse(coord.isForeground)
        scheduled?.run()
        assertEquals(1, reapCount)
    }

    @Test
    fun inFlightBackgroundCommandBlocksReapUntilFinished() {
        var scheduled: Runnable? = null
        var reapCount = 0

        val coord = IdleReaperCoordinator(
            delayMs = 8_000L,
            scheduleTask = { _, r -> scheduled = r },
            cancelTask = { if (scheduled === it) scheduled = null },
            onReap = { reapCount++ },
        )

        coord.touchBackgroundActivity()
        val stalePending = scheduled
        assertTrue(stalePending != null)

        // New widget command starts right before the 8s timer fires
        coord.onBackgroundCommandStarted()
        assertEquals(null, scheduled)
        stalePending?.run() // Even if stale timer already dispatched, in-flight guard blocks reap
        assertEquals(0, reapCount)

        // Command finishes -> reschedules idle reap
        coord.onBackgroundCommandFinished()
        assertTrue(scheduled != null)
        scheduled?.run()
        assertEquals(1, reapCount)
    }
}
