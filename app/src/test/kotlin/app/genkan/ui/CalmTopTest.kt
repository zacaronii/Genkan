package app.genkan.ui

import android.app.Application
import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadState
import app.genkan.launch.LocalShelves
import app.genkan.library.ContinuePlaying
import app.genkan.library.Favourites
import app.genkan.library.GameEntity
import app.genkan.play.PlayTotals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class CalmTopTest {
    private val game = GameEntity(1, 2, "psx", "Example Quest", "example quest", "e.chd", 10, null, false)
    private fun download(state: DownloadState, done: Long = 0, total: Long = 0) =
        DownloadEntity(1, game.name, "psx", state, path = "/x", queuedAt = 0, bytesDone = done, bytesTotal = total)

    @Test
    fun `each console has its own tint, Genkan's shelves theirs, and an unknown one the neutral`() {
        assertNotEquals(CalmTop.NEUTRAL, CalmTop.tint("psx"))
        assertEquals(CalmTop.tint("snes"), CalmTop.tint("SFC"))
        assertEquals(CalmTop.NEUTRAL, CalmTop.tint(ContinuePlaying.SLUG))
        assertEquals(CalmTop.NEUTRAL, CalmTop.tint(LocalShelves.PC_SLUG))
        assertNotEquals(CalmTop.NEUTRAL, CalmTop.tint(Favourites.SLUG))
        assertEquals(CalmTop.NEUTRAL, CalmTop.tint("made-up-console"))
        assertEquals(CalmTop.NEUTRAL, CalmTop.tint(null))
    }

    @Test
    fun `the glow keeps the cover's hue but is bright enough to read as light`() {
        val muddy = android.graphics.Color.rgb(60, 40, 30)
        val glow = CalmTop.glow(muddy)
        val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(glow, it) }
        val before = FloatArray(3).also { android.graphics.Color.colorToHSV(muddy, it) }
        assertEquals(before[0], hsv[0], 1f)
        assertTrue(hsv[2] >= 0.65f)
        assertTrue(hsv[1] in 0.25f..0.8f)
    }

    @Test
    fun `the muted line is the developer and year, or the console without either`() {
        assertEquals("Example Soft  ·  1999", CalmTop.subtitle(game.copy(developer = "Example Soft", releaseYear = 1999), "PlayStation"))
        assertEquals("1999", CalmTop.subtitle(game.copy(releaseYear = 1999), "PlayStation"))
        assertEquals("PlayStation", CalmTop.subtitle(game, "PlayStation"))
    }

    private val hourAndHalf = GameDetailsFormat.duration(90 * 60_000L)

    @Test
    fun `the stats line says only what is known`() {
        assertNull(CalmTop.stats(game, null, null, null))
        assertNull(CalmTop.stats(game, PlayTotals(0, 0, null), null, null))
        assertEquals("Played $hourAndHalf", CalmTop.stats(game, PlayTotals(2, 90 * 60_000L, null), null, null))
        assertEquals("★ 8/10", CalmTop.stats(game.copy(userRating = 8), null, null, null))
        assertEquals("🏆 12/40", CalmTop.stats(game, null, 12 to 40, null))
        // A list with nothing in it says nothing.
        assertNull(CalmTop.stats(game, null, 0 to 0, null))
        assertEquals(
            "Played $hourAndHalf     ★ 8/10     🏆 12/40",
            CalmTop.stats(game.copy(userRating = 8), PlayTotals(2, 90 * 60_000L, null), 12 to 40, null),
        )
    }

    @Test
    fun `the owner's rating comes first, else the metadata's average out of ten`() {
        assertEquals("7/10", CalmTop.rating(game.copy(userRating = 7, averageRating = 91f)))
        assertEquals("9.1/10", CalmTop.rating(game.copy(averageRating = 91f)))
        assertNull(CalmTop.rating(game.copy(averageRating = 0f)))
    }

    @Test
    fun `a download under way or failed leads the line`() {
        assertEquals("Downloading 25%", CalmTop.stats(game, null, null, download(DownloadState.RUNNING, 25, 100)))
        assertEquals("Queued", CalmTop.stats(game, null, null, download(DownloadState.QUEUED)))
        assertEquals("Download failed     ★ 8/10", CalmTop.stats(game.copy(userRating = 8), null, null, download(DownloadState.FAILED)))
        assertNull(CalmTop.stats(game, null, null, download(DownloadState.INSTALLED)))
    }
}
