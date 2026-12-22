package app.genkan.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class PipedTest {
    private val job = Job()
    private val scope = CoroutineScope(job)

    /** Written before it's read: Robolectric's pipe is a file, whose end comes too soon for a reader that's first. */
    private fun sent(bytes: ByteArray) = Piped.send(bytes, scope).also { runBlocking { job.children.forEach { it.join() } } }

    @Test
    fun `more than a call could answer comes through whole`() {
        val picture = ByteArray(3_000_000) { (it * 31).toByte() }
        assertArrayEquals(picture, Piped.stream(sent(picture)).use { it.readBytes() })
        assertEquals("語「」", Piped.text(sent("語「」".encodeToByteArray())))
    }
}
