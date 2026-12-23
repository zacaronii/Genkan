package app.genkan.core

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.Process
import androidx.lifecycle.lifecycleScope
import com.swordfish.libretrodroid.GLRetroView
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * Which start the player goes by. Android makes its screen again from the start it had, after it
 * ended the player in the background, and gives a game still open every new one. Only scratch paths
 * and their times tell what was opened: no core runs here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlayerStartTest {

    private val app = RuntimeEnvironment.getApplication()
    private val roms = File(app.cacheDir, "roms")
    private val first = rom("first")
    private val second = rom("second")
    private val host = mockk<ICoreHost>(relaxed = true)
    private val made = mutableListOf<ActivityController<CoreActivity>>()
    private val stopped = CountDownLatch(1)

    @Before
    fun clean() {
        File(app.filesDir, TestSaves.FOLDER).deleteRecursively()
        // A start waits here, at getting the game's file ready: on a slow machine it would otherwise
        // reach the core before it's stopped ([opened]), and fail some later test.
        mockkObject(GameFile)
        every { GameFile.prepare(any(), any(), any(), any()) } answers {
            stopped.await(30, TimeUnit.SECONDS)
            GameFile.Prepared.Unplayable("no core runs here")
        }
    }

    @After
    fun close() {
        // Whatever was left to do on the main thread never reaches a core.
        made.forEach { runCatching { it.get().lifecycleScope.coroutineContext.cancelChildren(); it.get().finish() } }
        stopped.countDown()
        unmockkObject(GameFile)
    }

    private fun rom(name: String) = File(roms.apply { mkdirs() }, "$name.gb").apply { writeBytes(ByteArray(512) { name.length.toByte() }) }

    private fun start(rom: File, test: Boolean, newer: NewerSave? = null) = Intent(app, CoreActivity::class.java)
        .putExtra(CoreActivity.EXTRA_ROM, rom.path)
        .putExtra(CoreActivity.EXTRA_PLATFORM, "gb")
        .putExtra(CoreActivity.EXTRA_TEST, test)
        .also { if (newer != null) it.putExtra(CoreActivity.EXTRA_NEWER_SAVE, newer.name) }

    private fun player(start: Intent): ActivityController<CoreActivity> =
        Robolectric.buildActivity(CoreActivity::class.java, start).also { made += it }

    /** The player's screen made again from [old], its process having ended. */
    private fun ended(old: Intent) = player(old).create(Bundle()).start()

    /** Does [step], at which the player starts: the rest of the start, which would load a core, is stopped. */
    private fun ActivityController<CoreActivity>.opened(step: ActivityController<CoreActivity>.() -> Unit): ActivityController<CoreActivity> = also {
        step()
        get().lifecycleScope.coroutineContext.cancelChildren()
    }

    private fun scratches() = File(app.filesDir, TestSaves.FOLDER).walkTopDown().count { it.name == "battery" }

    private fun <T> CoreActivity.field(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return CoreActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this) as T
    }

    private fun CoreActivity.put(name: String, value: Any) = CoreActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(this, value)

    private fun CoreActivity.savesTo(): File = field("saveFile")
    private fun CoreActivity.statesTo(): SaveStates = field("states")

    /** A game loaded in [player]: its core gives [save] and [state]. */
    private fun loaded(player: CoreActivity, save: ByteArray, state: ByteArray) {
        val view = mockk<GLRetroView>(relaxed = true)
        every { view.gameLoaded } returns true
        every { view.serializeState(any()) } returns state
        player.put("retroView", view)
        player.put("saver", SramSaver(player.savesTo(), loaded = { true }, read = { save }))
        player.put("clockSaver", SramSaver(CoreSaves.clockFor(player.savesTo()), loaded = { true }, read = { ByteArray(0) }))
        player.put("playStartedAt", -120_000L)
        player.host = host
    }

    private fun settle(player: CoreActivity) {
        val end = System.currentTimeMillis() + 10_000
        while (!player.isFinishing && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("the game wasn't closed", player.isFinishing)
    }

    @Test
    fun `nothing is opened from the start an ended player had`() {
        val player = ended(start(first, test = true))
        assertEquals(0, scratches())
        assertEquals(null, player.get().field<File?>("startedRom"))
    }

    @Test
    fun `an ended player opens the game it is started with now`() {
        val player = ended(start(first, test = true, NewerSave.COPIED))
        player.opened { newIntent(start(second, test = true)) }.resume()
        assertEquals(second, player.get().field<File?>("startedRom"))
        assertEquals(1, scratches())
        assertFalse(player.get().isFinishing)
        assertFalse("the old answer about the save", player.get().intent.hasExtra(CoreActivity.EXTRA_NEWER_SAVE))
    }

    @Test
    fun `a test play after an ended real one writes to scratch`() {
        val player = ended(start(first, test = false))
        player.opened { newIntent(start(first, test = true)) }.resume()
        val root = File(app.filesDir, TestSaves.FOLDER).path
        assertTrue(player.get().savesTo().path.startsWith(root))
        assertTrue(player.get().statesTo().file(SaveStates.RESUME).path.startsWith(root))
    }

    @Test
    fun `a real play after an ended test play writes to the real saves`() {
        val player = ended(start(first, test = true))
        player.opened { newIntent(start(first, test = false)) }.resume()
        assertEquals(CoreSaves.fileFor("gb", CoreCatalog.forPlatform("gb")!!, first), player.get().savesTo())
        assertTrue(player.get().statesTo().file(SaveStates.RESUME).path.startsWith(File(app.filesDir, SaveStates.FOLDER).path))
        assertEquals(0, scratches())
    }

    @Test
    fun `a slot left empty by a kill while saving over it has the state it held again at the next start`() {
        val before = player(start(first, test = false)).opened { create() }.get().statesTo()
        before.write(1, byteArrayOf(1))
        before.write(2, byteArrayOf(2))
        before.write(2, byteArrayOf(3))
        // Killed between write's two renames: the state is out of its place, the new one not yet in it.
        val slot = before.file(1)
        assertTrue(slot.renameTo(File(slot.path + ".bak")))
        File(slot.path + ".part").writeBytes(byteArrayOf(9))
        val after = player(start(first, test = false)).opened { create() }.get().statesTo()
        assertArrayEquals(byteArrayOf(1), (after.read(1) as? SaveStates.Read.State)?.bytes)
        assertArrayEquals("a slot in use stays", byteArrayOf(3), (after.read(2) as SaveStates.Read.State).bytes)
        assertEquals("one never used too", SaveStates.Read.Empty, after.read(3))
    }

    @Test
    fun `an ended player opened again with no start closes and says so`() {
        val player = ended(start(first, test = true, NewerSave.COPIED)).resume()
        assertTrue(player.get().isFinishing)
        assertEquals(PlayerMessages.START_AGAIN, ShadowToast.getTextOfLatestToast())
        player.pause().stop().destroy()
        assertEquals(0, scratches())
    }

    @Test
    fun `another game is started once the open one is kept and closed under its own name`() {
        val player = player(start(first, test = true)).opened { create() }.start().resume()
        val game = player.get()
        val (save, states) = game.savesTo() to game.statesTo()
        loaded(game, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
        val next = start(second, test = false)
        player.newIntent(next)
        assertEquals("the open game's own start stays", first.path, game.intent.getStringExtra(CoreActivity.EXTRA_ROM))
        settle(game)
        verify(exactly = 0) { host.relaunch(any()) }
        assertArrayEquals(byteArrayOf(1, 2, 3), save.readBytes())
        assertArrayEquals(byteArrayOf(4, 5, 6), (states.read(SaveStates.RESUME) as SaveStates.Read.State).bytes)
        assertEquals("nothing of the other game's", 1, scratches())
        player.pause().stop().destroy()
        verify(exactly = 1) { host.relaunch(next) }
    }

    @Test
    fun `the launcher's word to close keeps and closes the open game`() {
        val player = player(start(first, test = true)).opened { create() }.start().resume()
        val game = player.get()
        loaded(game, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
        // As it arrives: on a thread of the binder's.
        Thread { game.field<app.genkan.core.ICoreSession>("session").quit() }.apply { start(); join() }
        settle(game)
        assertArrayEquals(byteArrayOf(1, 2, 3), game.savesTo().readBytes())
        assertArrayEquals(byteArrayOf(4, 5, 6), (game.statesTo().read(SaveStates.RESUME) as SaveStates.Read.State).bytes)
        player.pause().stop().destroy()
        verify(exactly = 0) { host.relaunch(any()) }
    }

    @Test
    fun `the same game goes on when it is started again`() {
        val player = player(start(first, test = true)).opened { create() }.start().resume()
        loaded(player.get(), byteArrayOf(1), byteArrayOf(2))
        player.newIntent(start(first, test = true, NewerSave.COPIED))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(player.get().isFinishing)
        player.pause().stop().destroy()
        verify(exactly = 0) { host.relaunch(any()) }
    }

    @Test
    fun `a test play of the game that is open for real closes it first`() = otherSaves(openAsTest = false)

    @Test
    fun `a real play of the game that is open as a test play closes it first`() = otherSaves(openAsTest = true)

    private fun otherSaves(openAsTest: Boolean) {
        val player = player(start(first, openAsTest)).opened { create() }.start().resume()
        val game = player.get()
        val save = game.savesTo()
        loaded(game, byteArrayOf(7, 8), byteArrayOf(9))
        val next = start(first, !openAsTest)
        player.newIntent(next)
        settle(game)
        assertEquals("the folder it writes to is fixed at its start", save, game.savesTo())
        assertArrayEquals(byteArrayOf(7, 8), save.readBytes())
        player.pause().stop().destroy()
        verify(exactly = 1) { host.relaunch(next) }
    }

    @Test
    fun `the process ends with the screen even when Android only takes it away`() {
        val player = player(start(first, test = true)).opened { create() }.start().resume()
        loaded(player.get(), byteArrayOf(1), byteArrayOf(2))
        ShadowProcess.reset()
        player.pause().stop().destroy()
        assertTrue(ShadowProcess.wasKilled(Process.myPid()))
        assertFalse(player.get().isFinishing)
        // Made again as Android does it, with the same start: closed with the message, its save as it was.
        val save = player.get().savesTo().readBytes()
        val again = ended(player.get().intent).resume()
        assertTrue(again.get().isFinishing)
        assertEquals(PlayerMessages.START_AGAIN, ShadowToast.getTextOfLatestToast())
        assertArrayEquals(save, player.get().savesTo().readBytes())
    }

    @Test
    fun `with the launcher out of reach the open game stays and says so`() {
        val player = player(start(first, test = true)).opened { create() }.start().resume()
        loaded(player.get(), byteArrayOf(1), byteArrayOf(2))
        player.get().host = null
        player.newIntent(start(second, test = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(player.get().isFinishing)
        assertEquals(PlayerMessages.CLOSE_FIRST, player.get().field<android.widget.TextView>("notice").text.toString())
    }

    private fun CoreActivity.system(core: String): File = CoreActivity::class.java.getDeclaredMethod("systemFolder", CoreDef::class.java)
        .apply { isAccessible = true }.invoke(this, CoreCatalog.byId(core)) as File

    @Test
    fun `a test play's core gets a copy of the system files, a real one's the files themselves`() {
        val real = File(app.filesDir, "system/dc/dc_nvmem.bin").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        File(app.filesDir, "system/PPSSPP").mkdirs()
        val test = player(start(first, test = true)).opened { create() }.get()
        val copy = File(test.system("flycast"), "dc/dc_nvmem.bin")
        assertArrayEquals(byteArrayOf(1), copy.readBytes())
        assertFalse("another core's bundled files", File(copy.parentFile!!.parentFile, "PPSSPP").exists())
        copy.writeBytes(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(1), real.readBytes())
        val owners = player(start(first, test = false)).opened { create() }.get()
        assertEquals(File(app.filesDir, "system"), owners.system("flycast"))
    }

    @Test
    fun `a save that fails at Home is said over what comes next, and not again while away`() {
        val control = player(start(first, test = true)).opened { create().start().resume().visible().windowFocusChanged(true) }
        val player = control.get()
        loaded(player, byteArrayOf(1), byteArrayOf(2))
        // Something where the save is first written: no write goes through.
        File(player.savesTo().path + ".genkan-part/in the way").mkdirs()
        val save = CoreActivity::class.java.getDeclaredMethod("save", Boolean::class.java).apply { isAccessible = true }
        val notice = PlayerMessages.notSaved("the save file couldn't be written", leaving = false)

        assertTrue("the case", player.hasWindowFocus())
        ShadowToast.reset()
        save.invoke(player, false)
        assertEquals(notice, player.field<android.widget.TextView>("notice").text.toString())
        assertEquals(0, ShadowToast.shownToastCount())

        control.pause()
        assertEquals(notice, ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
        player.field<android.widget.TextView>("notice").text = ""
        save.invoke(player, false)
        assertEquals(1, ShadowToast.shownToastCount())
        assertEquals("", player.field<android.widget.TextView>("notice").text.toString())

        control.resume()
        save.invoke(player, false)
        assertEquals("back in the game", notice, player.field<android.widget.TextView>("notice").text.toString())
    }

    @Test
    fun `closing a game whose save fails says so once`() {
        val control = player(start(first, test = true)).opened { create().start().resume().visible().windowFocusChanged(true) }
        val player = control.get()
        loaded(player, byteArrayOf(1), byteArrayOf(2))
        File(player.savesTo().path + ".genkan-part/in the way").mkdirs()
        ShadowToast.reset()
        CoreActivity::class.java.getDeclaredMethod("quit").apply { isAccessible = true }.invoke(player)
        settle(player)
        control.pause()
        assertEquals(PlayerMessages.notSaved("the save file couldn't be written", leaving = true), ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    /** What the player gives a core as memory cards, for [start] of a PS2 game; null where it doesn't start. */
    private fun cardsFor(start: Intent): Map<String, String>? {
        val player = player(start.putExtra(CoreActivity.EXTRA_PLATFORM, "ps2").putExtra(CoreActivity.EXTRA_CORE, "lrps2")).opened { create() }.get()
        val ask = CoreActivity::class.java.getDeclaredMethod("memoryCards", CoreDef::class.java).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return ask.invoke(player, CoreCatalog.byId("lrps2")) as Map<String, String>?
    }

    private val disc = File(roms, "disc.iso").apply { writeBytes(ByteArray(64)) }

    @Test
    fun `a PS2 game gets the cards it was started with`() {
        val one = File(app.cacheDir, "one.ps2").apply { writeText("1") }
        val two = File(app.cacheDir, "two.ps2").apply { writeText("2") }
        assertEquals(
            mapOf("genkan_memory_card_1" to one.path, "genkan_memory_card_2" to two.path),
            cardsFor(start(disc, test = false).putExtra(CoreActivity.EXTRA_CARD_1, one.path).putExtra(CoreActivity.EXTRA_CARD_2, two.path)),
        )
        assertEquals(mapOf("genkan_memory_card_1" to one.path), cardsFor(start(disc, test = false).putExtra(CoreActivity.EXTRA_CARD_1, one.path)))
    }

    @Test
    fun `without its card a PS2 game doesn't start`() {
        val one = File(app.cacheDir, "one.ps2").apply { writeText("1") }
        val gone = File(app.cacheDir, "gone.ps2").path
        assertEquals(null, cardsFor(start(disc, test = false)))
        assertEquals(null, cardsFor(start(disc, test = false).putExtra(CoreActivity.EXTRA_CARD_1, gone)))
        assertEquals(null, cardsFor(start(disc, test = false).putExtra(CoreActivity.EXTRA_CARD_1, one.path).putExtra(CoreActivity.EXTRA_CARD_2, gone)))
    }

    @Test
    fun `a PS2 test play gets a new card in its scratch, whatever it was started with`() {
        val one = File(app.cacheDir, "one.ps2").apply { writeText("1") }
        val card = File(cardsFor(start(disc, test = true).putExtra(CoreActivity.EXTRA_CARD_1, one.path))!!.values.single())
        assertTrue(card.path, card.path.startsWith(File(app.filesDir, TestSaves.FOLDER).path))
        assertEquals(Ps2Card.SIZE.toLong(), card.length())
        assertFalse(Ps2Card.hasSaves(card.readBytes()))
    }

    private fun CoreActivity.shortcut(shortcut: PadChords.Shortcut) = stateWork {
        CoreActivity::class.java.getDeclaredMethod("startShortcut", PadChords.Shortcut::class.java).apply { isAccessible = true }.invoke(this, shortcut)
    }

    /** Presses [action]'s row in the pause menu, which is up. */
    private fun CoreActivity.menu(action: PauseMenu.Action) = stateWork {
        put("menuOverlay", PauseMenuView(this))
        CoreActivity::class.java.getDeclaredMethod("menuAction", PauseMenu.Action::class.java).apply { isAccessible = true }.invoke(this, action)
    }

    /** Does [ask], and waits for the state it saves or loads. */
    private fun CoreActivity.stateWork(ask: () -> Unit) {
        ask()
        runBlocking { withTimeout(10_000) { field<Job>("stateWork").join() } }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun SaveStates.held(slot: Int) = (read(slot) as? SaveStates.Read.State)?.bytes?.toList()

    @Test
    fun `after a state where the game was left is loaded, saving a state still goes into the slot`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        loaded(game, byteArrayOf(1), byteArrayOf(9))
        every { game.field<GLRetroView>("retroView").unserializeState(any()) } returns true
        val states = game.statesTo()
        for (left in listOf(SaveStates.RESUME, SaveStates.RESUME_BEFORE, SaveStates.RESUME_BEFORE_THAT)) {
            // Three plays' ends, the newest last; the slots are empty.
            for (n in 1..3) states.write(SaveStates.RESUME, byteArrayOf(n.toByte()))
            (1..SaveStates.SLOTS).forEach { states.file(it).delete() }
            game.menu(PauseMenu.Action.Load(left))
            game.shortcut(PadChords.Shortcut.SAVE_STATE)
            assertEquals(
                "after loading $left", listOf(listOf<Byte>(3), listOf<Byte>(2), listOf<Byte>(1), listOf<Byte>(9)),
                listOf(SaveStates.RESUME, SaveStates.RESUME_BEFORE, SaveStates.RESUME_BEFORE_THAT, 1).map { states.held(it) },
            )
        }
    }

    /** The core of [game] with [sram] as its save RAM, which a state's load sets to [then]; [during] runs just after, before the load is over. */
    private fun savingCore(game: CoreActivity, sram: ByteArray, then: ByteArray, during: () -> Unit = {}) {
        var now = sram
        loaded(game, sram, byteArrayOf(4))
        game.put("saver", SramSaver(game.savesTo(), loaded = { true }, read = { now }))
        every { game.field<GLRetroView>("retroView").unserializeState(any()) } answers {
            now = then
            during()
            true
        }
    }

    /** Whether every [tick] was over in time, not held up by a load. */
    @Volatile private var ticked = true

    /** The 30-second tick, on its own thread. */
    private fun CoreActivity.tick() = Thread {
        CoreActivity::class.java.getDeclaredMethod("save", Boolean::class.java).apply { isAccessible = true }.invoke(this, false)
    }.run {
        start()
        join(5_000)
        if (isAlive) ticked = false
    }

    @Test
    fun `a save tick while a state loads doesn't write the state's old save over the game's`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        savingCore(game, sram = byteArrayOf(2, 2), then = byteArrayOf(1, 1)) { game.tick() }
        game.statesTo().write(1, byteArrayOf(5))
        game.shortcut(PadChords.Shortcut.LOAD_STATE)
        verify(exactly = 1) { game.field<GLRetroView>("retroView").unserializeState(any()) }
        assertArrayEquals(byteArrayOf(2, 2), game.savesTo().readBytes())
        game.tick()
        assertArrayEquals("nor after", byteArrayOf(2, 2), game.savesTo().readBytes())
        assertTrue("the tick waited for the load", ticked)
    }

    @Test
    fun `nor while the player continues where they left off`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        savingCore(game, sram = byteArrayOf(2, 2), then = byteArrayOf(1, 1)) { game.tick() }
        game.tick()
        game.statesTo().write(SaveStates.RESUME, byteArrayOf(5))
        game.put("resumeAsking", true)
        game.stateWork {
            CoreActivity::class.java.getDeclaredMethod("answerResume", Resume.Choice::class.java).apply { isAccessible = true }.invoke(game, Resume.Choice.CONTINUE)
        }
        verify(exactly = 1) { game.field<GLRetroView>("retroView").unserializeState(any()) }
        assertArrayEquals(byteArrayOf(2, 2), game.savesTo().readBytes())
        assertTrue("the tick waited for the load", ticked)
    }

    @Test
    fun `a state isn't loaded over a save that couldn't be written`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        savingCore(game, sram = byteArrayOf(2, 2), then = byteArrayOf(1, 1))
        game.statesTo().write(1, byteArrayOf(5))
        // Something where the save is first written: no write goes through.
        val inTheWay = File(game.savesTo().path + ".genkan-part/in the way").apply { mkdirs() }
        game.shortcut(PadChords.Shortcut.LOAD_STATE)
        inTheWay.parentFile!!.deleteRecursively()
        game.tick()
        assertArrayEquals("the game's save, once it can be written", byteArrayOf(2, 2), game.savesTo().readBytes())
        // And then the state loads.
        game.shortcut(PadChords.Shortcut.LOAD_STATE)
        verify(exactly = 1) { game.field<GLRetroView>("retroView").unserializeState(any()) }
    }

    @Test
    fun `nor is where the player left off, when the game saved behind the question`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        savingCore(game, sram = byteArrayOf(2, 2), then = byteArrayOf(1, 1))
        game.statesTo().write(SaveStates.RESUME, byteArrayOf(5))
        val inTheWay = File(game.savesTo().path + ".genkan-part/in the way").apply { mkdirs() }
        // The game runs on behind the question, and its save fails.
        game.put("resumeAsking", true)
        game.tick()
        game.stateWork {
            CoreActivity::class.java.getDeclaredMethod("answerResume", Resume.Choice::class.java).apply { isAccessible = true }.invoke(game, Resume.Choice.CONTINUE)
        }
        verify(exactly = 0) { game.field<GLRetroView>("retroView").unserializeState(any()) }
        assertFalse("the question is over", game.field("resumeAsking"))
        inTheWay.parentFile!!.deleteRecursively()
        game.tick()
        assertArrayEquals(byteArrayOf(2, 2), game.savesTo().readBytes())
    }

    @Test
    fun `nor a save that fails just before the load`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        savingCore(game, sram = byteArrayOf(2, 2), then = byteArrayOf(1, 1))
        game.statesTo().write(1, byteArrayOf(5))
        val inTheWay = File(game.savesTo().path + ".genkan-part/in the way")
        // The load's own save goes through; the game saves again, and the tick's write fails.
        var now = byteArrayOf(2, 2)
        val saver = SramSaver(game.savesTo(), loaded = { true }, read = { now })
        game.put("saver", io.mockk.spyk(saver) {
            every { whileLoading<StateMover.Loaded?>(any()) } answers {
                now = byteArrayOf(3, 3)
                inTheWay.mkdirs()
                save()
                callOriginal()
            }
        })
        game.shortcut(PadChords.Shortcut.LOAD_STATE)
        verify(exactly = 0) { game.field<GLRetroView>("retroView").unserializeState(any()) }
        inTheWay.parentFile!!.deleteRecursively()
        game.tick()
        assertArrayEquals(byteArrayOf(3, 3), game.savesTo().readBytes())
    }

    @Test
    fun `a loaded state's old clock isn't written over the cartridge's`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        val clock = CoreSaves.clockFor(game.savesTo())
        // Set by the player since the state was saved: a state has the clock in it (Snes9x's do).
        var now = byteArrayOf(8, 8)
        savingCore(game, sram = byteArrayOf(2, 2), then = byteArrayOf(1, 1)) {
            now = byteArrayOf(7, 7)
            game.tick()
        }
        game.put("clockSaver", SramSaver(clock, loaded = { true }, read = { now }))
        game.statesTo().write(1, byteArrayOf(5))
        game.shortcut(PadChords.Shortcut.LOAD_STATE)
        assertArrayEquals("while it loads", byteArrayOf(8, 8), clock.readBytes())
        game.tick()
        assertArrayEquals("nor after", byteArrayOf(8, 8), clock.readBytes())
        // The game moves the clock on from there: that is written.
        now = byteArrayOf(7, 9)
        game.tick()
        assertArrayEquals(byteArrayOf(7, 9), clock.readBytes())
    }

    @Test
    fun `a state isn't loaded over a clock that couldn't be written`() {
        val game = player(start(first, test = true)).opened { create() }.start().resume().get()
        val clock = CoreSaves.clockFor(game.savesTo())
        var now = byteArrayOf(8, 8)
        savingCore(game, sram = byteArrayOf(2, 2), then = byteArrayOf(1, 1)) { now = byteArrayOf(7, 7) }
        game.put("clockSaver", SramSaver(clock, loaded = { true }, read = { now }))
        game.statesTo().write(1, byteArrayOf(5))
        // Something where the clock is first written: only its write fails.
        val inTheWay = File(clock.path + ".genkan-part/in the way").apply { mkdirs() }
        game.shortcut(PadChords.Shortcut.LOAD_STATE)
        assertArrayEquals("the case", byteArrayOf(2, 2), game.savesTo().readBytes())
        assertEquals("Couldn't load Slot 1: the game's own save isn't written yet (the save file couldn't be written)", game.field<android.widget.TextView>("notice").text.toString())
        inTheWay.parentFile!!.deleteRecursively()
        game.tick()
        assertArrayEquals(byteArrayOf(8, 8), clock.readBytes())
        // And then the state loads.
        game.shortcut(PadChords.Shortcut.LOAD_STATE)
        verify(exactly = 1) { game.field<GLRetroView>("retroView").unserializeState(any()) }
    }
}
