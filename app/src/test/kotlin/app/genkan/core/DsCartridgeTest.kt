package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Made-up cards: a DS header at the start of the file. */
class DsCartridgeTest {
    @get:Rule val folder = TemporaryFolder()

    private fun card(code: String = "ZQXJ", size: Int = 0x1000) = ByteArray(size) { ((it * 11 + 1) and 0xFF).toByte() }.also {
        "MADE UP GAME".toByteArray(Charsets.US_ASCII).copyInto(it, 0)
        code.toByteArray(Charsets.US_ASCII).copyInto(it, 0x0C)
    }

    // The CRC below is what Yomikata's identify.py (identify_cart) gives for the same bytes.
    @Test
    fun `read from the file by the game's platform, the code its id and the header's CRC-32 its build`() {
        val file = File(folder.root, "game.nds").apply { writeBytes(card()) }
        val id = CartridgeId.of("nds", file)
        assertEquals(CartridgeId("ZQXJ", "b6f3b142"), id)
        assertEquals("b6f3b142", ScriptEvents.buildId("nds", null, id))
        // Past the header: not part of the build.
        file.writeBytes(card().also { it[0x160] = 0x22 })
        assertEquals(id, CartridgeId.of("nds", file))
    }

    @Test
    fun `no header, no id`() {
        assertNull(CartridgeId.of("nds", File(folder.root, "code.nds").apply { writeBytes(card(code = "zq j")) }))
        assertNull(CartridgeId.of("nds", File(folder.root, "short.nds").apply { writeBytes(card(size = 0x15F)) }))
        assertNull(CartridgeId.of("nds", File(folder.root, "missing.nds")))
    }
}
