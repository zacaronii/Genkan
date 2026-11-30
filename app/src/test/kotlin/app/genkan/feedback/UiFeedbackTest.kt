package app.genkan.feedback

import android.os.VibrationEffect
import app.genkan.input.PadKey
import app.genkan.ui.SettingsFocus
import app.genkan.ui.SettingsNavigator
import app.genkan.ui.SettingsPane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class UiFeedbackTest {
    @Test
    fun `a held D-pad ticks evenly, no faster than the gap`() {
        val gate = CueGate()
        assertTrue(gate.allow(Cue.MOVE, 1_000))
        assertFalse(gate.allow(Cue.MOVE, 1_000 + CueGate.MOVE_GAP_MS - 1))
        assertTrue(gate.allow(Cue.MOVE, 1_000 + CueGate.MOVE_GAP_MS))
        // Repeats 50 ms apart (a held D-pad) all tick.
        assertTrue((1..10).all { gate.allow(Cue.MOVE, 2_000L + it * 50) })
    }

    @Test
    fun `the end bump plays once, then again only after the focus moved`() {
        val gate = CueGate()
        assertTrue(gate.allow(Cue.END, 0))
        assertFalse(gate.allow(Cue.END, 100))
        assertFalse(gate.allow(Cue.END, 200))
        assertTrue(gate.allow(Cue.MOVE, 300))
        assertTrue(gate.allow(Cue.END, 400))
        // Any other cue counts as having moved on too.
        assertTrue(gate.allow(Cue.SELECT, 500))
        assertTrue(gate.allow(Cue.END, 600))
    }

    @Test
    fun `every other cue always plays`() {
        val gate = CueGate()
        for (cue in Cue.entries - Cue.MOVE - Cue.END) {
            assertTrue(cue.name, gate.allow(cue, 0))
            assertTrue(cue.name, gate.allow(cue, 0))
        }
    }

    @Test
    fun `each cue has a short, quiet sound of its own`() {
        val sounds = Cue.entries.associateWith { UiSounds.samples(it) }
        for ((cue, samples) in sounds) {
            val ms = samples.size * 1000 / UiSounds.RATE
            assertTrue("$cue lasts $ms ms", ms in 10..300)
            val peak = samples.maxOf { abs(it.toInt()) }.toDouble() / Short.MAX_VALUE
            assertEquals(cue.name, UiSounds.PEAK, peak, 0.01)
            // It starts from silence: no click.
            assertTrue(cue.name, abs(samples.first().toInt()) < 200)
        }
        // No two cues sound alike.
        assertEquals(sounds.size, sounds.values.map { it.toList() }.toSet().size)
    }

    @Test
    fun `the sound is a plain 16-bit mono WAV`() {
        val samples = UiSounds.samples(Cue.MOVE)
        val wav = UiSounds.wav(samples)
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(UiSounds.RATE, header.getInt(24))
        assertEquals(16, header.getShort(34).toInt())
        assertEquals(samples.size * 2, header.getInt(40))
        assertEquals(44 + samples.size * 2, wav.size)
    }

    @Test
    fun `the end of a list and an error are the firmest haptics, a move the lightest`() {
        assertEquals(VibrationEffect.EFFECT_TICK, UiFeedback.effectOf(Cue.MOVE))
        assertEquals(VibrationEffect.EFFECT_HEAVY_CLICK, UiFeedback.effectOf(Cue.END))
        assertEquals(VibrationEffect.EFFECT_HEAVY_CLICK, UiFeedback.effectOf(Cue.ERROR))
        assertEquals(VibrationEffect.EFFECT_DOUBLE_CLICK, UiFeedback.effectOf(Cue.FAVOURITE_ON))
        assertTrue(Cue.END.strength > Cue.MOVE.strength)
    }

    @Test
    fun `settings moves tick, entering a group chooses, leaving it goes back, an end bumps`() {
        val groups = SettingsFocus(pane = SettingsPane.GROUPS, group = 1)
        val rows = SettingsFocus(pane = SettingsPane.ROWS, group = 1, row = 0)
        assertEquals(Cue.MOVE, SettingsNavigator.cueFor(groups, groups.copy(group = 2), PadKey.DOWN, pressed = false))
        assertEquals(Cue.SELECT, SettingsNavigator.cueFor(groups, rows, PadKey.RIGHT, pressed = false))
        assertEquals(Cue.BACK, SettingsNavigator.cueFor(rows, groups, PadKey.B, pressed = false))
        assertEquals(Cue.SELECT, SettingsNavigator.cueFor(rows, rows, PadKey.A, pressed = true))
        assertEquals(Cue.END, SettingsNavigator.cueFor(rows, rows, PadKey.DOWN, pressed = false))
        assertEquals(Cue.OPEN, SettingsNavigator.cueFor(rows, rows.copy(help = true), PadKey.Y, pressed = false))
    }
}
