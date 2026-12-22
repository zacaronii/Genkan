package app.genkan.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DualScreenReducerTest {

    private val start = DualScreenStatus(secondaryDisplayId = 2)

    @Test
    fun `the companion landing on the secondary display turns dual mode on`() {
        val status = DualScreenReducer.onLowerPlaced(start, displayId = 2)
        assertEquals(ScreenMode.DUAL, status.mode)
        assertEquals(2, status.lowerDisplayId)
        assertTrue(status.secondaryUsable)
    }

    @Test
    fun `the companion landing on the default display latches single-screen`() {
        val status = DualScreenReducer.onLowerPlaced(start, displayId = 0)
        assertEquals(ScreenMode.SINGLE, status.mode)
        assertNull(status.lowerDisplayId)
        assertFalse(status.secondaryUsable)
        assertFalse(status.companionEnabled)
    }

    @Test
    fun `the latch survives an environment refresh and clears only on reprobe`() {
        val refused = DualScreenReducer.onLowerPlaced(start, displayId = 0)
        val refreshed = DualScreenReducer.withEnvironment(
            refused, isDefaultHome = true, homeAliasEnabled = true, companionEnabled = false, secondaryDisplayId = 2
        )
        assertFalse(refreshed.secondaryUsable)
        assertTrue(DualScreenReducer.reprobe(refreshed).secondaryUsable)
    }

    @Test
    fun `losing the companion's display drops to single mode`() {
        val dual = DualScreenReducer.onLowerPlaced(start, displayId = 2)
        val refreshed = DualScreenReducer.withEnvironment(
            dual, isDefaultHome = true, homeAliasEnabled = true, companionEnabled = true, secondaryDisplayId = null
        )
        assertEquals(ScreenMode.SINGLE, refreshed.mode)
        assertNull(refreshed.lowerDisplayId)
    }

    @Test
    fun `a stale destroy for another display leaves the running companion alone`() {
        val dual = DualScreenReducer.onLowerPlaced(start, displayId = 2)
        assertEquals(dual, DualScreenReducer.onLowerGone(dual, displayId = 0))
        assertEquals(ScreenMode.SINGLE, DualScreenReducer.onLowerGone(dual, displayId = 2).mode)
    }

    @Test
    fun `releasing the bottom screen disables the companion`() {
        val dual = DualScreenReducer.onLowerPlaced(start, displayId = 2)
        val released = DualScreenReducer.onReleased(dual)
        assertEquals(ScreenMode.SINGLE, released.mode)
        assertFalse(released.companionEnabled)
    }

    private val home = DualScreenStatus(secondaryDisplayId = 2, isDefaultHome = true)

    @Test
    fun `a missing companion is started on the secondary display`() {
        assertEquals(2, DualScreenReducer.companionTarget(home))
    }

    @Test
    fun `a running companion, another home app, a released or refused bottom screen start nothing`() {
        assertNull(DualScreenReducer.companionTarget(DualScreenReducer.onLowerPlaced(home, displayId = 2)))
        assertNull(DualScreenReducer.companionTarget(home.copy(isDefaultHome = false)))
        assertNull(DualScreenReducer.companionTarget(DualScreenReducer.onReleased(home)))
        assertNull(DualScreenReducer.companionTarget(DualScreenReducer.onLowerPlaced(home, displayId = 0)))
        assertNull(DualScreenReducer.companionTarget(home.copy(secondaryDisplayId = null)))
    }

    @Test
    fun `a bottom panel still off as Home resumes starts the companion once it reads on`() {
        fun seen(secondary: Int?) = DualScreenReducer.withEnvironment(
            DualScreenStatus(), isDefaultHome = true, homeAliasEnabled = true, companionEnabled = true, secondaryDisplayId = secondary,
        )
        // Off: DisplayFilter leaves it out, so there's nowhere to start it yet.
        assertNull(DualScreenReducer.companionTarget(seen(secondary = null)))
        // On a moment later (the display listener's refresh): started there.
        assertEquals(4, DualScreenReducer.companionTarget(seen(secondary = 4)))
    }

    @Test
    fun `a two-screen device stays one with its lower screen asleep or the companion not placed yet`() {
        // A fresh process: nothing placed; the bottom panel asleep, so not the companion's display.
        val asleep = DualScreenReducer.withEnvironment(
            DualScreenStatus(), isDefaultHome = true, homeAliasEnabled = true, companionEnabled = true,
            secondaryDisplayId = null, secondScreenPresent = true,
        )
        assertEquals(ScreenMode.SINGLE, asleep.mode)
        assertTrue(asleep.secondScreenPresent)
        val awake = DualScreenReducer.withEnvironment(
            DualScreenStatus(), isDefaultHome = true, homeAliasEnabled = true, companionEnabled = true,
            secondaryDisplayId = 2, secondScreenPresent = true,
        )
        assertTrue(awake.secondScreenPresent)
        val oneScreen = DualScreenReducer.withEnvironment(
            DualScreenStatus(), isDefaultHome = true, homeAliasEnabled = true, companionEnabled = true,
            secondaryDisplayId = null, secondScreenPresent = false,
        )
        assertFalse(oneScreen.secondScreenPresent)
    }
}
