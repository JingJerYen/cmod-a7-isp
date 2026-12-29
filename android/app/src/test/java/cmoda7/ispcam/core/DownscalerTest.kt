// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import cmoda7.ispcam.core.Downscaler.Region
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DownscalerTest {
    /** Like a camera's buffer: padded rows, but no padding behind the last sample. */
    private fun plane(
        w: Int, h: Int, bayer: Int = 0, pixelStride: Int = 2, padding: Int = 0, sample: (Int, Int) -> Int,
    ): RawPlane {
        val rowStride = w * pixelStride + padding
        val b = ByteBuffer.allocateDirect((h - 1) * rowStride + (w - 1) * pixelStride + 2)
        while (b.hasRemaining()) b.put(0xee.toByte())
        b.order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until h) for (x in 0 until w)
            b.putShort(y * rowStride + x * pixelStride, sample(x, y).toShort())
        b.rewind()
        return RawPlane(b, w, h, rowStride, pixelStride, bayer)
    }

    @Test fun `expected Pixel 6 geometry`() {
        val r = Region(0, 0, 4080, 3072)
        assertEquals(ScalePlan(0, 0, 4, 1020, 768), Downscaler.planLargest(r))
        assertEquals(ScalePlan(120, 96, 6, 640, 480), Downscaler.planFor(r, 640, 480))
        assertEquals(ScalePlan(120, 96, 12, 320, 240), Downscaler.planFor(r, 320, 240))
        assertEquals(ScalePlan(0, 6, 51, 80, 60), Downscaler.planFor(r, 80, 60))
    }

    @Test fun `plans stay inside the region, even and within the ISP's limits`() {
        val rnd = Random(4)
        repeat(3000) {
            val r = Region(rnd.nextInt(40), rnd.nextInt(40), 100 + rnd.nextInt(9000), 100 + rnd.nextInt(9000))
            for (p in listOf(Downscaler.planLargest(r), Downscaler.planFor(r, 640, 480), Downscaler.planFor(r, 80, 60))) {
                assertEquals("$r $p", 0, (p.left or p.top or p.width or p.height) and 1)
                assert(p.width in 4..1024 && p.height in 4..4095) { "$r $p" }
                assert(p.left >= r.left && p.left + p.width * p.k <= r.left + r.width) { "$r $p" }
                assert(p.top >= r.top && p.top + p.height * p.k <= r.top + r.height) { "$r $p" }
            }
        }
    }

    @Test fun `each output pixel is the mean of its own site in its own cell`() {
        val rnd = Random(2)
        val w = 60
        val h = 48
        val px = IntArray(w * h) { rnd.nextInt(1024) }
        for (k in 1..6) for (stride in listOf(2, 4)) {
            val src = plane(w, h, bayer = 2, pixelStride = stride, padding = 6) { x, y -> px[y * w + x] }
            val plan = ScalePlan(left = 2, top = 4, k = k, width = 8, height = 6)
            val m = Downscaler.run(src, plan, 1023)
            assertEquals(2, m.bayer)
            for (y in 0 until 6) for (x in 0 until 8) {
                val own = buildList {
                    for (r in 0 until k) for (c in 0 until k) {
                        val sx = 2 + x * k + c
                        val sy = 4 + y * k + r
                        if (sx % 2 == x % 2 && sy % 2 == y % 2) add(px[sy * w + sx])
                    }
                }
                assertEquals("k=$k ($x,$y)", Math.round(own.average()), m.data[y * 8 + x].toLong())
            }
        }
    }

    @Test fun `the CFA phase survives in all four Bayer orders`() {
        val colour = intArrayOf(100, 200, 300, 400)             // R, Gr, Gb, B
        for (bayer in 0..3) for ((k, w, h) in listOf(
            Triple(1, 40, 30), Triple(2, 20, 18), Triple(3, 14, 12), Triple(4, 10, 8), Triple(5, 8, 6))) {
            val src = plane(48, 40, bayer) { x, y -> colour[cfaSite(x, y, bayer)] }
            val plan = Downscaler.planFor(Region(1, 1, 47, 39), w, h)       // odd origin, as an active array may have
            assertEquals(k, plan.k)
            val m = Downscaler.run(src, plan, 1023)
            for (i in m.data.indices)
                assertEquals("bayer $bayer k $k", colour[cfaSite(i % m.width, i / m.width, bayer)], m.data[i].toInt())
        }
    }

    @Test fun `a region the ISP cannot show is refused`() {
        assertThrows(IllegalArgumentException::class.java) { Downscaler.planLargest(Region(0, 0, 9000, 20)) }
    }

    @Test fun `odd crops and sizes are rejected`() {
        val src = plane(32, 32) { _, _ -> 0 }
        for (p in listOf(
            ScalePlan(1, 0, 2, 8, 8), ScalePlan(0, 3, 2, 8, 8), ScalePlan(0, 0, 2, 7, 8), ScalePlan(0, 0, 2, 8, 9),
            ScalePlan(18, 0, 2, 8, 8),
        )) assertThrows("$p", IllegalArgumentException::class.java) { Downscaler.run(src, p, 1023) }
    }

    @Test fun `other white levels are scaled to 10 bits`() {
        for (white in listOf(255, 1023, 4095, 16383, 65535)) {
            val levels = intArrayOf(0, white / 3, white / 2, white)
            val src = plane(16, 16) { x, y -> levels[cfaSite(x, y, 0)] }
            val m = Downscaler.run(src, ScalePlan(0, 0, 2, 8, 8), white)
            val expected = levels.map { Math.round(it * 1023.0 / white).toShort() }
            assertArrayEquals("white $white", ShortArray(64) { expected[cfaSite(it % 8, it / 8, 0)] }, m.data)
        }
    }
}
