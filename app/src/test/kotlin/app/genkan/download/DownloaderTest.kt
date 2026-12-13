package app.genkan.download

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DownloaderTest {

    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val downloader = Downloader(OkHttpClient())
    private val payload = "0123456789".repeat(100) // 1000 bytes

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun target() = File(tmp.root, "ps1/Game (USA).chd")
    private fun part() = File(tmp.root, "ps1/Game (USA).chd.part")
    private fun mark() = File(tmp.root, "ps1/Game (USA).chd.from.part")

    @Test
    fun `a fresh download lands under its real name with the token sent`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body(payload).build())
        downloader.download(server.url("/f").toString(), "rmm_x", target(), 1000) {}
        assertEquals(payload, target().readText())
        assertFalse(part().exists())
        val request = server.takeRequest()
        assertEquals("Bearer rmm_x", request.headers["Authorization"])
        assertNull(request.headers["Range"])
    }

    /** Leaves what a download that stopped after [text] leaves, of the version [mark] names. */
    private fun interrupted(text: String, mark: String?) {
        part().parentFile!!.mkdirs()
        part().writeText(text)
        if (mark != null) mark().writeText(mark)
    }

    private fun whole(body: String, etag: String? = "\"v1\"") = MockResponse.Builder().code(200).body(body)
        .apply { if (etag != null) setHeader("ETag", etag) }.build()

    private fun rest(body: String, range: String) = MockResponse.Builder().code(206).body(body)
        .setHeader("ETag", "\"v1\"").setHeader("Content-Range", range).build()

    private fun download(md5: String? = null, onBytes: (Long) -> Unit = {}) = runBlocking {
        runCatching { downloader.download(server.url("/f").toString(), null, target(), 1000, md5) { onBytes(it) } }
    }

    private fun assertNothingLeft() {
        assertFalse(part().exists())
        assertFalse(mark().exists())
    }

    @Test
    fun `an interrupted download resumes from the part file`() {
        interrupted(payload.take(400), "\"v1\"")
        server.enqueue(rest(payload.drop(400), "bytes 400-999/1000"))
        val reported = mutableListOf<Long>()
        download { reported += it }.getOrThrow()
        val request = server.takeRequest()
        assertEquals("bytes=400-", request.headers["Range"])
        assertEquals("\"v1\"", request.headers["If-Range"])
        assertEquals(payload, target().readText())
        assertEquals(400L, reported.first())
        assertEquals(1000L, reported.last())
        assertNothingLeft()
    }

    @Test
    fun `a server that ignores the range restarts the file from zero`() {
        interrupted("garbage!", "\"v1\"")
        server.enqueue(whole(payload))
        download().getOrThrow()
        assertEquals(payload, target().readText())
    }

    @Test
    fun `a body cut off halfway keeps the part file, and the next try goes on from it`() {
        server.enqueue(
            MockResponse.Builder().code(200).body(payload.take(600)).setHeader("Content-Length", "1000")
                .setHeader("ETag", "\"v1\"").onResponseEnd(SocketEffect.ShutdownConnection).build()
        )
        assertTrue(download().exceptionOrNull() is IOException)
        assertFalse(target().exists())
        assertEquals(payload.take(600), part().readText())

        server.enqueue(rest(payload.drop(600), "bytes 600-999/1000"))
        download().getOrThrow()
        server.takeRequest()
        val second = server.takeRequest()
        assertEquals("bytes=600-", second.headers["Range"])
        assertEquals("\"v1\"", second.headers["If-Range"])
        assertEquals(payload, target().readText())
        assertNothingLeft()
    }

    @Test
    fun `a whole answer of the wrong size, like a login page, leaves nothing to go on from`() {
        server.enqueue(whole("<html>Sign in</html>"))
        assertTrue(download().exceptionOrNull() is IOException)
        assertFalse(target().exists())
        assertNothingLeft()

        server.enqueue(whole(payload))
        download().getOrThrow()
        server.takeRequest()
        assertNull(server.takeRequest().headers["Range"])
        assertEquals(payload, target().readText())
    }

    @Test
    fun `a part file nobody can say the version of is started over`() {
        interrupted("x".repeat(400), null)
        server.enqueue(whole(payload))
        download().getOrThrow()
        assertNull(server.takeRequest().headers["Range"])
        assertEquals(payload, target().readText())
    }

    @Test
    fun `a file replaced since the interruption comes whole, under its new mark`() {
        interrupted("x".repeat(400), "\"v0\"")
        server.enqueue(
            MockResponse.Builder().code(200).body(payload.take(300)).setHeader("Content-Length", "1000")
                .setHeader("ETag", "\"v1\"").onResponseEnd(SocketEffect.ShutdownConnection).build()
        )
        assertTrue(download().isFailure)
        assertEquals(payload.take(300), part().readText())
        assertEquals("\"v1\"", mark().readText())
    }

    @Test
    fun `a rest that starts elsewhere or belongs to a file of another size is not added`() {
        for (range in listOf("bytes 300-999/1000", "bytes 400-999/2000", "")) {
            target().delete()
            interrupted(payload.take(400), "\"v1\"")
            server.enqueue(rest("y".repeat(600), range))
            server.enqueue(whole(payload))
            download().getOrThrow()
            assertEquals(range, payload, target().readText())
            assertNothingLeft()
        }
    }

    @Test
    fun `a rest of another version, from a server that ignores If-Range, is not added`() {
        fun other(name: String, value: String) = MockResponse.Builder().code(206).body("y".repeat(600)).setHeader(name, value)
            .setHeader("Content-Range", "bytes 400-999/1000").build()
        val date = "Sat, 12 Dec 2026 10:00:00 GMT"
        for ((mark, answer) in listOf("\"v1\"" to other("ETag", "\"v2\""), date to other("Last-Modified", "Sun, 13 Dec 2026 10:00:00 GMT"))) {
            target().delete()
            interrupted(payload.take(400), mark)
            server.enqueue(answer)
            server.enqueue(whole(payload))
            download().getOrThrow()
            assertEquals(mark, payload, target().readText())
            assertNothingLeft()
        }
        // The same version called weakly, or not named at all, goes on.
        for (answer in listOf(
            MockResponse.Builder().code(206).body(payload.drop(400)).setHeader("ETag", "W/\"v1\"").setHeader("Content-Range", "bytes 400-999/1000").build(),
            MockResponse.Builder().code(206).body(payload.drop(400)).setHeader("Last-Modified", date).setHeader("Content-Range", "bytes 400-999/1000").build(),
        )) {
            target().delete()
            interrupted(payload.take(400), "\"v1\"")
            val asked = server.requestCount
            server.enqueue(answer)
            download().getOrThrow()
            assertEquals(asked + 1, server.requestCount)
            assertEquals(payload, target().readText())
        }
    }

    @Test
    fun `a login page in the middle leaves the part file to go on from`() {
        interrupted(payload.take(400), "\"v1\"")
        server.enqueue(whole("<html>Sign in</html>", etag = null))
        assertTrue(download().exceptionOrNull() is IOException)
        assertEquals(payload.take(400), part().readText())
        server.enqueue(rest(payload.drop(400), "bytes 400-999/1000"))
        download().getOrThrow()
        assertEquals(payload, target().readText())
        assertNothingLeft()
    }

    @Test
    fun `a name as long as a part file's can be is downloaded, with no mark`() = runBlocking {
        // 255 bytes at most in a name: the .part fits up to 250, its mark up to 245.
        for (bytes in listOf(245, 246, 250)) {
            val long = File(tmp.root, "a".repeat(bytes))
            server.enqueue(whole(payload))
            downloader.download(server.url("/f").toString(), null, long, 1000) {}
            assertEquals("$bytes", payload, long.readText())
            assertEquals(listOf(long.name), tmp.root.list()!!.toList())
            long.delete()
        }
    }

    @Test
    fun `a part file longer than the game is started over`() {
        interrupted("x".repeat(1200), "\"v1\"")
        server.enqueue(whole(payload))
        download().getOrThrow()
        assertNull(server.takeRequest().headers["Range"])
        assertEquals(payload, target().readText())
    }

    @Test
    fun `nothing left to send means done only when the size is right`() {
        interrupted(payload, "\"v1\"")
        server.enqueue(MockResponse.Builder().code(416).build())
        download().getOrThrow()
        assertEquals(payload, target().readText())
        assertNothingLeft()

        target().delete()
        interrupted(payload.take(400), "\"v1\"")
        server.enqueue(MockResponse.Builder().code(416).build())
        server.enqueue(whole(payload))
        download().getOrThrow()
        assertEquals(payload, target().readText())
        assertNothingLeft()
    }

    private val payloadMd5 = java.security.MessageDigest.getInstance("MD5").digest(payload.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `a resumed file that isn't what it should be is fetched again whole`() {
        // The bytes written last before a power cut can be there in number only.
        interrupted("\u0000".repeat(400), "\"v1\"")
        server.enqueue(rest(payload.drop(400), "bytes 400-999/1000"))
        server.enqueue(whole(payload))
        download(payloadMd5).getOrThrow()
        assertEquals(payload, target().readText())
        assertNothingLeft()

        target().delete()
        interrupted("\u0000".repeat(1000), "\"v1\"")
        server.enqueue(MockResponse.Builder().code(416).build())
        server.enqueue(whole(payload))
        download(payloadMd5).getOrThrow()
        assertEquals(payload, target().readText())
        assertNothingLeft()
    }

    @Test
    fun `a resumed file that is right is not fetched again`() {
        interrupted(payload.take(400), "\"v1\"")
        server.enqueue(rest(payload.drop(400), "bytes 400-999/1000"))
        download(payloadMd5.uppercase()).getOrThrow()
        assertEquals(1, server.requestCount)
        assertEquals(payload, target().readText())
    }

    @Test
    fun `a hash that is out of date doesn't keep a game from being downloaded`() {
        interrupted(payload.take(400), "\"v1\"")
        server.enqueue(rest(payload.drop(400), "bytes 400-999/1000"))
        server.enqueue(whole(payload))
        download("0".repeat(32)).getOrThrow()
        assertEquals(2, server.requestCount)
        assertEquals(payload, target().readText())
    }

    @Test
    fun `a weak mark is not used, the date is`() {
        server.enqueue(
            MockResponse.Builder().code(200).body(payload.take(600)).setHeader("Content-Length", "1000")
                .setHeader("ETag", "W/\"v1\"").setHeader("Last-Modified", "Sat, 12 Dec 2026 10:00:00 GMT")
                .onResponseEnd(SocketEffect.ShutdownConnection).build()
        )
        assertTrue(download().isFailure)
        assertEquals("Sat, 12 Dec 2026 10:00:00 GMT", mark().readText())
    }

    @Test
    fun `http errors fail without touching the target`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(403).body("no").build())
        val failure = runCatching { downloader.download(server.url("/f").toString(), null, target(), 1000) {} }
        assertTrue(failure.exceptionOrNull()?.message!!.contains("403"))
        assertFalse(target().exists())
    }

    @Test
    fun `a revoked token surfaces as unauthorized, not a generic failure`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(401).build())
        val failure = runCatching { downloader.download(server.url("/f").toString(), "old", target(), 1000) {} }
        assertTrue(failure.exceptionOrNull() is app.genkan.romm.RomMUnauthorizedException)
    }

    @Test
    fun `a complete file is not downloaded again`() = runBlocking {
        target().parentFile!!.mkdirs()
        target().writeText(payload)
        downloader.download(server.url("/f").toString(), null, target(), 1000) {}
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a storage that fills up leaves nothing of the file`() {
        for (message in listOf("write failed: ENOSPC (No space left on device)", "No space left on device")) {
            val full = Downloader(OkHttpClient()) { file, append ->
                object : java.io.FileOutputStream(file, append) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        super.write(b, off, len / 2)
                        throw IOException(message)
                    }
                }
            }
            server.enqueue(whole(payload))
            val failure = runBlocking { runCatching { full.download(server.url("/f").toString(), null, target(), 1000) {} } }
            assertTrue("$failure", failure.exceptionOrNull() is StorageFull)
            assertFalse(target().exists())
            assertNothingLeft()
        }
    }
}
