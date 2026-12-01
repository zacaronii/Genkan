package app.genkan.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoToneTest {
    private fun px(argb: Long) = argb.toInt()
    private fun logo(vararg parts: Pair<Long, Int>) = parts.flatMap { (argb, n) -> List(n) { px(argb) } }.toIntArray()

    @Test
    fun `an all-black logo is dark, a light one is not`() {
        assertTrue(LogoTone.isDark(logo(0xFF050505 to 300, 0x00000000L to 700)))
        assertFalse(LogoTone.isDark(logo(0xFFFFE9A8 to 300, 0x00000000L to 700)))
    }

    @Test
    fun `transparency doesn't count, only what shows`() {
        // Mostly clear around white letters: judged by the letters.
        assertFalse(LogoTone.isDark(logo(0xFFFFFFFF to 20, 0x00000000L to 980)))
        assertEquals(1f, LogoTone.brightness(logo(0xFFFFFFFF to 20, 0x00000000L to 980))!!, 0.001f)
    }

    @Test
    fun `black letters with a few light details are still dark, light letters with a dark outline are not`() {
        assertTrue(LogoTone.isDark(logo(0xFF000000 to 90, 0xFFFFFFFF to 10)))
        assertFalse(LogoTone.isDark(logo(0xFFFFE9A8 to 70, 0xFF2A1B10 to 30)))
        // A deep red wordmark reads as dark too.
        assertTrue(LogoTone.isDark(logo(0xFF5A0A0A to 100)))
    }

    @Test
    fun `nothing visible to judge is left alone`() {
        assertNull(LogoTone.brightness(logo(0x00000000L to 1000)))
        assertFalse(LogoTone.isDark(IntArray(0)))
    }
}
