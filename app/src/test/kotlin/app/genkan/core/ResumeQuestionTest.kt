package app.genkan.core

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.cancelChildren
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The Continue question is drawn whole: every word, every choice, whatever picture comes with it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResumeQuestionTest {

    private val questions = listOf(null, NewerSave.COPIED, NewerSave.NOT_COPIED).map { Resume.Question("Dec 13, 12:01 AM", it) } +
        Resume.Question("Dec 13, 12:01 AM", NewerSave.COPIED, again = true) +
        Resume.Question("Dec 13, 12:01 AM", discs = DiscNote(2, 3).missing(2))

    /** None, a handheld's, a wide one, and a DS's two screens. */
    private val pictures = listOf(null, 160 to 144, 640 to 360, 256 to 384)

    @Test
    @Config(qualifiers = "w833dp-h468dp-land-369dpi")
    fun `on the Thor's screen`() = drawnWhole()

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-320dpi")
    fun `on a small screen`() = drawnWhole()

    @Test
    @Config(qualifiers = "w833dp-h468dp-land-369dpi", fontScale = 1.3f)
    fun `with large text`() = drawnWhole()

    private fun drawnWhole() {
        val app = RuntimeEnvironment.getApplication()
        val metrics = app.resources.displayMetrics
        val rom = File(app.cacheDir, "a.gb").apply { writeBytes(ByteArray(512)) }
        val start = Intent(app, CoreActivity::class.java)
            .putExtra(CoreActivity.EXTRA_ROM, rom.path).putExtra(CoreActivity.EXTRA_PLATFORM, "gb").putExtra(CoreActivity.EXTRA_TEST, true)
        val player = Robolectric.buildActivity(CoreActivity::class.java, start).create().get()
        // The rest of the start would load a core.
        player.lifecycleScope.coroutineContext.cancelChildren()
        val ask = CoreActivity::class.java.getDeclaredMethod("askResume", Resume.Question::class.java, Bitmap::class.java).apply { isAccessible = true }
        val shown = CoreActivity::class.java.getDeclaredField("resumeQuestion").apply { isAccessible = true }
        val window = player.window.decorView
        for (question in questions) for (picture in pictures) {
            ask.invoke(player, question, picture?.let { (w, h) -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) })
            window.measure(
                View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY),
            )
            window.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
            val box = shown.get(player) as ViewGroup
            val what = "$question with $picture, in ${box.width}x${box.height}"
            assertTrue("inside the screen: $what", box.left >= 0 && box.top >= 0 && box.right <= metrics.widthPixels && box.bottom <= metrics.heightPixels)
            val texts = mutableListOf<String>()
            fun look(view: View) {
                if (view is ViewGroup) return (0 until view.childCount).forEach { look(view.getChildAt(it)) }
                val parent = view.parent as ViewGroup
                assertTrue("inside its parent: $what", view.left >= 0 && view.right <= parent.width && view.bottom <= parent.height)
                if (view is TextView) {
                    texts += view.text.toString()
                    assertTrue("'${view.text}' is cut: $what", view.layout.height <= view.height - view.paddingTop - view.paddingBottom)
                    assertEquals("to its last letter: $what", view.text.length, view.layout.getLineEnd(view.layout.lineCount - 1))
                }
                if (view is ImageView) assertEquals("the picture's shape: $what", picture!!.first / picture.second.toFloat(), view.width / view.height.toFloat(), 0.05f)
            }
            look(box)
            val words = (0 until box.childCount).map(box::getChildAt).filterIsInstance<TextView>().single()
            assertTrue("the words stay off the screen's edges: $what", words.width <= metrics.widthPixels * 4 / 5)
            assertEquals(what, listOf(question.text) + question.choices.map(question::label), texts)
        }
    }
}
