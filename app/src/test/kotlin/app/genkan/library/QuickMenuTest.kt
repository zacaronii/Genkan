package app.genkan.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QuickMenuTest {
    private fun game(id: Long) = GameEntity(id, 2, "psx", "Game $id", "game $id", null, 0, null, false)
    private val shelf = (1L..6L).map(::game)

    @Test
    fun `the menu offers only what can be done now`() {
        assertEquals(
            QuickMenu.Item.entries - QuickMenu.Item.SYNC - QuickMenu.Item.LINES,
            QuickMenu.items(games = 6, installed = 2, hasRecent = true, hasFavourites = true, hasPlayed = true, focusedInstalled = true),
        )
        assertEquals(
            listOf(QuickMenu.Item.RANDOM, QuickMenu.Item.RECENT),
            QuickMenu.items(games = 6, installed = 0, hasRecent = true, hasFavourites = false, hasPlayed = false, focusedInstalled = false),
        )
        // One game: nothing random to pick.
        assertEquals(emptyList<QuickMenu.Item>(), QuickMenu.items(games = 1, installed = 0, hasRecent = false, hasFavourites = false, hasPlayed = false, focusedInstalled = false))
        // One game on this device, even among more: no roll among those either.
        assertEquals(
            listOf(QuickMenu.Item.RANDOM, QuickMenu.Item.DELETE),
            QuickMenu.items(games = 6, installed = 1, hasRecent = false, hasFavourites = false, hasPlayed = false, focusedInstalled = true),
        )
        assertEquals(
            listOf(QuickMenu.Item.DELETE),
            QuickMenu.items(games = 1, installed = 1, hasRecent = false, hasFavourites = false, hasPlayed = false, focusedInstalled = true),
        )
    }

    @Test
    fun `on one screen the menu ends with a sync, so it opens even with nothing else to offer`() {
        assertEquals(
            QuickMenu.Item.entries,
            QuickMenu.items(games = 6, installed = 2, hasRecent = true, hasFavourites = true, hasPlayed = true, focusedInstalled = true, sync = true, lines = true),
        )
        assertEquals(
            listOf(QuickMenu.Item.SYNC),
            QuickMenu.items(games = 1, installed = 0, hasRecent = false, hasFavourites = false, hasPlayed = false, focusedInstalled = false, sync = true),
        )
    }

    @Test
    fun `on one screen the focused game's lines come after most played, before deleting`() {
        assertEquals(
            listOf(QuickMenu.Item.MOST_PLAYED, QuickMenu.Item.LINES, QuickMenu.Item.DELETE, QuickMenu.Item.SYNC),
            QuickMenu.items(games = 1, installed = 1, hasRecent = false, hasFavourites = false, hasPlayed = true, focusedInstalled = true, sync = true, lines = true),
        )
        assertEquals("Lines", QuickMenu.Item.LINES.label)
    }

    @Test
    fun `a roll never lands where the focus already is, when there is anywhere else`() {
        repeat(50) { seed ->
            val pick = QuickMenu.roll(shelf, current = 2, random = Random(seed))!!
            assertNotEquals(2, pick)
            assertTrue(pick in shelf.indices)
        }
        // The only game there is: that one.
        assertEquals(0, QuickMenu.roll(listOf(game(9)), current = 0))
    }

    @Test
    fun `on this device rolls only among the downloaded`() {
        repeat(20) { seed ->
            val pick = QuickMenu.roll(shelf, current = 0, allowed = setOf(3L, 5L), random = Random(seed))!!
            assertTrue(shelf[pick].id in setOf(3L, 5L))
        }
        assertNull(QuickMenu.roll(shelf, current = 0, allowed = emptySet()))
        assertNull(QuickMenu.roll(emptyList(), current = 0))
    }

    @Test
    fun `a jump to a game on another console lands on it once its list is in`() {
        val memory = FocusMemory()
        memory.remember(7, 5)
        assertEquals(4, memory.place(7, shelf, 0))
    }
}
