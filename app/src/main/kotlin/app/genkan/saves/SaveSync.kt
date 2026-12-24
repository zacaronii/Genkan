package app.genkan.saves

import android.content.Context
import android.os.Environment
import android.util.Log
import app.genkan.download.DownloadDao
import app.genkan.download.DownloadState
import app.genkan.library.GameEntity
import app.genkan.library.LibraryDao
import app.genkan.play.SessionTracker
import app.genkan.privileged.Privileged
import app.genkan.privileged.FileService
import app.genkan.privileged.IFileService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import app.genkan.romm.RomMApi
import app.genkan.romm.RomMClientSave
import app.genkan.romm.RomMDownloadedPayload
import app.genkan.romm.RomMNegotiatePayload
import app.genkan.core.NewerSave
import app.genkan.launch.BuiltInBoot
import app.genkan.launch.EmulatorCatalog
import app.genkan.launch.LaunchCommandBuilder
import app.genkan.romm.RomMSession
import app.genkan.romm.RomMSyncCompletePayload
import app.genkan.romm.RomMSyncOperation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import app.genkan.core.BuiltInPlayer
import app.genkan.core.CoreCatalog
import app.genkan.core.CoreDef
import app.genkan.core.CoreSaves
import app.genkan.core.GamePlayers
import app.genkan.core.PlayerSettings
import app.genkan.play.PlaySessionDao
import javax.inject.Inject
import javax.inject.Singleton

/** How a game's save stands after its last sync. */
sealed class SaveStatus {
    data class Synced(val at: Long, val what: String) : SaveStatus()
    /**
     * Both sides changed. The device's copy was kept and also uploaded as an archive. [why]: what
     * failed since, if the last sync did. [player]: whose save it is about, where the game's players
     * keep one each, and its [place] ([SaveSync.resolve]). [newer]: what speaks against keeping it,
     * once the player chose to: another player's save here is the newer one.
     */
    data class Conflict(val at: Long, val why: String? = null, val player: SavePlayer? = null, val place: String? = null, val newer: String? = null) : SaveStatus()
    data class Failed(val at: Long, val reason: String) : SaveStatus()
    /** Nothing went wrong, but this save can't sync as things are: [reason]. */
    data class NotSynced(val at: Long, val reason: String) : SaveStatus()
}

/** Whose a save on the device is: the built-in player's, or an emulator app's. [name] reads in a sentence: "the Dolphin app". */
data class SavePlayer(val name: String, val builtIn: Boolean)

/**
 * Keeps a game's save in step with RomM through its device-sync protocol: before the game starts
 * and after it ends, once each, never in a loop. Nothing on the device is ever lost: a save about
 * to be replaced is copied to Genkan/save-backups first, a conflict leaves the device's copy in
 * place (and archives it in RomM), and a delete from the server is ignored. The rules it keeps are
 * in docs/save-sync.md: change them there too.
 */
@Singleton
class SaveSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val session: RomMSession,
    private val downloads: DownloadDao,
    private val library: LibraryDao,
    private val sessions: SessionTracker,
    private val privileged: Privileged,
    private val saveFiles: SaveFileDao,
    private val player: PlayerSettings,
    private val testMode: app.genkan.play.TestMode,
    private val builtIn: BuiltInPlayer,
    private val plays: PlaySessionDao,
    private val players: GamePlayers,
) {
    private val storage = Environment.getExternalStorageDirectory().path
    /** What a watched emulator's save folders held when a game started: kept on disk, as the launcher may be ended under a heavy game. */
    private val snapshots = SnapshotStore(File(context.filesDir, SnapshotStore.FOLDER))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    /** Pushes each game's save when its play ends: once per session. */
    fun start() {
        if (started) return
        started = true
        // What a stopped process was sending.
        context.cacheDir.listFiles { file -> file.name.startsWith(SENDING) }?.forEach { it.delete() }
        scope.launch {
            sessions.ended.collect {
                // Learned at once, never behind another game's sync: the next start takes a new note.
                afterPlay(it.romId)
                scope.launch { sync(it.romId, atStart = false) }
            }
        }
        scope.launch { sessions.dropped.collect { notPlayed(it) } }
        // Copies a read or a replacement had out when Genkan was ended.
        File(storage, STAGING).listFiles { file -> STAGED.matches(file.name) }?.forEach { it.deleteRecursively() }
        // A save only partly in place when Genkan was ended goes back to what it was.
        scope.launch { lock.withLock { placements.pending().forEach { undoPlacement(it) } } }
        // A conflict waits for the player's choice across restarts: shown again on its details.
        scope.launch {
            ledger.conflicts().filterKeys { it > 0 }.keys.forEach { forgetPrivate(it) }
            ledger.conflicts().filterKeys { it > 0 }.keys.forEach { romId -> conflictOf(romId, SyncScope(test = false))?.let { report(romId, it) } }
            refreshCounts()
        }
        // Games whose sync failed (offline, RomM down): tried again now, and whenever a network comes up.
        scope.launch { retryPending() }
        runCatching {
            context.getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        scope.launch { retryPending() }
                    }
                },
            )
        }.onFailure { Log.w(TAG, "No network callback: $it") }
    }

    /** Syncs each game whose last sync failed. */
    suspend fun retryPending() {
        val waiting = ledger.pending()
        if (waiting.isNotEmpty()) Log.i(TAG, "Trying again: ${waiting.size} game(s)")
        // Never under a game being played (Wi-Fi back in the middle of it): its play's end syncs it.
        for (romId in waiting) if (!isOpen(romId)) sync(romId, atStart = false)
        refreshCounts()
    }

    /** Games being started: from just before their player reads the save until their play is recorded. */
    private val starting = mutableSetOf<Long>()
    /** Held while a save is put in place or back, to say a game starts, and to read a save outside [lock]: never two at once. */
    private val placing = Mutex()

    /** [romId] starts now: from here no save of RomM's is put under it, however late an answer comes. */
    suspend fun gameStarting(romId: Long) {
        placing.withLock { starting += romId }
    }

    /** [romId]'s play is recorded, or it didn't start. */
    suspend fun gameStarted(romId: Long) = withContext(NonCancellable) {
        placing.withLock { starting -= romId }
        Unit
    }

    /**
     * Whether [romId] may have its save in memory: starting, open in the built-in player (left with
     * Home too, as it goes on from there), or in the middle of a play. Its next save would be
     * written over whatever was put in place meanwhile.
     */
    private suspend fun isOpen(romId: Long): Boolean =
        romId in starting || builtIn.game.value?.romId == romId || plays.open()?.romId == romId

    /** RomM's save or state waits: the game is open, or its save changed just now. */
    private class StillOpen : Exception(WAITS)

    /** Runs [put], which replaces [romId]'s save or state, unless the game is open ([StillOpen]). */
    private suspend fun place(romId: Long, put: suspend () -> Unit) = placing.withLock {
        if (isOpen(romId)) throw StillOpen()
        // Once begun it runs to its end: a launch's time limit mustn't leave it half done.
        withContext(NonCancellable) { put() }
    }

    /** How a conflict's choice went. */
    enum class Settled { DONE, GAME_OPEN, ANOTHER_GAMES, NEWER_ELSEWHERE, NONE_HERE, FAILED }

    /** Numbers the folders saves are staged in. */
    private val stages = java.util.concurrent.atomic.AtomicInteger()
    private val ledger = SyncLedger(java.io.File(context.filesDir, SyncLedger.FILE))
    private val _counts = MutableStateFlow(SyncCounts(0, 0))
    /** Games waiting to sync again and conflicts waiting for a choice, for Settings' status. */
    val counts: StateFlow<SyncCounts> = _counts.asStateFlow()

    private fun refreshCounts() {
        _counts.value = SyncCounts(ledger.pending().size, ledger.conflicts().keys.count { it > 0 })
    }

    /**
     * How many downloaded games have a player that keeps its saves where they can't be synced
     * ([SaveStatus.NotSynced]). Counted only while someone looks (Settings), never as part of a
     * sync: again when a game comes or goes, or what plays one changes.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val unsynced: Flow<Int> = flow {
        emitAll(
            combine(
                downloads.all().map { all -> all.filter { it.state == DownloadState.INSTALLED }.map { it.romId to it.platformSlug }.toSet() }.distinctUntilChanged(),
                player.coreChoice.distinctUntilChanged(), player.enabled.distinctUntilChanged(), players.changes,
            ) { games, choice, _, _ -> games to choice }.mapLatest { (games, choice) ->
                // The choice is mirrored there by another reader of the same setting, maybe a moment later.
                withTimeoutOrNull(CHOICE_WAIT_MS) { while (CoreCatalog.choice != choice) delay(20) }
                games.count { (romId, platformSlug) -> neverSyncs(romId, platformSlug) }
            },
        )
    }.catch {
        Log.w(TAG, "The games that can't be synced couldn't be counted", it)
        emit(0)
    }.flowOn(Dispatchers.IO)

    /** Whether the player that runs [romId] keeps its save where Genkan can't sync it at all, as [ioOf] refuses it. */
    private suspend fun neverSyncs(romId: Long, platformSlug: String): Boolean {
        val app = WatchedEmulator.BY_PLATFORM[platformSlug]?.keepsPrivate == true
        val core = builtInFor(romId, platformSlug, rom = null) ?: return app
        // Only where its app would give another answer does it matter whether the core takes the file.
        if (core.batterySave != app) return !core.batterySave
        return if (builtInFor(romId, platformSlug, romOf(romId)) != null) !core.batterySave else app
    }

    /** [romId]'s conflict found at, in any of its players' folders, or null: both copies kept until the player chooses ([resolve]). */
    fun conflictAt(romId: Long): Long? = ledger.conflicts()[romId]

    /**
     * Settles [romId]'s conflict: [keepDevice] makes the device's save the slot's newest in RomM
     * (RomM's stays among the slot's older versions); otherwise RomM's newest replaces the device's,
     * which is first copied to Genkan/save-backups. Either way, nothing is lost. The device's save
     * is the one in conflict: its other player's, when that is where it was found ([disputed]), and
     * the one at [place] where the player was shown that one. Another player's save here that is newer
     * than the one the conflict began with would be replaced in its turn: nothing is sent then, and
     * the status says so ([SaveStatus.Conflict.newer]), until the player is [sure].
     */
    suspend fun resolve(romId: Long, keepDevice: Boolean, place: String? = null, sure: Boolean = false): Settled = withContext(Dispatchers.IO) {
        lock.withLock {
            val api = session.api() ?: return@withLock Settled.FAILED
            val deviceId = session.deviceId() ?: return@withLock Settled.FAILED
            val download = downloads.get(romId)?.takeIf { it.state == DownloadState.INSTALLED } ?: return@withLock Settled.FAILED
            val game = library.game(romId) ?: return@withLock Settled.FAILED
            val installed = File(download.path)
            val rom = if (installed.isDirectory) LaunchCommandBuilder.bootFileIn(installed) ?: return@withLock Settled.FAILED else installed
            val scope = SyncScope(test = testMode.active())
            if (mixed(romId)) return@withLock Settled.FAILED
            var about: SaveIo? = null
            try {
                val io = disputed(romId, game.platformSlug, rom, scope, place) ?: return@withLock Settled.FAILED
                about = io
                refuseShared(romId, io, scope)
                if (keepDevice && !sure && !scope.test) newerElsewhere(romId, game.platformSlug, rom, io)?.let { newer ->
                    conflictOf(romId, scope, at = io.place)?.let { report(romId, it.copy(newer = newer)) }
                    return@withLock Settled.NEWER_ELSEWHERE
                }
                val ok = if (keepDevice) {
                    val local = io.read()?.let { if (io.unreadable(it.upload)) null.also { _ -> it.discard() } else it } ?: return@withLock Settled.NONE_HERE
                    try {
                        val sent = upload(api, deviceId, romId, io, local, sessionId = null, slot = scope.slot, emulator = scope.emulator(io.emulator), overwrite = true)
                        if (sent != null) ledger.setInStep(scope.ledgerId(romId), io.place, SyncLedger.InStep(local.hash, sent))
                        sent != null
                    } finally {
                        local.discard()
                    }
                } else {
                    val save = api.getSaves(romId, scope.slot).body()?.maxByOrNull { it.updatedAt } ?: return@withLock Settled.FAILED
                    download(api, deviceId, romId, io, RomMSyncOperation("download", romId, save.fileName, "chosen", save.id, save.emulator, save.slot, serverContentHash = save.contentHash), sessionId = null, scope, expected = null, chosen = true)
                }
                if (ok) {
                    io.settled()
                    ledger.setConflict(scope.ledgerId(romId), io.place, null)
                    reportSynced(romId, scope, SaveStatus.Synced(System.currentTimeMillis(), if (keepDevice) "this device's kept" else "RomM's kept"))
                    refreshCounts()
                }
                if (ok) Settled.DONE else Settled.FAILED
            } catch (e: StillOpen) {
                Settled.GAME_OPEN
            } catch (e: Taken) {
                about?.let { ledger.setConflict(scope.ledgerId(romId), it.place, null) }
                reportNotSynced(romId, scope, e.message.orEmpty())
                refreshCounts()
                Settled.ANOTHER_GAMES
            } catch (e: Exception) {
                Log.w(TAG, "Settling rom $romId's conflict failed", e)
                reportFailed(romId, scope, e.message ?: e.javaClass.simpleName)
                Settled.FAILED
            }
        }
    }

    /** A test play's scratch battery save (TestSaves), for [real], the built-in player's own. */
    private fun scratchTarget(romId: Long, real: SaveTarget, rom: File, core: CoreDef): SaveTarget {
        // By the core's id, as the player makes it: its saves' name can be another (CoreDef.ownSaves).
        val paths = app.genkan.core.TestSaves.redirect(
            File(context.filesDir, app.genkan.core.TestSaves.FOLDER), core.id, app.genkan.core.GameFile.keyFor(romId, rom),
            app.genkan.core.TestSaves.Paths(real.path, File(real.path.parentFile, "saves"), File(context.filesDir, "states")),
        )
        return real.copy(path = paths.saveFile)
    }

    /**
     * Keeps [romId]'s resume state (the built-in player's, SaveStates.RESUME) in step with RomM's
     * states for the game, filed under genkan-<core> (genkan-test for a test play's scratch copy).
     */
    private suspend fun syncResume(api: RomMApi, romId: Long, platformSlug: String, rom: File, scope: SyncScope, atStart: Boolean, dryRun: Boolean = false) {
        val core = builtInFor(romId, platformSlug, rom) ?: return
        val key = app.genkan.core.GameFile.keyFor(romId, rom)
        val dir = if (scope.test) {
            app.genkan.core.TestSaves.redirect(
                File(context.filesDir, app.genkan.core.TestSaves.FOLDER), core.id, key,
                app.genkan.core.TestSaves.Paths(File(context.filesDir, "x"), File(context.filesDir, "x"), File(context.filesDir, "x")),
            ).statesDirectory
        } else {
            app.genkan.core.SaveStates.dirFor(File(context.filesDir, app.genkan.core.SaveStates.FOLDER), core.id, key)
        }
        val local = app.genkan.core.SaveStates(dir, core.id).file(app.genkan.core.SaveStates.RESUME)
        val emulator = scope.stateEmulator(core.id)
        val response = api.getStates(romId)
        if (response.code() == 401) session.onUnauthorized()
        val states = response.body() ?: error("states answered ${response.code()}")
        Log.i(TAG, "Rom $romId's states in RomM: " + states.joinToString { "${it.id} ${it.emulator}/${it.fileName} ${it.updatedAt}" })
        val server = states.filter { it.emulator == emulator && it.fileName == RESUME_NAME }.maxByOrNull { StateSync.millis(it.updatedAt) ?: 0 }
        val serverAt = server?.let { StateSync.millis(it.updatedAt) ?: error("RomM's state ${it.id} has a time that doesn't read: ${it.updatedAt}") }
        val localAt = local.takeIf { it.isFile }?.lastModified()
        ledger.settleState(scope.ledgerId(romId), core.id, localAt)
        val mark = ledger.stateMark(scope.ledgerId(romId))
        val action = StateSync.decide(localAt, serverAt, mark, sameSize = server != null && local.isFile && server.fileSizeBytes == local.length(), id = server?.id, size = server?.fileSizeBytes)
        Log.i(TAG, "Rom $romId's resume state (local ${localAt ?: "none"}, RomM ${serverAt ?: "none"}): $action")
        // A dry run says what it would do, and does nothing. RomM's comes down only before a start.
        if (dryRun || (action == StateSync.Action.DOWNLOAD && !atStart)) return
        val part = { name: String -> MultipartBody.Part.createFormData("stateFile", name, local.asRequestBody(OCTET)) }
        // Every call's answer is checked: a failed one fails the sync (tried again later) and
        // leaves the last synced times as they were.
        fun <T> checked(what: String, response: retrofit2.Response<T>): T {
            if (response.code() == 401) session.onUnauthorized()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                val detail = runCatching { response.errorBody()?.string()?.take(200) }.getOrNull().orEmpty()
                error("$what answered ${response.code()} $detail".trim())
            }
            Log.i(TAG, "$what: ${response.code()}")
            return body
        }
        fun stamp() = java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        // This device's own beside RomM's, after both were kept: the one it has, or where that's gone or none yet, a new one.
        suspend fun uploadOwn(): Long {
            mark?.own?.takeIf { id -> states.any { it.id == id } }?.let { return checked("This device's own resume state", api.updateState(it, part(RESUME_NAME))).id }
            return checked("Resume state kept beside RomM's", api.uploadState(romId, emulator, part("resume-${stamp()}.state.gz"))).id
        }
        // Sent as the game's it would count as newer than the save: another device would go on from it
        // unasked. It's kept beside RomM's, in one file until the game is left with its save again.
        val before = if (action == StateSync.Action.UPLOAD_NEW || action == StateSync.Action.UPLOAD_REPLACE) isFromBefore(romId, platformSlug) else null
        if (before != null) {
            val kept = ledger.stateAside(scope.ledgerId(romId), core.id)?.takeIf { kept -> states.any { it.id == kept.id } }
            if (kept?.at == localAt) return
            // From before another save: another line, which began where no sync saw the one before end.
            val aside = kept?.takeIf { it.before == null || it.before == before }
            val what = "Resume state from before the save, kept beside RomM's"
            val sent = if (aside != null) checked(what, api.updateState(aside.id, part(RESUME_NAME)))
            else checked(what, api.uploadState(romId, emulator, part("resume-before-save-${stamp()}.state.gz")))
            ledger.setStateAside(scope.ledgerId(romId), core.id, SyncLedger.Aside(sent.id, localAt!!, before))
            return
        }
        var own: Long? = null
        val synced: app.genkan.romm.RomMSaveState? = when (action) {
            StateSync.Action.NOTHING -> null
            StateSync.Action.UPLOAD_NEW -> checked("Resume state upload", api.uploadState(romId, emulator, part(RESUME_NAME)))
            StateSync.Action.UPLOAD_REPLACE -> checked("Resume state replace", api.updateState(server!!.id, part(RESUME_NAME)))
            StateSync.Action.DOWNLOAD -> {
                // Both sides send the save first, then the state: one older than RomM's save is from
                // before it, and any other goes with that save, which needn't be the one here (a conflict).
                // Asked first: a state that can't be told stays in RomM until the next start.
                val newest = if (scope.test) null else newestIn(api, romId, scope.slot)
                val saveAt = newest?.let { StateSync.millis(it.updatedAt) }
                val body = api.downloadState(server!!.id).body() ?: error("state ${server.id} answered no content")
                val incoming = File(dir.apply { mkdirs() }, "resume.state.gz.incoming")
                val kept = app.genkan.core.SaveStates(dir, core.id) { LaunchCommandBuilder.discsOf(rom) }
                try {
                    body.byteStream().use { input -> java.io.FileOutputStream(incoming).use { out -> input.copyTo(out); out.fd.sync() } }
                    // A page or another core's state answered in its place mustn't become where the game was left.
                    val problem = kept.problemWith(incoming)
                        ?: "it's cut short".takeIf { server.fileSizeBytes > 0 && server.fileSizeBytes != incoming.length() }
                    if (problem != null) error("RomM's resume state can't be used: $problem")
                    val at = incoming.lastModified()
                    val goesWith = if (saveAt != null && saveAt > serverAt!!) SyncLedger.OTHER_SAVE else newest?.contentHash?.takeIf { it.isNotEmpty() }
                    val note = goesWith?.let { SyncLedger.ResumeNote(at, it) }
                    place(romId) {
                        ledger.setStateComing(scope.ledgerId(romId), core.id, at, serverAt!!, note, server.id, server.fileSizeBytes)
                        // The device's isn't lost: it moves along the kept ones, as after a play.
                        kept.takeResume(incoming)
                        ledger.setStateCame(scope.ledgerId(romId), core.id, at, serverAt, note, server.id, server.fileSizeBytes)
                        ledger.setStateAside(scope.ledgerId(romId), core.id, null)
                    }
                } finally {
                    incoming.delete()
                }
                return
            }
            StateSync.Action.KEEP_BOTH -> {
                // Both changed: RomM's stays as it is, the device's keeps its place here and is
                // uploaded beside it under a name of its own.
                own = uploadOwn()
                server
            }
            StateSync.Action.UPLOAD_OWN -> {
                own = uploadOwn()
                server
            }
        }
        // Recorded after any step, and when the same state is found on both sides with none yet.
        if (action != StateSync.Action.NOTHING || (mark == null && serverAt != null && localAt != null)) {
            val nowServer = synced?.let { StateSync.millis(it.updatedAt) } ?: serverAt ?: 0
            // The time read before it was sent: one kept since then is still to go.
            ledger.setStateMark(scope.ledgerId(romId), SyncLedger.StateMark(nowServer, localAt ?: 0, own, (synced ?: server)?.id, (synced ?: server)?.fileSizeBytes))
            ledger.setStateAside(scope.ledgerId(romId), core.id, null)
        }
    }

    /** [core]'s resume state of [romId]: where the player left it. */
    private fun resumeOf(core: CoreDef, romId: Long, rom: File): Left? {
        val states = app.genkan.core.SaveStates(
            app.genkan.core.SaveStates.dirFor(File(context.filesDir, app.genkan.core.SaveStates.FOLDER), core.id, app.genkan.core.GameFile.keyFor(romId, rom)), core.id,
        )
        val at = states.savedAt(app.genkan.core.SaveStates.RESUME)
        ledger.settleState(romId, core.id, at)
        return at?.let { Left(it, states.resumeFromStart()) }
    }

    /** A resume state's time, and whether its play loaded no state before it. */
    private class Left(val at: Long, val fromStart: Boolean)

    /** Notes the save [romId]'s play left beside its resume state, so the next start can tell whether it's still that one. */
    private suspend fun noteResume(romId: Long, platformSlug: String) {
        if (testMode.active()) return
        val rom = romOf(romId) ?: return
        val core = builtInFor(romId, platformSlug, rom) ?: return
        val state = resumeOf(core, romId, rom) ?: return
        val stateAt = state.at
        val before = ledger.resumeNote(romId, core.id)
        if (before?.stateAt == stateAt) return
        val save = ioOf(romId, platformSlug, rom, SyncScope(test = false), core)?.read() ?: return
        // Gone on from over the question, and the game didn't save: still from before that save.
        if (before?.over == save.hash && !state.fromStart) ledger.setResumeNote(romId, core.id, before.copy(stateAt = stateAt))
        // Saved again after the state was kept (the play then ended in a crash): not left together.
        else if (save.updatedAt <= stateAt + StateSync.LEAVING_MS) ledger.setResumeNote(romId, core.id, SyncLedger.ResumeNote(stateAt, save.hash))
        save.discard()
    }

    /**
     * Whether the save [romId] is about to start with is another than the one its resume state was
     * left with: going on from the state would end in that save being replaced. Null when it's the
     * same, when there's no state, or when it can't be found out. The save is copied to
     * Genkan/save-backups here, before the game starts, the same save once. Once it's known to be
     * another one the answer is never null: [NewerSave.NOT_COPIED] when the copy fails or takes
     * longer than [limitMs].
     */
    suspend fun newerThanResume(romId: Long, platformSlug: String, limitMs: Long = COPY_ASIDE_MS): NewerSave? = withContext(Dispatchers.IO) {
        val another = try {
            anotherThanResume(romId, platformSlug)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Rom $romId's save couldn't be compared with the one it was left with", e)
            null
        } ?: return@withContext null
        Log.i(TAG, "Rom $romId's save is newer than where it was left")
        try {
            // Whatever state this play leaves by going on from that one is from before this save too, until the game saves.
            val note = ledger.resumeNote(romId, another.core)
            val save = note?.save?.takeIf { note.stateAt == another.stateAt || note.over == another.hash }
            ledger.setResumeNote(romId, another.core, SyncLedger.ResumeNote(another.stateAt, save ?: SyncLedger.OTHER_SAVE, over = another.hash))
            if (ledger.copiedAside(romId, another.io.place, another.hash)?.let { File(it).isDirectory } == true) return@withContext NewerSave.COPIED
            val copy = copyAside(another.io, limitMs)
            if (copy == null) {
                Log.w(TAG, "Rom $romId's newer save took too long to copy aside")
                return@withContext NewerSave.NOT_COPIED
            }
            ledger.setCopiedAside(romId, another.io.place, another.hash, copy.path)
            NewerSave.COPIED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Rom $romId's newer save couldn't be copied aside", e)
            NewerSave.NOT_COPIED
        }
    }

    /** The save at [io], another than the one the resume state of [core] from [stateAt] was left with. */
    private class AnotherSave(val io: SaveIo, val hash: String, val core: String, val stateAt: Long)

    /** [romId]'s save when it's another than the one its resume state was left with, else null. */
    private suspend fun anotherThanResume(romId: Long, platformSlug: String): AnotherSave? {
        if (testMode.active()) return null
        val rom = romOf(romId) ?: return null
        val core = builtInFor(romId, platformSlug, rom) ?: return null
        val state = resumeOf(core, romId, rom) ?: return null
        val io = ioOf(romId, platformSlug, rom, SyncScope(test = false), core) ?: return null
        val save = io.read() ?: return null
        save.discard()
        // RomM's save the state came with may have another hash here: in step, they're the same save.
        val note = ledger.resumeNote(romId, core.id)?.let { noted ->
            if (ledger.inStep(romId, io.place) == SyncLedger.InStep(save.hash, noted.save)) noted.copy(save = save.hash) else noted
        }
        return AnotherSave(io, save.hash, core.id, state.at).takeIf { StateSync.anotherSave(note, state.at, save.hash, save.updatedAt, state.fromStart) }
    }

    /** The hash of the save here when [romId]'s resume state is known to be from before it, else null. */
    private suspend fun isFromBefore(romId: Long, platformSlug: String): String? = try {
        anotherThanResume(romId, platformSlug)?.hash
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A save that can't be reached or synced doesn't keep the state from it.
        Log.i(TAG, "Rom $romId's save can't be compared with its resume state: ${e.message}")
        null
    }

    /**
     * [io]'s save copied aside, or null when that takes longer than [limitMs]. A file being copied
     * can't be interrupted, so the copy has a job of its own: left behind, it stops after that file
     * and takes away what it made.
     */
    private suspend fun copyAside(io: SaveIo, limitMs: Long): File? {
        // Set once: by the copy when it's whole, or by the wait when it's given up.
        val settled = AtomicBoolean()
        val copy = scope.async {
            val into = io.copyAside(stopped = settled::get)
            if (settled.compareAndSet(false, true)) into else null.also { into.deleteRecursively() }
        }
        val givenUp: Boolean
        try {
            withTimeoutOrNull(limitMs) { copy.join() }
        } finally {
            givenUp = settled.compareAndSet(false, true)
        }
        return if (givenUp && copy.isActive) null else copy.await()
    }

    /** The watched saves being put in place now: several files, which only together are a save. */
    private val placements = PlacementLog(File(context.filesDir, PlacementLog.FOLDER))

    /**
     * Puts back what [romId]'s save was before a replacement that was cut short, so a mix of two
     * saves is never played or sent. What is there now is copied aside first, as always.
     */
    private suspend fun undoPlacement(romId: Long) = placing.withLock { putBack(romId) }

    /** [undoPlacement] with [placing] held: no start in the middle of it. */
    private suspend fun putBack(romId: Long) {
        val cut = placements.get(romId) ?: return
        if (isOpen(romId)) return
        try {
            val files = (if (cut.privileged) privileged.files() else FileService()) ?: return
            val aside = backupDir(cut.emulator, "rom-$romId")
            // Asked of the folder: a copy that fails doesn't say whether there was a file.
            val there = (cut.kept + cut.added).filter { path ->
                files.list(File(cut.base, path).parent).any { it.substringBefore('\t') == path.substringAfterLast('/') }
            }
            // All of it before anything changes: after a play on the mix it's the only copy of what was saved.
            for (path in there) {
                if (files.copy("${cut.base}/$path", File(aside, path).path)) continue
                aside.deleteRecursively()
                error("couldn't copy $path aside")
            }
            for (path in cut.kept) check(files.copy(File(cut.backup, path).path, "${cut.base}/$path")) { "couldn't put $path back" }
            for (path in cut.added) if (path in there) check(files.deleteRecursively("${cut.base}/$path")) { "couldn't take $path away" }
            placements.done(romId)
            Log.w(TAG, "Rom $romId's save was only partly replaced: put back as it was")
        } catch (e: Exception) {
            Log.w(TAG, "Rom $romId's partly replaced save couldn't be put back; tried again later", e)
        }
    }

    /** Whether [romId]'s save is two mixed, as it still couldn't be put back: not one to send, nor to compare with RomM's. It says so. */
    private suspend fun mixed(romId: Long): Boolean {
        if (romId in placements.pending()) undoPlacement(romId)
        if (romId !in placements.pending()) return false
        ledger.markPending(romId, waiting = true)
        reportFailed(romId, SyncScope(test = false), "the save was only partly replaced and couldn't be put back yet; will try again")
        refreshCounts()
        return true
    }

    private val locator = SaveLocator()
    private val lock = Mutex()
    private val _status = MutableStateFlow<Map<Long, SaveStatus>>(emptyMap())
    /** The last sync of each game this run, for the details screen. */
    val status: StateFlow<Map<Long, SaveStatus>> = _status.asStateFlow()

    /**
     * Syncs [romId]'s save; false when there is nothing to sync (no RomM, no save support). Only
     * [atStart], the launch's own sync just before its game starts, may put RomM's save in place: at
     * any other time the game may be running with its own in memory.
     */
    suspend fun sync(romId: Long, atStart: Boolean, dryRun: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        if (lock.withLock { mixed(romId) }) return@withContext true
        // A device round's test play keeps its saves in scratch (TestSaves): while test mode is on,
        // only those scratch copies sync, filed as genkan-test, never the real save or slot.
        val scope = SyncScope(test = testMode.active())
        // The list of games to try again is the real ones': not a test play's, and a dry run does nothing.
        fun waits(again: Boolean) {
            if (!scope.test && !dryRun) ledger.markPending(romId, waiting = again)
        }
        lock.withLock {
            val api = session.api() ?: return@withLock false
            val deviceId = session.deviceId() ?: return@withLock false
            val download = downloads.get(romId)?.takeIf { it.state == DownloadState.INSTALLED } ?: return@withLock false
            val game = library.game(romId) ?: return@withLock false
            val installed = File(download.path)
            // The file the game boots from, which the player names its save after.
            val rom = if (installed.isDirectory) LaunchCommandBuilder.bootFileIn(installed) ?: return@withLock false else installed
            var about: SaveIo? = null
            try {
                // A save that can't be synced at all doesn't keep the resume state from it.
                var held: Exception? = null
                try {
                    val io = ioFor(romId, game.platformSlug, rom, scope)
                    about = io
                    if (io == null) {
                        if (scope.test) Log.i(TAG, "Test mode is on: rom $romId plays outside the built-in player, nothing synced")
                        return@withLock false
                    }
                    refuseShared(romId, io, scope)
                    run(api, deviceId, romId, io, dryRun, scope, atStart)
                } catch (e: Taken) {
                    held = e
                } catch (e: Unreachable) {
                    held = e
                }
                if (builtInFor(romId, game.platformSlug, rom)?.let { CoreSaves.ownTarget(game.platformSlug, it, rom, File(storage)) } != null) syncResume(api, romId, game.platformSlug, rom, scope, atStart, dryRun)
                held?.let { throw it }
                waits(false)
                refreshCounts()
            } catch (e: Taken) {
                // No conflict to choose in, and trying again won't help: it says whose file it is.
                about?.let { ledger.setConflict(scope.ledgerId(romId), it.place, null) }
                waits(false)
                reportNotSynced(romId, scope, e.message.orEmpty())
                refreshCounts()
            } catch (e: StillOpen) {
                // The next start's own sync brings it down.
                Log.i(TAG, "Rom $romId is open: RomM's save waits")
                waits(false)
                reportSynced(romId, scope, SaveStatus.Synced(System.currentTimeMillis(), e.message.orEmpty()))
                refreshCounts()
            } catch (e: Unreachable) {
                if (e is NotSynced) {
                    waits(false)
                    reportNotSynced(romId, scope, e.message.orEmpty())
                } else {
                    reportFailed(romId, scope, e.message.orEmpty())
                }
                refreshCounts()
            } catch (e: Exception) {
                Log.w(TAG, "Save sync of rom $romId failed; tried again when the network is back", e)
                // Tried again later: at the next start, and when the network comes back.
                waits(true)
                reportFailed(romId, scope, (e.message ?: e.javaClass.simpleName) + "; will try again")
                refreshCounts()
            }
            true
        }
    }

    /**
     * The one place a game's save is found, for a sync and for settling its conflict alike: the
     * built-in player's own, a watched emulator's shared folders, or a save Genkan can locate. Null
     * when there's none to sync; in test mode only the built-in player's scratch copy counts.
     */
    private suspend fun ioFor(romId: Long, platformSlug: String, rom: File, scope: SyncScope): SaveIo? =
        ioOf(romId, platformSlug, rom, scope, builtInFor(romId, platformSlug, rom))

    /**
     * The save [romId]'s conflict is about: that of the player that runs it, or where that one has
     * none, its other player's that has; only the one at [place], where that is given. With no
     * conflict kept, the save of the player that runs it.
     */
    private suspend fun disputed(romId: Long, platformSlug: String, rom: File, scope: SyncScope, place: String?): SaveIo? {
        val runs = builtInFor(romId, platformSlug, rom)
        if (scope.ledgerId(romId) !in ledger.conflicts()) return ioOf(romId, platformSlug, rom, scope, runs)
        var away: Unreachable? = null
        for (core in playersOf(platformSlug, runs)) {
            if (place != null && !scope.test && placeOf(platformSlug, rom, core) != place) continue
            val io = try {
                ioOf(romId, platformSlug, rom, scope, core)
            } catch (e: Unreachable) {
                away = e
                null
            }
            if (io != null && ledger.conflict(scope.ledgerId(romId), io.place) != null) return io
        }
        away?.let { throw it }
        return null
    }

    /** What can run a game of [platformSlug], first what does ([runs]): the built-in player's cores, and null, its console's app. */
    private fun playersOf(platformSlug: String, runs: CoreDef?): List<CoreDef?> = (listOf(runs) + CoreCatalog.coresFor(platformSlug) + null).distinct()

    /** Where [rom]'s save is when [core] runs it ([SaveIo.place]), whether it can be reached or not; null when it can't be told. */
    private fun placeOf(platformSlug: String, rom: File, core: CoreDef?): String? =
        core?.let { CoreSaves.ownTarget(platformSlug, it, rom, File(storage)) }?.path?.path
            ?: watchedOf(core, platformSlug)?.let { if (it.keepsPrivate) return null else filesDir(it) }
            ?: locator.locate(platformSlug, rom)?.path?.path

    /** The places [rom]'s save can be in, first that of the player that runs it, and whose each is: nobody's in particular where there's one. */
    private fun placesOf(platformSlug: String, rom: File, runs: CoreDef?): List<Triple<String, CoreDef?, SavePlayer?>> {
        val places = playersOf(platformSlug, runs).mapNotNull { core -> placeOf(platformSlug, rom, core)?.let { it to core } }.distinctBy { it.first }
        return places.map { (place, core) -> Triple(place, core, if (places.size < 2) null else playerNamed(platformSlug, rom, core)) }
    }

    /**
     * Drops [romId]'s conflict about a save its app keeps private ([WatchedEmulator.keepsPrivate]),
     * from before such saves were left alone: there's nothing to settle it with.
     */
    private suspend fun forgetPrivate(romId: Long) {
        val watched = library.game(romId)?.let { WatchedEmulator.BY_PLATFORM[it.platformSlug] }?.takeIf { it.keepsPrivate } ?: return
        ledger.forgetConflict(romId, filesDir(watched))
    }

    private fun playerNamed(platformSlug: String, rom: File, core: CoreDef?): SavePlayer {
        if (core != null) return SavePlayer("the built-in player", builtIn = true)
        val id = WatchedEmulator.BY_PLATFORM[platformSlug]?.emulator ?: locator.locate(platformSlug, rom)?.emulator
        return SavePlayer("the ${EmulatorCatalog.emulators.firstOrNull { it.id == id }?.displayName ?: "emulator"} app", builtIn = false)
    }

    /**
     * [romId]'s open conflict as the details show it, or null: that of the player that runs it, or
     * where that one has none, its other player's; only the one [at] a place, where that is given.
     */
    private suspend fun conflictOf(romId: Long, scope: SyncScope, why: String? = null, at: String? = null): SaveStatus.Conflict? {
        val first = ledger.conflicts()[scope.ledgerId(romId)] ?: return null
        val platformSlug = library.game(romId)?.platformSlug
        val rom = romOf(romId)
        if (!scope.test && platformSlug != null && rom != null) {
            for ((place, _, player) in placesOf(platformSlug, rom, builtInFor(romId, platformSlug, rom))) {
                if (at != null && place != at) continue
                ledger.conflict(romId, place)?.let { return SaveStatus.Conflict(it, why, player, place) }
            }
        }
        return SaveStatus.Conflict(first, why)
    }

    /**
     * What speaks against making the save in conflict at [io] RomM's newest, or null: another
     * player's save of the game here, written since the one the conflict began with, or one that has
     * synced but can't be looked at now. At that player's next start this one would go over it.
     */
    private suspend fun newerElsewhere(romId: Long, platformSlug: String, rom: File, io: SaveIo): String? {
        // Put away before the other one is read: both are made ready under the same name.
        val mine = io.read()?.also { it.discard() } ?: return null
        val began = ledger.conflictSaveAt(romId, io.place) ?: minOf(mine.updatedAt, ledger.conflict(romId, io.place) ?: Long.MAX_VALUE)
        for ((place, core, player) in placesOf(platformSlug, rom, builtInFor(romId, platformSlug, rom))) {
            if (place == io.place) continue
            val whose = player?.name ?: continue
            try {
                val other = ioOf(romId, platformSlug, rom, SyncScope(test = false), core)?.read() ?: continue
                other.discard()
                if (other.hash != mine.hash && other.updatedAt > began) return "$whose's save here is newer"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: NotSynced) {
                continue
            } catch (e: Exception) {
                Log.i(TAG, "Rom $romId's save of $whose can't be looked at: ${e.message}")
                if (ledger.inStep(romId, place) != null || ledger.conflict(romId, place) != null) return "$whose's save can't be looked at now and may be newer"
            }
        }
        return null
    }

    /** Where [romId]'s save is when [core] runs it, or null: its console's app. */
    private suspend fun ioOf(romId: Long, platformSlug: String, rom: File, scope: SyncScope, core: CoreDef?): SaveIo? {
        val own = core?.let { CoreSaves.ownTarget(platformSlug, it, rom, File(storage)) }
        if (own != null && !core.batterySave) throw NotSynced("the built-in player keeps this console's saves where Genkan can't sync them yet")
        if (own != null) return DirectIo(if (scope.test) scratchTarget(romId, own, rom, core) else own)
        if (scope.test) return null
        val watched = watchedOf(core, platformSlug) ?: return locator.locate(platformSlug, rom)?.let(::DirectIo)
        if (watched.keepsPrivate) throw NotSynced("${playerNamed(platformSlug, rom, core).name} keeps its saves where other apps can't read them; the built-in player's are synced")
        val files = filesFor(watched) ?: throw Unreachable("Shizuku isn't running, so ${watched.emulator} saves can't be reached")
        return WatchedIo(romId, watched, files, saveFiles.paths(romId, watched.emulator), rom.nameWithoutExtension)
    }

    /** A save that can't be reached until the player does something (Shizuku): trying again won't help. */
    private open class Unreachable(message: String) : Exception(message)

    /** A save Genkan has no way to sync yet. */
    private class NotSynced(message: String) : Unreachable(message)

    /**
     * The other game whose save file [io]'s is: two games with the same file name have one between
     * them, where it's one file a game ([SaveIo.ownFile]). Only while that game is on the device and
     * its player keeps its save there.
     */
    private suspend fun sharedWith(romId: Long, io: SaveIo): GameEntity? {
        if (!io.ownFile) return null
        val other = ledger.owner(io.place)?.takeIf { it > 0 && it != romId }?.let { library.game(it) } ?: return null
        val rom = romOf(other.id)?.takeIf { it.exists() } ?: return null
        return other.takeIf { placeOf(it.platformSlug, rom, builtInFor(it.id, it.platformSlug, rom)) == io.place }
    }

    /** Throws [Taken] when [io]'s file is another game's; it's [romId]'s own from here on otherwise. */
    private suspend fun refuseShared(romId: Long, io: SaveIo, scope: SyncScope) {
        if (scope.test || !io.ownFile) return
        sharedWith(romId, io)?.let { throw Taken("its file has the same name as ${it.name}'s, so the two share one save, which syncs as ${it.name}'s") }
        takeOver(romId, io)
    }

    /**
     * [io]'s file is [romId]'s from here on. It was another game's until now: what it holds is that
     * one's save, not this game's, unless this game was last in step with that very save.
     */
    private fun takeOver(romId: Long, io: SaveIo) {
        val before = ledger.owner(io.place)
        if (before == romId) return
        val left = if (before == null) null else io.read()?.also { it.discard() }?.hash
        ledger.setOwner(io.place, romId, left.takeIf { it != ledger.inStep(romId, io.place)?.mine })
    }

    /** Notes when the save at [io] ([hash]) is the one another game was last in step with there: it isn't [romId]'s, from before the file had an owner. */
    private fun noteAnothers(romId: Long, io: SaveIo, hash: String) {
        if (io.ownFile && ledger.inStep(romId, io.place)?.mine != hash && ledger.inStepAsAnothers(romId, io.place, hash)) ledger.setPlayedByAnother(romId, io.place)
    }

    /** Held while the note of what the save folders held is taken or read: never as long as a sync. */
    private val noting = Mutex()
    /** The games noted by this process and not learned from yet. */
    private val noted = mutableSetOf<Long>()

    /** A play of [romId] ended: what it changed is claimed as its save, whether RomM answers or not. */
    private suspend fun afterPlay(romId: Long) = noting.withLock {
        runCatching { library.game(romId)?.let { learn(romId, it.platformSlug) } }
            .onFailure { Log.w(TAG, "What rom $romId's play changed couldn't be read", it) }
        // After learning: the files it made are its save too.
        runCatching { library.game(romId)?.let { placing.withLock { noteResume(romId, it.platformSlug) } } }
            .onFailure { Log.w(TAG, "The save rom $romId was left with couldn't be noted", it) }
        noted -= romId
    }

    /**
     * [romId] was about to start and no play came of it (the launch failed, or the game closed
     * straight away): what changes in the save folders from here on is not its doing.
     */
    suspend fun notPlayed(romId: Long) = withContext(Dispatchers.IO) {
        if (testMode.active()) return@withContext
        noting.withLock {
            snapshots.forget(romId)
            noted -= romId
        }
    }

    /**
     * Notes what a watched emulator's save folders hold before [romId] starts, so the files its
     * session creates or changes can be claimed as that game's save afterwards. Needs no RomM:
     * taken before the sync and never within its time limit. A play just ended, not yet told of, is
     * learned from first; a note left by another run of Genkan is replaced, not learned from, as
     * other games may have been played since.
     */
    suspend fun beforeLaunch(romId: Long, platformSlug: String) = withContext(Dispatchers.IO) {
        if (testMode.active()) return@withContext
        noting.withLock {
            if (romId in noted) learn(romId, platformSlug)
            noted -= romId
            snapshots.forget(romId)
            val watched = watchedFor(romId, platformSlug)
            val files = watched?.let { filesFor(it) }
            if (watched != null && files != null) {
                snapshots.put(romId, SnapshotStore.Snapshot(filesDir(watched), snapshot(watched, files)))
                noted += romId
            }
            runCatching {
                placing.withLock {
                    // What it starts from is the save put back, not the mix.
                    if (romId in placements.pending()) putBack(romId)
                    noteStart(romId, platformSlug)
                }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                Log.w(TAG, "What rom $romId starts from couldn't be read", it)
            }
        }
    }

    /**
     * Notes what [romId] starts from, in the folder of the player that runs it: no save of its (its
     * other player may have it), so that what the play makes is a new save and not that one played
     * on; or which save, and where it was never known to be in step, from when.
     */
    private suspend fun noteStart(romId: Long, platformSlug: String) {
        val rom = romOf(romId) ?: return
        val io = ioFor(romId, platformSlug, rom, SyncScope(test = false)) ?: return
        // What it saves goes into the other game's file: that one's is in question from here on.
        sharedWith(romId, io)?.let { return ledger.setPlayedByAnother(it.id, io.place) }
        if (io.ownFile) takeOver(romId, io)
        if (!io.present()) return ledger.setStartedWithout(romId, io.place)
        val local = io.read() ?: return
        // The player can't read it, so it begins from nothing.
        if (io.unreadable(local.upload)) return ledger.setStartedWithout(romId, io.place).also { local.discard() }
        noteAnothers(romId, io, local.hash)
        ledger.setPlayedFrom(romId, io.place, local.hash)
        if (ledger.inStep(romId, io.place) == null && ledger.startedFrom(romId, io.place) == null) {
            ledger.setStartedFrom(romId, io.place, SyncLedger.StartedFrom(local.hash, local.updatedAt))
        }
        local.discard()
    }

    /**
     * The built-in player's core that runs [romId], by its own choice or else its console's, as the
     * launcher decides; null when its app does, as for a file ([rom]) the core can't play.
     */
    private suspend fun builtInFor(romId: Long, platformSlug: String, rom: File?): CoreDef? =
        CoreCatalog.forGame(platformSlug, players.choice(romId))
            ?.takeIf { player.isEnabled() && (rom == null || BuiltInBoot.fileFor(it, rom) != null) }

    /** The file [romId] boots from, or null when it isn't on the device. */
    private suspend fun romOf(romId: Long): File? {
        val installed = downloads.get(romId)?.takeIf { it.state == DownloadState.INSTALLED }?.let { File(it.path) } ?: return null
        return if (installed.isDirectory) LaunchCommandBuilder.bootFileIn(installed) else installed
    }

    /**
     * The shared save folders of the player that runs [romId], a game of [platformSlug]: the built-in
     * player's own when it keeps them in a folder of its own, none when it keeps one file per game,
     * else the emulator app's (which the built-in PPSSPP shares), unless that keeps them private.
     */
    private suspend fun watchedFor(romId: Long, platformSlug: String): WatchedEmulator? =
        watchedOf(builtInFor(romId, platformSlug, romOf(romId)), platformSlug)?.takeUnless { it.keepsPrivate }

    /** The shared save folders of [core], or of [platformSlug]'s app without one, reachable or not. */
    private fun watchedOf(core: CoreDef?, platformSlug: String): WatchedEmulator? {
        if (core != null) {
            WatchedEmulator.BUILT_IN[platformSlug]?.let { return it }
            if (core.sharedSaves.isEmpty()) return null
        }
        return WatchedEmulator.BY_PLATFORM[platformSlug]
    }

    private fun snapshot(watched: WatchedEmulator, files: IFileService): Map<String, SaveSnapshot.Entry> =
        watched.folders.flatMap { folder ->
            SaveSnapshot.parse(files.list("${filesDir(watched)}/$folder")).values
                .filterNot { it.path.endsWith(WholeFile.PART) }.map { it.copy(path = "$folder/${it.path}") }
        }.associateBy { it.path }

    private suspend fun learn(romId: Long, platformSlug: String) {
        val before = snapshots.get(romId) ?: return
        val watched = watchedFor(romId, platformSlug)
        val files = if (watched == null) null else filesFor(watched) ?: return
        snapshots.forget(romId)
        if (watched == null || files == null) return
        // Another folder than the one noted (its player was changed meanwhile): nothing can be told
        // from it, unless the emulator had no save folder at all until this play.
        val now = filesDir(watched)
        if (before.base != now && (before.entries.isNotEmpty() || before.base !in watched.bases.map { if (it.isEmpty()) storage else "$storage/$it" })) return
        // The emulator's own files change too (Dolphin's SRAM.raw as it exits): never a game's save.
        val after = snapshot(watched, files)
        val whole = watched.wholeSaves(SaveSnapshot.changed(before.entries, after).filter(watched::isSave), after.keys)
        // A save folder with a file of another game's in it is that game's: what's left of it is no save.
        val others = whole.filter { otherOwner(romId, watched.emulator, it, before.entries.keys) != null }
        val taken = others.mapNotNull(watched::saveFolder).toSet()
        val changed = whole.filter { it !in others && watched.saveFolder(it) !in taken }
        if (others.isNotEmpty()) Log.i(TAG, "Rom $romId's session changed another game's ${others.joinToString()}: not claimed")
        if (changed.isEmpty()) return
        Log.i(TAG, "Rom $romId's session changed ${changed.joinToString()}")
        claim(romId, watched.emulator, changed, before.entries.keys)
    }

    /**
     * The game other than [romId] that [path] belongs to: only of a file that is [there], as a file
     * gone is nobody's, and only a game still in the library.
     */
    private suspend fun otherOwner(romId: Long, emulator: String, path: String, there: Set<String>): GameEntity? =
        if (path !in there) null else saveFiles.owner(emulator, path)?.takeIf { it != romId }?.let { library.game(it) }

    /** Makes [paths] [romId]'s, but for those that are another game's ([otherOwner]). */
    private suspend fun claim(romId: Long, emulator: String, paths: List<String>, there: Set<String>) {
        for (path in paths) {
            val owner = saveFiles.owner(emulator, path) ?: continue
            if (owner != romId && otherOwner(romId, emulator, path, there) == null) saveFiles.forget(owner, emulator, listOf(path))
        }
        saveFiles.claim(paths.map { SaveFileEntity(emulator, it, romId) })
    }

    private fun filesDir(watched: WatchedEmulator) = watched.base(storage) { File(it).exists() }

    /** Shizuku's helper for another app's Android/data; the same file work in-process otherwise. */
    private suspend fun filesFor(watched: WatchedEmulator): IFileService? =
        if (watched.privileged) privileged.files() else FileService()

    /**
     * Fetches [romId]'s newest Genkan save from RomM into [into], next to rather than over the
     * save the emulator uses: for looking at, or restoring by hand. The hash is checked.
     */
    suspend fun downloadCopy(romId: Long, into: File): Boolean = withContext(Dispatchers.IO) {
        val api = session.api() ?: return@withContext false
        val save = api.getSaves(romId, SLOT).body()?.maxByOrNull { it.updatedAt } ?: return@withContext false
        val response = api.downloadSave(save.id, deviceId = null, sessionId = null)
        val body = response.body() ?: return@withContext false
        val incoming = File(context.cacheDir, "save-${save.id}.part")
        try {
            body.byteStream().use { input -> incoming.outputStream().use { input.copyTo(it) } }
            val hash = SaveHash.ofUpload(incoming)
            Log.i(TAG, "Save ${save.id} of rom $romId: hash $hash, RomM says ${save.contentHash}")
            if (!save.contentHash.isNullOrEmpty() && hash != save.contentHash) return@withContext false
            if (save.fileName.endsWith(".zip")) unzipInto(incoming, into) else incoming.copyTo(File(into.apply { mkdirs() }, save.fileName), overwrite = true)
            true
        } finally {
            incoming.delete()
        }
    }

    private suspend fun run(api: RomMApi, deviceId: String, romId: Long, io: SaveIo, dryRun: Boolean, scope: SyncScope, atStart: Boolean) {
        val here = io.read()
        // Not a save of this player's: nothing to send, and RomM's may take its place (it's copied aside first).
        val local = here?.takeUnless { io.unreadable(it.upload) }
        val emulator = scope.emulator(io.emulator)
        val response = api.negotiateSync(
            RomMNegotiatePayload(
                deviceId = deviceId,
                saves = listOfNotNull(local?.let {
                    RomMClientSave(romId, io.name, Instant.ofEpochMilli(it.updatedAt).toString(), it.size, it.hash, emulator, scope.slot)
                }),
                romIds = listOf(romId),
            ),
        )
        if (response.code() == 401) session.onUnauthorized()
        val negotiated = response.body() ?: error("negotiate answered ${response.code()}")
        // Only this game's slot; anything else in the answer belongs to other devices' flows.
        val ops = negotiated.operations.filter { it.romId == romId && (it.slot == scope.slot || it.slot == null && it.action == "upload") }
        Log.i(TAG, "Rom $romId (${io.name}, local ${local?.hash ?: "none"}): ${ops.joinToString { "${it.action} (${it.reason})" }.ifEmpty { "nothing to do" }}")
        if (dryRun) {
            here?.discard()
            api.completeSync(negotiated.sessionId, RomMSyncCompletePayload(0, 0))
            return
        }
        var done = 0
        var failed = 0
        var waits: StillOpen? = null
        var notSynced: NotSynced? = null
        var status: SaveStatus = SaveStatus.Synced(System.currentTimeMillis(), "up to date")
        // A conflict waits for the player's choice: until then neither side replaces the other,
        // whatever the times say. Settled by itself only when both hold the same save.
        val ledgerId = scope.ledgerId(romId)
        if (local != null) {
            noteAnothers(ledgerId, io, local.hash)
            // "Nothing to do" may come with no hash: the slot's newest has it.
            val theirs = ops.firstNotNullOfOrNull { it.serverContentHash }
                ?: if (ledger.conflict(ledgerId, io.place) != null) newestIn(api, romId, scope.slot)?.contentHash else null
            if (theirs == local.hash) {
                ledger.setInStep(ledgerId, io.place, SyncLedger.InStep(local.hash, local.hash))
                ledger.setConflict(ledgerId, io.place, null)
            }
        }
        // RomM took a save of this place's without its answer arriving: they were in step at that one.
        ops.firstNotNullOfOrNull { it.serverContentHash }?.let { theirs ->
            if (local != null && theirs != local.hash && ledger.sent(ledgerId, io.place, theirs) &&
                !ledger.startedWithout(ledgerId, io.place) && !ledger.playedByAnother(ledgerId, io.place)
            ) ledger.setInStep(ledgerId, io.place, SyncLedger.InStep(theirs, theirs))
        }
        val conflictAt = ledger.conflict(ledgerId, io.place)
        if (conflictAt != null) status = SaveStatus.Conflict(conflictAt)
        val unsettled = local != null && conflictAt != null
        // Keep both: RomM keeps its save, the device keeps its own ([mine]), which is also archived
        // in RomM as a slotless save: the one the conflict began with, and the latest since, if it
        // was played on; the player chooses (resolve).
        suspend fun keepBoth(mine: LocalSave?): Boolean {
            status = SaveStatus.Conflict(System.currentTimeMillis())
            if (ledger.conflict(ledgerId, io.place) == null) ledger.setConflict(ledgerId, io.place, System.currentTimeMillis(), mine?.updatedAt)
            val before = ledger.archived(ledgerId, io.place)
            if (mine == null || before?.latest == mine.hash) return true
            val name = archiveName(io.name, ledger.conflict(ledgerId, io.place) ?: System.currentTimeMillis(), before?.first ?: mine.hash, latest = before != null)
            return (upload(api, deviceId, romId, io, mine, negotiated.sessionId, slot = null, emulator = emulator, overwrite = true.takeIf { before != null }, name = name) != null)
                .also { if (it) ledger.setArchived(ledgerId, io.place, SyncLedger.Archived(before?.first ?: mine.hash, mine.hash)) }
        }
        // A question only when there's one: RomM's may differ in the emulator's own files alone.
        suspend fun ask(mine: LocalSave, op: RomMSyncOperation, why: String): Boolean {
            if (ledger.conflict(ledgerId, io.place) == null && sameButOwnFiles(api, io, mine.hash, op)) {
                ledger.setInStep(ledgerId, io.place, SyncLedger.InStep(mine.hash, op.serverContentHash.orEmpty()))
                return true
            }
            Log.i(TAG, "Rom $romId: $why; kept both")
            return keepBoth(mine)
        }
        for (op in ops) {
            val theirs = op.serverContentHash
            val inStep = ledger.inStep(ledgerId, io.place)
            // A play made it, from the save both had, and RomM's is still that one: it goes up, whatever
            // RomM makes of it, going by a wrong clock or not told that its save had come down.
            val playedOn = local != null && inStep != null && inStep.romm == theirs && inStep.mine != local.hash &&
                ledger.playedFrom(ledgerId, io.place) == inStep.mine
            suspend fun send(mine: LocalSave): String? {
                suspend fun up() = upload(api, deviceId, romId, io, mine, negotiated.sessionId, scope.slot, emulator)
                return try {
                    up()
                } catch (e: Newer) {
                    if (!playedOn || op.saveId == null || theirs == null) throw e
                    val told = api.confirmSaveDownloaded(op.saveId, RomMDownloadedPayload(deviceId, theirs))
                    if (told.isSuccessful) up() else null
                }
            }
            val ok = when {
                // A server-side delete never removes a save from the device.
                op.action !in setOf("upload", "download", "conflict", "no_op") -> true
                op.action == "no_op" && (local == null || theirs == null || theirs == local.hash) -> true
                local != null && unsettled -> keepBoth(local)
                // Neither side changed since they were in step: they differ in what is no save.
                local != null && theirs != null && inStep == SyncLedger.InStep(local.hash, theirs) -> true
                // Another game's, left in the file they share: this one has saved nothing there yet.
                op.saveId == null && local != null && ledger.leftByAnother(ledgerId, io.place) == local.hash -> {
                    notSynced = NotSynced("its save file still holds the save of another game with the same file name; this game's goes up once it has saved")
                    true
                }
                op.action == "conflict" && !playedOn -> local != null && ask(local, op, "both sides changed")
                op.action == "upload" || playedOn -> local != null && when (val why = if (op.saveId == null) null else whyNotNewest(api, romId, io, op, inStep, scope)) {
                    null -> try {
                        send(local)?.let { sent ->
                            status = SaveStatus.Synced(System.currentTimeMillis(), "uploaded")
                            // RomM's newest now: what it lacked or began without is no longer a question.
                            io.settled()
                            ledger.setInStep(ledgerId, io.place, SyncLedger.InStep(local.hash, sent))
                            ledger.setConflict(ledgerId, io.place, null)
                        } != null
                    } catch (e: Newer) {
                        ask(local, op, "RomM has a save this device never had")
                    }
                    else -> ask(local, op, why)
                }
                // A download, or "no changes", which RomM tells by the times alone, with another save
                // here than its own. Only a copy RomM has had gives way to RomM's newest.
                local != null && !isOldCopy(api, romId, local, inStep, scope) -> ask(local, op, "this device's save changed too")
                // Never an older save over a newer one: RomM's, older than the device's, is a conflict.
                local != null && StateSync.olderThanLocal(op.serverUpdatedAt, local.updatedAt) -> ask(local, op, "RomM's save is older than this device's")
                // Refused at every start ([download]): it never comes down by itself.
                !atStart && io.oneFile && op.fileName.endsWith(".zip", ignoreCase = true) -> {
                    notSynced = NotSynced(OTHER_PLAYERS)
                    true
                }
                !atStart -> {
                    status = SaveStatus.Synced(System.currentTimeMillis(), WAITS)
                    true
                }
                else -> try {
                    download(api, deviceId, romId, io, op, negotiated.sessionId, scope, expected = here?.hash).also {
                        if (it) {
                            status = SaveStatus.Synced(System.currentTimeMillis(), "downloaded")
                            ledger.setConflict(ledgerId, io.place, null)
                        }
                    }
                } catch (e: StillOpen) {
                    waits = e
                    false
                } catch (e: NotSynced) {
                    notSynced = e
                    true
                } catch (e: Occupied) {
                    // A save RomM wasn't told of, as Genkan didn't know it for this game's: it does now.
                    Log.i(TAG, "Rom $romId: ${e.message}; kept both")
                    val mine = io.adopt(e.paths)
                    try {
                        keepBoth(mine)
                    } finally {
                        mine?.discard()
                    }
                }
            }
            if (ok) done++ else failed++
        }
        here?.discard()
        api.completeSync(negotiated.sessionId, RomMSyncCompletePayload(done, failed))
        waits?.let { throw it }
        notSynced?.let { throw it }
        if (failed > 0) error("$failed step(s) failed")
        reportSynced(romId, scope, status)
    }

    /** The newest save in [slot] for [romId], or null when RomM has none; a failed answer is an error, never "none". */
    private suspend fun newestIn(api: RomMApi, romId: Long, slot: String): app.genkan.romm.RomMSave? =
        versionsIn(api, romId, slot).maxByOrNull { it.updatedAt }

    /** Every version RomM keeps in [slot] for [romId]. */
    private suspend fun versionsIn(api: RomMApi, romId: Long, slot: String): List<app.genkan.romm.RomMSave> {
        val response = api.getSaves(romId, slot)
        return response.body() ?: error("RomM's saves answered ${response.code()}")
    }

    /**
     * Why the device's save, newer by its time than RomM's newest, mustn't go up as the newest
     * unasked, or null when it may: only as the later self of that very save.
     */
    private suspend fun whyNotNewest(api: RomMApi, romId: Long, io: SaveIo, op: RomMSyncOperation, inStep: SyncLedger.InStep?, scope: SyncScope): String? {
        val ledgerId = scope.ledgerId(romId)
        val startedFrom = ledger.startedFrom(ledgerId, io.place)
        return when {
            io.incomplete() -> "this device's save lacks files it had"
            ledger.playedByAnother(ledgerId, io.place) -> "another game with the same save file was played since"
            ledger.startedWithout(ledgerId, io.place) -> "this device's save was begun from nothing"
            inStep != null -> "RomM's save changed too".takeIf { op.serverContentHash != null && inStep.romm != op.serverContentHash }
            ledger.inStepElsewhere(ledgerId, io.place) -> "the game's other player was the last in step"
            // Played since before Genkan kept note: from a save older than RomM's newest? By its
            // time too, as RomM keeps only so many versions and may never have had this one.
            startedFrom != null && startedFrom.hash != op.serverContentHash &&
                (startedFrom.olderThan(op.serverUpdatedAt) || versionsIn(api, romId, scope.slot).any { it.contentHash == startedFrom.hash }) &&
                !sameButOwnFiles(api, io, startedFrom.hash, op) -> "this device's save was played on from an older one"
            else -> null
        }
    }

    /** Whether [local] is a copy RomM has had: as it was when last in step, or where that was never noted, one of RomM's older versions. */
    private suspend fun isOldCopy(api: RomMApi, romId: Long, local: LocalSave, inStep: SyncLedger.InStep?, scope: SyncScope): Boolean =
        if (inStep != null) inStep.mine == local.hash else versionsIn(api, romId, scope.slot).any { it.contentHash == local.hash }

    /** Whether RomM's save is the device's ([mine], its hash) but for files that are the emulator's own (sent before those were told apart). */
    private suspend fun sameButOwnFiles(api: RomMApi, io: SaveIo, mine: String, op: RomMSyncOperation): Boolean {
        if (!io.mayHoldOwnFiles || !op.fileName.endsWith(".zip")) return false
        val body = api.downloadSave(op.saveId ?: return false, deviceId = null, sessionId = null).body() ?: error("save ${op.saveId} answered no content")
        val theirs = File(context.cacheDir, "save-${op.saveId}.compare")
        try {
            body.byteStream().use { input -> theirs.outputStream().use { input.copyTo(it) } }
            return io.sameAs(theirs, mine)
        } finally {
            theirs.delete()
        }
    }

    /** Sends [local]; the hash RomM has it under, or null when it wasn't taken. */
    private suspend fun upload(
        api: RomMApi, deviceId: String, romId: Long, io: SaveIo, local: LocalSave, sessionId: Long?, slot: String?,
        emulator: String = io.emulator, overwrite: Boolean? = null, name: String = io.name,
    ): String? {
        if (slot != null) ledger.addSent(if (slot == SyncScope.TEST) -romId else romId, io.place, local.hash)
        val part = MultipartBody.Part.createFormData("saveFile", name, local.upload.asRequestBody(OCTET))
        val response = api.uploadSave(romId, emulator, slot, deviceId, local.hash, sessionId, part, overwrite)
        Log.i(TAG, "Uploaded $name (${local.size} bytes, slot $slot): ${response.code()}")
        if (response.code() == 409 && slot != null) throw Newer()
        return if (response.isSuccessful) response.body()?.contentHash ?: local.hash else null
    }

    /**
     * What a conflict's save is called in RomM's archive. RomM keeps a save outside a slot by its
     * name alone, so each has its own: when the conflict was found ([at]) and which save it began
     * with ([hash]). Tried again, it's the same name, and no second copy. Played on since, the
     * [latest] goes beside it, over the one before: a conflict leaves two there, however long it waits.
     */
    private fun archiveName(name: String, at: Long, hash: String, latest: Boolean): String {
        val stamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val ending = "-$stamp-${hash.take(8)}" + (if (latest) "-latest" else "") + name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var stem = name.substringBeforeLast('.')
        while ((stem + ending).toByteArray().size > MAX_NAME_BYTES) stem = stem.dropLast(1)
        return stem + ending
    }

    /** Puts RomM's save in place of the one here, if that is still the [expected] one (its hash; null: none), or the player has [chosen]. */
    private suspend fun download(
        api: RomMApi, deviceId: String, romId: Long, io: SaveIo, op: RomMSyncOperation, sessionId: Long?, scope: SyncScope, expected: String?, chosen: Boolean = false,
    ): Boolean {
        val saveId = op.saveId ?: return false
        if (isOpen(romId)) throw StillOpen()
        val response = api.downloadSave(saveId, deviceId, sessionId)
        val body = response.body() ?: return false.also { Log.w(TAG, "Save $saveId download answered ${response.code()}") }
        val incoming = File(context.cacheDir, "save-$saveId.part")
        body.byteStream().use { input -> incoming.outputStream().use { input.copyTo(it) } }
        try {
            // A page answered in its place, an empty file or a cut one is never put in place.
            check(incoming.length() > 0) { "RomM sent an empty save" }
            val hash = SaveHash.ofUpload(incoming)
            check(op.serverContentHash.isNullOrEmpty() || op.serverContentHash == hash) { "what RomM sent isn't the save it has" }
            // RomM's own save, but no save this player can read: trying again won't help.
            io.refusal(incoming, op.fileName)?.let {
                Log.w(TAG, "Save $saveId (${op.fileName}) isn't put in place of ${io.name}: $it")
                throw NotSynced(it)
            }
            // RomM is told in the same breath: only then may what's played on it replace RomM's.
            withContext(NonCancellable) {
                place(romId) {
                    // Changed while RomM's was on its way: the next start looks at both again.
                    if (!chosen) {
                        val now = io.read()
                        now?.discard()
                        if (now?.hash != expected) throw StillOpen()
                    }
                    io.replace(incoming, op.fileName, chosen)
                }
                runCatching { io.read() }.getOrNull()?.let {
                    ledger.setInStep(scope.ledgerId(romId), io.place, SyncLedger.InStep(it.hash, hash))
                    // Put there for the start that comes now: that is what's played from.
                    if (!chosen) ledger.setPlayedFrom(scope.ledgerId(romId), io.place, it.hash)
                    it.discard()
                }
                val told = withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { api.confirmSaveDownloaded(saveId, RomMDownloadedPayload(deviceId, hash)) }
                check(told?.isSuccessful == true) { "RomM couldn't be told the save came down (${told?.code() ?: "no answer"})" }
            }
            Log.i(TAG, "Downloaded save $saveId (${op.fileName})")
            return true
        } finally {
            incoming.delete()
        }
    }

    /** Copies the device's save aside before anything replaces it; the folder it went to, or null with no save. */
    private fun backUp(target: SaveTarget): File? {
        if (!target.path.exists()) return null
        val dir = backupDir(target.emulator, target.name.substringBeforeLast('.'))
        dir.mkdirs()
        try {
            // Flushed too: the save it's a copy of is about to go.
            if (target.folder) SaveHash.filesOf(target.path).forEach { (name, file) -> WholeFile.copy(file, File(File(dir, target.path.name), name), keepTime = true) }
            else WholeFile.copy(target.path, File(dir, target.path.name), keepTime = true)
        } catch (e: Throwable) {
            // Part of a save is no copy of it.
            dir.deleteRecursively()
            throw e
        }
        Log.i(TAG, "Backed up ${target.path} to $dir")
        return dir
    }

    /** Replaces [folder]'s contents with [zip]'s files, whole or not at all, refusing any entry that would land outside it. */
    private fun unzipInto(zip: File, folder: File) = WholeFile.replaceFolder(folder) { new ->
        val root = new.root.canonicalFile
        ZipFile(zip).use { zf ->
            val entries = zf.entries().asSequence().filter { !it.isDirectory }.toList()
            entries.forEach { require(File(root, it.name).canonicalPath.startsWith(root.path + File.separator)) { "unsafe entry ${it.name}" } }
            for (entry in entries) new.write(entry.name) { out -> zf.getInputStream(entry).use { it.copyTo(out) } }
        }
    }

    private fun backupDir(emulator: String, name: String): File {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val parent = File(storage, "Genkan/save-backups/$emulator/$name")
        // Two in one second are two copies: neither is written over the other.
        return generateSequence(1) { it + 1 }.map { File(parent, if (it == 1) stamp else "$stamp-$it") }.first { !it.exists() }
    }

    /** One game's save on the device: how it is read for upload, and how it is replaced. */
    private interface SaveIo {
        /** Its file name in RomM. */
        val name: String
        val emulator: String
        /** Where this player keeps it: the same game's save in its other player's folder is another copy. */
        val place: String
        /** Whether [place] is one file or folder named after the game, so that only its name makes it this one's. */
        val ownFile: Boolean get() = false
        /** Whether its player reads the save from one plain file, never from a zip of several. */
        val oneFile: Boolean get() = false
        /** Whether [save], found here, is a zip of another player's put in that file's place by an earlier Genkan. */
        fun unreadable(save: File): Boolean = oneFile && SaveHash.isZip(save)
        /** Whether there's a save of the game's here. */
        fun present(): Boolean
        fun read(): LocalSave?
        /** Whether a save in RomM may hold files of the emulator's own, from before they were told apart. */
        val mayHoldOwnFiles: Boolean get() = false
        /** Whether [theirs], a zip of RomM's, holds the files of the save hashed [mine] and, but for the emulator's own, no others. */
        fun sameAs(theirs: File, mine: String): Boolean = false
        /**
         * Backs up what is there, then puts [incoming] (called [fileName] in RomM) in its place.
         * Throws [Occupied], with nothing changed, when a different save Genkan didn't know of is in
         * its place, unless the player has [chosen] RomM's; [Taken] when another game's is, always.
         */
        suspend fun replace(incoming: File, fileName: String, chosen: Boolean = false)
        /**
         * Copies the save here to Genkan/save-backups; the folder it went to. Whole, or it throws and
         * leaves nothing: also when [stopped] says so before it's done.
         */
        fun copyAside(stopped: () -> Boolean): File
        /** Why [incoming] can't be this game's save whatever its contents, or null: a folder's zip where one file goes, or the reverse. */
        fun refusal(incoming: File, fileName: String): String?
        /** Takes [paths], found where this game's save goes, as its own; the device's save with them. */
        suspend fun adopt(paths: List<String>): LocalSave? = read()
        /** Whether files the save is known to have aren't here, so what's here isn't all of it. */
        fun incomplete(): Boolean = false
        /** The player chose: the save is the files here now. */
        suspend fun settled() {}
    }

    /** RomM's slot has a newer save than this device ever had, so it took no upload (409). */
    private class Newer : Exception("RomM has a newer save")

    /** A file RomM's save would go over is another game's. */
    private class Taken(message: String) : Exception(message)

    /** A save not known to be the game's sits at [paths], where RomM's would go. */
    private class Occupied(val paths: List<String>) : Exception("a save not known until now is at ${paths.joinToString()}")

    /** A save Genkan can reach itself: Azahar's folder, RetroArch's .srm. */
    private inner class DirectIo(private val target: SaveTarget) : SaveIo {
        override val name = target.name
        override val emulator = target.emulator
        override val place: String = target.path.path
        override val ownFile = true
        override val oneFile = !target.folder
        override fun present(): Boolean = if (whole().folder) target.path.walkTopDown().any { it.isFile } else target.path.length() > 0
        override fun read() = LocalSave.read(whole(), context.cacheDir)
        /** The save, a swap of its folder that was cut short put right first: before that there can seem to be none. */
        private fun whole(): SaveTarget = target.also { if (it.folder) WholeFile.recover(it.path) }
        // One file or folder of the player's own, copied in one go.
        override fun copyAside(stopped: () -> Boolean) = checkNotNull(backUp(target)) { "no save to copy" }
        override fun refusal(incoming: File, fileName: String): String? = when {
            !target.folder -> OTHER_PLAYERS.takeIf { fileName.endsWith(".zip", ignoreCase = true) || SaveHash.isZip(incoming) }
            else -> "RomM's newest save isn't a zip of the game's files".takeUnless { SaveHash.zipHoldsFiles(incoming) }
        }
        override suspend fun replace(incoming: File, fileName: String, chosen: Boolean) {
            backUp(target)
            if (target.folder) unzipInto(incoming, target.path) else WholeFile.copy(incoming, target.path)
        }
    }

    /**
     * A game's files in a watched emulator's shared save folders, reached through Shizuku and
     * staged in Genkan/.staging. One flat file travels as itself; several (or nested ones, like
     * Dolphin's GCI folders) as a zip of their paths under the emulator's files folder.
     */
    private inner class WatchedIo(
        private val romId: Long,
        private val watched: WatchedEmulator,
        private val files: IFileService,
        learned: List<String>,
        private val romStem: String,
    ) : SaveIo {
        /** The game's files, without any of the emulator's own an earlier version learned. */
        private var paths = learned.filter(watched::isSave)
        private val single get() = paths.singleOrNull()?.takeIf { it.count { c -> c == '/' } == 1 }
        override val name get() = single?.substringAfter('/') ?: "$romStem.zip"
        override val emulator = watched.emulator
        private val base = filesDir(watched)
        override val place = base
        override val mayHoldOwnFiles get() = watched.notSaves.isNotEmpty()
        override fun present() = existing().let { there -> paths.any { it in there } }

        override fun copyAside(stopped: () -> Boolean): File {
            val there = existing()
            val into = backupDir(watched.emulator, "rom-$romId")
            try {
                for (path in paths.filter { it in there }) {
                    check(!stopped()) { "stopped part way" }
                    copyTo(into, listOf(path))
                }
            } catch (e: Throwable) {
                into.deleteRecursively()
                throw e
            }
            return into
        }

        /** Copies [paths] into [backup]. No backup, no restore: a save that can't be copied out mustn't be overwritten. */
        private fun copyTo(backup: File, paths: List<String>) =
            paths.forEach { check(files.copy("$base/$it", File(backup, it).path)) { "couldn't back up $it" } }

        override fun sameAs(theirs: File, mine: String): Boolean {
            staged("compare") { stage ->
                unzipInto(theirs, stage)
                SaveHash.filesOf(stage).filterNot { watched.isSave(it.first) }.forEach { it.second.delete() }
                return SaveHash.ofFolder(stage) == mine
            }
        }

        override fun read(): LocalSave? {
            // A learned file may be gone: deleted in the game, or it's the other player's, whose
            // folder has its own (Dolphin's app and the built-in one learn the same names).
            val there = existing()
            val present = paths.filter { it in there }
            if (present.isEmpty()) return null
            staged("out") { stage ->
                present.forEach { check(files.copy("$base/$it", File(stage, it).path)) { "couldn't read $it" } }
                val newest = SaveHash.filesOf(stage).maxOf { it.second.lastModified() }
                val send = LocalSave.toSend(context.cacheDir)
                single?.let {
                    File(stage, it).copyTo(send, overwrite = true)
                    return LocalSave(send, SaveHash.ofFile(send), send.length(), newest, temporary = true)
                }
                SaveHash.zipFolder(stage, send)
                return LocalSave(send, SaveHash.ofZip(send), send.length(), newest, temporary = true)
            }
        }

        override suspend fun replace(incoming: File, fileName: String, chosen: Boolean) = staged("in") { stage -> replace(incoming, fileName, chosen, stage) }

        private suspend fun replace(incoming: File, fileName: String, chosen: Boolean, stage: File) {
            // A single file goes where the game's is, else under its own name: RomM dates the names it keeps in a slot.
            if (fileName.endsWith(".zip")) unzipInto(incoming, stage)
            else incoming.copyTo(File(stage, single ?: "${watched.folders.first()}/${SaveHash.undated(fileName)}").apply { parentFile?.mkdirs() })
            val all = SaveHash.filesOf(stage).map { it.first }
            // Only into the emulator's save folders, never elsewhere in its data.
            require(all.all { path -> watched.folders.any { path.startsWith("$it/") } }) { "save outside ${watched.folders}" }
            // The emulator's own files, in a save sent before they were told apart, stay where they are.
            val restored = all.filter(watched::isSave)
            if (restored.isEmpty()) {
                Log.i(TAG, "Rom $romId's save in RomM holds only ${watched.emulator}'s own files: nothing to put in place")
                return
            }
            val there = existing()
            refuseOthers(restored, there)
            // Everything there now, learned or not, is copied aside first.
            val backup = backupDir(watched.emulator, "rom-$romId")
            copyTo(backup, (paths + restored).distinct().filter { it in there })
            val unknown = restored.filter { it in there && it !in paths && SaveHash.ofFile(File(backup, it)) != SaveHash.ofFile(File(stage, it)) }
            if (unknown.isNotEmpty()) {
                // All of the save here, not only what differs: a part of it is no save. Nor is it
                // this game's when another's file is in the same folder.
                val whole = watched.wholeSaves(restored.filter { it in there }, there)
                refuseOthers(whole, there, backup)
                if (!chosen) {
                    // Nothing was replaced, so there's nothing to keep a copy of.
                    backup.deleteRecursively()
                    throw Occupied(whole)
                }
            }
            // Each file goes in whole; the set of them is written down first, so one cut short is put back.
            placements.begin(romId, PlacementLog.Placement(watched.emulator, base, watched.privileged, backup.path, restored.filter { it in there }, restored.filter { it !in there }))
            val failed = restored.firstOrNull { !files.copy(File(stage, it).path, "$base/$it") }
            if (failed != null) {
                undo(backup, restored, there)
                error("couldn't write $failed")
            }
            // Known for this game's before the note of it goes: never in place and unknown.
            claim(romId, watched.emulator, restored, there)
            learned()
            placements.done(romId)
        }

        /** A write failed (storage full): the files before it go back at once, or at the next sync. */
        private fun undo(backup: File, restored: List<String>, there: Set<String>) {
            val back = restored.all {
                if (it in there) files.copy(File(backup, it).path, "$base/$it")
                else files.deleteRecursively("$base/$it")
            }
            if (back) placements.done(romId)
        }

        /** Throws [Taken], with the folders [made] for the restore gone again, when one of [paths] is another game's. */
        private suspend fun refuseOthers(paths: List<String>, there: Set<String>, vararg made: File) {
            val owner = paths.firstNotNullOfOrNull { otherOwner(romId, watched.emulator, it, there) } ?: return
            made.forEach { it.deleteRecursively() }
            throw Taken("its save uses the same file as ${owner.name}'s, which stays as it is")
        }

        override fun refusal(incoming: File, fileName: String): String? = when {
            !fileName.endsWith(".zip") -> "RomM's newest save isn't the kind its name says".takeIf { SaveHash.isZip(incoming) }
            else -> "RomM's newest save isn't a zip of the game's files".takeUnless { SaveHash.zipHoldsFiles(incoming) }
        }

        override suspend fun adopt(paths: List<String>): LocalSave? {
            claim(romId, watched.emulator, paths, existing())
            learned()
            return read()
        }

        /** This game's files as claimed by now, for the next [read]; a file that is another game's stays that one's. */
        private suspend fun learned() {
            paths = saveFiles.paths(romId, watched.emulator).filter(watched::isSave)
        }

        override fun incomplete(): Boolean = existing().let { there -> paths.any { it !in there } }

        override suspend fun settled() {
            val gone = existing().let { there -> saveFiles.paths(romId, watched.emulator).filter { it !in there } }
            if (gone.isNotEmpty()) saveFiles.forget(romId, watched.emulator, gone)
        }

        /** The files in the emulator's save folders now, as learned paths name them. */
        private fun existing(): Set<String> = snapshot(watched, files).keys

        /** Runs [use] with a folder of its own, gone after: a sync and a start may read the same save at once. */
        private inline fun <T> staged(kind: String, use: (File) -> T): T {
            val stage = File(storage, "$STAGING/$romId-$kind-${stages.incrementAndGet()}").apply { deleteRecursively(); mkdirs() }
            try {
                return use(stage)
            } finally {
                stage.deleteRecursively()
            }
        }
    }

    /** Reports [status], or the conflict [romId] has in its other player's folder: that is only settled where it's shown. */
    private suspend fun reportSynced(romId: Long, scope: SyncScope, status: SaveStatus) = report(romId, conflictOf(romId, scope) ?: status)

    /** Reports what went wrong ([why]). A conflict stays one to settle, whatever else failed: only as one can it be chosen in. */
    private suspend fun reportFailed(romId: Long, scope: SyncScope, why: String) =
        report(romId, conflictOf(romId, scope, why) ?: SaveStatus.Failed(System.currentTimeMillis(), why))

    /** Reports why [romId]'s save can't sync as things are, which is no failure; a conflict its other player has stays. */
    private suspend fun reportNotSynced(romId: Long, scope: SyncScope, why: String) =
        report(romId, conflictOf(romId, scope) ?: SaveStatus.NotSynced(System.currentTimeMillis(), why))

    private suspend fun report(romId: Long, status: SaveStatus) {
        reportedFor[romId] = playerOf(romId)
        _status.update { it + (romId to status) }
    }

    /** What plays each game whose status is told, as it was then. */
    private val reportedFor = java.util.concurrent.ConcurrentHashMap<Long, String>()

    private suspend fun playerOf(romId: Long): String =
        library.game(romId)?.platformSlug?.let { builtInFor(romId, it, romOf(romId)) }?.id ?: CoreCatalog.EXTERNAL

    /**
     * Drops [romId]'s status when something else plays the game by now: it was about the former
     * player's save, and nothing is known of this one's until its first sync. A conflict in any of
     * its places stays, told for the player that has it.
     */
    suspend fun checkPlayer(romId: Long) = withContext(Dispatchers.IO) {
        // Never in the middle of a sync, which is about the player it began with.
        lock.withLock {
            if (reportedFor[romId].let { it == null || it == playerOf(romId) }) return@withLock
            val conflict = conflictOf(romId, SyncScope(test = false))
            if (conflict != null) report(romId, conflict)
            else { reportedFor.remove(romId); _status.update { it - romId } }
        }
    }

    /** The device's save as it will be sent: the file itself, or its folder zipped. */
    private class LocalSave(val upload: File, val hash: String, val size: Long, val updatedAt: Long, private val temporary: Boolean) {
        /** Deletes the copy or zip made to be sent; never the real save. */
        fun discard() {
            if (temporary) upload.delete()
        }

        companion object {
            /** A file of its own for each save read: another game's of the same name, or the same one's, may be read meanwhile. */
            fun toSend(cache: File): File = File.createTempFile(SENDING, null, cache.apply { mkdirs() })

            fun read(target: SaveTarget, cache: File): LocalSave? {
                val path = target.path
                if (!target.folder) {
                    // An empty file is what a battery gone flat can leave: no save, never a newer one.
                    if (!path.isFile || path.length() == 0L) return null
                    // A copy: what is sent is what was hashed, though the game saves again meanwhile.
                    val changed = path.lastModified()
                    val copy = path.copyTo(toSend(cache), overwrite = true)
                    return LocalSave(copy, SaveHash.ofFile(copy), copy.length(), changed, temporary = true)
                }
                val files = SaveHash.filesOf(path.takeIf { it.isDirectory } ?: return null)
                if (files.isEmpty()) return null
                val zip = toSend(cache)
                SaveHash.zipFolder(path, zip)
                // The zip's own bytes differ from RomM's view of it; the hash is over its contents.
                return LocalSave(zip, SaveHash.ofZip(zip), zip.length(), files.maxOf { it.second.lastModified() }, temporary = true)
            }
        }
    }

    companion object {
        private const val TAG = "SaveSync"
        private const val SENDING = "sending-"
        private const val STAGING = "Genkan/.staging"
        /** A folder of [WatchedIo.staged]'s; an earlier Genkan's had no number. */
        private val STAGED = Regex("-?\\d+-(in|out|compare)(-\\d+)?")
        /** The slot Genkan's saves pair on in RomM, so each sync compares against its last one. */
        const val SLOT = "genkan"
        private const val OTHER_PLAYERS = "RomM's newest save is another player's, which this one can't read"
        private const val WAITS = "RomM has a newer save; it comes down at the next start"
        /** The resume state's file name in RomM's states. */
        const val RESUME_NAME = "resume.state.gz"
        /** What a file name may be long, here and in RomM. */
        private const val MAX_NAME_BYTES = 255
        /** How long the count of unsynced games waits for a changed choice to be mirrored in [CoreCatalog]. */
        private const val CHOICE_WAIT_MS = 1_000L
        private const val CONFIRM_TIMEOUT_MS = 5_000L
        /** How long a start waits for a newer save's copy ([newerThanResume]). */
        private const val COPY_ASIDE_MS = 5_000L
        private val OCTET = "application/octet-stream".toMediaType()
    }
}

/** Games waiting to sync again, conflicts waiting for the player's choice, and downloaded games that can't be synced ([SaveSync.unsynced]). */
data class SyncCounts(val waiting: Int, val conflicts: Int, val unsynced: Int = 0)
