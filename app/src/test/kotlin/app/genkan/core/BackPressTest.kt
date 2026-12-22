package app.genkan.core

import android.view.KeyEvent.ACTION_DOWN
import android.view.KeyEvent.ACTION_UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackPressTest {
    private var asked = 0

    private fun press(closes: Boolean) = BackPress(closedPopup = { false }, closedOnBottom = { asked++; closes }, menuBack = { false })

    @Test
    fun `a first press that closed something takes its repeats and release, then lets go`() {
        val back = press(closes = true)
        assertTrue(back.onKey(ACTION_DOWN, 0, fallback = false))
        assertTrue(back.onKey(ACTION_DOWN, 1, fallback = false))
        assertTrue(back.onKey(ACTION_DOWN, 2, fallback = false))
        assertTrue(back.onKey(ACTION_UP, 0, fallback = false))
        assertEquals(1, asked)
        // The next press asks again.
        assertTrue(back.onKey(ACTION_DOWN, 0, fallback = false))
        assertEquals(2, asked)
    }

    @Test
    fun `a first press with nothing to close passes through, so Back quits`() {
        val back = press(closes = false)
        assertFalse(back.onKey(ACTION_DOWN, 0, fallback = false))
        assertFalse(back.onKey(ACTION_DOWN, 1, fallback = false))
        assertFalse(back.onKey(ACTION_UP, 0, fallback = false))
        assertEquals(1, asked)
    }

    @Test
    fun `a fallback Back never asks the launcher`() {
        val back = press(closes = true)
        assertFalse(back.onKey(ACTION_DOWN, 0, fallback = true))
        assertFalse(back.onKey(ACTION_UP, 0, fallback = true))
        assertEquals(0, asked)
    }

    @Test
    fun `a repeat never asks the launcher`() {
        val back = press(closes = true)
        assertFalse(back.onKey(ACTION_DOWN, 3, fallback = false))
        assertEquals(0, asked)
    }

    @Test
    fun `with the popup open a Back closes it, neither quitting nor asking the launcher, and the next quits`() {
        var open = true
        var quits = 0
        val back = BackPress(closedPopup = { open.also { open = false } }, closedOnBottom = { asked++; false }, menuBack = { false })
        assertTrue(back.onKey(ACTION_DOWN, 0, fallback = false))
        assertTrue(back.onKey(ACTION_UP, 0, fallback = false))
        assertEquals(0, asked)
        assertFalse(open)
        assertFalse(back.onKey(ACTION_DOWN, 0, fallback = false))
        assertEquals(1, asked)
        // The gesture, which brings no key.
        open = true
        back.onBack { quits++ }
        assertFalse(open)
        assertEquals(0, quits)
        back.onBack { quits++ }
        assertEquals(1, quits)
    }

    @Test
    fun `the gesture with the pause menu up goes back in it, and quits only without it`() {
        var pages = 2
        var quits = 0
        val back = BackPress(closedPopup = { false }, closedOnBottom = { false }, menuBack = { (pages > 0).also { if (it) pages-- } })
        repeat(2) { back.onBack { quits++ } }
        assertEquals(0, pages)
        assertEquals(0, quits)
        back.onBack { quits++ }
        assertEquals(1, quits)
    }
}
