package app.genkan.words

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.genkan.BuildConfig
import app.genkan.ServerAddress
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** Where the Hachidori host is: a bare host is its relay on ws://host:8771/link. */
data class HachidoriConfig(val address: String = "", val enabled: Boolean = false) {
    val url: String?
        get() {
            val a = address.trim().removeSuffix("/")
            if (a.isEmpty()) return null
            if (a.startsWith("ws://") || a.startsWith("wss://")) return if (a.endsWith("/link")) a else "$a/link"
            return if (':' in a) "ws://$a/link" else "ws://$a:$PORT/link"
        }

    /** False for an address no connection can be tried to; an empty one is only not set. */
    val usable: Boolean get() = url?.let(ServerAddress::isUsable) ?: true

    /** The host's Yomitan-style API (port 19633), where it serves its dictionaries. */
    val apiBase: String?
        get() {
            val host = address.trim().substringAfter("://").substringBefore('/').substringBefore(':')
            return if (host.isEmpty()) null else "http://$host:$API_PORT"
        }

    private companion object {
        const val PORT = 8771
        const val API_PORT = 19633
    }
}

sealed interface HachidoriStatus {
    data object Off : HachidoriStatus
    data object Connecting : HachidoriStatus
    data class Linked(val version: String, val known: Int, val ignored: Int, val waiting: Int) : HachidoriStatus
    data class Unreachable(val reason: String) : HachidoriStatus
}

/** What the last merge with a host did, for Settings. One cut short isn't [done], and the next goes on with it. */
data class MergeNote(val at: Long, val came: Int, val went: Int, val differed: Int, val done: Boolean) {

    /** What it did, in words; [day] is when. */
    fun text(day: String): String = listOfNotNull(
        "$came ${if (came == 1) "mark" else "marks"} came from it".takeIf { came > 0 },
        "$went of this device's ${if (done) "went" else "go"} to it".takeIf { went > 0 },
        "$differed ${if (differed == 1) "word was" else "words were"} marked differently and ${if (differed == 1) "keeps" else "keep"} this device's mark".takeIf { differed > 0 },
    ).joinToString("; ", prefix = "Merged with this Hachidori on $day: ", postfix = ". No mark was removed.")

    fun write(): String = JSONObject().put("at", at).put("came", came).put("went", went).put("differed", differed).put("done", done).toString()

    companion object {
        fun read(text: String): MergeNote? = runCatching {
            JSONObject(text).let { MergeNote(it.getLong("at"), it.getInt("came"), it.getInt("went"), it.getInt("differed"), it.getBoolean("done")) }
        }.getOrNull()

        /** The note after a merge that did [did]; null leaves the one [before] as it is. */
        fun after(before: MergeNote?, did: HostMerge, now: Long): MergeNote? {
            // Cut short and done again: what came then is here now, and what was to go up may partly have gone.
            val open = before?.takeIf { !it.done }
            if (open != null) return MergeNote(now, open.came + did.came, maxOf(open.went, did.went), maxOf(open.differed, did.differed), done = false)
            return if (did.came + did.went + did.differed == 0) null else MergeNote(now, did.came, did.went, did.differed, done = false)
        }
    }
}

private val Context.hachidoriStore: DataStore<Preferences> by preferencesDataStore(name = "hachidori")

/**
 * Genkan as a linked client of a Hachidori host (its Sharing protocol, through the Hachidori
 * relay's `/link`, as a native client: Origin `hoshi://hoshidicts`, no capabilities). Lookups and
 * mining stay on the device; what's shared is the hand marks and lookup counts:
 *
 * - On linking to the host linked before, its known and ignored words replace Genkan's, except those
 *   still waiting to reach it; later `storage` frames do the same. The host is known by the id of
 *   its lookup counts, a random one, new after a reset or a restored backup, and none before its
 *   first lookup.
 * - With another id than the one kept, or none on either side, nothing is replaced: the marks of
 *   both are merged ([WordStatuses.mergeHost]) and Settings says what that did ([merged]). The id
 *   is kept only once every mark has gone up, so a merge cut short is done again.
 * - Each mark made here goes up with `hd_word_status_override`, one word at a time, so devices
 *   never undo each other's marks; each lookup counted here with `hd_lookup_stats_record`.
 *   Both wait on the device while the host can't be reached, as in Amatsubame's apps: the
 *   protocol has no way to send a past lookup's time, so a replayed one gets the host's clock.
 *
 * The host sends every linked client its stored AnkiConnect address and key (in `options`);
 * Genkan never reads them, and keeps its own Anki settings.
 */
@Singleton
class HachidoriLink @Inject constructor(
    @ApplicationContext private val context: Context,
    okHttp: OkHttpClient,
    private val words: WordStatuses,
    private val counts: LookupCounts,
) {
    private val client = okHttp.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build()
    /** Everything the link runs; a test ends it. */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendLock = Mutex()
    private var started = false

    private val _status = MutableStateFlow<HachidoriStatus>(HachidoriStatus.Off)
    val status: StateFlow<HachidoriStatus> = _status.asStateFlow()

    /** Only when it changes: the same store keeps the host's options, which the host sends while linked. */
    val config: Flow<HachidoriConfig> = context.hachidoriStore.data
        .map { HachidoriConfig(it[ADDRESS].orEmpty(), it[ENABLED] == true) }
        .distinctUntilChanged()

    /**
     * The host's reader options as it last sent them (popup settings), while linked; never its
     * `anki` section, which carries its AnkiConnect address and key.
     */
    val hostOptions: Flow<JSONObject?> = context.hachidoriStore.data.map { prefs ->
        if (prefs[ENABLED] != true) null else prefs[OPTIONS]?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    /** The last merge with a host that did anything, while linked. */
    val merged: Flow<MergeNote?> = context.hachidoriStore.data.map { prefs ->
        if (prefs[ENABLED] != true) null else prefs[MERGE]?.let(MergeNote::read)
    }.distinctUntilChanged()

    /** The id of the host merged with or replaced from last, as kept for the next link; null while none is. */
    internal val knownHost: Flow<String?> = context.hachidoriStore.data.map { it[HOST] }

    private suspend fun keepOptions(options: JSONObject) {
        options.remove("anki")
        context.hachidoriStore.edit { it[OPTIONS] = options.toString() }
    }

    /** Saves the address and switch; switching on queues every local mark for the host. */
    suspend fun save(config: HachidoriConfig) {
        val was = this.config.first()
        if (config.enabled && !was.enabled) {
            // Before the link opens: the host's lists replace every mark that isn't waiting to reach it.
            words.linked = true
            counts.linked = true
            words.queueAllForHost()
        } else if (!config.enabled) {
            words.linked = false
            counts.linked = false
        }
        context.hachidoriStore.edit {
            it[ADDRESS] = config.address.trim()
            it[ENABLED] = config.enabled
            if (!config.enabled) it.remove(MERGE)
        }
        if (!config.enabled && was.enabled) {
            words.dropPending()
            counts.dropPending()
        }
    }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            config.collectLatest { config ->
                words.linked = config.enabled
                counts.linked = config.enabled
                val url = config.url
                if (!config.enabled || url == null) {
                    _status.value = HachidoriStatus.Off
                    return@collectLatest
                }
                if (!config.usable) {
                    // Stored by a Genkan that didn't check it: shown until it's corrected.
                    _status.value = HachidoriStatus.Unreachable("\"${config.address}\" isn't an address")
                    return@collectLatest
                }
                var attempt = 0
                while (isActive) {
                    _status.value = HachidoriStatus.Connecting
                    val reason = try {
                        session(url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Nothing here may end the process: this runs again at every start.
                        Log.w(TAG, "The link failed", e)
                        e.message ?: e.javaClass.simpleName
                    }
                    _status.value = HachidoriStatus.Unreachable(reason)
                    // Hachidori's own backoff: min(10 s, 500 ms·2^n).
                    delay(minOf(MAX_BACKOFF_MS, 500L shl minOf(attempt++, 5)))
                    if (reason == LINKED_THEN_CLOSED) attempt = 0
                }
            }
        }
    }

    /**
     * One connection, until it closes; why it ended. Cancelled (unlinked, or another address), it
     * takes the connection and everything reading from it along before it returns.
     */
    private suspend fun session(url: String): String = coroutineScope {
        val events = Channel<JSONObject>(Channel.UNLIMITED)
        val closed = CompletableDeferred<String>()
        val replies = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
        val ids = AtomicInteger()
        // The newest of the host's marks received: one mark sent brings its whole lists back, so of many only the last is taken.
        val newestMarks = AtomicReference<JSONObject>()
        val request = Request.Builder().url(url).header("Origin", ORIGIN).build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(
                    JSONObject().put("kind", "hello").put("protocol", 1).put("version", BuildConfig.VERSION_NAME)
                        .put("name", "Genkan").put("capabilities", JSONArray()).toString(),
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val frame = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (frame.optString("kind")) {
                    "ping" -> webSocket.send("""{"kind":"pong"}""")
                    "reply" -> replies.remove(frame.optInt("id"))?.complete(frame.optJSONObject("response") ?: JSONObject())
                    // Clients ignore kinds they don't know (word-status: the host's Anki index changed).
                    "hello", "storage", "bye" -> {
                        if (frame.optJSONObject("changes")?.optJSONObject("wordStatusOverrides") != null) newestMarks.set(frame)
                        events.trySend(frame)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed.complete(if (response?.code == 503) "no Hachidori host is connected to the relay" else t.message ?: t.javaClass.simpleName)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // Answered, or the connection never counts as closed and the link isn't made again.
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                closed.complete(reason.ifEmpty { "closed ($code)" })
            }
        })
        var linked = false
        val link = Link(socket, replies, ids)
        val work = launch {
            for (frame in events) {
                when (frame.optString("kind")) {
                    "hello" -> {
                        linked = true
                        hostVersion = frame.optString("version")
                        frame.optJSONObject("snapshot")?.let { snapshot ->
                            meet(link, hostId(snapshot).orEmpty(), snapshot.optJSONObject("wordStatusOverrides"))
                            snapshot.optJSONObject("options")?.let { keepOptions(it) }
                        }
                        Log.i(TAG, "Linked to Hachidori ${frame.optString("version")}")
                        // Listening before the first ones go: a mark made meanwhile goes after them.
                        for (changed in listOf(words.changed, counts.changed)) {
                            launch(start = CoroutineStart.UNDISPATCHED) { changed.collect { send(link) } }
                        }
                        send(link)
                    }
                    "storage" -> {
                        val changes = frame.optJSONObject("changes")
                        changes?.optJSONObject("options")?.let { keepOptions(it) }
                        val marks = changes?.optJSONObject("wordStatusOverrides")
                        val restored = changes?.let { hostId(it) }?.let { renamed(link, it, marks) } == true
                        if (restored) send(link) else if (marks != null && newestMarks.get() === frame) {
                            adopt(marks)
                            report(hostVersion)
                        }
                    }
                    "bye" -> socket.close(1000, "bye")
                }
            }
        }
        val reason = try {
            closed.await()
        } finally {
            socket.cancel()
            work.cancel()
            replies.values.forEach { it.cancel() }
        }
        if (linked) LINKED_THEN_CLOSED else reason
    }

    private var hostVersion = ""

    /** The host's id in its hello's snapshot or a storage frame's changes; null when they carry none. */
    private fun hostId(of: JSONObject): String? =
        of.optJSONObject("lookupStats")?.takeIf { !it.isNull("generation") }?.optString("generation")?.takeIf { it.isNotEmpty() }

    /** The host answered, as [id] (empty: it has none yet) with [marks] (null: none): its own replace ours only when it's the one linked before. */
    private suspend fun meet(link: Link, id: String, marks: JSONObject?) = link.lock.withLock {
        link.host = id
        link.merged = id.isNotEmpty() && id == context.hachidoriStore.data.first()[HOST]
        if (link.merged) marks?.let { adopt(it) } else mergeWith(marks)
    }

    /**
     * The host linked now has another [id] than before: its first lookup gave it one, its counts were
     * reset, or a backup was restored over it. Only the last brings its [marks] in the same frame;
     * then they are merged, and true. So it is for a host that had no id yet.
     */
    private suspend fun renamed(link: Link, id: String, marks: JSONObject?): Boolean = link.lock.withLock {
        if (id == link.host) return@withLock false
        val restored = marks != null
        link.host = id
        if (restored) {
            link.merged = false
            mergeWith(marks)
        } else if (link.merged) {
            keepHost(id)
        }
        restored
    }

    private suspend fun mergeWith(marks: JSONObject?) {
        if (!words.linked) return
        // From here on the marks are no longer only the last host's: cut short, going back to that one merges too.
        context.hachidoriStore.edit { it.remove(HOST) }
        val did = words.mergeHost(marks?.optJSONArray("known").strings(), marks?.optJSONArray("ignored").strings())
        context.hachidoriStore.edit { prefs ->
            val before = prefs[MERGE]?.let(MergeNote::read)
            MergeNote.after(before, did, System.currentTimeMillis())?.let { prefs[MERGE] = it.write() }
        }
        Log.i(TAG, "Merged with a host not known from before: ${did.came} marks came, ${did.went} go up, ${did.differed} differ")
    }

    private suspend fun keepHost(id: String) {
        context.hachidoriStore.edit { prefs ->
            prefs[HOST] = id
            prefs[MERGE]?.let(MergeNote::read)?.takeIf { !it.done }?.let { prefs[MERGE] = it.copy(done = true).write() }
        }
    }

    /** Sends what waits; with all of it gone up, a merge is finished and the host known from here on. */
    private suspend fun send(link: Link) = link.lock.withLock {
        if (flush(link) && !link.merged && words.linked) {
            link.merged = true
            keepHost(link.host)
        }
    }

    private suspend fun adopt(overrides: JSONObject) {
        // Unlinked a moment ago: the marks here are no longer the host's to replace.
        if (!words.linked) return
        val known = overrides.optJSONArray("known").strings()
        val ignored = overrides.optJSONArray("ignored").strings()
        words.adoptHost(known, ignored)
    }

    /** Sends what waits here: marks first, then each lookup counted, one request each. Whether the host answered for every mark. */
    private suspend fun flush(link: Link): Boolean = sendLock.withLock {
        for (row in words.pending()) {
            val reply = link.request(
                "hd_word_status_override",
                JSONObject().put("headword", row.headword).put("status", row.status?.name?.lowercase() ?: JSONObject.NULL),
            ) ?: return@withLock false
            if (reply.optBoolean("ok")) words.sent(row) else Log.w(TAG, "Hachidori refused ${row.headword}: ${reply.optString("error")}")
        }
        for (row in counts.pending()) {
            repeat(row.pendingHost) {
                val reply = link.request("hd_lookup_stats_record", JSONObject().put("term", row.term).put("reading", row.reading))
                // Sent, but the answer lost: Hachidori never retries those, and neither do we.
                counts.sentOne(row.term, row.reading)
                val stats = reply?.optJSONObject("statistics") ?: return@withLock true
                counts.adoptHost(row.term, row.reading, stats.optInt("lookupCount"), stats.optLongOrNull("firstLookedUpAt"), stats.optLongOrNull("lastLookedUpAt"))
            }
        }
        report(hostVersion)
        true
    }

    private suspend fun report(version: String) {
        if (version.isNotEmpty()) hostVersion = version
        val marks = words.marks.value
        _status.value = HachidoriStatus.Linked(
            hostVersion,
            marks.count { it.value == WordStatus.KNOWN },
            marks.count { it.value == WordStatus.IGNORED },
            words.pending().size + counts.pending().sumOf { it.pendingHost },
        )
    }

    /** The open connection's requests. */
    private class Link(val socket: WebSocket, val replies: ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>, val ids: AtomicInteger) {
        /** Held while [host] and [merged] are read and changed. */
        val lock = Mutex()
        /** The host's id, empty while it has none. */
        var host = ""
        /** Whether the marks here and the host's are in step: merged, or it's the host linked before. */
        var merged = false

        /** The host's response to [type], or null when the link dropped or it didn't answer in time. */
        suspend fun request(type: String, payload: JSONObject): JSONObject? {
            val id = ids.incrementAndGet()
            val answer = CompletableDeferred<JSONObject>()
            replies[id] = answer
            val message = payload.put("target", "hoshidicts-worker").put("type", type).put("requestId", id)
            if (!socket.send(JSONObject().put("kind", "request").put("id", id).put("message", message).toString())) {
                replies.remove(id)
                return null
            }
            return withTimeoutOrNull(REQUEST_TIMEOUT_MS) { runCatching { answer.await() }.getOrNull() }.also { replies.remove(id) }
        }
    }

    private companion object {
        const val TAG = "HachidoriLink"
        /** The Origin the relay accepts from native clients. */
        const val ORIGIN = "hoshi://hoshidicts"
        const val MAX_BACKOFF_MS = 10_000L
        const val REQUEST_TIMEOUT_MS = 15_000L
        const val LINKED_THEN_CLOSED = "the link closed"
        val ADDRESS = stringPreferencesKey("address")
        val ENABLED = booleanPreferencesKey("enabled")
        val OPTIONS = stringPreferencesKey("options")
        /** The id of the host last merged with or adopted from; empty when it had none. */
        val HOST = stringPreferencesKey("host")
        val MERGE = stringPreferencesKey("merge")

        fun JSONArray?.strings(): List<String> = this?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
        fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) optLong(key) else null
    }
}
