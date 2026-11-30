package app.genkan.library

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverShapesTest {
    @After
    fun clear() {
        CoverShapes.learned.value = emptyMap()
    }

    @Test
    fun the_median_of_odd_and_even_counts() {
        assertNull(CoverShapes.median(emptyList()))
        assertEquals(0.7f, CoverShapes.median(listOf(0.9f, 0.7f, 0.5f))!!, 0f)
        assertEquals(0.75f, CoverShapes.median(listOf(0.8f, 0.7f, 0.9f, 0.6f))!!, 0.0001f)
    }

    @Test
    fun a_report_is_learned_by_lowercase_slug_and_a_small_change_is_ignored() {
        CoverShapes.report("SNES", 0.72f)
        assertEquals(mapOf("snes" to 0.72f), CoverShapes.learned.value)
        CoverShapes.report("snes", 0.73f)
        assertEquals(0.72f, CoverShapes.learned.value.getValue("snes"), 0f)
        CoverShapes.report("snes", 0.80f)
        assertEquals(0.80f, CoverShapes.learned.value.getValue("snes"), 0f)
        // Nonsense isn't learned.
        CoverShapes.report("gba", Float.NaN)
        CoverShapes.report("gba", 0f)
        assertEquals(setOf("snes"), CoverShapes.learned.value.keys)
    }

    @Test
    fun the_shapes_read_back_as_stored_and_a_bad_line_is_skipped() {
        val shapes = mapOf("snes" to 0.72f, "nes" to 0.7f)
        assertEquals(shapes, CoverShapes.decode(CoverShapes.encode(shapes)))
        assertEquals(mapOf("gba" to 1.5f), CoverShapes.decode("gba=1.5\nbroken\n=1\nnds=-1\nn64=x"))
        assertEquals(emptyMap<String, Float>(), CoverShapes.decode(null))
    }
}
