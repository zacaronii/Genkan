package app.genkan.ui

import app.genkan.core.ScriptReader
import app.genkan.core.ScriptScreen
import app.genkan.reader.Lines
import app.genkan.reader.ReaderLineEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The backlog line a tap on the game's picture is on, and where in it (made-up text). */
class LineOnScreenTest {
    /** The backlog after [texts] were said, each kept as the reader keeps it, with the ids 1, 2, … */
    private fun backlog(vararg texts: String) =
        texts.mapIndexed { i, text -> ReaderLineEntity(id = i + 1L, gameKey = "game:1", text = Lines.normalise(text), at = i * 1_000L) }

    private val lines = backlog("うん。", "うん。そうだよ", "またね", "うん。いいよ")

    /** The id of the line a tap on [text] at [offset] is on, and the line's text from the tapped character on. */
    private fun tap(lines: List<ReaderLineEntity>, text: String, offset: Int, whole: Boolean = true) =
        lineOnScreen(lines, text, offset, whole)?.let { (line, at) -> line.id to line.text.substring(at) }

    @Test
    fun `a row OCR read is on the newest line holding it`() {
        assertEquals(4L to "ん。いいよ", tap(lines, "うん。", 1, whole = false))
        assertEquals(2L to "だよ", tap(lines, "そうだ", 2, whole = false))
        assertNull(tap(lines, "どうぐ", 0, whole = false))
        // Its rows are never joined.
        assertNull(tap(backlog("古い港の\n町だよ"), "古い港の\n町だよ", 5, whole = false))
    }

    @Test
    fun `a script's text is the line it is, not a newer one it is a part of`() {
        assertEquals(1L to "ん。", tap(lines, "うん。", 1))
        // Interface text has no line of its own: as before.
        assertEquals(2L to "だよ", tap(lines, "そうだ", 2))
        assertNull(tap(lines, "どうぐ", 0))
        // Of several rows as well.
        assertEquals(1L to "町だよ", tap(backlog("古い港の\n町だよ", "古い港の町だよ、きっと"), "古い港の\n町だよ", 5))
    }

    @Test
    fun `a text of several rows is on its line, at the tapped character`() {
        val text = "古い港の\n町だよ\nおいで"
        val said = backlog(text, "またね")
        assertEquals(1L to "古い港の町だよおいで", tap(said, text, 0))
        // The first character of the second row, one after it, and the third row's last.
        assertEquals(1L to "町だよおいで", tap(said, text, 5))
        assertEquals(1L to "だよおいで", tap(said, text, 6))
        assertEquals(1L to "で", tap(said, text, text.lastIndex))
    }

    @Test
    fun `a word split over two rows is whole from its first character on`() {
        val text = "この宝\n物をあげる"
        assertEquals(1L to "宝物をあげる", tap(backlog(text), text, 2))
    }

    @Test
    fun `a character outside the basic plane before or after the break keeps its place`() {
        val text = "𠮷野で\n𠮟られた"
        assertEquals(1L to "𠮟られた", tap(backlog(text), text, text.indexOf("𠮟")))
        assertEquals(1L to "られた", tap(backlog(text), text, text.indexOf("ら")))
        assertEquals(1L to "野で𠮟られた", tap(backlog(text), text, text.indexOf("野")))
    }

    @Test
    fun `spaces go as they do in the line, and a tap on one is on what comes after it`() {
        val text = "　やあ　Mr. Sato\n げんき？　"
        val said = backlog(text)
        assertEquals("やあMr. Satoげんき？", said.single().text)
        assertEquals(1L to "やあMr. Satoげんき？", tap(said, text, 0))
        assertEquals(1L to "Mr. Satoげんき？", tap(said, text, text.indexOf("　M")))
        assertEquals(1L to "Satoげんき？", tap(said, text, text.indexOf(" Sato")))
        assertEquals(1L to "げんき？", tap(said, text, text.indexOf("\n")))
        // After the last character, that one.
        assertEquals(1L to "？", tap(said, text, text.lastIndex))
    }

    @Test
    fun `answers, whose rows aren't one text, are never joined`() {
        assertNull(tap(backlog("いくかい？", "→ はい"), "はい\nいいえ", 3))
    }

    @Test
    fun `a tap on the second row's box lands in the line`() {
        val text = "この宝\n物だよ"
        val cells = listOf(0f to 0f, 16f to 0f, 32f to 0f, null, 0f to 24f, 16f to 24f, 32f to 24f)
            .map { it?.let { (x, y) -> floatArrayOf(x, y, 16f, 16f) } }
        val screen = ScriptScreen.of(listOf(ScriptReader.WindowLayout("w", text, "dialogue", 256f, 224f, cells)), floatArrayOf(0f, 0f, 1f, 1f))
        val hit = screen.hit(8f / 256f, 32f / 224f)!!
        assertEquals(1L to "物だよ", tap(backlog(text), hit.text, hit.offset))
        val word = screen.hit(40f / 256f, 8f / 224f)!!
        assertEquals(1L to "宝物だよ", tap(backlog(text), word.text, word.offset))
    }
}
