package app.genkan.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ResumeTest {
    @get:Rule val folder = TemporaryFolder()

    private fun states(core: String = "core") = SaveStates(File(folder.root, "states"), core)

    private fun bytesOf(read: SaveStates.Read) = (read as SaveStates.Read.State).bytes

    @Test
    fun `the resume state is a file of its own, and never touches a slot`() {
        val states = states()
        states.write(1, byteArrayOf(1))
        states.write(SaveStates.BEFORE_LOAD, byteArrayOf(0))
        val slots = (1..SaveStates.SLOTS).map { states.file(it) } + states.file(SaveStates.BEFORE_LOAD)
        assertFalse(states.file(SaveStates.RESUME) in slots)
        val before = slots.filter { it.isFile }.associateWith { it.readBytes() }
        states.write(SaveStates.RESUME, byteArrayOf(9, 9))
        states.write(SaveStates.RESUME, byteArrayOf(8, 8))
        assertArrayEquals(byteArrayOf(8, 8), bytesOf(states.read(SaveStates.RESUME)))
        for ((file, bytes) in before) assertArrayEquals(file.name, bytes, file.readBytes())
        assertArrayEquals(byteArrayOf(1), bytesOf(states.read(1)))
        // The one before is kept, as the one before (three are).
        assertArrayEquals(byteArrayOf(9, 9), bytesOf(states.read(SaveStates.RESUME_BEFORE)))
        assertFalse(File(states.file(SaveStates.RESUME).path + ".bak").exists())
    }

    @Test
    fun `the last three resume states are kept, newest first, the oldest let go`() {
        val states = states()
        (1..5).forEach { states.write(SaveStates.RESUME, byteArrayOf(it.toByte())) }
        assertArrayEquals(byteArrayOf(5), bytesOf(states.read(SaveStates.RESUME)))
        assertArrayEquals(byteArrayOf(4), bytesOf(states.read(SaveStates.RESUME_BEFORE)))
        assertArrayEquals(byteArrayOf(3), bytesOf(states.read(SaveStates.RESUME_BEFORE_THAT)))
        val names = File(folder.root, "states").list()!!.toSet()
        assertEquals(setOf("resume.state.gz", "resume.1.state.gz", "resume.2.state.gz"), names)
    }

    @Test
    fun `a resume state written in place replaces the newest only`() {
        val states = states()
        (1..3).forEach { states.write(SaveStates.RESUME, byteArrayOf(it.toByte())) }
        states.write(SaveStates.RESUME, byteArrayOf(9), rotate = false)
        assertArrayEquals(byteArrayOf(9), bytesOf(states.read(SaveStates.RESUME)))
        assertArrayEquals(byteArrayOf(2), bytesOf(states.read(SaveStates.RESUME_BEFORE)))
        assertArrayEquals(byteArrayOf(1), bytesOf(states.read(SaveStates.RESUME_BEFORE_THAT)))
        assertEquals(setOf("resume.state.gz", "resume.1.state.gz", "resume.2.state.gz"), File(folder.root, "states").list()!!.toSet())
    }

    @Test
    fun `a short play can't push a long one out, and a play rotates once`() {
        val long = Resume.SHORT_PLAY_MS
        val short = Resume.SHORT_PLAY_MS - 1
        // A long play's first state rotates; its later ones (a pause, then the quit) replace its own.
        assertEquals(Resume.Keep.ROTATE, Resume.keepAs(keptThisPlay = false, playedMs = long, continued = false, hasNewest = true))
        assertEquals(Resume.Keep.REPLACE, Resume.keepAs(keptThisPlay = true, playedMs = long * 10, continued = false, hasNewest = true))
        // A short play that continued from the newest carries on from it: in its place.
        assertEquals(Resume.Keep.REPLACE, Resume.keepAs(keptThisPlay = false, playedMs = short, continued = true, hasNewest = true))
        // A short play from the start (Start by mistake) keeps nothing...
        assertEquals(Resume.Keep.SKIP, Resume.keepAs(keptThisPlay = false, playedMs = short, continued = false, hasNewest = true))
        // ...unless there's nothing kept yet.
        assertEquals(Resume.Keep.ROTATE, Resume.keepAs(keptThisPlay = false, playedMs = short, continued = false, hasNewest = false))
        // Before the first frame (no start time yet) counts as short.
        assertEquals(Resume.Keep.SKIP, Resume.keepAs(keptThisPlay = false, playedMs = -5, continued = false, hasNewest = true))
    }

    @Test
    fun `nothing is kept over a resume state that waits for its discs, unless the player chose so`() {
        for (kept in listOf(true, false)) for (played in listOf(0, Resume.SHORT_PLAY_MS * 10)) for (continued in listOf(true, false)) {
            assertEquals(Resume.Keep.SKIP, Resume.keepAs(kept, played, continued, hasNewest = true, waiting = true))
        }
        // Chosen: this play is kept, however short, and once: its later states replace its own.
        for (played in listOf(0, Resume.SHORT_PLAY_MS * 10)) {
            assertEquals(Resume.Keep.ROTATE, Resume.keepAs(keptThisPlay = false, playedMs = played, continued = false, hasNewest = true, waiting = true, chosen = true))
            assertEquals(Resume.Keep.REPLACE, Resume.keepAs(keptThisPlay = true, playedMs = played, continued = false, hasNewest = true, waiting = false, chosen = true))
        }
        for (newer in listOf(null) + NewerSave.entries) {
            val asked = Resume.Question("Dec 13, 12:01 AM", newer, discs = DiscNote(2, 3).missing(1))
            assertEquals("Start is picked first", listOf(Resume.Choice.START, Resume.Choice.START_KEPT), asked.choices)
            asked.choices.forEach { assertNull(asked.next(it)) }
            assertTrue(asked.text, "on disc 2 of 3, and there is 1 disc here" in asked.text)
        }
    }

    @Test
    fun `a resume state kept as a bak before is the one before, once`() {
        val states = states()
        states.write(SaveStates.RESUME, byteArrayOf(1))
        states.file(SaveStates.RESUME).copyTo(File(states.file(SaveStates.RESUME).path + ".bak"))
        states.write(SaveStates.RESUME, byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), bytesOf(states.read(SaveStates.RESUME)))
        assertArrayEquals(byteArrayOf(1), bytesOf(states.read(SaveStates.RESUME_BEFORE)))
        assertFalse(File(states.file(SaveStates.RESUME).path + ".bak").exists())
    }

    @Test
    fun `a resume write that fails leaves all three as they were`() {
        val states = states()
        (1..3).forEach { states.write(SaveStates.RESUME, byteArrayOf(it.toByte())) }
        val parent = states.file(SaveStates.RESUME).parentFile!!
        // Its folder can't be written: the new state can't be, and nothing is moved.
        parent.setWritable(false)
        try {
            states.write(SaveStates.RESUME, byteArrayOf(4))
            fail("the write should fail")
        } catch (e: java.io.IOException) {
            // expected
        } finally {
            parent.setWritable(true)
        }
        assertArrayEquals(byteArrayOf(3), bytesOf(states.read(SaveStates.RESUME)))
        assertArrayEquals(byteArrayOf(2), bytesOf(states.read(SaveStates.RESUME_BEFORE)))
        assertArrayEquals(byteArrayOf(1), bytesOf(states.read(SaveStates.RESUME_BEFORE_THAT)))
    }

    @Test
    fun `the load page offers the resume states kept before the newest`() {
        val rows = PauseMenu.rows(
            PauseMenu.Page.LOAD,
            PauseMenu.Info(savedAt = mapOf(SaveStates.RESUME to 3L, SaveStates.RESUME_BEFORE to 2L, SaveStates.RESUME_BEFORE_THAT to 1L)),
        ) { "t$it" }
        assertEquals(
            listOf("Where you left off", "Where you left off before", "Where you left off before that"),
            rows.take(3).map { it.label },
        )
        assertEquals(PauseMenu.Action.Load(SaveStates.RESUME_BEFORE_THAT), rows[2].action)
    }

    @Test
    fun `a write that fails leaves the resume state before it as it was`() {
        val states = states()
        states.write(SaveStates.RESUME, byteArrayOf(5, 5, 5))
        val good = states.file(SaveStates.RESUME).readBytes()
        // Its .part can't be written (a folder is in the way): the write fails.
        File(states.file(SaveStates.RESUME).path + ".part").mkdirs()
        try {
            states.write(SaveStates.RESUME, byteArrayOf(6))
            fail("the write should fail")
        } catch (e: IOException) {
            // expected
        }
        assertArrayEquals(good, states.file(SaveStates.RESUME).readBytes())
        assertArrayEquals(byteArrayOf(5, 5, 5), bytesOf(states.read(SaveStates.RESUME)))
    }

    @Test
    fun `Continue is offered only for a state this core can load`() {
        val states = states()
        assertNull(Resume.offer(states.read(SaveStates.RESUME)))
        states.write(SaveStates.RESUME, byteArrayOf(1, 2))
        assertEquals(states.file(SaveStates.RESUME).lastModified(), Resume.offer(states.read(SaveStates.RESUME)))
        // Another core's state, or one cut short: no question, and the file stays.
        assertNull(Resume.offer(states("other").read(SaveStates.RESUME)))
        states.file(SaveStates.RESUME).writeBytes(byteArrayOf(0x1f, 0x8b.toByte()))
        assertNull(Resume.offer(states.read(SaveStates.RESUME)))
        assertTrue(states.file(SaveStates.RESUME).isFile)
    }

    @Test
    fun `leaving keeps the state only once the question is answered, and never while closing or failed`() {
        assertTrue(Resume.keeps(loaded = true, asking = false, quitting = false, failed = false))
        assertFalse(Resume.keeps(loaded = false, asking = false, quitting = false, failed = false))
        // Left while asking: still where it booted, and the state from before stays.
        assertFalse(Resume.keeps(loaded = true, asking = true, quitting = false, failed = false))
        assertFalse(Resume.keeps(loaded = true, asking = false, quitting = true, failed = false))
        assertFalse(Resume.keeps(loaded = true, asking = false, quitting = false, failed = true))
    }

    @Test
    fun `the choice starts on Continue, moves to Start and stays at either end`() {
        val asked = Resume.Question("12:00")
        assertEquals(Resume.Choice.CONTINUE, asked.choices.first())
        assertEquals(Resume.Choice.START, asked.move(Resume.Choice.CONTINUE, +1))
        assertEquals(Resume.Choice.START, asked.move(Resume.Choice.START, +1))
        assertEquals(Resume.Choice.CONTINUE, asked.move(Resume.Choice.START, -1))
        assertEquals(Resume.Choice.CONTINUE, asked.move(Resume.Choice.CONTINUE, -1))
        // Either answers it at once.
        assertNull(asked.next(Resume.Choice.CONTINUE))
        assertNull(asked.next(Resume.Choice.START))
        assertEquals("You left this game at 12:00", asked.text)
        assertEquals(listOf("Continue", "Start"), asked.choices.map(asked::label))
    }

    @Test
    fun `over a newer save Start comes first, and Continue says so and asks once more`() {
        val asked = Resume.Question("12:00", NewerSave.COPIED)
        assertEquals(listOf("Start", "Continue from before the newer save"), asked.choices.map(asked::label))
        assertNull(asked.next(Resume.Choice.START))
        val again = asked.next(Resume.Choice.CONTINUE)!!
        assertEquals("a mis-press goes back", listOf("Back", "Continue"), again.choices.map(again::label))
        assertTrue(again.text, "the newer save is replaced" in again.text && "save-backups" in again.text)
        assertEquals(asked, again.next(Resume.Choice.BACK))
        assertNull("asked once", again.next(Resume.Choice.CONTINUE))
    }

    @Test
    fun `a newer save that couldn't be copied aside leaves Start alone`() {
        val asked = Resume.Question("12:00", NewerSave.NOT_COPIED)
        assertEquals(listOf(Resume.Choice.START), asked.choices)
        for (step in listOf(-1, +1)) assertEquals(Resume.Choice.START, asked.move(Resume.Choice.START, step))
        assertTrue(asked.text, "couldn't be copied" in asked.text)
    }

    @Test
    fun `a test play copies the resume state into scratch and writes it there only`() {
        val realStates = File(folder.root, "real/states").apply { mkdirs() }
        SaveStates(realStates, "core").write(SaveStates.RESUME, byteArrayOf(7))
        val real = TestSaves.Paths(File(folder.root, "real/battery/game.srm"), File(folder.root, "real/saves"), realStates)
        val scratch = TestSaves.redirect(File(folder.root, "test-saves"), "core", "42", real)
        assertTrue(TestSaves.prepare(real, scratch))
        val test = SaveStates(scratch.statesDirectory, "core")
        assertArrayEquals(byteArrayOf(7), bytesOf(test.read(SaveStates.RESUME)))
        test.write(SaveStates.RESUME, byteArrayOf(8))
        assertArrayEquals(byteArrayOf(7), bytesOf(SaveStates(realStates, "core").read(SaveStates.RESUME)))
    }

    @Test
    fun `a test play's own resume state is carried to the next test play, and the real one never changes`() {
        val realStates = File(folder.root, "real/states").apply { mkdirs() }
        val real = TestSaves.Paths(File(folder.root, "real/battery/game.srm"), File(folder.root, "real/saves"), realStates)
        val scratch = TestSaves.redirect(File(folder.root, "test-saves"), "core", "42", real)
        assertTrue(TestSaves.prepare(real, scratch))
        SaveStates(scratch.statesDirectory, "core").write(SaveStates.RESUME, byteArrayOf(3))
        // Something else the test play wrote is gone at the next start; its resume state stays.
        File(scratch.statesDirectory, "slot2.state.gz").writeBytes(byteArrayOf(1))
        assertTrue(TestSaves.prepare(real, scratch))
        assertArrayEquals(byteArrayOf(3), bytesOf(SaveStates(scratch.statesDirectory, "core").read(SaveStates.RESUME)))
        assertFalse(File(scratch.statesDirectory, "slot2.state.gz").exists())
        assertFalse(SaveStates(realStates, "core").file(SaveStates.RESUME).exists())
        assertEquals(SaveStates(realStates, "core").file(SaveStates.RESUME).name, SaveStates(scratch.statesDirectory, "core").file(SaveStates.RESUME).name)
    }

    @Test
    fun `a test play's copies keep their save times`() {
        val realStates = File(folder.root, "real/states").apply { mkdirs() }
        SaveStates(realStates, "core").write(1, byteArrayOf(1))
        val at = 1_700_000_000_000L
        SaveStates(realStates, "core").file(1).setLastModified(at)
        val real = TestSaves.Paths(File(folder.root, "real/battery/game.srm"), File(folder.root, "real/saves"), realStates)
        val scratch = TestSaves.redirect(File(folder.root, "test-saves"), "core", "42", real)
        assertTrue(TestSaves.prepare(real, scratch))
        assertEquals(at, SaveStates(scratch.statesDirectory, "core").savedAt(1))
    }

    @Test
    fun `a test play carries all three of its resume states to the next`() {
        val realStates = File(folder.root, "real/states").apply { mkdirs() }
        val real = TestSaves.Paths(File(folder.root, "real/battery/game.srm"), File(folder.root, "real/saves"), realStates)
        val scratch = TestSaves.redirect(File(folder.root, "test-saves"), "core", "42", real)
        assertTrue(TestSaves.prepare(real, scratch))
        val test = SaveStates(scratch.statesDirectory, "core")
        (1..3).forEach { test.write(SaveStates.RESUME, byteArrayOf(it.toByte())) }
        assertTrue(TestSaves.prepare(real, scratch))
        assertArrayEquals(byteArrayOf(3), bytesOf(test.read(SaveStates.RESUME)))
        assertArrayEquals(byteArrayOf(2), bytesOf(test.read(SaveStates.RESUME_BEFORE)))
        assertArrayEquals(byteArrayOf(1), bytesOf(test.read(SaveStates.RESUME_BEFORE_THAT)))
    }

    @Test
    fun `a test play carries the resume states' pictures too`() {
        val realStates = File(folder.root, "real/states").apply { mkdirs() }
        val real = TestSaves.Paths(File(folder.root, "real/battery/game.srm"), File(folder.root, "real/saves"), realStates)
        val scratch = TestSaves.redirect(File(folder.root, "test-saves"), "core", "42", real)
        assertTrue(TestSaves.prepare(real, scratch))
        val test = SaveStates(scratch.statesDirectory, "core")
        test.write(SaveStates.RESUME, byteArrayOf(1))
        test.writePicture(SaveStates.RESUME, byteArrayOf(11))
        assertTrue(TestSaves.prepare(real, scratch))
        assertArrayEquals(byteArrayOf(11), test.picture(SaveStates.RESUME).readBytes())
        assertFalse(File(realStates, "resume.png").exists())
    }

    @Test
    fun `each resume state's picture goes along with it, and a state written in place drops its old one`() {
        val states = states()
        fun keep(n: Int) {
            states.write(SaveStates.RESUME, byteArrayOf(n.toByte()))
            states.writePicture(SaveStates.RESUME, byteArrayOf((10 + n).toByte()))
        }
        keep(1)
        keep(2)
        // One kept without a picture: it has none, and the one before keeps its own.
        states.write(SaveStates.RESUME, byteArrayOf(3))
        assertFalse(states.picture(SaveStates.RESUME).exists())
        assertArrayEquals(byteArrayOf(12), states.picture(SaveStates.RESUME_BEFORE).readBytes())
        assertArrayEquals(byteArrayOf(11), states.picture(SaveStates.RESUME_BEFORE_THAT).readBytes())
        keep(4)
        assertArrayEquals(byteArrayOf(14), states.picture(SaveStates.RESUME).readBytes())
        assertFalse(states.picture(SaveStates.RESUME_BEFORE).exists())
        assertArrayEquals(byteArrayOf(12), states.picture(SaveStates.RESUME_BEFORE_THAT).readBytes())
        // In place: the newest's old picture goes, the others stay.
        states.write(SaveStates.RESUME, byteArrayOf(5), rotate = false)
        assertFalse(states.picture(SaveStates.RESUME).exists())
        assertArrayEquals(byteArrayOf(12), states.picture(SaveStates.RESUME_BEFORE_THAT).readBytes())
        val names = File(folder.root, "states").list()!!.toSet()
        assertEquals(setOf("resume.state.gz", "resume.1.state.gz", "resume.2.state.gz", "resume.2.png"), names)
    }

    @Test
    fun `while the question is up, Select+Start quits and Start alone answers`() {
        assertEquals(Resume.QuestionKey.Quit, Resume.questionKey(android.view.KeyEvent.KEYCODE_BUTTON_START, selectHeld = true))
        assertEquals(Resume.QuestionKey.Answer, Resume.questionKey(android.view.KeyEvent.KEYCODE_BUTTON_START, selectHeld = false))
        assertEquals(Resume.QuestionKey.Answer, Resume.questionKey(android.view.KeyEvent.KEYCODE_BUTTON_A, selectHeld = true))
        assertEquals(Resume.QuestionKey.Move(-1), Resume.questionKey(android.view.KeyEvent.KEYCODE_DPAD_LEFT, selectHeld = false))
        assertEquals(Resume.QuestionKey.Move(+1), Resume.questionKey(android.view.KeyEvent.KEYCODE_BUTTON_R1, selectHeld = false))
        assertEquals(Resume.QuestionKey.Nothing, Resume.questionKey(android.view.KeyEvent.KEYCODE_BUTTON_L2, selectHeld = false))
    }
}
