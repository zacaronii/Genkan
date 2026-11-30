package app.genkan.core

import android.view.KeyEvent.KEYCODE_BUTTON_A
import android.view.KeyEvent.KEYCODE_BUTTON_B
import android.view.KeyEvent.KEYCODE_BUTTON_L1
import android.view.KeyEvent.KEYCODE_BUTTON_SELECT
import android.view.KeyEvent.KEYCODE_BUTTON_START
import android.view.KeyEvent.KEYCODE_BUTTON_X
import android.view.KeyEvent.KEYCODE_BUTTON_Y
import com.swordfish.libretrodroid.LibretroDroid
import com.swordfish.libretrodroid.StickMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ButtonMapTest {
    @get:Rule val folder = TemporaryFolder()

    private val buttons = ButtonMap.BUTTONS

    @Test
    fun `with nothing moved each game button is the device's own after the layout`() {
        val nintendo = ButtonMap.effective(emptyMap(), aOnRight = true)
        assertEquals(buttons.associateWith { it }, nintendo)
        assertTrue(ButtonMap.isDefault(nintendo, aOnRight = true))
        // Xbox layout: the game's A is the device's B (bottom), as FaceButtons swaps them.
        val xbox = ButtonMap.effective(emptyMap(), aOnRight = false)
        assertEquals(KEYCODE_BUTTON_B, xbox[KEYCODE_BUTTON_A])
        assertEquals(KEYCODE_BUTTON_A, xbox[KEYCODE_BUTTON_B])
        assertEquals(KEYCODE_BUTTON_Y, xbox[KEYCODE_BUTTON_X])
        // The player's key map then sends what FaceButtons would.
        val keys = ButtonMap.deviceToGame(xbox)
        buttons.forEach { assertEquals(FaceButtons.map(it, aOnRight = false), keys[it]) }
    }

    @Test
    fun `a press moves a button to the device's next and swaps, one device button per game button`() {
        val start = ButtonMap.effective(emptyMap(), aOnRight = true)
        val moved = ButtonMap.next(start, KEYCODE_BUTTON_A)
        assertEquals(KEYCODE_BUTTON_B, moved[KEYCODE_BUTTON_A])
        assertEquals(KEYCODE_BUTTON_A, moved[KEYCODE_BUTTON_B])
        assertEquals(buttons.size, moved.values.toSet().size)
        assertFalse(ButtonMap.isDefault(moved, aOnRight = true))
        // Pressed once per button there is, it comes round to where it started, still one-to-one.
        var map = start
        repeat(buttons.size) {
            map = ButtonMap.next(map, KEYCODE_BUTTON_A)
            assertEquals(buttons.size, map.values.toSet().size)
        }
        assertEquals(KEYCODE_BUTTON_A, map[KEYCODE_BUTTON_A])
    }

    @Test
    fun `a map travels as text, and junk or a map that isn't one-to-one counts as none`() {
        val moved = ButtonMap.next(ButtonMap.effective(emptyMap(), true), KEYCODE_BUTTON_START)
        assertEquals(moved, ButtonMap.decode(ButtonMap.encode(moved)))
        assertTrue(ButtonMap.decode("junk,1:2,${KEYCODE_BUTTON_A}:x").isEmpty())
        val twice = mapOf(KEYCODE_BUTTON_A to KEYCODE_BUTTON_B, KEYCODE_BUTTON_X to KEYCODE_BUTTON_B)
        assertEquals(ButtonMap.effective(emptyMap(), true), ButtonMap.effective(twice, true))
    }

    @Test
    fun `each console shows its own pad's buttons`() {
        assertEquals(listOf(KEYCODE_BUTTON_A, KEYCODE_BUTTON_B, KEYCODE_BUTTON_SELECT, KEYCODE_BUTTON_START), ButtonMap.buttonsOf("nes"))
        assertEquals(6, ButtonMap.buttonsOf("gba").size)
        assertEquals(8, ButtonMap.buttonsOf("snes").size)
        assertEquals(buttons, ButtonMap.buttonsOf("ps2"))
        assertEquals("L", ButtonMap.label(KEYCODE_BUTTON_L1))
    }

    @Test
    fun `a game's own map is played instead of its console's, and either clears`() {
        val maps = ButtonMaps(File(folder.root, "tuning"))
        assertNull(maps.forLaunch(7, "snes"))
        val console = ButtonMap.next(ButtonMap.effective(emptyMap(), true), KEYCODE_BUTTON_A)
        maps.setConsole("snes", console)
        assertEquals(console, maps.forLaunch(7, "snes"))
        val own = ButtonMap.next(console, KEYCODE_BUTTON_X)
        maps.setGame(7, own)
        assertEquals(own, ButtonMaps(File(folder.root, "tuning")).forLaunch(7, "snes"))
        assertEquals(console, maps.forLaunch(8, "snes"))
        maps.setGame(7, null)
        maps.setConsole("snes", null)
        assertNull(maps.forLaunch(7, "snes"))
    }

    @Test
    fun `the game settings say each button's device button and where it comes from`() {
        val console = ButtonMap.next(ButtonMap.effective(emptyMap(), true), KEYCODE_BUTTON_A)
        val rows = GameSettings.buttonRows("nes", aOnRight = true, console = console, game = null)
        assertEquals(listOf("Button A", "Button B", "Button Select", "Button Start"), rows.map { it.label })
        assertEquals("the device's B", rows[0].value)
        assertTrue(rows.all { it.source == SettingSource.CONSOLE })
        assertTrue(GameSettings.buttonRows("nes", true, null, null).all { it.source == SettingSource.DEFAULT })
        assertTrue(GameSettings.buttonRows("nes", true, console, console).all { it.source == SettingSource.GAME })
        assertEquals("${GameSettings.BUTTON}$KEYCODE_BUTTON_A", rows[0].key)
    }

    @Test
    fun `the stick presses the D-pad only where it's on and past half way, the hat winning`() {
        assertEquals(0f, StickMotion.dpad(hat = 0f, stick = 1f, stickAsDpad = false))
        assertEquals(1f, StickMotion.dpad(hat = 0f, stick = 0.6f, stickAsDpad = true))
        assertEquals(-1f, StickMotion.dpad(hat = 0f, stick = -0.9f, stickAsDpad = true))
        assertEquals(0f, StickMotion.dpad(hat = 0f, stick = 0.3f, stickAsDpad = true))
        assertEquals(-1f, StickMotion.dpad(hat = -1f, stick = 1f, stickAsDpad = true))
        val moves = StickMotion.moves(0f, 0f, 0.8f, 0f, 0f, 0f, stickAsDpad = true, triggerL = 0.25f, triggerR = 1f)
        assertEquals(StickMotion.Move(LibretroDroid.MOTION_SOURCE_DPAD, 1f, 0f), moves[0])
        assertEquals(StickMotion.Move(LibretroDroid.MOTION_SOURCE_TRIGGERS, 0.25f, 1f), moves.last())
        assertTrue(StickMotion.handled(sticksOnly = false, stickAsDpad = true))
        assertTrue(StickMotion.handled(sticksOnly = true))
        assertFalse(StickMotion.handled(sticksOnly = false, stickAsDpad = false))
    }

    @Test
    fun `stick as D-pad is on by default for a console whose pad has no stick, and switches either way`() {
        assertTrue(StickDpad.on(dpadOnly = true, flipped = false))
        assertFalse(StickDpad.on(dpadOnly = true, flipped = true))
        assertFalse(StickDpad.on(dpadOnly = false, flipped = false))
        assertTrue(StickDpad.on(dpadOnly = false, flipped = true))
        val dpadOnly = CoreCatalog.cores.filter { it.dpadOnly }.map { it.id }.toSet()
        assertEquals(setOf("mgba", "fceumm", "bsnes_mercury", "beetle_pce_fast", "genesis_plus_gx", "beetle_saturn", "melonds"), dpadOnly)
        assertTrue(CoreCatalog.cores.none { it.dpadOnly && it.sticksOnly })
    }
}
