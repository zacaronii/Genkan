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

    /** A cell on a DS, in [width] by [height]. */
    private fun onDs(width: Float, height: Float, x: Float, y: Float) =
        ScriptReader.WindowLayout("w", "あ", "dialogue", width, height, listOf(floatArrayOf(x, y, 13f, 14f)), 0)

    private val melonds = CoreCatalog.byId("melonds")!!

    @Test
    fun `a DS split over two displays has the same row in the same place, by the screen or by the whole picture`() {
        // The upper screen fills its display's height: the whole frame is twice as tall.
        val whole = SplitPicture.whole(floatArrayOf(0.125f, 0f, 0.875f, 1f), lowerOnTop = false)
        // Yomikata's DS size when a script gives none, 256 by 192 for each screen: a row at 150.
        val byScreen = ScriptScreen.of(listOf(onDs(256f, 192f, 18f, 150f)), whole, melonds).lines.single()
        // What its DS scripts give, reader.picture(): both screens stacked, 256 by 384.
        val byPicture = ScriptScreen.of(listOf(onDs(256f, 384f, 18f, 150f)), whole, melonds).lines.single()
        for (line in listOf(byScreen, byPicture)) {
            assertEquals(150f / 192f, line.top, 1e-6f)
            assertEquals(164f / 192f, line.bottom, 1e-6f)
            assertEquals(0.125f + 18f / 256f * 0.75f, line.left, 1e-6f)
        }
    }

    @Test
    fun `a DS drawn whole on one screen has the row in its upper half, and one on the lower screen in its lower`() {
        val alone = melonds.asPlayed(split = false)
        val picture = floatArrayOf(0.3f, 0f, 0.7f, 1f)
        assertEquals(75f / 192f, ScriptScreen.of(listOf(onDs(256f, 192f, 18f, 150f)), picture, alone).lines.single().top, 1e-6f)
        assertEquals(75f / 192f, ScriptScreen.of(listOf(onDs(256f, 384f, 18f, 150f)), picture, alone).lines.single().top, 1e-6f)
        assertEquals(336f / 384f, ScriptScreen.of(listOf(onDs(256f, 384f, 18f, 336f)), picture, alone).lines.single().top, 1e-6f)
    }

    @Test
    fun `a 3DS's upper screen is the second half of its swapped frame, and the first once whole`() {
        val azahar = CoreCatalog.byId("azahar_libretro")!!
        fun line(core: CoreDef, bounds: FloatArray) = ScriptScreen.of(
            listOf(ScriptReader.WindowLayout("w", "あ", "dialogue", 400f, 240f, listOf(floatArrayOf(40f, 180f, 20f, 20f)), 0)), bounds, core,
        ).lines.single()
        assertEquals(0.75f, line(azahar, SplitPicture.whole(floatArrayOf(0f, 0f, 1f, 1f), lowerOnTop = true)).top, 1e-6f)
        assertEquals(0.375f, line(azahar.asPlayed(split = false), floatArrayOf(0f, 0f, 1f, 1f)).top, 1e-6f)
    }

    @Test
    fun `a 3DS script's whole picture has the upper screen first, though the split frame has it second`() {
        val azahar = CoreCatalog.byId("azahar_libretro")!!
        // A message window near the upper screen's foot, as a script gives it: two rows from (48, 188),
        // 27 apart, in 17 by 18 cells, on 400 by 480; and a row on the lower screen.
        fun lines(core: CoreDef, bounds: FloatArray) = ScriptScreen.of(
            listOf(188f, 215f, 300f).map { y ->
                ScriptReader.WindowLayout("w", "あ", "dialogue", 400f, 480f, listOf(floatArrayOf(48f, y, 17f, 18f)), 0)
            },
            bounds, core,
        ).lines
        // Split: the upper screen fills its display, bars at its sides.
        val split = lines(azahar, SplitPicture.whole(floatArrayOf(0.1f, 0f, 0.9f, 1f), azahar.lowerOnTop))
        assertEquals(188f / 240f, split[0].top, 1e-6f)
        assertEquals(206f / 240f, split[0].bottom, 1e-6f)
        assertEquals(215f / 240f, split[1].top, 1e-6f)
        assertEquals(0.1f + 48f / 400f * 0.8f, split[0].left, 1e-6f)
        assertTrue("the lower screen's row is off this display", split[2].top >= 1f)
        // Both on one display, drawn upper first.
        val alone = lines(azahar.asPlayed(split = false), floatArrayOf(0.1f, 0f, 0.9f, 1f))
        assertEquals(listOf(188f / 480f, 215f / 480f, 300f / 480f), alone.map { it.top })
    }

    @Test
    fun `a console with one screen has the whole picture, wide as its space is`() {
        val snes = CoreCatalog.byId("snes9x")!!
        assertEquals(112f / 224f, ScriptScreen.of(listOf(onDs(256f, 224f, 0f, 112f)), floatArrayOf(0f, 0f, 1f, 1f), snes).lines.single().top, 1e-6f)
    }
}
