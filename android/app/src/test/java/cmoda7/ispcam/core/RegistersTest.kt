// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RegistersTest {
    @Test fun `black levels are reordered from reading order to R Gr Gb B`() {
        val v = listOf(10.0, 20.0, 30.0, 40.0)
        assertEquals(listOf(10, 20, 30, 40), Registers.blc(v, 0, 1023))         // R Gr / Gb B
        assertEquals(listOf(20, 10, 40, 30), Registers.blc(v, 1, 1023))         // Gr R / B Gb
        assertEquals(listOf(30, 40, 10, 20), Registers.blc(v, 2, 1023))         // Gb B / R Gr
        assertEquals(listOf(40, 30, 20, 10), Registers.blc(v, 3, 1023))         // B Gb / Gr R
    }

    @Test fun `black levels follow the white level`() {
        assertEquals(List(4) { 64 }, Registers.blc(List(4) { 256.0 }, 0, 4095))
        assertEquals(List(4) { 64 }, Registers.blc(List(4) { 64.25 }, 0, 1023))
    }

    @Test fun `dynamic black level wins over the static one`() {
        val c = CaptureColour(0, 1023, dynamicBlack = listOf(63.6f, 64f, 64.4f, 65f), staticBlack = listOf(1, 2, 3, 4))
        assertEquals(listOf(64, 64, 64, 65), Registers.from(c).blc)
        assertEquals("SENSOR_DYNAMIC_BLACK_LEVEL", Registers.from(c).blcSource)
        val s = Registers.from(CaptureColour(0, 1023, staticBlack = listOf(1, 2, 3, 4)))
        assertEquals(listOf(1, 2, 3, 4), s.blc)
        assertEquals("SENSOR_BLACK_LEVEL_PATTERN", s.blcSource)
    }

    @Test fun `gains are relative to the mean of both greens`() {
        val t = Registers.from(CaptureColour(0, 1023, wbGains = listOf(3f, 1.5f, 2.5f, 5f)))
        assertEquals(listOf(384, 256, 640), t.gain)
        val clipped = Registers.from(CaptureColour(0, 1023, wbGains = listOf(20f, 1f, 1f, 1f)))
        assertEquals(4095, clipped.gain[0])
    }

    @Test fun `gains fall back to the neutral point, then to one`() {
        val neutral = listOf(0.5f, 1f, 0.625f)
        val t = Registers.from(CaptureColour(0, 1023, neutralPoint = neutral))
        assertEquals(listOf(512, 256, 410), t.gain)
        assertEquals("SENSOR_NEUTRAL_COLOR_POINT", t.gainSource)
        for (bad in listOf(listOf(0f, 0f, 0f, 0f), listOf(1f, Float.NaN, 1f, 1f), listOf(1f)))
            assertEquals(t.gain, Registers.from(CaptureColour(0, 1023, wbGains = bad, neutralPoint = neutral)).gain)
        val none = Registers.from(CaptureColour(0, 1023))
        assertEquals(listOf(256, 256, 256), none.gain)
        assertEquals(IspConfig.IDENTITY_CCM, none.ccm)
        assertEquals(listOf(0, 0, 0, 0), none.blc)
    }

    @Test fun `matrix rows sum to exactly 256 and stay close to the original`() {
        val rnd = Random(1)
        repeat(2000) {
            val m = List(3) {
                val a = rnd.nextFloat() * 3 - 1
                val b = rnd.nextFloat() * 3 - 1
                listOf(a, b, 1 - a - b)
            }.flatten()
            val r = Registers.ccm(m)!!
            r.chunked(3).forEach { assertEquals(256, it.sum()) }
            for (i in m.indices) assertEquals("$m", m[i] * 256.0, r[i].toDouble(), 1.01)
        }
    }

    @Test fun `unusable matrices are refused`() {
        assertNull(Registers.ccm(List(9) { 0f }))
        assertNull(Registers.ccm(List(9) { Float.NaN }))
        assertNull(Registers.ccm(listOf(9f, -8f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)))  // does not fit S3.8
        val t = Registers.from(CaptureColour(0, 1023, transform = List(9) { 0f }))
        assertEquals(IspConfig.IDENTITY_CCM, t.ccm)
    }
}
