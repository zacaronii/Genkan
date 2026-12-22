package app.genkan.core

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupWarmTest {
    @Test
    fun `the page is made ahead only where words go to the popup`() {
        assertTrue(PopupWarm.wanted(hasPopup = true, readerHere = true, splitScreens = false))
        assertTrue(PopupWarm.wanted(hasPopup = true, readerHere = false, splitScreens = true))
        // Two screens, a game drawn whole on the top one: its words go to the reader below.
        assertFalse(PopupWarm.wanted(hasPopup = true, readerHere = false, splitScreens = false))
        assertFalse(PopupWarm.wanted(hasPopup = false, readerHere = true, splitScreens = false))
    }

    @Test
    fun `the idle page goes when memory runs low or the game leaves the screen, not while memory is fine`() {
        assertFalse(PopupWarm.drops(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertTrue(PopupWarm.drops(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(PopupWarm.drops(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(PopupWarm.drops(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertTrue(PopupWarm.drops(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
    }

    @Test
    fun `it waits past the start's own work`() {
        assertTrue(PopupWarm.AFTER_FIRST_FRAME_MS >= 2_000L)
    }
}
