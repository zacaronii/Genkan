package app.genkan.library

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickSettingsTest {
    @Test
    fun `brightness steps a tenth at a time, never off, never past full`() {
        assertEquals(153, QuickSettings.step(128, 1))
        assertEquals(103, QuickSettings.step(128, -1))
        assertEquals(QuickSettings.BRIGHTNESS_MAX, QuickSettings.step(250, 1))
        assertEquals(QuickSettings.BRIGHTNESS_MIN, QuickSettings.step(10, -1))
        assertEquals(QuickSettings.BRIGHTNESS_MIN, QuickSettings.step(QuickSettings.BRIGHTNESS_MIN, -1))
    }

    @Test
    fun `the row shows brightness as a percentage`() {
        assertEquals(0, QuickSettings.percent(0))
        assertEquals(50, QuickSettings.percent(128))
        assertEquals(100, QuickSettings.percent(255))
        assertEquals(100, QuickSettings.percent(300))
    }

    @Test
    fun `the rows are brightness, sounds, haptics, AYN's own and Android's`() {
        assertEquals(
            listOf("Brightness", "UI sounds", "Haptics", "AYN quick settings", "Android settings"),
            QuickSettings.Row.entries.map { it.label },
        )
    }
}
