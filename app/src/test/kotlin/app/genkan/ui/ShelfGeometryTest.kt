package app.genkan.ui

import app.genkan.launch.LocalShelves
import app.genkan.library.GameCase
import app.genkan.library.GameEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfGeometryTest {

    @Test
    fun `the focused case is straight, full size and stepped forward`() {
        assertEquals(0f, ShelfGeometry.offset(0f), 0f)
        assertEquals(0f, ShelfGeometry.rotationY(0f), 0f)
        assertEquals(1f, ShelfGeometry.scale(0f), 0f)
        assertEquals(1f, ShelfGeometry.forward(0f), 0f)
        assertEquals(0f, ShelfGeometry.shade(0f), 0f)
    }

    @Test
    fun `neighbours are smaller, turned toward the middle and mirrored`() {
        assertEquals(ShelfDefaults.NEIGHBOUR_SCALE, ShelfGeometry.scale(1f), 0.0001f)
        assertEquals(ShelfDefaults.NEIGHBOUR_SCALE, ShelfGeometry.scale(-4f), 0.0001f)
        assertEquals(-ShelfGeometry.rotationY(2f), ShelfGeometry.rotationY(-2f), 0f)
        assertEquals(-ShelfGeometry.offset(3f), ShelfGeometry.offset(-3f), 0f)
        assertEquals(0f, ShelfGeometry.forward(1f), 0f)
    }

    @Test
    fun `cases further out stack closer together, and move smoothly mid-flip`() {
        val first = ShelfGeometry.offset(1f)
        val second = ShelfGeometry.offset(2f)
        val third = ShelfGeometry.offset(3f)
        assertEquals(ShelfDefaults.SIDE_OFFSET, first, 0.0001f)
        assertTrue(second - first < first)
        assertEquals(second - first, third - second, 0.0001f)
        // Halfway through a move the case is halfway to its neighbour's place.
        assertEquals(first / 2f, ShelfGeometry.offset(0.5f), 0.0001f)
    }

    @Test
    fun `only a window of cases is drawn, fading at its edges`() {
        assertEquals(0..ShelfDefaults.WINDOW, ShelfGeometry.window(0, 100))
        assertEquals(50 - ShelfDefaults.WINDOW..50 + ShelfDefaults.WINDOW, ShelfGeometry.window(50, 100))
        assertEquals(0..2, ShelfGeometry.window(1, 3))
        assertTrue(ShelfGeometry.window(0, 0).isEmpty())
        assertEquals(1f, ShelfGeometry.alpha(ShelfDefaults.FADE_FROM), 0f)
        assertEquals(0f, ShelfGeometry.alpha(ShelfDefaults.WINDOW.toFloat()), 0f)
    }

    @Test
    fun `while a direction is held, only the near cases are drawn`() {
        val reach = ShelfDefaults.HOLD_REACH
        assertEquals(1f, ShelfGeometry.alpha(-(reach - 2f), reach), 0f)
        assertEquals(0.5f, ShelfGeometry.alpha(reach - 1f, reach), 0.0001f)
        assertEquals(0f, ShelfGeometry.alpha(reach, reach), 0f)
        assertEquals(0f, ShelfGeometry.alpha(-6f, reach), 0f)
        // At rest the same cases are fully drawn.
        assertEquals(1f, ShelfGeometry.alpha(reach - 1f), 0f)
    }

    private fun game(id: Long, slug: String, platformId: Long = 2) =
        GameEntity(id, platformId, slug, "Game $id", "game $id", null, 0, null, false)
    private val jewel = GameCase.specFor("psx").aspect
    private val psp = GameCase.specFor("psp").aspect

    @Test
    fun `on a shelf of several consoles the slots fit the focused case, jewel case first`() {
        val shelf = listOf(game(1, "psx"), game(2, "psp"), game(3, "psx"))
        assertEquals(jewel, ShelfGeometry.slotAspect(shelf, 0), 0f)
        // The narrow PSP case in focus: its gaps are a PSP case's, not the jewel case's.
        assertEquals(psp, ShelfGeometry.slotAspect(shelf, 1), 0f)
    }

    @Test
    fun `on a shelf of several consoles the slots fit the focused case, narrow case first`() {
        val shelf = listOf(game(1, "psp"), game(2, "psx"), game(3, "psp"))
        assertEquals(psp, ShelfGeometry.slotAspect(shelf, 0), 0f)
        // The wide jewel case in focus gets a jewel case's room, so its neighbours don't cover it.
        assertEquals(jewel, ShelfGeometry.slotAspect(shelf, 1), 0f)
    }

    @Test
    fun `a shelf of one console keeps one slot size`() {
        val shelf = (1L..5L).map { game(it, "ps2") }
        val sizes = shelf.indices.map { ShelfGeometry.slotAspect(shelf, it) }.toSet()
        assertEquals(setOf(GameCase.specFor("ps2").aspect), sizes)
        // Apps and PC games are plain square tiles.
        val apps = listOf(game(1, LocalShelves.APPS_SLUG, LocalShelves.APPS_ID))
        assertEquals(1f, ShelfGeometry.slotAspect(apps, 0), 0f)
    }

    private val sfcBox = GameCase.specFor("snes").aspect
    private val tall = 0.72f

    @Test
    fun `tall covers of a console listed with a wide box are spaced as tall once a few have loaded`() {
        val shelf = (1L..12L).map { game(it, "snes") }
        // Nothing loaded yet and nothing learned: the box as listed.
        assertEquals(sfcBox, ShelfGeometry.slotAspect(shelf, 0), 0f)
        // Three covers measured, all tall: the slots are a tall cover's, the median.
        val measured = mapOf(1L to 0.70f, 2L to tall, 3L to 0.74f)
        assertEquals(tall, ShelfGeometry.slotAspect(shelf, 0, measured), 0.0001f)
        // The same size whichever case is in focus.
        assertEquals(setOf(tall), shelf.indices.map { ShelfGeometry.slotAspect(shelf, it, measured) }.toSet())
    }

    @Test
    fun `before enough covers load, the shape learned on an earlier visit is used`() {
        val shelf = (1L..12L).map { game(it, "snes") }
        val learned = mapOf("snes" to tall)
        assertEquals(tall, ShelfGeometry.slotAspect(shelf, 0, learned = learned), 0.0001f)
        // One cover measured: still the learned shape, not one cover's.
        assertEquals(tall, ShelfGeometry.slotAspect(shelf, 0, mapOf(1L to 0.6f), learned), 0.0001f)
        // Enough measured: the covers now, even when they moved from what was learned.
        assertEquals(0.6f, ShelfGeometry.slotAspect(shelf, 0, mapOf(1L to 0.6f, 2L to 0.6f, 3L to 0.6f), learned), 0.0001f)
        // Nothing learned and one cover measured: that cover rather than the listed box.
        assertEquals(0.6f, ShelfGeometry.slotAspect(shelf, 0, mapOf(1L to 0.6f)), 0.0001f)
    }

    @Test
    fun `on a mixed shelf each console's own covers size the focus's slot`() {
        val shelf = listOf(game(1, "snes"), game(2, "ps2"), game(3, "snes"))
        val measured = mapOf(1L to tall, 2L to 0.71f, 3L to tall)
        assertEquals(tall, ShelfGeometry.slotAspect(shelf, 0, measured), 0.0001f)
        assertEquals(0.71f, ShelfGeometry.slotAspect(shelf, 1, measured), 0.0001f)
    }

    @Test
    fun `a plastic case's odd cover is reined in before it counts`() {
        val shelf = (1L..3L).map { game(it, "ps2") }
        // Scans with spine and back, three times wider than a case: held within the tolerance.
        val measured = (1L..3L).associateWith { 2.2f }
        assertEquals(GameCase.specFor("ps2").aspect * GameCase.ASPECT_TOLERANCE, ShelfGeometry.slotAspect(shelf, 0, measured), 0.0001f)
    }

    @Test
    fun `what the shelf learns is each console's median with enough covers`() {
        val shelf = listOf(game(1, "snes"), game(2, "snes"), game(3, "snes"), game(4, "ps2"), game(5, LocalShelves.APPS_SLUG, LocalShelves.APPS_ID))
        val measured = mapOf(1L to 0.70f, 2L to tall, 3L to 0.74f, 4L to 0.71f, 5L to 1f)
        assertEquals(mapOf("snes" to tall), ShelfGeometry.learnable(shelf, measured).mapValues { (_, v) -> Math.round(v * 100) / 100f })
    }

    @Test
    fun `a console of one or two games goes by and learns from every cover it has`() {
        val one = listOf(game(1, "n64"))
        // Its one cover is enough: the slot is that cover's, and the shelf learns it.
        assertEquals(0.73f, ShelfGeometry.slotAspect(one, 0, mapOf(1L to 0.73f), mapOf("n64" to 1.4f)), 0.0001f)
        assertEquals(mapOf("n64" to 0.73f), ShelfGeometry.learnable(one, mapOf(1L to 0.73f)))
        val two = listOf(game(1, "fds"), game(2, "fds"))
        assertEquals(emptyMap<String, Float>(), ShelfGeometry.learnable(two, mapOf(1L to 1f)))
        assertEquals(mapOf("fds" to 1f), ShelfGeometry.learnable(two, mapOf(1L to 1f, 2L to 1f)))
    }

    @Test
    fun `on a shelf of several consoles one game's cover doesn't outweigh what its console learned`() {
        val mixed = listOf(game(1, "n64"), game(2, "ps2"), game(3, "ps2"), game(4, "ps2"))
        val measured = mapOf(1L to 1.3f, 2L to 0.71f, 3L to 0.71f, 4L to 0.71f)
        assertEquals(setOf("ps2"), ShelfGeometry.learnable(mixed, measured).keys)
        assertEquals(0.73f, ShelfGeometry.slotAspect(mixed, 0, measured, mapOf("n64" to 0.73f)), 0.0001f)
    }
}
