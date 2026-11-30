package app.genkan.library

import app.genkan.input.PadKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The shelf: up and down through the consoles, left and right through the games. */
class ShelfNavigationTest {
    private fun move(focus: LibraryFocus, key: PadKey, platforms: Int = 5, games: Int = 12, repeat: Int = 0) =
        LibraryNavigator.onKey(focus, key, platforms, games, columns = 4, view = LibraryView.SHELF, repeatCount = repeat)

    private val onShelf = LibraryFocus(platformIndex = 2, gameIndex = 5)

    @Test
    fun `left and right flip one case at a time`() {
        assertEquals(onShelf.copy(gameIndex = 6), move(onShelf, PadKey.RIGHT))
        assertEquals(onShelf.copy(gameIndex = 4), move(onShelf, PadKey.LEFT))
    }

    @Test
    fun `the ends of the shelf hold, fresh or held`() {
        val first = onShelf.copy(gameIndex = 0)
        assertEquals(first, move(first, PadKey.LEFT))
        val last = onShelf.copy(gameIndex = 11)
        assertEquals(last, move(last, PadKey.RIGHT))
        assertEquals(last, move(last, PadKey.RIGHT, repeat = 3))
    }

    @Test
    fun `holding the D-pad speeds up`() {
        assertEquals(1, ShelfStepper.step(0))
        assertEquals(1, ShelfStepper.step(ShelfStepper.FAST_AFTER - 1))
        assertEquals(2, ShelfStepper.step(ShelfStepper.FAST_AFTER))
        assertEquals(4, ShelfStepper.step(ShelfStepper.FASTER_AFTER))
        assertEquals(7, move(onShelf, PadKey.RIGHT, repeat = ShelfStepper.FAST_AFTER)!!.gameIndex)
        assertEquals(9, move(onShelf, PadKey.RIGHT, repeat = ShelfStepper.FASTER_AFTER)!!.gameIndex)
    }

    @Test
    fun `up and down change console straight from the games, landing on its first game`() {
        assertEquals(LibraryFocus(platformIndex = 3, gameIndex = 0), move(onShelf, PadKey.DOWN))
        assertEquals(LibraryFocus(platformIndex = 1, gameIndex = 0), move(onShelf, PadKey.UP))
    }

    @Test
    fun `the console list wraps on a fresh press and stops when held`() {
        val top = LibraryFocus(platformIndex = 0, gameIndex = 3)
        assertEquals(LibraryFocus(platformIndex = 4), move(top, PadKey.UP))
        assertSame(top, move(top, PadKey.UP, repeat = 2))
        val bottom = LibraryFocus(platformIndex = 4, gameIndex = 3)
        assertEquals(LibraryFocus(platformIndex = 0), move(bottom, PadKey.DOWN))
        assertSame(bottom, move(bottom, PadKey.DOWN, repeat = 1))
    }

    @Test
    fun `two quick presses move two consoles`() {
        val once = move(onShelf, PadKey.DOWN)!!
        assertEquals(4, move(once, PadKey.DOWN)!!.platformIndex)
    }

    @Test
    fun `L1 and R1 jump ten games, held at the ends`() {
        assertEquals(onShelf.copy(gameIndex = 11), move(onShelf, PadKey.R1))
        assertEquals(onShelf.copy(gameIndex = 0), move(onShelf, PadKey.L1))
        assertEquals(15, move(onShelf, PadKey.R1, games = 40)!!.gameIndex)
    }

    @Test
    fun `an empty console still changes console and holds left and right`() {
        val empty = LibraryFocus(platformIndex = 2, gameIndex = 0)
        assertEquals(empty, move(empty, PadKey.RIGHT, games = 0))
        assertEquals(3, move(empty, PadKey.DOWN, games = 0)!!.platformIndex)
    }

    @Test
    fun `with one console up and down stay put`() {
        val only = LibraryFocus(platformIndex = 0, gameIndex = 2)
        assertSame(only, move(only, PadKey.DOWN, platforms = 1))
        assertSame(only, move(only, PadKey.DOWN, platforms = 0))
    }

    @Test
    fun `keys the shelf doesn't use are left alone`() {
        for (key in listOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y, PadKey.L2, PadKey.R2, PadKey.START, PadKey.SELECT, PadKey.L3, PadKey.R3)) {
            assertNull(key.name, move(onShelf, key))
        }
    }
}
