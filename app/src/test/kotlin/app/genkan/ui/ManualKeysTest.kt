package app.genkan.ui

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pad in a manual on one screen (640 by 480 dp): up and down scroll, left, right, L1 and R1 turn pages. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w640dp-h480dp-land-320dpi")
class ManualKeysTest {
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

    @Test
    fun `each key moves the manual one way`() {
        assertEquals(ManualKeys.Scroll(ManualKeys.SCROLL_SHARE), ManualKeys.move(Key.DirectionDown))
        assertEquals(ManualKeys.Scroll(-ManualKeys.SCROLL_SHARE), ManualKeys.move(Key.DirectionUp))
        for (key in listOf(Key.DirectionRight, Key.ButtonR1, Key.PageDown)) assertEquals(ManualKeys.Page(1), ManualKeys.move(key))
        for (key in listOf(Key.DirectionLeft, Key.ButtonL1, Key.PageUp)) assertEquals(ManualKeys.Page(-1), ManualKeys.move(key))
        // A and B are the screen's own: B closes it through Back.
        assertNull(ManualKeys.move(Key.ButtonA))
        assertNull(ManualKeys.move(Key.ButtonB))
    }

    @Test
    fun `the manual takes the pad as it opens, and scrolls and turns pages with it`() {
        val list = LazyListState()
        compose.setContent { ManualViewer(FakeManual(pages = 6), onClose = {}, listState = list) }
        compose.waitForIdle()

        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        assertEquals(0, list.firstVisibleItemIndex)
        assertTrue("scrolled down within the first page", list.firstVisibleItemScrollOffset > 0)

        compose.onRoot().performKeyInput { pressKey(Key.ButtonR1) }
        compose.waitForIdle()
        assertEquals(1, list.firstVisibleItemIndex)
        compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        compose.waitForIdle()
        assertEquals(2, list.firstVisibleItemIndex)
        compose.onRoot().performKeyInput { pressKey(Key.ButtonL1) }
        compose.waitForIdle()
        assertEquals(1, list.firstVisibleItemIndex)
    }

    @Test
    fun `back from within a page goes to its top first, then a page back`() {
        val list = LazyListState()
        compose.setContent { ManualViewer(FakeManual(pages = 6), onClose = {}, listState = list) }
        compose.waitForIdle()
        fun press(key: Key) {
            compose.onRoot().performKeyInput { pressKey(key) }
            compose.waitForIdle()
        }
        press(Key.ButtonR1)
        press(Key.ButtonR1)
        press(Key.DirectionDown)
        assertEquals(2, list.firstVisibleItemIndex)
        assertTrue(list.firstVisibleItemScrollOffset > 0)
        press(Key.ButtonL1)
        assertEquals(2 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        press(Key.ButtonL1)
        assertEquals(1 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        assertEquals(0, ManualKeys.target(shown = 0, by = -1, top = 0, count = 6))
        assertEquals(5, ManualKeys.target(shown = 5, by = 1, top = -40, count = 6))
    }
}
