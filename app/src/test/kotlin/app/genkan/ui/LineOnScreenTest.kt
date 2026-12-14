package app.genkan.ui

import app.genkan.reader.ReaderLineEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The backlog line a tap on the game's picture is on (made-up text). */
class LineOnScreenTest {
    private val lines = listOf("うん。", "うん。そうだよ", "またね", "うん。いいよ")
        .mapIndexed { i, text -> ReaderLineEntity(id = i + 1L, gameKey = "game:1", text = text, at = i * 1_000L) }

    @Test
    fun `a row OCR read is on the newest line holding it`() {
        assertEquals(4L, lineOnScreen(lines, "うん。", whole = false)?.id)
        assertEquals(2L, lineOnScreen(lines, "そうだ", whole = false)?.id)
        assertNull(lineOnScreen(lines, "どうぐ", whole = false))
    }

    @Test
    fun `a script's text is the line it is, not a newer one it is a part of`() {
        assertEquals(1L, lineOnScreen(lines, "うん。", whole = true)?.id)
        // Interface text has no line of its own: as before.
        assertEquals(2L, lineOnScreen(lines, "そうだ", whole = true)?.id)
        assertNull(lineOnScreen(lines, "どうぐ", whole = true))
    }
}
