package app.genkan.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitPictureTest {
    private val melonds = CoreCatalog.byId("melonds")!!

    @Test
    fun `a DS's whole frame reaches below the upper screen drawn here`() {
        val shown = floatArrayOf(0.1f, 0.2f, 0.9f, 0.8f)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.9f, 1.4f), SplitPicture.whole(shown, lowerOnTop = false), 1e-6f)
    }

    @Test
    fun `where the lower screen is drawn first, the whole frame reaches above`() {
        val shown = floatArrayOf(0f, 0.25f, 1f, 0.75f)
        assertArrayEquals(floatArrayOf(0f, -0.25f, 1f, 0.75f), SplitPicture.whole(shown, lowerOnTop = true), 1e-6f)
    }

    @Test
    fun `the upper screen's part of the whole frame is the part shown on its display, whichever is drawn first`() {
        val shown = floatArrayOf(0.1f, 0.2f, 0.9f, 0.8f)
        for (lowerOnTop in listOf(false, true)) {
            assertArrayEquals(shown, SplitPicture.upper(SplitPicture.whole(shown, lowerOnTop), lowerOnTop), 1e-6f)
        }
    }

    @Test
    fun `the launcher takes the split from the player, settled for the play`() {
        assertTrue(melonds.asPlayed(split = true).splitScreens)
        assertFalse(melonds.asPlayed(split = false).splitScreens)
        // Drawn whole, it still has two screens; a core with one has not, whatever is said.
        assertTrue(melonds.asPlayed(split = false).twoScreens)
        assertFalse(CoreCatalog.byId("snes9x")!!.asPlayed(split = false).twoScreens)
    }
}
