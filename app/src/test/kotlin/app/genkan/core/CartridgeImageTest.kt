package app.genkan.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CartridgeImageTest {
    @get:Rule val folder = TemporaryFolder()

    private val prgChr = ByteArray(24 * 1024) { (it % 251).toByte() }
    private fun ines(flags6: Int) = byteArrayOf(0x4E, 0x45, 0x53, 0x1A, 1, 1, flags6.toByte()) + ByteArray(9)

    @Test
    fun `a Game Boy's file whole, a Famicom's past its header and trainer, a disk past its fwNES header`() {
        val gb = ByteArray(32 * 1024) { (it % 7).toByte() }
        assertArrayEquals(gb, CartridgeImage.of("gb", gb))
        assertArrayEquals(gb, CartridgeImage.of("gbc", gb))
        assertArrayEquals(prgChr, CartridgeImage.of("nes", ines(0) + prgChr))
        assertArrayEquals(prgChr, CartridgeImage.of("famicom", ines(0x04) + ByteArray(512) { 0x77 } + prgChr))
        // A file with no header is the program and CHR already.
        assertArrayEquals(prgChr, CartridgeImage.of("nes", prgChr))
        val sides = ByteArray(2 * 65500) { (it % 13).toByte() }
        val fwnes = byteArrayOf(0x46, 0x44, 0x53, 0x1A, 2) + ByteArray(11)
        assertArrayEquals(sides, CartridgeImage.of("fds", fwnes + sides))
        assertArrayEquals(sides, CartridgeImage.of("fds", sides))
    }

    @Test
    fun `none for another console, an empty image, or a file that isn't there`() {
        assertNull(CartridgeImage.of("snes", prgChr))
        assertNull(CartridgeImage.of("nes", ines(0)))
        assertNull(CartridgeImage.of("gb", File(folder.root, "missing.gb")))
        val nes = File(folder.root, "game.nes").apply { writeBytes(ines(0) + prgChr) }
        assertArrayEquals(prgChr, CartridgeImage.of("nes", nes))
    }

    /** A made-up Super Famicom game of [size] bytes, each byte its offset's low bits, with a header at the HiROM or LoROM place. */
    private fun superFamicom(hi: Boolean, size: Int, copier: Boolean = false): ByteArray {
        val game = ByteArray(size) { (it % 253).toByte() }
        val at = if (hi) 0xFFB0 else 0x7FB0
        game[at + 0x25] = (if (hi) 0x21 else 0x20).toByte()
        // A checksum and its complement that hold.
        game[at + 0x2C] = 0xCB.toByte(); game[at + 0x2D] = 0xED.toByte()
        game[at + 0x2E] = 0x34; game[at + 0x2F] = 0x12
        return if (copier) ByteArray(512) { 0x55 } + game else game
    }

    /** What a script reads at [address] ([size] bytes), as GenkanTap serves [served]'s pieces; null where none holds it. */
    private fun read(served: CartridgeImage.Served, address: Long, size: Int): ByteArray? {
        val piece = served.pieces.firstOrNull { address >= it.address && address + size <= it.address + it.length } ?: return null
        val at = piece.offset + (address - piece.address).toInt()
        return served.image.copyOfRange(at, at + size)
    }

    @Test
    fun `a HiROM Super Famicom game is served at 0xC00000 on, byte for byte`() {
        val game = superFamicom(hi = true, size = 0x300000)
        val served = CartridgeImage.served("snes", game)!!
        assertEquals(listOf(CartridgeImage.Piece(0xC00000, 0, 0x300000)), served.pieces)
        // Its header at 0xC0FFB0, bank 0xC0 being the file's first 64 KB.
        assertArrayEquals(game.copyOfRange(0xFFB0, 0xFFE0), read(served, 0xC0FFB0, 0x30))
        assertArrayEquals(game.copyOfRange(0x2ABCD0, 0x2ABCE0), read(served, 0xEABCD0, 0x10))
        // Not its mirrors, nor past its end.
        assertNull(read(served, 0x40FFB0, 0x30))
        assertNull(read(served, 0x00FFB0, 0x30))
        assertNull(read(served, 0xF00000, 1))
    }

    @Test
    fun `a HiROM game's first 4 MB only, at 0xC00000-0xFFFFFF`() {
        val served = CartridgeImage.served("sfam", superFamicom(hi = true, size = 0x600000))!!
        assertEquals(listOf(CartridgeImage.Piece(0xC00000, 0, 0x400000)), served.pieces)
    }

    @Test
    fun `a LoROM game is served in the upper halves of banks 0x00-0x3F, bank n's 32 KB at n x 0x8000`() {
        val game = superFamicom(hi = false, size = 0x58000, copier = true)
        val served = CartridgeImage.served("snes", game)!!
        val plain = game.copyOfRange(512, game.size)
        // A copier's header is left out: the image is the game.
        assertArrayEquals(plain, served.image)
        assertEquals(11, served.pieces.size)
        assertEquals(CartridgeImage.Piece(0x008000, 0, 0x8000), served.pieces[0])
        assertEquals(CartridgeImage.Piece(0x0A8000, 0x50000, 0x8000), served.pieces[10])
        // Its header at 0x00FFC0.
        assertArrayEquals(plain.copyOfRange(0x7FB0, 0x7FE0), read(served, 0x00FFB0, 0x30))
        assertArrayEquals(plain.copyOfRange(0x28000, 0x28010), read(served, 0x058000, 0x10))
        // Not a bank's lower half, nor a read across a bank's end, nor its other banks or past its end.
        assertNull(read(served, 0x050000, 1))
        assertNull(read(served, 0x01FFF8, 0x10))
        assertNull(read(served, 0x808000, 1))
        assertNull(read(served, 0x0B8000, 1))
        // A last bank that isn't whole is served as far as it goes.
        val short = CartridgeImage.served("snes", superFamicom(hi = false, size = 0x9000))!!
        assertEquals(listOf(CartridgeImage.Piece(0x008000, 0, 0x8000), CartridgeImage.Piece(0x018000, 0x8000, 0x1000)), short.pieces)
    }

    @Test
    fun `a LoROM game of 4 MB is served in all 64 banks and no more`() {
        val served = CartridgeImage.served("snes", superFamicom(hi = false, size = 0x400000))!!
        assertEquals(64, served.pieces.size)
        assertEquals(CartridgeImage.Piece(0x3F8000, 0x1F8000, 0x8000), served.pieces.last())
    }

    @Test
    fun `another cartridge's image is served whole at 0x01000000, and a file too short for a header not at all`() {
        val gb = ByteArray(32 * 1024) { (it % 7).toByte() }
        val served = CartridgeImage.served("gb", gb)!!
        assertArrayEquals(gb, served.image)
        assertEquals(listOf(CartridgeImage.Piece(0x01000000, 0, gb.size)), served.pieces)
        assertNull(CartridgeImage.served("snes", ByteArray(0x100)))
        assertNull(CartridgeImage.served("psx", gb))
        val sfc = File(folder.root, "game.sfc").apply { writeBytes(superFamicom(hi = true, size = 0x20000)) }
        assertEquals(listOf(CartridgeImage.Piece(0xC00000, 0, 0x20000)), CartridgeImage.served("snes", sfc)!!.pieces)
    }
}
