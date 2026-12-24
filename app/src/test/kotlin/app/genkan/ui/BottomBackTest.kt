package app.genkan.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomBackTest {
    @Test
    fun `back closes the newest viewer first, then the one under it, then passes`() {
        val closed = mutableListOf<String>()
        val manual: () -> Unit = { closed += "manual" }
        val screenshot: () -> Unit = { closed += "screenshot" }
        BottomBack.add(manual)
        BottomBack.add(screenshot)
        assertTrue(BottomBack.handle())
        BottomBack.remove(screenshot)
        assertTrue(BottomBack.handle())
        BottomBack.remove(manual)
        assertFalse(BottomBack.active)
        assertFalse(BottomBack.handle())
        assertEquals(listOf("screenshot", "manual"), closed)
    }

    @Test
    fun `a held B closes the manual and doesn't leave the page too`() {
        var manualOpen = true
        var left = 0
        // As in composition: the viewer's handler goes with it.
        lateinit var manual: () -> Unit
        manual = { manualOpen = false; BottomBack.remove(manual) }
        BottomBack.add(manual)
        for (repeat in 0..5) BottomBack.onB(repeat) { left++ }
        assertFalse(manualOpen)
        assertEquals("the page stays while the B is held", 0, left)
        BottomBack.onB(0) { left++ }
        assertEquals("pressed again, it leaves", 1, left)
    }
}
