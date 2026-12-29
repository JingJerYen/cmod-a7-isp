// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A byte pipe to the board. [write] and [read] are called from different
 * threads at the same time; both throw [IOException] when the pipe is broken.
 */
interface Transport : AutoCloseable {
    /** Returns once all bytes are handed over. */
    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size - offset)

    /** Up to [max] bytes; waits at most [timeoutMs] for the first. Empty after a timeout. */
    fun read(max: Int, timeoutMs: Long): ByteArray

    /** Throws away everything received so far. Returns the number of bytes dropped. */
    fun drain(): Int
}

/** Hands received bytes from the USB thread to the reader. */
class ByteQueue {
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private val chunks = ArrayDeque<ByteArray>()
    private var head = 0                                // bytes of the first chunk already taken
    private var size = 0
    private var error: IOException? = null

    fun push(bytes: ByteArray) = lock.withLock {
        if (bytes.isNotEmpty()) {
            chunks.addLast(bytes)
            size += bytes.size
            arrived.signalAll()
        }
    }

    /** Bytes already received stay readable, after them [read] throws. The first error is kept. */
    fun fail(e: IOException) = lock.withLock {
        if (error == null) error = e
        arrived.signalAll()
    }

    fun read(max: Int, timeoutMs: Long): ByteArray = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (size == 0 && error == null && left > 0) left = arrived.awaitNanos(left)
        if (size == 0) error?.let { throw IOException(it.message, it) }
        val out = ByteArray(minOf(max, size))
        var o = 0
        while (o < out.size) {
            val c = chunks.first()
            val take = minOf(c.size - head, out.size - o)
            c.copyInto(out, o, head, head + take)
            o += take
            head += take
            if (head == c.size) {
                chunks.removeFirst()
                head = 0
            }
        }
        size -= out.size
        out
    }

    fun clear(): Int = lock.withLock {
        val dropped = size
        chunks.clear()
        head = 0
        size = 0
        dropped
    }
}
