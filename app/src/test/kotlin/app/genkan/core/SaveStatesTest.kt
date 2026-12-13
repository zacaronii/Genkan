package app.genkan.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SaveStatesTest {
    @get:Rule val temp = TemporaryFolder()

    private val root get() = File(temp.root, "states")
    private fun states(core: String = "snes9x", game: String = "7") = SaveStates(SaveStates.dirFor(root, core, game), core)

    @Test
    fun `a saved state reads back as it was, with when it was saved`() {
        val states = states()
        assertEquals(SaveStates.Read.Empty, states.read(1))
        assertNull(states.savedAt(1))
        states.write(1, byteArrayOf(1, 2, 3))
        val read = states.read(1) as SaveStates.Read.State
        assertArrayEquals(byteArrayOf(1, 2, 3), read.bytes)
        assertEquals(states.savedAt(1), read.savedAt)
    }

    @Test
    fun `saving into a used slot keeps what it held once, as its bak`() {
        val states = states()
        states.write(2, byteArrayOf(1))
        states.write(2, byteArrayOf(2))
        states.write(2, byteArrayOf(3))
        assertArrayEquals(byteArrayOf(3), (states.read(2) as SaveStates.Read.State).bytes)
        val baks = SaveStates.dirFor(root, "snes9x", "7").listFiles()!!.filter { it.name.endsWith(".bak") }
        assertEquals(listOf("slot2.state.gz.bak"), baks.map { it.name })
        // The bak is the state before the last save.
        val bak = SaveStates(baks.single().parentFile!!, "snes9x").apply { baks.single().copyTo(file(4)) }
        assertArrayEquals(byteArrayOf(2), (bak.read(4) as SaveStates.Read.State).bytes)
    }

    private fun SaveStates.kept() = listOf(SaveStates.RESUME, SaveStates.RESUME_BEFORE, SaveStates.RESUME_BEFORE_THAT)
        .map { (read(it) as? SaveStates.Read.State)?.bytes?.decodeToString() }

    private fun SaveStates.pictures() = listOf(SaveStates.RESUME, SaveStates.RESUME_BEFORE, SaveStates.RESUME_BEFORE_THAT)
        .map { picture(it).takeIf(File::isFile)?.readText() }

    /** A resume state with a picture of the same words. */
    private fun SaveStates.leave(text: String, disc: DiscNote? = null) {
        write(SaveStates.RESUME, text.toByteArray(), disc = disc)
        writePicture(SaveStates.RESUME, text.toByteArray())
    }

    private fun states(here: Int?) = SaveStates(SaveStates.dirFor(root, "lrps2", "7"), "lrps2") { here }

    @Test
    fun `a state says its disc wherever it moves, and reads as any other`() {
        val states = states(here = 3)
        states.leave("a", DiscNote(2, 3))
        states.leave("b")
        states.leave("c", DiscNote(3, 3))
        assertEquals(listOf("c", "b", "a"), states.kept())
        assertEquals(DiscNote(3, 3), states.disc(SaveStates.RESUME))
        assertNull(states.disc(SaveStates.RESUME_BEFORE))
        assertEquals(DiscNote(2, 3), states.disc(SaveStates.RESUME_BEFORE_THAT))
    }

    @Test
    fun `a state waits only when the discs here are known to be others`() {
        states(here = 3).write(1, byteArrayOf(1), disc = DiscNote(2, 3))
        assertNull(states(here = 3).missing(1))
        assertNull(states(here = null).missing(1))
        assertEquals(DiscNote(2, 3), states(here = 1).missing(1))
        assertEquals(DiscNote(2, 3), states(here = 4).missing(1))
        states(here = 1).write(2, byteArrayOf(1))
        assertNull(states(here = 1).missing(2))
    }

    @Test
    fun `a resume state that waits for its discs isn't pushed out, nor its picture`() {
        val states = states(here = 1)
        states.leave("waits", DiscNote(2, 3))
        for (text in listOf("a", "b", "c", "d")) states.leave(text)
        assertEquals(listOf("d", "c", "waits"), states.kept())
        assertEquals(listOf("d", "c", "waits"), states.pictures())
        // Two that wait: the one that doesn't makes room.
        val two = SaveStates(File(temp.root, "two"), "lrps2") { 1 }
        two.leave("waits 1", DiscNote(1, 3))
        two.leave("waits 2", DiscNote(2, 3))
        for (text in listOf("a", "b")) two.leave(text)
        assertEquals(listOf("b", "waits 2", "waits 1"), two.kept())
        assertEquals(listOf("b", "waits 2", "waits 1"), two.pictures())
        // Where its discs are, it goes as any other.
        val back = states(here = 3)
        back.leave("e")
        assertEquals(listOf("e", "d", "c"), back.kept())
    }

    @Test
    fun `a play kept over a state that waits moves it back, and it loads once its disc is here`() {
        var here = 1
        val states = SaveStates(File(temp.root, "chosen"), "lrps2") { here }
        states.leave("on disc 2", DiscNote(2, 3))
        assertEquals(DiscNote(2, 3), states.missing(SaveStates.RESUME))
        // The player chose to have this play kept; it and those after it are.
        for (text in listOf("a", "b", "c")) states.leave(text)
        assertNull(states.missing(SaveStates.RESUME))
        assertEquals(listOf("c", "b", "on disc 2"), states.kept())
        val given = mutableListOf<Pair<String, Int?>>()
        val mover = StateMover(states, { "now".toByteArray() }) { state, disc -> given += state.decodeToString() to disc; StateMover.Given.DONE }
        assertEquals(StateMover.Loaded.OtherDiscs(DiscNote(2, 3)), mover.load(SaveStates.RESUME_BEFORE_THAT))
        here = 3
        assertTrue(mover.load(SaveStates.RESUME_BEFORE_THAT) is StateMover.Loaded.Done)
        assertEquals(listOf<Pair<String, Int?>>("on disc 2" to 1), given)
    }

    @Test
    fun `another device's resume state doesn't push out one that waits either`() {
        val states = states(here = 1)
        states.leave("waits", DiscNote(2, 3))
        for (text in listOf("a", "b", "c")) {
            val other = SaveStates(File(temp.root, "other"), "lrps2").apply { write(SaveStates.RESUME, text.toByteArray()) }
            val incoming = File(states.file(SaveStates.RESUME).path + ".incoming")
            other.file(SaveStates.RESUME).copyTo(incoming)
            states.takeResume(incoming)
        }
        assertEquals(listOf("c", "b", "waits"), states.kept())
    }

    @Test
    fun `a resume state that can't be put in place leaves them all as they were`() {
        for (here in listOf(1, 3)) {
            val states = SaveStates(File(temp.root, "of $here"), "lrps2") { here }
            states.leave("waits", DiscNote(2, 3))
            states.leave("a")
            states.leave("b")
            // A file that isn't there can't take its place.
            assertTrue(runCatching { states.takeResume(File(temp.root, "gone")) }.isFailure)
            assertEquals(listOf("b", "a", "waits"), states.kept())
            assertEquals(listOf("b", "a", "waits"), states.pictures())
            assertTrue(File(temp.root, "of $here").listFiles()!!.none { it.name.endsWith(".dropped") })
        }
    }

    @Test
    fun `only the resume state said to be from a play that loaded none is known as one`() {
        val states = states()
        assertFalse(states.resumeFromStart())
        states.write(SaveStates.RESUME, byteArrayOf(1))
        assertFalse(states.resumeFromStart())
        states.markResume(fromStart = true)
        assertTrue(states.resumeFromStart())
        // Another one in its place, by a play that said nothing of it.
        states.file(SaveStates.RESUME).setLastModified(1_000)
        assertFalse(states.resumeFromStart())
        states.markResume(fromStart = true)
        states.markResume(fromStart = false)
        assertFalse(states.resumeFromStart())
    }

    @Test
    fun `the state before a load is one file, not kept twice`() {
        val states = states()
        states.write(SaveStates.BEFORE_LOAD, byteArrayOf(1))
        states.write(SaveStates.BEFORE_LOAD, byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), (states.read(SaveStates.BEFORE_LOAD) as SaveStates.Read.State).bytes)
        assertEquals(1, SaveStates.dirFor(root, "snes9x", "7").listFiles()!!.size)
    }

    @Test
    fun `a state from another core is refused before it reaches this one`() {
        states(core = "mgba").write(1, byteArrayOf(1, 2))
        // The same file found under another core's folder (copied there).
        val mine = states()
        states(core = "mgba").file(1).copyTo(mine.file(1).apply { parentFile!!.mkdirs() })
        assertEquals(SaveStates.Read.OtherCore("mgba"), mine.read(1))
    }

    @Test
    fun `a cut-short file and one that isn't a state are unreadable, not loaded`() {
        val states = states()
        states.write(1, ByteArray(4096) { it.toByte() })
        val whole = states.file(1).readBytes()
        states.file(1).writeBytes(whole.copyOf(whole.size / 2))
        assertTrue(states.read(1) is SaveStates.Read.Unreadable)
        states.file(3).writeBytes(byteArrayOf(1, 2, 3, 4))
        assertTrue(states.read(3) is SaveStates.Read.Unreadable)
        java.util.zip.GZIPOutputStream(states.file(4).outputStream()).use { it.write("not a state at all".toByteArray()) }
        assertTrue(states.read(4) is SaveStates.Read.Unreadable)
    }

    @Test
    fun `a removed game's states go, whichever core wrote them, and no other game's`() {
        states(core = "snes9x", game = "7").write(1, byteArrayOf(1))
        states(core = "mgba", game = "7").write(1, byteArrayOf(1))
        states(core = "mgba", game = "8").write(1, byteArrayOf(1))
        UnpackedGames(File(temp.root, "unpacked"), root).forget(UnpackedGames.Game(7, "Game.zip"))
        assertFalse(SaveStates.dirFor(root, "snes9x", "7").exists())
        assertFalse(SaveStates.dirFor(root, "mgba", "7").exists())
        assertTrue(SaveStates.dirFor(root, "mgba", "8").exists())
    }

    @Test
    fun `a state that stays when its game is removed is that game's alone`() {
        val games = UnpackedGames(File(temp.root, "unpacked"), root, comesBack = { _, _ -> false })
        val game = UnpackedGames.Game(7, "Game.zip")
        states(game = "7").write(1, byteArrayOf(1))
        assertFalse("a slot goes", games.forget(game))
        states(game = "7").write(SaveStates.RESUME, byteArrayOf(5))
        val at = states(game = "7").savedAt(SaveStates.RESUME)
        assertTrue(games.forget(game))
        // The id is another game's: it has none, and removing that one takes nothing of the first's.
        for (name in listOf("Other.zip", "game.zip", "Game.zip.zip")) {
            games.bringBack(game.copy(fileName = name))
            assertEquals(SaveStates.Read.Empty, states(game = "7").peek(SaveStates.RESUME))
            states(game = "7").write(SaveStates.RESUME, byteArrayOf(9))
            assertTrue(games.forget(game.copy(fileName = name)))
        }
        games.bringBack(game)
        assertEquals(at, states(game = "7").savedAt(SaveStates.RESUME))
        // Never over one that is there.
        assertTrue(games.forget(game))
        states(game = "7").write(SaveStates.RESUME, byteArrayOf(6))
        games.bringBack(game)
        assertArrayEquals(byteArrayOf(6), (states(game = "7").read(SaveStates.RESUME) as SaveStates.Read.State).bytes)
        // Removed again: the later one stays.
        assertTrue(games.forget(game))
        games.bringBack(game)
        assertArrayEquals(byteArrayOf(6), (states(game = "7").read(SaveStates.RESUME) as SaveStates.Read.State).bytes)
    }

    @Test
    fun `a state that can't be set aside leaves the one kept before it, and isn't said to have stayed`() {
        // The longest name a folder can have: the one it goes by on its way there is longer.
        val aside = "a".repeat(253)
        val kept = SaveStates.dirFor(root, "mgba", aside)
        states(core = "mgba", game = aside).write(SaveStates.RESUME, byteArrayOf(5))
        states(core = "mgba", game = "7").write(SaveStates.RESUME, byteArrayOf(6))
        assertTrue("the case", kept.isDirectory)
        assertFalse(SaveStates.forget(root, "7", aside) { false })
        assertArrayEquals(byteArrayOf(5), (states(core = "mgba", game = aside).read(SaveStates.RESUME) as SaveStates.Read.State).bytes)
        assertArrayEquals(byteArrayOf(6), (states(core = "mgba", game = "7").read(SaveStates.RESUME) as SaveStates.Read.State).bytes)
    }

    @Test
    fun `a state whose setting aside was cut off comes back before the older one`() {
        states(core = "mgba", game = "7-x").write(SaveStates.RESUME, byteArrayOf(5))
        states(core = "mgba", game = "7-x.new").write(SaveStates.RESUME, byteArrayOf(6))
        SaveStates.bringBack(root, "7", "7-x")
        assertArrayEquals(byteArrayOf(6), (states(core = "mgba", game = "7").read(SaveStates.RESUME) as SaveStates.Read.State).bytes)
        assertEquals(listOf("7"), SaveStates.dirFor(root, "mgba", "7").parentFile!!.list()!!.toList())
    }

    @Test
    fun `peeking reads the header alone, and says what reading would`() {
        val states = states()
        assertEquals(SaveStates.Read.Empty, states.peek(1))
        states.write(1, ByteArray(1 shl 20) { (it * 7).toByte() })
        assertEquals(SaveStates.Read.Present(states.file(1).lastModified()), states.peek(1))
        assertEquals(states.file(1).lastModified(), Resume.offer(states.peek(1)))
        assertEquals(SaveStates.Read.OtherCore("snes9x"), states(core = "mgba").let { other ->
            states.file(1).copyTo(other.file(1).apply { parentFile!!.mkdirs() }, overwrite = true)
            other.peek(1)
        })
        states.file(2).writeBytes(byteArrayOf(0x1f, 0x8b.toByte()))
        assertTrue(states.peek(2) is SaveStates.Read.Unreadable)
    }

    @Test
    fun `a big state reads back byte for byte`() {
        val states = states()
        val big = ByteArray(24 shl 20) { (it xor (it ushr 11)).toByte() }
        states.write(1, big)
        assertArrayEquals(big, (states.read(1) as SaveStates.Read.State).bytes)
    }

    @Test
    fun `a file with more in it than its trailer says is refused, not loaded`() {
        val states = states()
        states.write(1, byteArrayOf(1, 2, 3))
        // A second gzip member after the first: the trailer at the end is that member's.
        val extra = java.io.ByteArrayOutputStream().also { java.util.zip.GZIPOutputStream(it).use { gz -> gz.write(ByteArray(1000)) } }.toByteArray()
        states.file(1).appendBytes(extra)
        assertTrue(states.read(1) is SaveStates.Read.Unreadable)
    }
}
