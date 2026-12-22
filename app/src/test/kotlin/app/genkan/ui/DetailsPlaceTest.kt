package app.genkan.ui

import app.genkan.home.ScreenMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsPlaceTest {
    @Test
    fun `the details are a page of their own only without a second screen`() {
        assertTrue(DetailsPlace.onPage(ScreenMode.SINGLE))
        assertFalse(DetailsPlace.onPage(ScreenMode.DUAL))
    }
}
