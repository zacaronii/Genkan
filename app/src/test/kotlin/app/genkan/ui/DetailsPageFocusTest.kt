package app.genkan.ui

import android.app.Application
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import app.genkan.core.SettingSource
import app.genkan.core.SettingRow
import app.genkan.core.GameSettings
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.core.ScreenLook
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The details as a page of their own on one 4:3 screen (640 by 480 dp), driven by the pad: Play
 * has the focus as it opens, and the D-pad goes down the buttons one by one, each in turn.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w640dp-h480dp-land-320dpi")
class DetailsPageFocusTest {
    // The host activity createComposeRule starts, registered here instead of through ui-test-manifest.
    @get:Rule(order = 0)
    val activity = object : org.junit.rules.ExternalResource() {
        override fun before() {
            val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
            org.robolectric.Shadows.shadowOf(context.packageManager)
                .addActivityIfNotPresent(android.content.ComponentName(context, androidx.activity.ComponentActivity::class.java))
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    /** The focused node's words: a button's label, merged into it. */
    private fun focusedLabel(): String =
        compose.onNode(isFocused()).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }

    @Test
    fun `play has the focus as the page opens, and the pad steps down every button and back up`() {
        var plays = 0
        compose.setContent {
            GameDetailsContent(
                details = FakeData.fullDetails.copy(look = GameLook(null, ScreenLook.SHARP)),
                onShowReader = {},
                onPlay = { plays++ },
                chips = false,
                padFocus = true,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Play").assertIsFocused()

        val seen = mutableListOf(focusedLabel())
        repeat(5) {
            compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            compose.waitForIdle()
            seen += focusedLabel()
        }
        assertEquals(listOf("Play", "Open manual", "Lines", "Add to favourites", "Look: console's (Sharp)", "Delete download"), seen)

        // Back up to Play, and A (the centre key, as the activity hands it over) presses it.
        repeat(5) { compose.onRoot().performKeyInput { pressKey(Key.DirectionUp) } }
        compose.waitForIdle()
        compose.onNodeWithText("Play").assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals(1, plays)
    }

    @Test
    fun `on the bottom screen nothing takes the focus`() {
        compose.setContent { GameDetailsContent(details = FakeData.fullDetails, onShowReader = {}) }
        compose.waitForIdle()
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrElse(SemanticsProperties.Focused) { false } })
            .fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    private var plays = 0
    private var deletes = 0
    private var installed by mutableStateOf(true)
    private var opened by mutableStateOf<String?>(null)
    private var rows by mutableStateOf(
        listOf(
            SettingRow(GameSettings.GRAPHICS, "Graphics", "GL", SettingSource.GAME),
            SettingRow("other", "Speed", "Normal", SettingSource.DEFAULT),
        ),
    )

    /** The page with its sheets over it, as GameDetailsScreen puts them. */
    private fun page() {
        compose.setContent {
            GameDetailsContent(
                details = FakeData.fullDetails.copy(look = GameLook(null, ScreenLook.SHARP), download = FakeData.fullDetails.download.takeIf { installed }),
                onShowReader = {},
                onPlay = { plays++ },
                onDelete = { deletes++; installed = false },
                onOpenManual = { opened = "manual" },
                onLook = { opened = "look" },
                chips = false,
                padFocus = true,
                covered = opened != null,
            )
            val close = { opened = null }
            when (opened) {
                "look" -> LookPicker("Look", null, onPick = {}, onClose = close, console = ScreenLook.SHARP, focusSelected = true)
                "settings" -> GameSettingsSheet("Settings", rows, onPress = {}, onReset = { rows = rows.map { it.copy(source = SettingSource.DEFAULT) } }, onClose = close, padFocus = true)
                "achievements" -> AchievementsSheet("Achievements", emptyList(), onClose = close, padFocus = true)
                "manual" -> ManualViewer(FakeManual(pages = 3), onClose = close)
            }
        }
        compose.waitForIdle()
    }

    private fun press(key: Key) {
        compose.onRoot().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    private val away = listOf(Key.DirectionUp, Key.DirectionUp, Key.DirectionLeft, Key.DirectionLeft, Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionRight)

    @Test
    fun `the look list takes the pad and keeps it, and its button has it again after`() {
        page()
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        assertEquals("Look: console's (Sharp)", focusedLabel())
        press(Key.DirectionCenter)
        assertEquals("look", opened)
        val behind = setOf("Play", "Open manual", "Lines", "Add to favourites", "Look: console's (Sharp)", "Delete download")
        assertFalse(focusedLabel() in behind)
        (away + List(ScreenLook.entries.size + 3) { Key.DirectionDown }).forEach {
            press(it)
            assertFalse("${focusedLabel()} is behind the list", focusedLabel() in behind)
        }
        compose.runOnIdle { opened = null }
        compose.waitForIdle()
        assertEquals("Look: console's (Sharp)", focusedLabel())
        assertEquals(0 to 0, plays to deletes)
    }

    @Test
    fun `once the download is deleted its button goes, and the pad is on the first button`() {
        page()
        repeat(5) { press(Key.DirectionDown) }
        assertEquals("Delete download", focusedLabel())
        press(Key.DirectionCenter)
        assertEquals("Tap again to delete" to 0, focusedLabel() to deletes)
        press(Key.DirectionCenter)
        assertEquals(1, deletes)
        compose.onNodeWithText("Delete download").assertDoesNotExist()
        // The same first button, which now fetches it again.
        assertEquals("Download", focusedLabel())
        assertEquals(0, plays)
    }

    @Test
    fun `the settings start on the first row, keep the pad when Reset goes, and give it back`() {
        page()
        press(Key.DirectionDown)
        compose.runOnIdle { opened = "settings" }
        compose.waitForIdle()
        assertEquals("Graphics, GL, This game", focusedLabel().replace(SettingSource.GAME.label, "This game"))
        // To Reset, which goes once pressed.
        press(Key.DirectionUp)
        if (focusedLabel() != "Reset") press(Key.DirectionLeft)
        assertEquals("Reset", focusedLabel())
        press(Key.DirectionCenter)
        assertTrue(focusedLabel(), focusedLabel().startsWith("Graphics"))
        compose.runOnIdle { opened = null }
        compose.waitForIdle()
        assertEquals("Open manual", focusedLabel())
    }

    @Test
    fun `the achievements keep the pad on Close, which closes them`() {
        page()
        compose.runOnIdle { opened = "achievements" }
        compose.waitForIdle()
        away.forEach {
            press(it)
            assertEquals("Close", focusedLabel())
        }
        press(Key.DirectionCenter)
        assertEquals(null, opened)
        assertEquals("Play", focusedLabel())
    }

    @Test
    fun `after the manual its button has the focus again`() {
        page()
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        assertEquals("manual", opened)
        press(Key.DirectionDown)
        press(Key.ButtonR1)
        compose.runOnIdle { opened = null }
        compose.waitForIdle()
        assertEquals("Open manual", focusedLabel())
    }

    @Test
    fun `a screenshot takes the pad, turns with it, and gives the focus back to the one pressed`() {
        page()
        fun shot(n: Int) = compose.onNode(hasContentDescription("Screenshot $n") and hasClickAction() and isFocused())
        // Right from Play, to the facts' only buttons.
        press(Key.DirectionRight)
        shot(1).assertExists()
        press(Key.DirectionCenter)
        assertEquals("Close", focusedLabel())
        press(Key.DirectionDown)
        press(Key.DirectionUp)
        press(Key.DirectionRight)
        compose.onNodeWithText("2 / ${FakeData.fullDetails.art.screenshots.size}").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        shot(1).assertExists()
    }
}
