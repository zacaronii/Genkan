package app.genkan.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptRetryTest {
    private val anotherBuild = "this script is for another build of the game"

    @Test
    fun `another build is tried again through the game's first minute`() {
        assertTrue(ScriptRetry.again(anotherBuild, nowMs = 59_999, startedMs = 0, stateLoadedMs = null))
        assertFalse(ScriptRetry.again(anotherBuild, nowMs = 60_000, startedMs = 0, stateLoadedMs = null))
    }

    @Test
    fun `and through a minute after a savestate load`() {
        assertTrue(ScriptRetry.again(anotherBuild, nowMs = 200_000, startedMs = 0, stateLoadedMs = 150_000))
        assertFalse(ScriptRetry.again(anotherBuild, nowMs = 210_000, startedMs = 0, stateLoadedMs = 150_000))
    }

    @Test
    fun `a cartridge's refusal is final at once, its code there from the start`() {
        assertFalse(ScriptRetry.again(anotherBuild, nowMs = 1_000, startedMs = 0, stateLoadedMs = null, fromStart = true))
        assertFalse(ScriptRetry.again(anotherBuild, nowMs = 200_000, startedMs = 0, stateLoadedMs = 199_000, fromStart = true))
        assertTrue(CartridgeImage.covers("genesis") && CartridgeImage.covers("gb") && !CartridgeImage.covers("psx"))
    }

    @Test
    fun `any other refusal is final`() {
        for (error in listOf("the script needs a later reader runtime (level 2, this one is 1)", "the script needs vram, which this host doesn't give out", "[string \"x.lua\"]:1: syntax error")) {
            assertFalse(error, ScriptRetry.again(error, nowMs = 1, startedMs = 0, stateLoadedMs = null))
        }
    }

    @Test
    fun `a script asked for before the core has loaded the game is tried again through the first minute, a cartridge's too`() {
        assertTrue(ScriptRetry.again(ScriptRetry.NO_GAME, nowMs = 1_000, startedMs = 0, stateLoadedMs = null, fromStart = true))
        assertTrue(ScriptRetry.again(ScriptRetry.NO_GAME, nowMs = 59_999, startedMs = 0, stateLoadedMs = null))
        assertFalse(ScriptRetry.again(ScriptRetry.NO_GAME, nowMs = 60_000, startedMs = 0, stateLoadedMs = null))
        assertFalse(ScriptRetry.anotherBuild(ScriptRetry.NO_GAME))
    }
}
