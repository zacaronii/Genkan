package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class StateMoverTest {
    @get:Rule val temp = TemporaryFolder()

    private val states by lazy { SaveStates(File(temp.root, "states"), "dolphin") { here } }
    /** What the fake core is in the middle of, and what it refuses. */
    private var now = "now"
    private var refuses = ""
    private val given = mutableListOf<String>()
    private var give: (String) -> Boolean = { (it != refuses).also { ok -> given += it; now = if (ok) it else "half of $it" } }
    private var here: Int? = null
    private var discIn: DiscNote? = null
    /** The disc a state was given with (from 0), and one the fake core doesn't take. */
    private val discs = mutableListOf<Int?>()
    private var notTaken = -1
    private val mover by lazy {
        StateMover(states, { now.toByteArray() }, { discIn }) { state, disc ->
            discs += disc
            when {
                disc == notTaken -> StateMover.Given.NO_DISC
                give(state.decodeToString()) -> StateMover.Given.DONE
                else -> StateMover.Given.REFUSED
            }
        }
    }

    private fun held(slot: Int) = (states.read(slot) as SaveStates.Read.State).bytes.decodeToString()

    @Test
    fun `a slot loaded is given to the core once where it was is kept`() {
        states.write(1, "slot 1".toByteArray())
        val kept = mutableListOf<String>()
        give = { kept += held(SaveStates.BEFORE_LOAD); true }
        assertEquals(StateMover.Loaded.Done(states.savedAt(1)!!), mover.load(1))
        assertEquals(listOf("now"), kept)
    }

    @Test
    fun `a refused slot puts the game back where it was`() {
        states.write(1, "slot 1".toByteArray())
        refuses = "slot 1"
        assertEquals(StateMover.Loaded.Refused(back = true), mover.load(1))
        assertEquals(listOf("slot 1", "now"), given)
        assertEquals("now", now)
    }

    @Test
    fun `a state goes to the core with the disc it was kept on`() {
        here = 3
        discIn = DiscNote(2, 3)
        mover.keep(1)
        discIn = DiscNote(1, 3)
        assertTrue(mover.load(1) is StateMover.Loaded.Done)
        assertTrue(mover.load(SaveStates.BEFORE_LOAD) is StateMover.Loaded.Done)
        assertEquals(listOf<Int?>(1, 0), discs)
    }

    @Test
    fun `a state that doesn't say its disc goes to the core as it always did`() {
        here = 3
        states.write(1, "slot 1".toByteArray())
        assertTrue(mover.load(1) is StateMover.Loaded.Done)
        assertEquals(listOf<Int?>(null), discs)
    }

    @Test
    fun `a state of other discs than those here isn't given, and nothing is kept for it`() {
        here = 1
        states.write(1, "slot 1".toByteArray(), disc = DiscNote(2, 3))
        states.write(SaveStates.BEFORE_LOAD, "before".toByteArray())
        assertEquals(StateMover.Loaded.OtherDiscs(DiscNote(2, 3)), mover.load(1))
        assertEquals(StateMover.Loaded.OtherDiscs(DiscNote(2, 3)), mover.hand(1))
        assertTrue(given.isEmpty())
        assertEquals("before", held(SaveStates.BEFORE_LOAD))
        assertEquals("slot 1", held(1))
    }

    @Test
    fun `a disc the core doesn't take leaves the game where it was`() {
        here = 3
        discIn = DiscNote(1, 3)
        states.write(1, "slot 1".toByteArray(), disc = DiscNote(3, 3))
        notTaken = 2
        assertEquals(StateMover.Loaded.DiscNotTaken(DiscNote(3, 3), back = true), mover.load(1))
        assertEquals(listOf("now"), given)
        assertEquals("slot 1", held(1))
    }

    @Test
    fun `the state before a load is loaded without keeping another over it`() {
        states.write(SaveStates.BEFORE_LOAD, "before".toByteArray())
        assertTrue(mover.load(SaveStates.BEFORE_LOAD) is StateMover.Loaded.Done)
        assertEquals("before", held(SaveStates.BEFORE_LOAD))
    }

    @Test
    fun `a slot that can't be read gives the core nothing`() {
        assertEquals(StateMover.Loaded.NotRead(SaveStates.Read.Empty), mover.load(2))
        assertTrue(given.isEmpty())
    }

    @Test
    fun `no room for a state is said, and the game plays on`() {
        states.write(1, "slot 1".toByteArray())
        give = { throw OutOfMemoryError() }
        assertTrue((mover.load(1) as StateMover.Loaded.NotRead).read is SaveStates.Read.Unreadable)
    }

    @Test
    fun `a core that gives no state leaves the slot as it was`() {
        states.write(1, "slot 1".toByteArray())
        now = ""
        assertEquals(0, mover.keep(1))
        assertEquals("slot 1", held(1))
    }

    @Test
    fun `a state isn't taken while another is being given`() {
        states.write(1, "slot 1".toByteArray())
        val giving = CountDownLatch(1)
        val done = CountDownLatch(1)
        give = { giving.countDown(); done.await(5, TimeUnit.SECONDS) }
        val load = thread { mover.load(1) }
        assertTrue(giving.await(5, TimeUnit.SECONDS))
        val leave = thread { mover.keep(SaveStates.RESUME) }
        leave.join(300)
        assertFalse("taken while the slot's was in memory", states.file(SaveStates.RESUME).exists())
        done.countDown()
        load.join()
        leave.join()
        assertTrue(states.file(SaveStates.RESUME).exists())
    }
}
