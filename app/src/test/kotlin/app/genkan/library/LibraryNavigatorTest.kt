package app.genkan.library

import app.genkan.input.PadKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The grid: the D-pad moves over the covers in two dimensions; L1 and R1 change console. */
class LibraryNavigatorTest {
    private fun move(focus: LibraryFocus, key: PadKey, games: Int = 10, repeat: Int = 0) =
        LibraryNavigator.onKey(focus, key, platformCount = 4, gameCount = games, columns = 4, view = LibraryView.GRID, repeatCount = repeat)

    @Test
    fun `the D-pad moves over the grid`() {
        val at = LibraryFocus(platformIndex = 1, gameIndex = 5)
        assertEquals(at.copy(gameIndex = 6), move(at, PadKey.RIGHT))
        assertEquals(at.copy(gameIndex = 4), move(at, PadKey.LEFT))
        assertEquals(at.copy(gameIndex = 1), move(at, PadKey.UP))
        assertEquals(at.copy(gameIndex = 9), move(at, PadKey.DOWN))
    }

    @Test
    fun `the grid's edges hold`() {
        val firstColumn = LibraryFocus(platformIndex = 1, gameIndex = 4)
        assertEquals(firstColumn, move(firstColumn, PadKey.LEFT))
        val topRow = LibraryFocus(platformIndex = 1, gameIndex = 2)
        assertEquals(topRow, move(topRow, PadKey.UP))
        val lastRow = LibraryFocus(platformIndex = 1, gameIndex = 9)
        assertEquals(lastRow, move(lastRow, PadKey.DOWN))
        // Down onto a shorter row lands on its last game.
        assertEquals(9, move(LibraryFocus(platformIndex = 1, gameIndex = 7), PadKey.DOWN)!!.gameIndex)
    }

    @Test
    fun `L1 and R1 change console, wrapping on a fresh press`() {
        val at = LibraryFocus(platformIndex = 1, gameIndex = 5)
        assertEquals(LibraryFocus(platformIndex = 2), move(at, PadKey.R1))
        assertEquals(LibraryFocus(platformIndex = 0), move(at, PadKey.L1))
        assertEquals(LibraryFocus(platformIndex = 3), move(LibraryFocus(platformIndex = 0), PadKey.L1))
        assertEquals(LibraryFocus(platformIndex = 0, gameIndex = 2), move(LibraryFocus(platformIndex = 0, gameIndex = 2), PadKey.L1, repeat = 1))
    }

    @Test
    fun `keys the grid doesn't move on are left alone`() {
        for (key in listOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y, PadKey.SELECT, PadKey.START)) {
            assertNull(key.name, move(LibraryFocus(), key))
        }
    }
}
