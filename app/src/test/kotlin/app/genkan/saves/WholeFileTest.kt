package app.genkan.saves

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WholeFileTest {
    @get:Rule val temp = TemporaryFolder()
    private val folder get() = File(temp.root, "data")
    private fun names() = temp.root.list().orEmpty().toSet()

    @Test
    fun `a write that fails part way leaves the file as it was, and nothing beside it`() {
        val file = temp.newFile("game.srm").apply { writeText("here") }
        assertThrows(IOException::class.java) { WholeFile.write(file) { it.write(1); throw IOException("no space left") } }
        assertEquals("here", file.readText())
        assertEquals(setOf("game.srm"), names())
        WholeFile.write(file, modified = 1_000_000) { it.write("there".toByteArray()) }
        assertEquals("there", file.readText())
        assertEquals(1_000_000, file.lastModified())
    }

    @Test
    fun `a folder that can't be filled stays as it was`() {
        File(folder, "a").apply { parentFile!!.mkdirs() }.writeText("here")
        assertThrows(IOException::class.java) { WholeFile.replaceFolder(folder) { File(it, "a").writeText("half"); throw IOException("no space left") } }
        assertEquals("here", File(folder, "a").readText())
        assertEquals(setOf("data"), names())
    }

    @Test
    fun `a folder is replaced whole, files that went away with it`() {
        File(folder, "old").apply { parentFile!!.mkdirs() }.writeText("here")
        WholeFile.replaceFolder(folder) { File(it, "new").writeText("there") }
        assertEquals(listOf("new"), folder.list()!!.toList())
        assertEquals(setOf("data"), names())
    }

    @Test
    fun `a swap cut short between its two renames is undone, after them it's finished`() {
        File(temp.root, "data.genkan-old/a").apply { parentFile!!.mkdirs() }.writeText("here")
        File(temp.root, "data.genkan-new/a").apply { parentFile!!.mkdirs() }.writeText("there")
        WholeFile.recover(folder)
        assertEquals("here", File(folder, "a").readText())
        assertEquals(setOf("data"), names())
        File(temp.root, "data.genkan-old/a").apply { parentFile!!.mkdirs() }.writeText("older")
        WholeFile.recover(folder)
        assertEquals("here", File(folder, "a").readText())
        assertTrue(File(folder, "a").isFile)
        assertFalse(File(temp.root, "data.genkan-old").exists())
    }
}
