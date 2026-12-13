package app.genkan.download

import android.app.Application
import android.database.sqlite.SQLiteFullException
import app.genkan.library.GameEntity
import app.genkan.romm.RomMAccount
import app.genkan.romm.RomMApiFactory
import app.genkan.romm.RomMSession
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The queue on a storage with little or nothing left. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DownloadQueueSpaceTest {
    private val server = MockWebServer()
    private val fetched = mutableListOf<String>()
    /** The database of a full storage: every write fails while it's [full]. */
    private var full = false
    private val kept = FakeDownloadDao()
    private val dao = object : DownloadDao by kept {
        private fun write() { if (full) throw SQLiteFullException("database or disk is full") }
        override suspend fun upsert(download: DownloadEntity) { write(); kept.upsert(download) }
        override suspend fun delete(romId: Long) { write(); kept.delete(romId) }
        override suspend fun setState(romId: Long, state: DownloadState, error: String?) { write(); kept.setState(romId, state, error) }
        override suspend fun progress(romId: Long, done: Long, total: Long) { write(); kept.progress(romId, done, total) }
        override suspend fun requeueInterrupted() { write(); kept.requeueInterrupted() }
    }
    private lateinit var queue: DownloadQueue
    private lateinit var account: RomMAccount
    private val states = File("build/states-test")

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                if ("/content/" !in path) {
                    val id = path.substringAfterLast('/')
                    return MockResponse.Builder().body("""{"id":$id,"platform_id":3,"platform_slug":"psp","name":"Game $id","fs_name":"$id.iso","fs_size_bytes":3}""").build()
                }
                synchronized(fetched) { fetched += path }
                return MockResponse.Builder().body("abc").build()
            }
        }
        server.start()
        account = RomMAccount(server.url("/").toString(), "token", "device", 1, "tester", "4.0.0")
        val api = RomMApiFactory.create(account.baseUrl, account.token, OkHttpClient())
        val session = mockk<RomMSession> { every { currentAccount() } answers { account }; every { api() } returns api }
        queue = DownloadQueue({}, dao, session, OkHttpClient(), app.genkan.core.UnpackedGames(File("build/unpacked-test"), states) { _, _ -> false })
        queue.root.deleteRecursively()
    }

    @After
    fun stop() {
        queue.root.deleteRecursively()
        states.deleteRecursively()
        server.close()
    }

    private fun game(id: Long) = GameEntity(
        id = id, platformId = 3, platformSlug = "psp", name = "Game $id", sortTitle = "game $id",
        fsName = "$id.iso", fsSizeBytes = 3, coverPath = null, hasMultipleFiles = false,
    )

    private fun run() = runBlocking { withTimeout(10_000) { queue.runQueue {} } }

    @Test
    fun `a game there's no room for isn't begun, and says what it needs`() = runBlocking {
        queue.freeSpace = { DownloadQueue.SPACE_MARGIN_BYTES + 2 }
        queue.enqueue(game(1)).join()
        run()
        val row = dao.get(1)!!
        assertEquals(DownloadState.FAILED, row.state)
        assertEquals("Not enough free space: needs 256 MB, 256 MB free", row.error)
        assertTrue(fetched.isEmpty())
        // One byte more and it fits.
        queue.freeSpace = { DownloadQueue.SPACE_MARGIN_BYTES + 3 }
        queue.enqueue(game(1)).join()
        run()
        assertEquals(DownloadState.INSTALLED, dao.get(1)!!.state)
    }

    @Test
    fun `what is here of a game needs no room again`() = runBlocking {
        queue.enqueue(game(1)).join()
        File(dao.get(1)!!.path).apply { parentFile!!.mkdirs() }.writeText("abc")
        queue.freeSpace = { 0 }
        run()
        assertEquals(DownloadState.INSTALLED, dao.get(1)!!.state)
    }

    @Test
    fun `a database that can't be written to stops the queue, not Genkan, until it's asked again`() = runBlocking {
        queue.enqueue(game(1)).join()
        queue.enqueue(game(2)).join()
        full = true
        run()
        assertFalse("the service may stop", queue.hasWork())
        assertEquals(DownloadState.QUEUED, dao.get(1)!!.state)
        // Space again, and Genkan comes to the front.
        full = false
        queue.resume().join()
        assertTrue(queue.hasWork())
        run()
        assertEquals(listOf(DownloadState.INSTALLED, DownloadState.INSTALLED), listOf(dao.get(1)!!.state, dao.get(2)!!.state))
    }

    @Test
    fun `where a deleted game was left stays here, and is there before the next download can be started`() = runBlocking {
        fun state(id: Long) = File(states, "core/$id/resume.state.gz")
        queue.enqueue(game(1)).join()
        run()
        assertFalse(queue.delete(1).await())
        queue.enqueue(game(1)).join()
        run()
        state(1).apply { parentFile!!.mkdirs() }.writeText("left here")
        assertTrue(queue.delete(1).await())
        assertFalse(state(1).exists())
        queue.enqueue(game(1)).join()
        // A download taken back takes nothing with it.
        queue.cancel(1).join()
        // The same RomM at another of its addresses.
        account = account.copy(baseUrl = account.baseUrl.replace("localhost", "127.0.0.1").also { assertNotEquals("the case", account.baseUrl, it) })
        queue.enqueue(game(1)).join()
        run()
        assertEquals("left here", state(1).readText())
        // Another game under the same id, in another RomM: it gets none, and the first's stays for it.
        assertTrue(queue.delete(1).await())
        queue.enqueue(game(1).copy(fsName = "Other.iso")).join()
        run()
        assertEquals(DownloadState.INSTALLED, dao.get(1)!!.state)
        assertFalse(state(1).exists())
        queue.delete(1).join()
        queue.enqueue(game(1)).join()
        run()
        assertEquals("left here", state(1).readText())
    }

    /** What ends Genkan: an exception nothing caught. */
    private fun uncaught(what: suspend () -> Unit): List<Throwable> {
        val caught = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> caught += e }
        try {
            runBlocking { what() }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        return caught
    }

    @Test
    fun `queueing, cancelling and deleting on a full database never end Genkan, and the files go first`() = runBlocking {
        for (id in 1L..2L) queue.enqueue(game(id)).join()
        val part = File(dao.get(1)!!.path + ".part").apply { parentFile!!.mkdirs(); writeText("ab") }
        val installed = File(dao.get(2)!!.path).apply { writeText("abc") }
        kept.setState(2, DownloadState.INSTALLED, null)
        full = true
        assertEquals(emptyList<Throwable>(), uncaught { queue.enqueue(game(3)).join(); queue.cancel(1).join(); queue.delete(2).join() })
        assertFalse("its space is free again", part.exists() || installed.exists())
        // With the space the database writes again.
        full = false
        queue.cancel(1).join()
        queue.delete(2).join()
        assertEquals(listOf(null, null, null), (1L..3L).map { dao.get(it) })
    }

    @Test
    fun `an older copy of another size is no space already used`() = runBlocking {
        queue.enqueue(game(1)).join()
        File(dao.get(1)!!.path).apply { parentFile!!.mkdirs() }.writeText("an older copy")
        queue.freeSpace = { DownloadQueue.SPACE_MARGIN_BYTES + 2 }
        run()
        assertEquals(DownloadState.FAILED, dao.get(1)!!.state)
        assertTrue(fetched.isEmpty())
        assertEquals("an older copy", File(dao.get(1)!!.path).readText())
    }

    @Test
    fun `nor does one that fills up in the middle of a download`() = runBlocking {
        queue.enqueue(game(1)).join()
        queue.freeSpace = { full = true; Long.MAX_VALUE }
        run()
        assertFalse(queue.hasWork())
        assertEquals(DownloadState.RUNNING, dao.get(1)!!.state)
        full = false
        queue.freeSpace = { Long.MAX_VALUE }
        queue.resume().join()
        run()
        assertEquals(DownloadState.INSTALLED, dao.get(1)!!.state)
    }
}
