package app.genkan.ui

import app.genkan.home.DualScreenReducer
import app.genkan.home.DualScreenStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsPlaceTest {
    @Test
    fun `the details follow the second screen as the companion comes, is handed back or goes`() {
        val alone = DualScreenStatus(secondaryDisplayId = 4)
        assertTrue(DetailsPlace.onPage(alone.mode))
        val placed = DualScreenReducer.onLowerPlaced(alone, displayId = 4)
        assertFalse(DetailsPlace.onPage(placed.mode))
        assertTrue(DetailsPlace.onPage(DualScreenReducer.onReleased(placed).mode))
        assertTrue(DetailsPlace.onPage(DualScreenReducer.onLowerGone(placed, displayId = 4).mode))
    }
}
