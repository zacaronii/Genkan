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
        // The one before is kept once, as its .bak.
        assertTrue(File(states.file(SaveStates.RESUME).path + ".bak").isFile)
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
        assertEquals(Resume.Choice.CONTINUE, Resume.Choice.entries.first())
        assertEquals(Resume.Choice.START, Resume.move(Resume.Choice.CONTINUE, +1))
        assertEquals(Resume.Choice.START, Resume.move(Resume.Choice.START, +1))
        assertEquals(Resume.Choice.CONTINUE, Resume.move(Resume.Choice.START, -1))
        assertEquals(Resume.Choice.CONTINUE, Resume.move(Resume.Choice.CONTINUE, -1))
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
}
