package app.genkan.play

import android.content.Context
import app.genkan.library.LibraryDao
import app.genkan.reader.NowPlaying
import app.genkan.ui.Reading
import app.genkan.ui.ReadingPlace
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The play kept going while its reading is on the Reading page (one screen, an emulator app that
 * keeps running): whether Genkan coming to the front keeps or ends it, and what the page shows.
 * One lock orders a resume against B, so a play just ended is never shown again.
 */
@Singleton
class ReadingKeeper internal constructor(
    private val plays: OpenPlays,
    /** The library's title and platform for a rom id, or null. */
    private val gameOf: suspend (Long) -> Pair<String, String?>?,
    private val nowPlaying: NowPlaying,
    /** An emulator's name as the system shows it. */
    private val emulatorName: (String) -> String,
    private val ownPackage: String,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        sessions: SessionTracker,
        library: LibraryDao,
        nowPlaying: NowPlaying,
    ) : this(
        sessions,
        { id -> library.game(id)?.let { it.name to it.platformSlug } },
        nowPlaying,
        { pkg ->
            runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }
                .getOrDefault(pkg)
        },
        context.packageName,
    )

    private val lock = Mutex()
    private val _reading = MutableStateFlow<Reading?>(null)
    /** The page's play, while it's kept going; null otherwise. */
    val reading: StateFlow<Reading?> = _reading.asStateFlow()

    enum class Resumed {
        /** The play goes on, on the Reading page. */
        KEPT,
        /** A play was ended (upload, save sync), as every return to Genkan ends one elsewhere. */
        ENDED,
        /** No play was open. */
        NONE,
    }

    /**
     * Genkan is in front, on a device with [oneScreen] (the hardware's: DualScreenStatus.secondScreenPresent).
     * An open play in an emulator app that keeps running goes on, unless it has outlived its game
     * (PlayKeep); any other ends.
     */
    suspend fun onResume(oneScreen: Boolean): Resumed = lock.withLock {
        val open = plays.openPlay()
        if (open != null && ReadingPlace.keepsPlay(oneScreen, open.emulatorPackage, ownPackage)) {
            val endedBy = plays.staleEnd(open)
            if (endedBy == null) {
                _reading.value = Reading(open.romId, open.emulatorPackage, restore(open.romId), emulatorName(open.emulatorPackage))
                return@withLock Resumed.KEPT
            }
            val ended = plays.endOpen(endedBy)
            _reading.value = null
            return@withLock if (ended) Resumed.ENDED else Resumed.NONE
        }
        val ended = plays.endOpen(null)
        _reading.value = null
        if (ended) Resumed.ENDED else Resumed.NONE
    }

    /** The page's B, or the game gone: the play ends. True when one was ended. */
    suspend fun endPlay(): Boolean = lock.withLock {
        if (_reading.value == null) return@withLock false
        // The page goes once the play has: cancelled in between, the page stays with its open play.
        val ended = plays.endOpen(null)
        _reading.value = null
        ended
    }

    /** A second screen came while the page was up: the reader is its again, and the play ends as there. */
    suspend fun onScreens(oneScreen: Boolean): Boolean = if (oneScreen) false else endPlay()

    /**
     * The game being played, again after Genkan's process was ended under the game: its lines,
     * manual and lookups are filed under it. Its title, for the page.
     */
    private suspend fun restore(romId: Long): String {
        val playing = nowPlaying.game.value
        if (playing.key == "game:$romId") return playing.title
        val (title, platform) = gameOf(romId) ?: return UNKNOWN_TITLE
        nowPlaying.started(romId, title, platform)
        return title
    }

    companion object {
        const val UNKNOWN_TITLE = "the game"
    }
}
