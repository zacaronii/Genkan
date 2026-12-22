package app.genkan.core

import android.app.Application
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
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
    /** The launcher's side: [answer] by what was asked, on the calling thread. */
    private var answer: (String) -> ParcelFileDescriptor? = { null }
    private val askedOf = java.util.Collections.synchronizedList(mutableListOf<Any?>())
    private val host = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ICoreHost::class.java)) { _, method, args ->
        if (method.name == "popupAction") { askedOf += args[3]; answer(args[0] as String) } else null
    } as ICoreHost
    private var touched = 0
    private var closed = 0
    private val popup = PlayerPopupView(ApplicationProvider.getApplicationContext(), CoroutineScope(Job()), { host }, { touched++ }, { closed++ })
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

    @Test
    fun `a card being made holds up neither the page nor its other buttons`() {
        show()
        val card = CountDownLatch(1)
        answer = { kind ->
            if (kind == "mine") card.await(30, TimeUnit.SECONDS)
            said(kind)
        }
        press("mine", "")
        press("setMark", "KNOWN")
        // The mark's answer shows while the card is still being made; then the card's.
        assertEquals("said('mark')", shows("said('mark')"))
        card.countDown()
        assertEquals("said('mine')", shows("said('mine')"))
    }

    @Test
    fun `an answer to a press on one word is not shown on the next, and a press names its entries`() {
        show()
        val late = CountDownLatch(1)
        answer = { kind -> if (kind == "mark") late.await(30, TimeUnit.SECONDS); said(kind) }
        bridge.javaClass.getMethod("showing", String::class.java).invoke(bridge, "7")
        press("setMark", "KNOWN")
        // The next word, on the same page, before the answer.
        popup.close()
        show()
        bridge.javaClass.getMethod("showing", String::class.java).invoke(bridge, "8")
        // The next press of the kind waits its turn behind the mark: once its answer shows, the mark's has come and gone.
        val told = mutableListOf<String?>()
        press("setMark", "KNOWN")
        answer = { said("next") }
        late.countDown()
        val until = System.currentTimeMillis() + 10_000
        while ("said('next')" !in told && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).runOneTask()
            told += shadowOf(page).lastEvaluatedJavascript
            Thread.sleep(1)
        }
        assertTrue("said('next')" in told)
        assertFalse("said('mark')" in told)
        assertEquals(setOf<Any?>(7L, 8L), askedOf.toSet())
    }

    private val bridge get() = shadowOf(page).getJavascriptInterface("GenkanPopup")

    private fun press(name: String, arg: String) {
        bridge.javaClass.getMethod(name, Int::class.java, String::class.java).invoke(bridge, 0, arg)
    }

    /** An answer, written before it's read: Robolectric's pipe is a file, whose end comes too soon for a reader that's first. */
    private fun said(kind: String): ParcelFileDescriptor {
        val job = Job()
        return Piped.send("said('$kind')".encodeToByteArray(), CoroutineScope(job)).also { runBlocking { job.children.forEach { it.join() } } }
    }

    /** What the page was last told, once that's [script] or 10 seconds have passed. */
    private fun shows(script: String): String? {
        val until = System.currentTimeMillis() + 10_000
        while (shadowOf(page).lastEvaluatedJavascript != script && System.currentTimeMillis() < until) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        return shadowOf(page).lastEvaluatedJavascript
    }
}
