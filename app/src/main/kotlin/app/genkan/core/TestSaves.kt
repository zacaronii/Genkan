package app.genkan.core

import android.util.Log
import app.genkan.saves.WholeFile
import java.io.File

/**
 * Where a test play (TestMode: a device round's) keeps what it writes: a scratch folder of
 * Genkan's own, never the owner's saves. The game's battery save and its save states are copied in
 * when it starts, so it plays and loads as it would (with the last test play's own resume state, so
 * Continue can be tried); nothing is ever copied back, so a test play
 * that saves, crashes or ends any other way leaves the real files as they were. A core's own
 * saves folder (a memory card's, a memory stick's) starts empty there; a core that would keep its
 * cards elsewhere is told to use that folder ([CoreDef.testVariables]). What a core writes among its
 * system files goes to a scratch copy of those too ([systemCopy]).
 *
 * A PS2 game gets a newly formatted memory card there ([ps2Card]), not a copy of its own.
 *
 * A PS2 state copied in was saved with the owner's card, and the test play's is another, empty one.
 * A state holds no card contents, only each card's checksum and where an access to it had got to
 * (LRPS2's Sio.c, sio2Freeze). With another checksum the core takes the cards out for a moment after
 * the load, so a game that checks for that reads the card again and finds it empty. What the game had
 * already read is in its memory, as the state has it; what it saves goes to the test play's card.
 * Read from the core's source, not tried on a device.
 */
object TestSaves {
    const val FOLDER = "test-saves"

    /** Where a play writes: its battery save, the core's own saves folder, its save states. */
    data class Paths(val saveFile: File, val savesDirectory: File, val statesDirectory: File)

    /** Where a play writes: [real] for a play of the owner's, the scratch counterparts for a [test] play. */
    fun pathsFor(test: Boolean, root: File, coreId: String, gameKey: String, real: Paths): Paths =
        if (test) redirect(root, coreId, gameKey, real) else real

    /**
     * [real]'s scratch counterparts under [root] (files/test-saves), for [coreId]'s game [gameKey]:
     * each game's apart, and nothing under [root] is ever a real path.
     */
    fun redirect(root: File, coreId: String, gameKey: String, real: Paths): Paths {
        val game = File(File(root, coreId), safe(gameKey))
        return Paths(
            saveFile = File(File(game, "battery"), real.saveFile.name),
            savesDirectory = File(game, "saves"),
            statesDirectory = File(game, "states"),
        )
    }

    /**
     * Makes [scratch] fresh for a test play and copies [real]'s battery save and save states in.
     * False when anything fails: the test play then doesn't start, rather than writing to [real].
     */
    fun prepare(real: Paths, scratch: Paths): Boolean = runCatching {
        // Where the last test play of the game was left (its resume state, SaveStates.RESUME) is
        // carried to this one, so Continue can be tried; it never leaves the scratch.
        val resume = RESUME_FILES.mapNotNull { name -> File(scratch.statesDirectory, name).takeIf { it.isFile }?.let { Triple(name, it.readBytes(), it.lastModified()) } }
        // Fresh each start otherwise: what a test play wrote before is nothing to this one.
        for (dir in listOf(scratch.saveFile.parentFile!!, scratch.savesDirectory, scratch.statesDirectory)) {
            if (dir.exists() && !dir.deleteRecursively()) return false
            if (!dir.mkdirs()) return false
        }
        if (real.saveFile.isFile) copyKeepingTime(real.saveFile, scratch.saveFile)
        // The cartridge's clock beside it, where it has one.
        val clock = CoreSaves.clockFor(real.saveFile)
        if (clock.isFile) copyKeepingTime(clock, CoreSaves.clockFor(scratch.saveFile))
        if (real.statesDirectory.isDirectory) {
            // Their times too: a state's time is when it was saved, as the player shows it.
            real.statesDirectory.listFiles()?.filter { it.isFile }?.forEach { copyKeepingTime(it, File(scratch.statesDirectory, it.name)) }
        }
        resume.forEach { (name, bytes, at) -> File(scratch.statesDirectory, name).apply { writeBytes(bytes) }.setLastModified(at) }
        true
    }.getOrDefault(false)

    /** The resume states' file names, the newest and the two kept before it (SaveStates.RESUME…), and their pictures. */
    private val RESUME_FILES = listOf(
        "resume.state.gz", "resume.1.state.gz", "resume.2.state.gz",
        "resume.png", "resume.1.png", "resume.2.png",
    )

    /**
     * The system folder's scratch copy under [root], made fresh from [real] for each test play: cores
     * write there as well as read. The Dreamcast's system memory, the PS2's, its shared memory cards
     * and the DS's Wi-Fi settings are there; every other core keeps such files in its saves folder,
     * which a test play has of its own. All of it is copied, not a list of known files, but for the
     * top folders [without], other cores' bundled files. Null when it can't be made: the test play
     * then doesn't start.
     */
    fun systemCopy(real: File, root: File, without: Set<String> = emptySet()): File? = runCatching {
        val copy = File(root, SYSTEM)
        if (copy.exists() && !copy.deleteRecursively()) return null
        if (!copy.mkdirs()) return null
        for (top in real.listFiles() ?: return null) {
            if (top.name in without) continue
            for (file in top.walkTopDown()) {
                val to = File(copy, file.relativeTo(real).path)
                if (file.isDirectory) check(to.mkdirs()) { "couldn't make $to" } else copyKeepingTime(file, to)
            }
        }
        copy
    }.getOrNull()

    /** A test play's own PS2 card in its scratch [saves] folder, formatted and empty; null when it can't be made. */
    fun ps2Card(saves: File): File? = runCatching {
        File(saves, "card.ps2").also { card -> WholeFile.write(card) { it.write(Ps2Card.formatted()) } }
    }.onFailure { Log.w("TestSaves", "No memory card for the test play", it) }.getOrNull()

    /** Beside the cores' scratch folders: one copy, as one game plays at a time. */
    private const val SYSTEM = "system"

    private fun copyKeepingTime(from: File, to: File) {
        from.copyTo(to, overwrite = true)
        to.setLastModified(from.lastModified())
    }

    /** Deletes every test play's scratch: TestMode turned off. */
    fun clear(root: File) {
        root.deleteRecursively()
    }

    private fun safe(key: String): String = key.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "_" }
}
