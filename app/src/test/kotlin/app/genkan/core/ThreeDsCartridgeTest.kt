package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.CRC32

class ThreeDsCartridgeTest {
    @get:Rule val folder = TemporaryFolder()

    /** A made-up NCCH header: its magic, a product code, and some bytes. */
    private fun ncch(code: String): ByteArray = ByteArray(0x200) { (it * 7).toByte() }.apply {
        "NCCH".toByteArray().copyInto(this, 0x100)
        ByteArray(16).also { code.toByteArray().copyInto(it) }.copyInto(this, 0x150)
    }

    private fun crc(bytes: ByteArray) = "%08x".format(CRC32().apply { update(bytes) }.value)

    @Test
    fun `a card image's id is its first partition's product code, its build that header's CRC-32`() {
        val header = ncch("CTR-P-ABCJ")
        // An NCSD header naming its first partition at 0x20 units of 0x200 bytes.
        val image = ByteArray(0x20 * 0x200 + 0x200).apply {
            "NCSD".toByteArray().copyInto(this, 0x100)
            this[0x120] = 0x20
            header.copyInto(this, 0x20 * 0x200)
        }
        val file = folder.newFile("made-up.3ds").apply { writeBytes(image) }
        assertEquals(CartridgeId("CTR-P-ABCJ", crc(header)), ThreeDsCartridge.of(file))
        assertEquals(ThreeDsCartridge.of(file), CartridgeId.of("3ds", file))
    }

    @Test
    fun `a bare NCCH is its own partition`() {
        val header = ncch("CTR-N-XYZE")
        val file = folder.newFile("made-up.cxi").apply { writeBytes(header + ByteArray(64)) }
        assertEquals(CartridgeId("CTR-N-XYZE", crc(header)), ThreeDsCartridge.of(file))
    }

    @Test
    fun `anything else, or a partition past the file's end, has no id`() {
        assertNull(ThreeDsCartridge.of(folder.newFile("short.3ds").apply { writeBytes(ByteArray(16)) }))
        assertNull(ThreeDsCartridge.of(folder.newFile("other.3ds").apply { writeBytes(ByteArray(0x400)) }))
        val past = ByteArray(0x200).apply { "NCSD".toByteArray().copyInto(this, 0x100); this[0x120] = 0x40 }
        assertNull(ThreeDsCartridge.of(folder.newFile("cut.3ds").apply { writeBytes(past) }))
        assertNull(ThreeDsCartridge.ofNcch(ncch("not a code")))
    }
}
