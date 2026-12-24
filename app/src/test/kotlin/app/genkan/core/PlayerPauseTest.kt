package app.genkan.core

import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.Process
import androidx.lifecycle.lifecycleScope
import com.swordfish.libretrodroid.GLRetroView
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.cancelChildren
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the player does as Android pauses it and lets it go on. No core runs here, as in [PlayerStartTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlayerPauseTest {

    private val app = RuntimeEnvironment.getApplication()
    private val roms = File(app.cacheDir, "roms")
    private val first = File(roms.apply { mkdirs() }, "first.gb").apply { writeBytes(ByteArray(512) { 5 }) }
    private val host = mockk<ICoreHost>(relaxed = true)
    private val made = mutableListOf<ActivityController<CoreActivity>>()
    private val stopped = CountDownLatch(1)

    @Before
    fun clean() {
        File(app.filesDir, TestSaves.FOLDER).deleteRecursively()
        mockkObject(GameFile)
        every { GameFile.prepare(any(), any(), any(), any()) } answers {
            stopped.await(30, TimeUnit.SECONDS)
            GameFile.Prepared.Unplayable("no core runs here")
        }
    }

    @After
    fun close() {
        made.forEach { runCatching { it.get().lifecycleScope.coroutineContext.cancelChildren(); it.get().finish() } }
        stopped.countDown()
        unmockkObject(GameFile)
    }

    private fun start(rom: File) = Intent(app, CoreActivity::class.java)
        .putExtra(CoreActivity.EXTRA_ROM, rom.path)
        .putExtra(CoreActivity.EXTRA_PLATFORM, "gb")
        .putExtra(CoreActivity.EXTRA_TEST, true)

    private fun player(start: Intent): ActivityController<CoreActivity> =
        Robolectric.buildActivity(CoreActivity::class.java, start).also { made += it }

    private fun ActivityController<CoreActivity>.opened(step: ActivityController<CoreActivity>.() -> Unit): ActivityController<CoreActivity> = also {
        step()
        get().lifecycleScope.coroutineContext.cancelChildren()
    }

    private fun <T> CoreActivity.field(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return CoreActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this) as T
    }

    private fun CoreActivity.put(name: String, value: Any) = CoreActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(this, value)

    private fun CoreActivity.savesTo(): File = field("saveFile")
    private fun CoreActivity.statesTo(): SaveStates = field("states")

    /** A game loaded in [player], played for two minutes, in front for longer than the quiet after a resume. */
    private fun loaded(player: CoreActivity, save: ByteArray, state: ByteArray): GLRetroView {
        val view = mockk<GLRetroView>(relaxed = true)
        every { view.gameLoaded } returns true
        every { view.serializeState(any()) } returns state
        player.put("retroView", view)
        player.put("saver", SramSaver(player.savesTo(), loaded = { true }, read = { save }))
        player.put("clockSaver", SramSaver(CoreSaves.clockFor(player.savesTo()), loaded = { true }, read = { ByteArray(0) }))
        player.put("playStartedAt", -120_000L)
        player.put("resumedAt", -60_000L)
        player.host = host
        return view
    }

    /** The control: left with Home, where the game is is kept. */
    @Test
    fun `a game left with Home keeps where it is`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        loaded(game, byteArrayOf(1), byteArrayOf(7, 7, 7))
        val states = game.statesTo()
        control.pause()
        assertNotNull("where the game was left", states.savedAt(SaveStates.RESUME))
    }

    /**
     * The system's font size changed while the game is in front (fontScale isn't among the
     * manifest's configChanges): Android makes the screen again. The player's process ends with the
     * old screen (#257) and the new one closes with "start it again", so where the game was must be
     * kept as for any other way it's left.
     */
    @Test
    fun `a game closed because a setting changed keeps where it is`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        loaded(game, byteArrayOf(1), byteArrayOf(7, 7, 7))
        val states = game.statesTo()
        ShadowProcess.reset()
        control.configurationChange(Configuration(game.resources.configuration).apply { fontScale = 1.3f })
        // The case: the old screen's process was ended, and the new screen closed itself.
        assertTrue("the player's process is ended", ShadowProcess.wasKilled(Process.myPid()))
        assertTrue("the screen made again closes", control.get() !== game && control.get().isFinishing)
        assertEquals(PlayerMessages.START_AGAIN, ShadowToast.getTextOfLatestToast())
        assertNotNull("where the game was is kept for the next start's Continue", states.savedAt(SaveStates.RESUME))
    }
}
