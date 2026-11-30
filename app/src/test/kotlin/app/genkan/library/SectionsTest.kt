package app.genkan.library

import org.junit.Assert.assertEquals
import org.junit.Test

class SectionsTest {
    @Test
    fun `a title's section is its letter, its kana row, kanji or the rest`() {
        assertEquals("C", Sections.of("chrono trigger"))
        assertEquals("Z", Sections.of("Zero Escape"))
        // Kana by row, katakana and hiragana alike, voiced or not.
        assertEquals("さ", Sections.of("サンプル"))
        assertEquals("さ", Sections.of("しずか"))
        assertEquals("た", Sections.of("ダンジョン"))
        assertEquals("た", Sections.of("とけい"))
        assertEquals("か", Sections.of("グラフ"))
        assertEquals("わ", Sections.of("をかし"))
        assertEquals(Sections.KANJI, Sections.of("英雄"))
        assertEquals(Sections.OTHER, Sections.of("428 something"))
        assertEquals(Sections.OTHER, Sections.of(""))
    }

    private val shelf = listOf("4 made-up", "alpha", "apex", "beta", "bravo", "charlie", "サンプル", "しずか", "とけい", "英雄")

    @Test
    fun `R2 goes to the next section's first game`() {
        assertEquals(1, Sections.jump(shelf, 0, forward = true))
        assertEquals(3, Sections.jump(shelf, 1, forward = true))
        assertEquals(3, Sections.jump(shelf, 2, forward = true))
        assertEquals(6, Sections.jump(shelf, 5, forward = true))
        assertEquals(8, Sections.jump(shelf, 6, forward = true))
        // The last section: it stays.
        assertEquals(9, Sections.jump(shelf, 9, forward = true))
    }

    @Test
    fun `L2 goes to this section's start, or the one before when already there`() {
        assertEquals(3, Sections.jump(shelf, 4, forward = false))
        assertEquals(1, Sections.jump(shelf, 3, forward = false))
        assertEquals(0, Sections.jump(shelf, 1, forward = false))
        assertEquals(6, Sections.jump(shelf, 7, forward = false))
        assertEquals(0, Sections.jump(shelf, 0, forward = false))
    }

    @Test
    fun `an empty or one-section shelf stays put`() {
        assertEquals(0, Sections.jump(emptyList(), 3, forward = true))
        assertEquals(2, Sections.jump(listOf("a", "ab", "abc"), 2, forward = true))
        assertEquals(0, Sections.jump(listOf("a", "ab", "abc"), 2, forward = false))
    }
}
