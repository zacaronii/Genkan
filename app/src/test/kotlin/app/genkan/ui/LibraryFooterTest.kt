package app.genkan.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.library.LibraryFocus
import app.genkan.library.LibraryView
import app.genkan.library.SyncStatus
import coil3.asImage
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shelf's footer keeps its place from a game with a logo to one with only its title, so the shelf never moves. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w832dp-h468dp-land-369dpi")
class LibraryFooterTest {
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
    fun `the footer keeps its place from a game with a logo to one without`() {
        val games = FakeData.psxGames
        // Game 5 has a logo; game 6 has none, so its title stands in.
        assertNotNull(games[5].logoPath)
        assertNull(games[6].logoPath)
        var gameIndex by mutableIntStateOf(5)
        compose.setContent {
            // Logos load as the screenshots draw them, so a game with one shows it.
            CompositionLocalProvider(
                LocalInspectionMode provides true,
                LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { request ->
                    FakeCovers.forModel(request.data.toString()).asImage()
                },
            ) {
                GenkanTheme {
                    LibraryContent(
                        view = LibraryView.SHELF,
                        platforms = FakeData.platforms,
                        games = games,
                        focus = LibraryFocus(platformIndex = 1, gameIndex = gameIndex),
                        sync = SyncStatus.Done(games = 64),
                        downloads = FakeData.downloads,
                        notice = null,
                        coverModel = { game -> game.coverPath?.let { "fake:$it" } },
                        artModel = { path -> path?.let { "fake:$it" } },
                        emulatorFor = { null },
                        onSelectPlatform = {},
                        onColumns = {},
                        onSelectGame = {},
                        onToggleView = {},
                        staticMedia = true,
                    )
                }
            }
        }
        val footer = compose.onNodeWithTag(CALM_FOOTER_TAG, useUnmergedTree = true)
        val withLogo = footer.getBoundsInRoot()
        compose.runOnIdle { gameIndex = 6 }
        val titleOnly = footer.getBoundsInRoot()
        compose.runOnIdle { gameIndex = 4 }
        val back = footer.getBoundsInRoot()
        assertEquals(withLogo, titleOnly)
        assertEquals(withLogo, back)
    }
}
