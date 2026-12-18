package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Test

class PopupPlaceTest {
    private val w = 1280f
    private val h = 960f
    private val margin = 16f

    @Test
    fun `below a line near the top, centred on it`() {
        val p = PopupPlace.of(0.2f, 0.05f, 0.8f, 0.15f, w, h, margin)
        assertEquals(0.15f * h + margin, p.top, 0.01f)
        assertEquals(w * PopupPlace.WIDTH_SHARE, p.width, 0.01f)
        assertEquals(h * PopupPlace.HEIGHT_SHARE, p.height, 0.01f)
        assertEquals(0.5f * w - p.width / 2, p.left, 0.01f)
    }

    @Test
    fun `above a line near the bottom, where it doesn't fit below`() {
        val p = PopupPlace.of(0.1f, 0.75f, 0.9f, 0.9f, w, h, margin)
        assertEquals(0.75f * h - margin - p.height, p.top, 0.01f)
    }

    @Test
    fun `against the bottom when it fits on neither side`() {
        val p = PopupPlace.of(0.1f, 0.4f, 0.9f, 0.6f, w, h, margin)
        assertEquals(h - margin - p.height, p.top, 0.01f)
    }

    @Test
    fun `kept inside the player across`() {
        assertEquals(margin, PopupPlace.of(0f, 0.1f, 0.1f, 0.2f, w, h, margin).left, 0.01f)
        val right = PopupPlace.of(0.9f, 0.1f, 1f, 0.2f, w, h, margin)
        assertEquals(w - margin - right.width, right.left, 0.01f)
    }
}
