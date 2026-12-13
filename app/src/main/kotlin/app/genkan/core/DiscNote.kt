package app.genkan.core

import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream

/**
 * Which disc was in as a state was kept: disc [disc] of [total], for a game on several. The cores'
 * own states don't say, and a game that finds another disc than its state knew can hang.
 *
 * Kept in the comment of the state file's gzip header, which every reader skips: an older build
 * loads the state as it always did, and the note goes through RomM with the file. So it can come
 * from anywhere: only "disc 2/3" with small numbers counts, anything else is no note ([of]).
 */
data class DiscNote(val disc: Int, val total: Int) {

    /** "disc 2 of 3", for the player. */
    val label: String get() = "disc $disc of $total"

    /** Why a state with this note can't be loaded where there are [here] discs. */
    fun missing(here: Int): String = "$label, and there ${if (here == 1) "is 1 disc" else "are $here discs"} here"

    /** Puts this note in the gzip header about to be written to [out]. */
    fun into(out: OutputStream): OutputStream = Noting(out, "disc $disc/$total".toByteArray(Charsets.US_ASCII))

    /** The header's first ten bytes pass with the comment's flag set, then the comment goes in, ended with a zero. */
    private class Noting(out: OutputStream, private val comment: ByteArray) : FilterOutputStream(out) {
        private var at = 0

        override fun write(b: Int) {
            out.write(if (at == FLAGS) b or COMMENT else b)
            if (++at == HEADER) {
                out.write(comment)
                out.write(0)
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var done = 0
            while (done < len && at < HEADER) write(b[off + done++].toInt() and 0xFF)
            if (done < len) out.write(b, off + done, len - done)
        }
    }

    companion object {
        private const val HEADER = 10
        private const val FLAGS = 3
        private const val COMMENT = 0x10
        private const val MAX = 99
        /** The longest note, "disc 99/99", with the zero after it. */
        private const val LONGEST = 11
        private val NOTE = Regex("disc ([1-9][0-9]?)/([1-9][0-9]?)")

        /** Disc [index] (from 0) of [total], or null for a game on one, or numbers a note can't hold. */
        fun at(index: Int, total: Int): DiscNote? = DiscNote(index + 1, total).takeIf { it.holds() }

        private fun DiscNote.holds() = total in 2..MAX && disc in 1..total

        /** The note in [file]'s gzip header; null when it has none, or anything but a note as [into] writes it. */
        fun of(file: File): DiscNote? = runCatching {
            val start = ByteArray(HEADER + LONGEST)
            val read = file.inputStream().use { input ->
                var n = 0
                while (n < start.size) {
                    val more = input.read(start, n, start.size - n)
                    if (more < 0) break
                    n += more
                }
                n
            }
            if (read <= HEADER || start[0] != 0x1F.toByte() || start[1] != 0x8B.toByte() || start[FLAGS].toInt() != COMMENT) return null
            val end = (HEADER until read).firstOrNull { start[it] == 0.toByte() } ?: return null
            val (disc, total) = NOTE.matchEntire(String(start, HEADER, end - HEADER, Charsets.ISO_8859_1))?.destructured ?: return null
            DiscNote(disc.toInt(), total.toInt()).takeIf { it.holds() }
        }.getOrNull()
    }
}
