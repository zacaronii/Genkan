package app.genkan.core

import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PauseMenuTest {
    @get:Rule val folder = TemporaryFolder()

    private val clock: (Long) -> String = { "t$it" }

    @Test
    fun `the main page has Continue first, Quit last, graphics and player rows only where the game has them`() {
        val plain = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(), clock)
        assertEquals(listOf("Continue", "Save a state", "Load a state", "Fast-forward", "Quit"), plain.map { it.label })
        assertEquals("Off", plain[3].detail)
        val full = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(fastForward = true, graphics = "Vulkan", playsWith = "Automatic"), clock)
        assertEquals(listOf("Continue", "Save a state", "Load a state", "Fast-forward", "Graphics", "Plays with", "Quit"), full.map { it.label })
        assertEquals("On", full[3].detail)
        assertEquals("Vulkan · from the next start", full[4].detail)
        assertEquals(PauseMenu.Action.Quit, full.last().action)
    }

    @Test
    fun `the reader's row is there only where the reader opens over the game`() {
        val here = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(readerHere = true), clock)
        assertEquals(listOf("Continue", "Reader", "Save a state", "Load a state", "Fast-forward", "Quit"), here.map { it.label })
        assertEquals(PauseMenu.Action.Reader, here[1].action)
        assertTrue(PauseMenu.closes(PauseMenu.Action.Reader))
        assertNull(PauseMenu.pageAfter(PauseMenu.Page.MAIN, PauseMenu.Action.Reader))
        // With a screen of its own (the Thor's, the Duo's): the rows as they were.
        assertEquals(PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(), clock), PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(readerHere = false), clock))
        assertFalse(PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(), clock).any { it.action == PauseMenu.Action.Reader })
    }

    @Test
    fun `the manual's row is there only where the reader opens over the game, for a game with a manual`() {
        val rows = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(readerHere = true, manual = true), clock)
        assertEquals(listOf("Continue", "Reader", "Manual", "Save a state", "Load a state", "Fast-forward", "Quit"), rows.map { it.label })
        assertEquals(PauseMenu.Action.Manual, rows[2].action)
        assertTrue(PauseMenu.closes(PauseMenu.Action.Manual))
        assertNull(PauseMenu.pageAfter(PauseMenu.Page.MAIN, PauseMenu.Action.Manual))
        // No manual, or a screen of its own for the reader: no row.
        assertFalse(PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(readerHere = true), clock).any { it.action == PauseMenu.Action.Manual })
        assertFalse(PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(manual = true), clock).any { it.action == PauseMenu.Action.Manual })
    }

    @Test
    fun `the reader opens over the game only when it has no screen of its own`() {
        assertTrue(ReaderPlace.onPlayer(app.genkan.home.ScreenMode.SINGLE))
        assertFalse(ReaderPlace.onPlayer(app.genkan.home.ScreenMode.DUAL))
    }

    @Test
    fun `hardcore's row shows only with a session, and its rules turn off loads and fast-forward`() {
        val none = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(), clock)
        assertFalse(none.any { it.label == "Hardcore" })
        val off = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(hardcore = false), clock)
        assertEquals("Off · turning it on restarts the game", off.single { it.label == "Hardcore" }.detail)
        assertTrue(off.single { it.label == "Load a state" }.enabled)
        val on = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(fastForward = true, hardcore = true, hardcoreRules = true), clock)
        assertEquals(PauseMenu.Action.Hardcore, on.single { it.label == "Hardcore" }.action)
        for (label in listOf("Load a state", "Fast-forward")) {
            val row = on.single { it.label == label }
            assertFalse(label, row.enabled)
            assertEquals(PauseMenu.OFF_IN_HARDCORE, row.detail)
        }
        // A save is still allowed in hardcore; Continue and Quit stay.
        assertTrue(on.single { it.label == "Save a state" }.enabled)
        // Moving down from Save skips the load row.
        assertEquals(on.indexOfFirst { it.label == "Hardcore" }, PauseMenu.move(on, on.indexOfFirst { it.label == "Save a state" }, 1))
    }

    @Test
    fun `where the game was left isn't loaded over a newer save that couldn't be copied, but this play's own is`() {
        val saved = mapOf(1 to 1L, SaveStates.RESUME to 9L, SaveStates.RESUME_BEFORE to 8L, SaveStates.RESUME_BEFORE_THAT to 7L)
        fun held(slots: Set<Int>) = PauseMenu.rows(PauseMenu.Page.LOAD, PauseMenu.Info(savedAt = saved, held = slots), clock).filter { it.detail == PauseMenu.NOT_COPIED }
            .onEach { assertFalse(it.enabled) }.map { it.slot }
        assertEquals(emptyList<Int>(), held(emptySet()))
        assertEquals(listOf(SaveStates.RESUME, SaveStates.RESUME_BEFORE, SaveStates.RESUME_BEFORE_THAT), held(SaveStates.before(thisPlay = false)))
        assertEquals(listOf(SaveStates.RESUME_BEFORE, SaveStates.RESUME_BEFORE_THAT), held(SaveStates.before(thisPlay = true)))
    }

    @Test
    fun `saving offers the four slots, each with when it was saved, and never the resume or before-load states`() {
        val rows = PauseMenu.rows(PauseMenu.Page.SAVE, PauseMenu.Info(savedAt = mapOf(2 to 5L, SaveStates.RESUME to 9L, SaveStates.BEFORE_LOAD to 7L)), clock)
        assertEquals((1..SaveStates.SLOTS).map { PauseMenu.Action.Save(it) } + PauseMenu.Action.Back, rows.map { it.action })
        assertEquals("Empty", rows[0].detail)
        assertTrue(rows[1].detail!!.startsWith("Saved t5"))
        assertTrue(rows.all { it.enabled })
    }

    @Test
    fun `loading offers where you left off, the slots, empty ones not pickable, and the state before the last load`() {
        val rows = PauseMenu.rows(PauseMenu.Page.LOAD, PauseMenu.Info(savedAt = mapOf(1 to 3L, SaveStates.RESUME to 9L, SaveStates.BEFORE_LOAD to 7L)), clock)
        assertEquals(
            listOf(SaveStates.RESUME, 1, 2, 3, 4, SaveStates.BEFORE_LOAD).map { PauseMenu.Action.Load(it) } + PauseMenu.Action.Back,
            rows.map { it.action },
        )
        assertEquals(listOf(true, true, false, false, false, true, true), rows.map { it.enabled })
        // Nothing kept yet: only the slots and Back.
        val bare = PauseMenu.rows(PauseMenu.Page.LOAD, PauseMenu.Info(), clock)
        assertEquals(listOf("Slot 1", "Slot 2", "Slot 3", "Slot 4", "Back"), bare.map { it.label })
    }

    @Test
    fun `moving skips rows that can't be picked and stays at either end`() {
        val rows = PauseMenu.rows(PauseMenu.Page.LOAD, PauseMenu.Info(savedAt = mapOf(1 to 3L)), clock)
        // Slot 1, then the empty slots 2-4 are skipped to Back.
        assertEquals(4, PauseMenu.move(rows, 0, +1))
        assertEquals(0, PauseMenu.move(rows, 4, -1))
        assertEquals(0, PauseMenu.move(rows, 0, -1))
        assertEquals(4, PauseMenu.move(rows, 4, +1))
        // A fresh press wraps round, skipping rows that can't be picked; a held one stops (above).
        assertEquals(4, PauseMenu.move(rows, 0, -1, repeatCount = 0))
        assertEquals(0, PauseMenu.move(rows, 4, +1, repeatCount = 0))
    }

    @Test
    fun `pages lead where they say, Back on the main page closes, and only Continue, a load or Quit close`() {
        assertEquals(PauseMenu.Page.SAVE, PauseMenu.pageAfter(PauseMenu.Page.MAIN, PauseMenu.Action.OpenSave))
        assertEquals(PauseMenu.Page.LOAD, PauseMenu.pageAfter(PauseMenu.Page.MAIN, PauseMenu.Action.OpenLoad))
        assertEquals(PauseMenu.Page.MAIN, PauseMenu.pageAfter(PauseMenu.Page.SAVE, PauseMenu.Action.Back))
        assertNull(PauseMenu.pageAfter(PauseMenu.Page.MAIN, PauseMenu.Action.Back))
        assertTrue(PauseMenu.closes(PauseMenu.Action.Continue))
        assertTrue(PauseMenu.closes(PauseMenu.Action.Load(1)))
        assertTrue(PauseMenu.closes(PauseMenu.Action.Quit))
        assertFalse(PauseMenu.closes(PauseMenu.Action.Save(1)))
        assertFalse(PauseMenu.closes(PauseMenu.Action.FastForward))
    }

    @Test
    fun `a slot's picture sits beside its state, written whole, and touches no state`() {
        val states = SaveStates(File(folder.root, "states"), "core")
        states.write(1, byteArrayOf(1))
        val state = states.file(1).readBytes()
        states.writePicture(1, byteArrayOf(9, 9))
        assertEquals("slot1.png", states.picture(1).name)
        assertEquals("resume.png", states.picture(SaveStates.RESUME).name)
        assertArrayEquals(byteArrayOf(9, 9), states.picture(1).readBytes())
        assertArrayEquals(state, states.file(1).readBytes())
        assertFalse(File(states.picture(1).path + ".part").exists())
    }

    @Test
    fun `Select + L2 opens the menu, and L2 alone stays the game's`() {
        val chords = PadChords()
        chords.key(KeyEvent.KEYCODE_BUTTON_SELECT, true)
        assertEquals(PadChords.Shortcut.MENU, chords.key(KeyEvent.KEYCODE_BUTTON_L2, true).started)
        val plain = PadChords()
        assertFalse(plain.key(KeyEvent.KEYCODE_BUTTON_L2, true).consume)
    }
}
