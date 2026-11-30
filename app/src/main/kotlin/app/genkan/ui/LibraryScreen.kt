package app.genkan.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadState
import app.genkan.launch.LocalShelves
import app.genkan.library.ContinuePlaying
import app.genkan.library.GameEntity
import app.genkan.library.LibraryFocus
import app.genkan.library.LibraryOrder
import app.genkan.library.LibraryView
import app.genkan.library.OrderPanel
import app.genkan.library.PlatformEntity
import app.genkan.library.SyncStatus
import coil3.compose.AsyncImage

private val CoverMinWidth = 120.dp
private val GridSpacing = 16.dp

@Composable
fun LibraryScreen(viewModel: LibraryViewModel) {
    val platforms by viewModel.platforms.collectAsStateWithLifecycle()
    val shelf by viewModel.shelf.collectAsStateWithLifecycle()
    val focus by viewModel.focus.collectAsStateWithLifecycle()
    val sync by viewModel.syncStatus.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val view by viewModel.view.collectAsStateWithLifecycle()
    val insert by viewModel.insert.collectAsStateWithLifecycle()
    val favourites by viewModel.favouriteIds.collectAsStateWithLifecycle()
    val artVersions by viewModel.artVersions.collectAsStateWithLifecycle()
    val turnedId by viewModel.turnedId.collectAsStateWithLifecycle()
    val fullBox by viewModel.fullBox.collectAsStateWithLifecycle()
    val order by viewModel.order.collectAsStateWithLifecycle()
    val orderPanel by viewModel.orderPanel.collectAsStateWithLifecycle()
    val drawerOpen by viewModel.drawerOpen.collectAsStateWithLifecycle()
    val drawerRows by viewModel.drawerRows.collectAsStateWithLifecycle()
    val drawerFocus by viewModel.drawerFocus.collectAsStateWithLifecycle()
    val drawerChoices by viewModel.drawerChoices.collectAsStateWithLifecycle()
    val drawerShowHidden by viewModel.drawerShowHidden.collectAsStateWithLifecycle()
    val drawerMenu by viewModel.drawerMenu.collectAsStateWithLifecycle()
    LibraryContent(
        drawer = DrawerState(drawerRows, drawerFocus, drawerChoices.pinned.toSet(), notice, drawerShowHidden, drawerMenu).takeIf { drawerOpen },
        drawerIcon = viewModel::drawerIcon,
        onDrawerTap = viewModel::tapDrawerApp,
        onDrawerLongPress = viewModel::openDrawerMenu,
        onDrawerPin = viewModel::togglePin,
        onDrawerHide = viewModel::toggleHidden,
        onDrawerShowHidden = viewModel::toggleShowHidden,
        onCloseDrawerMenu = viewModel::closeDrawerMenu,
        onCloseDrawer = viewModel::closeDrawer,
        onOpenApps = viewModel::openDrawer,
        favourites = favourites,
        turn = ShelfTurn(turnedId) { BoxTurn.canTurn(it, fullBox) },
        order = order,
        orderPanel = orderPanel,
        onToggleOrderPanel = viewModel::toggleOrderPanel,
        onOrder = viewModel::setOrder,
        view = view,
        platforms = platforms,
        games = shelf.games,
        gamesFor = shelf.platformId,
        focus = focus,
        sync = sync,
        downloads = downloads,
        notice = notice,
        // New when a file was found replaced on the server, so the shelf makes its art again.
        coverModel = remember(artVersions) { { game: GameEntity -> viewModel.coverModel(game) } },
        artModel = remember(artVersions) { { path: String? -> viewModel.artModel(path) } },
        emulatorFor = viewModel::emulatorFor,
        onSelectPlatform = viewModel::selectPlatform,
        onColumns = { viewModel.columns = it },
        onSelectGame = viewModel::selectGame,
        onToggleView = viewModel::toggleView,
        insert = insert,
        onSkipInsert = { viewModel.skipInsert() },
    )
}

/**
 * The library drawn from plain state, so it can be shown without a ViewModel (the screenshot
 * tests do), as the shelf or the grid by [view]. [onColumns] reports how many covers fit in a
 * grid row, for gamepad navigation. [artModel] turns a game's other artwork (large cover, spine,
 * logo, disc) into something Coil loads. [staticMedia] is for screenshots; see [GameShelf].
 * [insert] draws the insert animation over it while a game starts; [staticInsertProgress] fixes
 * the animation's progress, for screenshots.
 */
@Composable
fun LibraryContent(
    view: LibraryView,
    platforms: List<PlatformEntity>,
    games: List<GameEntity>,
    focus: LibraryFocus,
    sync: SyncStatus,
    downloads: Map<Long, DownloadEntity>,
    notice: String?,
    coverModel: (GameEntity) -> Any?,
    artModel: (String?) -> Any?,
    emulatorFor: (String) -> String?,
    onSelectPlatform: (Int) -> Unit,
    onColumns: (Int) -> Unit,
    onSelectGame: (Int) -> Unit,
    onToggleView: () -> Unit,
    staticMedia: Boolean? = null,
    insert: InsertState? = null,
    onSkipInsert: () -> Unit = {},
    staticInsertProgress: Float? = null,
    /** The games marked as favourites, for what R2 says. */
    favourites: Set<Long> = emptySet(),
    /** The focused game's full box turned to its back, and which games R3 can turn. */
    turn: ShelfTurn = ShelfTurn(),
    /** The consoles' sort and filter, and the panel's focused row while it is open. */
    order: LibraryOrder = LibraryOrder(),
    orderPanel: Int? = null,
    onToggleOrderPanel: () -> Unit = {},
    onOrder: (LibraryOrder) -> Unit = {},
    /** The shelf [games] are of: a switch to another shelf keeps the last one's games for a moment. */
    gamesFor: Long? = platforms.getOrNull(focus.platformIndex)?.id,
    /** The app drawer, while it's open (B on the strip, or the Apps chip). */
    drawer: DrawerState? = null,
    drawerIcon: (app.genkan.launch.DrawerApp) -> Any? = { null },
    onDrawerTap: (Int, Int) -> Unit = { _, _ -> },
    onDrawerLongPress: (app.genkan.launch.DrawerApp) -> Unit = {},
    onDrawerPin: (app.genkan.launch.DrawerApp) -> Unit = {},
    onDrawerHide: (app.genkan.launch.DrawerApp) -> Unit = {},
    onDrawerShowHidden: () -> Unit = {},
    onCloseDrawerMenu: () -> Unit = {},
    onCloseDrawer: () -> Unit = {},
    onOpenApps: () -> Unit = {},
) {
    Box(Modifier.fillMaxSize()) {
        // While the insert animation has the disc or cartridge, the shelf's own goes back in its case.
        LibraryBody(
            view, platforms, games, focus, sync, downloads, notice, coverModel, artModel, emulatorFor,
            onSelectPlatform, onColumns, onSelectGame, onToggleOrderPanel, if (insert != null) false else staticMedia, favourites,
            order.downloadedOnly, gamesFor, turn, onOpenApps,
        )
        if (orderPanel != null) OrderPanelCard(order, orderPanel, view, onOrder, onToggleView, onToggleOrderPanel, Modifier.align(Alignment.TopEnd))
        if (drawer != null) {
            AppDrawerScreen(
                drawer, drawerIcon, onDrawerTap, onDrawerLongPress, onCloseDrawer,
                onToggleShowHidden = onDrawerShowHidden, onPin = onDrawerPin, onHide = onDrawerHide, onCloseMenu = onCloseDrawerMenu,
            )
        }
        if (insert != null) InsertOverlay(insert, onSkipInsert, staticInsertProgress)
    }
}

@Composable
private fun LibraryBody(
    view: LibraryView,
    platforms: List<PlatformEntity>,
    games: List<GameEntity>,
    focus: LibraryFocus,
    sync: SyncStatus,
    downloads: Map<Long, DownloadEntity>,
    notice: String?,
    coverModel: (GameEntity) -> Any?,
    artModel: (String?) -> Any?,
    emulatorFor: (String) -> String?,
    onSelectPlatform: (Int) -> Unit,
    onColumns: (Int) -> Unit,
    onSelectGame: (Int) -> Unit,
    onSortView: () -> Unit,
    staticMedia: Boolean?,
    favourites: Set<Long>,
    downloadedOnly: Boolean,
    gamesFor: Long?,
    turn: ShelfTurn,
    onOpenApps: () -> Unit = {},
) {
    if (view == LibraryView.SHELF) {
        ShelfLibrary(platforms, games, focus, sync, downloads, notice, coverModel, artModel, emulatorFor, onSelectPlatform, onSelectGame, onSortView, staticMedia, favourites, downloadedOnly, gamesFor, turn, onOpenApps)
        return
    }
    val colors = MaterialTheme.colorScheme

    Row(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        PlatformRail(
            names = platforms.map { p -> consoleLabel(p, shownCount(p, downloadedOnly, gamesFor, games.size)) },
            selected = focus.platformIndex,
            railFocused = false,
            onSelect = onSelectPlatform,
        )
        Column(Modifier.fillMaxSize()) {
            val focusedGame = games.getOrNull(focus.gameIndex)
            val shelf = platforms.getOrNull(focus.platformIndex)
            Header(
                title = shelf?.name?.let { if (downloadedOnly && shelf.id > 0) "$it  ·  downloaded only" else it } ?: "Library",
                sync = sync,
                subtitle = notice ?: focusedGame?.let { gameLine(it, downloads[it.id], emulatorFor) },
                onSortView = onSortView,
                onOpenApps = onOpenApps,
            )
            Box(Modifier.weight(1f)) {
                if (platforms.isEmpty()) {
                    EmptyLibrary(sync)
                } else if (downloadedOnly && games.isEmpty() && (platforms.getOrNull(focus.platformIndex)?.id ?: 0) > 0) {
                    NothingDownloaded()
                } else {
                    GameGrid(
                        games = games,
                        downloads = downloads,
                        focusedIndex = focus.gameIndex,
                        coverModel = coverModel,
                        onColumns = onColumns,
                        onSelect = onSelectGame,
                    )
                }
            }
            val gridGame = games.getOrNull(focus.gameIndex)
            HintRow(
                Hints.library(gridGame, gridGame?.let { downloads[it.id] }, emulatorFor, favourite = gridGame?.id in favourites, grid = true),
                Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun PlatformRail(names: List<String>, selected: Int, railFocused: Boolean, onSelect: (Int) -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(selected) { if (names.isNotEmpty()) listState.animateScrollToItem(selected) }
    LazyColumn(
        state = listState,
        modifier = Modifier.width(260.dp).fillMaxHeight(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(names) { index, name ->
            val colors = MaterialTheme.colorScheme
            val isSelected = index == selected
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(if (isSelected) colors.primary.copy(alpha = if (railFocused) 0.25f else 0.12f) else colors.surface, shape)
                    .border(2.dp, if (isSelected && railFocused) colors.primary else Color.Transparent, shape)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(index) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(name, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The shelf view: the consoles along the top, one console's cases in the middle, and the focused
 * game's title, console and buttons underneath.
 */
@Composable
private fun ShelfLibrary(
    platforms: List<PlatformEntity>,
    games: List<GameEntity>,
    focus: LibraryFocus,
    sync: SyncStatus,
    downloads: Map<Long, DownloadEntity>,
    notice: String?,
    coverModel: (GameEntity) -> Any?,
    artModel: (String?) -> Any?,
    emulatorFor: (String) -> String?,
    onSelectPlatform: (Int) -> Unit,
    onSelectGame: (Int) -> Unit,
    onSortView: () -> Unit,
    staticMedia: Boolean?,
    favourites: Set<Long>,
    downloadedOnly: Boolean,
    gamesFor: Long?,
    turn: ShelfTurn,
    onOpenApps: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val look = LocalTopLook.current
    Box(Modifier.fillMaxSize()) {
    TopBackdrop(look)
    Column(
        Modifier
            .fillMaxSize()
            .then(if (look.look == TopLook.CURRENT) Modifier.background(Brush.verticalGradient(listOf(Color(0xFF1A1A20), colors.background))) else Modifier)
            .padding(horizontal = 24.dp, vertical = 14.dp),
    ) {
        if (look.look == TopLook.CALM) {
            // The top bar: the console and the time, nothing else.
            Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    platforms.getOrNull(focus.platformIndex)?.name.orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.weight(1f),
                )
                Text(look.clock, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.6f))
            }
        } else
        Box(if (look.look == TopLook.CURRENT) Modifier else Modifier.clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.38f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
        ConsoleStrip(
            platforms = platforms,
            selected = focus.platformIndex,
            shown = platforms.getOrNull(focus.platformIndex)?.let { shownCount(it, downloadedOnly, gamesFor, games.size) },
            downloadedOnly = downloadedOnly,
            sync = sync,
            onSelect = onSelectPlatform,
            onSortView = onSortView,
            onOpenApps = onOpenApps,
        )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                platforms.isEmpty() -> EmptyLibrary(sync)
                // Under "downloaded only", a console with nothing shown has nothing downloaded;
                // otherwise an empty list (before the first query returns) draws nothing.
                games.isEmpty() -> if (downloadedOnly) platforms.getOrNull(focus.platformIndex)?.takeIf { it.id > 0 }?.let { NothingDownloaded() }
                else -> GameShelf(
                    games = games,
                    focusedIndex = focus.gameIndex,
                    active = true,
                    downloads = downloads,
                    coverModel = coverModel,
                    artModel = artModel,
                    onSelect = onSelectGame,
                    staticMedia = staticMedia,
                    shelfId = platforms.getOrNull(focus.platformIndex)?.id ?: 0L,
                    boxTurned = BoxTurn.isTurned(turn.turnedId, games.getOrNull(focus.gameIndex)),
                )
            }
        }
        val game = games.getOrNull(focus.gameIndex)
        if (look.look == TopLook.CALM) {
            CalmFooter(game, artModel(game?.logoPath), downloads[game?.id], emulatorFor, game?.id in favourites)
        } else {
        if (look.look != TopLook.CURRENT) {
            AsyncImage(
                model = artModel(game?.logoPath),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                modifier = Modifier.height(56.dp).fillMaxWidth(0.4f),
            )
        }
        HintBar(
            game = game,
            console = game?.let { ContinuePlaying.consoleOf(it, platforms, platforms.getOrNull(focus.platformIndex)) }
                ?: platforms.getOrNull(focus.platformIndex)?.name.orEmpty(),
            download = game?.let { downloads[it.id] },
            notice = notice,
            emulatorFor = emulatorFor,
            favourite = game?.id in favourites,
        )
        }
    }
    }
}

/**
 * Mockup only: the calm footer. The logo where there is one (else the title), one muted line
 * (developer and year), one stats line (play time and the game's state), and the essentials.
 */
@Composable
private fun CalmFooter(game: GameEntity?, logo: Any?, download: DownloadEntity?, emulatorFor: (String) -> String?, favourite: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (game?.logoPath != null) {
                AsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart, modifier = Modifier.height(64.dp).fillMaxWidth(0.55f))
            } else {
                Text(game?.name ?: " ", style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                listOfNotNull(game?.developer, game?.releaseYear?.toString()).joinToString("  ·  ").ifEmpty { " " },
                style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.6f), maxLines = 1,
            )
            Text(
                listOfNotNull("Played 5 h 42 min".takeIf { download?.state == DownloadState.INSTALLED }, "★ 8/10", "🏆 12/40").joinToString("     "),
                style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.5f), maxLines = 1,
            )
        }
        HintRow(Hints.library(game, download, emulatorFor, favourite = favourite), Modifier.padding(start = 16.dp, bottom = 4.dp))
    }
}

/** Mockup only (the top screen's visual pass): which look the shelf's background takes. */
enum class TopLook { CURRENT, BACKDROP, TINT, SPOTLIGHT, CALM }

/** A look and what it draws from: [backdrop] (the focused game's art, already shrunk so it stretches soft), [tint] (the console's colour), [glow] (the cover's main colour). */
data class TopLookState(
    val look: TopLook = TopLook.CURRENT,
    val backdrop: androidx.compose.ui.graphics.ImageBitmap? = null,
    val tint: Color = Color(0xFF2E333D),
    val glow: Color = Color(0xFF3B5BA5),
    val clock: String = "10:24",
)

val LocalTopLook = androidx.compose.runtime.staticCompositionLocalOf { TopLookState() }

/** The shelf's background for a mockup [state]. */
@Composable
private fun TopBackdrop(state: TopLookState) {
    when (state.look) {
        TopLook.CURRENT -> Unit
        // D2 + D3: the console's tint and floor, and the cover's glow behind the focused box.
        TopLook.CALM -> Box(Modifier.fillMaxSize()) {
            TopBackdrop(state.copy(look = TopLook.TINT))
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(state.glow.copy(alpha = 0.38f), state.glow.copy(alpha = 0.1f), Color.Transparent),
                        center = androidx.compose.ui.geometry.Offset(960f, 560f), radius = 720f,
                    ),
                ),
            )
        }
        TopLook.BACKDROP -> Box(Modifier.fillMaxSize().background(Color(0xFF0C0C10))) {
            state.backdrop?.let {
                androidx.compose.foundation.Image(
                    it, contentDescription = null, contentScale = ContentScale.Crop,
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                    alpha = 0.6f, modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.55f), 0.35f to Color.Black.copy(alpha = 0.25f),
                        0.7f to Color.Black.copy(alpha = 0.45f), 1f to Color.Black.copy(alpha = 0.9f),
                    ),
                ),
            )
        }
        TopLook.TINT -> Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to androidx.compose.ui.graphics.lerp(state.tint, Color.Black, 0.35f),
                    0.72f to androidx.compose.ui.graphics.lerp(state.tint, Color.Black, 0.78f),
                    0.74f to Color(0xFF0B0B0E), 1f to Color(0xFF050507),
                ),
            ),
        ) {
            Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)), radius = 1400f)))
        }
        TopLook.SPOTLIGHT -> Box(Modifier.fillMaxSize().background(Color(0xFF0D0D11))) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(state.glow.copy(alpha = 0.42f), state.glow.copy(alpha = 0.12f), Color.Transparent),
                        center = androidx.compose.ui.geometry.Offset(960f, 560f), radius = 780f,
                    ),
                ),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(Color.White.copy(alpha = 0.07f), Color.Transparent),
                        center = androidx.compose.ui.geometry.Offset(960f, 200f), radius = 520f,
                    ),
                ),
            )
        }
    }
}

/**
 * The consoles: the selected one between its neighbours' names (up and down go through them; a
 * change slides the name in from the way it came), the sync state, and the "Sort & view" and
 * "Apps" chips on the right for touch.
 */
@Composable
private fun ConsoleStrip(
    platforms: List<PlatformEntity>,
    selected: Int,
    /** How many of the selected console's games are on the shelf, when a filter leaves out some (else null). */
    shown: Int?,
    /** "Downloaded only" is on: the console's name says so. */
    downloadedOnly: Boolean,
    sync: SyncStatus,
    onSelect: (Int) -> Unit,
    onSortView: () -> Unit,
    onOpenApps: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            platforms.getOrNull(selected - 1)?.let { prev ->
                NeighbourConsole(prev.name, Modifier.weight(1f, fill = false)) { onSelect(selected - 1) }
            }
            platforms.getOrNull(selected)?.let { current ->
                // Only the name slides; the focus has already moved, so a quick second press
                // starts the next slide at once and none is lost.
                androidx.compose.animation.AnimatedContent(
                    targetState = selected to consoleLabel(current, shown, downloadedOnly),
                    transitionSpec = {
                        val down = targetState.first > initialState.first
                        val slide = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(STRIP_SLIDE_MS)
                        val fade = androidx.compose.animation.core.tween<Float>(STRIP_SLIDE_MS)
                        (slideInVertically(slide) { if (down) it else -it } + fadeIn(fade)) togetherWith
                            (slideOutVertically(slide) { if (down) -it else it } + fadeOut(fade))
                    },
                    label = "console",
                ) { (_, label) ->
                    Text(
                        label,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.primary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                    )
                }
            }
            platforms.getOrNull(selected + 1)?.let { next ->
                NeighbourConsole(next.name, Modifier.weight(1f, fill = false)) { onSelect(selected + 1) }
            }
        }
        // A sync's state; after one failed, Y retries it.
        if (sync is SyncStatus.Running || sync is SyncStatus.Failed) {
            Text(
                if (sync is SyncStatus.Running) "Syncing ${sync.platform}…" else "Sync failed",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
        SortViewChip(onSortView, Modifier.padding(start = 12.dp))
        AppsChip(onOpenApps, Modifier.padding(start = 8.dp))
    }
}

/** How long the console's name takes to slide in. */
private const val STRIP_SLIDE_MS = 140

/**
 * How many of [platform]'s games the shelf shows, for its label: with "Downloaded only", the size
 * of the shelf's list once that list is of [platform] ([gamesFor]); null (RomM's count) otherwise,
 * so a shelf just switched to never shows the last one's number, or a 0 that only means loading.
 */
internal fun shownCount(platform: PlatformEntity, downloadedOnly: Boolean, gamesFor: Long?, shownGames: Int): Int? =
    shownGames.takeIf { downloadedOnly && gamesFor == platform.id }

/**
 * A console's name and how many games it has: RomM's count, or [shown] (what's on the shelf)
 * while "Downloaded only" leaves some out, which [downloaded] says as "9 of 24". Shelves of
 * Genkan's own (no RomM id) have no count, and the filter doesn't apply to them.
 */
internal fun consoleLabel(platform: PlatformEntity, shown: Int? = null, downloaded: Boolean = false): String = when {
    platform.id < 0 -> platform.name
    downloaded && shown != null -> "${platform.name}  $shown of ${platform.romCount}"
    else -> "${platform.name}  ${shown ?: platform.romCount}"
}

@Composable
private fun NeighbourConsole(name: String, modifier: Modifier, onClick: () -> Unit) {
    Text(
        name,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
    )
}

/** The button that switches to [target]; Select does the same from the pad. */
@Composable
private fun SortViewChip(onOpen: () -> Unit, modifier: Modifier = Modifier) =
    StripChip(PadButton.SELECT, "Sort & view", onOpen, modifier)

/** The app drawer's way in, tucked in the corner: a tap opens it, as B does. */
@Composable
private fun AppsChip(onOpen: () -> Unit, modifier: Modifier = Modifier) =
    StripChip(PadButton.B, "Apps", onOpen, modifier)

/** A small tappable chip: a pad button's glyph (when it has one) and what it does. */
@Composable
private fun StripChip(button: PadButton?, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surface)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        button?.let { ButtonGlyph(it) }
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurface)
    }
}

/** Under the shelf: the focused game's title and console, and the library's few essential hints. */
@Composable
private fun HintBar(
    game: GameEntity?,
    console: String,
    download: DownloadEntity?,
    notice: String?,
    emulatorFor: (String) -> String?,
    favourite: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                game?.name ?: " ",
                style = MaterialTheme.typography.titleLarge,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                notice ?: game?.let { shelfStatus(it, console, download, emulatorFor) } ?: console,
                style = MaterialTheme.typography.bodyMedium,
                color = if (notice != null) colors.primary else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HintRow(
            Hints.library(game, download, emulatorFor, favourite = favourite),
            Modifier.padding(start = 16.dp),
        )
    }
}

/**
 * The line under the title: the console, the year, the size and whether the game is here (and
 * playable: with no emulator for its console, A has nothing to offer, so this line says why).
 */
private fun shelfStatus(game: GameEntity, console: String, download: DownloadEntity?, emulatorFor: (String) -> String?): String {
    if (LocalShelves.isLocal(game)) return console
    val state = when (download?.state) {
        null -> "not downloaded"
        DownloadState.QUEUED -> "queued"
        DownloadState.RUNNING -> {
            val percent = if (download.bytesTotal > 0) download.bytesDone * 100 / download.bytesTotal else 0
            "downloading $percent%"
        }
        DownloadState.INSTALLED -> if (emulatorFor(game.platformSlug) != null) "on this device" else "on this device, no emulator installed"
        DownloadState.FAILED -> "failed: ${download.error ?: "unknown error"}"
    }
    return listOfNotNull(console, game.releaseYear?.toString(), formatSize(game.fsSizeBytes), state).joinToString("  ·  ")
}

@Composable
private fun Header(title: String, sync: SyncStatus, subtitle: String?, onSortView: () -> Unit, onOpenApps: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, color = colors.primary)
            Text(
                subtitle ?: " ",
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // What the pad does anywhere in the library, as on the shelf's console strip; the
            // focused game's own hints are under the grid. While a sync runs, its state stands in.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                syncLabel(sync).takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortViewChip(onSortView)
                AppsChip(onOpenApps)
            }
        }
    }
}

@Composable
private fun GameGrid(
    games: List<GameEntity>,
    downloads: Map<Long, DownloadEntity>,
    focusedIndex: Int?,
    coverModel: (GameEntity) -> Any?,
    onColumns: (Int) -> Unit,
    onSelect: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = ((maxWidth + GridSpacing) / (CoverMinWidth + GridSpacing)).toInt().coerceAtLeast(1)
        LaunchedEffect(columns) { onColumns(columns) }
        val gridState = rememberLazyGridState()
        LaunchedEffect(focusedIndex, games.size) {
            val index = focusedIndex ?: return@LaunchedEffect
            val visible = gridState.layoutInfo.visibleItemsInfo
            val fullyVisible = visible.filter { it.offset.y >= 0 && it.offset.y + it.size.height <= gridState.layoutInfo.viewportEndOffset }
            if (fullyVisible.none { it.index == index }) gridState.animateScrollToItem(index)
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            horizontalArrangement = Arrangement.spacedBy(GridSpacing),
            verticalArrangement = Arrangement.spacedBy(GridSpacing),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            itemsIndexed(games, key = { _, game -> game.id }) { index, game ->
                GameCard(game, coverModel(game), downloads[game.id], focused = index == focusedIndex, onClick = { onSelect(index) })
            }
        }
    }
}

@Composable
private fun GameCard(game: GameEntity, cover: Any?, download: DownloadEntity?, focused: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            // For accessibility (and device tests): the card is its game, the focused one selected.
            // Cleared and set: the card's title and badges under it would otherwise merge in, and
            // Compose then hands the description to a node of its own beside the clickable one.
            .clearAndSetSemantics {
                contentDescription = game.name
                selected = focused
            },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(shape)
                .background(colors.surface)
                .border(if (focused) 4.dp else 0.dp, if (focused) colors.primary else Color.Transparent, shape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                game.name,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(8.dp),
            )
            if (cover != null) {
                val isIcon = game.platformSlug == LocalShelves.APPS_SLUG
                AsyncImage(
                    model = cover,
                    // The card is titled (its semantics): its cover is decoration.
                    contentDescription = null,
                    contentScale = if (isIcon) ContentScale.Fit else ContentScale.Crop,
                    modifier = if (isIcon) Modifier.fillMaxSize().padding(28.dp) else Modifier.fillMaxSize(),
                )
            }
            DownloadBadge(download, Modifier.align(Alignment.BottomCenter))
        }
        Text(
            game.name,
            style = MaterialTheme.typography.bodySmall,
            color = if (focused) colors.primary else colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** Progress bar while queued or downloading, a check mark once the game is on the device. */
@Composable
private fun DownloadBadge(download: DownloadEntity?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    when (download?.state) {
        null -> Unit
        DownloadState.INSTALLED -> Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.TopEnd) {
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(colors.primary),
                contentAlignment = Alignment.Center,
            ) { Text("✓", color = Color.Black, style = MaterialTheme.typography.titleSmall) }
        }
        DownloadState.FAILED -> Box(modifier.fillMaxWidth().background(Color(0xCC8B1A1A)).padding(6.dp)) {
            Text("Failed", color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
        DownloadState.QUEUED, DownloadState.RUNNING -> {
            val fraction = if (download.bytesTotal > 0) download.bytesDone.toFloat() / download.bytesTotal else 0f
            Box(modifier.fillMaxWidth().height(8.dp).background(Color(0x99000000))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(colors.primary))
            }
        }
    }
}

private fun gameLine(game: GameEntity, download: DownloadEntity?, emulatorFor: (String) -> String?): String {
    if (LocalShelves.isLocal(game)) return game.name
    val size = formatSize(game.fsSizeBytes)
    val state = when (download?.state) {
        null -> size
        DownloadState.QUEUED -> "queued"
        DownloadState.RUNNING -> {
            val percent = if (download.bytesTotal > 0) download.bytesDone * 100 / download.bytesTotal else 0
            "downloading $percent% of $size"
        }
        DownloadState.INSTALLED -> if (emulatorFor(game.platformSlug) != null) size else "$size  ·  no emulator installed"
        DownloadState.FAILED -> "failed: ${download.error ?: "unknown error"}"
    }
    return "${game.name}  ·  $state"
}

/** What a console shows when "downloaded only" leaves nothing of it. */
@Composable
private fun NothingDownloaded() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            "Nothing from this console is on the device.\nL3: all games",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The "Sort & filter" panel over the library's top right: the sort and "downloaded only", the
 * focused row ([row]) marked. Taps work too: a row is changed by tapping it, Close shuts it.
 */
@Composable
internal fun OrderPanelCard(
    order: LibraryOrder,
    row: Int,
    view: LibraryView,
    onOrder: (LibraryOrder) -> Unit,
    onToggleView: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier
            .padding(top = 64.dp, end = 24.dp)
            .width(360.dp)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.onSurface.copy(alpha = 0.12f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Sort & view", style = MaterialTheme.typography.titleMedium, color = colors.primary)
        val rows = listOf(
            "Sort" to order.sort.label,
            "Downloaded only" to if (order.downloadedOnly) "On" else "Off",
            "View" to if (view == LibraryView.SHELF) "Shelf" else "Grid",
        )
        // A tap on a row changes it as A does: the sort and filter through the order, the view by switching.
        val change = { index: Int, step: Int -> if (index == OrderPanel.VIEW) onToggleView() else onOrder(OrderPanel.change(order, index, step)) }
        rows.forEachIndexed { index, (name, value) ->
            val focused = index == row
            Row(
                Modifier
                    .fillMaxWidth()
                    // The shape drawn, not clipped to: a Sort arrow's touch area reaches past the row.
                    .background(if (focused) colors.primary.copy(alpha = 0.18f) else Color.Transparent, RoundedCornerShape(8.dp))
                    .border(2.dp, if (focused) colors.primary else Color.Transparent, RoundedCornerShape(8.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { change(index, 1) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                if (index == 0) {
                    // Each arrow steps its own way (the rest of the row steps on, as A does).
                    SortArrow("‹", Modifier.padding(horizontal = 8.dp)) { onOrder(OrderPanel.change(order, index, -1)) }
                    Text(value, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    SortArrow("›", Modifier.padding(start = 8.dp)) { onOrder(OrderPanel.change(order, index, 1)) }
                } else {
                    Text(value, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HintRow(Hints.orderPanel, Modifier.weight(1f))
            Text(
                "Close",
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
                modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
            )
        }
    }
}

/**
 * One of the Sort row's arrows, drawn as before ([modifier]: its spacing) but taking taps over
 * at least [ARROW_TARGET] square around it, past its glyph and the row's padding.
 */
@Composable
private fun SortArrow(glyph: String, modifier: Modifier, onTap: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.layout { measurable, constraints ->
            // Laid out at the glyph's size, so the row doesn't move; the touch area grows past it.
            val p = measurable.measure(constraints)
            layout(p.width, p.height) { p.place(0, 0) }
        },
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
        Box(
            Modifier
                .matchParentSize()
                .wrapContentSize(unbounded = true)
                .size(ARROW_TARGET)
                .testTag("sort-arrow-$glyph")
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap),
        )
    }
}

/** The least a Sort arrow takes taps over, either way (Material's minimum touch target). */
private val ARROW_TARGET = 48.dp

@Composable
private fun EmptyLibrary(sync: SyncStatus) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            when (sync) {
                is SyncStatus.Running, SyncStatus.Idle -> "Loading your RomM library…"
                is SyncStatus.Failed -> "Couldn't load the library: ${sync.message}\nPress Y to retry."
                is SyncStatus.Done -> "Your RomM library is empty."
            },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
    }
}

private fun syncLabel(sync: SyncStatus): String = when (sync) {
    SyncStatus.Idle -> ""
    is SyncStatus.Running -> "Syncing ${sync.platform}…"
    is SyncStatus.Done -> ""
    is SyncStatus.Failed -> "Sync failed"
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
    bytes > 0 -> "%.0f KB".format(bytes / 1024.0)
    else -> "—"
}

/** The game whose full box is turned to its back ([turnedId], by R3), and which games R3 can turn ([canTurn]). */
data class ShelfTurn(val turnedId: Long? = null, val canTurn: (GameEntity) -> Boolean = { false })
