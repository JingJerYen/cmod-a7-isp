// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StillFilterTest {
    private inner class Frame(val time: Long) : AutoCloseable {
        var closed = false
        init { held++ }
        override fun close() {
            assertTrue("closed twice", !closed)
            closed = true
            held--
        }
    }

    private var held = 0
    private var still: Frame? = null
    private val filter = StillFilter(Frame::time) { f -> (still == null).also { if (it) still = f } }

    @Test fun `preview frames before the still are dropped`() {
        for (t in 1L..3L) filter.onImage(Frame(t))
        assertEquals(1, held)
        filter.onStarted(10)
        assertEquals(0, held)
        filter.onImage(Frame(4))
        assertEquals(0, held)
        filter.onImage(Frame(10))
        assertEquals(10L, still?.time)
        assertEquals(false, still?.closed)
    }

    @Test fun `the still may arrive before its start is known`() {
        filter.onImage(Frame(9))
        filter.onImage(Frame(10))
        filter.onStarted(10)
        assertEquals(10L, still?.time)
        assertEquals(1, held)
    }

    @Test fun `only one image is taken`() {
        filter.onStarted(10)
        filter.onImage(Frame(10))
        filter.onImage(Frame(11))
        assertEquals(10L, still?.time)
        assertEquals(1, held)
    }

    @Test fun `nothing stays open after giving up`() {
        filter.onImage(Frame(5))
        filter.giveUp()
        filter.onImage(Frame(6))
        assertEquals(null, still)
        assertEquals(0, held)
    }
}
