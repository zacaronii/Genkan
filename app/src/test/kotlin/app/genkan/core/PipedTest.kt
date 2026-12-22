package app.genkan.core

import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.Pipe
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** Through the system's own pipe (Java's), which holds far less than this: Robolectric's is a file. */
class PipedTest {
    private val picture = ByteArray(3_000_000) { (it * 31).toByte() }

    private fun sent(scope: CoroutineScope): InputStream {
        val pipe = Pipe.open()
        Piped.fill(Channels.newOutputStream(pipe.sink()), picture, scope)
        return Channels.newInputStream(pipe.source())
    }

    /** Read to the end, or a failure where a reader would wait for ever. */
    private fun read(from: InputStream): ByteArray = CompletableFuture.supplyAsync { from.use { it.readBytes() } }.get(10, TimeUnit.SECONDS)

    @Test
    fun `more than a call could answer comes through whole, read as it's written`() {
        assertArrayEquals(picture, read(sent(CoroutineScope(Job()))))
    }

    @Test
    fun `a service that has ended doesn't leave the reader waiting`() {
        val ended = CoroutineScope(Job()).also { it.cancel() }
        assertArrayEquals(picture, read(sent(ended)))
    }
}
