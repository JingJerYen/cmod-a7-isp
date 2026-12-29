// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTest {
    /** The simulated board with something wrong on the way back. */
    private open class Faulty(val sim: SimTransport = SimTransport()) : Transport by sim

    private val shot = Shot(
        TestPattern.mosaic(32, 24, bayer = 1), TestPattern.mosaic(16, 12, bayer = 1), TestPattern.tuning, 0)

    @Test fun `all vectors pass through the simulated board`() {
        for (c in Vectors.cases) {
            val link = IspLink(SimTransport())
            for (f in listOf(c.frames[0], c.frames[0])) {           // a second run starts from a clean state
                val r = link.process(c.config, f.raw)
                assertArrayEquals(c.name, f.rgb, r.rgb)
                assertEquals(c.name, c.frames[0].awbGain, r.awbGain)
                assertEquals(0, r.extraBytes)
            }
        }
    }

    @Test fun `garbage and split commands do not confuse the simulator`() {
        val sim = SimTransport()
        val c = Vectors.cases[0]
        val bytes = byteArrayOf(0, -1) + Protocol.encConfig(c.config) + Protocol.encWrite(Reg.RESET, 1) +
            Protocol.encFrames(c.frames[0].raw, c.width) + Protocol.encRead(Reg.ID)
        for (i in bytes.indices step 7) sim.write(bytes, i, minOf(7, bytes.size - i))
        val got = sim.read(1 shl 20, 0)
        assertArrayEquals(c.frames[0].rgb + byteArrayOf(0x15, 0xa7.toByte()), got)
    }

    @Test fun `a full run is identical to the model, with and without the ISP's white balance`() {
        for (awb in listOf(false, true)) {
            val link = IspLink(SimTransport())
            assertEquals(0x0100, link.waitForBoard())
            val progress = mutableListOf<Int>()
            var totalBytes = 0
            val d = Developer(link).develop(shot, awb, check = true, object : Developer.Listener {
                override fun onProgress(received: Int, total: Int) { progress += received; totalBytes = total }
            })
            assertTrue(d.check!!.identical)
            assertEquals(totalBytes, d.check.compared)
            assertEquals(totalBytes, progress.last())
            assertEquals(progress.sorted(), progress)
            assertArrayEquals(IspModel(d.config).process(shot.mosaic.data), d.rgb)
            if (!awb) assertEquals(TestPattern.tuning.gain, d.config.gain) else assertNotEquals(256, d.config.gain[0])
        }
    }

    @Test fun `the white balance loop has settled after the passes it gets`() {
        val thumb = TestPattern.mosaic(Developer.THUMB_WIDTH, Developer.THUMB_HEIGHT)
        val cfg = Developer.config(thumb, TestPattern.tuning).copy(awbEn = true, gain = listOf(256, 256, 256))
        val model = IspModel(cfg)
        repeat(Developer.AWB_PASSES) { model.process(thumb.data) }
        val reached = model.awbGain
        repeat(40) { model.process(thumb.data) }
        assertEquals(model.awbGain.first.toDouble(), reached.first.toDouble(), 6.0)
        assertEquals(model.awbGain.second.toDouble(), reached.second.toDouble(), 6.0)
    }

    @Test fun `without the switch nothing is checked`() =
        assertNull(Developer(IspLink(SimTransport())).develop(shot, ispAwb = false, check = false).check)

    @Test fun `a wrong byte is found`() {
        val t = object : Faulty() {
            var seen = 0
            override fun read(max: Int, timeoutMs: Long) = sim.read(minOf(max, 100), timeoutMs).also {
                if (seen <= 777 && 777 < seen + it.size) it[777 - seen] = (it[777 - seen] + 1).toByte()
                seen += it.size
            }
        }
        val c = Developer(IspLink(t)).develop(shot, ispAwb = false, check = true).check!!
        assertEquals(1, c.different)
        assertEquals(777, c.firstDifferent)
        assertTrue(!c.identical)
    }

    @Test fun `lost bytes are counted and reported`() {
        val t = object : Faulty() {
            var lost = false
            override fun read(max: Int, timeoutMs: Long): ByteArray {
                val d = sim.read(minOf(max, 100), timeoutMs)
                if (lost || d.size < 100) return d
                lost = true
                return d.copyOf(90)
            }
        }
        val link = IspLink(t, idleTimeoutMs = 200)
        val e = assertThrows(LinkException::class.java) {
            link.process(Developer.config(shot.mosaic, shot.tuning), shot.mosaic.data)
        }
        assertEquals(LinkException.Kind.BYTES_MISSING, e.kind)
        assertEquals(32 * 24 * 3 - 10, link.receivedBytes)
    }

    @Test fun `a board that is still loading is waited for`() {
        val t = object : Faulty() {
            var asked = 0
            override fun write(data: ByteArray, offset: Int, length: Int) {
                if (++asked > 3) sim.write(data, offset, length)
            }
        }
        var waited = 0
        assertEquals(0x0100, IspLink(t).waitForBoard(patienceMs = 5000, attemptMs = 20) { waited++ })
        assertEquals(3, waited)
    }

    @Test fun `silent and foreign devices are reported`() {
        val silent = object : Faulty() {
            override fun write(data: ByteArray, offset: Int, length: Int) {}
        }
        val e = assertThrows(LinkException::class.java) { IspLink(silent).waitForBoard(100, 20) }
        assertEquals(LinkException.Kind.NO_ANSWER, e.kind)
        val foreign = object : Faulty() {
            override fun read(max: Int, timeoutMs: Long) = byteArrayOf(1, 2)
        }
        val f = assertThrows(LinkException::class.java) { IspLink(foreign).waitForBoard(100, 20) }
        assertEquals(LinkException.Kind.WRONG_ID, f.kind)
    }

    @Test fun `a cable pulled during the transfer ends the run`() {
        val t = object : Faulty() {
            var written = 0
            override fun write(data: ByteArray, offset: Int, length: Int) {
                written += length
                if (written > 1500) throw IOException("detached")
                sim.write(data, offset, length)
            }
        }
        val e = assertThrows(IOException::class.java) {
            IspLink(t).process(Developer.config(shot.mosaic, shot.tuning), shot.mosaic.data)
        }
        assertTrue(e.message!!, "detached" in e.message!!)
    }

    @Test fun `a run can be cancelled`() {
        val t = object : Faulty() {
            override fun read(max: Int, timeoutMs: Long): ByteArray {
                Thread.sleep(5)
                return ByteArray(0)
            }
        }
        val link = IspLink(t)
        Thread { Thread.sleep(100); link.cancel() }.start()
        assertThrows(CancellationException::class.java) {
            link.process(Developer.config(shot.mosaic, shot.tuning), shot.mosaic.data)
        }
    }

    @Test fun `queue keeps order, reports errors last and times out`() {
        val q = ByteQueue()
        assertEquals(0, q.read(4, 20).size)
        q.push(byteArrayOf(1, 2, 3))
        q.push(byteArrayOf(4, 5))
        q.fail(IOException("gone"))
        assertArrayEquals(byteArrayOf(1, 2), q.read(2, 0))
        assertArrayEquals(byteArrayOf(3, 4, 5), q.read(9, 0))
        assertThrows(IOException::class.java) { q.read(1, 0) }
    }
}
