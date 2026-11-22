package app.genkan.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.request.CachePolicy
import coil3.size.Dimension
import coil3.size.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ShelfPrefetchTest {
    @Test
    fun `a read-ahead cover comes from the disk cache only, at the slot's size`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val request = prefetchRequest(context, "https://example.invalid/cover.png", 480, 640)
        // Never the network: no request the shelf wouldn't make anyway.
        assertEquals(CachePolicy.DISABLED, request.networkCachePolicy)
        assertEquals(CachePolicy.ENABLED, request.diskCachePolicy)
        assertEquals(CachePolicy.ENABLED, request.memoryCachePolicy)
        assertEquals(Size(Dimension(480), Dimension(640)), runBlocking { request.sizeResolver.size() })
    }
}
