package app.genkan.library

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusMemoryTest {
    private fun game(id: Long) = GameEntity(id, 2, "psx", "Game $id", "game $id", null, 0, null, false)
    private val list = (1L..6L).map(::game)

    @Test
    fun `coming back to a console lands on the game it was last on`() {
        val memory = FocusMemory()
        memory.note(2, list, 4)
        memory.note(3, (10L..12L).map(::game), 1)
        assertEquals(4, memory.place(2, list, 0))
        assertEquals(1, memory.place(3, (10L..12L).map(::game), 0))
        // A console never visited: where the focus is, held within its list.
        assertEquals(0, memory.place(7, list, 0))
        assertEquals(5, memory.place(7, list, 9))
    }

    @Test
    fun `the focus follows its game when the list changes under it`() {
        val memory = FocusMemory()
        memory.note(2, list, 3) // game 4
        // A sync adds two games before it; a sort reverses the list.
        assertEquals(5, memory.place(2, listOf(game(20), game(21)) + list, 3))
        assertEquals(2, memory.place(2, list.reversed(), 3))
    }

    @Test
    fun `when its game has gone the focus stays near its place`() {
        val memory = FocusMemory()
        memory.note(2, list, 3)
        val filtered = list.filter { it.id != 4L }
        assertEquals(3, memory.place(2, filtered, 3))
        assertEquals(1, memory.place(2, list.take(2).filter { it.id != 4L }, 3))
        assertEquals(0, memory.place(2, emptyList(), 3))
    }
}
