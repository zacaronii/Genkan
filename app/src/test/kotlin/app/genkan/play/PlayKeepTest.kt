package app.genkan.play

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayKeepTest {
    private val hour = 60 * 60 * 1000L
    private val start = 1_000_000_000L

    @Test
    fun `a play the device rebooted since ended at the reboot`() {
        val reboot = start + 2 * hour
        assertEquals(reboot, PlayKeep.staleEnd(start, now = start + 3 * hour, rebootedAt = reboot, lastSeen = null))
        assertEquals(reboot, PlayKeep.staleEnd(start, now = start + 3 * hour, rebootedAt = reboot, lastSeen = start + 3 * hour))
    }

    @Test
    fun `a reboot is told by the boot count, never by the clock`() {
        // The same boot, the clock moved forward by NTP since: no reboot.
        assertNull(PlayKeep.rebootedAt(start, startedBoot = 7, bootNow = 7, now = start + 5 * hour, sinceBootMs = 60_000))
        // Another boot: ended at the clock's guess of the boot, never before the start.
        assertEquals(start + 4 * hour, PlayKeep.rebootedAt(start, startedBoot = 7, bootNow = 8, now = start + 5 * hour, sinceBootMs = hour))
        assertEquals(start, PlayKeep.rebootedAt(start, startedBoot = 7, bootNow = 8, now = start + hour, sinceBootMs = 3 * hour))
        // A play from before the boot was noted, or no count to read: nothing to go by.
        assertNull(PlayKeep.rebootedAt(start, startedBoot = null, bootNow = 8, now = start + hour, sinceBootMs = 60_000))
        assertNull(PlayKeep.rebootedAt(start, startedBoot = 7, bootNow = null, now = start + hour, sinceBootMs = 60_000))
    }

    @Test
    fun `with usage access, a game out of sight for six hours ended when it was last seen`() {
        val seen = start + hour
        assertNull(PlayKeep.staleEnd(start, now = seen + 5 * hour, rebootedAt = null, lastSeen = seen))
        assertEquals(seen, PlayKeep.staleEnd(start, now = seen + 7 * hour, rebootedAt = null, lastSeen = seen))
    }

    @Test
    fun `without usage access, a play older than twelve hours ends now`() {
        assertNull(PlayKeep.staleEnd(start, now = start + 11 * hour, rebootedAt = null, lastSeen = null))
        assertEquals(start + 13 * hour, PlayKeep.staleEnd(start, now = start + 13 * hour, rebootedAt = null, lastSeen = null))
    }

    @Test
    fun `no time in front since the start says nothing, so the play isn't ended at its start and dropped`() {
        val pkg = "org.ppsspp.ppsspp"
        // Usage access on, but no events of the emulator's after the start (lost while asleep).
        val measured = PlayTime.measure(start, start + 7 * hour, pkg, emptyList())
        assertEquals(0L, measured.durationMs)
        assertNull(PlayKeep.lastSeen(measured))
        assertNull(PlayKeep.staleEnd(start, now = start + 7 * hour, rebootedAt = null, lastSeen = PlayKeep.lastSeen(measured)))
        // It falls back to the play's whole age.
        assertEquals(start + 13 * hour, PlayKeep.staleEnd(start, now = start + 13 * hour, rebootedAt = null, lastSeen = PlayKeep.lastSeen(measured)))
        // With a stretch in front, its end is when the game was last seen.
        assertEquals(start + hour, PlayKeep.lastSeen(Measured(endedAt = start + hour, durationMs = hour)))
        assertNull(PlayKeep.lastSeen(null))
    }
}
