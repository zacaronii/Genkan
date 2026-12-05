package app.genkan.saves

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveSnapshotTest {

    @Test
    fun `a session's save is what it created or changed`() {
        val before = SaveSnapshot.parse(arrayOf("memcards/A_1.mcd\t131072\t100", "memcards/B_1.mcd\t131072\t100", "junk"))
        val after = SaveSnapshot.parse(
            arrayOf("memcards/A_1.mcd\t131072\t100", "memcards/B_1.mcd\t131072\t250", "memcards/C_1.mcd\t131072\t260"),
        )
        assertEquals(listOf("memcards/B_1.mcd", "memcards/C_1.mcd"), SaveSnapshot.changed(before, after))
        assertEquals(emptyList<String>(), SaveSnapshot.changed(after, after))
    }

    @Test
    fun `watched emulators live in their Android data folders`() {
        val duck = WatchedEmulator.BY_PLATFORM.getValue("psx")
        assertEquals("/sd/Android/data/com.github.stenzek.duckstation/files", duck.base("/sd") { false })
        // PPSSPP: the memory stick folder that has a PSP folder in it.
        val psp = WatchedEmulator.BY_PLATFORM.getValue("psp")
        assertEquals("/sd/ppsspp", psp.base("/sd") { it == "/sd/ppsspp/PSP" })
        assertEquals("/sd", psp.base("/sd") { it == "/sd/PSP" })
    }

    @Test
    fun `Dolphin's own files in its GC folder are never a game's save`() {
        for (dolphin in listOf(WatchedEmulator.BY_PLATFORM.getValue("ngc"), WatchedEmulator.BUILT_IN.getValue("ngc"), WatchedEmulator.BUILT_IN.getValue("wii"))) {
            for (own in listOf("GC/SRAM.raw", "GC/sram.raw", "GC/JAP/IPL.bin", "GC/font_sjis.bin", "GC/font_ansi.bin", "GC/dsp_rom.bin", "GC/dsp_coef.bin")) {
                assertFalse(own, dolphin.isSave(own))
            }
            assertTrue(dolphin.isSave("GC/JAP/Card A/01-GXXJ-example_save.gci"))
            assertTrue(dolphin.isSave("Wii/title/00010000/52584a45/data/banner.bin"))
        }
        // Another emulator's file of the same name is its game's.
        assertTrue(WatchedEmulator.BY_PLATFORM.getValue("psx").isSave("memcards/SRAM.raw"))
    }
}
