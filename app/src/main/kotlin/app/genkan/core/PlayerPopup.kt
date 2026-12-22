package app.genkan.core

import app.genkan.anki.AnkiMiner
import app.genkan.anki.MineSource
import app.genkan.anki.MinedState
import app.genkan.audio.GameAudioRecorder
import app.genkan.capture.ScreenCapture
import app.genkan.dictionary.Dictionaries
import app.genkan.dictionary.LookupResult
import app.genkan.library.LibraryDao
import app.genkan.reader.ReaderSession
import app.genkan.ui.PopupContent
import app.genkan.ui.ReaderViewModel
import app.genkan.ui.lineOnScreen
import app.genkan.ui.lookupGameKey
import app.genkan.words.GameLookupDao
import app.genkan.words.LookupCounts
import app.genkan.words.PopupPrefsSource
import app.genkan.words.WordStatus
import app.genkan.words.WordStatuses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The lookups behind the popup the built-in player draws over its game where the reader has no
 * screen of its own ([ReaderPlace]): a tap on the game's text shows the word's entries there, and
 * the game runs on. Done here, in the launcher's process, where the dictionaries, the backlog and
 * Anki are; the player asks over [ICoreHost] and gets the popup page's own script back. It counts,
 * marks and makes cards as the reader's popup does ([ReaderViewModel]).
 */
@Singleton
class PlayerPopup @Inject constructor(
    private val dictionaries: Dictionaries,
    private val session: ReaderSession,
    private val builtIn: BuiltInText,
    private val player: BuiltInPlayer,
    private val miner: AnkiMiner,
    private val library: LibraryDao,
    private val capture: ScreenCapture,
    private val audio: GameAudioRecorder,
    private val words: WordStatuses,
    private val counts: LookupCounts,
    private val gameLookups: GameLookupDao,
    private val popupPrefs: PopupPrefsSource,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** What the popup shows now: the text looked up, from where, and its entries. */
    private class Shown(val lineId: Long, val lineText: String, val start: Int, val looked: LookupResult, val result: LookupResult) {
        fun with(result: LookupResult) = Shown(lineId, lineText, start, looked, result)
    }

    private val shown = PopupShown<Shown>()

    /**
     * Looks the game's text [text] up from [offset], on its backlog line when the backlog has it;
     * the popup page's script, or null when nothing was found there (no popup) or a lookup after [turn] came first.
     */
    suspend fun lookUp(text: String, offset: Int, turn: Long): String? = lock.withLock {
        if (!shown.begin(turn) || offset !in text.indices) return null
        val found = lineOnScreen(session.lines.value, text, offset, whole = builtIn.scriptScreen.value.lines.any { it.text == text })
        val (lineId, lineText, at) = found?.let { (line, at) -> Triple(line.id, line.text, at) } ?: Triple(ReaderViewModel.SCREEN_LINE, text, offset)
        // Start on a whole character: never between the halves of a surrogate pair.
        val start = if (at > 0 && lineText[at].isLowSurrogate()) at - 1 else at
        val result = dictionaries.lookup(lineText.substring(start), popupPrefs.prefs.value.maxResults)
        if (result.hits.isEmpty()) return null
        show(Shown(lineId, lineText, start, result, result))
    }

    /**
     * What the page asked for ([kind]: "mine", "mark", "kanji" or "word"), on hit [index] with
     * [arg]; the script that shows the outcome, or null when nothing changes, or the popup no longer
     * shows [entries] (PopupShown), the ones the page had when it asked.
     */
    suspend fun act(kind: String, index: Int, arg: String, entries: Long): String? = if (kind == "mine") makeCard(index, arg, entries) else lock.withLock {
        val now = shown.at(entries) ?: return null
        when (kind) {
            "mark" -> {
                val hit = now.result.hits.getOrNull(index) ?: return null
                val mark = runCatching { WordStatus.valueOf(arg) }.getOrNull() ?: return null
                words.toggle(hit.expression, mark)
                PopupShown.update(entries, "genkanSetMarks(${marksJson(now.result)})")
            }
            "kanji" -> PopupContent.Kanji(arg, dictionaries.kanjiJson(arg)).script()
            "word" -> show(now.with(dictionaries.lookup(arg, popupPrefs.prefs.value.maxResults)))
            else -> null
        }
    }

    /** A dictionary's picture for the page ([path]: "<dictionary>/<file>"), or null. */
    suspend fun media(path: String): ByteArray? {
        val slash = path.indexOf('/')
        if (slash < 0) return null
        return dictionaries.media(path.substring(0, slash), path.substring(slash + 1))
    }

    /** The popup of lookup [turn] closed. */
    fun closed(turn: Long) {
        scope.launch { lock.withLock { shown.closed(turn) } }
    }

    /** The popup shows [next] from here: the page's script for it. Call under [lock]. */
    private suspend fun show(next: Shown): String {
        val entries = shown.show(next)
        return PopupShown.script(entries, content(next, record = true).script())
    }

    /** A card of hit [index]: its pictures take seconds, so other lookups and marks don't wait for it. */
    private suspend fun makeCard(index: Int, furiganaPlain: String, entries: Long): String? {
        val now = lock.withLock { shown.at(entries) } ?: return null
        val hit = now.result.hits.getOrNull(index) ?: return null
        mine(now, hit, furiganaPlain)
        return PopupShown.update(entries, "genkanSetStates(${statesJson(now.result.hits.map { it.expression })})")
    }

    /** The page's content for [showing]; a first showing ([record]) counts, as the reader's popup does. */
    private suspend fun content(showing: Shown, record: Boolean): PopupContent.Terms {
        val result = showing.result
        val prefs = popupPrefs.prefs.value
        val first = result.hits.firstOrNull()
        val count = if (record && first != null && prefs.counts) counts.record(first.expression, first.reading) else 0
        val game = lookupGameKey(showing.lineId, null, session.game.value.key)
        if (record && first != null && game != null) {
            WordStatuses.key(first.expression).takeIf { it.isNotEmpty() }?.let { term ->
                gameLookups.record(game, term, WordStatuses.key(first.reading), System.currentTimeMillis())
            }
        }
        val summary = if (prefs.summary) {
            org.json.JSONObject().put("count", prefs.summaryCount).put("dictionary", prefs.summaryDictionary ?: org.json.JSONObject.NULL).toString()
        } else {
            "null"
        }
        val expressions = result.hits.map { it.expression }
        // Anki's own word on them is asked afterwards; the badges known now show at once.
        scope.launch { miner.refreshFromAnki(expressions) }
        return PopupContent.Terms(result.json, dictionaries.stylesJson(), statesJson(expressions), marksJson(result), count, summary)
    }

    private suspend fun mine(now: Shown, hit: app.genkan.dictionary.TermHit, furiganaPlain: String) {
        val game = session.game.value
        miner.mine(
            MineSource(
                hit = hit,
                sentence = now.lineText,
                matchStart = now.start,
                matchLength = if (now.result === now.looked) hit.matched.length else 0,
                furiganaPlain = furiganaPlain,
                gameTitle = game.title,
                platformName = game.platform?.let { library.platformName(it) },
            ),
            if (capture.running.value) capture.frame() else null,
            sentenceAudio(now.lineId),
            animated = if (player.game.value == null) null else { file -> player.recentGif(file, ReaderViewModel.ANIMATED_PICTURE_MS) },
        )
    }

    /** The line's voice, as the reader's popup takes it ([ReaderViewModel]). */
    private fun sentenceAudio(lineId: Long): ShortArray? {
        if (!audio.running.value) return null
        val lines = session.lines.value
        val i = lines.indexOfFirst { it.id == lineId }
        if (i < 0) return null
        val from = lines[i].at - ReaderViewModel.LEAD_MS
        val to = minOf(lines.getOrNull(i + 1)?.at ?: System.currentTimeMillis(), from + ReaderViewModel.MAX_CLIP_MS)
        return audio.clip(from, to)
    }

    private suspend fun statesJson(expressions: List<String>): String {
        val states = miner.states(expressions)
        return expressions.joinToString(",", "[", "]") { "\"${states[it] ?: MinedState.NEW}\"" }
    }

    private fun marksJson(result: LookupResult): String =
        result.hits.joinToString(",", "[", "]") { hit -> words.status(hit.expression)?.let { "\"$it\"" } ?: "null" }
}
