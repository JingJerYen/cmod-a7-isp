// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import org.junit.Assert.assertEquals
import org.junit.Test

class UprightTest {
    /** 3 x 2 picture: A B C / D E F, one letter per pixel. */
    private val rgb = "ABCDEF".flatMap { listOf(it.code.toByte(), 1, 0xfe.toByte()) }.toByteArray()

    private fun turned(rotation: Int): String {
        val p = upright(rgb, 3, 2, rotation)
        p.argb.forEach { assertEquals(0xff0001fe.toInt(), it and 0xff00ffff.toInt()) }
        return p.argb.map { (it shr 16 and 0xff).toChar() }.chunked(p.width).joinToString("/") { it.joinToString("") }
    }

    @Test fun `pictures are turned clockwise`() {
        assertEquals("ABC/DEF", turned(0))
        assertEquals("DA/EB/FC", turned(90))
        assertEquals("FED/CBA", turned(180))
        assertEquals("CF/BE/AD", turned(270))
    }
}
