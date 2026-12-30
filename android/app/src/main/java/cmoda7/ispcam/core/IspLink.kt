// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

/** The board did not do what the protocol promises. */
class LinkException(val kind: Kind, message: String) : IOException(message) {
    enum class Kind { NO_ANSWER, WRONG_ID, BYTES_MISSING }
}

/**
 * Speaks the board's protocol over a [Transport]. Used by one thread at a time, except [cancel].
 * A frame is given up when nothing has arrived for [idleTimeoutMs].
 */
class IspLink(private val t: Transport, private val idleTimeoutMs: Long = 3000) {
    /** Pixel bytes received by the last [process] call, also when it failed. */
    @Volatile var receivedBytes = 0
        private set
    @Volatile private var cancelled = false

    /** Makes the running call throw [CancellationException] soon. Can be called from any thread. */
    fun cancel() { cancelled = true }

    private fun checkCancelled() {
        if (cancelled) throw CancellationException("cancelled")
    }

    fun writeReg(addr: Int, value: Int) = t.write(Protocol.encWrite(addr, value))

    /** Null if no complete answer arrives in time. */
    private fun tryReadReg(addr: Int, timeoutMs: Long): Int? {
        t.write(Protocol.encRead(addr))
        val lo = t.read(2, timeoutMs)
        val d = if (lo.size == 1) lo + t.read(1, timeoutMs) else lo
        return if (d.size == 2) (d[0].toInt() and 0xff) or ((d[1].toInt() and 0xff) shl 8) else null
    }

    fun readReg(addr: Int) = tryReadReg(addr, REPLY_TIMEOUT_MS)
        ?: throw LinkException(LinkException.Kind.NO_ANSWER, "register 0x%02x: no answer".format(addr))

    /**
     * Waits until an ISP answers and returns its version. The board needs about
     * 6 s after power-up to load itself from flash and is silent until then.
     * One attempt is longer than the 0.35 s after which the board abandons an
     * unfinished command, so this also recovers from an interrupted frame.
     */
    fun waitForBoard(
        patienceMs: Long = 10_000, attemptMs: Long = 500, onWaiting: () -> Unit = {},
    ): Int {
        val end = System.nanoTime() + patienceMs * 1_000_000
        var wrong: Int? = null
        while (true) {
            checkCancelled()
            t.drain()
            val id = tryReadReg(Reg.ID, attemptMs)
            if (id == Protocol.ISP_ID) return readReg(Reg.VERSION)
            if (id != null) wrong = id
            if (System.nanoTime() >= end) break
            onWaiting()
            if (id != null) Thread.sleep(attemptMs)     // leftovers of an old frame: let them pass
        }
        throw wrong?.let { LinkException(LinkException.Kind.WRONG_ID, "ID register reads 0x%04x".format(it)) }
            ?: LinkException(LinkException.Kind.NO_ANSWER, "no answer within $patienceMs ms")
    }

    class Result(
        val rgb: ByteArray,                             // all frames back to back
        val status: Int,
        val awbGain: Pair<Int, Int>,
        val extraBytes: Int,                            // received although nothing was due
    )

    /**
     * Sends [frame] [repeat] times and returns everything that comes back.
     * [onProgress] gets the number of bytes received so far.
     */
    fun process(
        cfg: IspConfig, frame: ShortArray, repeat: Int = 1, onProgress: (Int) -> Unit = {},
    ): Result {
        require(cfg.width in IspConfig.MIN_SIZE..IspConfig.MAX_WIDTH) { "width ${cfg.width}" }
        require(cfg.height in IspConfig.MIN_SIZE..IspConfig.MAX_HEIGHT) { "height ${cfg.height}" }
        require(frame.size == cfg.pixels) { "frame has ${frame.size} samples" }
        receivedBytes = 0
        checkCancelled()
        t.drain()
        t.write(Protocol.encConfig(cfg))
        writeReg(Reg.RESET, 1)

        // Both directions run at the same time: the board answers while it is
        // being fed and there is no flow control.
        val stream = Protocol.encFrames(frame, cfg.width, repeat)
        val writer = Writer(stream)
        val out = ByteArray(cfg.pixels * 3 * repeat)
        var complete = false
        try {
            readFrames(out, writer, onProgress)
            complete = true
        } finally {
            writer.finish(abandon = !complete)
        }
        writer.error?.let { throw IOException("write failed: ${it.message}", it) }

        // STATUS bit 0 (overflow) is only reported, never trusted: with the
        // 1 Mbaud bitstreams it stayed 0 while bytes were being dropped.
        val status = readReg(Reg.STATUS)
        val gain = Pair(readReg(Reg.AWB_R), readReg(Reg.AWB_B))
        return Result(out, status, gain, t.drain())
    }

    private fun readFrames(out: ByteArray, writer: Writer, onProgress: (Int) -> Unit) {
        var lastData = System.nanoTime()
        while (receivedBytes < out.size) {
            checkCancelled()
            writer.error?.let { throw IOException("write failed: ${it.message}", it) }
            val d = t.read(out.size - receivedBytes, POLL_MS)
            if (d.isNotEmpty()) {
                d.copyInto(out, receivedBytes)
                receivedBytes += d.size
                lastData = System.nanoTime()
                onProgress(receivedBytes)
            } else if (System.nanoTime() - lastData > idleTimeoutMs * 1_000_000) {
                throw LinkException(
                    LinkException.Kind.BYTES_MISSING, "received $receivedBytes of ${out.size} bytes")
            }
        }
    }

    private inner class Writer(private val data: ByteArray) {
        @Volatile var error: IOException? = null
            private set
        @Volatile private var stopped = false
        // The board abandons a frame after a pause of 0.35 s, so this thread must not starve.
        private val worker = thread(name = "isp-write", priority = Thread.MAX_PRIORITY) {
            try {
                var o = 0
                while (o < data.size && !stopped) {
                    val n = minOf(CHUNK, data.size - o)
                    t.write(data, o, n)
                    o += n
                }
            } catch (e: IOException) {
                error = e
            }
        }

        /** Waits for the thread; [abandon] skips what has not been sent yet. */
        fun finish(abandon: Boolean) {
            if (abandon) stopped = true
            worker.join()
        }
    }

    private companion object {
        const val CHUNK = 16384                         // 14 ms at 12 Mbaud
        const val POLL_MS = 100L
        const val REPLY_TIMEOUT_MS = 1000L
    }
}
