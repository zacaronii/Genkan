package app.genkan.core

import app.genkan.home.ScreenMode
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
    fun `a split core's frame is split only over two displays`() {
        assertTrue(melonds.splitScreens)
        assertTrue(SplitPicture.split(melonds, ScreenMode.DUAL))
        assertFalse(SplitPicture.split(melonds, ScreenMode.SINGLE))
        assertFalse(SplitPicture.split(melonds.onOneScreen(), ScreenMode.DUAL))
    }
}
