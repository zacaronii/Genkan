package app.genkan.core

import com.swordfish.libretrodroid.GLRetroView
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerMessagesTest {
    @Test
    fun `a failed load names its reason`() {
        assertEquals("mGBA couldn't load the game file", PlayerMessages.loadError(GLRetroView.ERROR_LOAD_GAME, "mGBA"))
        assertEquals("mGBA couldn't be started", PlayerMessages.loadError(GLRetroView.ERROR_LOAD_LIBRARY, "mGBA"))
        assertEquals("PPSSPP needs graphics this device doesn't have", PlayerMessages.loadError(GLRetroView.ERROR_GL_NOT_COMPATIBLE, "PPSSPP"))
        assertEquals("mGBA stopped with an error", PlayerMessages.loadError(99, "mGBA"))
    }

    @Test
    fun `a stream that won't open or stopped is said, not left silent`() {
        assertEquals("No sound: the sound stream wouldn't open (ErrorInternal)", PlayerMessages.noSound("the sound stream wouldn't open (ErrorInternal)"))
    }

    @Test
    fun `running warm says the next start is cooler but may be slower`() {
        assertEquals("Running warm: next start uses GL, cooler but it may run slower", PlayerMessages.runningWarm("GL"))
    }

    @Test
    fun `a save that can't be written promises another try only while the game goes on`() {
        assertEquals("Couldn't save: the storage is full. Genkan keeps trying", PlayerMessages.notSaved("the storage is full", leaving = false))
        assertEquals("The game couldn't be saved: the storage is full", PlayerMessages.notSaved("the storage is full", leaving = true))
    }

    private fun place(leaving: Boolean = false, said: Boolean = false, pausing: Boolean = false, paused: Boolean = false, focus: Boolean = true) =
        PlayerMessages.notSavedPlace(leaving, said, pausing, paused, focus)

    @Test
    fun `a save that failed is said where it can be seen`() {
        assertEquals(PlayerMessages.Place.GAME, place())
        assertEquals("at Home the game's screen goes, focus or not", PlayerMessages.Place.OVER_ALL, place(pausing = true))
        assertEquals(PlayerMessages.Place.OVER_ALL, place(pausing = true, focus = false))
        assertEquals("the bottom screen was touched", PlayerMessages.Place.OVER_ALL, place(focus = false))
    }

    @Test
    fun `a save that fails again while the game is away isn't said again`() {
        assertEquals(PlayerMessages.Place.NOWHERE, place(paused = true, focus = false))
        assertEquals(PlayerMessages.Place.NOWHERE, place(paused = true))
    }

    @Test
    fun `closing says a failed save once`() {
        assertEquals(PlayerMessages.Place.OVER_ALL, place(leaving = true))
        assertEquals(PlayerMessages.Place.NOWHERE, place(leaving = true, said = true, pausing = true))
        assertEquals("closed from the background", PlayerMessages.Place.OVER_ALL, place(leaving = true, paused = true, focus = false))
    }
}
