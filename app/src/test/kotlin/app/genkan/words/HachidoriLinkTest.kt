package app.genkan.words

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.library.LibraryDatabase
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** The link to a Hachidori host: one connection at a time, and none once it's unlinked. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class HachidoriLinkTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
    private val words = WordStatuses(db.wordStatuses())
    private val link = HachidoriLink(context, OkHttpClient(), words, LookupCounts(db.lookupCounts()))

    /** The host's end of each connection made, and those that ended. */
    private val opened = CopyOnWriteArrayList<WebSocket>()
    private val ended = CopyOnWriteArrayList<WebSocket>()
    private val server = MockWebServer()

    private val host = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened += webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val kind = org.json.JSONObject(text).optString("kind")
            if (kind == "hello") webSocket.send("""{"kind":"hello","version":"1","snapshot":{"wordStatusOverrides":{"known":["犬"],"ignored":[]}}}""")
            if (kind == "request") {
                val id = org.json.JSONObject(text).getInt("id")
                webSocket.send("""{"kind":"reply","id":$id,"response":{"ok":true}}""")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            ended += webSocket
            webSocket.close(1000, null)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            ended += webSocket
        }
    }

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse.Builder().webSocketUpgrade(host).build()
        }
        server.start()
    }

    @After
    fun stop() = runBlocking {
        link.save(HachidoriConfig())
        link.scope.cancel()
        server.close()
        db.close()
    }

    private val address get() = "127.0.0.1:${server.port}"
    private suspend fun until(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(20) }

    private suspend fun linked() {
        link.save(HachidoriConfig(address, enabled = true))
        link.start()
        withTimeout(10_000) { link.status.first { it is HachidoriStatus.Linked && it.waiting == 0 } }
        until { words.status("犬") == WordStatus.KNOWN }
    }

    @Test
    fun unlinking_ends_the_connection_and_marks_made_after_it_stay() = runBlocking<Unit> {
        linked()
        link.save(HachidoriConfig(address, enabled = false))
        withTimeout(10_000) { link.status.first { it == HachidoriStatus.Off } }
        words.set("猫", WordStatus.KNOWN)
        until { words.status("猫") == WordStatus.KNOWN }
        // The host changes a mark of its own: nothing here listens any more.
        opened.single().send("""{"kind":"storage","changes":{"wordStatusOverrides":{"known":["鳥"],"ignored":[]}}}""")
        delay(1_000)
        assertEquals(mapOf("犬" to WordStatus.KNOWN, "猫" to WordStatus.KNOWN), words.marks.value)
        assertEquals(1, ended.size)
    }

    @Test
    fun the_hosts_options_dont_start_the_link_again() = runBlocking<Unit> {
        linked()
        for (size in 1..3) opened.first().send("""{"kind":"storage","changes":{"options":{"size":$size}}}""")
        withTimeout(10_000) { link.hostOptions.first { it?.optInt("size") == 3 } }
        delay(1_000)
        assertEquals(1, opened.size)
        assertEquals(0, ended.size)
    }

    @Test
    fun marks_made_before_linking_reach_the_host_and_stay() = runBlocking<Unit> {
        words.set("猫", WordStatus.IGNORED)
        linked()
        assertEquals(mapOf("犬" to WordStatus.KNOWN, "猫" to WordStatus.IGNORED), words.marks.value)
    }
}
