package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** The formatted PS2 card Genkan makes, and what it counts as having saves. */
class Ps2CardTest {

    private val card = Ps2Card.formatted(1_700_000_000_000)

    private fun page(number: Int) = card.copyOfRange(number * 528, number * 528 + 528)
    private fun cluster(number: Int) = ByteBuffer.wrap(page(number * 2).copyOf(512) + page(number * 2 + 1).copyOf(512)).order(ByteOrder.LITTLE_ENDIAN)

    /** Puts [bytes] in the page at [at] of it, as a game that wrote there. */
    private fun ByteArray.with(page: Int, at: Int, vararg bytes: Int) = copyOf().also { c -> bytes.forEachIndexed { i, b -> c[page * 528 + at + i] = b.toByte() } }

    @Test
    fun `a formatted card is the same bytes each time, but for its time`() {
        assertEquals(8_650_752, card.size)
        val sum = MessageDigest.getInstance("SHA-256").digest(card).joinToString("") { "%02x".format(it) }
        assertEquals("36b0488be7c0bb839159d448dcf5e5bcaeebc95da9460f0759b407ee19e523ab", sum)
    }

    @Test
    fun `the superblock says where everything is`() {
        val top = ByteBuffer.wrap(page(0)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("Sony PS2 Memory Card Format 1.2.0.0", String(card, 0, 35, Charsets.ISO_8859_1))
        assertEquals(listOf(512, 2, 16), listOf(40, 42, 44).map { top.getShort(it).toInt() })
        assertEquals(listOf(8192, 41, 8135, 0, 1023, 1022), (48..68 step 4).map { top.getInt(it) })
        assertEquals(8, top.getInt(80))
        assertEquals(listOf(2, 0x2B), listOf(336, 337).map { top.get(it).toInt() })
    }

    @Test
    fun `the table leads to the whole FAT, which has the root in use and the rest free`() {
        val table = cluster(8)
        assertEquals((9..40).toList(), (0 until 32).map { table.getInt(it * 4) })
        val fat = (9..40).flatMap { c -> cluster(c).let { part -> (0 until 256).map { part.getInt(it * 4) } } }
        assertEquals(-1, fat[0])
        assertTrue(fat.subList(1, 8135).all { it == 0x7FFFFFFF })
        assertTrue(fat.subList(8135, 8192).all { it == -1 })
    }

    @Test
    fun `the root folder has itself and its parent`() {
        val root = cluster(41)
        assertEquals(2, root.getInt(4))
        assertEquals('.'.code, root.get(64).toInt())
        assertEquals("..", String(byteArrayOf(root.get(512 + 64), root.get(512 + 65))))
        // 2023-11-15 07:13:20 in Japan.
        assertEquals(listOf(0, 20, 13, 7, 15, 11, 0xE7, 0x07), (8..15).map { root.get(it).toInt() and 0xFF })
    }

    @Test
    fun `what isn't used is erased, and every page written has its check bytes`() {
        var written = 0
        for (number in 0 until 16_384) {
            val page = page(number)
            if (page.all { it == (-1).toByte() }) continue
            written++
            for (part in 0 until 4) assertEquals("page $number", Ps2Card.ecc(page, part * 128).toList(), page.slice(512 + part * 3 until 515 + part * 3))
        }
        // The superblock, the table's two (its second with nothing in it, as a game writes it too), the FAT's 64 and the root's two.
        assertEquals(1 + 2 + 64 + 2, written)
    }

    @Test
    fun `check bytes tell which bit changed`() {
        val data = ByteArray(128) { (it * 7).toByte() }
        val clean = Ps2Card.ecc(data, 0)
        assertEquals(listOf(0x77, 0x7F, 0x7F), Ps2Card.ecc(ByteArray(128), 0).map { it.toInt() and 0xFF })
        for (byte in 0 until 128) for (bit in 0 until 8) {
            val off = Ps2Card.ecc(data.copyOf().also { it[byte] = (it[byte].toInt() xor (1 shl bit)).toByte() }, 0)
            assertEquals(byte, (clean[2].toInt() xor off[2].toInt()) and 0x7F)
            assertEquals(byte xor 0x7F, (clean[1].toInt() xor off[1].toInt()) and 0x7F)
            assertEquals(bit, ((clean[0].toInt() xor off[0].toInt()) shr 4) and 7)
        }
    }

    @Test
    fun `blank and only formatted cards have no saves`() {
        assertFalse(Ps2Card.hasSaves(ByteArray(Ps2Card.SIZE) { -1 }))
        assertFalse(Ps2Card.hasSaves(card))
        assertFalse("a save deleted again", Ps2Card.hasSaves(withThird(mode = 0x0427)))
    }

    /** A root folder of three, its third entry in a second cluster with [mode]. */
    private fun withThird(mode: Int, next: Int = 1) = card
        .with(82, 4, 3)
        .with(18, 0, next, 0, 0, 0x80, 0xFF, 0xFF, 0xFF, 0xFF)
        .with(84, 0, mode and 0xFF, mode shr 8)
        .with(84, 64, 'S'.code, 0)

    @Test
    fun `a card with a save has one`() {
        assertTrue(Ps2Card.hasSaves(withThird(mode = 0x8427)))
    }

    @Test
    fun `one that can't be followed counts as having saves`() {
        assertTrue("another size", Ps2Card.hasSaves(card.copyOf(card.size - 1)))
        assertTrue("another format", Ps2Card.hasSaves(card.with(0, 0, 0)))
        assertTrue("a root that ends early", Ps2Card.hasSaves(card.with(82, 4, 3)))
        assertTrue("a root past the card", Ps2Card.hasSaves(card.with(0, 60, 0, 0, 0, 0x10)))
        assertTrue("a chain through a free cluster", Ps2Card.hasSaves(withThird(mode = 0x0427).with(18, 3, 0)))
        assertTrue("a chain past the card", Ps2Card.hasSaves(withThird(mode = 0x0427, next = 0xFF).with(18, 1, 0xFF, 0xFF, 0xFF)))
    }
}
