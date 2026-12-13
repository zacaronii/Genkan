package app.genkan.saves

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A file in an emulator's shared save folder (a DuckStation memory card, a Dolphin GCI) known to
 * belong to one game: learned from what changed there while that game ran, or from a restore.
 */
@Entity(tableName = "save_files", primaryKeys = ["emulator", "path"])
data class SaveFileEntity(val emulator: String, val path: String, val romId: Long)

@Dao
interface SaveFileDao {
    @Query("SELECT path FROM save_files WHERE romId = :romId AND emulator = :emulator ORDER BY path")
    suspend fun paths(romId: Long, emulator: String): List<String>

    /** A file claimed by one game is never handed to another. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun claim(files: List<SaveFileEntity>)

    /** The game [path] belongs to, or null for a file no game has claimed. */
    @Query("SELECT romId FROM save_files WHERE emulator = :emulator AND path = :path")
    suspend fun owner(emulator: String, path: String): Long?

    /** [romId]'s files that are no longer part of its save. */
    @Query("DELETE FROM save_files WHERE romId = :romId AND emulator = :emulator AND path IN (:paths)")
    suspend fun forget(romId: Long, emulator: String, paths: List<String>)
}

/**
 * An emulator whose saves sit in folders shared by every game: [folders] under the first of
 * [bases] (relative to shared storage) that exists. [privileged] when that is another app's
 * Android/data, which only Shizuku can reach. Files named in [notSaves] (any case) sit there too
 * but are the emulator's own, never a game's, as is all under [notSaveFolders]. [saveFolders] are
 * the folders that hold one save each: their files are a save only together. [keepsPrivate] when no
 * other app can read what it writes there, so its saves can't be synced.
 */
data class WatchedEmulator(
    val emulator: String,
    val bases: List<String>,
    val folders: List<String>,
    val privileged: Boolean,
    val notSaves: Set<String> = emptySet(),
    val notSaveFolders: List<String> = emptyList(),
    val saveFolders: Regex? = null,
    val keepsPrivate: Boolean = false,
) {
    /**
     * Whether [path] can be a game's save: not one of the emulator's own files, nor one an earlier
     * version put under RomM's dated name, which the emulator never read.
     */
    fun isSave(path: String): Boolean = path.substringAfterLast('/').lowercase() !in notSaves &&
        notSaveFolders.none { path.startsWith(it, ignoreCase = true) } && SaveHash.undated(path) == path

    /** The folder that holds the one save [path] is part of, or null where saves aren't folders. */
    fun saveFolder(path: String): String? = saveFolders?.find(path)?.value

    /** [paths] with the rest of each save they're part of, of the files [there]: a save's files that didn't change are its too. */
    fun wholeSaves(paths: Collection<String>, there: Collection<String>): List<String> {
        val folders = paths.mapNotNull(::saveFolder).toSet()
        return (paths + there.filter { saveFolder(it) in folders }).filter(::isSave).distinct().sorted()
    }

    /** The emulator's base folder, or its first candidate when none exists yet. */
    fun base(storage: String, exists: (String) -> Boolean): String =
        bases.map { if (it.isEmpty()) storage else "$storage/$it" }.let { all -> all.firstOrNull { exists("$it/${folders.first().substringBefore('/')}") } ?: all.first() }

    companion object {
        private fun androidData(pkg: String) = listOf("Android/data/$pkg/files")

        /**
         * What Dolphin keeps in its GC folder that isn't a memory card: the console's settings
         * (SRAM.raw, rewritten as it exits), and the dumps of the console's IPL, fonts and DSP.
         */
        private val DOLPHIN_OWN = setOf(
            "sram.raw", "ipl.bin", "font_ansi.bin", "font_sjis.bin", "font_western.bin", "font_japanese.bin",
            "dsp_rom.bin", "dsp_coef.bin",
        )

        /**
         * The Wii's own titles (the System Menu and its like): Dolphin rewrites setting.txt and
         * play_rec.dat there at every disc's start, whichever the game.
         */
        private val WII_SYSTEM = listOf("Wii/title/00000001/")
        /** A Wii title's folder, and a PSP save's: all in it is one save. */
        private val WII_SAVE = Regex("^Wii/title/[^/]+/[^/]+/")
        private val PSP_SAVE = Regex("^PSP/SAVEDATA/[^/]+/")

        /** By RomM platform: the emulator Genkan launches for it and where its saves are. */
        val BY_PLATFORM = mapOf(
            // It writes its cards readable by itself only (mkstemp's 0600), out of even Shizuku's reach:
            // what goes in never comes out again.
            "psx" to WatchedEmulator("duckstation", androidData("com.github.stenzek.duckstation"), listOf("memcards"), privileged = true, keepsPrivate = true),
            "ngc" to WatchedEmulator("dolphin", androidData("org.dolphinemu.dolphinemu"), listOf("GC"), privileged = true, notSaves = DOLPHIN_OWN),
            "wii" to WatchedEmulator("dolphin", androidData("org.dolphinemu.dolphinemu"), listOf("Wii/title"), privileged = true, notSaves = DOLPHIN_OWN, notSaveFolders = WII_SYSTEM, saveFolders = WII_SAVE),
            // PPSSPP's memory stick: a folder chosen in PPSSPP, or PSP/ at the root of storage.
            "psp" to WatchedEmulator("ppsspp", listOf("ppsspp", "", "PPSSPP"), listOf("PSP/SAVEDATA"), privileged = false, saveFolders = PSP_SAVE),
        )

        /**
         * The built-in player's, by platform, for a core that keeps its saves in a folder of its own
         * (CoreDef.savesFolder). Dolphin's User folder also holds its config and shader cache: only
         * the memory cards' GC folder is watched, and for a Wii game its NAND's save folder
         * (Wii/title). The files are standalone Dolphin's, under the same paths, so the two share
         * saves through RomM.
         */
        val BUILT_IN = mapOf(
            "ngc" to WatchedEmulator("dolphin", listOf("Genkan/saves/dolphin/User"), listOf("GC"), privileged = false, notSaves = DOLPHIN_OWN),
            "wii" to WatchedEmulator("dolphin", listOf("Genkan/saves/dolphin/User"), listOf("Wii/title"), privileged = false, notSaves = DOLPHIN_OWN, notSaveFolders = WII_SYSTEM, saveFolders = WII_SAVE),
            // Flycast's VMUs, one per game (reicast_per_content_vmus), in its saves folder.
            "dc" to WatchedEmulator("flycast", listOf("Genkan/saves"), listOf("flycast"), privileged = false),
        )
    }
}

/** Which files a session changed: new ones, and ones whose size or time moved. */
object SaveSnapshot {
    data class Entry(val path: String, val size: Long, val modified: Long)

    fun parse(lines: Array<String>): Map<String, Entry> = lines.mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 3) return@mapNotNull null
        Entry(parts[0], parts[1].toLongOrNull() ?: return@mapNotNull null, parts[2].toLongOrNull() ?: return@mapNotNull null)
    }.associateBy { it.path }

    fun changed(before: Map<String, Entry>, after: Map<String, Entry>): List<String> =
        after.values.filter { now -> before[now.path].let { it == null || it.size != now.size || it.modified != now.modified } }
            .map { it.path }.sorted()
}

/**
 * What a watched emulator's save folders held when each game started ([Snapshot]), one small file
 * a game under [dir]: Android may end the launcher while the game plays, and what the play made
 * must still be told apart once it's over.
 */
class SnapshotStore(private val dir: File) {
    data class Snapshot(val base: String, val entries: Map<String, SaveSnapshot.Entry>)

    @Synchronized
    fun put(romId: Long, snapshot: Snapshot) {
        dir.mkdirs()
        val part = File(dir, "$romId.part")
        part.writeText((listOf(snapshot.base) + snapshot.entries.values.map { "${it.path}\t${it.size}\t${it.modified}" }).joinToString("\n"))
        if (!part.renameTo(file(romId))) part.delete()
    }

    @Synchronized
    fun get(romId: Long): Snapshot? {
        val lines = runCatching { file(romId).readLines() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return Snapshot(lines.first(), SaveSnapshot.parse(lines.drop(1).toTypedArray()))
    }

    @Synchronized
    fun forget(romId: Long) {
        file(romId).delete()
    }

    private fun file(romId: Long) = File(dir, "$romId.txt")

    companion object {
        const val FOLDER = "save-snapshots"
    }
}

/**
 * The watched saves being put in place, one small file a game under [dir] while it lasts: such a
 * save is several files, and Genkan ended between two of them would leave a mix of two saves.
 */
class PlacementLog(private val dir: File) {
    /**
     * Files going under [base]: the ones [kept] are copied in [backup] and go back from there, the
     * ones [added] weren't there before.
     */
    data class Placement(
        val emulator: String, val base: String, val privileged: Boolean, val backup: String,
        val kept: List<String>, val added: List<String>,
    )

    fun begin(romId: Long, placement: Placement) = WholeFile.write(file(romId)) { out ->
        out.write(
            JSONObject().put("emulator", placement.emulator).put("base", placement.base).put("privileged", placement.privileged)
                .put("backup", placement.backup).put("kept", JSONArray(placement.kept)).put("added", JSONArray(placement.added))
                .toString().toByteArray(),
        )
    }

    fun get(romId: Long): Placement? = runCatching {
        val o = JSONObject(file(romId).readText())
        fun paths(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }
        Placement(o.getString("emulator"), o.getString("base"), o.getBoolean("privileged"), o.getString("backup"), paths("kept"), paths("added"))
    }.getOrNull()

    fun pending(): List<Long> = dir.listFiles().orEmpty().mapNotNull { it.name.removeSuffix(".json").toLongOrNull() }

    fun done(romId: Long) {
        file(romId).delete()
    }

    private fun file(romId: Long) = File(dir, "$romId.json")

    companion object {
        const val FOLDER = "save-placing"
    }
}
