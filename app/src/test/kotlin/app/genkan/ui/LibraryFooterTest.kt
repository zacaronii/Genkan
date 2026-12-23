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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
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

    /** The Retroid Pocket Nova's screen: 1280 by 960 at density 2, with the Details hint one-screen devices have. */
    private fun novaHints(fontScale: Float = 1f): Triple<List<String>, Set<androidx.compose.ui.unit.Dp>, Set<androidx.compose.ui.unit.DpRect>> {
        var shown by androidx.compose.runtime.mutableStateOf(0 to false)
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            CompositionLocalProvider(
                LocalInspectionMode provides true,
                Hints.LocalDetailsOnPage provides true,
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density, fontScale),
                LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { request -> FakeCovers.forModel(request.data.toString()).asImage() },
            ) {
                GenkanTheme {
                    LibraryContent(
                        view = LibraryView.SHELF,
                        platforms = FakeData.platforms,
                        games = FakeData.psxGames,
                        focus = LibraryFocus(platformIndex = 1, gameIndex = shown.first),
                        sync = SyncStatus.Done(games = 64),
                        downloads = FakeData.downloads,
                        notice = null,
                        coverModel = { game -> game.coverPath?.let { "fake:$it" } },
                        artModel = { path -> path?.let { "fake:$it" } },
                        emulatorFor = { "Player" },
                        onSelectPlatform = {},
                        onColumns = {},
                        onSelectGame = {},
                        onToggleView = {},
                        staticMedia = true,
                        favourites = if (shown.second) FakeData.psxGames.map { it.id }.toSet() else emptySet(),
                    )
                }
            }
        }
        val seen = mutableListOf<String>()
        val heights = mutableSetOf<androidx.compose.ui.unit.Dp>()
        val footers = mutableSetOf<androidx.compose.ui.unit.DpRect>()
        // Not here yet, on its way, here, and failed: each word A can say; and a favourite or not.
        for (game in listOf(0, 1, 3, 6)) for (favourite in listOf(false, true)) {
            compose.runOnIdle { shown = game to favourite }
            val hints = Hints.library(FakeData.psxGames[game], FakeData.downloads[FakeData.psxGames[game].id], { "Player" }, favourite, details = true)
            for (hint in hints) {
                val bounds = compose.onNodeWithText(hint.action, useUnmergedTree = true).getBoundsInRoot()
                heights += bounds.height
                if (bounds.right > 640.dp || bounds.left < 0.dp) seen += "off the screen: ${hint.action}"
            }
            seen += hints.last().action
            footers += compose.onNodeWithTag(CALM_FOOTER_TAG, useUnmergedTree = true).getBoundsInRoot()
        }
        return Triple(seen.distinct(), heights, footers)
    }

    @Test
    @Config(qualifiers = "w640dp-h480dp-land-320dpi")
    fun `on the Nova every hint is on one line, and the shelf stays put from game to game`() {
        val (seen, heights, footers) = novaHints()
        assertEquals(listOf("Download", "Cancel", "Play", "Retry"), seen)
        assertEquals("each word on a line of its own height: $heights", 1, heights.size)
        assertEquals("$footers", 1, footers.size)
    }

    @Test
    @Config(qualifiers = "w640dp-h480dp-land-320dpi")
    fun `with larger text a hint goes to the next line whole`() {
        val (seen, heights) = novaHints(fontScale = 1.3f)
        assertEquals(listOf("Download", "Cancel", "Play", "Retry"), seen)
        assertEquals("$heights", 1, heights.size)
    }
}
