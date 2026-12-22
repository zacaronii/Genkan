package app.genkan.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinesPlaceTest {
    @Test
    fun `a game's lines are offered on one screen while no play is open`() {
        assertTrue(LinesPlace.offered(oneScreen = true, keptPlay = false, builtInHeld = false))
    }

    @Test
    fun `never while a play is open, so what's playing stays the live game`() {
        // A game kept going in an emulator app (its Reading page), or held in the built-in player.
        assertFalse(LinesPlace.offered(oneScreen = true, keptPlay = true, builtInHeld = false))
        assertFalse(LinesPlace.offered(oneScreen = true, keptPlay = false, builtInHeld = true))
    }

    @Test
    fun `with two screens the reader has its own, and the Backlog chip goes there`() {
        assertFalse(LinesPlace.offered(oneScreen = false, keptPlay = false, builtInHeld = false))
    }

    @Test
    fun `the page says whose lines they are and has one way back`() {
        assertEquals("Lines: Test Quest", LinesPlace.header("Test Quest"))
        assertEquals(listOf(ButtonHint(PadButton.B, "Back")), LinesPlace.hints)
    }
}
