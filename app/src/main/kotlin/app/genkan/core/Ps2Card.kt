package app.genkan.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.TimeZone

/**
 * A PS2 memory card's image, as PCSX2 and its libretro core keep it: 16,384 pages of 512 bytes, each
 * with 16 spare ones after it whose first 12 are its check bytes. An erased page is all 0xFF, spare too.
 *
 * A formatted card has a superblock (page 0), and its clusters (two pages each) are: the table of the
 * FAT's clusters (8), the FAT (9 to 40), then the files' own from 41 on, the first the root folder.
 * Two erase blocks at the end are the console's to write to safely, and start erased.
 */
object Ps2Card {
    const val PAGE = 512
    private const val SPARE = 16
    private const val PAGES = 16_384
    /** The image's size: 8 MB and the spare bytes. */
    const val SIZE = PAGES * (PAGE + SPARE)

    private const val MAGIC = "Sony PS2 Memory Card Format "
    private const val CLUSTER = 2 * PAGE
    private const val CLUSTERS = PAGES / 2
    private const val ENTRIES = CLUSTER / 4
    private const val FAT_TABLE = 8
    private const val FAT = 9
    private const val FAT_CLUSTERS = 32
    private const val FILES = FAT + FAT_CLUSTERS
    /** One past the last cluster files can have, counted from [FILES]. */
    private const val FILES_END = 8135

    private const val FREE = 0x7FFFFFFF
    private const val LAST = -1
    private const val ENTRY = 512
    private const val EXISTS = 0x8000

    /** An empty card, formatted at [now]: what a game finds in a card bought for it. */
    fun formatted(now: Long = System.currentTimeMillis()): ByteArray {
        val card = ByteArray(SIZE) { -1 }
        writePage(card, 0, superblock())
        val table = cluster().apply { (0 until FAT_CLUSTERS).forEach { putInt(it * 4, FAT + it) } }
        writeCluster(card, FAT_TABLE, table)
        for (i in 0 until FAT_CLUSTERS) {
            val part = cluster()
            for (j in 0 until ENTRIES) {
                val file = i * ENTRIES + j
                if (file in 1 until FILES_END) part.putInt(j * 4, FREE)
            }
            writeCluster(card, FAT + i, part)
        }
        val root = cluster()
        folderEntry(root, 0, ".", 0x8427, 2, now)
        folderEntry(root, ENTRY, "..", 0xA426, 0, now)
        writeCluster(card, FILES, root)
        return card
    }

    /**
     * Whether [card] has anything on it to keep. Blank and only formatted ones haven't; one that can't
     * be followed (another size, a broken chain) counts as having something.
     */
    fun hasSaves(card: ByteArray): Boolean = !isBlank(card) && root(card) != Root.EMPTY

    /** Whether [card] is a card a game can go on with: its size, its format, and its root folder followed to the end. */
    fun isWhole(card: ByteArray): Boolean = root(card) != Root.BROKEN

    /** Never formatted, or unformatted: a game offers to format it. */
    fun isBlank(card: ByteArray): Boolean = card.size == SIZE && card.all { it == (-1).toByte() }

    private enum class Root { EMPTY, HAS_SAVES, BROKEN }

    private fun root(card: ByteArray): Root {
        if (card.size != SIZE || !String(card, 0, MAGIC.length, Charsets.ISO_8859_1).startsWith(MAGIC)) return Root.BROKEN
        return try {
            followRoot(card)
        } catch (_: IndexOutOfBoundsException) {
            Root.BROKEN
        } catch (_: ArithmeticException) {
            Root.BROKEN
        }
    }

    private fun followRoot(card: ByteArray): Root {
        val top = ByteBuffer.wrap(readPage(card, 0)).order(ByteOrder.LITTLE_ENDIAN)
        // Another layout than the 8 MB card's: not read here.
        if (top.getShort(40).toInt() != PAGE || top.getShort(42).toInt() != 2) return Root.BROKEN
        val files = top.getInt(52)
        var at = top.getInt(60)
        val entries = readCluster(card, files + at).getInt(4)
        // It has at least itself and its parent, and at most what fits the card.
        if (entries !in 2..CLUSTERS * (CLUSTER / ENTRY)) return Root.BROKEN
        val followed = mutableSetOf<Int>()
        var found = Root.EMPTY
        var seen = 0
        while (true) {
            if (!followed.add(at)) return Root.BROKEN
            val part = readCluster(card, files + at)
            for (i in 0 until CLUSTER / ENTRY) {
                if (seen++ >= entries) break
                val exists = part.getShort(i * ENTRY).toInt() and EXISTS != 0
                val name = ByteArray(32) { part.get(i * ENTRY + 64 + it) }.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.ISO_8859_1)
                if (exists && name != "." && name != "..") found = Root.HAS_SAVES
            }
            if (seen >= entries) return found
            val table = readCluster(card, top.getInt(80 + at / ENTRIES / ENTRIES * 4))
            val next = readCluster(card, table.getInt(at / ENTRIES % ENTRIES * 4)).getInt(at % ENTRIES * 4)
            // The chain ends before the folder does.
            if (next >= 0 || next == LAST) return Root.BROKEN
            at = next and 0x7FFFFFFF
        }
    }

    private fun superblock(): ByteArray {
        val page = ByteBuffer.allocate(PAGE).order(ByteOrder.LITTLE_ENDIAN)
        page.put("${MAGIC}1.2.0.0".toByteArray(Charsets.ISO_8859_1))
        page.putShort(40, PAGE.toShort())
        page.putShort(42, 2)
        // Pages in an erase block.
        page.putShort(44, 16)
        page.putShort(46, 0xFF00.toShort())
        page.putInt(48, CLUSTERS)
        page.putInt(52, FILES)
        page.putInt(56, FILES_END)
        // The root folder's cluster, then the two erase blocks kept for safe writes.
        page.putInt(60, 0)
        page.putInt(64, 1023)
        page.putInt(68, 1022)
        page.putInt(80, FAT_TABLE)
        // No bad blocks: 32 places, all unused.
        (0 until 32).forEach { page.putInt(208 + it * 4, -1) }
        // A PS2 card, with check bytes, whose erased bytes are 0xFF.
        page.put(336, 2)
        page.put(337, 0x2B)
        return page.array()
    }

    private fun folderEntry(into: ByteBuffer, at: Int, name: String, mode: Int, length: Int, now: Long) {
        repeat(ENTRY) { into.put(at + it, 0) }
        into.putShort(at, mode.toShort())
        into.putInt(at + 4, length)
        time(now).forEachIndexed { i, b -> into.put(at + 8 + i, b); into.put(at + 24 + i, b) }
        name.toByteArray(Charsets.ISO_8859_1).forEachIndexed { i, b -> into.put(at + 64 + i, b) }
    }

    /** [now] as the card keeps it: Japan's clock, whatever the console's. */
    private fun time(now: Long): ByteArray {
        val c = Calendar.getInstance(TimeZone.getTimeZone("GMT+9")).apply { timeInMillis = now }
        val year = c.get(Calendar.YEAR)
        return byteArrayOf(
            0, c.get(Calendar.SECOND).toByte(), c.get(Calendar.MINUTE).toByte(), c.get(Calendar.HOUR_OF_DAY).toByte(),
            c.get(Calendar.DAY_OF_MONTH).toByte(), (c.get(Calendar.MONTH) + 1).toByte(), year.toByte(), (year shr 8).toByte(),
        )
    }

    private fun cluster() = ByteBuffer.allocate(CLUSTER).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(CLUSTER) { put(it, -1) } }

    private fun writeCluster(card: ByteArray, number: Int, data: ByteBuffer) {
        for (i in 0 until 2) writePage(card, number * 2 + i, data.array().copyOfRange(i * PAGE, (i + 1) * PAGE))
    }

    private fun writePage(card: ByteArray, number: Int, data: ByteArray) {
        val at = number * (PAGE + SPARE)
        data.copyInto(card, at)
        for (part in 0 until 4) ecc(data, part * 128).copyInto(card, at + PAGE + part * 3)
        repeat(4) { card[at + PAGE + 12 + it] = -1 }
    }

    private fun readPage(card: ByteArray, number: Int): ByteArray {
        val at = Math.multiplyExact(number, PAGE + SPARE)
        if (at < 0 || at + PAGE > card.size) throw IndexOutOfBoundsException("page $number")
        return card.copyOfRange(at, at + PAGE)
    }

    private fun readCluster(card: ByteArray, number: Int): ByteBuffer {
        if (number !in 0 until CLUSTERS) throw IndexOutOfBoundsException("cluster $number")
        return ByteBuffer.wrap(readPage(card, number * 2) + readPage(card, number * 2 + 1)).order(ByteOrder.LITTLE_ENDIAN)
    }

    /** The three check bytes of the 128 of [data] from [at]: a Hamming code, as the PS2's cards have it. */
    internal fun ecc(data: ByteArray, at: Int): ByteArray {
        var columns = 0x77
        var even = 0x7F
        var odd = 0x7F
        for (i in 0 until 128) {
            val b = data[at + i].toInt() and 0xFF
            COLUMNS.forEachIndexed { bit, mask -> columns = columns xor (parity(b and mask) shl bit) }
            if (parity(b) == 1) {
                even = even xor (i.inv() and 0x7F)
                odd = odd xor i
            }
        }
        return byteArrayOf(columns.toByte(), even.toByte(), odd.toByte())
    }

    private fun parity(value: Int) = Integer.bitCount(value) and 1

    /** Which bits of a byte each bit of the first check byte covers; its fourth covers none. */
    private val COLUMNS = intArrayOf(0x55, 0x33, 0x0F, 0x00, 0xAA, 0xCC, 0xF0)
}
