// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import cmoda7.ispcam.core.Downscaler.Region
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RawViewTest {
    private val rotations = listOf(0, 90, 180, 270)

    private fun Pixels.grey(x: Int, y: Int): Int {
        val c = argb[y * width + x]
        assertEquals("not an opaque grey: %08x".format(c), 0xff000000.toInt() or (c and 0xff) * 0x010101, c)
        return c and 0xff
    }

    @Test fun `samples map to grey in a straight line, black level included`() {
        for (white in listOf(255, 1023, 4000, 16383)) {
            val samples = IntArray(64 * 64) { it * (white + 1) / 4096 } + white
            val src = plane(64, 66) { x, y -> samples[minOf(y * 64 + x, samples.size - 1)] }
            val p = RawView.render(src, ScalePlan(0, 0, 1, 64, 66), white, 0)
            for (i in samples.indices) {
                val g = p.grey(i % 64, i / 64)
                assertEquals("white $white, sample ${samples[i]}", samples[i] * 255.0 / white, g.toDouble(), 0.501)
            }
            assertEquals(0, p.grey(0, 0))
            assertEquals(255, p.grey(0, 64))
        }
        // The Pixel 6's black level is not taken away.
        assertEquals(16, RawView.render(plane(4, 4) { _, _ -> 64 }, ScalePlan(0, 0, 1, 4, 4), 1023, 0).grey(0, 0))
    }

    @Test fun `the CFA sites stay separate dots, whatever the factor and orientation`() {
        val colour = intArrayOf(100, 400, 600, 900)             // R, Gr, Gb, B
        for (bayer in 0..3) for (k in listOf(1, 2, 5, 12, 13)) for (rotation in rotations) {
            val w = 8
            val h = 6
            val src = plane(w * k + 2, h * k + 2, bayer, padding = 10) { x, y -> colour[cfaSite(x, y, bayer)] }
            val p = RawView.render(src, ScalePlan(2, 2, k, w, h), 1023, rotation)
            for (y in 0 until h) for (x in 0 until w) {
                val (ux, uy) = turn(x, y, w, h, rotation)
                assertEquals("bayer $bayer k $k rotation $rotation ($x,$y)",
                    Math.round(colour[cfaSite(x, y, bayer)] * 255.0 / 1023).toInt(), p.grey(ux, uy))
            }
        }
    }

    @Test fun `a dot is one sample of its own site and cell`() {
        for (k in 1..13) {
            val w = 6
            val src = plane(w * k + 4, w * k + 4) { x, y -> y * 100 + x }
            val p = RawView.render(src, ScalePlan(4, 2, k, w, w), 25_500, 0)        // 100 rows make one grey level
            val across = RawView.render(plane(w * k + 4, w * k + 4) { x, _ -> x }, ScalePlan(4, 2, k, w, w), 255, 0)
            for (y in 0 until w) for (x in 0 until w) {
                val row = p.grey(x, y)
                val column = across.grey(x, y)
                assertTrue("k $k row $row", row in 2 + y * k until 2 + y * k + k + 1)
                assertTrue("k $k column $column", column in 4 + x * k until 4 + x * k + k)
                assertEquals("k $k", x % 2, column % 2)
            }
        }
    }

    @Test fun `samples above the white level are white`() {
        val p = RawView.render(plane(4, 4) { _, _ -> 0xffff }, ScalePlan(0, 0, 1, 4, 4), 1023, 0)
        assertEquals(255, p.grey(3, 3))
    }

    /** Where a clockwise turn takes (x, y), written down independently of the code under test. */
    private fun turn(x: Int, y: Int, w: Int, h: Int, rotation: Int): Pair<Int, Int> {
        var p = x to y
        var height = h
        var width = w
        repeat(rotation / 90) {
            p = (height - 1 - p.second) to p.first
            width = height.also { height = width }
        }
        return p
    }

    @Test fun `row and pixel strides do not matter`() {
        val rnd = Random(7)
        val px = IntArray(40 * 30) { rnd.nextInt(1024) }
        fun render(stride: Int, padding: Int) = RawView.render(
            plane(40, 30, 2, stride, padding) { x, y -> px[y * 40 + x] }, ScalePlan(2, 0, 3, 12, 10), 1023, 90)
        val tight = render(2, 0)
        assertEquals(10, tight.width)
        assertEquals(12, tight.height)
        for ((stride, padding) in listOf(2 to 6, 2 to 64, 4 to 0, 4 to 10))
            assertTrue("$stride $padding", tight.argb.contentEquals(render(stride, padding).argb))
    }

    @Test fun `the whole sensor fits the view with even sizes`() {
        assertEquals(ScalePlan(12, 2, 13, 312, 236),
            RawView.plan(Region(0, 0, 4080, 3072), 90, 1080, 960))
        val rnd = Random(3)
        repeat(2000) {
            val r = Region(rnd.nextInt(20), rnd.nextInt(20), 1200 + rnd.nextInt(8000), 900 + rnd.nextInt(6000))
            val vw = 300 + rnd.nextInt(1200)
            val vh = 300 + rnd.nextInt(1200)
            val rotation = rotations[it % 4]
            val p = RawView.plan(r, rotation, vw, vh)
            val (w, h) = if (rotation % 180 == 0) p.width to p.height else p.height to p.width
            assertTrue("$r $vw x $vh $p", w * RawView.DOT <= vw && h * RawView.DOT <= vh)
            assertEquals(0, (p.left or p.top or p.width or p.height) and 1)
            // same field of view as the sensor: less than two dots are missing in each direction
            assertTrue("$r $p", r.width - p.width * p.k <= 2 * p.k + 1 && r.height - p.height * p.k <= 2 * p.k + 1)
        }
    }
}
