package app.genkan.saves

import android.app.Application
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.core.PlayerSettings
import app.genkan.download.DownloadDao
import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadState
import app.genkan.library.GameEntity
import app.genkan.library.LibraryDao
import app.genkan.play.SessionTracker
import app.genkan.play.TestMode
import app.genkan.privileged.Privileged
import app.genkan.romm.RomMApi
import app.genkan.romm.RomMNegotiatePayload
import app.genkan.romm.RomMNegotiateResponse
import app.genkan.romm.RomMSave
import app.genkan.romm.RomMSession
import app.genkan.romm.RomMSyncOperation
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MultipartBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The sync against a scripted RomM and real files: what it does to the saves on the device. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class SaveSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val storage = Environment.getExternalStorageDirectory()
    private val rows = FakeSaveFileDao()
    private val ended = MutableSharedFlow<SessionTracker.Ended>(extraBufferCapacity = 8)
    private var platform = "psp"
    private var builtIn = false
    private var signedIn = true

    /** RomM's side: the save it holds, and what it answers a sync with. */
    private var serverSave: ByteArray? = null
    private var serverName = "Game.zip"
    private var answer: (RomMNegotiatePayload) -> String? = { "download" }
    private var serverUpdatedAt = "2030-01-01T00:00:00Z"
    private val asked = mutableListOf<RomMNegotiatePayload>()

    private data class Upload(val slot: String?, val bytes: ByteArray, val overwrite: Boolean?)
    private val uploads = mutableListOf<Upload>()

    private val api = mockk<RomMApi>(relaxed = true) {
        coEvery { negotiateSync(any()) } answers {
            val payload = firstArg<RomMNegotiatePayload>().also { asked += it }
            val ops = listOfNotNull(answer(payload)?.let {
                RomMSyncOperation(it, 7, serverName, "scripted", saveId = 70, slot = SaveSync.SLOT, serverContentHash = serverSave?.let(::hashOf), serverUpdatedAt = serverUpdatedAt)
            })
            Response.success(RomMNegotiateResponse(1, ops))
        }
        coEvery { downloadSave(any(), any(), any()) } answers { Response.success(serverSave!!.toResponseBody()) }
        coEvery { getSaves(any(), any()) } answers {
            Response.success(listOfNotNull(serverSave?.let { RomMSave(70, 7, serverName, it.size.toLong(), serverUpdatedAt, hashOf(it), slot = SaveSync.SLOT) }))
        }
        coEvery { uploadSave(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            uploads += Upload(thirdArg(), bytesOf(arg(6)), arg(7))
            Response.success(RomMSave(71, 7, serverName, 1, serverUpdatedAt))
        }
    }

    private val rom get() = File(storage, "Games/$platform/Game.bin")

    /** A fresh launcher process: nothing carried over but what's on disk and in the table. */
    private fun sync() = SaveSync(
        context,
        mockk<RomMSession>(relaxed = true) {
            every { api() } answers { this@SaveSyncTest.api.takeIf { signedIn } }
            coEvery { deviceId() } returns "device"
        },
        mockk<DownloadDao> {
            coEvery { get(7) } answers { DownloadEntity(7, "Game", platform, DownloadState.INSTALLED, path = rom.path, queuedAt = 0) }
        },
        mockk<LibraryDao> {
            coEvery { game(8) } returns null
            coEvery { game(7) } answers { mockk<GameEntity>(relaxed = true) { every { id } returns 7; every { platformSlug } returns platform } }
        },
        mockk<SessionTracker> { every { ended } returns this@SaveSyncTest.ended },
        mockk<Privileged>(relaxed = true),
        rows,
        mockk<PlayerSettings> { coEvery { isEnabled() } answers { builtIn } },
        TestMode(context),
    )

    @Before
    fun clean() {
        after()
        rom.apply { parentFile!!.mkdirs() }.writeText("rom")
        File(storage, "ppsspp/PSP/SAVEDATA").mkdirs()
    }

    @After
    fun after() {
        storage.listFiles()?.forEach { it.deleteRecursively() }
        context.filesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private val save = File(storage, "ppsspp/PSP/SAVEDATA/ABCD00001/DATA.BIN")
    private val path = "PSP/SAVEDATA/ABCD00001/DATA.BIN"
    private fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs() }.writeText(text)
    private fun backups(): List<String> = File(storage, "Genkan/save-backups").walkTopDown().filter { it.isFile }.map { it.readText() }.toList()

    @Test
    fun `a save Genkan hadn't learned is kept, archived and made a conflict, never written over`() = runBlocking {
        write(save, "NEW 40 HOURS")
        serverSave = zip(path to "old 2 hours")
        val sync = sync()
        sync.sync(7)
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
        serverSave = zip(path to "same")
        val sync = sync()
        sync.sync(7)
        assertNull(sync.conflictAt(7))
        assertTrue(sync.status.value[7] is SaveStatus.Synced)
        assertEquals(listOf(path), rows.paths(7, "ppsspp"))
    }

    @Test
    fun `choosing RomM's save on a watched console puts it in place, this device's backed up first`() = runBlocking {
        write(save, "here")
        serverSave = zip(path to "there")
        val sync = sync()
        sync.sync(7)
        assertTrue(sync.resolve(7, keepDevice = false))
        assertEquals("there", save.readText())
        assertEquals(listOf("here"), backups())
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `choosing this device's save on a watched console makes it the slot's newest`() = runBlocking {
        write(save, "here")
        serverSave = zip(path to "there")
        val sync = sync()
        sync.sync(7)
        assertTrue(sync.resolve(7, keepDevice = true))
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
        write(save, "here")
        serverSave = zip(path to "there")
        answer = { "conflict" }
        val sync = sync()
        sync.sync(7)
        sync.sync(7)
        answer = { "download" }
        sync.sync(7)
        answer = { "upload" }
        sync().sync(7)
        assertEquals("here", save.readText())
        assertEquals(1, uploads.size)
        assertNotNull(sync.conflictAt(7))
        answer = { null }
        sync.sync(7)
        assertTrue("still shown", sync.status.value[7] is SaveStatus.Conflict)
        answer = { "upload" }
        // Played on: the new save is archived too, still outside the slot.
        write(save, "here, later")
        sync.sync(7)
        assertEquals(listOf<String?>(null, null), uploads.map { it.slot })
        // The same on both sides: nothing left to choose.
        write(save, "there")
        answer = { "no_op" }
        sync.sync(7)
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `a learned file gone is a conflict to settle, never an error for good nor an upload without it`() = runBlocking {
        val other = "PSP/SAVEDATA/ABCD00002/DATA.BIN"
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7), SaveFileEntity("ppsspp", other, 7)))
        write(save, "still here")
        serverSave = zip(path to "both", other to "both")
        answer = { "upload" }
        val sync = sync()
        sync.sync(7)
        assertTrue("${sync.status.value[7]}", sync.status.value[7] is SaveStatus.Conflict)
        assertEquals(listOf<String?>(null), uploads.map { it.slot })
        // Deleted in the game, the player knows: what's here is the save from now on.
        assertTrue(sync.resolve(7, keepDevice = true))
        assertEquals(mapOf(path to "still here"), unzip(uploads.last().bytes))
        write(save, "played on")
        sync.sync(7)
        assertEquals(listOf(null, SaveSync.SLOT, SaveSync.SLOT), uploads.map { it.slot })
    }

    @Test
    fun `a save learned in Dolphin's app comes down to the built-in player, whose folder has none yet`() = runBlocking {
        platform = "ngc"
        builtIn = true
        val gci = "GC/JAP/Card A/01-ABCJ-save.gci"
        rows.claim(listOf(SaveFileEntity("dolphin", gci, 7)))
        serverSave = zip(gci to "played in the app")
        sync().sync(7)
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
        answer = { null }
        val sync = sync()
        sync.beforeLaunch(7, platform)
        sync.sync(7)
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
        serverSave = "vmu".toByteArray()
        serverName = "Game.A1 [2026-01-02_03-04-05].bin"
        sync().sync(7)
        assertEquals("vmu", File(storage, "Genkan/saves/flycast/Game.A1.bin").readText())
        assertFalse(File(storage, "Genkan/saves/flycast/$serverName").exists())
    }

    private val tag = " [2026-01-02_03-04-05]"

    /** A download under the name RomM gives a save in a slot, for a game with [learned] files: where it must land. */
    private fun dated(slug: String, name: String, bytes: ByteArray, learned: List<String>, lands: String, text: String) = runBlocking {
        platform = slug
        builtIn = slug != "psp"
        val emulator = mapOf("dc" to "flycast", "psp" to "ppsspp").getOrDefault(slug, "dolphin")
        rows.claim(learned.map { SaveFileEntity(emulator, it, 7) })
        serverSave = bytes
        serverName = name
        sync().sync(7)
        assertEquals(text, File(storage, lands).readText())
        assertTrue(storage.walkTopDown().none { tag in it.name })
        assertTrue(rows.paths(7, emulator).none { tag in it })
    }

    @Test
    fun `a learned VMU's dated save goes over the VMU`() {
        write(File(storage, "Genkan/saves/flycast/Game.A1.bin"), "here")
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
        serverSave = "there".toByteArray()
        serverName = "Game.A1$tag.bin"
        val sync = sync()
        sync.sync(7)
        assertEquals("here", vmu.readText())
        assertTrue(sync.resolve(7, keepDevice = false))
        assertEquals("there", vmu.readText())
    }

    @Test
    fun `a file an earlier version put under RomM's dated name isn't taken for the game's save`() = runBlocking {
        platform = "dc"
        builtIn = true
        answer = { "upload" }
        rows.claim(listOf(SaveFileEntity("flycast", "flycast/Game.A1$tag.bin", 7), SaveFileEntity("flycast", "flycast/Game.A1.bin", 7)))
        write(File(storage, "Genkan/saves/flycast/Game.A1$tag.bin"), "never read by the emulator")
        write(File(storage, "Genkan/saves/flycast/Game.A1.bin"), "the game's")
        sync().sync(7)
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
        serverSave = zip(wiiSave to "the save", playRec to "old", setting to "old")
        answer = { payload -> if (payload.saves.isEmpty()) "download" else "upload" }
        val sync = sync()
        sync.sync(7)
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
        serverSave = zip(wiiSave to "the save", playRec to "there")
        val sync = sync()
        sync.sync(7)
        assertNull(sync.conflictAt(7))
        assertEquals(listOf(wiiSave), rows.paths(7, "dolphin"))
        assertEquals("here", File(user, playRec).readText())
    }

    @Test
    fun `a save in RomM of nothing but Dolphin's own files puts nothing in place`() = runBlocking {
        wii()
        serverSave = zip(playRec to "there")
        val sync = sync()
        sync.sync(7)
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
        serverSave = zip(path to "there", "$folder/KEYS.BIN" to "same")
        val sync = sync()
        sync.sync(7)
        assertTrue(sync.resolve(7, keepDevice = true))
        val whole = mapOf(path to "here", "$folder/KEYS.BIN" to "same", "$folder/ICON0.PNG" to "only here")
        assertEquals(listOf(whole, whole), uploads.map { unzip(it.bytes) })
    }

    @Test
    fun `a file of another game's is never written over, and is no conflict to come back for ever`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 8)))
        write(save, "the other game's")
        serverSave = zip(path to "there")
        val sync = sync()
        sync.sync(7)
        sync.sync(7)
        assertNull(sync.conflictAt(7))
        assertEquals(0, sync.counts.value.waiting)
        assertTrue((sync.status.value[7] as SaveStatus.Failed).reason.contains("same file"))
        // Nor when asked for by name.
        assertFalse(sync.resolve(7, keepDevice = false))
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
        val other = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        other.launch { sync.sync(7) }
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
        serverSave = zip(gci to "played in the app")
        // RomM away at the start: the game makes a blank one of the same name.
        val sync = sync()
        sync.beforeLaunch(7, platform)
        write(File(user, gci), "blank")
        answer = { "upload" }
        sync().sync(7)
        assertEquals(listOf<String?>(null), uploads.map { it.slot })
        assertTrue(sync().resolve(7, keepDevice = false))
        assertEquals("played in the app", File(user, gci).readText())
        // Settled: the next play goes up as ever.
        write(File(user, gci), "played on")
        sync().sync(7)
        assertEquals(listOf(null, SaveSync.SLOT), uploads.map { it.slot })
    }

    @Test
    fun `a save begun anew with none in RomM goes up, and so does the next`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7), SaveFileEntity("ppsspp", "PSP/SAVEDATA/GONE00001/DATA.BIN", 7)))
        val sync = sync()
        sync.beforeLaunch(7, platform)
        write(save, "begun anew")
        answer = { "upload" }
        sync.sync(7)
        serverSave = zip(path to "begun anew")
        write(save, "played on")
        sync.sync(7)
        assertEquals(listOf<String?>(SaveSync.SLOT, SaveSync.SLOT), uploads.map { it.slot })
        assertNull(sync.conflictAt(7))
    }

    @Test
    fun `conflicts kept by an earlier version don't hold a game's save back`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "here")
        File(context.filesDir, SyncLedger.FILE).apply { parentFile!!.mkdirs() }.writeText("""{"conflicts":{"7":1234},"pending":[9]}""")
        answer = { "upload" }
        sync().sync(7)
        assertEquals(listOf<String?>(SaveSync.SLOT), uploads.map { it.slot })
        assertEquals(setOf(9L), SyncLedger(File(context.filesDir, SyncLedger.FILE)).pending())
    }

    @Test
    fun `a conflict clears when both hold the same, though RomM's answer carries no hash`() = runBlocking {
        rows.claim(listOf(SaveFileEntity("ppsspp", path, 7)))
        write(save, "here")
        serverSave = zip(path to "there")
        answer = { "conflict" }
        val sync = sync()
        sync.sync(7)
        assertNotNull(sync.conflictAt(7))
        write(save, "there")
        answer = { null }
        sync.sync(7)
        assertNull(sync.conflictAt(7))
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
}
