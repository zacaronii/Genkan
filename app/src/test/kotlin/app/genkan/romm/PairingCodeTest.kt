package app.genkan.romm

import org.junit.Assert.assertEquals
import org.junit.Test

class PairingCodeTest {
    @Test
    fun `a code goes to RomM as its letters and digits in capitals`() {
        // As RomM shows it, and as someone might type it.
        listOf("86H5-KCS7", "86H5KCS7", "86h5-kcs7", " 86h5 kcs7 ").forEach { assertEquals(it, "86H5KCS7", pairingCode(it)) }
    }
}
