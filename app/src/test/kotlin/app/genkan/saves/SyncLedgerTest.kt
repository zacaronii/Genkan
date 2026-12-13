package app.genkan.saves

import app.genkan.saves.StateSync.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SyncLedgerTest {
    @get:Rule val folder = TemporaryFolder()

    private fun ledger() = SyncLedger(File(folder.root, SyncLedger.FILE))

    @Test
    fun `games waiting, conflicts and state marks are kept across restarts, and cleared`() {
        ledger().markPending(7, waiting = true)
        ledger().markPending(9, waiting = true)
        ledger().setConflict(7, "here", 1234)
        ledger().setStateMark(7, SyncLedger.StateMark(100, 200))
        assertEquals(setOf(7L, 9L), ledger().pending())
        assertEquals(mapOf(7L to 1234L), ledger().conflicts())
        assertEquals(SyncLedger.StateMark(100, 200), ledger().stateMark(7))
        ledger().markPending(7, waiting = false)
        ledger().setConflict(7, "here", null)
        ledger().setStateMark(7, null)
        assertEquals(setOf(9L), ledger().pending())
        assertTrue(ledger().conflicts().isEmpty())
        assertNull(ledger().stateMark(7))
    }

    @Test
    fun `a conflict kept before its place was noted counts for each place, until it's settled`() {
        File(folder.root, SyncLedger.FILE).writeText("""{"version":2,"conflicts":{"7":1234}}""")
        assertEquals(1234L, ledger().conflict(7, "here"))
        assertEquals(1234L, ledger().conflict(7, "there"))
        assertNull(ledger().conflict(8, "here"))
        ledger().setConflict(7, "here", null)
        assertTrue(ledger().conflicts().isEmpty())
        // One with its place is that place's alone.
        ledger().setConflict(7, "here", 5)
        assertEquals(5L, ledger().conflict(7, "here"))
        assertNull(ledger().conflict(7, "there"))
    }

    @Test
    fun `no file, or one that doesn't read, is nothing waiting`() {
        assertTrue(ledger().pending().isEmpty())
        File(folder.root, SyncLedger.FILE).writeText("{not json")
        assertTrue(ledger().pending().isEmpty())
        assertTrue(ledger().conflicts().isEmpty())
    }

    @Test
    fun `a test play's sync is filed as genkan-test, never the real slot or emulator`() {
        val test = SyncScope(test = true)
        assertEquals("genkan-test", test.slot)
        assertEquals("genkan-test", test.emulator("mgba"))
        assertEquals("genkan-test", test.stateEmulator("lrps2"))
        val real = SyncScope(test = false)
        assertEquals(SaveSync.SLOT, real.slot)
        assertEquals("mgba", real.emulator("mgba"))
        assertEquals("genkan-lrps2", real.stateEmulator("lrps2"))
    }

    @Test
    fun `the resume state goes where it changed, never older over newer, and both changed keeps both`() {
        val mark = SyncLedger.StateMark(serverUpdatedAt = 1_000, localModified = 2_000)
        assertEquals(Action.NOTHING, StateSync.decide(null, null, null))
        assertEquals(Action.UPLOAD_NEW, StateSync.decide(local = 5, server = null, mark = null))
        assertEquals(Action.DOWNLOAD, StateSync.decide(local = null, server = 5, mark = null))
        assertEquals(Action.NOTHING, StateSync.decide(local = 2_000, server = 1_000, mark = mark))
        // Played here since: up it goes.
        assertEquals(Action.UPLOAD_REPLACE, StateSync.decide(local = 3_000, server = 1_000, mark = mark))
        // Played elsewhere since, and newer: down it comes.
        assertEquals(Action.DOWNLOAD, StateSync.decide(local = 2_000, server = 4_000, mark = mark))
        // RomM's changed but is older than the device's: the device's stays.
        assertEquals(Action.NOTHING, StateSync.decide(local = 2_000, server = 1_500, mark = mark))
        // Both changed, or both there and never synced from here: both kept.
        assertEquals(Action.KEEP_BOTH, StateSync.decide(local = 3_000, server = 4_000, mark = mark))
        assertEquals(Action.KEEP_BOTH, StateSync.decide(local = 3_000, server = 4_000, mark = null))
        // Never synced from here but the same size on both sides: the same state, nothing to move.
        assertEquals(Action.NOTHING, StateSync.decide(local = 3_000, server = 4_000, mark = null, sameSize = true))
    }

    @Test
    fun `RomM's times read with or without a zone, and an older save never replaces a newer one`() {
        assertEquals(1_796_000_000_000L, StateSync.millis("2026-11-30T00:53:20Z"))
        assertEquals(1_796_000_000_000L, StateSync.millis("2026-11-30T00:53:20"))
        assertEquals(1_796_000_000_000L, StateSync.millis("2026-11-30T00:53:20+00:00"))
        assertEquals(1_796_000_000_123L, StateSync.millis("2026-11-30T00:53:20.123456+00:00"))
        assertNull(StateSync.millis("not a time"))
        assertNull(StateSync.millis(""))
        assertTrue(StateSync.olderThanLocal("2026-11-30T00:53:20Z", 1_796_000_000_001L))
        assertFalse(StateSync.olderThanLocal("2026-11-30T00:53:20Z", 1_795_999_999_999L))
        assertFalse(StateSync.olderThanLocal(null, 1L))
        assertFalse(StateSync.olderThanLocal("2026-11-30T00:53:20Z", null))
    }
}
