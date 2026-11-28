package app.genkan.core

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * A 3DS game's id for the Yomikata catalog, from its first partition's NCCH header: the product code
 * at 0x150 (`CTR-P-AXXJ`). Its build is the CRC-32 of that header's 0x200 bytes. A card image (.3ds,
 * .cci: "NCSD" at 0x100) names where the partition starts at 0x120, in 0x200-byte units; a bare NCCH
 * (.cxi) is the partition. Yomikata's rule (docs/format.md, "3DS"; its identify's ncch).
 */
object ThreeDsCartridge {

    /** The NCCH header's size, and how far the partition's start is counted in. */
    const val HEADER = 0x200
    private const val MAGIC = 0x100
    private const val PARTITION0 = 0x120
    private const val CODE = 0x150

    /** [file]'s id, or null when it isn't a 3DS image with a product code, or can't be read. */
    fun of(file: File): CartridgeId? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            if (f.length() < HEADER) return@use null
            val head = ByteArray(HEADER)
            f.readFully(head)
            val at = when (magic(head)) {
                "NCSD" -> (le32(head, PARTITION0) and 0xFFFFFFFFL) * HEADER
                "NCCH" -> 0L
                else -> return@use null
            }
            if (at + HEADER > f.length()) return@use null
            val ncch = ByteArray(HEADER)
            f.seek(at)
            f.readFully(ncch)
            ofNcch(ncch)
        }
    }.getOrNull()

    /** The id from an NCCH header's 0x200 bytes ([ncch]). */
    fun ofNcch(ncch: ByteArray): CartridgeId? {
        if (ncch.size < HEADER || magic(ncch) != "NCCH") return null
        val code = String(ncch, CODE, 16, Charsets.ISO_8859_1).substringBefore('\u0000')
        if (!PRODUCT_CODE.matches(code)) return null
        val crc = CRC32().apply { update(ncch, 0, HEADER) }.value
        return CartridgeId(code, "%08x".format(crc))
    }

    private fun magic(bytes: ByteArray) = String(bytes, MAGIC, 4, Charsets.ISO_8859_1)

    private fun le32(bytes: ByteArray, at: Int): Long =
        (0..3).fold(0L) { value, i -> value or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }

    private val PRODUCT_CODE = Regex("CTR-[A-Z]-[A-Z0-9]{4}")
}
