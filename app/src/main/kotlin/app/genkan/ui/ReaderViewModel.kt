package app.genkan.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Context
import android.graphics.Bitmap
import app.genkan.manual.ManualText
import dagger.hilt.android.qualifiers.ApplicationContext
import app.genkan.anki.AnkiMiner
import app.genkan.anki.MineSource
import app.genkan.anki.MinedState
import app.genkan.audio.GameAudioRecorder
import app.genkan.capture.CaptureService
import app.genkan.capture.ScreenCapture
import app.genkan.stats.ReadingStats
import app.genkan.armsx2.ArmsxText
import app.genkan.azahar.AzaharText
import app.genkan.core.GameOverlay
import app.genkan.core.BuiltInText
import app.genkan.core.BuiltInPlayer
import app.genkan.core.ScreenLook
import app.genkan.core.ScreenLooks
import app.genkan.manual.PlayManual
import app.genkan.ppsspp.PpssppText
import app.genkan.dictionary.Dictionaries
import app.genkan.ocr.OcrReader
import app.genkan.ocr.OcrRegion
import app.genkan.dictionary.LookupResult
import app.genkan.reader.ReaderLineEntity
import app.genkan.reader.ReaderSession
import app.genkan.reader.ThreadSample
import app.genkan.dictionary.ScannedWord
import app.genkan.reader.Lines
import app.genkan.reader.NowPlaying
import app.genkan.words.GameLookupDao
import app.genkan.words.LookupCounts
import app.genkan.words.PopupPrefsSource
import app.genkan.words.WordMarkState
import app.genkan.words.WordMarks
import app.genkan.words.WordStatus
import app.genkan.words.WordStatuses
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/** A word in a backlog line to underline: where it is, and how Anki has it. */
data class LineMark(val start: Int, val end: Int, val state: WordMarkState)

/** The lookup's line id for answer [index] of a choice on screen: below every backlog id and the overlay's. */
fun answerLine(index: Int): Long = -100L - index

/** A word looked up in the backlog: where it starts, and what the dictionaries found there. */
data class Lookup(val lineId: Long, val start: Int, val result: LookupResult?, val lineText: String = "") {
    /** The characters the longest match covers, for the highlight. */
    val end: Int get() = start + (result?.matchedLength ?: 0)
}


/**
 * The game a lookup counts for: a manual's lookup on [lineId] for the manual's game ([manualKey])
 * when it was opened from that game's details, else the game being played ([playingKey]); null
 * with no game to count it for.
 */
fun lookupGameKey(lineId: Long?, manualKey: String?, playingKey: String): String? =
    manualKey?.takeIf { lineId == MANUAL_LINE } ?: playingKey.takeIf { it != NowPlaying.NONE.key }

/**
 * The backlog line a tap at [offset] in [text] on the game's picture is on, and the offset there:
 * the newest one holding it. A [whole] text, as a script gives it, is a line of its own first: a
 * short one said earlier may also be a part of what was said after it. It comes with its rows'
 * breaks, which its line is kept without ([Lines.normalise]). Null when no line holds it: answers
 * and menus, whose rows aren't one text, have none.
 */
fun lineOnScreen(lines: List<ReaderLineEntity>, text: String, offset: Int, whole: Boolean): Pair<ReaderLineEntity, Int>? {
    if (whole && offset in text.indices) {
        val kept = Lines.normalise(text)
        val line = lines.lastOrNull { it.text == kept }
        if (line != null) {
            // On a space or a break: the character after it, or the last one.
            val at = Lines.offsets(text, kept)
            val there = (offset until at.size).firstOrNull { at[it] >= 0 } ?: at.indices.lastOrNull { at[it] >= 0 }
            if (there != null) return line to at[there]
        }
    }
    return lines.lastOrNull { text in it.text }?.let { it to it.text.indexOf(text) + offset }
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val session: ReaderSession,
    val dictionaries: Dictionaries,
    val ocr: OcrReader,
    val capture: ScreenCapture,
    private val miner: AnkiMiner,
    private val library: app.genkan.library.LibraryDao,
    val audio: GameAudioRecorder,
    val stats: ReadingStats,
    val ppsspp: PpssppText,
    val azahar: AzaharText,
    val armsx: ArmsxText,
    val builtIn: BuiltInText,
    private val words: WordStatuses,
    private val counts: LookupCounts,
    private val gameLookups: GameLookupDao,
    private val wordMarks: WordMarks,
    private val popupPrefs: PopupPrefsSource,
    val overlay: GameOverlay,
    private val player: BuiltInPlayer,
    private val screenLooks: ScreenLooks,
    /** The playing game's manual, which the Manual chip opens over the reader. */
    val manual: PlayManual,
    private val manualText: ManualText,
) : ViewModel(), PopupActions {

    /** The look the built-in player draws its game with now and whether it's the one kept, or null with no game there. */
    val look: StateFlow<Pair<ScreenLook, Boolean>?> =
        player.game.map { game -> game?.let { it.look to (it.look == it.kept) } }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _pickingLook = MutableStateFlow(false)
    /** Whether the list of looks is open over the reader, to try them while playing. */
    val pickingLook: StateFlow<Boolean> = _pickingLook.asStateFlow()

    init {
        // The list is for the game it was opened over: it closes when that game ends or another starts.
        viewModelScope.launch { player.game.map { it?.romId }.distinctUntilChanged().collect { _pickingLook.value = false } }
    }

    fun openLookPicker() {
        if (look.value != null) _pickingLook.value = true
    }

    fun closeLookPicker() {
        _pickingLook.value = false
    }

    /** Draws the game with [picked] at once, for this play only; the list stays open to compare. */
    fun tryLook(picked: ScreenLook) {
        player.setLook(picked)
    }

    /** Makes the look on screen the game's own, as its details' Look button would. */
    fun keepLook() {
        val game = player.game.value ?: return
        viewModelScope.launch {
            screenLooks.setGame(game.romId, game.look)
            player.lookKept()
        }
    }

    /** Each backlog line's words, as scanned for its text (scanning is the slow part, done once). */
    private val scanned = HashMap<Long, Pair<String, List<ScannedWord>>>()

    private val _lineMarks = MutableStateFlow<Map<Long, List<LineMark>>>(emptyMap())
    /** The underlines for each backlog line, by line id: words not in Anki, or being learned. */
    val lineMarks: StateFlow<Map<Long, List<LineMark>>> = _lineMarks.asStateFlow()

    /** The entries the popup shows now (a link can replace the tapped word's). */
    private var shownResult: LookupResult? = null

    init {
        // A card queued offline reaching Anki later turns its badge to "In Anki".
        viewModelScope.launch { miner.deliveries.collect { refreshStates() } }
        viewModelScope.launch { words.marks.collect { refreshMarks() } }
        viewModelScope.launch {
            combine(session.lines, wordMarks.revision, wordMarks.enabled) { lines, _, on -> lines to on }.collectLatest { (lines, on) ->
                if (!on) {
                    _lineMarks.value = emptyMap()
                    return@collectLatest
                }
                // Marks restyle without scanning again; new lines are scanned newest first.
                publishMarks(lines)
                var fresh = 0
                for (line in lines.asReversed()) {
                    if (scanned[line.id]?.first == line.text) continue
                    scanned[line.id] = line.text to dictionaries.scan(line.text)
                    if (++fresh % PUBLISH_EVERY == 0) publishMarks(lines)
                }
                scanned.keys.retainAll(lines.map { it.id }.toSet())
                publishMarks(lines)
            }
        }
    }

    private val _editingArea = MutableStateFlow<Bitmap?>(null)
    /** The top-screen snapshot the reading area is being drawn on, while the editor is open. */
    val editingArea: StateFlow<Bitmap?> = _editingArea.asStateFlow()

    /**
     * Switches OCR on or off. On needs screen capture: when it isn't running, [askConsent]
     * shows Android's prompt, and reading starts once capture does.
     */
    fun toggleOcr(askConsent: () -> Unit) {
        if (ocr.enabled.value) {
            // Capture only ever starts for OCR, so it stops with it: no cast icon left behind.
            ocr.setEnabled(false)
            if (capture.running.value) CaptureService.stop(context)
            return
        }
        ocr.setEnabled(true)
        if (!capture.running.value) askConsent()
    }

    fun editArea() {
        closeLookup()
        _editingArea.value = capture.frame()
    }

    fun saveArea(region: OcrRegion) {
        viewModelScope.launch { ocr.saveRegion(region) }
        _editingArea.value = null
    }

    fun resetArea() {
        viewModelScope.launch { ocr.resetRegion() }
        _editingArea.value = null
    }

    fun closeArea() {
        _editingArea.value = null
    }

    private val _lookup = MutableStateFlow<Lookup?>(null)
    val lookup: StateFlow<Lookup?> = _lookup.asStateFlow()

    private val _popup = MutableStateFlow<PopupContent?>(null)
    /** What the popup shows; a kanji or a dictionary link can replace the tapped word's entries. */
    val popup: StateFlow<PopupContent?> = _popup.asStateFlow()

    private val _picking = MutableStateFlow(false)
    /** The thread picker is open by choice (it also shows while no thread is chosen). */
    val picking: StateFlow<Boolean> = _picking.asStateFlow()

    private var lookupJob: Job? = null

    /** A tap at [offset] in [line]: look up the text from there to the end of the line. */
    fun lookUp(line: ReaderLineEntity, offset: Int) = lookUp(line.id, line.text, offset)

    /**
     * A tap on the overlay over the game, at [offset] in the [text] OCR read there (one row of
     * the box): the same lookup, on the newest backlog line holding that row when there is one
     * (it's highlighted there, and the whole line and its voice go on a card), else on the row.
     * A script's [text] is a whole one, perhaps said before the newest ([lineOnScreen]).
     */
    fun lookUpOnScreen(text: String, offset: Int) {
        val found = lineOnScreen(session.lines.value, text, offset, whole = builtIn.scriptScreen.value.lines.any { it.text == text })
        if (found != null) found.let { (line, at) -> lookUp(line.id, line.text, at) } else lookUp(SCREEN_LINE, text, offset)
    }

    /**
     * Looks up each tap on the overlay over the game, for as long as it's collected. Only for the bottom
     * screen's reader: the player sends taps when that is the one there, and any other reader alive
     * would look the word up, and count it, once more.
     */
    suspend fun lookUpTaps() {
        overlay.taps.collect { lookUpOnScreen(it.text, it.offset) }
    }

    /** Taps on the playing game's manual: each looks the word under it up as a line of its own. */
    val manualTaps = ManualTaps(manualText, viewModelScope) { text, offset -> lookUp(MANUAL_LINE, text, offset) }

    /**
     * The game a manual's lookups count for ("game:<id>"), while a manual opened from a game's
     * details is showing; null counts them for the game being played, as every other lookup.
     */
    var manualGameKey: String? = null

    /** That game's title, for a card from its manual; null with the game being played. */
    var manualGameTitle: String? = null

    /** The manual went: its lookup goes with it. */
    fun manualClosed() {
        manualTaps.closed()
        if (_lookup.value?.lineId == MANUAL_LINE) closeLookup()
    }

    /** A tap at [offset] in answer [index] of the choice on screen: the answer is looked up as a line of its own. */
    fun lookUpAnswer(index: Int, text: String, offset: Int) = lookUp(answerLine(index), text, offset)

    /** Looks the text from [offset] on up; false when [offset] isn't in [text], so nothing started. */
    private fun lookUp(lineId: Long, text: String, offset: Int): Boolean {
        if (offset !in text.indices) return false
        manualTaps.clearHit()
        // Start on a whole character: never between the halves of a surrogate pair (𠮟).
        val start = if (offset > 0 && text[offset].isLowSurrogate()) offset - 1 else offset
        lookupJob?.cancel()
        _lookup.value = Lookup(lineId, start, null, text)
        _popup.value = null
        stats.onInteraction()
        lookupJob = viewModelScope.launch {
            val result = dictionaries.lookup(text.substring(start), popupPrefs.prefs.value.maxResults)
            _lookup.value = Lookup(lineId, start, result, text)
            show(result)
        }
        return true
    }

    /** Shows [result] with each entry's Anki badge, then checks Anki itself for them. */
    private suspend fun show(result: LookupResult) {
        shownResult = result
        val styles = dictionaries.stylesJson()
        val expressions = result.hits.map { it.expression }
        // A popup visit counts once, for the first result's headword, as Hachidori counts it.
        val first = result.hits.firstOrNull()
        val prefs = popupPrefs.prefs.value
        val count = if (first != null && prefs.counts) counts.record(first.expression, first.reading) else 0
        // And for the game being read, whatever the popup shows, for the game's details.
        val game = lookupGameKey(_lookup.value?.lineId, manualGameKey, session.game.value.key)
        if (first != null && game != null) {
            WordStatuses.key(first.expression).takeIf { it.isNotEmpty() }?.let { term ->
                gameLookups.record(game, term, WordStatuses.key(first.reading), System.currentTimeMillis())
            }
        }
        val summary = if (prefs.summary) {
            org.json.JSONObject().put("count", prefs.summaryCount).put("dictionary", prefs.summaryDictionary ?: org.json.JSONObject.NULL).toString()
        } else {
            "null"
        }
        _popup.value = PopupContent.Terms(result.json, styles, statesJson(expressions), marksJson(result), count, summary)
        viewModelScope.launch {
            miner.refreshFromAnki(expressions)
            refreshStates()
        }
    }

    /** Each hit's hand mark, as the page wants it. */
    private fun marksJson(result: LookupResult): String =
        result.hits.joinToString(",", "[", "]") { hit -> words.status(hit.expression)?.let { "\"$it\"" } ?: "null" }

    override fun setMark(index: Int, status: String) {
        val result = shownResult ?: return
        val hit = result.hits.getOrNull(index) ?: return
        val mark = runCatching { WordStatus.valueOf(status) }.getOrNull() ?: return
        viewModelScope.launch { words.toggle(hit.expression, mark) }
    }

    private fun publishMarks(lines: List<ReaderLineEntity>) {
        _lineMarks.value = lines.associate { line ->
            val words = scanned[line.id]?.takeIf { it.first == line.text }?.second.orEmpty()
            line.id to words.mapNotNull { w ->
                wordMarks.state(w.expression, w.reading)?.takeIf { it != WordMarkState.KNOWN }?.let { LineMark(w.start, w.end, it) }
            }
        }
    }

    private val _notice = MutableStateFlow<String?>(null)
    /** A passing message for the bar (what a snapshot did). */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** A snapshot of the built-in player's game now, for Yomikata. */
    fun snapshotNow() {
        viewModelScope.launch {
            _notice.value = builtIn.snapshotNow()
            kotlinx.coroutines.delay(NOTICE_MS)
            _notice.value = null
        }
    }

    private val _disks = MutableStateFlow<app.genkan.core.DiskSet?>(null)
    /** The built-in player's game's disks, while it has more than one: the bar's disk chip. */
    val disks: StateFlow<app.genkan.core.DiskSet?> = _disks.asStateFlow()

    private val _swap = MutableStateFlow<DiskSwapState?>(null)
    /** A disk swap being shown on the bottom screen. */
    val swap: StateFlow<DiskSwapState?> = _swap.asStateFlow()

    init {
        // Asked again now and then: a game's set can change under it (a disc asked for in the core's own menu).
        viewModelScope.launch {
            player.game.collectLatest { game ->
                if (game == null) {
                    _disks.value = null
                    return@collectLatest
                }
                while (true) {
                    if (_swap.value == null) _disks.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { player.disks() }
                    kotlinx.coroutines.delay(DISKS_EVERY_MS)
                }
            }
        }
    }

    /**
     * Takes the disk in out and puts the next in (a disk's other side, then the next disk; the next
     * disc of a set), shown with the game's own media while the drive is empty.
     */
    fun swapDisk() {
        val set = _disks.value ?: return
        if (_swap.value != null) return
        val romId = player.game.value?.romId ?: return
        viewModelScope.launch {
            val game = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { library.game(romId) }
            val to = set.next
            val state = DiskSwapState(
                key = System.nanoTime(),
                title = game?.name ?: "",
                kind = app.genkan.library.MediaKind.forSlug(game?.platformSlug),
                spec = app.genkan.library.GameCase.specFor(game?.platformSlug),
                physical = app.genkan.art.RomMArt.of(game?.physicalPath),
                logo = app.genkan.art.RomMArt.of(game?.logoPath),
                from = set.label(set.current),
                to = set.label(to),
            )
            val swapped = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                player.swapDisk(to, SwapBeats.emptyMs(state.durationMs))
            }
            if (!swapped) {
                _notice.value = "This game's disk couldn't be changed"
                kotlinx.coroutines.delay(NOTICE_MS)
                _notice.value = null
                return@launch
            }
            _swap.value = state
            _disks.value = set.copy(current = to)
            kotlinx.coroutines.delay(state.durationMs + SWAP_LINGER_MS)
            _swap.value = null
        }
    }

    /** The shown entries' marks, again: a mark changed (here, or in settings). */
    private fun refreshMarks() {
        val result = shownResult ?: return
        val current = _popup.value as? PopupContent.Terms ?: return
        if (current.hitsJson == result.json) _popup.value = current.copy(marksJson = marksJson(result))
    }

    private suspend fun statesJson(expressions: List<String>): String {
        val states = miner.states(expressions)
        return expressions.joinToString(",", "[", "]") { "\"${states[it] ?: MinedState.NEW}\"" }
    }

    private suspend fun refreshStates() {
        val current = _popup.value as? PopupContent.Terms ?: return
        val result = shownResult ?: return
        if (current.hitsJson != result.json) return
        _popup.value = current.copy(statesJson = statesJson(result.hits.map { it.expression }))
    }

    override fun mine(index: Int, furiganaPlain: String) {
        val lookup = _lookup.value ?: return
        val hit = shownResult?.hits?.getOrNull(index) ?: return
        // From a manual: its page around the line is the card's picture, and there's no voice.
        val fromManual = lookup.lineId == MANUAL_LINE
        val manualHit = manualTaps.hit.value
        if (fromManual && manualHit == null) return
        // Otherwise the top screen as it is now: the game's scene for the card.
        val screen = if (!fromManual && capture.running.value) capture.frame() else null
        val voice = if (fromManual) null else sentenceAudio(lookup.lineId)
        val title = (if (fromManual) manualGameTitle else null) ?: session.game.value.title
        // A manual's game may not be the one running: its card goes without a platform.
        val platform = if (fromManual && manualGameTitle != null) null else session.game.value.platform
        viewModelScope.launch {
            val picture = if (fromManual) manualHit?.let { manualTaps.picture(it) } else screen
            // The page wouldn't render again: the card still goes, without its picture.
            if (fromManual && picture == null) manualTaps.say("Card made without a picture of the page")
            miner.mine(
                MineSource(
                    hit = hit,
                    sentence = lookup.lineText,
                    matchStart = lookup.start,
                    matchLength = if (shownResult == lookup.result) hit.matched.length else 0,
                    furiganaPlain = furiganaPlain,
                    gameTitle = title,
                    platformName = platform?.let { library.platformName(it) },
                ),
                picture,
                voice,
                // The built-in player keeps the last seconds of the game: the card's picture moves.
                animated = if (fromManual || player.game.value == null) null else { file -> player.recentGif(file, ANIMATED_PICTURE_MS) },
            )
            // The page's crop is this card's alone once its file is written.
            if (fromManual) picture?.recycle()
            refreshStates()
        }
    }

    override fun lookUpKanji(character: String) {
        if (_lookup.value == null) return
        lookupJob?.cancel()
        lookupJob = viewModelScope.launch {
            _popup.value = PopupContent.Kanji(character, dictionaries.kanjiJson(character))
        }
    }

    /** A dictionary's link to another word: its entries replace the popup's, the highlight stays. */
    override fun lookUp(text: String) {
        if (_lookup.value == null) return
        lookupJob?.cancel()
        lookupJob = viewModelScope.launch { show(dictionaries.lookup(text, popupPrefs.prefs.value.maxResults)) }
    }

    /**
     * The line's voice: from a moment before it arrived (OCR reads a line once it stops
     * changing, after the voice began) until the next line did, or now, at most
     * [MAX_CLIP_MS]; silence trimmed off both ends.
     */
    private fun sentenceAudio(lineId: Long): ShortArray? {
        if (!audio.running.value) return null
        val lines = session.lines.value
        val i = lines.indexOfFirst { it.id == lineId }
        if (i < 0) return null
        val from = lines[i].at - LEAD_MS
        val to = minOf(lines.getOrNull(i + 1)?.at ?: System.currentTimeMillis(), from + MAX_CLIP_MS)
        return audio.clip(from, to)
    }

    /** Starts recording game audio once the permission is granted (capture must be on). */
    fun onAudioPermission(granted: Boolean) {
        if (granted) capture.startAudio()
    }

    fun closeLookup() {
        lookupJob?.cancel()
        _lookup.value = null
        _popup.value = null
        manualTaps.clearHit()
    }

    fun openPicker() {
        closeLookup()
        _picking.value = true
    }

    fun closePicker() {
        _picking.value = false
    }

    fun choose(sample: ThreadSample) {
        viewModelScope.launch {
            session.choose(sample)
            _picking.value = false
        }
    }

    internal companion object {
        /** How much of the game a card's animated picture shows, up to the moment it's mined. */
        const val ANIMATED_PICTURE_MS = 2_500
        /** The line id of a lookup from the overlay whose text isn't in the backlog. */
        const val SCREEN_LINE = -1L
        /** Lines scanned between showing their marks, on a full backlog. */
        const val PUBLISH_EVERY = 10
        const val NOTICE_MS = 5_000L
        /** How often the player is asked for its game's disks. */
        private const val DISKS_EVERY_MS = 2_000L
        /** How long the swap's last frame stays, saying which disk is in, before the reader shows again. */
        private const val SWAP_LINGER_MS = 1_200L
        const val LEAD_MS = 2_500L
        const val MAX_CLIP_MS = 20_000L
    }
}
