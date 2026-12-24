package app.genkan.core

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * A DS card's id for the Yomikata catalog, from the header at the start of its file: the
 * 4-character game code at 0x0C, with no prefix. Its build is the CRC-32 of the header's first
 * 0x160 bytes. Yomikata's rule (identify.py, identify_cart).
 */
object DsCartridge {

    private const val HEADER = 0x160
    private const val CODE = 0x0C
    private val GAME_CODE = Regex("[A-Z0-9]{4}")

    /** [file]'s id, or null when it's too short to hold a header, has no game code, or can't be read. */
    fun of(file: File): CartridgeId? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            if (f.length() < HEADER) return@use null
            of(ByteArray(HEADER).also { f.readFully(it) })
        }
    }.getOrNull()

    /** The id from a card's first 0x160 bytes. */
    fun of(head: ByteArray): CartridgeId? {
        if (head.size < HEADER) return null
        val code = String(head, CODE, 4, Charsets.ISO_8859_1)
        if (!GAME_CODE.matches(code)) return null
        val crc = CRC32().apply { update(head, 0, HEADER) }.value
        return CartridgeId(code, "%08x".format(crc))
    }
}
