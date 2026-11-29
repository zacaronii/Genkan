package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GameGraphicsTest {
    @get:Rule val folder = TemporaryFolder()


    @Test
    fun `a game's own graphics are kept, read again from the file, listed, and go back to Automatic`() {
        val dir = File(folder.root, "tuning")
        GameGraphics(dir).set(42, "gl")
        GameGraphics(dir).set(7, "software")
        assertEquals("gl", GameGraphics(dir).choice(42))
        assertEquals(mapOf(42L to "gl", 7L to "software"), GameGraphics(dir).all())
        GameGraphics(dir).set(42, null)
        assertNull(GameGraphics(dir).choice(42))
        assertEquals(mapOf(7L to "software"), GameGraphics(dir).all())
    }

    @Test
    fun `no file, or one that doesn't read, is Automatic for every game`() {
        val dir = File(folder.root, "tuning").apply { mkdirs() }
        assertNull(GameGraphics(dir).choice(42))
        File(dir, GameGraphics.FILE).writeText("{not json")
        assertNull(GameGraphics(dir).choice(42))
        assertTrue(GameGraphics(dir).all().isEmpty())
    }





    @Test
    fun `a Vulkan failure is kept per game, and choosing the game's Graphics again forgets it`() {
        val dir = File(folder.root, "tuning")
        val graphics = GameGraphics(dir)
        assertNull(graphics.vulkanFailedAt(7))
        graphics.vulkanFailed(7, 1234L)
        assertEquals(1234L, GameGraphics(dir).vulkanFailedAt(7))
        assertNull(GameGraphics(dir).vulkanFailedAt(8))
        // Its own file: the choices are untouched.
        assertNull(GameGraphics(dir).choice(7))
        GameGraphics(dir).set(7, "vulkan")
        assertNull(GameGraphics(dir).vulkanFailedAt(7))
        assertEquals("vulkan", GameGraphics(dir).choice(7))
    }
}
