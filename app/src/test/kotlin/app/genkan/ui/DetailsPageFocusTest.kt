package app.genkan.ui

import android.app.Application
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
}
