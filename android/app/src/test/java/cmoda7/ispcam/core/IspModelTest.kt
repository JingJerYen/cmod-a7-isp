// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class IspModelTest {
    @Test fun `gamma table equals the Python model's`() = assertArrayEquals(Vectors.lut, srgbLut())

    @Test fun `every vector of the Python model is reproduced exactly`() {
        assertEquals((0..3).toSet(), Vectors.cases.map { it.config.bayer }.toSet())
        for (c in Vectors.cases) {
            val model = IspModel(c.config)
            c.frames.forEachIndexed { i, f ->
                assertArrayEquals("${c.name}, frame $i", f.rgb, model.process(f.raw))
                assertEquals("${c.name}, sums $i", f.sums, model.sums.toList())
                assertEquals("${c.name}, gains $i", f.awbGain, model.awbGain)
            }
        }
    }
}
