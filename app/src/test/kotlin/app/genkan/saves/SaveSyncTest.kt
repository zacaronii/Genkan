package app.genkan.saves

import android.app.Application
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.core.BuiltInPlayer
import app.genkan.core.CoreCatalog
import app.genkan.core.CoreSaves
import app.genkan.core.CoreGame
import app.genkan.core.GameFile
import app.genkan.core.GamePlayers
import app.genkan.core.NewerSave
import app.genkan.core.PlayerSettings
import app.genkan.core.DiscNote
import app.genkan.core.SaveStates
import app.genkan.core.TestSaves
import app.genkan.download.DownloadDao
import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadState
import app.genkan.library.GameEntity
import app.genkan.library.LibraryDao
import app.genkan.play.PlaySessionDao
import app.genkan.play.PlaySessionEntity
import app.genkan.play.SessionTracker
import app.genkan.play.TestMode
import app.genkan.privileged.FileService
import app.genkan.privileged.Privileged
import app.genkan.romm.RomMApi
import app.genkan.romm.RomMDownloadedPayload
import app.genkan.romm.RomMNegotiatePayload
import app.genkan.romm.RomMNegotiateResponse
import app.genkan.romm.RomMSave
import app.genkan.romm.RomMSession
import app.genkan.romm.RomMSyncOperation
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MultipartBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The sync against a RomM that answers by 5.4.1's rules and real files: what it does to the saves on the device. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class SaveSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val storage = Environment.getExternalStorageDirectory()
    private val rows = FakeSaveFileDao()
    private val ended = MutableSharedFlow<SessionTracker.Ended>(extraBufferCapacity = 8)
    private val dropped = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    private var platform = "psp"
    private var builtIn = false
    @Volatile private var signedIn = true
    /** Syncs that found no network. */
    private val offline = java.util.concurrent.atomic.AtomicInteger()
    /** The game open in the built-in player, and the one whose play hasn't ended. */
    private val running = MutableStateFlow<CoreGame?>(null)
    private var playing: Long? = null

    /** The game's own choice of player (GamePlayers), and Shizuku's reach into another app's folder. */
    private var ownChoice: String? = null
    private var shizuku: Privileged = mockk(relaxed = true)

    /** Each thing that happens to a save, here or in RomM, happens a minute after the one before. */
    private var clock = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).minusSeconds(86_400).plusMillis(178)
    private fun tick(): Instant = clock.plusSeconds(60).also { clock = it }

    /**
     * RomM 5.4.1's side of the saves, by its own rules (backend/endpoints/sync, endpoints/saves.py,
     * handler/sync/comparison.py), for one user, this device and Genkan's slot.
     */
    private inner class RomM {
        inner class Kept(val id: Long, val slot: String?, val name: String, val bytes: ByteArray, val at: Instant) {
            val hash = hashOf(bytes)
            fun dto() = RomMSave(id, 7, name, bytes.size.toLong(), at.toString(), hash, slot = slot)
        }
        private inner class Sync(val at: Instant, val client: String?, val server: String?)

        private val saves = mutableListOf<Kept>()
        private val syncs = mutableMapOf<Long, Sync>()
        val asked = mutableListOf<RomMNegotiatePayload>()
        /** What RomM took; an upload it refused isn't in it. */
        val uploads = mutableListOf<Upload>()
        var untracked = false
        /** The next download breaks off once begun. */
        var cutDownload = false
        /** The next word that a save came down doesn't arrive. */
        var loseConfirm = false
        /** RomM takes the next upload, but its answer doesn't arrive. */
        var loseAnswer = false
        /** Runs while the next upload is on its way. */
        var during: (() -> Unit)? = null
        /** Runs while the next download is on its way. */
        var duringDownload: (() -> Unit)? = null
        /** What a download gives, when it isn't the save RomM has. */
        var sent: ByteArray? = null

        /** A save that came from another device, or with [synced] one this device had. */
        fun put(bytes: ByteArray, name: String = "Game.zip", synced: Boolean = false) = add(SaveSync.SLOT, name, bytes).also {
            if (synced) syncs[it.id] = Sync(it.at, it.hash, it.hash)
        }

        private fun add(slot: String?, name: String, bytes: ByteArray) = Kept(70L + saves.size, slot, name, bytes, tick()).also { saves += it }

        fun newest(slot: String = SaveSync.SLOT): Kept? = saves.filter { it.slot == slot }.maxByOrNull { it.at }

        fun negotiate(payload: RomMNegotiatePayload): RomMNegotiateResponse {
            asked += payload
            val mine = payload.saves.singleOrNull()
            val slot = mine?.slot ?: SaveSync.SLOT
            val theirs = newest(slot)
            val sync = theirs?.let { syncs[it.id] }
            fun op(action: String, why: String) = RomMSyncOperation(
                action, payload.romIds!!.single(), theirs?.name ?: mine!!.fileName, why, saveId = theirs?.id, slot = slot,
                serverContentHash = theirs?.hash?.takeIf { !untracked }, serverUpdatedAt = theirs?.at?.toString()?.takeIf { !untracked },
            )
            val op = when {
                theirs == null -> mine?.let { op("upload", "Save exists on client but not on server") }
                untracked -> mine?.let { op("no_op", "Save is untracked on this device") }
                mine == null -> when {
                    sync == null -> op("download", "Save exists on server but not on client")
                    theirs.at <= sync.at && !payload.restoreUnlisted -> null
                    else -> op("download", "Server save updated since last sync, not present on client")
                }
                mine.contentHash == theirs.hash -> {
                    syncs[theirs.id] = Sync(theirs.at, theirs.hash, theirs.hash)
                    op("no_op", "Content is identical")
                }
                sync != null -> {
                    val here = Instant.parse(mine.updatedAt) > sync.at && mine.contentHash != sync.client
                    val there = theirs.at > sync.at && theirs.hash != sync.server
                    when {
                        here && there -> op("conflict", "Both sides changed since last sync")
                        here -> op("upload", "Client save is newer than last sync")
                        there -> op("download", "Server save is newer than last sync")
                        else -> op("no_op", "No changes since last sync")
                    }
                }
                Instant.parse(mine.updatedAt) > theirs.at -> op("upload", "Client save is newer (no sync history)")
                Instant.parse(mine.updatedAt) < theirs.at -> op("download", "Server save is newer (no sync history)")
                else -> op("conflict", "Same timestamp but different content")
            }
            return RomMNegotiateResponse(1, listOfNotNull(op))
        }

        fun download(id: Long, deviceId: String?, optimistic: Boolean): Response<ResponseBody> {
            val save = saves.first { it.id == id }
            if (deviceId != null && optimistic) syncs[id] = Sync(save.at, null, save.hash)
            if (cutDownload) {
                cutDownload = false
                throw IOException("connection lost")
            }
            return Response.success((sent ?: save.bytes).toResponseBody())
        }

        fun confirm(id: Long, hash: String?): Response<ResponseBody> {
            if (loseConfirm) {
                loseConfirm = false
                return Response.error(502, "".toResponseBody())
            }
            val save = saves.first { it.id == id }
            val proven = hash?.takeIf { it == save.hash }
            syncs[id] = Sync(save.at, proven, proven)
            return Response.success("".toResponseBody())
        }

        /** Outside the slot a save is kept by its name: another device's of the same name goes over this one's. */
        fun archivedElsewhere(name: String, bytes: ByteArray) {
            saves.removeAll { it.slot == null && it.name == name }
            add(null, name, bytes)
            elsewhere += name
        }

        /** What's archived outside the slot, by name. */
        fun archive(): Map<String, ByteArray> = saves.filter { it.slot == null }.associate { it.name to it.bytes }
        private val elsewhere = mutableSetOf<String>()
        /** Every archiving fails, as when RomM refuses or is gone halfway through a sync. */
        var refuseArchive = false

        fun upload(slot: String?, name: String, bytes: ByteArray, overwrite: Boolean?): Response<RomMSave> {
            if (slot == null && refuseArchive) return Response.error(500, "".toResponseBody())
            if (slot == null && name in elsewhere) return Response.error(409, "Save has been updated since your last sync".toResponseBody())
            if (slot == null) saves.removeAll { it.slot == null && it.name == name }
            val newest = slot?.let(::newest)
            if (slot != null && overwrite != true && newest != null && (syncs[newest.id]?.at ?: Instant.MIN) < newest.at) {
                return Response.error(409, "Slot has a newer save since your last sync".toResponseBody())
            }
            uploads += Upload(slot, bytes, overwrite)
            val save = add(slot, name, bytes)
            syncs[save.id] = Sync(save.at, save.hash, save.hash)
            if (loseAnswer) {
                loseAnswer = false
                throw java.net.SocketTimeoutException("timeout")
            }
            return Response.success(save.dto())
        }

        /** A game RomM has nothing of: these tests' RomM holds one game's saves. */
        fun forgetAll() {
            saves.clear()
            syncs.clear()
        }

        fun list(): Response<List<RomMSave>> = Response.success(saves.filter { it.slot == SaveSync.SLOT }.map { it.dto() })
    }

    private data class Upload(val slot: String?, val bytes: ByteArray, val overwrite: Boolean?)

    private val romm = RomM()
    private val uploads get() = romm.uploads
    private val asked get() = romm.asked

    private val api = mockk<RomMApi>(relaxed = true) {
        coEvery { negotiateSync(any()) } answers { Response.success(romm.negotiate(firstArg())) }
        coEvery { downloadSave(any(), any(), any(), any()) } answers {
            romm.duringDownload?.also { romm.duringDownload = null }?.invoke()
            romm.download(firstArg(), secondArg(), arg(3))
        }
        coEvery { confirmSaveDownloaded(any(), any()) } answers { romm.confirm(firstArg(), secondArg<RomMDownloadedPayload>().contentHash) }
        coEvery { getSaves(any(), any()) } answers { romm.list() }
        coEvery { getStates(any()) } returns Response.success(emptyList())
        coEvery { uploadSave(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            romm.during?.also { romm.during = null }?.invoke()
            romm.upload(thirdArg(), nameOf(arg(6)), bytesOf(arg(6)), arg(7))
        }
    }

    /** The game's file: one its console's built-in core plays, unless a test says otherwise. */
    private var romName: String? = null
    private val rom get() = File(storage, "Games/$platform/" + (romName ?: "Game.${if (platform == "psp" || platform == "ngc" || platform == "wii") "iso" else "chd"}"))

    /** Games whose download was deleted, and those with a file of their own. */
    private val notDownloaded = mutableSetOf<Long>()
    /** What Settings' count of the games that can't be synced goes by. */
    private val downloaded = MutableStateFlow(listOf(7L))
    private val switched = MutableStateFlow(false)
    private val chosen = MutableStateFlow(emptyMap<String, String>())
    private lateinit var players: GamePlayers
    /** How often all downloads were asked for. */
    private var listed = 0
    private val roms = mutableMapOf<Long, File>()

    /** A fresh launcher process: nothing carried over but what's on disk and in the table. */
    private fun sync() = SaveSync(
        context,
        mockk<RomMSession>(relaxed = true) {
            every { api() } answers { if (signedIn) this@SaveSyncTest.api else null.also { offline.incrementAndGet() } }
            coEvery { deviceId() } returns "device"
        },
        mockk<DownloadDao> {
            every { all() } answers {
                listed++
                downloaded.map { ids -> ids.map { DownloadEntity(it, "Game", platform, DownloadState.INSTALLED, path = (roms[it] ?: rom).path, queuedAt = 0) } }
            }
            coEvery { this@mockk.get(any<Long>()) } answers {
                firstArg<Long>().takeIf { it !in notDownloaded }?.let { DownloadEntity(it, "Game", platform, DownloadState.INSTALLED, path = (roms[it] ?: rom).path, queuedAt = 0) }
            }
        },
        mockk<LibraryDao> {
            // 7 and 8 are in the library; any other game no longer is.
            coEvery { game(any()) } answers {
                firstArg<Long>().takeIf { it == 7L || it == 8L }?.let { rom ->
                    mockk<GameEntity>(relaxed = true) { every { id } returns rom; every { name } returns "Game $rom"; every { platformSlug } returns platform }
                }
            }
        },
        mockk<SessionTracker> { every { ended } returns this@SaveSyncTest.ended; every { dropped } returns this@SaveSyncTest.dropped },
        shizuku,
        rows,
        mockk<PlayerSettings> { coEvery { isEnabled() } answers { builtIn }; every { enabled } answers { switched }; every { coreChoice } answers { chosen } },
        TestMode(context),
        mockk<BuiltInPlayer> { every { game } returns running },
        mockk<PlaySessionDao> { coEvery { open() } answers { playing?.let { PlaySessionEntity(romId = it, emulatorPackage = "player", startedAt = 0) } } },
        GamePlayers(File(context.filesDir, "tuning")).also { it.set(7, ownChoice); players = it },
    ).also { launchers += it }

    /** The launchers a test started, and what it set going itself beside them. */
    private val launchers = java.util.concurrent.ConcurrentLinkedQueue<SaveSync>()
    private var background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Ends their work and waits until it has ended. A launcher's goes on as long as its process does,
     * so a test's last sync would still write its notes while the folder is emptied, or after.
     */
    private fun endWork() = runBlocking {
        val scope = SaveSync::class.java.getDeclaredField("scope").apply { isAccessible = true }
        val jobs = (launchers.map { scope.get(it) as CoroutineScope } + background).map { it.coroutineContext.job }
        jobs.forEach { it.cancel() }
        withTimeout(10_000) { jobs.joinAll() }
        launchers.clear()
        background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @Before
    fun clean() {
        after()
        rom.apply { parentFile!!.mkdirs() }.writeText("rom")
        File(storage, "ppsspp/PSP/SAVEDATA").mkdirs()
    }

    @After
    fun after() {
        endWork()
        CoreCatalog.choice = emptyMap()
        storage.walkTopDown().filter { it.isDirectory }.forEach { it.setWritable(true) }
        storage.listFiles()?.forEach { it.deleteRecursively() }
        context.filesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private val save = File(storage, "ppsspp/PSP/SAVEDATA/ABCD00001/DATA.BIN")
    private val path = "PSP/SAVEDATA/ABCD00001/DATA.BIN"
    private fun write(file: File, text: String) {
        file.apply { parentFile!!.mkdirs() }.writeText(text)
        file.setLastModified(tick().toEpochMilli())
    }
    private fun backups(): List<String> = File(storage, "Genkan/save-backups").walkTopDown().filter { it.isFile }.map { it.readText() }.toList()

    @Test
    fun `a save Genkan hadn't learned is kept, archived and made a conflict, never written over`() = runBlocking {
        write(save, "NEW 40 HOURS")
        romm.put(zip(path to "old 2 hours"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("NEW 40 HOURS", save.readText())
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        assertNotNull(sync.conflictAt(7))
        // Known for the game's from now on, and a copy of it in RomM, outside the slot.
        assertEquals(listOf(path), rows.paths(7, "ppsspp"))
        assertEquals(listOf<String?>(null), uploads.map { it.slot })
        assertEquals("NEW 40 HOURS", unzip(uploads.single().bytes)[path])
    }

    @Test
    fun `a save Genkan hadn't learned that is the same as RomM's is learned, with no conflict`() = runBlocking {
        write(save, "same")
        romm.put(zip(path to "same"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertNull(sync.conflictAt(7))
        assertTrue(sync.status.value[7] is SaveStatus.Synced)
        assertEquals(listOf(path), rows.paths(7, "ppsspp"))
    }

    @Test
    fun `choosing RomM's save on a watched console puts it in place, this device's backed up first`() = runBlocking {
        write(save, "here")
        romm.put(zip(path to "there"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("there", save.readText())
        assertEquals(listOf("here"), backups())
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `choosing this device's save on a watched console makes it the slot's newest`() = runBlocking {
        write(save, "here")
        romm.put(zip(path to "there"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
        assertEquals("here", save.readText())
        uploads.last().let {
            assertEquals(SaveSync.SLOT, it.slot)
            assertEquals(true, it.overwrite)
            assertEquals("here", unzip(it.bytes)[path])
        }
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `a conflict waits for the choice whatever RomM says next, and archives the same save once`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "there"))
        write(save, "here")
        val sync = sync()
        sync.sync(7, atStart = true)
        assertNotNull(sync.conflictAt(7))
        sync.sync(7, atStart = true)
        // RomM would send down what another device played since.
        romm.put(zip(path to "there, later"))
        sync.sync(7, atStart = true)
        sync().sync(7, atStart = true)
        assertEquals("here", save.readText())
        assertEquals(1, uploads.size)
        assertNotNull(sync.conflictAt(7))
        assertTrue("still shown", sync.status.value[7] is SaveStatus.Conflict)
        // Played on: the new save is archived too, still outside the slot.
        write(save, "here, later")
        sync.sync(7, atStart = true)
        assertEquals(listOf<String?>(null, null), uploads.map { it.slot })
        // The same on both sides: nothing left to choose.
        write(save, "there, later")
        sync.sync(7, atStart = true)
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `a learned file gone is a conflict to settle, never an error for good nor an upload without it`() = runBlocking {
        val other = "PSP/SAVEDATA/ABCD00002/DATA.BIN"
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7), SaveFileEntity("ppsspp", other, 7)))
        romm.put(zip(path to "both", other to "both"), synced = true)
        write(save, "still here")
        val sync = sync()
        sync.sync(7, atStart = true)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        assertEquals(listOf<String?>(null), uploads.map { it.slot })
        // Deleted in the game, the player knows: what's here is the save from now on.
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
        assertEquals(mapOf(path to "still here"), unzip(uploads.last().bytes))
        write(save, "played on")
        sync.sync(7, atStart = true)
        assertEquals(listOf(null, SaveSync.SLOT, SaveSync.SLOT), uploads.map { it.slot })
    }

    @Test
    fun `a save learned in Dolphin's app comes down to the built-in player, whose folder has none yet`() = runBlocking {
        platform = "ngc"
        builtIn = true
        val gci = "GC/JAP/Card A/01-ABCJ-save.gci"
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        romm.put(zip(gci to "played in the app"), synced = true)
        sync().sync(7, atStart = true)
        // RomM is told there's none here, so a blank one is never sent as newer.
        assertTrue(asked.single().saves.isEmpty())
        assertEquals("played in the app", File(storage, "Genkan/saves/dolphin/User/$gci").readText())
    }

    @Test
    fun `what a play made is learned though the launcher was ended meanwhile, and RomM is away`() = runBlocking {
        sync().beforeLaunch(7, platform)
        write(save, "made by the play")
        signedIn = false
        sync().start()
        ended.subscriptionCount.let { count -> withTimeout(5_000) { while (count.value == 0) delay(10) } }
        ended.emit(SessionTracker.Ended(7, "org.ppsspp.ppsspp"))
        withTimeout(5_000) { while (rows.paths(7, "ppsspp").isEmpty()) delay(10) }
        assertEquals(listOf(path), rows.paths(7, "ppsspp"))
    }

    @Test
    fun `a sync in the middle of a play learns nothing and keeps the note for its end`() = runBlocking {
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        write(save, "made later in the play")
        sync.start()
        withTimeout(5_000) { while (ended.subscriptionCount.value == 0) delay(10) }
        ended.emit(SessionTracker.Ended(7, "org.ppsspp.ppsspp"))
        withTimeout(5_000) { while (rows.paths(7, "ppsspp").isEmpty()) delay(10) }
    }

    @Test
    fun `a single file from RomM goes under the name the emulator looks for, not RomM's dated one`() = runBlocking {
        platform = "dc"
        builtIn = true
        romm.put("vmu".toByteArray(), "Game.A1$tag.bin")
        sync().sync(7, atStart = true)
        assertEquals("vmu", File(storage, "Genkan/saves/flycast/Game.A1.bin").readText())
        assertFalse(File(storage, "Genkan/saves/flycast/Game.A1$tag.bin").exists())
    }

    private val tag = " [2026-01-02_03-04-05]"

    /** A download under the name RomM gives a save in a slot, for a game with [learned] files: where it must land. */
    private fun dated(slug: String, name: String, bytes: ByteArray, learned: List<String>, lands: String, text: String) = runBlocking {
        platform = slug
        builtIn = slug != "psp"
        val emulator = mapOf("dc" to "flycast", "psp" to "ppsspp").getOrDefault(slug, "dolphin")
        rows.claim(learned.map { SaveFileEntity(emulator, it, 7) })
        romm.put(bytes, name)
        sync().sync(7, atStart = true)
        assertEquals(text, File(storage, lands).readText())
        assertTrue(storage.walkTopDown().none { tag in it.name })
        assertTrue(rows.paths(7, emulator).none { tag in it })
    }

    @Test
    fun `a learned VMU's dated save goes over the VMU`() {
        write(File(storage, "Genkan/saves/flycast/Game.A1.bin"), "here")
        romm.put("here".toByteArray(), synced = true)
        dated("dc", "Game.A1$tag.bin", "there".toByteArray(), listOf("flycast/Game.A1.bin"), "Genkan/saves/flycast/Game.A1.bin", "there")
        assertEquals(listOf("here"), backups())
    }

    @Test
    fun `a GameCube, a Wii and a PSP save's dated zip puts its files where they belong`() {
        val gci = "GC/JAP/Card A/01-ABCJ-save.gci"
        dated("ngc", "Game$tag.zip", zip(gci to "cube"), listOf(gci), "Genkan/saves/dolphin/User/$gci", "cube")
        clean()
        val wii = "Wii/title/00010000/41424344/data/save.bin"
        dated("wii", "Game$tag.zip", zip(wii to "wii"), emptyList(), "Genkan/saves/dolphin/User/$wii", "wii")
        clean()
        dated("psp", "Game$tag.zip", zip(path to "psp"), emptyList(), "ppsspp/$path", "psp")
    }

    @Test
    fun `RomM's dated save, chosen for a conflict, goes over the VMU`() = runBlocking {
        platform = "dc"
        builtIn = true
        val vmu = File(storage, "Genkan/saves/flycast/Game.A1.bin")
        write(vmu, "here")
        romm.put("there".toByteArray(), "Game.A1$tag.bin")
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("here", vmu.readText())
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("there", vmu.readText())
    }

    @Test
    fun `a file an earlier version put under RomM's dated name isn't taken for the game's save`() = runBlocking {
        platform = "dc"
        builtIn = true
        rows.claim(listOf(SaveFileEntity("flycast", "flycast/Game.A1$tag.bin", 7), SaveFileEntity("flycast", "flycast/Game.A1.bin", 7)))
        write(File(storage, "Genkan/saves/flycast/Game.A1$tag.bin"), "never read by the emulator")
        write(File(storage, "Genkan/saves/flycast/Game.A1.bin"), "the game's")
        sync().sync(7, atStart = true)
        assertEquals("the game's", uploads.single().bytes.decodeToString())
    }

    private val user = File(storage, "Genkan/saves/dolphin/User")
    private val wiiSave = "Wii/title/00010000/41424344/data/save.bin"
    private val playRec = "Wii/title/00000001/00000002/data/play_rec.dat"
    private val setting = "Wii/title/00000001/00000002/data/setting.txt"

    private fun wii() {
        platform = "wii"
        builtIn = true
    }

    @Test
    fun `Dolphin's own files are no save - learned, here and in RomM alike`() = runBlocking {
        wii()
        // Learned by an earlier version in Dolphin's app; another game ran in the built-in one.
        rows.claim(listOf(wiiSave, playRec, setting).map { SaveFileEntity("dolphin", it, 7) })
        write(File(user, playRec), "another game's play")
        write(File(user, setting), "this one's serial")
        romm.put(zip(wiiSave to "the save", playRec to "old", setting to "old"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertTrue(asked.single().saves.isEmpty())
        assertTrue(uploads.isEmpty())
        assertEquals("the save", File(user, wiiSave).readText())
        assertEquals("another game's play", File(user, playRec).readText())
        assertEquals("this one's serial", File(user, setting).readText())
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `the same Wii save after a reinstall is no conflict over Dolphin's own files`() = runBlocking {
        wii()
        write(File(user, wiiSave), "the save")
        write(File(user, playRec), "here")
        romm.put(zip(wiiSave to "the save", playRec to "there"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertNull(sync.conflictAt(7))
        assertEquals(listOf(wiiSave), rows.paths(7, "dolphin"))
        assertEquals("here", File(user, playRec).readText())
    }

    @Test
    fun `a save in RomM of nothing but Dolphin's own files puts nothing in place`() = runBlocking {
        wii()
        romm.put(zip(playRec to "there"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertFalse(File(user, playRec).exists())
        assertTrue(sync.status.value[7] is SaveStatus.Synced)
    }

    @Test
    fun `a save that becomes known by a conflict is all of its files, the same and the extra ones too`() = runBlocking {
        val folder = "PSP/SAVEDATA/ABCD00001"
        write(save, "here")
        write(File(storage, "ppsspp/$folder/KEYS.BIN"), "same")
        write(File(storage, "ppsspp/$folder/ICON0.PNG"), "only here")
        write(File(storage, "ppsspp/PSP/SAVEDATA/OTHER0001/DATA.BIN"), "another game's")
        romm.put(zip(path to "there", "$folder/KEYS.BIN" to "same"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
        val whole = mapOf(path to "here", "$folder/KEYS.BIN" to "same", "$folder/ICON0.PNG" to "only here")
        assertEquals(listOf(whole, whole), uploads.map { unzip(it.bytes) })
    }

    @Test
    fun `a file of another game's is never written over, and is no conflict to come back for ever`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 8)))
        write(save, "the other game's")
        romm.put(zip(path to "there"))
        val sync = sync()
        sync.sync(7, atStart = true)
        sync.sync(7, atStart = true)
        assertNull(sync.conflictAt(7))
        assertEquals(0, sync.counts.value.waiting)
        assertTrue((sync.status.value[7] as SaveStatus.NotSynced).reason.contains("same file"))
        // Nor when asked for by name.
        assertEquals(SaveSync.Settled.ANOTHER_GAMES, sync.resolve(7, keepDevice = false))
        assertEquals("the other game's", save.readText())
        assertEquals(8L, rows.owner("ppsspp", path))
        assertTrue(uploads.isEmpty())
    }

    @Test
    fun `a game started again before its last play was learned from loses nothing of that play`() = runBlocking {
        val sync = sync()
        sync.beforeLaunch(7, platform)
        write(save, "made by the first play")
        sync.beforeLaunch(7, platform)
        assertEquals(listOf(path), rows.paths(7, "ppsspp"))
    }

    @Test
    fun `a play is learned from at once, though another game's sync holds the line`() = runBlocking<Unit> {
        val slow = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { api.negotiateSync(any()) } coAnswers { slow.await(); error("offline") }
        val sync = sync()
        sync.beforeLaunch(7, platform)
        background.launch { sync.sync(7, atStart = true) }
        write(save, "made by the play")
        sync.start()
        withTimeout(5_000) { while (ended.subscriptionCount.value == 0) delay(10) }
        ended.emit(SessionTracker.Ended(7, "org.ppsspp.ppsspp"))
        withTimeout(5_000) { while (rows.paths(7, "ppsspp").isEmpty()) delay(10) }
        slow.complete(Unit)
    }

    @Test
    fun `a save begun from nothing while its own was with the other player is a conflict, not RomM's newest`() = runBlocking {
        platform = "ngc"
        builtIn = true
        val gci = "GC/JAP/Card A/01-ABCJ-save.gci"
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        romm.put(zip(gci to "played in the app"), synced = true)
        // RomM away at the start: the game makes a blank one of the same name.
        val sync = sync()
        sync.beforeLaunch(7, platform)
        write(File(user, gci), "blank")
        sync().sync(7, atStart = true)
        assertEquals(listOf<String?>(null), uploads.map { it.slot })
        assertEquals(SaveSync.Settled.DONE, sync().resolve(7, keepDevice = false))
        assertEquals("played in the app", File(user, gci).readText())
        // Settled: the next play goes up as ever.
        write(File(user, gci), "played on")
        sync().sync(7, atStart = true)
        assertEquals(listOf(null, SaveSync.SLOT), uploads.map { it.slot })
    }

    @Test
    fun `a save begun anew with none in RomM goes up, and so does the next`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7), SaveFileEntity("ppsspp", "PSP/SAVEDATA/GONE00001/DATA.BIN", 7)))
        val sync = sync()
        sync.beforeLaunch(7, platform)
        write(save, "begun anew")
        sync.sync(7, atStart = true)
        write(save, "played on")
        sync.sync(7, atStart = true)
        assertEquals(listOf<String?>(SaveSync.SLOT, SaveSync.SLOT), uploads.map { it.slot })
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `conflicts kept by an earlier version don't hold a game's save back`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "here")
        File(context.filesDir, SyncLedger.FILE).apply { parentFile!!.mkdirs() }.writeText("""{"conflicts":{"7":1234},"pending":[9]}""")
        sync().sync(7, atStart = true)
        assertEquals(listOf<String?>(SaveSync.SLOT), uploads.map { it.slot })
        assertEquals(setOf(9L), SyncLedger(File(context.filesDir, SyncLedger.FILE)).pending())
    }

    @Test
    fun `a conflict clears when both hold the same, though RomM's answer carries no hash`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "there"))
        write(save, "here")
        val sync = sync()
        sync.sync(7, atStart = true)
        assertNotNull(sync.conflictAt(7))
        write(save, "there")
        romm.untracked = true
        sync.sync(7, atStart = true)
        assertNull(sync.conflictAt(7))
    }

    /** What's in RomM's slot now: its newest save's files. */
    private fun newest(): Map<String, String> = unzip(romm.newest()!!.bytes)

    /** A play: the save folders noted, [change]d, and the end of it told. */
    private suspend fun play(sync: SaveSync, change: () -> Unit) {
        sync.beforeLaunch(7, platform)
        change()
        // The next start learns from a play whose end wasn't told yet.
        sync.beforeLaunch(7, platform)
    }

    @Test
    fun `a save whose download broke off isn't taken for received, and a blank one never replaces it`() = runBlocking {
        romm.put(zip(path to "the save"))
        val sync = sync()
        romm.cutDownload = true
        sync.sync(7, atStart = true)
        play(sync) { write(save, "blank") }
        sync.sync(7, atStart = true)
        assertEquals(mapOf(path to "the save"), newest())
        assertNotNull(sync.conflictAt(7))
        assertEquals("blank", save.readText())
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("the save", save.readText())
    }

    @Test
    fun `nor does the built-in player's own battery save after a download that broke off`() = runBlocking {
        platform = "psx"
        builtIn = true
        val srm = File(storage, "Genkan/saves/pcsx_rearmed/Game.srm")
        romm.put("the save".toByteArray(), "Game.srm")
        val sync = sync()
        romm.cutDownload = true
        sync.sync(7, atStart = true)
        write(srm, "blank")
        sync.sync(7, atStart = true)
        assertEquals("the save", romm.newest()!!.bytes.decodeToString())
        assertNotNull(sync.conflictAt(7))
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("the save", srm.readText())
    }

    private val second = File(storage, "ppsspp/PSP/SAVEDATA/ABCD00002/DATA.BIN")
    private val secondPath = "PSP/SAVEDATA/ABCD00002/DATA.BIN"

    @Test
    fun `a restore that failed halfway is put back, and RomM's comes down the next time`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7), SaveFileEntity("ppsspp", secondPath, 7)))
        write(save, "old")
        write(second, "old")
        romm.put(zip(path to "old", secondPath to "old"), synced = true)
        val new = mapOf(path to "new", secondPath to "new")
        romm.put(zip(path to "new", secondPath to "new"))
        second.parentFile!!.setWritable(false)
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals(listOf("old", "old"), listOf(save, second).map { it.readText() })
        assertTrue(sync.status.value[7] is SaveStatus.Failed)
        second.parentFile!!.setWritable(true)
        sync.sync(7, atStart = true)
        assertEquals(new, newest())
        assertEquals(listOf("new", "new"), listOf(save, second).map { it.readText() })
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `an upload RomM refuses for a newer save of another device's is a conflict to settle`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "another device's"))
        write(save, "here")
        val sync = sync()
        sync.sync(7, atStart = true)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        assertEquals(0, sync.counts.value.waiting)
        assertEquals(mapOf(path to "another device's"), newest())
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
        assertEquals(mapOf(path to "here"), newest())
    }

    private val gci = "GC/JAP/Card A/01-ABCJ-save.gci"

    /** v1 synced from the built-in player, then v2 from Dolphin's app on this same device; the built-in one's copy, still v1. */
    private suspend fun playedInBoth(): File {
        platform = "ngc"
        builtIn = true
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        val here = File(user, gci)
        write(here, "v1")
        sync().sync(7, atStart = false)
        romm.put(zip(gci to "v2"), synced = true)
        return here
    }

    @Test
    fun `back to a player whose folder has an older copy, RomM's newer one comes down before the play`() = runBlocking {
        val v1 = playedInBoth()
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("v2", v1.readText())
        assertEquals(listOf("v1"), backups())
        assertNull(sync.conflictAt(7))
        sync.sync(7, atStart = true)
        assertEquals("settled, not fetched at every sync", listOf("v1"), backups())
    }

    @Test
    fun `what's left of another game's save folder is never claimed nor sent as this game's`() = runBlocking {
        val folder = "PSP/SAVEDATA/ABCD00001"
        // An earlier version learned only the file that changed.
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 8)))
        write(save, "the other game's")
        write(File(storage, "ppsspp/$folder/ICON0.PNG"), "icon")
        val sync = sync()
        play(sync) { write(save, "played in this one"); write(second, "this one's own") }
        assertEquals(listOf(secondPath), rows.paths(7, "ppsspp"))
        sync.sync(7, atStart = true)
        assertEquals("this one's own", uploads.single().bytes.let { unzip(it) }[secondPath])
        assertEquals(setOf(secondPath), newest().keys)
    }

    @Test
    fun `a conflict never takes over the rest of another game's save folder`() = runBlocking {
        val icon = "PSP/SAVEDATA/ABCD00001/ICON0.PNG"
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 8)))
        write(save, "the other game's")
        write(File(storage, "ppsspp/$icon"), "here")
        romm.put(zip(icon to "there"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertTrue(rows.paths(7, "ppsspp").isEmpty())
        assertNull(sync.conflictAt(7))
        assertTrue((sync.status.value[7] as SaveStatus.NotSynced).reason.contains("Game 8"))
        assertEquals("here", File(storage, "ppsspp/$icon").readText())
        assertTrue(uploads.isEmpty())
        assertTrue("nothing replaced, no copy kept", backups().isEmpty())
    }

    @Test
    fun `a play that changed one file of a save folder is learned as the whole folder`() = runBlocking {
        val keys = "PSP/SAVEDATA/ABCD00001/KEYS.BIN"
        write(save, "before")
        write(File(storage, "ppsspp/$keys"), "unchanged")
        play(sync()) { write(save, "after") }
        assertEquals(listOf(path, keys), rows.paths(7, "ppsspp"))
    }

    @Test
    fun `a first restore that failed leaves none of it behind`() = runBlocking {
        second.parentFile!!.mkdirs()
        second.parentFile!!.setWritable(false)
        romm.put(zip(path to "new", secondPath to "new"))
        sync().sync(7, atStart = true)
        assertEquals(listOf(false, false), listOf(save, second).map { it.isFile })
        second.parentFile!!.setWritable(true)
        sync().sync(7, atStart = true)
        assertEquals(listOf("new", "new"), listOf(save, second).map { it.readText() })
        assertEquals(listOf(path, secondPath), rows.paths(7, "ppsspp"))
    }

    @Test
    fun `a save that can't be backed up is never written over`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "the only copy")
        romm.put(zip(path to "the only copy"), synced = true)
        romm.put(zip(path to "newer"))
        // No folder can be made where a file is.
        write(File(storage, "Genkan/save-backups"), "")
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("the only copy", save.readText())
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Failed)
        assertEquals("tried again later", 1, SyncLedger(File(context.filesDir, SyncLedger.FILE)).pending().size)
    }

    @Test
    fun `a launch that came to nothing claims nothing that changes later`() = runBlocking {
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.notPlayed(7)
        write(save, "another game's, started outside Genkan")
        sync.beforeLaunch(7, platform)
        assertTrue(rows.paths(7, "ppsspp").isEmpty())
    }

    @Test
    fun `a session too short to be a play claims nothing that changes later`() = runBlocking {
        val sync = sync()
        sync.start()
        withTimeout(5_000) { while (dropped.subscriptionCount.value == 0) delay(10) }
        sync.beforeLaunch(7, platform)
        val note = File(context.filesDir, "${SnapshotStore.FOLDER}/7.txt")
        assertTrue(note.isFile)
        dropped.emit(7)
        withTimeout(5_000) { while (note.isFile) delay(10) }
        write(save, "another game's, started outside Genkan")
        sync.beforeLaunch(7, platform)
        assertTrue(rows.paths(7, "ppsspp").isEmpty())
    }

    @Test
    fun `started without its save, it's a question in that player's folder and not in the other's`() = runBlocking {
        // Away at the start in the built-in player, which has none of it.
        platform = "ngc"
        builtIn = true
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        val ledger = SyncLedger(File(context.filesDir, SyncLedger.FILE))
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.notPlayed(7)
        assertTrue(ledger.startedWithout(7, user.path))
        assertFalse(ledger.startedWithout(7, File(storage, "Android/data/org.dolphinemu.dolphinemu/files").path))
        // In step there: no question is left.
        romm.put(zip(gci to "the save"), synced = true)
        sync.sync(7, atStart = true)
        assertFalse(ledger.startedWithout(7, user.path))
        write(File(user, gci), "the save, played on")
        sync.sync(7, atStart = false)
        assertNull(sync.conflictAt(7))
        assertEquals(mapOf(gci to "the save, played on"), newest())
    }

    @Test
    fun `a file of a game no longer in the library is nobody's`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 99)))
        write(save, "here")
        romm.put(zip(path to "there"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertNotNull("${sync.status.value[7]}", sync.conflictAt(7))
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
        assertEquals(mapOf(path to "here"), newest())
        assertEquals(7L, rows.owner("ppsspp", path))
    }

    private fun learnedSave(text: String) = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, text)
        romm.put(zip(path to text), synced = true)
        romm.put(zip(path to "other device"))
    }

    @Test
    fun `a game left open in the player keeps its save until it's closed, then gets RomM's at the next start`() = runBlocking {
        learnedSave("start")
        running.value = mockk(relaxed = true) { every { romId } returns 7 }
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("start", save.readText())
        assertTrue((sync.status.value[7] as SaveStatus.Synced).what.contains("at the next start"))
        assertEquals(0, sync.counts.value.waiting)
        running.value = null
        sync.sync(7, atStart = false)
        assertEquals("closed, but not starting", "start", save.readText())
        sync.sync(7, atStart = true)
        assertEquals("other device", save.readText())
        assertEquals(listOf("start"), backups())
    }

    @Test
    fun `a play in an emulator app is never synced under when the network comes back`() = runBlocking {
        learnedSave("start")
        SyncLedger(File(context.filesDir, SyncLedger.FILE)).markPending(7, waiting = true)
        playing = 7
        val sync = sync()
        sync.retryPending()
        assertTrue(asked.isEmpty())
        assertEquals("start", save.readText())
        playing = null
        sync.retryPending()
        assertEquals("a retry never writes into the folder", "start", save.readText())
        assertTrue(asked.isNotEmpty())
        sync.sync(7, atStart = true)
        assertEquals("other device", save.readText())
    }

    @Test
    fun `an answer that comes after the game began to start waits`() = runBlocking {
        learnedSave("start")
        val sync = sync()
        sync.gameStarting(7)
        sync.sync(7, atStart = true)
        assertEquals("start", save.readText())
        sync.gameStarted(7)
        sync.sync(7, atStart = true)
        assertEquals("other device", save.readText())
    }

    @Test
    fun `a game that starts while RomM's save is on its way down keeps its own`() = runBlocking {
        learnedSave("start")
        val sync = sync()
        romm.duringDownload = { runBlocking { sync.gameStarting(7) } }
        sync.sync(7, atStart = true)
        assertEquals("start", save.readText())
        assertTrue((sync.status.value[7] as SaveStatus.Synced).what.contains("at the next start"))
    }

    @Test
    fun `an open game's own save still goes up`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "before"), synced = true)
        write(save, "start")
        playing = 7
        sync().sync(7, atStart = true)
        assertEquals(SaveSync.SLOT, uploads.single().slot)
    }

    @Test
    fun `RomM's save chosen under an open game asks to close it first`() = runBlocking {
        learnedSave("start")
        write(save, "here")
        val sync = sync()
        sync.sync(7, atStart = true)
        playing = 7
        assertEquals(SaveSync.Settled.GAME_OPEN, sync.resolve(7, keepDevice = false))
        assertEquals("here", save.readText())
        assertNotNull(sync.conflictAt(7))
    }

    /** A start of the game while RomM can't be reached: noted, its sync failed, its game running. */
    private suspend fun startOffline(sync: SaveSync) {
        signedIn = false
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        SyncLedger(File(context.filesDir, SyncLedger.FILE)).markPending(7, waiting = true)
        signedIn = true
    }

    @Test
    fun `the network back in the middle of a play brings nothing down, and the blank save is a question`() = runBlocking {
        platform = "ngc"
        builtIn = true
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        romm.put(zip(gci to "the save"), synced = true)
        val sync = sync()
        startOffline(sync)
        sync.retryPending()
        assertFalse(File(user, gci).exists())
        write(File(user, gci), "blank, from the running game")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "the save"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `the same for the built-in player's own battery save, had by this device before`() = runBlocking {
        platform = "psx"
        builtIn = true
        val srm = File(storage, "Genkan/saves/pcsx_rearmed/Game.srm")
        romm.put("the save".toByteArray(), "Game.srm", synced = true)
        val sync = sync()
        startOffline(sync)
        sync.retryPending()
        assertFalse(srm.exists())
        write(srm, "blank, from the running game")
        sync.sync(7, atStart = false)
        assertEquals("the save", romm.newest()!!.bytes.decodeToString())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `an older save played on from an offline start never replaces another device's newer one`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "v1")
        val sync = sync()
        sync.sync(7, atStart = false)
        romm.put(zip(path to "v2"))
        startOffline(sync)
        sync.retryPending()
        assertEquals("v1", save.readText())
        write(save, "v1, played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(path to "v2"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a save made while the one before was still going up is never replaced by it`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "play 1")
        romm.during = { write(save, "play 2") }
        val sync = sync()
        sync.sync(7, atStart = false)
        assertEquals(mapOf(path to "play 1"), newest())
        sync.sync(7, atStart = true)
        assertEquals("play 2", save.readText())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `RomM's save with an older time than the one here is a question, though the one here was in step`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "v1")
        romm.put(zip(path to "v1"), synced = true)
        val sync = sync()
        sync.sync(7, atStart = true)
        romm.put(zip(path to "v2"))
        save.setLastModified(System.currentTimeMillis() + 86_400_000)
        sync.sync(7, atStart = true)
        assertEquals("v1", save.readText())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a save that changes while RomM's is on its way down is never replaced by it`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "v1")
        romm.put(zip(path to "v1"), synced = true)
        romm.put(zip(path to "v2"))
        romm.duringDownload = { write(save, "just made") }
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("just made", save.readText())
        sync.sync(7, atStart = true)
        assertEquals("just made", save.readText())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a backup put back by hand with its old date is never replaced unasked`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "the backup")
        val sync = sync()
        sync.sync(7, atStart = false)
        val old = save.lastModified()
        write(save, "now")
        sync.sync(7, atStart = false)
        write(save, "the backup")
        save.setLastModified(old)
        sync.sync(7, atStart = true)
        assertEquals("the backup", save.readText())
        assertNotNull(sync.conflictAt(7))
        assertTrue(sync.resolve(7, keepDevice = true) == SaveSync.Settled.DONE)
        assertEquals(mapOf(path to "the backup"), newest())
    }

    @Test
    fun `an older copy in the other player's folder, played on offline, is a question`() = runBlocking {
        val v1 = playedInBoth()
        val sync = sync()
        startOffline(sync)
        write(v1, "v1, played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "v2"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    /** As [playedInBoth], but by an earlier version, which noted nothing. */
    private suspend fun fromAnEarlierVersion(): File = playedInBoth().also { File(context.filesDir, SyncLedger.FILE).delete() }

    @Test
    fun `an older copy from before Genkan kept note, played on offline, is a question`() = runBlocking {
        val v1 = fromAnEarlierVersion()
        val sync = sync()
        startOffline(sync)
        write(v1, "v1, played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "v2"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a copy RomM never had, where only the other player was ever in step, is a question when played on`() = runBlocking {
        platform = "ngc"
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        romm.put(zip(gci to "v2"), synced = true)
        SyncLedger(File(context.filesDir, SyncLedger.FILE))
            .setInStep(7, File(storage, "Android/data/org.dolphinemu.dolphinemu/files").path, SyncLedger.InStep("v2", "v2"))
        // The built-in player's, from before any of it was noted or sent.
        builtIn = true
        write(File(user, gci), "its own")
        val sync = sync()
        startOffline(sync)
        write(File(user, gci), "its own, played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "v2"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `an older copy from before Genkan kept note gives way to RomM's, as RomM has it too`() = runBlocking {
        val v1 = fromAnEarlierVersion()
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("v2", v1.readText())
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `an ordinary game's play from before Genkan kept note goes up, with no question`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "in step")
        romm.put(zip(path to "in step"), synced = true)
        val sync = sync()
        startOffline(sync)
        write(save, "played on")
        sync.sync(7, atStart = false)
        assertNull(sync.conflictAt(7))
        assertEquals(mapOf(path to "played on"), newest())
    }

    @Test
    fun `left with Home before its first save, the blank it makes later is still a question`() = runBlocking {
        platform = "ngc"
        builtIn = true
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        romm.put(zip(gci to "the save"), synced = true)
        val sync = sync()
        sync.start()
        withTimeout(5_000) { while (ended.subscriptionCount.value == 0) delay(10) }
        startOffline(sync)
        // Home: the play ends for Genkan, with nothing made yet.
        val note = File(context.filesDir, "${SnapshotStore.FOLDER}/7.txt")
        ended.emit(SessionTracker.Ended(7, context.packageName))
        withTimeout(5_000) { while (note.isFile) delay(10) }
        // Back through recents, it saves.
        write(File(user, gci), "blank")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "the save"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a file another game had, gone from the device, stops nothing`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 8)))
        romm.put(zip(path to "this game's"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("this game's", save.readText())
        assertEquals(7L, rows.owner("ppsspp", path))
    }

    @Test
    fun `a save RomM couldn't be told of is a failed sync, tried again`() = runBlocking {
        romm.put(zip(path to "the save"))
        romm.loseConfirm = true
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("the save", save.readText())
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Failed)
        assertEquals(1, sync.counts.value.waiting)
        sync.retryPending()
        assertEquals(0, sync.counts.value.waiting)
        write(save, "played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(path to "played on"), newest())
    }

    @Test
    fun `a Wii save whose copy in RomM still has Dolphin's own files is in step, with no question`() = runBlocking {
        wii()
        rows.claim(listOf(SaveFileEntity("dolphin", wiiSave, 7)))
        write(File(user, wiiSave), "the save")
        romm.put(zip(wiiSave to "the save", playRec to "old"), synced = true)
        val sync = sync()
        sync.sync(7, atStart = true)
        sync.sync(7, atStart = true)
        assertNull(sync.conflictAt(7))
        assertTrue(uploads.isEmpty())
        assertTrue(backups().isEmpty())
        // Played on, it goes up, without them.
        write(File(user, wiiSave), "played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(wiiSave to "played on"), newest())
    }

    @Test
    fun `another device's archived save never stands in the way of this one's`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "there"))
        write(save, "here")
        val sync = sync()
        sync.sync(7, atStart = true)
        // The other device is in conflict over the game too, and its save has the same name.
        romm.archivedElsewhere("Game.zip", zip(path to "the other's"))
        romm.archivedElsewhere("DATA.BIN", zip(path to "the other's"))
        write(save, "here, played on")
        sync.sync(7, atStart = false)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        assertEquals(0, sync.counts.value.waiting)
        val archived = romm.archive().values.map { unzip(it).values.single() }
        assertEquals(setOf("here", "here, played on", "the other's"), archived.toSet())
        for (ending in listOf("", "-latest")) {
            assertTrue("${romm.archive().keys}", romm.archive().keys.count { it.matches(Regex("Game-\\d{8}-\\d{6}-[0-9a-f]{8}$ending\\.zip")) } == 1)
        }
    }

    @Test
    fun `a conflict left alone for many plays leaves two archives - the save it began with and the latest`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "there"))
        write(save, "here")
        sync().sync(7, atStart = true)
        repeat(5) {
            write(save, "here, play $it")
            sync().sync(7, atStart = false)
        }
        assertEquals(setOf("here", "here, play 4"), romm.archive().values.map { unzip(it).values.single() }.toSet())
        assertEquals(2, romm.archive().size)
        // The next conflict has its own.
        assertEquals(SaveSync.Settled.DONE, sync().resolve(7, keepDevice = true))
        romm.put(zip(path to "there again"))
        write(save, "here again")
        sync().sync(7, atStart = true)
        assertNotNull(sync().conflictAt(7))
        assertEquals(setOf("here", "here, play 4", "here again"), romm.archive().values.map { unzip(it).values.single() }.toSet())
    }

    @Test
    fun `what fails during a conflict is said beside it, and the choice stays`() = runBlocking {
        conflictInTheApp()
        val reached = shizuku
        shizuku = mockk { coEvery { files() } returns null }
        val sync = sync()
        sync.sync(7, atStart = false)
        fun why() = (sync.status.value[7] as SaveStatus.Conflict).why
        assertTrue("${sync.status.value[7]}", "Shizuku isn't running" in why().orEmpty())
        assertEquals(SaveSync.Settled.FAILED, sync.resolve(7, keepDevice = true))
        assertTrue("${sync.status.value[7]}", "Shizuku isn't running" in why().orEmpty())
        shizuku = reached
        val again = sync()
        again.sync(7, atStart = false)
        assertNull("${again.status.value[7]}", (again.status.value[7] as SaveStatus.Conflict).why)
    }

    @Test
    fun `a conflict stays one to settle when archiving this device's save fails`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "there"))
        write(save, "here")
        val sync = sync()
        romm.refuseArchive = true
        repeat(2) {
            sync.sync(7, atStart = true)
            assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
            assertEquals("tried again later", 1, sync.counts.value.waiting)
        }
        romm.refuseArchive = false
        sync.retryPending()
        assertEquals(0, sync.counts.value.waiting)
        assertEquals(listOf("here"), romm.archive().values.map { unzip(it).values.single() })
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
        assertEquals(mapOf(path to "here"), newest())
    }

    @Test
    fun `an old copy RomM no longer keeps, first played on offline, is a question`() = runBlocking {
        platform = "ngc"
        builtIn = true
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        write(File(user, gci), "from long ago")
        // Played in the emulator's app since, by a version that noted nothing.
        romm.put(zip(gci to "the newest"), synced = true)
        val sync = sync()
        startOffline(sync)
        write(File(user, gci), "from long ago, played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "the newest"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `an older version of RomM's is one by what it holds, though its file has a later date`() = runBlocking {
        val v1 = fromAnEarlierVersion()
        // As a file put there by a download, or copied back by hand, has the time of that.
        write(v1, "v1")
        val sync = sync()
        startOffline(sync)
        write(v1, "v1, played on")
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "v2"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a save not sent yet, newer than RomM's and played on offline, goes up with no question`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "sent"), synced = true)
        write(save, "played, not sent")
        val sync = sync()
        startOffline(sync)
        write(save, "played on")
        sync.sync(7, atStart = false)
        assertNull(sync.conflictAt(7))
        assertEquals(mapOf(path to "played on"), newest())
    }

    @Test
    fun `a first offline play goes up though RomM's copy still has Dolphin's own files`() = runBlocking {
        wii()
        rows.claim(listOf(SaveFileEntity("dolphin", wiiSave, 7)))
        write(File(user, wiiSave), "the save")
        romm.put(zip(wiiSave to "the save", playRec to "old"), synced = true)
        val sync = sync()
        startOffline(sync)
        write(File(user, wiiSave), "played on")
        sync.sync(7, atStart = false)
        assertNull(sync.conflictAt(7))
        assertEquals(mapOf(wiiSave to "played on"), newest())
    }

    @Test
    fun `a game set to its console's app syncs the app's save, not the built-in player's`() = runBlocking {
        platform = "ngc"
        builtIn = true
        ownChoice = CoreCatalog.EXTERNAL
        shizuku = mockk { coEvery { files() } returns app.genkan.privileged.FileService() }
        val app = File(storage, "Android/data/org.dolphinemu.dolphinemu/files/$gci")
        write(File(user, gci), "the built-in player's")
        write(app, "before")
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        val sync = sync()
        play(sync) { write(app, "played in the app") }
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "played in the app"), newest())
        // And RomM's newer one comes down to the app's folder.
        romm.put(zip(gci to "another device's"))
        sync.sync(7, atStart = true)
        assertEquals("another device's", app.readText())
        assertEquals("the built-in player's", File(user, gci).readText())
    }

    @Test
    fun `a game set to the built-in player on a console played by its app syncs the built-in save`() = runBlocking {
        platform = "psx"
        builtIn = true
        CoreCatalog.choice = mapOf(platform to CoreCatalog.EXTERNAL)
        ownChoice = "pcsx_rearmed"
        write(File(storage, "Genkan/saves/pcsx_rearmed/Game.srm"), "the game's")
        sync().sync(7, atStart = false)
        assertEquals("the game's", romm.newest()?.bytes?.decodeToString())
    }

    /** Played in Dolphin's app while another device's newer save came in: a conflict over the app's save. */
    private suspend fun conflictInTheApp(): File {
        platform = "ngc"
        builtIn = true
        shizuku = mockk { coEvery { files() } returns app.genkan.privileged.FileService() }
        val app = File(storage, "Android/data/org.dolphinemu.dolphinemu/files/$gci")
        write(File(user, gci), "v1")
        write(app, "v1")
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        sync().sync(7, atStart = false)
        ownChoice = CoreCatalog.EXTERNAL
        sync().sync(7, atStart = true)
        write(app, "v2, the app's")
        romm.put(zip(gci to "v3, another device's"))
        val sync = sync()
        sync.sync(7, atStart = false)
        assertNotNull(sync.conflictAt(7))
        return app
    }

    @Test
    fun `a conflict over the app's save, answered from the built-in player, keeps the app's`() = runBlocking {
        val app = conflictInTheApp()
        ownChoice = null
        val sync = sync()
        sync.sync(7, atStart = true)
        // The built-in player's own copy was only an old one.
        assertEquals("v3, another device's", File(user, gci).readText())
        File(user, gci).setLastModified(tick().toEpochMilli())
        assertTrue("still to settle: ${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        assertEquals(1, sync.counts.value.conflicts)
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true, sure = true))
        assertEquals(mapOf(gci to "v2, the app's"), newest())
        assertEquals("v2, the app's", app.readText())
        assertNull(sync.conflictAt(7))
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Synced)
        // And comes down to the built-in player's.
        sync.sync(7, atStart = true)
        assertEquals("v2, the app's", File(user, gci).readText())
    }

    @Test
    fun `a conflict in the app never takes a newer save of the built-in player's unasked`() = runBlocking {
        val app = conflictInTheApp()
        ownChoice = null
        val sync = sync()
        // Played on in the built-in player since, all of it sent.
        sync.sync(7, atStart = true)
        play(sync) { write(File(user, gci), "v4, played on") }
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "v4, played on"), newest())
        val shown = sync.status.value[7] as SaveStatus.Conflict
        assertEquals(SavePlayer("the Dolphin app", builtIn = false), shown.player)
        assertNull(shown.newer)
        assertEquals(SaveSync.Settled.NEWER_ELSEWHERE, sync.resolve(7, keepDevice = true, shown.place))
        assertEquals("nothing sent", mapOf(gci to "v4, played on"), newest())
        val asked = sync.status.value[7] as SaveStatus.Conflict
        assertEquals("the built-in player's save here is newer", asked.newer)
        assertEquals(shown.place, asked.place)
        // Sure: the app's it is.
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true, asked.place, sure = true))
        assertEquals(mapOf(gci to "v2, the app's"), newest())
        assertEquals("v2, the app's", app.readText())
    }

    @Test
    fun `newer than the save the conflict began with, though that one was played on since`() = runBlocking {
        platform = "ngc"
        builtIn = true
        shizuku = mockk { coEvery { files() } returns app.genkan.privileged.FileService() }
        val app = File(storage, "Android/data/org.dolphinemu.dolphinemu/files/$gci")
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        write(app, "the app's")
        // Before the conflict is found.
        write(File(user, gci), "the built-in player's, later")
        romm.put(zip(gci to "another device's"))
        ownChoice = CoreCatalog.EXTERNAL
        val sync = sync()
        sync.sync(7, atStart = true)
        assertNotNull(sync.conflictAt(7))
        write(app, "the app's, on")
        sync.sync(7, atStart = false)
        assertEquals(SaveSync.Settled.NEWER_ELSEWHERE, sync.resolve(7, keepDevice = true))
    }

    @Test
    fun `an older save of the other player's is no reason to ask`() = runBlocking {
        conflictInTheApp()
        val sync = sync()
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
        assertEquals(mapOf(gci to "v2, the app's"), newest())
    }

    @Test
    fun `the other player's save out of reach is said before anything is sent`() = runBlocking {
        conflictInTheApp()
        ownChoice = null
        // The built-in player's is in conflict too now, and the app's can't be read.
        romm.put(zip(gci to "v5, another device's"))
        write(File(user, gci), "v4, the built-in player's")
        sync().sync(7, atStart = false)
        shizuku = mockk { coEvery { files() } returns null }
        val sync = sync()
        sync.sync(7, atStart = false)
        val shown = sync.status.value[7] as SaveStatus.Conflict
        assertEquals("the player that runs the game comes first", SavePlayer("the built-in player", builtIn = true), shown.player)
        val before = newest()
        assertEquals(SaveSync.Settled.NEWER_ELSEWHERE, sync.resolve(7, keepDevice = true, shown.place))
        assertTrue((sync.status.value[7] as SaveStatus.Conflict).newer!!.contains("the Dolphin app's save can't be looked at"))
        assertEquals(before, newest())
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true, shown.place, sure = true))
        assertEquals(mapOf(gci to "v4, the built-in player's"), newest())
    }

    @Test
    fun `the choice is about the save that was shown, though another player runs the game by now`() = runBlocking {
        val app = conflictInTheApp()
        val shown = sync().also { it.sync(7, atStart = false) }.status.value[7] as SaveStatus.Conflict
        // The built-in player gets a conflict of its own, and runs the game.
        ownChoice = null
        write(File(user, gci), "v4, the built-in player's")
        val sync = sync()
        sync.sync(7, atStart = false)
        assertEquals(true, (sync.status.value[7] as SaveStatus.Conflict).player?.builtIn)
        // Run by the app again, its own comes first.
        ownChoice = CoreCatalog.EXTERNAL
        assertEquals(false, (sync().also { it.sync(7, atStart = false) }.status.value[7] as SaveStatus.Conflict).player?.builtIn)
        ownChoice = null
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false, shown.place))
        assertEquals("v3, another device's", app.readText())
        assertEquals("v4, the built-in player's", File(user, gci).readText())
        assertNotNull("its own is still to settle", sync.conflictAt(7))
    }

    @Test
    fun `a conflict is named for its player after a restart, and for nobody where the players share one save`() = runBlocking {
        conflictInTheApp()
        ownChoice = null
        val sync = sync()
        sync.start()
        withTimeout(5_000) { while (sync.status.value[7] == null) delay(10) }
        assertEquals("the Dolphin app", (sync.status.value[7] as SaveStatus.Conflict).player?.name)
        clean()
        romm.forgetAll()
        platform = "psp"
        rom.apply { parentFile!!.mkdirs() }.writeText("rom")
        write(save, "here")
        romm.put(zip(path to "there"))
        val psp = sync()
        psp.sync(7, atStart = true)
        assertNull((psp.status.value[7] as SaveStatus.Conflict).player)
    }

    @Test
    fun `a status is dropped once something else plays the game, a conflict isn't`() = runBlocking {
        platform = "psx"
        builtIn = true
        statesInRomM()
        val sync = sync()
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        sync.checkPlayer(7)
        assertTrue("the same player", sync.status.value[7] is SaveStatus.Synced)
        builtIn = false
        sync.checkPlayer(7)
        assertNull("the former player's", sync.status.value[7])
        sync.sync(7, atStart = false)
        assertNotNull("DuckStation's own", sync.notSynced())
        sync.checkPlayer(7)
        assertNotNull(sync.notSynced())
        // The other player's conflict is still to settle.
        ledger().setConflict(7, srm.path, 5_000L)
        builtIn = true
        sync.checkPlayer(7)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        sync.checkPlayer(8)
        assertNull(sync.status.value[8])
    }

    @Test
    fun `RomM's save, chosen from the built-in player, goes over the app's`() = runBlocking {
        val app = conflictInTheApp()
        ownChoice = null
        val sync = sync()
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("v3, another device's", app.readText())
        assertEquals("v1", File(user, gci).readText())
        assertEquals(listOf("v2, the app's"), backups())
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `a conflict over the app's save can't be answered while the app's folder is out of reach`() = runBlocking {
        conflictInTheApp()
        ownChoice = null
        shizuku = mockk { coEvery { files() } returns null }
        val sync = sync()
        assertEquals(SaveSync.Settled.FAILED, sync.resolve(7, keepDevice = true))
        assertEquals(mapOf(gci to "v3, another device's"), newest())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a game whose file the built-in core can't play syncs its app's save`() = runBlocking {
        platform = "ngc"
        builtIn = true
        romName = "Game.other"
        shizuku = mockk { coEvery { files() } returns app.genkan.privileged.FileService() }
        val app = File(storage, "Android/data/org.dolphinemu.dolphinemu/files/$gci")
        write(File(user, gci), "the built-in player's")
        write(app, "before")
        val sync = sync()
        play(sync) { write(app, "played in the app") }
        sync.sync(7, atStart = false)
        assertEquals(mapOf(gci to "played in the app"), newest())
    }

    @Test
    fun `two games of the same file name share a save file - it's the first one's, and never goes up as the other's`() = runBlocking {
        platform = "psx"
        builtIn = true
        elsewhere("Game.chd")
        val srm = File(storage, "Genkan/saves/pcsx_rearmed/Game.srm")
        val sync = sync()
        sync.beforeLaunch(7, platform)
        write(srm, "the first's")
        sync.sync(7, atStart = false)
        assertEquals(1, uploads.size)
        // The other one starts, over the first one's save.
        sync.beforeLaunch(8, platform)
        sync.sync(8, atStart = true)
        assertTrue("${sync.status.value[8]}", (sync.status.value[8] as SaveStatus.NotSynced).reason.contains("Game 7"))
        write(srm, "the second's")
        sync.sync(8, atStart = false)
        assertEquals("nothing of the second's went up", 1, uploads.size)
        assertEquals(SaveSync.Settled.ANOTHER_GAMES, sync.resolve(8, keepDevice = true))
        // The first one again: what's there may be the other's.
        sync().beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        assertEquals("the first's", romm.newest()!!.bytes.decodeToString())
        assertNotNull(sync.conflictAt(7))
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("the first's", srm.readText())
        assertEquals(listOf("the second's"), backups())
        // Settled: its next play goes up.
        sync.beforeLaunch(7, platform)
        write(srm, "the first's, played on")
        sync.sync(7, atStart = false)
        assertEquals("the first's, played on", romm.newest()!!.bytes.decodeToString())
    }

    @Test
    fun `a save file of a game no longer in the library is the next one's of that name`() = runBlocking {
        platform = "psx"
        builtIn = true
        val srm = File(storage, "Genkan/saves/pcsx_rearmed/Game.srm")
        write(srm, "a save")
        SyncLedger(File(context.filesDir, SyncLedger.FILE)).setOwner(srm.path, 99)
        val sync = sync()
        sync.sync(7, atStart = true)
        // What it holds is the gone one's: not this game's to send, until it has saved itself.
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.NotSynced)
        assertTrue(uploads.isEmpty())
        playSrm(sync, "this one's")
        assertEquals("this one's", romm.newest()?.bytes?.decodeToString())
    }

    /** The first of two games with one save file was played, its save sent; now it's [gone] in one way or another. */
    private suspend fun firstOneGone(gone: () -> Unit): SaveSync {
        platform = "psx"
        builtIn = true
        elsewhere("Game.chd")
        val sync = sync()
        sync.beforeLaunch(8, platform)
        write(srm, "the first's")
        sync.sync(8, atStart = false)
        assertEquals("the first's", romm.newest()?.bytes?.decodeToString())
        romm.forgetAll()
        uploads.clear()
        gone()
        return sync
    }

    private fun elsewhere(name: String) = File(storage, "Games/psx/$name").apply { parentFile!!.mkdirs(); writeText("rom") }

    @Test
    fun `the second of two games with one save file syncs once the first one's download is deleted`() = runBlocking {
        val sync = firstOneGone { notDownloaded += 8 }
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        assertTrue("the first's isn't sent as the second's", uploads.isEmpty())
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.NotSynced)
        assertEquals("nor waited for", 0, sync.counts.value.waiting)
        write(srm, "the second's")
        sync.sync(7, atStart = false)
        assertEquals("the second's", romm.newest()?.bytes?.decodeToString())
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Synced)
        // And goes on as any game's.
        playSrm(sync, "the second's, on")
        assertEquals("the second's, on", romm.newest()?.bytes?.decodeToString())
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `nor does the first one keep the file once its own is named otherwise, or is gone from the disk`() = runBlocking {
        for (how in listOf("renamed", "file gone")) {
            clean()
            roms.clear()
            romm.forgetAll()
            val sync = firstOneGone { roms[8] = if (how == "renamed") elsewhere("Game One.chd") else File(storage, "Games/psx/gone/Game.chd") }
            playSrm(sync, "the second's")
            assertEquals(how, "the second's", romm.newest()?.bytes?.decodeToString())
        }
    }

    @Test
    fun `nor once another player runs it`() = runBlocking {
        val sync = firstOneGone { GamePlayers(File(context.filesDir, "tuning")).set(8, CoreCatalog.EXTERNAL) }
        playSrm(sync, "the second's")
        assertEquals("the second's", romm.newest()?.bytes?.decodeToString())
    }

    @Test
    fun `a file taken over is a question when RomM has a save of the game's`() = runBlocking {
        val sync = firstOneGone { notDownloaded += 8 }
        romm.put("the second's, from before".toByteArray(), "Game.srm", synced = true)
        playSrm(sync, "played over the first's")
        assertNotNull(sync.conflictAt(7))
        assertEquals("the second's, from before", romm.newest()?.bytes?.decodeToString())
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("the second's, from before", srm.readText())
        assertEquals(listOf("played over the first's"), backups())
    }

    @Test
    fun `nor does a save of the first one's that was never sent go up as the second's`() = runBlocking {
        platform = "psx"
        builtIn = true
        elsewhere("Game.chd")
        romm.put("the second's".toByteArray(), "Game.srm", synced = true)
        val sync = sync()
        // Newer than RomM's of the second one, and nothing Genkan knows of but whose file it is.
        sync.beforeLaunch(8, platform)
        write(srm, "the first's, never sent")
        notDownloaded += 8
        sync.beforeLaunch(7, platform)
        write(srm, "the first's, never sent, and on")
        sync.sync(7, atStart = false)
        assertEquals("the second's", romm.newest()?.bytes?.decodeToString())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a file that holds the game's own save is taken over with no question`() = runBlocking {
        platform = "psx"
        builtIn = true
        val ledger = SyncLedger(File(context.filesDir, SyncLedger.FILE))
        val mine = hashOf("mine".toByteArray())
        // Both in step there before the file had an owner; the other one, first in the notes, is gone.
        ledger.setInStep(8, srm.path, SyncLedger.InStep("other", "other"))
        ledger.setInStep(7, srm.path, SyncLedger.InStep(mine, mine))
        notDownloaded += 8
        write(srm, "mine")
        romm.put("mine".toByteArray(), "Game.srm", synced = true)
        val sync = sync()
        // RomM away at the start.
        sync.beforeLaunch(7, platform)
        write(srm, "mine, on")
        sync.sync(7, atStart = false)
        assertNull(sync.conflictAt(7))
        assertEquals("mine, on", romm.newest()?.bytes?.decodeToString())
    }

    @Test
    fun `the save another game was last in step with is a question at the first start after the update`() = runBlocking {
        for (offline in listOf(false, true)) {
            clean()
            romm.forgetAll()
            uploads.clear()
            platform = "psx"
            builtIn = true
            elsewhere("Game.chd")
            val ledger = SyncLedger(File(context.filesDir, SyncLedger.FILE))
            val (mine, others) = listOf("mine", "the other's").map { hashOf(it.toByteArray()) }
            ledger.setInStep(7, srm.path, SyncLedger.InStep(mine, mine))
            ledger.setInStep(8, srm.path, SyncLedger.InStep(others, others))
            romm.put("mine".toByteArray(), "Game.srm", synced = true)
            write(srm, "the other's")
            val sync = sync()
            sync.beforeLaunch(7, platform)
            if (!offline) sync.sync(7, atStart = true)
            write(srm, "the other's, played on")
            sync.sync(7, atStart = false)
            assertEquals("offline $offline", "mine", romm.newest()?.bytes?.decodeToString())
            assertNotNull("offline $offline", sync.conflictAt(7))
        }
    }

    @Test
    fun `a play not sent yet isn't sent any more once another game was played over it`() = runBlocking {
        platform = "psx"
        builtIn = true
        elsewhere("Game.chd")
        val sync = sync()
        playSrm(sync, "v1")
        sync.beforeLaunch(7, platform)
        write(srm, "v2, not sent")
        // The other one starts and saves; then the network is back.
        sync.beforeLaunch(8, platform)
        write(srm, "the other's")
        sync.sync(7, atStart = false)
        assertEquals("v1", romm.newest()?.bytes?.decodeToString())
        assertNotNull(sync.conflictAt(7))
    }

    @Test
    fun `a 3DS save from the app is never put where the built-in player doesn't look, and is said so`() = runBlocking {
        platform = "3ds"
        builtIn = true
        romName = "Game.cci"
        rom.parentFile!!.mkdirs()
        rom.writeText("rom")
        romm.put(zip("00000001/save.dat" to "40 hours"))
        val sync = sync()
        sync.sync(7, atStart = true)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.NotSynced)
        assertEquals("not tried again and again", 0, sync.counts.value.waiting)
        assertFalse(File(storage, "Genkan/saves/azahar_libretro").exists())
        assertTrue(uploads.isEmpty())
        // Its resume state still goes up and down.
        io.mockk.coVerify { api.getStates(7) }
    }

    private val srm = File(storage, "Genkan/saves/pcsx_rearmed/Game.srm")

    /** A play of the built-in player's, its one save file holding [text] afterwards. */
    private suspend fun playSrm(sync: SaveSync, text: String, at: Long? = null) {
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        write(srm, text)
        at?.let { srm.setLastModified(it) }
        sync.sync(7, atStart = false)
    }

    @Test
    fun `an upload RomM took though its answer was lost, then played on, asks nothing`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        playSrm(sync, "v1")
        romm.loseAnswer = true
        playSrm(sync, "v2")
        assertEquals("v2", romm.newest()!!.bytes.decodeToString())
        assertTrue(sync.status.value[7] is SaveStatus.Failed)
        // The next play starts offline, before anything was tried again.
        startOffline(sync)
        write(srm, "v3")
        sync.sync(7, atStart = false)
        assertNull(sync.conflictAt(7))
        assertEquals("v3", romm.newest()!!.bytes.decodeToString())
        // Another device's on top of a lost answer is a question all the same.
        romm.loseAnswer = true
        playSrm(sync, "v4")
        romm.put("another device's".toByteArray(), "Game.srm")
        startOffline(sync)
        write(srm, "v5")
        sync.sync(7, atStart = false)
        assertNotNull(sync.conflictAt(7))
        assertEquals("another device's", romm.newest()!!.bytes.decodeToString())
    }

    @Test
    fun `a save that came down without RomM being told, then played on, asks nothing`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        playSrm(sync, "v1")
        romm.put("v2".toByteArray(), "Game.srm")
        romm.loseConfirm = true
        playSrm(sync, "v2, played on", at = tick().toEpochMilli())
        assertNull(sync.conflictAt(7))
        assertEquals("v2, played on", romm.newest()!!.bytes.decodeToString())
        assertEquals(0, sync.counts.value.waiting)
    }

    @Test
    fun `nor does one RomM calls a conflict, for the same time on both sides`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        playSrm(sync, "v1")
        val theirs = romm.put("v2".toByteArray(), "Game.srm")
        romm.loseConfirm = true
        playSrm(sync, "v2, played on", at = theirs.at.toEpochMilli())
        assertNull(sync.conflictAt(7))
        assertEquals("v2, played on", romm.newest()!!.bytes.decodeToString())
        assertEquals("nothing archived", emptySet<String>(), romm.archive().keys)
    }

    @Test
    fun `a device whose clock is behind asks nothing after a play`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        val longAgo = clock.minusSeconds(400L * 86_400).toEpochMilli()
        playSrm(sync, "v1", at = longAgo)
        playSrm(sync, "v2", at = longAgo + 60_000)
        playSrm(sync, "v3", at = longAgo + 120_000)
        assertNull(sync.conflictAt(7))
        assertEquals("v3", romm.newest()!!.bytes.decodeToString())
    }

    /** A resume state file of [core]'s that holds [text], as another device sends it. */
    private fun stateOf(text: String, core: String = "pcsx_rearmed"): ByteArray {
        val dir = File(context.cacheDir, "state-of-another-device")
        val states = SaveStates(dir, core).apply { write(SaveStates.RESUME, text.toByteArray()) }
        return states.file(SaveStates.RESUME).readBytes().also { dir.deleteRecursively() }
    }

    /** What a state's file holds: one written as the core's, or plain text a test put in its place. */
    private fun said(bytes: ByteArray): String {
        if (bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return bytes.decodeToString()
        val dir = File(context.cacheDir, "state-read")
        val states = SaveStates(dir, "pcsx_rearmed")
        states.file(SaveStates.RESUME).apply { parentFile!!.mkdirs() }.writeBytes(bytes)
        return checkNotNull(states.text(SaveStates.RESUME)).also { dir.deleteRecursively() }
    }

    private fun said(file: File) = said(file.readBytes())

    private fun SaveStates.text(slot: Int) = (read(slot) as? SaveStates.Read.State)?.bytes?.decodeToString()

    /** [core]'s states of the game here. */
    private fun statesOf(core: String) = SaveStates(SaveStates.dirFor(File(context.filesDir, SaveStates.FOLDER), core, GameFile.keyFor(7, rom)), core)

    /** The game's states in RomM: id, name and contents, with the time each last changed. */
    private class State(val id: Long, val name: String, var text: String, var at: Instant)

    @Test
    fun `after both resume states were kept, playing on never replaces the other device's`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = mutableListOf<State>()
        fun dto(s: State) = app.genkan.romm.RomMSaveState(s.id, 7, s.name, stateOf(s.text).size.toLong(), s.at.toString(), "genkan-pcsx_rearmed")
        // As RomM does: its answers have the time to the millisecond, its list to the second.
        coEvery { api.getStates(any()) } answers { Response.success(states.map { s -> dto(s).copy(updatedAt = s.at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()) }) }
        coEvery { api.uploadState(any(), any(), any()) } answers {
            Response.success(dto(State(200L + states.size, nameOf(thirdArg()), bytesOf(thirdArg()).decodeToString(), tick()).also { states += it }))
        }
        coEvery { api.updateState(any(), any()) } answers {
            Response.success(dto(states.first { it.id == firstArg<Long>() }.also { it.text = bytesOf(secondArg()).decodeToString(); it.at = tick() }))
        }
        coEvery { api.downloadState(any()) } answers { Response.success(stateOf(states.first { it.id == firstArg<Long>() }.text).toResponseBody()) }
        val local = resumeOf("pcsx_rearmed")
        val sync = sync()
        write(local, "here 1")
        sync.sync(7, atStart = false)
        assertEquals(listOf("here 1"), states.map { it.text })
        // Both played on.
        states.single().apply { text = "the other's"; at = tick() }
        write(local, "here, longer 2")
        sync.sync(7, atStart = false)
        assertEquals(listOf("the other's", "here, longer 2"), states.map { it.text })
        for (text in listOf("here, longer 3", "here, longer 4")) {
            write(local, text)
            sync.sync(7, atStart = false)
            assertEquals("one state for each line", listOf("the other's", text), states.map { it.text })
        }
        // The other played on again, and so did this one.
        states.first().apply { text = "the other's 2"; at = tick() }
        write(local, "here, longer 5")
        sync.sync(7, atStart = false)
        assertEquals(listOf("the other's 2", "here, longer 5"), states.map { it.text })
        // This one's deleted in RomM: it goes up anew, still beside the other's.
        states.removeAt(1)
        write(local, "here, longer 6")
        sync.sync(7, atStart = false)
        assertEquals(listOf("the other's 2", "here, longer 6"), states.map { it.text })
        // Only the other: its state comes down, and from there it's one line again.
        states.first().apply { text = "the other's 3"; at = tick() }
        sync.sync(7, atStart = true)
        assertEquals("the other's 3", statesOf("pcsx_rearmed").text(SaveStates.RESUME))
        write(local, "played on from the other's")
        sync.sync(7, atStart = false)
        assertEquals("played on from the other's", states.first().text)
        assertEquals("here, longer 6", states.last().text)
    }

    private fun resumeOf(core: String) = statesOf(core).file(SaveStates.RESUME)

    private fun ledger() = SyncLedger(File(context.filesDir, SyncLedger.FILE))

    /** The game left in the built-in player, with no network: [save] holds [text], and its resume state is kept just after. */
    private suspend fun leave(sync: SaveSync, save: File, text: String, core: String = "pcsx_rearmed", noted: Boolean = true) {
        val was = signedIn
        signedIn = false
        sync.beforeLaunch(7, platform)
        write(save, text)
        write(resumeOf(core), "left with $text")
        // The play's end syncs in the background, and a first start tries what waits: both while it's offline.
        var syncs = offline.get() + 1
        if (ended.subscriptionCount.value == 0) {
            syncs += ledger().pending().size
            sync.start()
        }
        withTimeout(5_000) { while (ended.subscriptionCount.value == 0) delay(10) }
        ended.emit(SessionTracker.Ended(7, "app.genkan"))
        withTimeout(5_000) { while (offline.get() < syncs) delay(10) }
        if (noted) withTimeout(5_000) { while (ledger().resumeNote(7, core)?.stateAt != resumeOf(core).lastModified()) delay(10) }
        signedIn = was
    }

    @Test
    fun `the save a game was left with asks nothing at the next start`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        assertNull("never left", sync.newerThanResume(7, platform))
        leave(sync, srm, "v1")
        assertNull(sync.newerThanResume(7, platform))
        // Put in place anew, the same save: still the one it was left with.
        srm.setLastModified(tick().toEpochMilli())
        assertNull(sync.newerThanResume(7, platform))
        // The core's last write came after the note.
        write(srm, "v1, its last bytes")
        srm.setLastModified(resumeOf("pcsx_rearmed").lastModified() + 3_000)
        assertNull(sync.newerThanResume(7, platform))
        assertTrue(backups().isEmpty())
    }

    @Test
    fun `RomM's newer save over an older resume state is copied aside before the start, once`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        playSrm(sync, "v1")
        leave(sync, srm, "v2")
        sync.sync(7, atStart = false)
        romm.put("v3, another device's".toByteArray(), "Game.srm")
        sync.sync(7, atStart = true)
        assertEquals("v3, another device's", srm.readText())
        assertFalse("v3, another device's" in backups())
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        assertEquals(1, backups().count { it == "v3, another device's" })
        assertEquals("the save itself stays", "v3, another device's", srm.readText())
        // Started and left at the question: asked again, but not copied again.
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        assertEquals(1, backups().count { it == "v3, another device's" })
        // The copy deleted by hand: copied anew.
        File(storage, "Genkan/save-backups").deleteRecursively()
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        assertEquals(listOf("v3, another device's"), backups())
        // Played on and left: the two belong together again.
        leave(sync, srm, "v4")
        assertNull(sync.newerThanResume(7, platform))
    }

    @Test
    fun `with no copy of the newer save there's no going on from the older state`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        leave(sync, srm, "v1")
        write(srm, "v2")
        File(storage, "Genkan/save-backups").apply { parentFile!!.mkdirs() }.writeText("in the way")
        assertEquals(NewerSave.NOT_COPIED, sync.newerThanResume(7, platform))
        assertEquals("v2", srm.readText())
        // Tried again at the next start.
        File(storage, "Genkan/save-backups").delete()
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        assertEquals(listOf("v2"), backups())
    }

    @Test
    fun `a resume state from before saves were noted goes by time`() = runBlocking {
        platform = "psx"
        builtIn = true
        write(srm, "v1")
        write(resumeOf("pcsx_rearmed"), "left with v1")
        assertNull(sync().newerThanResume(7, platform))
        write(srm, "v2")
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        assertEquals(listOf("v2"), backups())
    }

    @Test
    fun `a note is for its own state alone - a play whose end wasn't seen goes by time`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        leave(sync, srm, "v1")
        write(srm, "v2")
        write(resumeOf("pcsx_rearmed"), "left with v2")
        assertNull(sync.newerThanResume(7, platform))
        write(srm, "v3")
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
    }

    @Test
    fun `an older save put back by hand is another one too, whatever its time`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        leave(sync, srm, "v1")
        val state = resumeOf("pcsx_rearmed").lastModified()
        write(srm, "v0")
        srm.setLastModified(state - 3_600_000)
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
    }

    @Test
    fun `a save made after the state was kept, in a play that then crashed, isn't noted as its own`() = runBlocking {
        platform = "psx"
        builtIn = true
        val sync = sync()
        write(resumeOf("pcsx_rearmed"), "left with Home")
        sync.start()
        withTimeout(5_000) { while (ended.subscriptionCount.value == 0) delay(10) }
        sync.beforeLaunch(7, platform)
        write(srm, "saved later")
        ended.emit(SessionTracker.Ended(7, "app.genkan"))
        // The end's own sync is done: the note was taken before it, or not at all.
        withTimeout(5_000) { while (romm.newest() == null) delay(10) }
        assertNull(ledger().resumeNote(7, "pcsx_rearmed"))
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
    }

    @Test
    fun `another device's resume state that is older than its save asks as well`() = runBlocking {
        platform = "psx"
        builtIn = true
        val before = tick()
        val saved = romm.put("v2".toByteArray(), "Game.srm")
        var at = before
        coEvery { api.getStates(any()) } answers {
            Response.success(listOf(app.genkan.romm.RomMSaveState(200, 7, SaveSync.RESUME_NAME, stateOf("state").size.toLong(), at.toString(), "genkan-pcsx_rearmed")))
        }
        coEvery { api.downloadState(any()) } answers { Response.success(stateOf("state").toResponseBody()) }
        sync().sync(7, atStart = true)
        assertEquals("v2", srm.readText())
        assertEquals("state", statesOf("pcsx_rearmed").text(SaveStates.RESUME))
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        // Left with that save, as usual: nothing to ask.
        after()
        clean()
        at = saved.at.plusSeconds(2)
        sync().sync(7, atStart = true)
        assertEquals("state", statesOf("pcsx_rearmed").text(SaveStates.RESUME))
        assertNull(sync().newerThanResume(7, platform))
    }

    /** RomM's states of the game from here on, in the order they came. */
    private fun statesInRomM(): MutableList<State> {
        val states = mutableListOf<State>()
        fun dto(s: State) = app.genkan.romm.RomMSaveState(s.id, 7, s.name, stateOf(s.text).size.toLong(), s.at.toString(), "genkan-pcsx_rearmed")
        // As RomM does: its answers have the time to the millisecond, its list to the second.
        coEvery { api.getStates(any()) } answers { Response.success(states.map { s -> dto(s).copy(updatedAt = s.at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()) }) }
        coEvery { api.uploadState(any(), any(), any()) } answers {
            Response.success(dto(State(200L + states.size, nameOf(thirdArg()), said(bytesOf(thirdArg())), tick()).also { states += it }))
        }
        coEvery { api.updateState(any(), any()) } answers {
            Response.success(dto(states.first { it.id == firstArg<Long>() }.also { it.text = said(bytesOf(secondArg())); it.at = tick() }))
        }
        coEvery { api.downloadState(any()) } answers { Response.success(stateOf(states.first { it.id == firstArg<Long>() }.text).toResponseBody()) }
        return states
    }

    @Test
    fun `a resume state that waits for its discs stays, here and in RomM`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        // Left on disc 2 of 3; the game here is one disc now.
        val waiting = DiscNote(2, 3)
        statesOf("pcsx_rearmed").write(SaveStates.RESUME, "on disc 2".toByteArray(), disc = waiting)
        resumeOf("pcsx_rearmed").setLastModified(tick().toEpochMilli())
        sync.sync(7, atStart = false)
        assertEquals(listOf("on disc 2"), states.map { it.text })
        // Plays from the start keep no resume state: nothing goes up over RomM's, and nothing comes down.
        for (save in listOf("v1", "v2")) {
            sync().sync(7, atStart = true)
            write(srm, save)
            sync.sync(7, atStart = false)
        }
        assertEquals(listOf("on disc 2"), states.map { it.text })
        coVerify(exactly = 1) { api.uploadState(any(), any(), any()) }
        coVerify(exactly = 0) { api.updateState(any(), any()) }
        coVerify(exactly = 0) { api.downloadState(any()) }
        // Another device plays on, again and again: what it left comes down, and this one is still kept.
        for (n in 1..4) {
            // A state that comes down has the time it did.
            clock = maxOf(clock, Instant.now())
            states.single().apply { text = "the other's $n"; at = tick() }
            sync().sync(7, atStart = true)
        }
        val kept = statesOf("pcsx_rearmed")
        assertEquals(listOf("the other's 4", "the other's 3", "on disc 2"), listOf(SaveStates.RESUME, SaveStates.RESUME_BEFORE, SaveStates.RESUME_BEFORE_THAT).map { kept.text(it) })
        assertEquals(waiting, kept.disc(SaveStates.RESUME_BEFORE_THAT))
    }

    @Test
    fun `a state just sent is neither fetched again nor kept twice`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v1"), states.map { it.text })
        // The next start has nothing to fetch.
        sync().sync(7, atStart = true)
        coVerify(exactly = 0) { api.downloadState(any()) }
        assertFalse(File(resumeOf("pcsx_rearmed").path + ".bak").exists())
        // Played on with no sync at the start: the one line goes on, also from a mark with the time alone.
        leave(sync, srm, "v2")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v2"), states.map { it.text })
        ledger().setStateMark(7, ledger().stateMark(7)!!.copy(id = null, size = null))
        leave(sync, srm, "v3")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v3"), states.map { it.text })
        assertEquals(200L, ledger().stateMark(7)!!.id)
        // Another device's, within the same second: the size tells.
        states.single().text = "the other's, longer"
        sync().sync(7, atStart = true)
        assertEquals("the other's, longer", said(resumeOf("pcsx_rearmed")))
        assertEquals(200L to stateOf("the other's, longer").size.toLong(), ledger().stateMark(7)!!.let { it.id to it.size })
    }

    private val cardZip get() = zip("epsxe000.mcr" to "another player's card")

    private fun SaveSync.notSynced(): String? = (status.value[7] as? SaveStatus.NotSynced)?.reason

    @Test
    fun `another player's newer save is never promised for the next start`() = runBlocking {
        platform = "psx"
        builtIn = true
        statesInRomM()
        val sync = sync()
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        romm.put(cardZip)
        repeat(2) {
            for (atStart in listOf(true, false)) {
                sync.sync(7, atStart)
                assertTrue("$atStart: ${sync.status.value[7]}", sync.notSynced().orEmpty().contains("another player's"))
                assertEquals("v1", srm.readText())
            }
        }
    }

    @Test
    fun `another player's zip in the place of the card is not this game's save`() = runBlocking {
        platform = "psx"
        builtIn = true
        val theirs = cardZip
        fun putThere() {
            srm.parentFile!!.mkdirs()
            srm.writeBytes(theirs)
            ledger().setInStep(7, srm.path, SyncLedger.InStep(hashOf(theirs), romm.newest()!!.hash))
        }
        // In step, as an earlier Genkan left it: it said "up to date".
        romm.put(theirs, synced = true)
        putThere()
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        assertTrue("${sync.status.value[7]}", sync.notSynced().orEmpty().contains("another player's"))
        // The card the game then makes began from nothing: it's asked about, not sent over theirs.
        write(srm, "a fresh card")
        sync.sync(7, atStart = false)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        assertArrayEquals(theirs, romm.newest()!!.bytes)
        // There again, it isn't kept as this device's save, and a card RomM has takes its place.
        putThere()
        assertEquals(SaveSync.Settled.NONE_HERE, sync.resolve(7, keepDevice = true))
        ledger().setConflict(7, srm.path, null)
        romm.put("v3".toByteArray(), "Game.srm")
        sync().sync(7, atStart = true)
        assertEquals("v3", srm.readText())
    }

    @Test
    fun `a conflict with no save here can be settled with RomM's alone, and says so`() = runBlocking {
        platform = "psx"
        builtIn = true
        romm.put("r1".toByteArray(), "Game.srm")
        ledger().setConflict(7, srm.path, 5_000L)
        val sync = sync()
        assertEquals(SaveSync.Settled.NONE_HERE, sync.resolve(7, keepDevice = true))
        assertEquals(5_000L, ledger().conflict(7, srm.path))
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        assertEquals("r1", srm.readText())
    }

    @Test
    fun `a state that comes down during a conflict goes with RomM's save, not with the one here`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        // Both saves change; this device kept no state of its play.
        clock = maxOf(clock, Instant.now())
        romm.put("theirs".toByteArray(), "Game.srm")
        states.single().apply { text = "left with theirs"; at = tick() }
        write(srm, "mine")
        sync.sync(7, atStart = true)
        assertTrue(sync.status.value[7] is SaveStatus.Conflict)
        assertEquals("left with theirs", said(resumeOf("pcsx_rearmed")))
        assertEquals("the state isn't from the save here", NewerSave.COPIED, sync.newerThanResume(7, platform))
        // RomM's save taken: the state was left with it, however late its file was written.
        assertEquals(SaveSync.Settled.DONE, sync.resolve(7, keepDevice = false))
        srm.setLastModified(resumeOf("pcsx_rearmed").lastModified() + 60_000)
        assertNull(sync.newerThanResume(7, platform))
        // RomM's hash of a save can be another than the one here: the two in step tell they're one.
        val at = resumeOf("pcsx_rearmed").lastModified()
        ledger().setResumeNote(7, "pcsx_rearmed", SyncLedger.ResumeNote(at, "RomM's hash of it"))
        ledger().setInStep(7, srm.path, SyncLedger.InStep(hashOf("theirs".toByteArray()), "RomM's hash of it"))
        assertNull(sync.newerThanResume(7, platform))
        ledger().setInStep(7, srm.path, SyncLedger.InStep(hashOf("theirs".toByteArray()), "another's"))
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
    }

    /** This game left offline with v1 and its state, both in RomM since. Another device left a later state there, and then saved v2 in a short play. */
    private suspend fun stateOlderThanItsSave(): MutableList<State> {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v1"), states.map { it.text })
        // Later than this device's file, as it would be.
        clock = maxOf(clock, Instant.now())
        states.single().apply { text = "the other's"; at = tick() }
        romm.put("v2".toByteArray(), "Game.srm")
        return states
    }

    @Test
    fun `a state whose save can't be asked for stays in RomM, and comes down with its question at the next start`() = runBlocking {
        val states = stateOlderThanItsSave()
        val pcsx = resumeOf("pcsx_rearmed")
        // The save comes down; then RomM doesn't answer, or the launch's time is up.
        for (cut in listOf<suspend () -> Response<List<RomMSave>>>({ Response.error(502, "".toResponseBody()) }, { delay(60_000); romm.list() })) {
            coEvery { api.getSaves(any(), any()) } coAnswers { cut() }
            withTimeoutOrNull(2_000) { sync().sync(7, atStart = true) }
            assertEquals("v2", srm.readText())
            assertEquals("left with v1", said(pcsx))
            assertEquals("its own state is from before that save", NewerSave.COPIED, sync().newerThanResume(7, platform))
        }
        coEvery { api.getSaves(any(), any()) } answers { romm.list() }
        sync().sync(7, atStart = true)
        assertEquals("the other's", said(pcsx))
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        // One line of states still.
        leave(sync(), srm, "v3")
        sync().sync(7, atStart = false)
        assertEquals(listOf("left with v3"), states.map { it.text })
    }

    @Test
    fun `a state is said to come down before it's put in place, and no more once it has`() = runBlocking {
        stateOlderThanItsSave()
        val pcsx = resumeOf("pcsx_rearmed")
        fun coming() = org.json.JSONObject(File(context.filesDir, SyncLedger.FILE).readText()).optJSONObject("statesComing")?.length() ?: 0
        // Stopped at the rename: something is in its place.
        pcsx.delete()
        File(pcsx, "in the way").apply { parentFile!!.mkdirs() }.writeText("x")
        sync().sync(7, atStart = true)
        assertEquals(1, coming())
        // A process ended here finishes the mark from this, at the next start.
        val said = org.json.JSONObject(File(context.filesDir, SyncLedger.FILE).readText()).getJSONObject("statesComing").let { it.getJSONObject(it.keys().next()) }
        assertEquals(200L to stateOf("the other's").size.toLong(), said.getLong("id") to said.getLong("size"))
        pcsx.deleteRecursively()
        sync().sync(7, atStart = true)
        assertEquals("the other's", said(pcsx))
        assertEquals(0, coming())
    }

    @Test
    fun `a process ended just after a state came down leaves its question and its mark`() = runBlocking {
        val states = stateOlderThanItsSave()
        val pcsx = resumeOf("pcsx_rearmed")
        sync().sync(7, atStart = true)
        assertEquals("the other's", said(pcsx))
        // As it was on disk between the state's rename and the notes.
        val file = File(context.filesDir, SyncLedger.FILE)
        ledger().setStateMark(7, SyncLedger.StateMark(1, 1))
        ledger().setResumeNote(7, "pcsx_rearmed", SyncLedger.ResumeNote(1, hashOf("v1".toByteArray())))
        ledger().setStateComing(7, "pcsx_rearmed", pcsx.lastModified(), states.single().at.toEpochMilli(), SyncLedger.ResumeNote(pcsx.lastModified(), SyncLedger.OTHER_SAVE))
        val stopped = file.readText()
        // Offline at the next start, or not.
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        file.writeText(stopped)
        sync().sync(7, atStart = true)
        assertEquals("nothing to send or keep twice", listOf("the other's"), states.map { it.text })
        assertEquals(SyncLedger.StateMark(states.single().at.toEpochMilli(), pcsx.lastModified()), ledger().stateMark(7))
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        // Ended before the rename: the state here is the one before, and what was said of it stands.
        file.writeText(stopped)
        write(pcsx, "left with v1")
        sync().newerThanResume(7, platform)
        assertEquals(SyncLedger.StateMark(1, 1), ledger().stateMark(7))
    }

    @Test
    fun `gone on from over the question and left without saving, the next start asks again`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        val pcsx = resumeOf("pcsx_rearmed")
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        romm.put("v2, ten hours".toByteArray(), "Game.srm")
        sync.sync(7, atStart = true)
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        repeat(2) { again ->
            write(pcsx, "v1, seen and left $again")
            ended.emit(SessionTracker.Ended(7, "app.genkan"))
            withTimeout(5_000) { while (ledger().resumeNote(7, "pcsx_rearmed")?.stateAt != pcsx.lastModified()) delay(10) }
            sync.sync(7, atStart = false)
            assertEquals("another device would take it as newer than v2", "left with v1", states.first().text)
            assertEquals("one file beside RomM's", listOf("left with v1", "v1, seen and left $again"), states.map { it.text })
            assertTrue(states.last().name, states.last().name.startsWith("resume-before-save-"))
            // Again with nothing new: nothing goes up.
            val at = states.last().at
            sync().sync(7, atStart = false)
            assertEquals(at, states.last().at)
            assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        }
        // Left within ten seconds: no play, so nothing is noted. Nor where Genkan didn't see the end.
        write(pcsx, "v1, a glance")
        sync.notPlayed(7)
        srm.setLastModified(pcsx.lastModified() - 5_000)
        sync().sync(7, atStart = true)
        assertEquals(listOf("left with v1", "v1, a glance"), states.map { it.text })
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        assertEquals("copied once", 1, backups().count { it == "v2, ten hours" })
        // The save from where it was left put back: the two belong together.
        val v2 = srm.lastModified()
        srm.writeText("v1")
        assertNull(sync().newerThanResume(7, platform))
        srm.writeText("v2, ten hours")
        srm.setLastModified(v2)
        // Saved in the game: they do again, and the states are the game's own again, not this device's.
        for (text in listOf("v1, saved", "v1, saved again")) {
            leave(sync, srm, text)
            assertNull(sync().newerThanResume(7, platform))
            sync.sync(7, atStart = false)
            assertEquals(listOf("left with $text", "v1, a glance"), states.map { it.text })
        }
        // From before another newer save: in a file of its own.
        romm.put("v5".toByteArray(), "Game.srm")
        sync.sync(7, atStart = true)
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        write(pcsx, "gone on again")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v1, saved again", "v1, a glance", "gone on again"), states.map { it.text })
        // The state here gone, RomM's comes down: what's beside it isn't written over by what follows from that one.
        pcsx.delete()
        sync.sync(7, atStart = true)
        assertEquals("left with v1, saved again", said(pcsx))
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        write(pcsx, "gone on from RomM's")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v1, saved again", "v1, a glance", "gone on again", "gone on from RomM's"), states.map { it.text })
    }

    private val deleted = app.genkan.core.UnpackedGames.Game(7, "Game.zip")

    /** What "Delete download" does to the states. */
    private fun deleteDownload() = app.genkan.core.UnpackedGames(context).forget(deleted)

    /** What a finished download does to them. */
    private fun downloadAgain() = app.genkan.core.UnpackedGames(context).bringBack(deleted)

    @Test
    fun `a second line from before another save doesn't go over the first`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        val pcsx = resumeOf("pcsx_rearmed")
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        write(srm, "v2, a minute from Start")
        sync.sync(7, atStart = false)
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        write(pcsx, "40 hours")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v1", "40 hours"), states.map { it.text })
        // Offline from here: a long play from Start with its own save, and a short one with another.
        leave(sync, srm, "v3")
        write(srm, "v4, a minute from Start")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v1", "40 hours", "left with v3"), states.map { it.text })
        // Going on with that line keeps to its file.
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        write(pcsx, "left with v3, and on")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v1", "40 hours", "left with v3, and on"), states.map { it.text })
    }

    @Test
    fun `a save being sent has a file of its own, and what a stopped process left goes`() = runBlocking {
        write(srm, "v1")
        val left = File(context.cacheDir.apply { mkdirs() }, "sending-Game.srm").apply { writeText("half") }
        val other = File(context.cacheDir, "cover.png").apply { writeText("x") }
        sync().start()
        assertFalse(left.exists())
        assertTrue(other.exists())
    }

    @Test
    fun `progress that only lives in states is never lost with the download`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        val pcsx = resumeOf("pcsx_rearmed")
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        write(srm, "v2, a minute from Start")
        sync.sync(7, atStart = false)
        for (hours in listOf(40, 50, 60)) {
            sync.sync(7, atStart = true)
            assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
            write(pcsx, "$hours hours")
            sync.sync(7, atStart = false)
            assertEquals("up to date", (sync.status.value[7] as SaveStatus.Synced).what)
        }
        assertEquals(listOf("left with v1", "60 hours"), states.map { it.text })
        // Deleted, and downloaded again: where it was left, with its question. RomM has it as well.
        write(File(pcsx.parentFile, "slot1.state.gz"), "a slot")
        assertTrue("said as it's deleted", deleteDownload())
        assertFalse("no other game's under the same id", pcsx.exists())
        downloadAgain()
        assertEquals(listOf(pcsx.name), pcsx.parentFile!!.list()!!.toList())
        assertEquals(listOf("left with v1", "60 hours"), states.map { it.text })
        sync().sync(7, atStart = true)
        assertEquals("60 hours", said(pcsx))
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        // Offline, or RomM refuses it: the status says so, and it stays here through the same.
        write(pcsx, "70 hours")
        coEvery { api.updateState(any(), any()) } returns Response.error(500, "".toResponseBody())
        sync.sync(7, atStart = false)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Failed)
        assertEquals(setOf(7L), ledger().pending())
        deleteDownload()
        downloadAgain()
        assertEquals("70 hours", said(pcsx))
    }

    @Test
    fun `the game's own state in RomM goes with the download and comes back, one kept beside it stays`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        val pcsx = resumeOf("pcsx_rearmed")
        leave(sync, srm, "v1")
        deleteDownload()
        downloadAgain()
        assertTrue("never sent", pcsx.isFile)
        sync.sync(7, atStart = false)
        assertFalse(deleteDownload())
        downloadAgain()
        assertFalse(pcsx.exists())
        sync().sync(7, atStart = true)
        assertEquals("left with v1", said(pcsx))
        // Both changed: this device's is beside RomM's.
        states.single().apply { text = "the other's"; at = tick() }
        leave(sync, srm, "v2")
        sync.sync(7, atStart = false)
        assertEquals(listOf("the other's", "left with v2"), states.map { it.text })
        deleteDownload()
        downloadAgain()
        assertEquals("left with v2", said(pcsx))
    }

    @Test
    fun `a play from Start over the question, left without saving, belongs with the newer save`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        val pcsx = resumeOf("pcsx_rearmed")
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        romm.put("v2".toByteArray(), "Game.srm")
        sync.sync(7, atStart = true)
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        // It came down before the play, by this test's clock as well.
        srm.setLastModified(tick().toEpochMilli())
        write(pcsx, "v2, looked around")
        app.genkan.core.SaveStates(pcsx.parentFile!!, "pcsx_rearmed").markResume(fromStart = true)
        assertNull("its end not seen yet", sync().newerThanResume(7, platform))
        ended.emit(SessionTracker.Ended(7, "app.genkan"))
        withTimeout(5_000) { while (ledger().resumeNote(7, "pcsx_rearmed")?.stateAt != pcsx.lastModified()) delay(10) }
        sync.sync(7, atStart = false)
        assertNull(sync().newerThanResume(7, platform))
        assertEquals(listOf("v2, looked around"), states.map { it.text })
    }

    @Test
    fun `another device's state of the newer save asks nothing, though the one here did`() = runBlocking {
        val states = stateOlderThanItsSave()
        sync().sync(7, atStart = true)
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
        states.single().apply { text = "the other's, of v2"; at = tick() }
        sync().sync(7, atStart = true)
        assertEquals("the other's, of v2", said(resumeOf("pcsx_rearmed")))
        assertNull(sync().newerThanResume(7, platform))
    }

    @Test
    fun `a state from before a save sent with it goes beside RomM's`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val sync = sync()
        leave(sync, srm, "v1")
        sync.sync(7, atStart = false)
        // A long play offline, then a short one from Start that saved: it kept no state.
        leave(sync, srm, "v2")
        write(srm, "v3")
        sync.sync(7, atStart = false)
        assertEquals("v3", romm.newest()!!.bytes.decodeToString())
        assertEquals("older than v3, so another device asks", listOf("left with v1", "left with v2"), states.map { it.text })
        assertTrue(states.last().name.startsWith("resume-before-save-"))
        leave(sync, srm, "v4")
        sync.sync(7, atStart = false)
        assertEquals(listOf("left with v4", "left with v2"), states.map { it.text })
    }

    @Test
    fun `a save of several files is copied aside whole`() = runBlocking {
        platform = "psp"
        builtIn = true
        val icon = File(save.parentFile, "ICON0.PNG")
        val sync = sync()
        write(icon, "picture")
        leave(sync, save, "v1", core = "ppsspp")
        assertNull(sync.newerThanResume(7, platform))
        write(save, "v2")
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        assertEquals(setOf("v2", "picture"), backups().toSet())
    }

    /** A save of two files, left as v1 and v2 now: known to be another one, its copy still to come. */
    private suspend fun newerOfTwoFiles(sync: SaveSync) {
        platform = "psp"
        builtIn = true
        write(File(save.parentFile, "ICON0.PNG"), "picture")
        leave(sync, save, "v1", core = "ppsspp")
        write(save, "v2")
    }

    private fun copiesMade(): List<File> = File(storage, "Genkan/save-backups/ppsspp/rom-7").listFiles().orEmpty().toList()

    @Test
    fun `a copy that takes too long is no copy - it's said, not noted, and its part goes`() = runBlocking {
        val sync = sync()
        newerOfTwoFiles(sync)
        val copied = java.util.concurrent.atomic.AtomicInteger()
        val slow = java.util.concurrent.CountDownLatch(1)
        mockkConstructor(FileService::class)
        try {
            every { anyConstructed<FileService>().copy(any(), any()) } answers {
                File(firstArg<String>()).copyTo(File(secondArg<String>()))
                // Read as always; of the copy the first file is there, and the storage takes its time.
                if ("save-backups" in secondArg<String>()) {
                    copied.incrementAndGet()
                    slow.await()
                }
                true
            }
            assertEquals(NewerSave.NOT_COPIED, sync.newerThanResume(7, platform, limitMs = 300))
            assertEquals("the case: stopped part way", 1, copied.get())
            assertEquals(1, copiesMade().size)
            slow.countDown()
            withTimeout(5_000) { while (copiesMade().isNotEmpty()) delay(10) }
            assertEquals("the second file wasn't begun", 1, copied.get())
        } finally {
            slow.countDown()
            unmockkConstructor(FileService::class)
        }
        assertFalse("copiedAside" in File(context.filesDir, SyncLedger.FILE).readText())
        // The next start copies it whole.
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        assertEquals(setOf("v2", "picture"), backups().toSet())
    }

    @Test
    fun `a copy that is whole only after it was given up goes as well`() = runBlocking {
        platform = "psp"
        builtIn = true
        val sync = sync()
        leave(sync, save, "v1", core = "ppsspp")
        write(save, "v2")
        val slow = java.util.concurrent.CountDownLatch(1)
        mockkConstructor(FileService::class)
        try {
            every { anyConstructed<FileService>().copy(any(), any()) } answers {
                File(firstArg<String>()).copyTo(File(secondArg<String>()))
                if ("save-backups" in secondArg<String>()) slow.await()
                true
            }
            assertEquals(NewerSave.NOT_COPIED, sync.newerThanResume(7, platform, limitMs = 300))
            assertEquals("the case: its one file is there", listOf("v2"), backups())
            slow.countDown()
            withTimeout(5_000) { while (copiesMade().isNotEmpty()) delay(10) }
        } finally {
            slow.countDown()
            unmockkConstructor(FileService::class)
        }
        assertFalse("copiedAside" in File(context.filesDir, SyncLedger.FILE).readText())
    }

    @Test
    fun `a copy that fails part way leaves no folder that looks like one`() = runBlocking {
        val sync = sync()
        newerOfTwoFiles(sync)
        var copied = 0
        mockkConstructor(FileService::class)
        try {
            every { anyConstructed<FileService>().copy(any(), any()) } answers {
                val aside = "save-backups" in secondArg<String>()
                if (aside && copied == 1) false else { if (aside) copied++; File(firstArg<String>()).copyTo(File(secondArg<String>())); true }
            }
            assertEquals(NewerSave.NOT_COPIED, sync.newerThanResume(7, platform))
        } finally {
            unmockkConstructor(FileService::class)
        }
        assertEquals("the case: one file was copied", 1, copied)
        assertTrue(copiesMade().isEmpty())
        assertEquals(NewerSave.COPIED, sync.newerThanResume(7, platform))
        assertEquals(setOf("v2", "picture"), backups().toSet())
    }

    @Test
    fun `a test play asks nothing, and nothing is noted of it`() = runBlocking {
        platform = "psx"
        builtIn = true
        write(resumeOf("pcsx_rearmed"), "left with v1")
        write(srm, "v2")
        TestMode(context).on(60_000)
        assertNull(sync().newerThanResume(7, platform))
        assertTrue(backups().isEmpty())
        TestMode(context).off()
        assertEquals(NewerSave.COPIED, sync().newerThanResume(7, platform))
    }

    private val cards = File(storage, "Android/data/com.github.stenzek.duckstation/files/memcards")

    @Test
    fun `a PlayStation game in DuckStation isn't synced, and it says so`() = runBlocking {
        platform = "psx"
        shizuku = mockk { coEvery { files() } returns FileService() }
        romm.put("the built-in player's card".toByteArray(), "Game.srm")
        write(File(cards, "Another_1.mcd"), "another game's")
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        assertEquals(listOf("Another_1.mcd"), cards.list()!!.toList())
        assertTrue(sync.status.value[7].toString(), (sync.status.value[7] as? SaveStatus.NotSynced)?.reason.orEmpty().contains("DuckStation"))
        // Played there: its card is its own business, and RomM's stays the built-in player's.
        write(File(cards, "Game_1.mcd"), "DuckStation's card")
        sync.start()
        withTimeout(5_000) { while (ended.subscriptionCount.value == 0) delay(10) }
        ended.emit(SessionTracker.Ended(7, "com.github.stenzek.duckstation"))
        delay(300)
        sync.sync(7, atStart = false)
        assertTrue(uploads.isEmpty())
        assertTrue(rows.paths(7, "duckstation").isEmpty())
        assertNull(sync.conflictAt(7))
        assertEquals(0, sync.counts.value.waiting)
        // Back in the built-in player, RomM's comes down as ever.
        builtIn = true
        sync.sync(7, atStart = true)
        assertEquals("the built-in player's card", srm.readText())
    }

    @Test
    fun `a question left over about DuckStation's cards goes, the built-in player's stays`() = runBlocking {
        platform = "psx"
        builtIn = true
        ledger().setConflict(7, cards.parentFile!!.path, 1_000)
        ledger().setConflict(8, cards.parentFile!!.path, 1_000)
        ledger().setConflict(8, srm.path, 2_000)
        // One from before the place was noted may be the built-in player's: it stays too.
        File(context.filesDir, SyncLedger.FILE).apply { writeText(org.json.JSONObject(readText()).also { it.getJSONObject("conflicts").put("8", 3_000) }.toString()) }
        val sync = sync()
        sync.start()
        // The ledger is written after the count changes: wait for what it holds, not the count.
        fun kept() = runCatching {
            org.json.JSONObject(File(context.filesDir, SyncLedger.FILE).readText()).getJSONObject("conflicts").keys().asSequence().toSet()
        }.getOrNull()
        val expected = setOf("8", "8|${srm.path}")
        withTimeout(5_000) { while (sync.counts.value.conflicts != 1 || kept() != expected) delay(10) }
        assertNull(sync.conflictAt(7))
        assertNull(sync.status.value[7])
        assertEquals(expected, kept())
    }

    @Test
    fun `a zip never becomes the save of a player that keeps one file`() = runBlocking {
        builtIn = true
        for ((console, core) in listOf("psx" to "pcsx_rearmed", "sfam" to "snes9x")) for (name in listOf("Game.zip", "Game.srm")) {
            clean()
            romm.forgetAll()
            platform = console
            romName = if (console == "sfam") "Game.sfc" else null
            rom.apply { parentFile!!.mkdirs() }.writeText("rom")
            val file = CoreSaves.fileFor(console, CoreCatalog.forGame(console, null)!!, rom)
            write(file, "v1")
            val sync = sync()
            sync.sync(7, atStart = false)
            assertEquals("the case, $console $core", "v1", romm.newest()!!.bytes.decodeToString())
            val theirs = zip("memcards/Game_1.mcd" to "DuckStation's card", "memcards/Game.srm" to "v1")
            romm.put(theirs, name)
            val what = "$console, named $name"
            sync.sync(7, atStart = true)
            assertEquals(what, "v1", file.readText())
            assertTrue("$what: ${sync.status.value[7]}", sync.status.value[7] is SaveStatus.NotSynced)
            assertEquals(what, 0, sync.counts.value.waiting)
            // Played on here: a question, as RomM's newest isn't the one it began with.
            sync.beforeLaunch(7, platform)
            write(file, "v2")
            sync.sync(7, atStart = false)
            val asked = sync.status.value[7]
            assertTrue("$what: $asked", asked is SaveStatus.Conflict)
            // Only one place of a PlayStation game's counts, so no player is named.
            if (console == "psx") assertNull((asked as SaveStatus.Conflict).player)
            // Even chosen it can't be had; this device's can.
            assertEquals(what, SaveSync.Settled.FAILED, sync.resolve(7, keepDevice = false))
            assertEquals(what, "v2", file.readText())
            assertNotNull(what, sync.conflictAt(7))
            assertEquals(what, SaveSync.Settled.DONE, sync.resolve(7, keepDevice = true))
            assertEquals(what, "v2", romm.newest()!!.bytes.decodeToString())
        }
    }

    @Test
    fun `a PS2 game's card isn't synced, and it says so`() = runBlocking {
        platform = "ps2"
        builtIn = true
        val sync = sync()
        sync.sync(7, atStart = true)
        val status = sync.status.value[7]
        assertTrue("$status", status is SaveStatus.NotSynced && "can't sync them yet" in status.reason)
        assertEquals(0, sync.counts.value.waiting)
        io.mockk.coVerify { api.getStates(7) }
    }

    private fun nameOf(part: MultipartBody.Part): String =
        Regex("filename=\"([^\"]*)\"").find(part.headers!!["Content-Disposition"]!!)!!.groupValues[1]

    @Test
    fun `a test play's sync leaves what is noted of the real game as it was`() = runBlocking {
        platform = "psx"
        builtIn = true
        val test = app.genkan.core.TestSaves.redirect(
            File(context.filesDir, app.genkan.core.TestSaves.FOLDER), "pcsx_rearmed", app.genkan.core.GameFile.keyFor(7, rom),
            app.genkan.core.TestSaves.Paths(srm, File("x"), File("x")),
        )
        val states = mutableListOf<app.genkan.romm.RomMSaveState>()
        coEvery { api.getStates(any()) } answers { Response.success(states.toList()) }
        coEvery { api.uploadState(any(), any(), any()) } answers {
            Response.success(app.genkan.romm.RomMSaveState(200L + states.size, 7, nameOf(thirdArg()), 1, tick().toString(), secondArg()).also { states += it })
        }
        // The real game: its state in step, its save's last sync failed.
        write(srm, "real")
        write(resumeOf("pcsx_rearmed"), "left here")
        val sync = sync()
        sync.sync(7, atStart = false)
        ledger().markPending(7, waiting = true)
        val mark = ledger().stateMark(7)
        assertNotNull("the case", mark)
        sync.sync(7, atStart = false, dryRun = true)
        assertEquals("a dry run does nothing", setOf(7L), ledger().pending())
        TestMode(context).on(60_000)
        write(test.saveFile, "the test play's")
        write(File(test.statesDirectory, resumeOf("pcsx_rearmed").name), "left by the test play")
        sync.sync(7, atStart = false)
        assertEquals("the case: the test play's synced, apart", listOf("genkan-pcsx_rearmed", SyncScope.TEST), states.map { it.emulator })
        assertEquals(mark, ledger().stateMark(7))
        assertEquals(setOf(7L), ledger().pending())
        // Its own note holds: nothing new, nothing sent again.
        sync.sync(7, atStart = false)
        assertEquals(2, states.size)
        // Nor does a test state that comes down.
        ledger().setResumeNote(7, "pcsx_rearmed", SyncLedger.ResumeNote(1, "real"))
        ledger().setStateAside(7, "pcsx_rearmed", SyncLedger.Aside(1, 1))
        states[1] = states[1].copy(updatedAt = Instant.now().plusSeconds(60).toString(), fileSizeBytes = stateOf("from RomM").size.toLong())
        coEvery { api.downloadState(201) } answers { Response.success(stateOf("from RomM").toResponseBody()) }
        sync.sync(7, atStart = true)
        assertEquals("from RomM", said(File(test.statesDirectory, resumeOf("pcsx_rearmed").name)))
        assertEquals("left here", said(resumeOf("pcsx_rearmed")))
        assertEquals(mark, ledger().stateMark(7))
        assertEquals(SyncLedger.ResumeNote(1, "real"), ledger().resumeNote(7, "pcsx_rearmed"))
        assertEquals(SyncLedger.Aside(1, 1), ledger().stateAside(7, "pcsx_rearmed"))
        // Nor does one that fails leave the real game waiting.
        ledger().markPending(7, waiting = false)
        coEvery { api.getStates(any()) } throws IOException("gone")
        sync.sync(7, atStart = false)
        assertTrue(ledger().pending().isEmpty())
        // Its end takes what was noted of the test play, and nothing of the real game.
        assertNotNull("the case", ledger().stateMark(-7))
        ledger().markPending(-7, waiting = true)
        ledger().markPending(8, waiting = true)
        ledger().setOwner("/scratch/Game.srm", -7, left = "x")
        ledger().setOwner("/real/Game.srm", 7, left = "y")
        TestMode(context).off()
        val noted = File(context.filesDir, SyncLedger.FILE).readText()
        assertFalse(noted, "\"-7" in noted || ":-7" in noted || "[-7" in noted)
        assertEquals(setOf(8L), ledger().pending())
        assertEquals(mark, ledger().stateMark(7))
        assertEquals(7L to "y", ledger().owner("/real/Game.srm") to ledger().leftByAnother(7, "/real/Game.srm"))
        assertTrue(ledger().playedByAnother(7, "/real/Game.srm"))
    }

    private val page = "<html>Sign in</html>".toByteArray()

    /** A handheld game's save kept in one file here, an old copy of RomM's next one. */
    private val card = File(storage, "Genkan/saves/melonds/Game.srm")

    private fun oneOlder() {
        platform = "nds"
        romName = "Game.nds"
        builtIn = true
        rom.apply { parentFile!!.mkdirs() }.writeText("rom")
        write(card, "here")
        romm.put("here".toByteArray(), "Game.srm", synced = true)
    }

    private fun refused(file: File) = runBlocking {
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("here", file.readText())
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Failed)
        assertEquals(1, sync.counts.value.waiting)
    }

    @Test
    fun `a page answered instead of the save is never put in place`() {
        oneOlder()
        romm.put("there".toByteArray(), "Game.srm")
        romm.sent = page
        refused(card)
        romm.sent = ByteArray(0)
        refused(card)
        romm.sent = null
        runBlocking { sync().sync(7, atStart = true) }
        assertEquals("there", card.readText())
        assertEquals(listOf("here"), backups())
    }

    @Test
    fun `an empty save file is no save, never a newer one`() = runBlocking {
        platform = "nds"
        romName = "Game.nds"
        builtIn = true
        rom.apply { parentFile!!.mkdirs() }.writeText("rom")
        write(card, "")
        romm.put("there".toByteArray(), "Game.srm")
        sync().sync(7, atStart = true)
        assertTrue(asked.single().saves.isEmpty())
        assertEquals("there", card.readText())
    }

    @Test
    fun `a save only partly replaced when Genkan was ended is put back before anything else`() = runBlocking {
        val added = "PSP/SAVEDATA/ABCD00001/ICON.PNG"
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        // Cut short: the first file is RomM's, the second never came; the one it replaced is in the backup.
        write(save, "there, half")
        write(File(storage, "ppsspp/$added"), "there's")
        val backup = File(storage, "Genkan/save-backups/ppsspp/rom-7/earlier")
        write(File(backup, path), "here")
        PlacementLog(File(context.filesDir, PlacementLog.FOLDER))
            .begin(7, PlacementLog.Placement("ppsspp", File(storage, "ppsspp").path, false, backup.path, listOf(path), listOf(added)))
        signedIn = false
        sync().sync(7, atStart = true)
        assertEquals("here", save.readText())
        assertFalse(File(storage, "ppsspp/$added").exists())
        assertTrue(PlacementLog(File(context.filesDir, PlacementLog.FOLDER)).pending().isEmpty())
        // What was there is kept all the same.
        assertEquals(setOf("here", "there, half", "there's"), backups().toSet())
    }

    @Test
    fun `games whose saves can't be synced are counted, by the player that runs them`() = runBlocking {
        for ((console, own, app) in listOf(Triple("ps2", 1, 0), Triple("3ds", 1, 0), Triple("psx", 0, 1), Triple("psp", 0, 0))) {
            platform = console
            romName = mapOf("ps2" to "Game.iso", "3ds" to "Game.cci")[console]
            rom.apply { parentFile!!.mkdirs() }.writeText("rom")
            builtIn = true
            assertEquals("$console, built in", own, sync().unsynced.first())
            builtIn = false
            assertEquals("$console, its app", app, sync().unsynced.first())
        }
        // The console's core doesn't take this file, so the app plays it, whose save is private.
        platform = "psx"
        romName = "Game.txt"
        rom.writeText("rom")
        builtIn = true
        assertEquals(1, sync().unsynced.first())
    }

    @Test
    fun `the count of games that can't be synced follows what's downloaded and what plays it`() = runBlocking {
        platform = "psx"
        builtIn = true
        rom.apply { parentFile!!.mkdirs() }.writeText("rom")
        val seen = MutableStateFlow(-1)
        val job = sync().let { sync -> launch(kotlinx.coroutines.Dispatchers.IO) { sync.unsynced.collect { seen.value = it } } }
        suspend fun becomes(count: Int) = withTimeout(5_000) { seen.first { it == count } }
        becomes(0)
        players.set(7, CoreCatalog.EXTERNAL)
        becomes(1)
        downloaded.value = emptyList()
        becomes(0)
        downloaded.value = listOf(7L, 8L)
        becomes(1)
        // The setting first, its mirror a moment later.
        chosen.value = mapOf("psx" to CoreCatalog.EXTERNAL)
        delay(100)
        CoreCatalog.choice = chosen.value
        becomes(2)
        job.cancel()
    }

    @Test
    fun `a sync doesn't go through the downloaded games`() = runBlocking {
        oneOlder()
        val sync = sync()
        sync.retryPending()
        sync.sync(7, atStart = true)
        assertTrue("the case", sync.status.value[7] is SaveStatus.Synced)
        assertEquals(0, listed)
        sync.unsynced.first()
        assertEquals(1, listed)
    }

    /** RomM's resume state of the game: what's answered for it, and when it came. */
    private fun answerState(bytes: ByteArray, at: Instant, size: Int = bytes.size) {
        coEvery { api.getStates(any()) } returns
            Response.success(listOf(app.genkan.romm.RomMSaveState(200, 7, SaveSync.RESUME_NAME, size.toLong(), at.toString(), "genkan-pcsx_rearmed")))
        coEvery { api.downloadState(any()) } answers { Response.success(bytes.toResponseBody()) }
    }

    @Test
    fun `a resume state that comes down moves the device's along the kept ones`() = runBlocking {
        platform = "psx"
        builtIn = true
        val here = statesOf("pcsx_rearmed")
        answerState(stateOf("left here"), tick())
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals("left here", here.text(SaveStates.RESUME))
        here.picture(SaveStates.RESUME).writeText("its picture")
        // After this device took the one before.
        answerState(stateOf("played on elsewhere"), Instant.now().plusSeconds(60))
        sync.sync(7, atStart = true)
        assertEquals("played on elsewhere", here.text(SaveStates.RESUME))
        assertEquals("left here", here.text(SaveStates.RESUME_BEFORE))
        assertEquals("its picture", here.picture(SaveStates.RESUME_BEFORE).readText())
        assertFalse("the one before's isn't the new one's", here.picture(SaveStates.RESUME).exists())
        assertFalse("nowhere a menu doesn't show", File(here.file(SaveStates.RESUME).path + ".bak").exists())
        assertFalse(here.file(SaveStates.RESUME).parentFile!!.list()!!.any { "incoming" in it })
    }

    @Test
    fun `an empty save is refused also where RomM gives no hash, and what the player chooses is checked too`() = runBlocking {
        oneOlder()
        romm.put("there".toByteArray(), "Game.srm")
        val sync = sync()
        romm.sent = page
        assertEquals(SaveSync.Settled.FAILED, sync.resolve(7, keepDevice = false))
        assertEquals("here", card.readText())
        var noHash: String? = null
        coEvery { api.negotiateSync(any()) } answers {
            Response.success(romm.negotiate(firstArg()).let { n -> n.copy(operations = n.operations.map { it.copy(action = "download", serverContentHash = noHash) }) })
        }
        card.delete()
        romm.sent = ByteArray(0)
        sync.sync(7, atStart = true)
        assertFalse(card.exists())
        romm.sent = null
        sync.sync(7, atStart = true)
        assertEquals("the case: it comes down without a hash", "there", card.readText())
        noHash = ""
        card.delete()
        sync.sync(7, atStart = true)
        assertEquals("an empty one is none", "there", card.readText())
    }

    @Test
    fun `a state that isn't one, another core's or a cut one never becomes where the game was left`() = runBlocking {
        platform = "psx"
        builtIn = true
        val pcsx = resumeOf("pcsx_rearmed")
        write(pcsx, "left here")
        val whole = stateOf("the other's")
        fun inRomM(bytes: ByteArray, size: Int) {
            coEvery { api.getStates(any()) } answers {
                Response.success(listOf(app.genkan.romm.RomMSaveState(200, 7, SaveSync.RESUME_NAME, size.toLong(), Instant.now().plusSeconds(60).toString(), "genkan-pcsx_rearmed")))
            }
            coEvery { api.downloadState(200) } answers { Response.success(bytes.toResponseBody()) }
        }
        val mgba = stateOf("another core's", "mgba")
        ledger().setStateMark(7, SyncLedger.StateMark(1_000L, pcsx.lastModified(), 200, 1))
        // A page as long as it should be; another core's; the state with its end missing.
        for ((bytes, size) in listOf(page to page.size, mgba to mgba.size, whole.copyOf(whole.size - 4) to whole.size)) {
            inRomM(bytes, size)
            sync().sync(7, atStart = true)
            assertEquals("left here", said(pcsx))
            assertEquals(listOf(pcsx.name), pcsx.parentFile!!.list()!!.toList())
        }
        inRomM(whole, whole.size)
        sync().sync(7, atStart = true)
        assertEquals("the case", "the other's", said(pcsx))
    }

    @Test
    fun `a play begun with an empty save file begins from nothing`() = runBlocking {
        oneOlder()
        write(card, "")
        sync().beforeLaunch(7, platform)
        assertTrue(ledger().startedWithout(7, card.path))
    }

    @Test
    fun `a save of several files is noted before the first goes in, and no more once all have`() = runBlocking {
        platform = "ngc"
        builtIn = true
        ownChoice = CoreCatalog.EXTERNAL
        val log = PlacementLog(File(context.filesDir, PlacementLog.FOLDER))
        val base = File(storage, "Android/data/org.dolphinemu.dolphinemu/files")
        val noted = mutableListOf<List<Long>>()
        val real = FileService()
        shizuku = mockk {
            coEvery { files() } returns mockk<FileService> {
                every { list(any()) } answers { real.list(firstArg()) }
                every { deleteRecursively(any()) } answers { real.deleteRecursively(firstArg()) }
                every { copy(any(), any()) } answers {
                    if (secondArg<String>().startsWith(base.path)) noted += log.pending()
                    real.copy(firstArg(), secondArg())
                }
            }
        }
        base.mkdirs()
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        romm.put(zip(gci to "there", "GC/JAP/Card A/01-ABCJ-more.gci" to "there too"))
        sync().sync(7, atStart = true)
        assertEquals("there", File(base, gci).readText())
        assertEquals(listOf(listOf(7L), listOf(7L)), noted)
        assertTrue(log.pending().isEmpty())
    }

    @Test
    fun `a save only partly replaced is put back as Genkan starts, with no sync`() = runBlocking {
        write(save, "there, half")
        val backup = File(storage, "Genkan/save-backups/ppsspp/rom-7/earlier")
        write(File(backup, path), "here")
        val log = PlacementLog(File(context.filesDir, PlacementLog.FOLDER))
        log.begin(7, PlacementLog.Placement("ppsspp", File(storage, "ppsspp").path, false, backup.path, listOf(path), emptyList()))
        signedIn = false
        sync().start()
        withTimeout(5_000) { while (log.pending().isNotEmpty()) delay(10) }
        assertEquals("here", save.readText())
    }

    @Test
    fun `what was left of a file being written is never learned as a save`() = runBlocking {
        val sync = sync()
        play(sync) {
            write(save, "made by the play")
            write(File(save.path + WholeFile.PART), "half")
        }
        sync.sync(7, atStart = false)
        assertEquals(listOf(path), rows.paths(7, "ppsspp"))
    }

    @Test
    fun `a save two mixed, that can't be put back yet, isn't sent by the player's choice either`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "there, half")
        val log = PlacementLog(File(context.filesDir, PlacementLog.FOLDER))
        val backup = File(storage, "Genkan/save-backups/ppsspp/rom-7/earlier")
        write(File(backup, path), "here")
        // Shizuku's, which doesn't answer.
        shizuku = mockk { coEvery { files() } returns null }
        log.begin(7, PlacementLog.Placement("ppsspp", File(storage, "ppsspp").path, true, backup.path, listOf(path), emptyList()))
        romm.put(zip(path to "there"))
        ledger().setConflict(7, File(storage, "ppsspp").path, 5_000L)
        val sync = sync()
        assertEquals(SaveSync.Settled.FAILED, sync.resolve(7, keepDevice = true))
        sync.sync(7, atStart = true)
        assertTrue(uploads.isEmpty())
        assertEquals("there, half", save.readText())
        assertEquals(setOf(7L), ledger().pending())
        assertEquals(listOf(7L), log.pending())
    }

    @Test
    fun `a save folder whose swap was cut short is there again at a start without RomM`() = runBlocking {
        platform = "3ds"
        romName = "Game.cci"
        rom.apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(0x110).also { "NCSD".toByteArray().copyInto(it, 0x100); it[0x108] = 1 })
        File(storage, "Azahar/sdmc").mkdirs()
        val folder = SaveLocator(storage).locate(platform, rom)!!.path
        write(File(folder.path + ".genkan-old/main"), "here")
        write(File(folder.path + ".genkan-new/main"), "there, half")
        signedIn = false
        sync().beforeLaunch(7, platform)
        assertEquals("here", File(folder, "main").readText())
        assertFalse(ledger().startedWithout(7, folder.path))
        assertEquals(listOf(folder.name), folder.parentFile!!.list()!!.toList())
    }

    private val placings get() = PlacementLog(File(context.filesDir, PlacementLog.FOLDER))
    private val dolphinApp = File(storage, "Android/data/org.dolphinemu.dolphinemu/files")
    private val moreGci = "GC/JAP/Card A/01-ABCJ-more.gci"

    /** The app's save folder, reached by a helper whose copies and deletions [mayCopy] and [mayDelete] may refuse (false) or watch. */
    private fun inTheApp(mayCopy: (String, String) -> Boolean = { _, _ -> true }, mayDelete: (String) -> Boolean = { true }) {
        platform = "ngc"
        builtIn = true
        ownChoice = CoreCatalog.EXTERNAL
        dolphinApp.mkdirs()
        val real = FileService()
        shizuku = mockk {
            coEvery { files() } returns mockk<FileService> {
                every { list(any()) } answers { real.list(firstArg()) }
                every { deleteRecursively(any()) } answers { mayDelete(firstArg()) && real.deleteRecursively(firstArg()) }
                every { copy(any(), any()) } answers { mayCopy(firstArg(), secondArg()) && real.copy(firstArg(), secondArg()) }
            }
        }
    }

    /** A placement cut short: [gci] is half RomM's and was "here", [moreGci] is RomM's and wasn't there. */
    private fun cutShort(): File {
        write(File(dolphinApp, gci), "there, half")
        write(File(dolphinApp, moreGci), "there's")
        val backup = File(storage, "Genkan/save-backups/dolphin/rom-7/earlier")
        write(File(backup, gci), "here")
        rows.claim(gci, moreGci)
        placings.begin(7, PlacementLog.Placement("dolphin", dolphinApp.path, true, backup.path, listOf(gci), listOf(moreGci)))
        return backup
    }

    private fun FakeSaveFileDao.claim(vararg paths: String) = runBlocking { claim(paths.map { SaveFileEntity("dolphin", it, 7) }) }

    @Test
    fun `a mix that can't be copied aside stays as it is, noted, until it can`() = runBlocking {
        for (refused in listOf(gci, moreGci)) {
            var full = true
            inTheApp(mayCopy = { from, _ -> !(full && from == File(dolphinApp, refused).path) })
            cutShort()
            signedIn = false
            val sync = sync()
            sync.sync(7, atStart = true)
            assertEquals("there, half", File(dolphinApp, gci).readText())
            assertEquals("there's", File(dolphinApp, moreGci).readText())
            assertEquals(listOf(7L), placings.pending())
            assertEquals("part of a copy is no copy", listOf("here"), backups())
            full = false
            sync.sync(7, atStart = true)
            assertEquals("here", File(dolphinApp, gci).readText())
            assertFalse(File(dolphinApp, moreGci).exists())
            assertTrue(placings.pending().isEmpty())
            assertEquals(setOf("here", "there, half", "there's"), backups().toSet())
            File(storage, "Genkan/save-backups").deleteRecursively()
        }
    }

    @Test
    fun `a mix whose new file can't be taken away stays noted`() = runBlocking {
        var stuck = true
        inTheApp(mayDelete = { !stuck })
        cutShort()
        signedIn = false
        val sync = sync()
        sync.sync(7, atStart = true)
        assertEquals(listOf(7L), placings.pending())
        stuck = false
        sync.sync(7, atStart = true)
        assertFalse(File(dolphinApp, moreGci).exists())
        assertTrue(placings.pending().isEmpty())
    }

    @Test
    fun `a failed replacement whose new file can't be taken away stays noted`() = runBlocking {
        // The second file in the app's folder fails, and the first, which wasn't there before, stays.
        var written = 0
        inTheApp(mayCopy = { _, to -> !(to.startsWith(dolphinApp.path) && ++written > 1) }, mayDelete = { false })
        romm.put(zip(gci to "there", moreGci to "there too"))
        sync().sync(7, atStart = true)
        assertEquals(2, written)
        assertEquals(listOf(7L), placings.pending())
    }

    @Test
    fun `a game that starts waits for its save to be put back`() = runBlocking {
        lateinit var sync: SaveSync
        var started: kotlinx.coroutines.Job? = null
        var early = false
        inTheApp(mayCopy = { _, to ->
            if (to == File(dolphinApp, gci).path) {
                started = background.launch { sync.gameStarting(7) }
                Thread.sleep(200)
                early = started.isCompleted
            }
            true
        })
        cutShort()
        signedIn = false
        sync = sync()
        sync.sync(7, atStart = true)
        assertFalse("started in the middle of it", early)
        withTimeout(5_000) { started!!.join() }
        assertEquals("here", File(dolphinApp, gci).readText())
    }

    @Test
    fun `what a game starts from is the save put back, not the mix`() = runBlocking {
        inTheApp()
        val backup = cutShort()
        sync().beforeLaunch(7, platform)
        assertEquals("here", File(dolphinApp, gci).readText())
        assertTrue(placings.pending().isEmpty())
        assertEquals(SaveHash.ofFolder(backup), ledger().playedFrom(7, dolphinApp.path))
    }

    @Test
    fun `a start in the middle of RomM's save going in reads it once it's all there`() = runBlocking {
        lateinit var sync: SaveSync
        var note: kotlinx.coroutines.Job? = null
        val readWhilePlacing = mutableListOf<String>()
        var placing = false
        inTheApp(mayCopy = { from, to ->
            if (placing && from.startsWith(dolphinApp.path)) readWhilePlacing += from
            if (to == File(dolphinApp, moreGci).path) {
                placing = true
                note = background.launch { sync.beforeLaunch(7, platform) }
                Thread.sleep(300)
                placing = false
            }
            true
        })
        rows.claim(gci)
        // In step with RomM's, until another device sends a newer one.
        write(File(dolphinApp, gci), "here")
        sync = sync()
        sync.sync(7, atStart = false)
        romm.put(zip(gci to "there", moreGci to "there too"))
        sync.sync(7, atStart = true)
        withTimeout(5_000) { note!!.join() }
        assertTrue("read while it went in: $readWhilePlacing", readWhilePlacing.isEmpty())
        assertEquals(mapOf(gci to "there", moreGci to "there too"), listOf(gci, moreGci).associateWith { File(dolphinApp, it).readText() })
    }

    @Test
    fun `a start that reads the save while a sync does takes nothing from what is sent`() = runBlocking {
        lateinit var sync: SaveSync
        var once = false
        inTheApp(mayCopy = { from, to ->
            // The sync has the first file out; the start reads both, and is done, before the second.
            if (!once && "/.staging/" in to && File(to).parentFile!!.walkTopDown().any { it.isFile }) {
                once = true
                runBlocking { sync.beforeLaunch(7, platform) }
            }
            from.isNotEmpty()
        })
        write(File(dolphinApp, gci), "one")
        write(File(dolphinApp, moreGci), "two")
        rows.claim(gci, moreGci)
        sync = sync()
        sync.sync(7, atStart = false)
        assertTrue("the case", once)
        assertEquals(mapOf(gci to "one", moreGci to "two"), newest())
        assertEquals("nothing left behind", emptyList<String>(), File(storage, "Genkan/.staging").list()!!.toList())
    }

    @Test
    fun `copies a Genkan that was ended left staged are gone at its next start, and nothing else there`() = runBlocking {
        val staging = File(storage, "Genkan/.staging")
        for (name in listOf("7-out", "7-in-3", "12-compare-1")) write(File(staging, "$name/a"), "left")
        write(File(staging, "bios/a"), "another's")
        sync().start()
        withTimeout(5_000) { while (staging.list()!!.size > 1) delay(10) }
        assertEquals(listOf("bios"), staging.list()!!.toList())
    }

    private class FakeSaveFileDao : SaveFileDao {
        private val rows = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Long>()
        override suspend fun paths(romId: Long, emulator: String) =
            rows.filter { (key, rom) -> key.first == emulator && rom == romId }.keys.map { it.second }.sorted()
        override suspend fun claim(files: List<SaveFileEntity>) = files.forEach { rows.putIfAbsent(it.emulator to it.path, it.romId) }
        override suspend fun owner(emulator: String, path: String) = rows[emulator to path]
        override suspend fun forget(romId: Long, emulator: String, paths: List<String>) = paths.forEach { rows.remove(emulator to it, romId) }
    }

    private fun zip(vararg files: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> files.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
    }.toByteArray()

    private fun unzip(bytes: ByteArray): Map<String, String> = java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes().decodeToString() }
    }

    private fun hashOf(bytes: ByteArray): String =
        File.createTempFile("romm", null).let { file -> file.writeBytes(bytes); SaveHash.ofUpload(file).also { file.delete() } }

    private fun bytesOf(part: MultipartBody.Part): ByteArray = Buffer().also { part.body.writeTo(it) }.readByteArray()

    @Test
    fun `a resume state kept while the one before goes up is sent at the next sync`() = runBlocking {
        platform = "psx"
        builtIn = true
        val states = statesInRomM()
        val local = resumeOf("pcsx_rearmed")
        write(local, "left first")
        val upload = slot<MultipartBody.Part>()
        coEvery { api.uploadState(any(), any(), capture(upload)) } answers {
            val state = State(200, nameOf(upload.captured), said(bytesOf(upload.captured)), tick())
            states += state
            // Back in the game and left again, before RomM's answer is here.
            write(local, "left again")
            Response.success(app.genkan.romm.RomMSaveState(200, 7, state.name, stateOf(state.text).size.toLong(), state.at.toString(), "genkan-pcsx_rearmed"))
        }
        val sync = sync()
        sync.sync(7, atStart = false)
        assertEquals("the case", listOf("left first"), states.map { it.text })
        sync.sync(7, atStart = false)
        assertEquals(listOf("left again"), states.map { it.text })
    }

    @Test
    fun `a save made in a play a flat battery cut off is still sent, however little of the play Android noted`() = runBlocking {
        val hour = 3_600_000L
        var open: PlaySessionEntity? = null
        val dao = mockk<PlaySessionDao>(relaxed = true) {
            coEvery { open() } answers { open }
            coEvery { insert(any()) } answers { open = firstArg<PlaySessionEntity>().let { it.copy(id = 1, startedAt = it.startedAt - 9 * hour) }; 1 }
            coEvery { delete(any()) } answers { open = null }
            coEvery { close(any(), any(), any()) } answers { open = null }
        }
        fun boot(count: Int) = android.provider.Settings.Global.putInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, count)
        fun usage(pkg: String, at: Long, type: Int) = org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.usage.UsageStatsManager::class.java)).addEvent(
            org.robolectric.shadows.ShadowUsageStatsManager.EventBuilder.buildEvent().setPackage(pkg).setClass("Game").setTimeStamp(at).setEventType(type).build(),
        )
        fun tracker() = SessionTracker(context, dao, mockk<RomMSession> { every { api() } returns null })
        val emulator = "org.ppsspp.ppsspp"
        write(save, "before")
        sync().beforeLaunch(7, platform)
        boot(1)
        tracker().begin(7, emulator)
        val start = open!!.startedAt
        context.getSharedPreferences("play_boot", android.content.Context.MODE_PRIVATE).edit().putLong("startedAt", start).commit()
        write(save, "saved an hour in")
        // Android had last stored its events 4 s into the play when the battery went flat.
        usage(emulator, start, android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED)
        usage("android", start + 4_000, android.app.usage.UsageEvents.Event.DEVICE_SHUTDOWN)
        boot(2)
        usage("android", start + 8 * hour, android.app.usage.UsageEvents.Event.DEVICE_STARTUP)
        // The launcher after the reboot, told by its tracker as the app's is.
        val after = tracker()
        background.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { after.ended.collect { ended.emit(it) } }
        background.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { after.dropped.collect { dropped.emit(it) } }
        val sync = sync().also { it.start() }
        withTimeout(5_000) { while (minOf(ended.subscriptionCount.value, dropped.subscriptionCount.value) == 0) delay(10) }
        assertTrue(after.onLauncherResumed())
        withTimeoutOrNull(5_000) { while (romm.newest() == null || uploads.isEmpty()) delay(10) }
        assertEquals("${sync.status.value[7]}", mapOf(path to "saved an hour in"), romm.newest()?.let { newest() })
        coVerify(exactly = 1) { dao.delete(any()) }
    }

    @Test
    fun `RomM's save that came down to a device with none, then played on, goes up with no question`() = runBlocking {
        // Another device's save is in RomM; this device never had the game's save (nothing learned).
        romm.put(zip(path to "another device's"))
        val sync = sync()
        val ledger = SyncLedger(File(context.filesDir, SyncLedger.FILE))
        // The launch, as LibraryViewModel.launch does it: the folders noted, then the start's own sync.
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        assertEquals("another device's", save.readText())
        assertEquals(listOf(path), rows.paths(7, "ppsspp"))
        // The play saves on top of RomM's save, and ends.
        write(save, "another device's, played on")
        sync.sync(7, atStart = false)
        assertEquals("status: ${sync.status.value[7]}", null, sync.conflictAt(7))
        assertEquals(mapOf(path to "another device's, played on"), newest())
        assertFalse(ledger.startedWithout(7, File(storage, "ppsspp").path))
    }

    @Test
    fun `a GameCube save that came down to the built-in player, then played on, goes up with no question`() = runBlocking {
        platform = "ngc"
        builtIn = true
        val gci = "GC/JAP/Card A/01-ABCJ-save.gci"
        romm.put(zip(gci to "another device's"))
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        val here = File(storage, "Genkan/saves/dolphin/User/$gci")
        assertEquals("another device's", here.readText())
        write(here, "another device's, played on")
        sync.sync(7, atStart = false)
        assertEquals("status: ${sync.status.value[7]}", null, sync.conflictAt(7))
        assertEquals(mapOf(gci to "another device's, played on"), newest())
    }

    @Test
    fun `a Super Famicom test play's battery save syncs from where the player keeps it`() = runBlocking {
        platform = "sfam"
        builtIn = true
        romName = "Game.sfc"
        rom.apply { parentFile!!.mkdirs() }.writeText("rom")
        val core = CoreCatalog.forGame("sfam", null)!!
        assertEquals("the case", "snes9x", core.id)
        val real = TestSaves.Paths(CoreSaves.fileFor("sfam", core, rom), File("x"), File("x"))
        // As CoreActivity makes them for a test play: by the core's id.
        val scratch = TestSaves.pathsFor(true, File(context.filesDir, TestSaves.FOLDER), core.id, GameFile.keyFor(7, rom), real)
        TestMode(context).on(60_000)
        try {
            write(scratch.saveFile, "the test play's")
            sync().sync(7, atStart = false)
            assertEquals(listOf(SyncScope.TEST to "the test play's"), uploads.map { it.slot to it.bytes.decodeToString() })
        } finally {
            TestMode(context).off()
        }
    }

    @Test
    fun `the save that just came down is noted as in step, and the start as not from nothing`() = runBlocking {
        romm.put(zip(path to "another device's"))
        val sync = sync()
        val ledger = SyncLedger(File(context.filesDir, SyncLedger.FILE))
        val place = File(storage, "ppsspp").path
        sync.beforeLaunch(7, platform)
        assertTrue("the case: no save here at the start", ledger.startedWithout(7, place))
        sync.sync(7, atStart = true)
        assertEquals("another device's", save.readText())
        assertEquals("inStep=${ledger.inStep(7, place)} playedFrom=${ledger.playedFrom(7, place)}", false, ledger.startedWithout(7, place))
    }

    @Test
    fun `a save of a file already learned, come down and played on, asks nothing`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        romm.put(zip(path to "another device's"))
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.sync(7, atStart = true)
        write(save, "another device's, played on")
        sync.sync(7, atStart = false)
        assertEquals("status: ${sync.status.value[7]}", null, sync.conflictAt(7))
        assertEquals(mapOf(path to "another device's, played on"), newest())
    }
}
