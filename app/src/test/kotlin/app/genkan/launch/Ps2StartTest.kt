package app.genkan.launch

import android.app.Application
import android.content.Intent
import android.os.Environment
import android.os.Looper
import app.genkan.core.CoreActivity
import app.genkan.core.CoreCatalog
import app.genkan.core.PlayerSettings
import app.genkan.core.Ps2Card
import app.genkan.core.Ps2Cards
import app.genkan.core.ScreenLook
import app.genkan.core.ScreenLooks
import app.genkan.core.TestCards
import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadState
import app.genkan.library.GameEntity
import app.genkan.library.LibraryDao
import app.genkan.play.TestMode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** A PS2 game's start in the built-in player: with its own memory card, or not at all. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class Ps2StartTest {

    private val app = RuntimeEnvironment.getApplication()
    private val storage = Environment.getExternalStorageDirectory()
    private val shared = File(app.filesDir, "system/pcsx2/memcards/Mcd001.ps2")
    private val card = File(storage, "Genkan/saves/lrps2/sample.ps2")
    private val rom = File(app.cacheDir, "sample.iso").apply { writeBytes(ByteArray(64)) }
    private val game = GameEntity(
        id = 9, platformId = 1, platformSlug = "ps2", name = "Sample", sortTitle = "sample", fsName = "sample.iso",
        fsSizeBytes = 64, coverPath = null, hasMultipleFiles = false,
    )
    private val testMode = mockk<TestMode> { every { active() } returns false }

    private val launcher = GameLauncher(
        app,
        mockk<PlayerSettings>(relaxed = true) {
            every { enabled } returns flowOf(true)
            coEvery { isEnabled() } returns true
        },
        mockk(relaxed = true) { every { this@mockk.game } returns MutableStateFlow(null) },
        mockk(relaxed = true),
        mockk<ScreenLooks>(relaxed = true) { coEvery { forLaunch(any(), any()) } returns ScreenLook.DEFAULT },
        mockk(relaxed = true) {
            coEvery { resolve(any(), any()) } returns null
            coEvery { renderer(any(), any()) } returns null
        },
        mockk(relaxed = true),
        mockk(relaxed = true) {
            every { console(any()) } returns emptyMap()
            every { this@mockk.game(any()) } returns emptyMap()
        },
        mockk(relaxed = true),
        mockk(relaxed = true) { coEvery { forLaunch(any(), any()) } returns null },
        mockk(relaxed = true) { coEvery { choice(any()) } returns null },
        testMode,
        mockk(relaxed = true),
        mockk<LibraryDao> { coEvery { allGames() } returns listOf(game) },
    )

    @After
    fun clean() {
        File(storage, "Genkan").deleteRecursively()
        shared.deleteRecursively()
    }

    private fun launch(): Pair<LaunchResult, Intent?> {
        val download = DownloadEntity(romId = 9, name = "Sample", platformSlug = "ps2", state = DownloadState.INSTALLED, path = rom.path, queuedAt = 0)
        // The screen is started on the main thread, which is this one: it's kept going meanwhile.
        val result = CoroutineScope(Dispatchers.IO).async { launcher.launch(game, download) }
        val end = System.currentTimeMillis() + 20_000
        while (!result.isCompleted && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("the start never ended", result.isCompleted)
        return runBlocking { result.await() } to shadowOf(app).nextStartedActivity
    }

    @Test
    fun `it starts with its own card`() {
        val (result, start) = launch()
        assertTrue("$result", result is LaunchResult.Launched)
        assertEquals(card.path, start!!.getStringExtra(CoreActivity.EXTRA_CARD_1))
        assertFalse(start.hasExtra(CoreActivity.EXTRA_CARD_2))
        assertFalse(start.hasExtra(CoreActivity.EXTRA_CARD_NOTE))
        assertEquals(Ps2Card.SIZE.toLong(), card.length())
    }

    @Test
    fun `the shared card's copy is told to the player`() {
        shared.parentFile!!.mkdirs()
        shared.writeBytes(TestCards.saved(5))
        val start = launch().second!!
        assertArrayEquals(shared.readBytes(), card.readBytes())
        assertEquals("Its memory card starts as a copy of the one all PS2 games had", start.getStringExtra(CoreActivity.EXTRA_CARD_NOTE))
    }

    @Test
    fun `without one it doesn't start, and says why`() {
        shared.mkdirs()
        val (result, start) = launch()
        assertTrue("$result", (result as LaunchResult.Failed).message.startsWith("Not started: its memory card"))
        assertNull(start)
    }

    @Test
    fun `a test play makes no card among the real ones`() {
        every { testMode.active() } returns true
        val start = launch().second!!
        assertTrue(start.getBooleanExtra(CoreActivity.EXTRA_TEST, false))
        assertFalse(start.hasExtra(CoreActivity.EXTRA_CARD_1))
        assertFalse(File(storage, Ps2Cards.FOLDER).exists())
    }

    @Test
    fun `only the PS2's core has such cards`() {
        assertEquals(listOf("lrps2"), CoreCatalog.cores.filter { it.ownCards }.map { it.id })
    }
}
