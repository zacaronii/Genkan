package app.genkan.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.anki.AnkiMiner
import app.genkan.core.BuiltInPlayer
import app.genkan.core.BuiltInText
import app.genkan.core.GameOverlay
import app.genkan.dictionary.Dictionaries
import app.genkan.dictionary.LookupResult
import app.genkan.dictionary.TermHit
import app.genkan.library.LibraryDatabase
import app.genkan.ocr.ScreenText
import app.genkan.reader.NowPlaying
import app.genkan.reader.ReaderSession
import app.genkan.words.LookupCounts
import app.genkan.words.PopupPrefs
import app.genkan.words.PopupPrefsSource
import app.genkan.words.WordMarks
import app.genkan.words.WordStatuses
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A tap on the text over the game is one lookup, however many readers are alive: the bottom screen's
 * ([ReaderViewModel.lookUpTaps]) and, kept once made, the home screen's and the panel's.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class OverlayTapReaderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()

    /** The process's singletons, shared by every reader as Hilt shares them. */
    private val player = BuiltInPlayer()
    private val counts = LookupCounts(db.lookupCounts()) { false }.apply { linked = true }
    private val gameLookups = db.gameLookups()
    private val hit = TermHit(matched = "言葉", deinflected = "言葉", expression = "言葉", reading = "ことば")

    @After
    fun close() = db.close()

    /** A reader as an activity makes it, the singletons it counts with shared. */
    private fun reader(): ReaderViewModel {
        val session = mockk<ReaderSession>(relaxed = true)
        every { session.lines } returns MutableStateFlow(emptyList())
        every { session.game } returns MutableStateFlow(NowPlaying.Game("game:1", "A game"))
        val dictionaries = mockk<Dictionaries>(relaxed = true)
        coEvery { dictionaries.lookup(any(), any()) } returns LookupResult("言葉を話す", listOf(hit), "[]")
        coEvery { dictionaries.stylesJson() } returns "{}"
        coEvery { dictionaries.scan(any()) } returns emptyList()
        val miner = mockk<AnkiMiner>(relaxed = true)
        every { miner.deliveries } returns MutableSharedFlow()
        coEvery { miner.states(any()) } returns emptyMap()
        val builtIn = mockk<BuiltInText>(relaxed = true)
        every { builtIn.scriptScreen } returns MutableStateFlow(ScreenText.EMPTY)
        val words = mockk<WordStatuses>(relaxed = true)
        every { words.marks } returns MutableStateFlow(emptyMap())
        every { words.status(any()) } returns null
        val wordMarks = mockk<WordMarks>(relaxed = true)
        every { wordMarks.revision } returns MutableStateFlow(0)
        every { wordMarks.enabled } returns MutableStateFlow(false)
        val popupPrefs = mockk<PopupPrefsSource>(relaxed = true)
        every { popupPrefs.prefs } returns MutableStateFlow(PopupPrefs())
        val overlay = mockk<GameOverlay>(relaxed = true)
        every { overlay.taps } returns player.overlayTaps
        return ReaderViewModel(
            context, session, dictionaries, mockk(relaxed = true), mockk(relaxed = true), miner, mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            builtIn, words, counts, gameLookups, wordMarks, popupPrefs, overlay, player, mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
        )
    }

    private fun count(): Int = runBlocking { counts.count("言葉", "ことば") }
    private fun pendingForHost(): Int = runBlocking { counts.pending().sumOf { it.pendingHost } }

    /** Lets the readers' coroutines (main thread) and Room's (its own threads) finish: a second or two, less once [wrong]. */
    private fun settle(wrong: () -> Boolean) {
        repeat(75) {
            shadowOf(Looper.getMainLooper()).idle()
            if (wrong()) return
            Thread.sleep(20)
        }
    }

    @Test
    fun `a tap on the game is looked up and counted once, whichever other readers are alive`() {
        val lower = reader()
        val home = reader()
        val panel = reader()
        // As LowerActivity does for as long as it lives.
        val bottomScreen = CoroutineScope(Dispatchers.Main).launch { lower.lookUpTaps() }
        shadowOf(Looper.getMainLooper()).idle()
        try {
            for (tap in 1..2) {
                player.overlayTapped("言葉を話す", 0)
                settle { count() > tap }
                assertEquals("taps counted", tap, count())
                assertEquals("waiting for the host", tap, pendingForHost())
            }
            assertNotNull("the bottom screen shows it", lower.lookup.value)
            assertNull(home.lookup.value)
            assertNull(panel.lookup.value)
        } finally {
            bottomScreen.cancel()
        }
    }
}
