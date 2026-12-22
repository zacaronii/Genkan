package app.genkan.play

import app.genkan.reader.NowPlaying
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingKeeperTest {
    private val own = "app.genkan"
    private val ppsspp = "org.ppsspp.ppsspp"

    /** One open play at most, as the database holds it; [stale] is what staleEnd answers. */
    private class FakePlays(var open: PlaySessionEntity?, var stale: Long? = null) : OpenPlays {
        val ends = mutableListOf<Long?>()
        /** Holds a read after it's made, as a slow database would. */
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun openPlay(): PlaySessionEntity? {
            val read = open
            gate?.await()
            return read
        }
        override suspend fun staleEnd(open: PlaySessionEntity) = stale
        override suspend fun endOpen(endBy: Long?): Boolean {
            if (open == null) return false
            ends += endBy
            open = null
            return true
        }
    }

    private fun play(pkg: String = ppsspp) = PlaySessionEntity(id = 1, romId = 42, emulatorPackage = pkg, startedAt = 1_000L)
    private val nowPlaying = NowPlaying()
    private fun keeper(plays: OpenPlays, library: Map<Long, Pair<String, String?>> = mapOf(42L to ("Test Quest" to "psp"))) =
        ReadingKeeper(plays, { library[it] }, nowPlaying, { "Example Emulator" }, own)

    @Test
    fun `on one screen the play goes on, on the Reading page, with nothing ended`() = runTest {
        nowPlaying.started(42, "Test Quest", "psp")
        val plays = FakePlays(play())
        val keeper = keeper(plays)
        assertEquals(ReadingKeeper.Resumed.KEPT, keeper.onResume(oneScreen = true))
        assertEquals(42L, keeper.reading.value?.romId)
        assertEquals("Test Quest", keeper.reading.value?.title)
        assertEquals("Example Emulator", keeper.reading.value?.emulator)
        assertTrue(plays.ends.isEmpty())
    }

    @Test
    fun `with a second screen the play ends as it always has`() = runTest {
        val plays = FakePlays(play())
        val keeper = keeper(plays)
        assertEquals(ReadingKeeper.Resumed.ENDED, keeper.onResume(oneScreen = false))
        assertNull(keeper.reading.value)
        assertEquals(listOf<Long?>(null), plays.ends)
    }

    @Test
    fun `a one-shot emulator's play ends, Android having finished its game as Genkan came up`() = runTest {
        val plays = FakePlays(play(pkg = "com.retroarch.aarch64"))
        assertEquals(ReadingKeeper.Resumed.ENDED, keeper(plays).onResume(oneScreen = true))
        assertEquals(1, plays.ends.size)
    }

    @Test
    fun `after Genkan's process ended under the game, what's playing comes back from the library`() = runTest {
        // A new process: NowPlaying knows nothing, the open play is in the database.
        assertEquals(NowPlaying.NONE, nowPlaying.game.value)
        val keeper = keeper(FakePlays(play()))
        assertEquals(ReadingKeeper.Resumed.KEPT, keeper.onResume(oneScreen = true))
        val game = nowPlaying.game.value
        assertEquals("game:42", game.key)
        assertEquals("Test Quest", game.title)
        assertEquals("psp", game.platform)
        assertTrue(game.keepsLines)
        assertFalse(game.test)
        assertEquals("Test Quest", keeper.reading.value?.title)
    }

    @Test
    fun `a game no longer in the library still gets its page`() = runTest {
        val keeper = keeper(FakePlays(play()), library = emptyMap())
        assertEquals(ReadingKeeper.Resumed.KEPT, keeper.onResume(oneScreen = true))
        assertEquals(ReadingKeeper.UNKNOWN_TITLE, keeper.reading.value?.title)
    }

    @Test
    fun `B ends the play once, and the page goes`() = runTest {
        val plays = FakePlays(play())
        val keeper = keeper(plays)
        keeper.onResume(oneScreen = true)
        assertTrue(keeper.endPlay())
        assertNull(keeper.reading.value)
        assertEquals(listOf<Long?>(null), plays.ends)
        assertFalse(keeper.endPlay())
        assertEquals(1, plays.ends.size)
    }

    @Test
    fun `a resume after B finds no play and shows no page again`() = runTest {
        val plays = FakePlays(play())
        val keeper = keeper(plays)
        keeper.onResume(oneScreen = true)
        keeper.endPlay()
        assertEquals(ReadingKeeper.Resumed.NONE, keeper.onResume(oneScreen = true))
        assertNull(keeper.reading.value)
    }

    @Test
    fun `a second screen arriving while the page is up ends the play`() = runTest {
        val plays = FakePlays(play())
        val keeper = keeper(plays)
        keeper.onResume(oneScreen = true)
        assertFalse(keeper.onScreens(oneScreen = true))
        assertEquals(42L, keeper.reading.value?.romId)
        assertTrue(keeper.onScreens(oneScreen = false))
        assertNull(keeper.reading.value)
        assertEquals(1, plays.ends.size)
    }

    @Test
    fun `a play that outlived its game ends by the time it ended, with no page`() = runTest {
        val plays = FakePlays(play(), stale = 5_000L)
        val keeper = keeper(plays)
        assertEquals(ReadingKeeper.Resumed.ENDED, keeper.onResume(oneScreen = true))
        assertNull(keeper.reading.value)
        assertEquals(listOf<Long?>(5_000L), plays.ends)
    }

    @Test
    fun `B during a resume's read ends the play for good, the page never coming back`() = runTest {
        val plays = FakePlays(play())
        val keeper = keeper(plays)
        keeper.onResume(oneScreen = true)
        // Another resume (a wake) reads the play, still open, and is slow to go on.
        val gate = CompletableDeferred<Unit>()
        plays.gate = gate
        launch { keeper.onResume(oneScreen = true) }
        runCurrent()
        // B, meanwhile: it waits for the resume, then ends the play.
        launch { keeper.endPlay() }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(keeper.reading.value)
        assertEquals(1, plays.ends.size)
        assertNull(plays.open)
    }
}
