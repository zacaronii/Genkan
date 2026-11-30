package app.genkan.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StickTurnTest {
    @Test
    fun `a resting or drifting stick never turns the box`() {
        val turn = StickTurn()
        for (x in listOf(0f, 0.1f, -0.2f, 0.5f, -0.7f, 0.74f)) assertFalse("$x", turn.onAxis(x))
    }

    @Test
    fun `a push past three quarters turns once, either way`() {
        val turn = StickTurn()
        assertTrue(turn.onAxis(0.9f))
        // Held there, or wobbling past the line, it doesn't turn again.
        assertFalse(turn.onAxis(1f))
        assertFalse(turn.onAxis(0.6f))
        assertFalse(turn.onAxis(0.8f))
        // Back near the middle, the next push counts, the other way too.
        assertFalse(turn.onAxis(0.1f))
        assertTrue(turn.onAxis(-0.8f))
    }

    @Test
    fun `it must come back under the rearm line, not just below the push`() {
        val turn = StickTurn()
        assertTrue(turn.onAxis(0.8f))
        assertFalse(turn.onAxis(0.4f))
        assertFalse(turn.onAxis(0.8f))
        assertFalse(turn.onAxis(0.29f))
        assertTrue(turn.onAxis(0.8f))
        assertEquals(false, turn.onAxis(Float.NaN))
    }
}
