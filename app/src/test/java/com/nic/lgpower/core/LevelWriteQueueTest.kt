package com.nic.lgpower.core

import com.nic.lgpower.devices.webos.WebOsClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LevelWriteQueueTest {

    @Test
    fun `coalesces intermediate drag levels and ends on the last level in order`() {
        val gen = 1
        val exec = Executors.newSingleThreadExecutor()
        val queue = LevelWriteQueue(currentGen = { gen }, runAsync = { exec.execute(it) })
        val firstStarted = CountDownLatch(1)
        val allowFirstFinish = CountDownLatch(1)
        val doneLast = CountDownLatch(1)
        val written = java.util.Collections.synchronizedList(mutableListOf<Int>())

        try {
            queue.submit(10, gen) { lvl ->
                firstStarted.countDown()
                allowFirstFinish.await(3, TimeUnit.SECONDS)
                written.add(lvl)
            }
            assertTrue(firstStarted.await(3, TimeUnit.SECONDS))
            assertTrue(queue.isBusy())

            // Rapid intermediate drag values while 10 is in flight — only 80 should be sent next
            queue.submit(25, gen) { written.add(it) }
            queue.submit(50, gen) { written.add(it) }
            queue.submit(80, gen) { lvl ->
                written.add(lvl)
                doneLast.countDown()
            }

            allowFirstFinish.countDown()
            assertTrue(doneLast.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(10, 80), written)
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun `dropPending discards queued write on cancel and ignores stale generation after TV switch`() {
        var gen = 1
        val exec = Executors.newSingleThreadExecutor()
        val queue = LevelWriteQueue(currentGen = { gen }, runAsync = { exec.execute(it) })
        val firstStarted = CountDownLatch(1)
        val allowFirstFinish = CountDownLatch(1)
        val firstDone = CountDownLatch(1)
        val written = java.util.Collections.synchronizedList(mutableListOf<Int>())

        try {
            queue.submit(20, gen) { lvl ->
                firstStarted.countDown()
                allowFirstFinish.await(3, TimeUnit.SECONDS)
                written.add(lvl)
                firstDone.countDown()
            }
            assertTrue(firstStarted.await(3, TimeUnit.SECONDS))

            // Queued level cancelled before in-flight finishes -> never written
            queue.submit(77, gen) { written.add(it) }
            queue.dropPending()
            allowFirstFinish.countDown()
            assertTrue(firstDone.await(3, TimeUnit.SECONDS))
            // Wait briefly for drain loop to exit
            exec.submit {}.get(2, TimeUnit.SECONDS)
            assertFalse(queue.isBusy())
            assertEquals(listOf(20), written)

            // Submitting with an outdated device generation is ignored immediately
            gen = 2
            queue.submit(99, 1) { written.add(it) }
            exec.submit {}.get(2, TimeUnit.SECONDS)
            assertEquals(listOf(20), written)
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun `webOS 1_x 404 power service error detection matches missing service messages`() {
        assertTrue(WebOsClient.isNoPowerServiceError("404 no such service or method"))
        assertTrue(WebOsClient.isNoPowerServiceError("No such service: com.webos.service.tvpower"))
        assertTrue(WebOsClient.isNoPowerServiceError("Error: no such method"))
        assertFalse(WebOsClient.isNoPowerServiceError("500 internal error"))
        assertFalse(WebOsClient.isNoPowerServiceError("Timeout. Is the TV on and reachable?"))
        assertFalse(WebOsClient.isNoPowerServiceError(null))
    }
}
