package app.genkan.input

import org.junit.Assert.assertEquals
import org.junit.Test

class WrapTest {
    @Test
    fun `inside the list a step is a step, fresh or held`() {
        assertEquals(3, Wrap.step(2, 5, 1, repeatCount = 0))
        assertEquals(1, Wrap.step(2, 5, -1, repeatCount = 4))
    }

    @Test
    fun `a fresh press past an end wraps round to the other end`() {
        assertEquals(0, Wrap.step(4, 5, 1, repeatCount = 0))
        assertEquals(4, Wrap.step(0, 5, -1, repeatCount = 0))
        // A longer step wraps by its remainder.
        assertEquals(1, Wrap.step(3, 5, 3, repeatCount = 0))
    }

    @Test
    fun `a held direction stops at the end`() {
        assertEquals(4, Wrap.step(4, 5, 1, repeatCount = 1))
        assertEquals(0, Wrap.step(0, 5, -1, repeatCount = 7))
        assertEquals(4, Wrap.step(3, 5, 3, repeatCount = 2))
    }

    @Test
    fun `an empty or one-item list stays put`() {
        assertEquals(0, Wrap.step(0, 0, 1, repeatCount = 0))
        assertEquals(0, Wrap.step(0, 1, 1, repeatCount = 0))
        assertEquals(0, Wrap.step(0, 1, -1, repeatCount = 3))
    }

    @Test
    fun `rows that can't be used are skipped, and wrapping finds the first usable one`() {
        val usable = setOf(1, 3)
        assertEquals(3, Wrap.stepUsable(1, 5, 1, repeatCount = 0) { it in usable })
        // From the last usable row, a fresh press wraps past the unusable 4 and 0 to 1.
        assertEquals(1, Wrap.stepUsable(3, 5, 1, repeatCount = 0) { it in usable })
        // Held, it stays.
        assertEquals(3, Wrap.stepUsable(3, 5, 1, repeatCount = 2) { it in usable })
        // Nothing else usable: it stays.
        assertEquals(1, Wrap.stepUsable(1, 5, 1, repeatCount = 0) { it == 1 })
    }
}
