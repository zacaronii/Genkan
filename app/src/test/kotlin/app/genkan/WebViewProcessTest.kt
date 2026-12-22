package app.genkan

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class WebViewProcessTest {
    // What WebView itself reads when it starts (hidden from apps).
    private val factory = Class.forName("android.webkit.WebViewFactory")
    private val field = factory.getDeclaredField("sDataDirectorySuffix").apply { isAccessible = true }
    private val process = Application.getProcessName()

    @Before
    fun fresh() = field.set(null, null)

    @After
    fun restore() {
        field.set(null, null)
        ShadowApplication.setProcessName(process)
    }

    @Test
    fun `the player's WebView has a folder of its own, set as its process starts`() {
        ShadowApplication.setProcessName("app.genkan:core")
        val app = GenkanApp()
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(app, ApplicationProvider.getApplicationContext<Application>().baseContext)
        app.onCreate()
        assertEquals("core", field.get(null))
    }

    @Test
    fun `the launcher keeps the default folder`() {
        assertNull(WebViewProcess.suffixFor("app.genkan"))
        assertEquals("core", WebViewProcess.suffixFor("app.genkan:core"))
    }
}
