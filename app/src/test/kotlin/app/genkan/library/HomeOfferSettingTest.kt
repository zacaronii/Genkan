package app.genkan.library

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The Home offer's kept state: made and pending across a restart, and done once answered. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class HomeOfferSettingTest {
    @Test
    fun `pending until answered, and kept across a start`() = runBlocking {
        val settings = LibraryViewSettings(ApplicationProvider.getApplicationContext())
        assertFalse(settings.homeOfferPending.first())
        settings.setHomeOfferPending()
        // A new reader of the same store (Genkan started again) still has it pending.
        val restarted = LibraryViewSettings(ApplicationProvider.getApplicationContext())
        assertTrue(restarted.homeOfferPending.first())
        assertFalse(restarted.homeOfferAnswered.first())
        restarted.setHomeOfferAnswered()
        assertTrue(settings.homeOfferAnswered.first())
        assertFalse(settings.homeOfferPending.first())
    }
}
