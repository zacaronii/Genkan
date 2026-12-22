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

    private val ppsspp = "org.ppsspp.ppsspp"
    private val retroArch = "com.retroarch.aarch64"

    @Test
    fun `on one screen a play in an emulator app that keeps running goes on while its reading is read`() {
        assertTrue(ReadingPlace.keepsPlay(oneScreen = true, ppsspp, own))
    }

    @Test
    fun `with two screens, in the built-in player or with no play, coming back ends it as before`() {
        assertFalse(ReadingPlace.keepsPlay(oneScreen = false, ppsspp, own))
        assertFalse(ReadingPlace.keepsPlay(oneScreen = true, own, own))
        assertFalse(ReadingPlace.keepsPlay(oneScreen = true, null, own))
    }

    @Test
    fun `a one-shot launch, finished by Android as Genkan comes up, ends its play`() {
        // RetroArch's launch carries NO_HISTORY: Home already closed the game (and wrote its saves).
        assertFalse(ReadingPlace.keepsPlay(oneScreen = true, retroArch, own))
        assertFalse(ReadingPlace.keepsPlay(oneScreen = true, "com.github.stenzek.duckstation", own))
        assertFalse(ReadingPlace.keepsPlay(oneScreen = true, "org.example.unknown", own))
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
    fun `an emulator that can't be started any more ends the play`() {
        assertEquals(ReadingPlace.Back.Gone, ReadingPlace.back(null))
    }
}
