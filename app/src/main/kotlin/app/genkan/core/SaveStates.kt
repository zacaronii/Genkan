package app.genkan.core

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * A game's save states in the built-in player: slots 1 to [SLOTS], [BEFORE_LOAD], the state
 * taken just before a load so a mis-press can be undone, and [RESUME], where the game was left
 * (taken on its own as the game is left, never into a slot: see [Resume]). Each is the core's state, gzipped, after
 * a line naming the core that wrote it ([header]): a state is only handed back to that core.
 * Kept in [dir] (Genkan's own storage, apart from the battery save, never synced): saving into a
 * used slot keeps the state it held once, as `.bak`.
 *
 * A state of a game on several discs says which was in ([DiscNote]). [discsHere] is how many the game
 * has on this device, null when that isn't known: a state from another number of discs can't be loaded
 * ([missing]), and no play or sync pushes it out, so it's there when the discs are.
 */
class SaveStates(private val dir: File, private val core: String, private val discsHere: () -> Int? = { null }) {

    sealed interface Read {
        class State(val bytes: ByteArray, val savedAt: Long) : Read
        data object Empty : Read
        /** A state, but another core's: it can't be loaded into this one. */
        data class OtherCore(val core: String) : Read
        data class Unreadable(val reason: String) : Read
        /** This core's state is there, saved at [savedAt]: its header alone was read ([peek]). */
        data class Present(val savedAt: Long) : Read
    }

    fun file(slot: Int): File = File(dir, when (slot) {
        BEFORE_LOAD -> "before-load.state.gz"
        RESUME -> "resume.state.gz"
        RESUME_BEFORE -> "resume.1.state.gz"
        RESUME_BEFORE_THAT -> "resume.2.state.gz"
        else -> "slot$slot.state.gz"
    })

    /** [slot]'s picture, the screen as it was saved (PNG), beside its state; none for older states. */
    fun picture(slot: Int): File = File(dir, file(slot).name.removeSuffix(".state.gz") + ".png")

    /** Keeps [png] as [slot]'s picture, written whole before it replaces the one before. */
    fun writePicture(slot: Int, png: ByteArray) {
        dir.mkdirs()
        val target = picture(slot)
        val part = File(dir, target.name + ".part")
        part.writeBytes(png)
        if (!part.renameTo(target)) part.delete()
    }

    /**
     * Says of the resume state just kept whether its play loaded no state ([fromStart]): it then goes
     * with the save the game started with, and isn't the older state's later self ([resumeFromStart]).
     */
    fun markResume(fromStart: Boolean) {
        val mark = File(dir, FROM_START)
        val at = savedAt(RESUME)
        if (fromStart && at != null) mark.writeText(at.toString()) else mark.delete()
    }

    /** Whether the resume state here is of a play that loaded no state; false when nobody said so. */
    fun resumeFromStart(): Boolean = savedAt(RESUME)?.let { at ->
        runCatching { File(dir, FROM_START).takeIf { it.isFile }?.readText() }.getOrNull() == at.toString()
    } ?: false

    /** The disc that was in as [slot] was saved; null when its state doesn't say. */
    fun disc(slot: Int): DiscNote? = DiscNote.of(file(slot))

    /** The disc [slot]'s state needs, when the game's discs here aren't the ones it was saved with; else null. */
    fun missing(slot: Int): DiscNote? = disc(slot)?.takeIf { note -> discsHere()?.let { it != note.total } ?: false }

    /** When [slot] was saved, or null when it's empty. */
    fun savedAt(slot: Int): Long? = file(slot).takeIf { it.isFile }?.lastModified()

    /**
     * Writes [state] into [slot]; what the slot held is kept as its `.bak` (the one before it is let
     * go). The state is written whole to a `.part` first: a write that fails or is cut short leaves
     * the slot as it was. For [RESUME], [rotate] false replaces the newest resume state in place
     * instead of moving the kept ones along ([Resume.keepAs]). [disc] is the one in now, for a game on several.
     */
    fun write(slot: Int, state: ByteArray, rotate: Boolean = true, disc: DiscNote? = null) {
        dir.mkdirs()
        val target = file(slot)
        val part = File(dir, target.name + ".part")
        try {
            java.io.FileOutputStream(part).use { out ->
                // Closed, not only finished: the zip's native memory goes with it, not some time later.
                GZIPOutputStream(disc?.into(out) ?: out).use { zipped ->
                    zipped.write(header(core))
                    zipped.write(state)
                    zipped.finish()
                    // On storage before it takes the other's place: a battery gone flat can keep the
                    // rename and lose the contents.
                    if (slot != BEFORE_LOAD) out.fd.sync()
                }
            }
        } catch (e: IOException) {
            part.delete()
            throw e
        }
        if (slot == RESUME && rotate) return keepResume(part)
        if (slot == RESUME) {
            // In place: a rename that fails leaves the newest as it was.
            if (!part.renameTo(target)) {
                part.delete()
                throw IOException("couldn't save it")
            }
            // Its picture was the state's it replaced.
            picture(RESUME).delete()
            return
        }
        val bak = File(dir, target.name + ".bak")
        val kept = target.isFile && slot != BEFORE_LOAD
        if (kept) {
            bak.delete()
            target.renameTo(bak)
        }
        if (!part.renameTo(target)) {
            part.delete()
            // What the slot held goes back in place.
            if (kept) bak.renameTo(target)
            throw IOException("couldn't save it")
        }
    }

    /**
     * Puts a slot's `.bak` back where the slot is empty: a kill between [write]'s two renames leaves
     * it so. Only as the player starts, before anything is saved: during a save it looks the same.
     */
    fun restoreSlots() = (1..SLOTS).map(::file).filter { !it.exists() }.forEach { slot ->
        val bak = File(dir, slot.name + ".bak")
        if (bak.isFile) bak.renameTo(slot)
    }

    /**
     * The newest resume state ([part], written whole) takes its place, the last three kept: the one
     * before goes to [RESUME_BEFORE], that one to [RESUME_BEFORE_THAT], the oldest is let go. A choice
     * of Start by mistake can't lose a long session: it's still among them. A rename that fails puts
     * every one back as it was. One that waits for its discs ([missing]) isn't let go while another
     * can be: the oldest that doesn't wait goes instead.
     */
    private fun keepResume(part: File) {
        // The one .bak a resume state had before three were kept is the one before it.
        val legacy = File(dir, file(RESUME).name + ".bak")
        if (legacy.isFile && !file(RESUME_BEFORE).exists()) legacy.renameTo(file(RESUME_BEFORE)) else legacy.delete()
        val all = listOf(RESUME, RESUME_BEFORE, RESUME_BEFORE_THAT)
        val last = all.lastOrNull { missing(it) == null } ?: RESUME_BEFORE_THAT
        // Newest first: each up to the last moves one along, and the last is let go.
        val moving = all.take(all.indexOf(last) + 1)
        val dropped = File(dir, file(RESUME_BEFORE_THAT).name + ".dropped")
        dropped.delete()
        if (file(last).isFile) file(last).renameTo(dropped)
        for ((from, to) in moving.zipWithNext().reversed()) if (file(from).isFile) file(from).renameTo(file(to))
        if (!part.renameTo(file(RESUME))) {
            part.delete()
            // Back as they were.
            for ((from, to) in moving.zipWithNext()) if (file(to).isFile) file(to).renameTo(file(from))
            if (dropped.isFile) dropped.renameTo(file(last))
            throw IOException("couldn't save it")
        }
        dropped.delete()
        // Each picture goes along with its state; the newest has none until it's written.
        picture(last).delete()
        for ((from, to) in moving.zipWithNext().reversed()) picture(from).renameTo(picture(to))
        picture(RESUME).delete()
    }

    /**
     * Takes [incoming], another device's resume state written whole in [dir], as where the game was
     * left. The one here moves along the kept ones as for a play's, where the Load page shows it.
     */
    fun takeResume(incoming: File) = keepResume(incoming)

    /**
     * [slot]'s state, read straight into one array of its own size (the gzip trailer gives it), so a
     * big state (a Wii's, at 2x) needs no more memory than itself: no growing buffer, no copy.
     */
    fun read(slot: Int): Read = open(slot) { input, total, headerLength ->
        val size = total - headerLength
        val bytes = if (total < 0 || size > Int.MAX_VALUE) {
            input.readBytes()
        } else {
            ByteArray(size.toInt()).also { java.io.DataInputStream(input).readFully(it) }
        }
        // More than the trailer said: not a state Genkan wrote whole.
        if (total >= 0 && input.read() != -1) return@open Read.Unreadable("its size doesn't match")
        if (bytes.isEmpty()) Read.Unreadable("it's empty") else Read.State(bytes, file(slot).lastModified())
    }

    /**
     * Whether [slot] holds a state this core can load, from its header line alone ([Read.Present]),
     * else why not: what the Continue question and the menus need, without the state itself.
     */
    fun peek(slot: Int): Read = open(slot) { _, _, _ -> Read.Present(file(slot).lastModified()) }

    /** Why [file] (one just downloaded) can't be one of this core's states, from its header; null when it can. */
    fun problemWith(file: File): String? = when (val read = openFile(file) { _, _, _ -> Read.Present(file.lastModified()) }) {
        is Read.Unreadable -> read.reason
        is Read.OtherCore -> "it's another core's (${read.core})"
        Read.Empty -> "it's empty"
        else -> null
    }

    /**
     * Opens [slot]'s file, reads and checks its header line, and hands [body] the stream just after
     * it, the uncompressed size (-1 when unknown) and the header's length with its newline.
     */
    private inline fun open(slot: Int, body: (java.io.InputStream, Long, Int) -> Read): Read = openFile(file(slot), body)

    private inline fun openFile(file: File, body: (java.io.InputStream, Long, Int) -> Read): Read {
        if (!file.isFile) return Read.Empty
        return try {
            GZIPInputStream(file.inputStream().buffered(BUFFER), BUFFER).use { input ->
                val header = java.io.ByteArrayOutputStream()
                while (true) {
                    val b = input.read()
                    if (b == -1) return Read.Unreadable(if (header.size() == 0) "it's empty" else "it isn't a Genkan state")
                    if (b == '\n'.code) break
                    if (header.size() >= MAX_HEADER) return Read.Unreadable("it isn't a Genkan state")
                    header.write(b)
                }
                val line = header.toString(Charsets.US_ASCII.name()).split(' ')
                if (header.size() == 0 || line.size != 3 || line[0] != MAGIC || line[1] != VERSION) return Read.Unreadable("it isn't a Genkan state")
                if (line[2] != core) return Read.OtherCore(line[2])
                body(input, uncompressedSize(file), header.size() + 1)
            }
        } catch (e: EOFException) {
            Read.Unreadable("the file is cut short")
        } catch (e: IOException) {
            Read.Unreadable(e.message ?: "it can't be read")
        }
    }

    /** The uncompressed size a gzip file's trailer gives (its last four bytes, little-endian); -1 when it can't. */
    private fun uncompressedSize(file: File): Long = runCatching {
        java.io.RandomAccessFile(file, "r").use {
            if (it.length() < 18) return -1
            it.seek(it.length() - 4)
            Integer.reverseBytes(it.readInt()).toLong() and 0xFFFFFFFFL
        }
    }.getOrDefault(-1)

    companion object {
        const val SLOTS = 4
        /** The folder in Genkan's files the states are kept in. */
        const val FOLDER = "states"
        /** The state the game was in before the last load. */
        const val BEFORE_LOAD = 0
        /** Where the game was left: taken as it's left, offered when it starts again ([Resume]). */
        const val RESUME = -1
        /** The resume states before the newest: the one before it, and the one before that. */
        const val RESUME_BEFORE = -2
        const val RESUME_BEFORE_THAT = -3

        /** The resume states from before the play that's on: all of them, until [thisPlay] has kept its own as the newest. */
        fun before(thisPlay: Boolean): Set<Int> = setOf(RESUME_BEFORE, RESUME_BEFORE_THAT) + if (thisPlay) emptySet() else setOf(RESUME)
        private const val FROM_START = "resume.from-start"
        private const val MAGIC = "GENKAN-STATE"
        private const val VERSION = "1"
        private const val MAX_HEADER = 128
        private const val BUFFER = 64 * 1024

        fun header(core: String): ByteArray = "$MAGIC $VERSION $core\n".toByteArray(Charsets.US_ASCII)

        /** Where a game's states are kept, under [root] (`files/states`). */
        fun dirFor(root: File, core: String, gameKey: String): File = File(root, "$core/$gameKey")

        /**
         * Removes a removed game's states, whichever core wrote them; but a resume state that
         * [comesBack] doesn't know, by its time, stays with its picture: it's nowhere else, and the
         * game may be downloaded again. It stays under [aside], a folder no game is played from, until
         * [bringBack]: the same id can be another game's by then. Says whether one stayed there; one
         * that couldn't be moved is left where it was, and so is the one kept before it.
         */
        fun forget(root: File, gameKey: String, aside: String, comesBack: (Long) -> Boolean = { true }): Boolean {
            var stayed = false
            root.listFiles()?.forEach { core ->
                settleAside(core, aside)
                val states = SaveStates(File(core, gameKey), core.name)
                val at = states.savedAt(RESUME)
                if (at == null || comesBack(at)) {
                    states.dir.deleteRecursively()
                } else {
                    val stays = setOf(states.file(RESUME).name, states.picture(RESUME).name, FROM_START)
                    states.dir.listFiles()?.forEach { if (it.name !in stays) it.deleteRecursively() }
                    if (states.dir.renameTo(arriving(core, aside))) {
                        settleAside(core, aside)
                        stayed = true
                    }
                }
            }
            return stayed
        }

        /** Where a state on its way to [aside] is first, whole, so the one there goes only once this one is safe. */
        private fun arriving(core: File, aside: String) = File(core, "$aside.new")

        /** Puts what has arrived in [aside]'s place, also where that was cut off: one never brought back is older. */
        private fun settleAside(core: File, aside: String) {
            val arrived = arriving(core, aside)
            if (!arrived.isDirectory) return
            File(core, aside).deleteRecursively()
            arrived.renameTo(File(core, aside))
        }

        /** The states kept under [aside] are [gameKey]'s again; not where it has some by now. */
        fun bringBack(root: File, gameKey: String, aside: String) {
            root.listFiles()?.forEach { core ->
                settleAside(core, aside)
                val kept = File(core, aside)
                val states = File(core, gameKey)
                if (kept.isDirectory && !states.exists()) kept.renameTo(states)
            }
        }
    }
}
