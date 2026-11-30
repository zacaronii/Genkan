package app.genkan.cheevos

import app.genkan.core.PauseMenu
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RaBadgesTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun badges() = RaBadges(File(folder.root, "badges"))

    @Test
    fun `a badge is kept by its name, only from RetroAchievements' hosts or this device`() {
        val badges = badges()
        assertEquals("12345.png", badges.file("https://media.retroachievements.org/Badge/12345.png")!!.name)
        assertEquals("12345_lock.png", badges.file("https://media.retroachievements.org/Badge/12345_lock.png")!!.name)
        assertEquals("9.png", badges.file("http://127.0.0.1:8080/Badge/9.png")!!.name)
        assertNull(badges.file("https://example.com/Badge/1.png"))
        assertNull(badges.file("https://retroachievements.org.example.com/Badge/1.png"))
        assertNull(badges.file("https://media.retroachievements.org/Badge/..%2F..%2Fx.png"))
        assertNull(badges.file("https://media.retroachievements.org/Badge/1.svg"))
        assertNull(badges.file("not a url"))
    }

    @Test
    fun `a badge is fetched once, then read from its file`() {
        server.enqueue(MockResponse.Builder().body(Buffer().write(png)).build())
        val badges = badges()
        val url = server.url("/Badge/77.png").toString()
        assertNull(badges.cached(url))
        val file = badges.fetch(url)!!
        assertArrayEquals(png, file.readBytes())
        assertEquals(file, badges.fetch(url))
        assertEquals(1, server.requestCount)
        assertEquals(listOf("77.png"), File(folder.root, "badges").list()!!.toList())
    }

    @Test
    fun `an answer that isn't an image, or a failed one, is never kept`() {
        val badges = badges()
        server.enqueue(MockResponse.Builder().body("<html>proxy error</html>").build())
        assertNull(badges.fetch(server.url("/Badge/1.png").toString()))
        server.enqueue(MockResponse.Builder().code(404).body(Buffer().write(png)).build())
        assertNull(badges.fetch(server.url("/Badge/2.png").toString()))
        assertFalse(File(folder.root, "badges").listFiles().orEmpty().any { it.length() > 0 })
        assertTrue(RaBadges.isImage(png))
        assertFalse(RaBadges.isImage(byteArrayOf()))
    }

    @Test
    fun `the pause menu's achievements carry their badges`() {
        val list = listOf(RaAchievement(1, "One", "", 5, true, 1, "", "https://media.retroachievements.org/Badge/1.png"), RaAchievement(2, "Two", "", 5, false, 0, "", ""))
        val rows = PauseMenu.rows(PauseMenu.Page.ACHIEVEMENTS, PauseMenu.Info(achievements = list)) { "" }
        assertEquals("https://media.retroachievements.org/Badge/1.png", rows[0].badge)
        assertNull(rows[1].badge)
        assertNull(rows.last().badge)
    }
}
