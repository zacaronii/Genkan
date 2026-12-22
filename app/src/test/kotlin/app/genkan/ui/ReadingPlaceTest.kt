package app.genkan.ui

import android.content.ComponentName
import android.content.Intent
import app.genkan.home.ScreenMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class ReadingPlaceTest {
    private val own = "app.genkan"
    private val emulator = "org.example.emu"

    @Test
    fun `on one screen a play in an emulator app goes on while its reading is read`() {
        assertTrue(ReadingPlace.keepsPlay(ScreenMode.SINGLE, emulator, own))
    }

    @Test
    fun `with two screens, in the built-in player or with no play, coming back ends it as before`() {
        assertFalse(ReadingPlace.keepsPlay(ScreenMode.DUAL, emulator, own))
        assertFalse(ReadingPlace.keepsPlay(ScreenMode.SINGLE, own, own))
        assertFalse(ReadingPlace.keepsPlay(ScreenMode.SINGLE, null, own))
    }

    @Test
    fun `back to the game sends the emulator's own launch intent as the home screen does, never the game's file`() {
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(emulator, "$emulator.Main"))
        val back = ReadingPlace.back(launch) as ReadingPlace.Back.Resume
        assertEquals(ComponentName(emulator, "$emulator.Main"), back.intent.component)
        assertEquals(Intent.ACTION_MAIN, back.intent.action)
        assertNull(back.intent.data)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        assertEquals(flags, back.intent.flags and flags)
        assertEquals(0, back.intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }

    @Test
    fun `an emulator that can't be started any more ends the play, saying so`() {
        assertEquals(ReadingPlace.Back.Gone, ReadingPlace.back(null))
        assertEquals("The game was closed, so its play ended", ReadingPlace.GONE_NOTE)
    }

    @Test
    fun `both ways off the page are always in the hints, B ending the play`() {
        assertEquals(
            listOf(ButtonHint(PadButton.A, "Back to game"), ButtonHint(PadButton.B, "End play")),
            ReadingPlace.hints,
        )
    }
}
