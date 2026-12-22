package app.genkan.play

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayKeepTest {
    private val hour = 60 * 60 * 1000L
    private val start = 1_000_000_000L

    @Test
    fun `a play the device rebooted since ended at the boot`() {
        val boot = start + 2 * hour
        assertEquals(boot, PlayKeep.staleEnd(start, now = start + 3 * hour, bootAt = boot, lastSeen = null))
        assertEquals(boot, PlayKeep.staleEnd(start, now = start + 3 * hour, bootAt = boot, lastSeen = start + 3 * hour))
    }

    @Test
    fun `with usage access, a game out of sight for six hours ended when it was last seen`() {
        val boot = start - hour
        val seen = start + hour
        assertNull(PlayKeep.staleEnd(start, now = seen + 5 * hour, bootAt = boot, lastSeen = seen))
        assertEquals(seen, PlayKeep.staleEnd(start, now = seen + 7 * hour, bootAt = boot, lastSeen = seen))
    }

    @Test
    fun `without usage access, a play older than twelve hours ends now`() {
        val boot = start - hour
        assertNull(PlayKeep.staleEnd(start, now = start + 11 * hour, bootAt = boot, lastSeen = null))
        assertEquals(start + 13 * hour, PlayKeep.staleEnd(start, now = start + 13 * hour, bootAt = boot, lastSeen = null))
    }
}
