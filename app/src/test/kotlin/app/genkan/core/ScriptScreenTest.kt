package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A script's layouts (made-up text and cells) as the overlay's boxes. */
class ScriptScreenTest {

    private fun layout(text: String, vararg glyphs: FloatArray?, screen: Int = 0, channel: String = "dialogue") =
        ScriptReader.WindowLayout("w", text, channel, 608f, 480f, glyphs.toList(), screen)

    private fun cell(x: Float, y: Float) = floatArrayOf(x, y, 16f, 24f)

    /** A 4:3 picture on a 16:9 view: bars of an eighth on each side. */
    private val bounds = floatArrayOf(0.125f, 0f, 0.875f, 1f)

    @Test
    fun `cells go onto the game's picture, without the bars`() {
        val screen = ScriptScreen.of(listOf(layout("あい", cell(0f, 0f), cell(16f, 0f))), bounds)
        val line = screen.lines.single()
        assertEquals(0.125f, line.left, 1e-6f)
        assertEquals(0.125f + 32f / 608f * 0.75f, line.right, 1e-6f)
        assertEquals(0f, line.top, 1e-6f)
        assertEquals(24f / 480f, line.bottom, 1e-6f)
        assertEquals(listOf(0, 1), line.ends.map { it.first })
    }

    @Test
    fun `rows break where nothing is drawn and where the pen goes down a line, and a tap reads through the whole text`() {
        // 一行目 / 二行目, with a line break between (no cell) and a second row lower down.
        val screen = ScriptScreen.of(
            listOf(layout("あい\nうえ", cell(0f, 0f), cell(16f, 0f), null, cell(0f, 30f), cell(16f, 30f))),
            floatArrayOf(0f, 0f, 1f, 1f),
        )
        assertEquals(2, screen.lines.size)
        val second = screen.lines[1]
        // Each row keeps the whole text: its characters' offsets are in it.
        assertEquals("あい\nうえ", second.text)
        assertEquals(listOf(3, 4), second.ends.map { it.first })
        val hit = screen.hit(20f / 608f, 40f / 480f)!!
        assertEquals("あい\nうえ", hit.text)
        assertEquals(4, hit.offset)
        // Without a null cell, a row also ends where the pen goes back to the left.
        assertEquals(2, ScriptScreen.of(listOf(layout("あいう", cell(0f, 0f), cell(16f, 0f), cell(0f, 30f))), bounds).lines.size)
    }

    @Test
    fun `a character outside the basic plane takes two offsets, and a DS's lower screen isn't drawn here`() {
        val line = ScriptScreen.of(listOf(layout("𠮷野", cell(0f, 0f), cell(16f, 0f))), bounds).lines.single()
        assertEquals(listOf(0, 2), line.ends.map { it.first })
        assertTrue(ScriptScreen.of(listOf(layout("あ", cell(0f, 0f), screen = 1)), bounds).lines.isEmpty())
    }

    @Test
    fun `a handheld's talk page goes from the script's events to a tap on the player`() {
        // A made-up page as a GBA talk window gives it: a name, then two rows, on the console's 240 by 160,
        // a cell per code point and none for the line breaks; drawn 16 high from y 112.
        val text = "なまえ\nあいうえおかきくけこさし\nすせそたちつて"
        val cells = mutableListOf<String>()
        listOf(3 to (24f to 98f), 12 to (8f to 112f), 7 to (8f to 128f)).forEachIndexed { row, (count, at) ->
            if (row > 0) cells += "null"
            repeat(count) { i -> cells += "[${at.first + 11 * i},${at.second},11,16]" }
        }
        val reader = ScriptReader()
        val events = listOf(
            ScriptEvents.TEXT to """{"seq":7,"frame":1,"channel":"dialogue","speaker":"","text":"${text.replace("\n", "\\n")}","ruby":[],"id":"p1","meta":{},"window":"message"}""",
            ScriptEvents.LAYOUT to """{"window":"message","seq":7,"space":[240,160],"box":[8,98,140,46],"glyphs":[${cells.joinToString(",")}]}""",
        )
        assertTrue(reader.read(events, 0).layoutsChanged)
        // The picture across the whole view, a bar above and below (a 3:2 picture on a 4:3 screen).
        val screen = ScriptScreen.of(reader.layouts, floatArrayOf(0f, 0.0555f, 1f, 0.9445f))
        // As the player gets it.
        val there = app.genkan.ocr.ScreenText.fromJson(screen.toJson())
        assertEquals(3, there.lines.size)
        // A tap on the first row's fifth character (x 8 + 44 + 5, y 120 on the picture).
        val hit = there.hit(57f / 240f, 0.0555f + 120f / 160f * 0.889f)!!
        assertEquals(text, hit.text)
        assertEquals(text.indexOf('お'), hit.offset)
    }
}
