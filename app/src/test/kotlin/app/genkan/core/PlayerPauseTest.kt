package app.genkan.core

import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.os.Looper
import android.os.Process
import android.view.KeyEvent
import androidx.lifecycle.lifecycleScope
import app.genkan.cheevos.AchievementsSession
import app.genkan.cheevos.RaSettings
import com.swordfish.libretrodroid.GLRetroView
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.cancelChildren
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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

    private fun presses(view: GLRetroView): () -> Int {
        var n = 0
        every { view.sendKeyEvent(any(), any(), any()) } answers { n++ }
        return { n }
    }

    /** The control: while the game runs, the side change is three presses (out, turn, in), each down and up. */
    @Test
    fun `a side is changed with the core's own buttons while the game runs`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        val drive = FdsDrive(2)
        game.put("fdsDrive", drive)
        val sent = presses(view)
        assertTrue(game.field<ICoreSession>("session").swapDisk(1, 0))
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals(6, sent())
        assertEquals(1, drive.side)
    }

    /** The game goes on: its screen is in front and frames run again. */
    private fun goesOn(control: ActivityController<CoreActivity>) {
        control.resume()
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        control.get().put("framesRun", control.get().field<Long>("framesRun") + 5)
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
    }

    /**
     * On one screen the reader panel opens over the game and Android pauses the player under it; the
     * panel has the Disk chip. A paused core runs no frame, and a press is only a key held between
     * two frames: sent then, it would never be seen.
     */
    @Test
    fun `a side asked for while the game is paused is changed once it goes on`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        val drive = FdsDrive(2)
        game.put("fdsDrive", drive)
        val sent = presses(view)
        val session = game.field<ICoreSession>("session")
        control.pause()
        assertTrue(session.swapDisk(1, 0))
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals("nothing is sent to a core that doesn't run", 0, sent())
        assertEquals("the drive is as the game has it", 0, drive.side)
        assertArrayEquals("the reader shows the side it will be", intArrayOf(2, 1), session.disks())
        control.resume()
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals("back in front, but no frame has run yet", 0, sent())
        goesOn(control.pause())
        settled { sent() >= 6 }
        assertEquals(1, drive.side)
        // Once only.
        goesOn(control.pause())
        assertEquals(6, sent())
    }

    @Test
    fun `a side asked for and asked back while the game is paused changes nothing`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        game.put("fdsDrive", FdsDrive(2))
        val sent = presses(view)
        val session = game.field<ICoreSession>("session")
        control.pause()
        assertTrue(session.swapDisk(1, 0))
        assertTrue(session.swapDisk(0, 0))
        goesOn(control)
        assertEquals(0, sent())
    }

    /** The disk was out when the game paused, as its own state says: it's only turned and put in after. */
    @Test
    fun `a side change the game paused in the middle of is finished once it goes on`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        every { view.serializeState(any()) } returns FdsDriveTest.state(picked = 0, inserted = 0xFF)
        val drive = FdsDrive(2)
        game.put("fdsDrive", drive)
        val keys = mutableListOf<Int>()
        every { view.sendKeyEvent(KeyEvent.ACTION_DOWN, any(), any()) } answers { keys += secondArg<Int>() }
        assertTrue(game.field<ICoreSession>("session").swapDisk(1, 1_000))
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        assertEquals("the case: out, and waiting", listOf(KeyEvent.KEYCODE_BUTTON_R1), keys)
        control.pause()
        settled { game.field<Any?>("discAsked") != null }
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals("nothing more is sent while paused", 1, keys.size)
        goesOn(control)
        settled { keys.size >= 3 }
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1), keys)
        assertTrue(drive.has(1))
    }

    /** With no frame between, a game that looks for the open drive would never see it. */
    @Test
    fun `a disc asked for while the game is paused is changed once it goes on`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        every { view.getAvailableDisks(any()) } returns 2
        every { view.getCurrentDisk(any()) } returns 0
        every { view.ejectDisk(any()) } returns true
        every { view.insertDisk(any(), any()) } returns true
        control.pause()
        assertTrue(game.field<ICoreSession>("session").swapDisk(1, 0))
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        verify(exactly = 0) { view.ejectDisk(any()) }
        verify(exactly = 0) { view.insertDisk(any(), any()) }
        goesOn(control)
        settled { runCatching { verify(exactly = 1) { view.insertDisk(1, any()) } }.isSuccess }
        verify(exactly = 1) { view.ejectDisk(any()) }
    }

    /** The held core runs no frame either: what is left of the change waits for the menu to close. */
    @Test
    fun `a side change the menu opened in the middle of is finished once it closes`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        every { view.serializeState(any()) } returns FdsDriveTest.state(picked = 0, inserted = 0xFF)
        val drive = FdsDrive(2)
        game.put("fdsDrive", drive)
        val keys = mutableListOf<Int>()
        every { view.sendKeyEvent(KeyEvent.ACTION_DOWN, any(), any()) } answers { keys += secondArg<Int>() }
        assertTrue(game.field<ICoreSession>("session").swapDisk(1, 1_000))
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        assertEquals("the case: out, and waiting", listOf(KeyEvent.KEYCODE_BUTTON_R1), keys)
        game.call("openMenu")
        settled { game.field<Any?>("menuOverlay") != null || game.field<Any?>("menuScreen") != null }
        repeat(20) {
            // A held game's last picture is drawn again: frames, but none the core ran.
            game.put("framesRun", game.field<Long>("framesRun") + 5)
            shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals("nothing more is sent to a held core", 1, keys.size)
        game.call("menuAction", PauseMenu.Action.Back)
        settled {
            game.put("framesRun", game.field<Long>("framesRun") + 1)
            keys.size >= 3
        }
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals(listOf(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1), keys)
        assertTrue(drive.has(1))
    }

    private fun name(key: Int) = when (key) {
        KeyEvent.KEYCODE_BUTTON_R1 -> "R"
        KeyEvent.KEYCODE_BUTTON_L1 -> "L"
        else -> "?"
    }

    /** The pause menu holds the core as a pause does (LibretroDroid::step returns before retro_run): a press sent then is never seen. */
    @Test
    fun `a side change the menu holds the game in the middle of sends nothing to the held core`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        val drive = FdsDrive(2)
        game.put("fdsDrive", drive)
        val heldNow = java.util.concurrent.atomic.AtomicBoolean(false)
        every { view.setHeld(any()) } answers { heldNow.set(firstArg()) }
        val running = java.util.Collections.synchronizedList(mutableListOf<String>())
        val whileHeld = java.util.Collections.synchronizedList(mutableListOf<String>())
        every { view.sendKeyEvent(KeyEvent.ACTION_DOWN, any(), any()) } answers { (if (heldNow.get()) whileHeld else running) += name(secondArg()) }
        assertTrue(game.field<ICoreSession>("session").swapDisk(1, 1_000))
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        assertEquals("the case: out, and waiting", listOf("R"), running.toList())
        game.call("openMenu")
        settled { heldNow.get() && (game.field<Any?>("menuOverlay") != null || game.field<Any?>("menuScreen") != null) }
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals("drive says side 2 in=${drive.has(1)}; the core saw only ${running.toList()}; sent to the held core", emptyList<String>(), whileHeld.toList())
    }

    /** Asked back to side A while paused in the middle of a change to side B, and back in the game before that change noticed the pause. */
    @Test
    fun `asked back during a change a pause cut short, only the side asked last is put in`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        // The core, after the first R: side A picked, the drive empty.
        every { view.serializeState(any()) } returns FdsDriveTest.state(picked = 0, inserted = 0xFF)
        val drive = FdsDrive(2)
        game.put("fdsDrive", drive)
        val keys = java.util.Collections.synchronizedList(mutableListOf<String>())
        every { view.sendKeyEvent(KeyEvent.ACTION_DOWN, any(), any()) } answers { keys += name(secondArg()) }
        val session = game.field<ICoreSession>("session")
        assertTrue(session.swapDisk(1, 1_000))
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        assertEquals("the case: out, and waiting", listOf("R"), keys.toList())
        control.pause()
        assertTrue(session.swapDisk(0, 0))
        control.resume()
        framesRun(game)
        // The drive was empty on side A: one R puts side A in.
        assertEquals("keys sent; drive side=${drive.side} in=${drive.has(drive.side)} asked=${game.field<Any?>("discAsked")}", listOf("R", "R"), keys.toList())
    }

    /** The word popup holds the game as the menu does, from its first touch until it closes. */
    @Test
    fun `a side change the popup holds the game in the middle of is finished once it closes`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        every { view.serializeState(any()) } returns FdsDriveTest.state(picked = 0, inserted = 0xFF)
        game.put("fdsDrive", FdsDrive(2))
        val keys = java.util.Collections.synchronizedList(mutableListOf<String>())
        every { view.sendKeyEvent(KeyEvent.ACTION_DOWN, any(), any()) } answers { keys += name(secondArg()) }
        assertTrue(game.field<ICoreSession>("session").swapDisk(1, 1_000))
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        game.call("popupTouched")
        settled { game.field("held") }
        framesRun(game)
        assertEquals("nothing more is sent to a held core", listOf("R"), keys.toList())
        game.call("popupClosed")
        framesRun(game)
        assertEquals(listOf("R", "L", "R"), keys.toList())
    }

    /** The case the check for a newer ask must not lose: the same side asked again, before the cut change says so. */
    @Test
    fun `the same side asked again during a change a pause cut short is still put in`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        every { view.serializeState(any()) } returns FdsDriveTest.state(picked = 0, inserted = 0xFF)
        game.put("fdsDrive", FdsDrive(2))
        val keys = java.util.Collections.synchronizedList(mutableListOf<String>())
        every { view.sendKeyEvent(KeyEvent.ACTION_DOWN, any(), any()) } answers { keys += name(secondArg()) }
        val session = game.field<ICoreSession>("session")
        assertTrue(session.swapDisk(1, 1_000))
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
        control.pause()
        assertTrue(session.swapDisk(1, 0))
        control.resume()
        framesRun(game)
        assertEquals(listOf("R", "L", "R"), keys.toList())
    }

    /** A queued change waits for a state being loaded; frames keep running meanwhile. */
    @Test
    fun `a queued side change waits for a state being loaded`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(2))
        game.put("fdsDrive", FdsDrive(2))
        val keys = java.util.Collections.synchronizedList(mutableListOf<String>())
        every { view.sendKeyEvent(KeyEvent.ACTION_DOWN, any(), any()) } answers { keys += name(secondArg()) }
        control.pause()
        assertTrue(game.field<ICoreSession>("session").swapDisk(1, 0))
        val loading = kotlinx.coroutines.Job()
        game.put("stateWork", loading)
        control.resume()
        repeat(10) {
            game.put("framesRun", game.field<Long>("framesRun") + 5)
            shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
            Thread.sleep(20)
        }
        assertEquals("sent while the state was still loading (stateWork active=${loading.isActive})", emptyList<String>(), keys.toList())
        loading.complete()
        framesRun(game)
        assertEquals("once it has loaded", listOf("R", "L", "R"), keys.toList())
    }

    /** Eight seconds in which frames run, or a held game's last picture is drawn again. */
    private fun framesRun(game: CoreActivity) = repeat(40) {
        game.put("framesRun", game.field<Long>("framesRun") + 5)
        shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)
        Thread.sleep(20)
    }

    /** As a load picked then: nothing happens, and the menu stays. */
    @Test
    fun `hardcore picked while a state is being saved leaves the menu open`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(7, 7, 7))
        val session = mockk<AchievementsSession>(relaxed = true) {
            every { softcoreOnly } returns false
            every { hardcore } returns false
        }
        game.put("achievements", session)
        val held = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        every { view.setHeld(any()) } answers { held += firstArg<Boolean>() }
        val menuOpen = { game.field<Any?>("menuOverlay") != null || game.field<Any?>("menuScreen") != null }
        game.call("openMenu")
        settled(menuOpen)
        val saving = CountDownLatch(1)
        val saves = CountDownLatch(1)
        every { view.serializeState(any()) } answers {
            saving.countDown()
            saves.await(10, TimeUnit.SECONDS)
            byteArrayOf(7, 7, 7)
        }
        game.call("menuAction", PauseMenu.Action.Save(1))
        settled { saving.count == 0L }
        game.call("menuAction", PauseMenu.Action.Hardcore)
        saves.countDown()
        settled { game.field<kotlinx.coroutines.Job>("stateWork").isCompleted }
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        Thread.sleep(200)
        assertTrue("menu open ${menuOpen()}, held ${held.last()}: no menu is left to let the game go", menuOpen() || !held.last())
        assertFalse("not kept as chosen when it didn't happen", RaSettings(game).hardcore())
        // The save done, it can be picked.
        game.call("menuAction", PauseMenu.Action.Hardcore)
        settled { !held.last() }
        verify(exactly = 1) { session.setHardcore(true) }
    }

    /** A big state takes a while to load, and waits for a disc going in: time enough to open the menu again. */
    @Test
    fun `the menu opened while a state loads still holds the game after`() {
        val control = player(start(first)).opened { create() }.start().resume()
        val game = control.get()
        val view = loaded(game, byteArrayOf(1), byteArrayOf(7, 7, 7))
        val held = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        every { view.setHeld(any()) } answers { held += firstArg<Boolean>() }
        val loads = CountDownLatch(1)
        val loading = CountDownLatch(1)
        every { view.unserializeState(any(), any()) } answers {
            loading.countDown()
            loads.await(10, TimeUnit.SECONDS)
            true
        }
        game.statesTo().write(1, byteArrayOf(9))
        val menuOpen = { game.field<Any?>("menuOverlay") != null || game.field<Any?>("menuScreen") != null }
        game.call("openMenu")
        settled(menuOpen)
        game.call("menuAction", PauseMenu.Action.Load(1))
        settled { loading.count == 0L }
        assertFalse("the case: closed to load", menuOpen())
        game.call("openMenu")
        settled(menuOpen)
        loads.countDown()
        settled { game.field<kotlinx.coroutines.Job>("stateWork").isCompleted }
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        Thread.sleep(200)
        assertEquals("held under the open menu", true, held.last())
        game.call("menuAction", PauseMenu.Action.Back)
        settled { !held.last() }
    }

    private fun CoreActivity.call(name: String, vararg args: Any) {
        val method = CoreActivity::class.java.declaredMethods.first { it.name == name && it.parameterCount == args.size }
        method.apply { isAccessible = true }.invoke(this, *args)
    }

    /** Runs the main thread until [done]; what other threads do meanwhile counts too. */
    private fun settled(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertTrue("not done in time", done())
    }
}
