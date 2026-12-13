package app.genkan.ui

import app.genkan.saves.SyncCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveSyncLineTest {
    @Test
    fun `the status says in step, waiting, or conflicts first`() {
        assertEquals("In step with RomM", saveSyncLine(SyncCounts(0, 0)).value)
        assertFalse(saveSyncLine(SyncCounts(0, 0)).attention)
        assertEquals("In step with RomM, but for 1 game that can't be synced yet (the game's details say why)", saveSyncLine(SyncCounts(0, 0, 1)).value)
        assertFalse(saveSyncLine(SyncCounts(0, 0, 1)).attention)
        assertEquals("2 games waiting to sync with RomM (tried again when online)", saveSyncLine(SyncCounts(2, 0)).value)
        val both = saveSyncLine(SyncCounts(1, 1))
        assertEquals("1 conflict to settle in the game's details, 1 waiting to sync", both.value)
        assertTrue(both.attention)
    }
}
