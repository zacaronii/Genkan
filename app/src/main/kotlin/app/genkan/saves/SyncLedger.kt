package app.genkan.saves

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * Where a sync files a game's save and state in RomM: the real ones under the save's own emulator
 * folder and Genkan's slot; a test play's (test mode, a device round) under [TEST] for both, from
 * its scratch copies only, so it never meets the real save or the real slot.
 */
data class SyncScope(val test: Boolean) {
    /** The save's emulator folder in RomM. */
    fun emulator(real: String): String = if (test) TEST else real

    /** The id [romId]'s notes are kept under: a test play's are never the real game's. */
    fun ledgerId(romId: Long): Long = if (test) -romId else romId

    /** The slot the save pairs on. */
    val slot: String get() = if (test) TEST else SaveSync.SLOT

    /** The emulator folder a built-in core's states are filed under. */
    fun stateEmulator(coreId: String): String = if (test) TEST else "genkan-$coreId"

    companion object {
        const val TEST = "genkan-test"
    }
}

/**
 * What the sync remembers across restarts (files/save-sync.json): the games whose sync failed and
 * wait to be tried again ([pending]), the conflicts waiting for the player's choice ([conflict],
 * when each was found, by the player's folder it is about), what each player's copy of a game's save was when last in step ([inStep]),
 * and, per game, the resume state's times when it was last in step with RomM
 * ([stateMark]). Written whole, as Genkan's other small stores.
 */
class SyncLedger(private val file: File) {
    init {
        // Conflicts kept before they held a game's save back (version 2) are dropped once: a watched
        // console's could never be settled, and a test play's was the real game's. One that still
        // stands comes back with RomM's next answer.
        val old = read()
        if (old.length() > 0 && old.optInt(VERSION) < 2) edit { it.remove(CONFLICTS) }
    }

    /**
     * A resume state as it was last in step. [own]: the id of the state of this device's in RomM beside
     * the game's own, after both were kept; null while there's one line. [id] and [size]: RomM's state
     * itself, which tell one replaced within the same second; null in marks from before they were kept.
     */
    data class StateMark(val serverUpdatedAt: Long, val localModified: Long, val own: Long? = null, val id: Long? = null, val size: Long? = null)

    @Synchronized fun pending(): Set<Long> = read().optJSONArray(PENDING).longs()

    @Synchronized fun markPending(romId: Long, waiting: Boolean) = edit {
        val set = it.optJSONArray(PENDING).longs().toMutableSet()
        if (waiting) set += romId else set -= romId
        it.put(PENDING, JSONArray(set.sorted()))
    }

    /** The games with a conflict in any of their places, and when the first of it was found. */
    @Synchronized fun conflicts(): Map<Long, Long> {
        val all = read().optJSONObject(CONFLICTS) ?: return emptyMap()
        return all.keys().asSequence().mapNotNull { k -> k.substringBefore('|').toLongOrNull()?.let { it to all.optLong(k) } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.min() }
    }

    /**
     * When [romId]'s conflict over its save at [place], one player's folder, was found; null: none.
     * One kept before the place was noted counts for each of the game's places.
     */
    @Synchronized fun conflict(romId: Long, place: String): Long? = read().optJSONObject(CONFLICTS)?.let { all ->
        listOf(key(romId, place), romId.toString()).firstOrNull(all::has)?.let(all::optLong)
    }

    /** When the save [romId]'s conflict at [place] began with was written, or null when that wasn't noted. */
    @Synchronized fun conflictSaveAt(romId: Long, place: String): Long? =
        read().optJSONObject(CONFLICT_SAVES)?.optLong(key(romId, place))?.takeIf { it != 0L }

    /** [saveAt]: when the device's save in conflict was written. */
    @Synchronized fun setConflict(romId: Long, place: String, at: Long?, saveAt: Long? = null) = edit {
        val all = it.optJSONObject(CONFLICTS) ?: JSONObject()
        all.remove(romId.toString())
        if (at == null) all.remove(key(romId, place)) else all.put(key(romId, place), at)
        it.put(CONFLICTS, all)
        val saves = it.optJSONObject(CONFLICT_SAVES) ?: JSONObject()
        if (at == null || saveAt == null) saves.remove(key(romId, place)) else saves.put(key(romId, place), saveAt)
        it.put(CONFLICT_SAVES, saves)
        // Settled: the next conflict archives afresh.
        if (at == null) it.optJSONObject(ARCHIVED)?.remove(key(romId, place))
    }

    /** Drops what is kept of [romId]'s conflict at [place] alone: one from before the place was noted may be about another. */
    @Synchronized fun forgetConflict(romId: Long, place: String) {
        if (read().optJSONObject(CONFLICTS)?.has(key(romId, place)) != true) return
        edit { all -> for (kept in listOf(CONFLICTS, CONFLICT_SAVES, ARCHIVED)) all.optJSONObject(kept)?.remove(key(romId, place)) }
    }

    /** What the save in one player's folder ([mine]) and RomM's newest ([romm]) were when last in step: their hashes. */
    data class InStep(val mine: String, val romm: String)

    /** [romId]'s save at [place], one player's folder for it, as last in step with RomM; null when never known to be. */
    @Synchronized fun inStep(romId: Long, place: String): InStep? =
        read().optJSONObject(IN_STEP)?.optJSONArray(key(romId, place))?.let { InStep(it.optString(0), it.optString(1)) }

    /** Whether [romId] was in step at another place than [place]: its other player's folder. */
    @Synchronized fun inStepElsewhere(romId: Long, place: String): Boolean =
        read().optJSONObject(IN_STEP)?.keys()?.asSequence().orEmpty().any { it.startsWith(key(romId, "")) && it != key(romId, place) }

    /** [romId]'s save at [place] is in step: what it was started with or without there is no question any more. */
    @Synchronized fun setInStep(romId: Long, place: String, now: InStep) = edit {
        val key = key(romId, place)
        it.put(IN_STEP, (it.optJSONObject(IN_STEP) ?: JSONObject()).put(key, JSONArray(listOf(now.mine, now.romm))))
        for (notes in listOf(STARTED_FROM, SENT, LEFT_BY_ANOTHER)) it.optJSONObject(notes)?.remove(key)
        it.optJSONObject(PLAYED_FROM)?.let { from -> if (from.optString(key) != now.mine) from.remove(key) }
        for (list in listOf(STARTED_WITHOUT, PLAYED_BY_ANOTHER)) it.put(list, JSONArray(it.optJSONArray(list).strings() - key))
    }

    /**
     * Whether [romId] was started at [place] with no save of its there: what it made then began from
     * nothing, and isn't the later self of the save RomM holds. Until in step there.
     */
    @Synchronized fun startedWithout(romId: Long, place: String): Boolean = key(romId, place) in read().optJSONArray(STARTED_WITHOUT).strings()

    @Synchronized fun setStartedWithout(romId: Long, place: String) = edit {
        it.put(STARTED_WITHOUT, JSONArray((it.optJSONArray(STARTED_WITHOUT).strings() + key(romId, place)).distinct()))
    }

    /** A save a game was started from: its [hash], and its file's time ([at]). */
    data class StartedFrom(val hash: String, val at: Long) {
        /** Whether it was there before RomM's save of [serverIso] was. */
        fun olderThan(serverIso: String?): Boolean = StateSync.millis(serverIso)?.let { at < it } ?: false
    }

    /** The save [romId] was first started from at [place], while it was never known to be in step there. */
    @Synchronized fun startedFrom(romId: Long, place: String): StartedFrom? =
        read().optJSONObject(STARTED_FROM)?.optJSONArray(key(romId, place))?.let { StartedFrom(it.optString(0), it.optLong(1)) }

    @Synchronized fun setStartedFrom(romId: Long, place: String, save: StartedFrom) = edit {
        it.put(STARTED_FROM, (it.optJSONObject(STARTED_FROM) ?: JSONObject()).put(key(romId, place), JSONArray(listOf(save.hash, save.at))))
    }

    /**
     * The game whose save file [place] is: the first that was started or synced there, as two games
     * with the same file name share one. For a place never noted, one last in step there.
     */
    @Synchronized fun owner(place: String): Long? = read().let { all ->
        all.optJSONObject(OWNERS)?.optLong(place)?.takeIf { it != 0L }
            ?: all.optJSONObject(IN_STEP)?.keys()?.asSequence().orEmpty().firstOrNull { it.substringAfter('|') == place }?.substringBefore('|')?.toLongOrNull()
    }

    /** [place] is [romId]'s file from here on; [left]: the hash of the save there, when it's the game's that had the file before. */
    @Synchronized fun setOwner(place: String, romId: Long, left: String? = null) = edit {
        it.put(OWNERS, (it.optJSONObject(OWNERS) ?: JSONObject()).put(place, romId))
        if (left == null) return@edit
        it.put(LEFT_BY_ANOTHER, (it.optJSONObject(LEFT_BY_ANOTHER) ?: JSONObject()).put(key(romId, place), left))
        it.put(PLAYED_BY_ANOTHER, JSONArray((it.optJSONArray(PLAYED_BY_ANOTHER).strings() + key(romId, place)).distinct()))
    }

    /** The hash of the save another game left in [romId]'s file at [place] when it became this one's. Until in step there. */
    @Synchronized fun leftByAnother(romId: Long, place: String): String? =
        read().optJSONObject(LEFT_BY_ANOTHER)?.optString(key(romId, place))?.takeIf { it.isNotEmpty() }

    /** Whether a game other than [romId] was last in step at [place] with the save hashed [hash]. */
    @Synchronized fun inStepAsAnothers(romId: Long, place: String, hash: String): Boolean = read().optJSONObject(IN_STEP)?.let { all ->
        all.keys().asSequence().any { it.substringAfter('|') == place && it != key(romId, place) && all.optJSONArray(it)?.optString(0) == hash }
    } ?: false

    /**
     * Whether another game was started over [romId]'s save file at [place]: what the file holds then
     * may be that one's. Until in step there.
     */
    @Synchronized fun playedByAnother(romId: Long, place: String): Boolean = key(romId, place) in read().optJSONArray(PLAYED_BY_ANOTHER).strings()

    @Synchronized fun setPlayedByAnother(romId: Long, place: String) = edit {
        it.put(PLAYED_BY_ANOTHER, JSONArray((it.optJSONArray(PLAYED_BY_ANOTHER).strings() + key(romId, place)).distinct()))
    }

    /** The hash of the save [romId] was last started from at [place]: one that differs from it since was made by playing. */
    @Synchronized fun playedFrom(romId: Long, place: String): String? =
        read().optJSONObject(PLAYED_FROM)?.optString(key(romId, place))?.takeIf { it.isNotEmpty() }

    @Synchronized fun setPlayedFrom(romId: Long, place: String, hash: String) = edit {
        it.put(PLAYED_FROM, (it.optJSONObject(PLAYED_FROM) ?: JSONObject()).put(key(romId, place), hash))
    }

    /** Whether [hash] was on its way up from [place] since the two were last in step, whatever came of it: RomM may have taken it. */
    @Synchronized fun sent(romId: Long, place: String, hash: String): Boolean =
        hash in read().optJSONObject(SENT)?.optJSONArray(key(romId, place)).strings()

    @Synchronized fun addSent(romId: Long, place: String, hash: String) = edit {
        val all = it.optJSONObject(SENT) ?: JSONObject()
        val key = key(romId, place)
        it.put(SENT, all.put(key, JSONArray((all.optJSONArray(key).strings() - hash + hash).takeLast(KEPT_SENT))))
    }

    private fun key(romId: Long, place: String) = "$romId|$place"

    /** The device's saves archived in RomM for a conflict: the one it began with and the latest, by their hashes. */
    data class Archived(val first: String, val latest: String)

    /** What's archived in RomM for [romId]'s open conflict at [place], or null. */
    @Synchronized fun archived(romId: Long, place: String): Archived? =
        read().optJSONObject(ARCHIVED)?.optJSONArray(key(romId, place)).strings().takeIf { it.size == 2 }?.let { (first, latest) -> Archived(first, latest) }

    @Synchronized fun setArchived(romId: Long, place: String, now: Archived) = edit {
        it.put(ARCHIVED, (it.optJSONObject(ARCHIVED) ?: JSONObject()).put(key(romId, place), JSONArray(listOf(now.first, now.latest))))
    }

    @Synchronized fun stateMark(romId: Long): StateMark? =
        read().optJSONObject(STATES)?.optJSONObject(romId.toString())?.let { mark ->
            fun number(name: String) = mark.optLong(name).takeIf { it != 0L }
            StateMark(mark.optLong("server"), mark.optLong("local"), number("own"), number("id"), number("size"))
        }

    @Synchronized fun setStateMark(romId: Long, mark: StateMark?) = edit {
        val all = it.optJSONObject(STATES) ?: JSONObject()
        if (mark == null) all.remove(romId.toString())
        else all.put(romId.toString(), JSONObject().put("server", mark.serverUpdatedAt).put("local", mark.localModified).putOpt("own", mark.own).putOpt("id", mark.id).putOpt("size", mark.size))
        it.put(STATES, all)
    }

    /**
     * A resume state from before the save here, kept in RomM beside the game's own under a name of its
     * own: its id there, the time of the file that was sent, and the hash of the save here it's from
     * before (null in notes from before that was kept). Apart from [StateMark.own], by which every
     * later state would go beside RomM's.
     */
    data class Aside(val id: Long, val at: Long, val before: String? = null)

    @Synchronized fun stateAside(romId: Long, core: String): Aside? =
        read().optJSONObject(STATES_ASIDE)?.optJSONArray(key(romId, core))?.let { Aside(it.optLong(0), it.optLong(1), it.optString(2).ifEmpty { null }) }

    /** Null: the game is left with its save again, or took another state. The next one from before gets a file of its own. */
    @Synchronized fun setStateAside(romId: Long, core: String, aside: Aside?) = edit {
        val all = it.optJSONObject(STATES_ASIDE) ?: JSONObject()
        if (aside == null) all.remove(key(romId, core)) else all.put(key(romId, core), JSONArray(listOfNotNull(aside.id, aside.at, aside.before)))
        it.put(STATES_ASIDE, all)
    }

    /**
     * Whether [romId]'s resume state from [localAt] is, or was, the game's own in RomM, which comes
     * down again by itself. One never sent isn't, nor one kept beside it.
     */
    @Synchronized fun isGamesState(romId: Long, localAt: Long): Boolean = stateMark(romId)?.let { it.localModified == localAt && it.own == null } ?: false

    /**
     * A resume state and the game's save as they were left together: the state's time, and the save's
     * hash ([OTHER_SAVE]: the state is from before the save that came with it). [over]: the save that
     * was here when the next start found the state to be from before it.
     */
    data class ResumeNote(val stateAt: Long, val save: String, val over: String? = null)

    @Synchronized fun resumeNote(romId: Long, core: String): ResumeNote? =
        read().optJSONObject(RESUME_NOTES)?.optJSONArray(key(romId, core))?.let(::noteOf)

    @Synchronized fun setResumeNote(romId: Long, core: String, note: ResumeNote) = edit {
        it.put(RESUME_NOTES, (it.optJSONObject(RESUME_NOTES) ?: JSONObject()).put(key(romId, core), json(note)))
    }

    private fun noteOf(a: JSONArray) = ResumeNote(a.optLong(0), a.optString(1), a.optString(2).ifEmpty { null })

    private fun json(note: ResumeNote) = JSONArray(listOfNotNull(note.stateAt, note.save, note.over))

    /**
     * RomM's state, whose file has the time [at], is about to take the place of [romId]'s resume
     * state: what [setStateCame] notes once it has. Said before, so that no end of the process leaves
     * the state in place without its mark and its [note] (null: nothing to say of it).
     */
    @Synchronized fun setStateComing(romId: Long, core: String, at: Long, serverUpdatedAt: Long, note: ResumeNote?, id: Long? = null, size: Long? = null) = edit {
        val coming = coming(at, serverUpdatedAt, note, id, size)
        it.put(STATES_COMING, (it.optJSONObject(STATES_COMING) ?: JSONObject()).put(key(romId, core), coming))
    }

    /** Finishes what a stopped process left: a state said to come down came when [romId]'s resume state, from [localAt], is that one, and its mark and note are written. Otherwise it never did. */
    @Synchronized fun settleState(romId: Long, core: String, localAt: Long?) {
        if (read().optJSONObject(STATES_COMING)?.has(key(romId, core)) != true) return
        edit {
            val coming = it.getJSONObject(STATES_COMING).getJSONObject(key(romId, core))
            if (coming.getLong("at") == localAt) came(it, romId, core, localAt, coming)
            else it.getJSONObject(STATES_COMING).remove(key(romId, core))
        }
    }

    /** The state said to come down ([setStateComing]) is in place: its mark and its note, at once. */
    @Synchronized fun setStateCame(romId: Long, core: String, at: Long, serverUpdatedAt: Long, note: ResumeNote?, id: Long? = null, size: Long? = null) =
        edit { came(it, romId, core, at, coming(at, serverUpdatedAt, note, id, size)) }

    private fun coming(at: Long, serverUpdatedAt: Long, note: ResumeNote?, id: Long?, size: Long?) =
        JSONObject().put("at", at).put("server", serverUpdatedAt).putOpt("note", note?.let(::json)).putOpt("id", id).putOpt("size", size)

    private fun came(all: JSONObject, romId: Long, core: String, at: Long, coming: JSONObject) {
        all.optJSONObject(STATES_COMING)?.remove(key(romId, core))
        all.put(STATES, (all.optJSONObject(STATES) ?: JSONObject()).put(romId.toString(), JSONObject().put("server", coming.getLong("server")).put("local", at).putOpt("id", coming.opt("id")).putOpt("size", coming.opt("size"))))
        val note = coming.optJSONArray("note")
        val notes = all.optJSONObject(RESUME_NOTES) ?: JSONObject()
        // None: the one kept is of the state before.
        if (note == null) notes.remove(key(romId, core)) else notes.put(key(romId, core), note)
        all.put(RESUME_NOTES, notes)
    }

    /** Where the save hashed [hash] at [place] was copied aside as newer than the resume state, or null when it wasn't. */
    @Synchronized fun copiedAside(romId: Long, place: String, hash: String): String? =
        read().optJSONObject(COPIED_ASIDE)?.optJSONArray(key(romId, place))?.takeIf { it.optString(0) == hash }?.optString(1)

    @Synchronized fun setCopiedAside(romId: Long, place: String, hash: String, into: String) = edit {
        it.put(COPIED_ASIDE, (it.optJSONObject(COPIED_ASIDE) ?: JSONObject()).put(key(romId, place), JSONArray(listOf(hash, into))))
    }

    /** Drops all that was noted of test plays ([SyncScope.ledgerId]): they ended, and their saves with them. */
    @Synchronized fun forgetTests() {
        if (!file.isFile) return
        edit { all ->
            for (name in all.keys().asSequence().toList()) {
                all.optJSONObject(name)?.let { notes ->
                    notes.keys().asSequence().toList().filter { it.startsWith("-") || (name == OWNERS && notes.optLong(it) < 0) }.forEach(notes::remove)
                }
                // Ids, or an id with a place after it.
                all.optJSONArray(name)?.let { list -> all.put(name, JSONArray((0 until list.length()).map(list::get).filterNot { it.toString().startsWith("-") })) }
            }
        }
    }

    private fun read(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    // One writer at a time, whoever made this ledger: test mode's end has one of its own.
    private fun edit(change: (JSONObject) -> Unit) = synchronized(WRITING) {
        val all = read()
        change(all)
        all.put(VERSION, 2)
        // A full storage loses the note, never the sync that makes it.
        runCatching { WholeFile.write(file) { it.write(all.toString().toByteArray()) } }
            .onFailure { android.util.Log.w("SyncLedger", "A note of the sync couldn't be written", it) }
        Unit
    }

    private fun JSONArray?.longs(): Set<Long> = this?.let { a -> (0 until a.length()).map { a.optLong(it) }.filter { it != 0L }.toSet() } ?: emptySet()

    private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()

    companion object {
        const val FILE = "save-sync.json"
        private val WRITING = Any()
        private const val PENDING = "pending"
        private const val CONFLICTS = "conflicts"
        private const val STATES = "states"
        private const val ARCHIVED = "archived"
        private const val IN_STEP = "inStep"
        private const val STARTED_WITHOUT = "startedWithout"
        private const val STARTED_FROM = "startedFrom"
        private const val OWNERS = "owners"
        private const val LEFT_BY_ANOTHER = "leftByAnother"
        private const val CONFLICT_SAVES = "conflictSaves"
        private const val PLAYED_BY_ANOTHER = "playedByAnother"
        private const val PLAYED_FROM = "playedFrom"
        private const val SENT = "sent"
        private const val KEPT_SENT = 10
        private const val VERSION = "version"
        private const val RESUME_NOTES = "resumeNotes"
        private const val STATES_ASIDE = "statesAside"
        private const val STATES_COMING = "statesComing"
        private const val COPIED_ASIDE = "copiedAside"
        /** In place of a save's hash: none the state was left with. */
        const val OTHER_SAVE = ""
    }
}

/**
 * What to do with a game's resume state against RomM's copy. Never an older copy over a newer one:
 * a side that changed since the last sync ([mark]) goes to the other; both changed (or never synced
 * and both there) keeps both: the device's stays, and is uploaded beside RomM's under its own name.
 * What's played on from there goes to that one, until the device takes RomM's.
 */
object StateSync {
    /** How long a play's last writes may take, its save's and its resume state's: within it, they were left together. */
    const val LEAVING_MS = 10_000L

    /**
     * Whether the save here ([hash], written at [savedAt]) is another than the one the resume state
     * from [stateAt] was left with. By the [note] taken as the play ended; without one, or for another
     * state, by their times. One written as the game was left is its own, whatever the note has.
     * A state gone on from over the question is from before the save as well, as long as that save is
     * the one the question was about: only a play that loaded no state ([fromStart]) began with it.
     */
    fun anotherSave(note: SyncLedger.ResumeNote?, stateAt: Long, hash: String, savedAt: Long, fromStart: Boolean = false): Boolean = when {
        note?.over == hash -> note.stateAt == stateAt || !fromStart
        note == null || note.stateAt != stateAt -> savedAt > stateAt + LEAVING_MS
        note.save == SyncLedger.OTHER_SAVE -> true
        else -> note.save != hash && kotlin.math.abs(savedAt - stateAt) > LEAVING_MS
    }

    enum class Action { NOTHING, UPLOAD_NEW, UPLOAD_REPLACE, UPLOAD_OWN, DOWNLOAD, KEEP_BOTH }

    /**
     * Whether RomM's state, changed at [server], is still the one [mark] was made with. RomM's answer to
     * an upload has the time to the millisecond, its list to the second, cut or rounded: less than a
     * second apart is the same time, and then the [id] and the [size] say whether it was replaced.
     */
    private fun sameOnServer(mark: SyncLedger.StateMark, server: Long, id: Long?, size: Long?): Boolean =
        kotlin.math.abs(server - mark.serverUpdatedAt) < 1_000 && (mark.id == null || id == null || mark.id == id) && (mark.size == null || size == null || mark.size == size)

    /**
     * [local]: the device's state's modified time (null: none); [server]: RomM's updated time (null:
     * none), with that state's [id] and [size].
     */
    fun decide(local: Long?, server: Long?, mark: SyncLedger.StateMark?, sameSize: Boolean = false, id: Long? = null, size: Long? = null): Action = when {
        local == null && server == null -> Action.NOTHING
        server == null -> Action.UPLOAD_NEW
        local == null -> Action.DOWNLOAD
        // Never synced from here (or the record lost), both there and the same size: the same state
        // (RomM's states carry no hash; a gzip of other contents has the same size only by chance).
        mark == null && sameSize -> Action.NOTHING
        // Never synced from here, and both there: neither is known to be the other's later self.
        mark == null -> Action.KEEP_BOTH
        else -> {
            val localChanged = local != mark.localModified
            val serverChanged = !sameOnServer(mark, server, id, size)
            when {
                !localChanged && !serverChanged -> Action.NOTHING
                // RomM's is another device's, which this one's was never played on from: only its own is replaced.
                localChanged && !serverChanged -> if (mark.own != null) Action.UPLOAD_OWN else Action.UPLOAD_REPLACE
                !localChanged && serverChanged -> if (server > local) Action.DOWNLOAD else Action.NOTHING
                else -> Action.KEEP_BOTH
            }
        }
    }

    /** RomM's time (ISO-8601) in milliseconds; null when it doesn't read. */
    fun millis(iso: String?): Long? {
        val text = iso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // RomM writes an offset (+00:00); Android's Instant.parse takes only a Z, so the offset
        // form is read as such, and one with no zone as UTC.
        return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.LocalDateTime.parse(text).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    /** Whether RomM's save ([serverIso]) is older than the device's ([localModified]): then it mustn't replace it. */
    fun olderThanLocal(serverIso: String?, localModified: Long?): Boolean {
        val server = millis(serverIso) ?: return false
        return localModified != null && server < localModified
    }
}
