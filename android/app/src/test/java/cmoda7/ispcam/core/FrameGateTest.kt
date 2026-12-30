// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameGateTest {
    private val held = AtomicInteger()

    private inner class Frame(val number: Int) : AutoCloseable {
        private val closed = AtomicInteger()
        init { held.incrementAndGet() }
        override fun close() {
            assertEquals("closed twice", 1, closed.incrementAndGet())
            held.decrementAndGet()
        }
    }

    /** Runs the work when the test says so. */
    private class ByHand : Executor {
        val queue = ArrayDeque<Runnable>()
        override fun execute(r: Runnable) { queue.add(r) }
        fun run() = queue.removeFirst().run()
    }

    private val worker = ByHand()
    private val shown = mutableListOf<Int>()
    private val gate = FrameGate<Frame, Int>(worker, { it.number }, { shown.add(it) })

    @Test fun `work does not pile up behind a slow conversion`() {
        gate.open()
        for (n in 1..1000) {
            gate.offer(Frame(n))
            assertEquals(1, worker.queue.size)
            assertEquals(1, held.get())
        }
        worker.run()
        gate.offer(Frame(1001))
        worker.run()
        assertEquals(listOf(1, 1001), shown)
        assertEquals(0, held.get())
    }

    @Test fun `a closed gate shows nothing, not even the frame in work`() {
        gate.offer(Frame(1))
        assertEquals(0, worker.queue.size)
        gate.open()
        gate.offer(Frame(2))
        gate.close()
        gate.offer(Frame(3))
        worker.run()
        assertEquals(emptyList<Int>(), shown)
        assertEquals(0, held.get())
        assertFalse(gate.isOpen)
    }

    @Test fun `a frame from before the last opening is not shown`() {
        gate.open()
        gate.offer(Frame(1))
        gate.close()
        gate.open()
        worker.run()
        gate.offer(Frame(2))
        gate.open()                                     // again, which changes nothing
        worker.run()
        assertEquals(listOf(2), shown)
    }

    @Test fun `waiting ends when the frame in work is closed`() {
        val pool = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val slow = FrameGate<Frame, Int>(pool, { started.countDown(); finish.await(); it.number }, { shown.add(it) })
        slow.awaitIdle()                                // nothing in work: no waiting
        slow.open()
        slow.offer(Frame(1))
        assertTrue(started.await(5, SECONDS))
        slow.close()                                    // does not wait
        val waiter = thread { slow.awaitIdle() }
        waiter.join(100)
        assertTrue(waiter.isAlive)
        assertEquals(1, held.get())
        finish.countDown()
        waiter.join(5000)
        assertFalse(waiter.isAlive)
        assertEquals(0, held.get())
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, SECONDS))
        assertEquals(emptyList<Int>(), shown)
    }
}
