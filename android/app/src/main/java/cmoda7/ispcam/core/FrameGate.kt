// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.util.concurrent.Executor
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Stands between a source of frames and their display. One frame at a time is
 * converted on [worker]. Frames that arrive in the meantime are dropped, so
 * however slow the conversion is, work never piles up, and the next frame to
 * be converted is a new one. All methods may be called from any thread.
 */
class FrameGate<F : AutoCloseable, R>(
    private val worker: Executor, private val convert: (F) -> R, private val show: (R) -> Unit,
) {
    private val lock = ReentrantLock()
    private val idle = lock.newCondition()
    private var opened = false
    private var openings = 0                            // so that a frame knows which one it belongs to
    private var busy = false

    val isOpen get() = lock.withLock { opened }

    fun open() = lock.withLock {
        if (!opened) openings++
        opened = true
    }

    /** Takes effect at once: when this returns nothing is shown any more, not even the frame in work. */
    fun close() = lock.withLock { opened = false }

    /** Returns quickly. [frame] is always closed in the end. */
    fun offer(frame: F) {
        val mine = lock.withLock {
            if (!opened || busy) null else openings.also { busy = true }
        } ?: return frame.close()
        worker.execute {
            try {
                val result = frame.use(convert)
                lock.withLock { if (opened && openings == mine) show(result) }
            } finally {
                lock.withLock {
                    busy = false
                    idle.signalAll()
                }
            }
        }
    }

    /** Waits until no frame is in use. Close the gate first. */
    fun awaitIdle() = lock.withLock { while (busy) idle.await() }
}
