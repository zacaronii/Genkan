package app.genkan.words

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.library.LibraryDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Lookups counted here, and which of them wait for a Hachidori host (made-up words). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class LookupCountsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()

    @After
    fun close() = db.close()

    @Test
    fun `a lookup in a device round counts here but never waits for the host`() = runBlocking {
        var testing = false
        val counts = LookupCounts(db.lookupCounts()) { testing }.apply { linked = true }
        assertEquals(1, counts.record("言葉", "ことば"))
        assertEquals(1, counts.pending().single().pendingHost)
        // Test mode on, or a test play: the popup still shows the count, and nothing more goes to the host.
        testing = true
        assertEquals(2, counts.record("言葉", "ことば"))
        assertEquals(3, counts.record("言葉", "ことば"))
        assertEquals(1, counts.pending().single().pendingHost)
        assertEquals(1, counts.record("別", "べつ"))
        assertEquals(listOf("言葉"), counts.pending().map { it.term })
        // After the round, lookups go to the host again.
        testing = false
        counts.record("別", "べつ")
        assertEquals(setOf("言葉", "別"), counts.pending().map { it.term }.toSet())
    }
}
