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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The link to a Hachidori host: one connection at a time, and none once it's unlinked. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class HachidoriLinkTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
    private val words = WordStatuses(db.wordStatuses())
    private val link = HachidoriLink(context, OkHttpClient(), words, LookupCounts(db.lookupCounts()))

    /** The host's own: its marks, its id (none before its first lookup), and how many requests it takes before it goes away. */
    private val hosts = ConcurrentHashMap(mapOf("犬" to WordStatus.KNOWN))
    @Volatile private var hostId: String? = null
    @Volatile private var takes = Int.MAX_VALUE
    /** How long it takes over each request. */
    @Volatile private var slowMs = 0L
    private val sent = CopyOnWriteArrayList<String>()
    private fun lists() = JSONObject()
        .put("known", JSONArray(hosts.filterValues { it == WordStatus.KNOWN }.keys.sorted()))
        .put("ignored", JSONArray(hosts.filterValues { it == WordStatus.IGNORED }.keys.sorted()))
    private fun stats() = JSONObject().put("generation", hostId ?: JSONObject.NULL).put("revision", 0)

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
            if (kind == "hello") webSocket.send("""{"kind":"hello","version":"1","snapshot":{"wordStatusOverrides":${lists()},"lookupStats":${stats()}}}""")
            if (kind == "request") {
                if (takes-- <= 0) return webSocket.cancel()
                Thread.sleep(slowMs)
                val request = org.json.JSONObject(text)
                val message = request.getJSONObject("message")
                val word = message.getString("headword")
                if (message.isNull("status")) hosts.remove(word) else hosts[word] = WordStatus.valueOf(message.getString("status").uppercase())
                sent += word
                webSocket.send("""{"kind":"reply","id":${request.getInt("id")},"response":{"ok":true}}""")
                webSocket.send("""{"kind":"storage","changes":{"wordStatusOverrides":${lists()}}}""")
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

    /** The link dropped and made again, with what [meanwhile] changed on the host. */
    private suspend fun again(meanwhile: suspend () -> Unit) {
        val before = opened.size
        val old = opened.last()
        meanwhile()
        old.close(1000, "away")
        until { opened.size > before }
        withTimeout(10_000) { link.status.first { it is HachidoriStatus.Linked && it.waiting == 0 } }
    }

    /** Genkan has kept [id] as the host it knows. */
    private suspend fun known(id: String) = withTimeout(10_000) { link.knownHost.first { it == id } }

    private suspend fun settled(expected: Map<String, WordStatus>) {
        until { words.marks.value == expected && hosts.toMap() == expected }
        delay(300)
        assertEquals(expected, words.marks.value)
        assertEquals(expected, hosts.toMap())
    }

    @Test
    fun the_same_hosts_marks_replace_ours() = runBlocking<Unit> {
        hostId = "a"
        linked()
        again { hosts.remove("犬"); hosts["鳥"] = WordStatus.IGNORED }
        settled(mapOf("鳥" to WordStatus.IGNORED))
    }

    @Test
    fun another_hosts_marks_are_merged_and_it_is_said() = runBlocking<Unit> {
        hostId = "a"
        linked()
        words.set("猫", WordStatus.IGNORED)
        until { "猫" in sent }
        again {
            hostId = "b"
            hosts.clear()
            hosts.putAll(mapOf("鳥" to WordStatus.KNOWN, "猫" to WordStatus.KNOWN))
        }
        settled(mapOf("犬" to WordStatus.KNOWN, "猫" to WordStatus.IGNORED, "鳥" to WordStatus.KNOWN))
        val note = withTimeout(10_000) { link.merged.first { it?.came == 1 && it.done } }!!
        assertEquals(listOf(1, 1, 1), listOf(note.came, note.went, note.differed))
        // Known from here on: it replaces again.
        again { hosts.remove("鳥") }
        settled(mapOf("犬" to WordStatus.KNOWN, "猫" to WordStatus.IGNORED))
    }

    @Test
    fun a_host_without_an_id_never_replaces() = runBlocking<Unit> {
        linked()
        again { hosts.clear() }
        settled(mapOf("犬" to WordStatus.KNOWN))
    }

    @Test
    fun an_id_after_the_first_lookup_is_the_same_host() = runBlocking<Unit> {
        linked()
        hostId = "a"
        opened.last().send("""{"kind":"storage","changes":{"lookupStats":${stats()}}}""")
        // Known by it at the next link: a mark it dropped goes here too.
        known("a")
        again { hosts.remove("犬"); hosts["鳥"] = WordStatus.KNOWN }
        settled(mapOf("鳥" to WordStatus.KNOWN))
    }

    @Test
    fun counts_reset_on_the_linked_host_leave_it_the_same() = runBlocking<Unit> {
        hostId = "a"
        linked()
        hostId = "b"
        opened.last().send("""{"kind":"storage","changes":{"lookupStats":${stats()}}}""")
        known("b")
        again { hosts.remove("犬"); hosts["鳥"] = WordStatus.KNOWN }
        settled(mapOf("鳥" to WordStatus.KNOWN))
    }

    @Test
    fun a_backup_restored_over_the_linked_host_is_merged() = runBlocking<Unit> {
        hostId = "a"
        linked()
        hostId = "b"
        hosts.clear()
        hosts["鳥"] = WordStatus.KNOWN
        val restored = """{"kind":"storage","changes":{"lookupStats":${stats()},"wordStatusOverrides":${lists()}}}"""
        opened.last().send(restored)
        // Another change right behind it.
        opened.last().send("""{"kind":"storage","changes":{"wordStatusOverrides":${lists()}}}""")
        settled(mapOf("犬" to WordStatus.KNOWN, "鳥" to WordStatus.KNOWN))
    }

    @Test
    fun a_merge_cut_short_is_done_again() = runBlocking<Unit> {
        hostId = "a"
        for (word in listOf("一", "二", "三", "四")) words.set(word, WordStatus.KNOWN)
        takes = 2
        link.save(HachidoriConfig(address, enabled = true))
        link.start()
        until { ended.isNotEmpty() || opened.size > 1 }
        // Not kept yet, though two went up: what the host gained meanwhile comes here, and nothing goes.
        assertEquals(false, withTimeout(10_000) { link.merged.first { it != null } }!!.done)
        hosts.remove("一")
        hosts["鳥"] = WordStatus.KNOWN
        takes = Int.MAX_VALUE
        settled(listOf("一", "二", "三", "四", "犬", "鳥").associateWith { WordStatus.KNOWN })
        val note = withTimeout(10_000) { link.merged.first { it?.done == true } }!!
        assertEquals(listOf(2, 4, 0), listOf(note.came, note.went, note.differed))
    }

    @Test
    fun the_merge_is_told_in_words() {
        assertEquals(
            "Merged with this Hachidori on Dec 12: 1 mark came from it; 3 of this device's went to it; 2 words were marked differently and keep this device's mark. No mark was removed.",
            MergeNote(0, came = 1, went = 3, differed = 2, done = true).text("Dec 12"),
        )
    }

    @Test
    fun marks_made_before_linking_reach_the_host_and_stay() = runBlocking<Unit> {
        words.set("猫", WordStatus.IGNORED)
        linked()
        assertEquals(mapOf("犬" to WordStatus.KNOWN, "猫" to WordStatus.IGNORED), words.marks.value)
    }

    /** A new Hachidori has no id before its first lookup, and a backup restored on it brings one. */
    @Test
    fun a_backup_restored_over_a_linked_host_without_an_id_is_merged() = runBlocking<Unit> {
        words.set("猫", WordStatus.KNOWN)
        linked()
        until { "猫" in sent }
        hostId = "b"
        hosts.clear()
        hosts["鳥"] = WordStatus.KNOWN
        opened.last().send("""{"kind":"storage","changes":{"lookupStats":${stats()},"wordStatusOverrides":${lists()}}}""")
        settled(listOf("犬", "猫", "鳥").associateWith { WordStatus.KNOWN })
    }

    @Test
    fun back_to_the_first_host_after_an_unfinished_merge_with_another_is_merged() = runBlocking<Unit> {
        hostId = "a"
        linked()
        known("a")
        val first = hosts.toMap()
        hostId = "b"
        hosts.clear()
        hosts["鳥"] = WordStatus.KNOWN
        takes = 2
        link.save(HachidoriConfig("localhost:${server.port}", enabled = true))
        for (word in listOf("一", "二", "三")) words.set(word, WordStatus.KNOWN)
        // It goes away after two of the marks.
        until { takes < 0 }
        hostId = "a"
        hosts.clear()
        hosts.putAll(first)
        takes = Int.MAX_VALUE
        link.save(HachidoriConfig(address, enabled = true))
        settled(listOf("犬", "鳥", "一", "二", "三").associateWith { WordStatus.KNOWN })
    }

    @Test
    fun a_mark_made_while_the_first_ones_go_up_goes_too() = runBlocking<Unit> {
        for (i in 1..10) words.set("w$i", WordStatus.KNOWN)
        slowMs = 100
        link.save(HachidoriConfig(address, enabled = true))
        link.start()
        until { sent.size == 3 }
        words.set("猫", WordStatus.KNOWN)
        until { "猫" in sent }
    }
}
