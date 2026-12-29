// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProtocolTest {
    @Test fun `register writes equal those of the host tool`() {
        for (c in Vectors.cases)
            assertArrayEquals(c.name, Vectors.hex(c.fields.getValue("config")), Protocol.encConfig(c.config))
    }

    @Test fun `frame command equals that of the host tool`() {
        val c = Vectors.stream
        assertArrayEquals(
            Vectors.hex(c.fields.getValue("stream")), Protocol.encFrames(c.frames[0].raw, c.width, repeat = 2))
    }

    @Test fun `the 24-bit pixel count is not exceeded`() {
        assertThrows(IllegalArgumentException::class.java) {
            Protocol.encFrames(ShortArray(1 shl 20), 1024, repeat = 16)
        }
    }

    @Test fun `estimates agree with the time measured on a board`() {
        assertEquals(10.2, Protocol.transferSeconds(640, 480), 0.1)     // about 10 s with two stop bits
        assertEquals(26.0, Protocol.transferSeconds(1020, 768), 0.1)
    }
}
