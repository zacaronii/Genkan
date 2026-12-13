package app.genkan.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TestSavesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun realPaths(): TestSaves.Paths {
        val storage = folder.newFolder("storage")
        val states = File(folder.root, "files/states/core/42-game").apply { mkdirs() }
        File(states, "slot1.state.gz").writeBytes(byteArrayOf(1, 2, 3))
        val battery = File(storage, "RetroArch/saves/Core/Game.srm").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(9, 8, 7)) }
        val saves = File(storage, "Genkan/saves/core").apply { mkdirs() }
        File(saves, "card.raw").writeBytes(byteArrayOf(5))
        return TestSaves.Paths(battery, saves, states)
    }

    private val root get() = File(folder.root, "files/test-saves")

    @Test
    fun `a play that isn't a test writes where it always has`() {
        val real = realPaths()
        assertEquals(real, TestSaves.pathsFor(false, root, "core", "42-game", real))
    }

    @Test
    fun `a test play writes only under the scratch folder, each game apart`() {
        val real = realPaths()
        val scratch = TestSaves.pathsFor(true, root, "core", "42-game", real)
        for (path in listOf(scratch.saveFile, scratch.savesDirectory, scratch.statesDirectory)) {
            assertTrue(path.path, path.canonicalPath.startsWith(root.canonicalPath))
        }
        assertEquals(real.saveFile.name, scratch.saveFile.name)
        val other = TestSaves.pathsFor(true, root, "core", "43-other", real)
        assertFalse(other.statesDirectory.canonicalPath.startsWith(scratch.statesDirectory.canonicalPath))
    }

    @Test
    fun `its battery save and states are copied in, and what it writes never reaches the real files`() {
        val real = realPaths()
        val scratch = TestSaves.pathsFor(true, root, "core", "42-game", real)
        assertTrue(TestSaves.prepare(real, scratch))
        assertArrayEquals(byteArrayOf(9, 8, 7), scratch.saveFile.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(scratch.statesDirectory, "slot1.state.gz").readBytes())
        // The core's own folder starts empty: a memory card isn't copied.
        assertTrue(scratch.savesDirectory.isDirectory)
        assertTrue(scratch.savesDirectory.listFiles()!!.isEmpty())
        // The test play writes...
        scratch.saveFile.writeBytes(byteArrayOf(0))
        File(scratch.statesDirectory, "slot1.state.gz").writeBytes(byteArrayOf(0))
        File(scratch.statesDirectory, "slot2.state.gz").writeBytes(byteArrayOf(0))
        File(scratch.savesDirectory, "card.raw").writeBytes(byteArrayOf(0))
        // ...and the real files are as they were.
        assertArrayEquals(byteArrayOf(9, 8, 7), real.saveFile.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(real.statesDirectory, "slot1.state.gz").readBytes())
        assertFalse(File(real.statesDirectory, "slot2.state.gz").exists())
        assertArrayEquals(byteArrayOf(5), File(real.savesDirectory, "card.raw").readBytes())
    }

    @Test
    fun `a cartridge's clock beside the battery save is copied in too, and never back`() {
        val real = realPaths()
        File(real.saveFile.parentFile, "Game.rtc").writeBytes(byteArrayOf(4, 4))
        val scratch = TestSaves.pathsFor(true, root, "core", "42-game", real)
        assertTrue(TestSaves.prepare(real, scratch))
        val clock = CoreSaves.clockFor(scratch.saveFile)
        assertEquals(File(scratch.saveFile.parentFile, "Game.rtc"), clock)
        assertArrayEquals(byteArrayOf(4, 4), clock.readBytes())
        clock.writeBytes(byteArrayOf(0))
        assertArrayEquals(byteArrayOf(4, 4), File(real.saveFile.parentFile, "Game.rtc").readBytes())
    }

    @Test
    fun `each test start is fresh, what the last one wrote gone`() {
        val real = realPaths()
        val scratch = TestSaves.pathsFor(true, root, "core", "42-game", real)
        assertTrue(TestSaves.prepare(real, scratch))
        File(scratch.statesDirectory, "slot2.state.gz").writeBytes(byteArrayOf(0))
        assertTrue(TestSaves.prepare(real, scratch))
        assertFalse(File(scratch.statesDirectory, "slot2.state.gz").exists())
    }

    @Test
    fun `the last test play's resume state comes along with its own time`() {
        val real = realPaths()
        val scratch = TestSaves.pathsFor(true, root, "core", "42-game", real)
        assertTrue(TestSaves.prepare(real, scratch))
        val resume = File(scratch.statesDirectory, "resume.state.gz").apply { writeBytes(byteArrayOf(7)) }
        assertTrue("the case", resume.setLastModified(1_700_000_000_000))
        assertTrue(TestSaves.prepare(real, scratch))
        assertEquals(listOf<Byte>(7), resume.readBytes().toList())
        assertEquals(1_700_000_000_000, resume.lastModified())
    }

    @Test
    fun `a game with no save or states yet starts with empty scratch`() {
        val real = TestSaves.Paths(File(folder.root, "none/Game.srm"), File(folder.root, "none/saves"), File(folder.root, "none/states"))
        val scratch = TestSaves.pathsFor(true, root, "core", "1-new", real)
        assertTrue(TestSaves.prepare(real, scratch))
        assertFalse(scratch.saveFile.exists())
        assertFalse(real.saveFile.exists())
    }

    @Test
    fun `a scratch folder that can't be made refuses the test play`() {
        val real = realPaths()
        // A file where the scratch folder would be: nothing can be made under it.
        root.parentFile!!.mkdirs()
        root.writeText("in the way")
        val scratch = TestSaves.pathsFor(true, root, "core", "42-game", real)
        assertFalse(TestSaves.prepare(real, scratch))
    }

    @Test
    fun `turning test mode off clears every test play's scratch`() {
        val real = realPaths()
        val scratch = TestSaves.pathsFor(true, root, "core", "42-game", real)
        assertTrue(TestSaves.prepare(real, scratch))
        val mode = app.genkan.play.TestMode(File(root.parentFile, app.genkan.play.TestMode.FILE)) { 0L }
        mode.on(1000)
        mode.off()
        assertFalse(root.exists())
        // The real files stay.
        assertTrue(real.saveFile.isFile)
    }

    private fun options(def: CoreDef, test: Boolean, pins: Map<String, String> = emptyMap()) =
        def.optionsFor(mapOf("controller" to "c"), mapOf("step" to "s"), mapOf("renderer" to "r"), pins, test)

    @Test
    fun `a PS2 test play's memory card is in the scratch saves folder, whatever is set for the game`() {
        // The core's default, "enabled", is the cards in its system folder, which every play shares:
        // the owner's. "disabled" is one in the saves folder it's given, the scratch one here.
        val ps2 = CoreCatalog.byId("lrps2")!!
        assertEquals("disabled", options(ps2, test = true)[CARDS])
        assertEquals("disabled", options(ps2, test = true, pins = mapOf(CARDS to "enabled"))[CARDS])
    }

    @Test
    fun `a play of the owner's keeps the PS2 cards where they are`() {
        assertFalse(CARDS in options(CoreCatalog.byId("lrps2")!!, test = false))
    }

    @Test
    fun `a test play's other options are a play's own`() {
        val pins = mapOf("step" to "pinned")
        for (def in CoreCatalog.cores) {
            val real = options(def, test = false, pins = pins)
            assertEquals(def.id, real, options(def, test = true, pins = pins) - def.testVariables.keys + real.filterKeys { it in def.testVariables })
            assertEquals(def.id, "pinned", real["step"])
        }
    }

    private companion object {
        const val CARDS = "pcsx2_shared_memory_cards"
    }

    private fun system() = File(folder.root, "files/system").apply {
        File(this, "dc/data").mkdirs()
        File(this, "dc/dc_nvmem.bin").apply { writeBytes(byteArrayOf(1, 2)) }.setLastModified(1_700_000_000_000)
        File(this, "bios.bin").writeBytes(byteArrayOf(3))
        File(this, "Bundled/fonts").mkdirs()
        File(this, "Bundled/fonts/a.pgf").writeBytes(byteArrayOf(4))
        File(this, "Other").mkdirs()
        File(this, "Other/big.dat").writeBytes(byteArrayOf(5))
    }

    private fun tree(dir: File) = dir.walkTopDown().filter { it != dir }.associate { it.relativeTo(dir).path to (if (it.isFile) it.readBytes().toList() else null) }

    @Test
    fun `what a core writes among its system files stays in a test play's copy`() {
        val real = system()
        val before = tree(real)
        val copy = TestSaves.systemCopy(real, root)!!
        assertTrue(copy.path.startsWith(root.path))
        assertEquals(before, tree(copy))
        assertEquals(1_700_000_000_000, File(copy, "dc/dc_nvmem.bin").lastModified())
        File(copy, "dc/dc_nvmem.bin").writeBytes(byteArrayOf(9))
        File(copy, "dc/new.bin").writeBytes(byteArrayOf(9))
        File(copy, "bios.bin").delete()
        assertEquals(before, tree(real))
        // The next test play starts from the real ones again.
        assertEquals(before, tree(TestSaves.systemCopy(real, root)!!))
        assertEquals(before, tree(real))
    }

    @Test
    fun `other cores' bundled files aren't copied for a test play`() {
        val copy = TestSaves.systemCopy(system(), root, without = setOf("Other"))!!
        assertFalse(File(copy, "Other").exists())
        assertTrue(File(copy, "Bundled/fonts/a.pgf").isFile)
    }

    @Test
    fun `a system copy that can't be made is none`() {
        val real = system()
        root.parentFile!!.mkdirs()
        root.writeText("in the way")
        assertEquals(null, TestSaves.systemCopy(real, root))
        assertEquals(null, TestSaves.systemCopy(File(folder.root, "nowhere"), File(folder.root, "other-root")))
    }
}
