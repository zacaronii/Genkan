package app.genkan.download

import android.app.ServiceStartNotAllowedException
import android.os.Environment
import android.util.Log
import app.genkan.core.UnpackedGames
import app.genkan.library.GameEntity
import app.genkan.romm.RomMApiFactory
import app.genkan.romm.RomMRetryInterceptor
import app.genkan.romm.RomMSession
import app.genkan.romm.RomMUnauthorizedException
import app.genkan.romm.describeFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts [DownloadService]. Android refuses a foreground service while Genkan has nothing in
 * front, and says so by throwing [ServiceStartNotAllowedException].
 */
fun interface DownloadStarter {
    fun start()
}

/** The single download queue. Rows live in Room so the queue survives the process. */
@Singleton
class DownloadQueue @Inject constructor(
    private val starter: DownloadStarter,
    private val dao: DownloadDao,
    private val session: RomMSession,
    httpClient: OkHttpClient,
    private val unpacked: UnpackedGames,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // The file requests carry the token too, so they can meet the same 5xx; the retry only ever
    // repeats a request whose answer was refused, never a body already streaming.
    private val downloader = Downloader(httpClient.newBuilder().addInterceptor(RomMRetryInterceptor()).build())

    val downloads: StateFlow<Map<Long, DownloadEntity>> =
        dao.all().map { rows -> rows.associateBy { it.romId } }
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** The free space at a folder; a test says its own. */
    internal var freeSpace: (File) -> Long = { it.usableSpace }

    /**
     * How a download went couldn't be written down (the storage is full): nothing more is taken up
     * until Genkan comes to the front again or a game is queued, as the same row would come up for
     * ever.
     */
    @Volatile private var stuck = false

    @Volatile private var current: Pair<Long, Job>? = null

    val root: File get() = File(Environment.getExternalStorageDirectory(), ROOT_FOLDER)

    fun enqueue(game: GameEntity) = scope.launch {
        stuck = false
        val existing = dao.get(game.id)
        if (existing?.state == DownloadState.INSTALLED) return@launch
        if (existing?.state == DownloadState.RUNNING) {
            // RUNNING with nothing running here is a download a process death cut off.
            if (current == null) startService()
            return@launch
        }
        val fsName = game.fsName ?: game.name
        val row = DownloadEntity(
            romId = game.id,
            name = game.name,
            platformSlug = game.platformSlug,
            state = DownloadState.QUEUED,
            bytesTotal = game.fsSizeBytes,
            path = DownloadPaths.gamePath(root, game.platformSlug, fsName).absolutePath,
            queuedAt = System.currentTimeMillis(),
        )
        if (noted { dao.upsert(row) }) startService()
    }

    /**
     * Picks up downloads left queued or half done: by a process death (from their .part files),
     * or by a start Android refused while Genkan wasn't in front. Called as Genkan starts and
     * whenever the launcher comes to the front.
     */
    fun resume() = scope.launch {
        stuck = false
        if (current != null || dao.next() == null) return@launch
        startService()
    }

    /**
     * Starts the service that runs the queue. When Android refuses (Genkan has nothing in front),
     * the rows stay QUEUED and [resume] starts it the next time Genkan comes to the front.
     */
    private fun startService() {
        try {
            starter.start()
        } catch (e: ServiceStartNotAllowedException) {
            Log.i(TAG, "Downloads wait for Genkan to come to the front: ${e.message}")
        }
    }

    /**
     * Stops a queued or running download and throws away what it had written: the files first, as on
     * a full storage the database can't be written to until they're gone.
     */
    fun cancel(romId: Long) = scope.launch {
        current?.takeIf { it.first == romId }?.second?.cancel()
        noted {
            val row = dao.get(romId)
            if (row != null && row.state != DownloadState.INSTALLED) {
                removeFiles(File(row.path), partsOnly = false)
                unpacked.forget(unpackedOf(row))
                dao.delete(romId)
            }
        }
    }

    /** Deletes an installed game's files and forgets it. Answers whether where it was left stayed here ([UnpackedGames.forget]). */
    fun delete(romId: Long): Deferred<Boolean> = scope.async {
        val row = dao.get(romId) ?: return@async false
        removeFiles(File(row.path), partsOnly = false)
        // The built-in player's unpacked copy of it, if it made one.
        val stayed = unpacked.forget(unpackedOf(row))
        noted { dao.delete(romId) }
        stayed
    }

    private fun unpackedOf(row: DownloadEntity) = UnpackedGames.Game(row.romId, File(row.path).name)

    /** Whether anything is queued or running that can be taken up. */
    suspend fun hasWork(): Boolean = !stuck && dao.next() != null

    /**
     * Works through the queue until it is empty. Called by [DownloadService]; [onProgress] feeds
     * its notification. A game that fails is marked FAILED and the next one runs.
     */
    suspend fun runQueue(onProgress: (DownloadEntity) -> Unit) {
        if (!noted { dao.requeueInterrupted() }) return
        while (!stuck) {
            val next = dao.next() ?: return
            val job = scope.launch { noted { runOne(next, onProgress) } }
            current = next.romId to job
            job.join()
            current = null
        }
    }

    /** Runs [what], which writes to the database; false, with the queue [stuck], when that fails. */
    private suspend fun noted(what: suspend () -> Unit): Boolean = try {
        what()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "The downloads' state couldn't be written; they wait", e)
        stuck = true
        false
    }

    private suspend fun runOne(row: DownloadEntity, onProgress: (DownloadEntity) -> Unit) {
        val account = session.currentAccount()
        val api = session.api()
        if (account == null || api == null) {
            dao.setState(row.romId, DownloadState.FAILED, "Not signed in to RomM"); return
        }
        dao.setState(row.romId, DownloadState.RUNNING)
        try {
            val response = withContext(Dispatchers.IO) { api.getRom(row.romId) }
            if (response.code() == 401) throw RomMUnauthorizedException()
            val rom = response.body() ?: error("RomM answered ${response.code()} for game ${row.romId}")
            val target = File(row.path)
            val files = if (rom.hasMultipleFiles || rom.hasNestedSingleFile) {
                rom.files.orEmpty().filter(DownloadPaths::isGameFile).map { file ->
                    val url = account.baseUrl + "api/roms/${file.id}/files/content/" + encode(file.fileName)
                    Wanted(url, DownloadPaths.fileInGame(target, rom.filePath ?: "", file), file.fileSizeBytes, DownloadPaths.md5(file))
                }
            } else {
                val md5 = rom.files?.singleOrNull()?.let(DownloadPaths::md5)
                listOf(Wanted(account.baseUrl + "api/roms/${rom.id}/content/" + encode(rom.fileName ?: target.name), target, rom.fileSize, md5))
            }
            val total = files.sumOf { it.bytes }
            val needed = files.sumOf { (it.bytes - Downloader.bytesHere(it.file, it.bytes)).coerceAtLeast(0) }
            val free = freeSpace(root.apply { mkdirs() })
            if (needed > 0 && free < needed + SPACE_MARGIN_BYTES) {
                throw IOException("Not enough free space: needs ${size(needed + SPACE_MARGIN_BYTES)}, ${size(free)} free")
            }
            var finished = 0L
            var lastReport = 0L
            for ((url, file, size, md5) in files) {
                downloader.download(url, account.token, file, size, md5) { bytes ->
                    val done = finished + bytes
                    val now = System.currentTimeMillis()
                    if (now - lastReport >= PROGRESS_INTERVAL_MS || done == total) {
                        lastReport = now
                        dao.progress(row.romId, done, total)
                        onProgress(row.copy(state = DownloadState.RUNNING, bytesDone = done, bytesTotal = total))
                    }
                }
                finished += size
            }
            dao.progress(row.romId, total, total)
            // Before it can be started.
            unpacked.bringBack(unpackedOf(row))
            dao.setState(row.romId, DownloadState.INSTALLED)
            Log.i(TAG, "Installed ${row.name} at ${row.path}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: RomMUnauthorizedException) {
            dao.setState(row.romId, DownloadState.FAILED, "Sign in to RomM again")
            session.onUnauthorized()
        } catch (e: Exception) {
            Log.w(TAG, "Download of ${row.name} failed: $e", e)
            dao.setState(row.romId, DownloadState.FAILED, describeFailure(e, "Download failed"))
        }
    }

    /** One file of a game: where it is, where it goes, how long it is and its MD5 if that is known. */
    private data class Wanted(val url: String, val file: File, val bytes: Long, val md5: String?)

    private suspend fun removeFiles(path: File, partsOnly: Boolean) = withContext(Dispatchers.IO) {
        coroutineScope {
            if (!partsOnly) path.deleteRecursively()
            Downloader.discard(path)
        }
    }

    /** [bytes] as a screen says it: "850 MB", "4.2 GB". */
    private fun size(bytes: Long): String =
        if (bytes < GB) "${bytes / MB} MB" else String.format(java.util.Locale.ROOT, "%.1f GB", bytes.toDouble() / GB)

    private fun encode(name: String) = URLEncoder.encode(name, "UTF-8").replace("+", "%20")

    companion object {
        private const val TAG = "DownloadQueue"
        const val ROOT_FOLDER = "ROMs"
        private const val MB = 1L shl 20
        private const val GB = 1L shl 30
        /** Left free beside a download: saves, states and Genkan's database are on the same storage. */
        internal const val SPACE_MARGIN_BYTES = 256 * MB
        private const val PROGRESS_INTERVAL_MS = 500L
    }
}
