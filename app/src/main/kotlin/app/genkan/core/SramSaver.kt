package app.genkan.core

import android.util.Log
import app.genkan.saves.WholeFile
import java.io.File
import java.io.IOException

/**
 * Writes a game's battery save to [file] when it changed since the last write. Nothing is asked of
 * the core until [loaded] says a game is in it: a core with no game (its load failed) crashes when
 * asked for its save RAM, and the save file is left exactly as it was. [last] starts as the save
 * the game was started with, so an unchanged one isn't written again.
 *
 * The file may be another emulator's (RetroArch's, shared). When the core's save RAM isn't the size
 * of the save the game started with, the two judge the cartridge differently and the core didn't
 * take that save as it was: before the first write over it, the original is kept once beside it
 * ([KEEP_SUFFIX]), never over an earlier keep.
 *
 * Before the first write of a play, the save it started with is also kept in [previous], one play
 * back, when that's given: a save that went wrong isn't the only copy. A save that can't be
 * written (the storage full, the access withdrawn) is a [problem] to show, never the player's end:
 * the file stays as it was and the next call tries again.
 */
class SramSaver(
    private val file: File,
    private val loaded: () -> Boolean,
    private val read: () -> ByteArray,
    private var last: ByteArray? = null,
    private val previous: File? = null,
) {
    /** Why the last write failed, for the player to say; null when it didn't. */
    @Volatile var problem: String? = null
        private set

    /** The save the game started with, for the size check before the first write. */
    private val startedWith: ByteArray? = last
    private var written = false
    private var loadingState = false

    /** Writes the save if a game is loaded and it changed; true when it wrote. */
    @Synchronized
    fun save(): Boolean {
        if (!loaded() || loadingState) return false
        val sram = try {
            read()
        } catch (e: Exception) {
            Log.w(TAG, "No save from the core: $e")
            return false
        }
        if (sram.isEmpty()) return false
        if (sram.contentEquals(last)) {
            // What couldn't be written is no longer the game's save: nothing is left to say.
            problem = null
            return false
        }
        try {
            // No copy, no write: the save it would replace is still the only one.
            if (!written) {
                keepOriginal(sram)
                startedWith?.takeIf { it.isNotEmpty() }?.let { before -> previous?.let { keep -> WholeFile.write(keep) { it.write(before) } } }
            }
            WholeFile.write(file) { it.write(sram) }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save to $file; tried again", e)
            problem = reason(e)
            return false
        }
        problem = null
        written = true
        last = sram
        Log.i(TAG, "Saved ${sram.size} bytes to $file")
        return true
    }

    /**
     * Runs [load], which gives the core a save state and says so ([stateLoaded]): [save], from any
     * thread, writes nothing until it's over, and doesn't wait for it. In between, the save RAM is
     * already the state's and would go over the battery save.
     */
    fun <T> whileLoading(load: () -> T): T {
        // Waits for a save already on its way: it read the game's own.
        synchronized(this) { loadingState = true }
        return try {
            load()
        } finally {
            synchronized(this) { loadingState = false }
        }
    }

    /**
     * A save state was loaded: its save RAM is the core's now. That isn't the game saving, so it
     * isn't written over the battery save (another emulator's, maybe) until the game changes it.
     */
    @Synchronized
    fun stateLoaded() {
        if (!loaded()) return
        last = try {
            read()
        } catch (e: Exception) {
            Log.w(TAG, "No save from the core: $e")
            return
        }
        problem = null
    }

    /** Keeps the started-with save once, when the core's save RAM isn't its size. */
    private fun keepOriginal(sram: ByteArray) {
        val original = startedWith ?: return
        if (original.size == sram.size) return
        val keep = File(file.parentFile, file.name + KEEP_SUFFIX)
        if (keep.exists()) return
        WholeFile.write(keep) { it.write(original) }
        Log.i(TAG, "Kept the save as it was (${original.size} bytes; the core's is ${sram.size}) at $keep")
    }

    companion object {
        private const val TAG = "SramSaver"
        /** Beside a shared save the core didn't take as it was: the save before Genkan first wrote it. */
        const val KEEP_SUFFIX = ".before-genkan"

        /** [e] as the player reads it, short enough for a notice; the log has the whole of it. */
        fun reason(e: IOException): String = e.message.orEmpty().let {
            when {
                "ENOSPC" in it || "No space left" in it -> "the storage is full"
                "EACCES" in it || "EPERM" in it || "Permission denied" in it -> "Genkan isn't allowed to write there (All files access)"
                else -> "the save file couldn't be written"
            }
        }
    }
}
