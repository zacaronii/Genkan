package app.genkan.debug

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.core.CoreActivity
import app.genkan.core.NewerSave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class PlayerFileTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private fun broadcast(newer: String? = null) = Intent(PlayerFile.ACTION)
        .putExtra("path", "/sdcard/Download/homebrew.gba").putExtra("platform", "gba")
        .also { if (newer != null) it.putExtra("newer", newer) }

    @Test
    fun `a file from outside the library is always a test play`() {
        val start = PlayerFile.start(context, broadcast())!!
        assertTrue(start.getBooleanExtra(CoreActivity.EXTRA_TEST, false))
        assertEquals("/sdcard/Download/homebrew.gba", start.getStringExtra(CoreActivity.EXTRA_ROM))
        assertEquals("gba", start.getStringExtra(CoreActivity.EXTRA_PLATFORM))
        assertFalse(start.hasExtra(CoreActivity.EXTRA_NEWER_SAVE))
        // Nor can the broadcast say otherwise.
        assertTrue(PlayerFile.start(context, broadcast().putExtra("test", false))!!.getBooleanExtra(CoreActivity.EXTRA_TEST, false))
    }

    @Test
    fun `it starts as if its save were newer than where it was left`() {
        fun newer(option: String) = PlayerFile.start(context, broadcast(option))!!.getStringExtra(CoreActivity.EXTRA_NEWER_SAVE)
        assertEquals(NewerSave.COPIED.name, newer("copied"))
        assertEquals(NewerSave.NOT_COPIED.name, newer("not-copied"))
    }

    @Test
    fun `an option that doesn't read starts nothing`() {
        assertNull(PlayerFile.start(context, broadcast("coppied")))
    }
}
