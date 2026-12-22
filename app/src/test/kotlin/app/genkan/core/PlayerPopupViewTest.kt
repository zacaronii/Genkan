package app.genkan.core

import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PlayerPopupViewTest {
    private var touched = 0
    private var closed = 0
    private val popup = PlayerPopupView(ApplicationProvider.getApplicationContext(), { null }, { touched++ }, { closed++ })
    private val card get() = popup.getChildAt(0) as ViewGroup
    private val page get() = card.getChildAt(0) as WebView

    private fun show() {
        popup.show("genkanShow()", "line", 0.2f, 0.1f, 0.8f, 0.2f)
        popup.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY))
        popup.layout(0, 0, 1280, 960)
    }

    private fun gone(view: WebView) = view.webViewClient.onRenderProcessGone(view, object : RenderProcessGoneDetail() {
        override fun didCrash() = false
        override fun rendererPriorityAtExit() = 0
    })

    @Test
    fun `the page's process ending closes the popup, not the game, and the next word makes a new page`() {
        show()
        val first = page
        popup.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, card.left + 5f, card.top + 5f, 0))
        assertEquals(1, touched)
        assertTrue("unanswered, Android ends the player", gone(first))
        // Closed as any other way, so the player lets the game go.
        assertEquals(1, closed)
        assertFalse(popup.open)
        assertEquals(0, card.childCount)
        assertTrue(shadowOf(first).wasDestroyCalled())
        show()
        assertTrue(popup.open)
        assertNotSame(first, page)
    }

    @Test
    fun `an idle page's process ending is no close`() {
        popup.warm()
        assertTrue(gone(page))
        assertEquals(0, closed)
        assertEquals(0, card.childCount)
    }

    @Test
    fun `a Back is the popup's only while it shows`() {
        assertFalse(popup.back())
        show()
        assertTrue(popup.back())
        assertFalse(popup.open)
        assertEquals(1, closed)
        assertFalse(popup.back())
    }
}
