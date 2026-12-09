package com.pragmaapps.keepintouch.data.notification

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SerialEventQueueTest {
    @Test
    fun `events are handled strictly in offer order even when handling suspends`() = runTest {
        val queue = SerialEventQueue<String>()
        val handled = mutableListOf<String>()
        val job = launch { queue.run { e -> if (e == "posted") delay(100); handled += e } }
        queue.offer("posted")
        queue.offer("removed") // arrives while "posted" is still being handled
        queue.close()
        job.join()
        assertEquals("a removal must never overtake its own post", listOf("posted", "removed"), handled)
    }

    @Test
    fun `handlers never overlap`() = runTest {
        val queue = SerialEventQueue<Int>()
        var running = 0
        var maxRunning = 0
        val job = launch { queue.run { running++; maxRunning = maxOf(maxRunning, running); delay(10); running-- } }
        repeat(20) { queue.offer(it) }
        queue.close()
        job.join()
        assertEquals(1, maxRunning)
    }

    @Test
    fun `one failing event is reported and the rest still run`() = runTest {
        val queue = SerialEventQueue<Int>()
        val handled = mutableListOf<Int>()
        val failed = mutableListOf<Int>()
        val job = launch { queue.run(onError = { e, _ -> failed += e }) { e -> if (e == 2) error("boom"); handled += e } }
        listOf(1, 2, 3).forEach { queue.offer(it) }
        queue.close()
        job.join()
        assertEquals(listOf(1, 3), handled)
        assertEquals(listOf(2), failed)
    }

    @Test
    fun `offer never blocks and is refused only after close`() = runTest {
        val queue = SerialEventQueue<Int>()
        repeat(10_000) { assertTrue(queue.offer(it)) } // no consumer yet: must not block
        queue.close()
        assertFalse(queue.offer(1))
    }

    @Test
    fun `events queued before the consumer starts are not lost`() = runTest {
        val queue = SerialEventQueue<Int>()
        queue.offer(1); queue.offer(2)
        queue.close()
        val handled = mutableListOf<Int>()
        queue.run { handled += it }
        assertEquals(listOf(1, 2), handled)
    }
}
