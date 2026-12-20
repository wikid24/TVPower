package com.nic.lgpower.devices.androidtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShieldSwipePadGestureTest {

    private fun createGesture(
        dirs: MutableList<ShieldSwipePadGesture.Direction>,
        taps: IntArray,
        holdStarts: IntArray,
        holdEnds: IntArray,
        scheduled: MutableList<Runnable> = mutableListOf(),
    ): ShieldSwipePadGesture = ShieldSwipePadGesture(
        density = 1f,
        onDirection = { dirs.add(it) },
        onOkTap = { taps[0]++ },
        onOkHoldStart = { holdStarts[0]++ },
        onOkHoldEnd = { holdEnds[0]++ },
        postDelayed = { r, _ -> scheduled.add(r) },
        removeCallbacks = { r -> scheduled.remove(r) },
    )

    @Test
    fun singleTapSendsOk() {
        val dirs = mutableListOf<ShieldSwipePadGesture.Direction>()
        val taps = intArrayOf(0)
        val g = createGesture(dirs, taps, intArrayOf(0), intArrayOf(0))

        g.onDown(100f, 100f)
        g.onMove(104f, 103f)
        val tapped = g.onUp(105f, 102f)

        assertTrue(tapped)
        assertEquals(1, taps[0])
        assertTrue(dirs.isEmpty())
    }

    @Test
    fun quickShortFlickEmitsSingleDirectionWithoutTap() {
        val dirs = mutableListOf<ShieldSwipePadGesture.Direction>()
        val taps = intArrayOf(0)
        val g = createGesture(dirs, taps, intArrayOf(0), intArrayOf(0))

        g.onDown(100f, 100f)
        g.onMove(118f, 102f)
        val tapped = g.onUp(120f, 103f)

        assertFalse(tapped)
        assertEquals(0, taps[0])
        assertEquals(listOf(ShieldSwipePadGesture.Direction.RIGHT), dirs)
    }

    @Test
    fun longSingleSwipeEmitsExactlyOneDirection() {
        val dirs = mutableListOf<ShieldSwipePadGesture.Direction>()
        val taps = intArrayOf(0)
        val g = createGesture(dirs, taps, intArrayOf(0), intArrayOf(0))

        g.onDown(100f, 100f)
        // Crosses 24px swipe trigger once, then drags all the way to +160px without lifting
        assertEquals(1, g.onMove(100f, 130f))
        assertEquals(0, g.onMove(100f, 190f))
        assertEquals(0, g.onMove(100f, 260f))
        assertFalse(g.onUp(100f, 260f))

        assertEquals(0, taps[0])
        assertEquals(listOf(ShieldSwipePadGesture.Direction.DOWN), dirs)
    }

    @Test
    fun longPressTriggersOkHoldAndReleaseWithoutTap() {
        val dirs = mutableListOf<ShieldSwipePadGesture.Direction>()
        val taps = intArrayOf(0)
        val starts = intArrayOf(0)
        val ends = intArrayOf(0)
        val scheduled = mutableListOf<Runnable>()
        val g = createGesture(dirs, taps, starts, ends, scheduled)

        g.onDown(100f, 100f)
        assertEquals(1, scheduled.size)
        // Simulate 450ms timer firing while finger stayed still
        scheduled.first().run()
        assertEquals(1, starts[0])
        assertEquals(0, ends[0])

        // Moving after hold starts does not emit stray swipes
        assertEquals(0, g.onMove(150f, 100f))
        assertFalse(g.onUp(150f, 100f))

        assertEquals(1, ends[0])
        assertEquals(0, taps[0])
        assertTrue(dirs.isEmpty())
    }

    @Test
    fun staleHoldRunnableAfterTapOrSwipeNeverFiresOkHold() {
        val dirs = mutableListOf<ShieldSwipePadGesture.Direction>()
        val taps = intArrayOf(0)
        val starts = intArrayOf(0)
        val ends = intArrayOf(0)
        val captured = mutableListOf<Runnable>()
        val g = ShieldSwipePadGesture(
            density = 1f,
            onDirection = { dirs.add(it) },
            onOkTap = { taps[0]++ },
            onOkHoldStart = { starts[0]++ },
            onOkHoldEnd = { ends[0]++ },
            postDelayed = { r, _ -> captured.add(r) },
            removeCallbacks = { /* intentionally do not remove to verify touchActive guard */ },
        )

        // Tap and release, then simulate delayed holdRunnable running late
        g.onDown(100f, 100f)
        assertTrue(g.onUp(101f, 101f))
        captured.forEach { it.run() }
        assertEquals(1, taps[0])
        assertEquals(0, starts[0])

        // Swipe and release, then simulate delayed holdRunnable running late
        captured.clear()
        g.onDown(100f, 100f)
        assertEquals(1, g.onMove(140f, 100f))
        assertFalse(g.onUp(140f, 100f))
        captured.forEach { it.run() }
        assertEquals(1, taps[0])
        assertEquals(0, starts[0])
        assertEquals(listOf(ShieldSwipePadGesture.Direction.RIGHT), dirs)
    }
}
