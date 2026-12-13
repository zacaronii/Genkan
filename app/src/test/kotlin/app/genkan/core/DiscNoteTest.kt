package app.genkan.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class DiscNoteTest {
    @get:Rule val temp = TemporaryFolder()

    private val file by lazy { File(temp.root, "state.gz") }
    private val state = ByteArray(70_000) { (it * 7).toByte() }

    private fun zip(note: DiscNote?) = file.outputStream().use { out -> GZIPOutputStream(note?.into(out) ?: out).use { it.write(state) } }

    /** A gzip header with [flags] and [comment] after it, then some bytes. */
    private fun header(comment: ByteArray, flags: Int = 0x10): DiscNote? {
        file.writeBytes(byteArrayOf(0x1F, 0x8B.toByte(), 8, flags.toByte(), 0, 0, 0, 0, 0, 0) + comment + ByteArray(30) { 5 })
        return DiscNote.of(file)
    }

    private fun header(comment: String) = header(comment.toByteArray(Charsets.UTF_8))

    @Test
    fun `a note reads back, and the file holds what it did without one`() {
        for (note in listOf(DiscNote(1, 2), DiscNote(2, 3), DiscNote(12, 12), DiscNote(99, 99))) {
            zip(note)
            assertEquals(note, DiscNote.of(file))
            assertArrayEquals(state, GZIPInputStream(file.inputStream()).use { it.readBytes() })
        }
        zip(null)
        assertNull(DiscNote.of(file))
        assertNull(DiscNote.of(File(temp.root, "none")))
    }

    @Test
    fun `only a game on several discs gets a note`() {
        assertEquals(DiscNote(1, 2), DiscNote.at(0, 2))
        for ((index, total) in listOf(0 to 0, 0 to 1, -1 to 2, 2 to 2, 0 to 100)) assertNull("$index of $total", DiscNote.at(index, total))
    }

    @Test
    fun `anything but disc N of M with small numbers is no note`() {
        assertEquals(DiscNote(2, 3), header("disc 2/3\u0000"))
        val bad = listOf(
            "", "disc", "disc 2", "disc 2/", "disc /3", "disc 0/3", "disc 4/3", "disc 1/1", "disc 1/0", "disc 02/3", "disc 2/03", "disc 100/100", "disc 1/100",
            "disc 99999999999999999999/99999999999999999999", "disc -1/3", "disc 2/-3", "disc +2/3", "disc 2/3 ", " disc 2/3", "disc 2/3\n", "DISC 2/3", "Disc 2/3",
            "disc 2.0/3", "disc 2/3/4", "disc 2 of 3", "disc \u0662/\u0663", "disc \uFF12/3", "../../x", "x".repeat(100_000),
        )
        for (comment in bad) assertNull("\"${comment.take(40)}\"", header(comment + "\u0000"))
        // Not ended within the longest note's length.
        assertNull(header("disc 2/3"))
        // Other things in the header, which a note never comes with.
        for (flags in listOf(0, 0x01, 0x02, 0x04, 0x08, 0x12, 0x14, 0x18, 0x30, 0xFF)) assertNull("flags $flags", header("disc 2/3\u0000".toByteArray(), flags))
    }

    @Test
    fun `a file cut short or of another kind has no note`() {
        zip(DiscNote(2, 3))
        val whole = file.readBytes()
        for (size in 0 until 19) {
            file.writeBytes(whole.copyOf(size))
            assertNull("$size bytes", DiscNote.of(file))
        }
        file.writeText("<html>disc 2/3</html>")
        assertNull(DiscNote.of(file))
    }

    @Test
    fun `it says what's missing`() {
        assertEquals("disc 2 of 3, and there is 1 disc here", DiscNote(2, 3).missing(1))
        assertEquals("disc 2 of 3, and there are 2 discs here", DiscNote(2, 3).missing(2))
        assertEquals("disc 2 of 3, and there are 0 discs here", DiscNote(2, 3).missing(0))
    }
}
