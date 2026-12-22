package app.genkan.ui

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.dictionary.Dictionaries
import app.genkan.dictionary.DictionaryDao
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class DictionaryPopupTest {
    @get:Rule(order = 0)
    val activity = object : org.junit.rules.ExternalResource() {
        override fun before() {
            val context = ApplicationProvider.getApplicationContext<Application>()
            org.robolectric.Shadows.shadowOf(context.packageManager)
                .addActivityIfNotPresent(android.content.ComponentName(context, androidx.activity.ComponentActivity::class.java))
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val actions = object : PopupActions {
        override fun lookUpKanji(character: String) = Unit
        override fun lookUp(text: String) = Unit
        override fun mine(index: Int, furiganaPlain: String) = Unit
        override fun setMark(index: Int, status: String) = Unit
    }

    private fun pages(view: View): List<WebView> = when (view) {
        is WebView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { pages(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    fun `a page whose process ends is made again, and after the third the popup says it stopped`() {
        val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(DictionaryDao::class.java)) { _, _, _ -> null } as DictionaryDao
        val dictionaries = Dictionaries(ApplicationProvider.getApplicationContext(), dao)
        lateinit var host: Activity
        compose.setContent {
            host = LocalView.current.context as Activity
            GenkanTheme { DictionaryPopup(PopupContent.Terms("[]", "[]"), dictionaries, actions, Modifier.fillMaxSize()) }
        }
        val seen = mutableSetOf<WebView>()
        repeat(3) {
            compose.waitForIdle()
            compose.runOnUiThread {
                val page = pages(host.window.decorView).single()
                assertTrue("a new page each time", seen.add(page))
                assertTrue(
                    "unanswered, Android ends the launcher",
                    page.webViewClient.onRenderProcessGone(page, object : RenderProcessGoneDetail() {
                        override fun didCrash() = true
                        override fun rendererPriorityAtExit() = 0
                    }),
                )
            }
        }
        compose.onNodeWithText("Lookup popup stopped; close and reopen").assertIsDisplayed()
        assertEquals(emptyList<WebView>(), pages(host.window.decorView))
    }
}
