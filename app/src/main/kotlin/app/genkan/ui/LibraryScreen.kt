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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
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
import app.genkan.library.QuickMenu
import app.genkan.library.QuickMenuState
import app.genkan.library.QuickSettings
import app.genkan.library.QuickSettingsState
import app.genkan.library.LibraryView
import app.genkan.library.OrderPanel
import app.genkan.library.PlatformEntity
import app.genkan.library.SyncStatus
import coil3.compose.AsyncImage
import coil3.request.allowHardware
import coil3.toBitmap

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
    val footer by viewModel.footerFacts.collectAsStateWithLifecycle()
    val section by viewModel.section.collectAsStateWithLifecycle()
    val quickMenu by viewModel.quickMenu.collectAsStateWithLifecycle()
    val quickSettings by viewModel.quickSettings.collectAsStateWithLifecycle()
    val detailsOnPage by viewModel.detailsOnPage.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(Hints.LocalDetailsOnPage provides detailsOnPage) {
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
            footer = footer,
            section = section,
            quickMenu = quickMenu,
            onQuickMenuTap = viewModel::chooseQuickMenu,
            onCloseQuickMenu = viewModel::closeQuickMenu,
            quickSettings = quickSettings,
            onQuickSettingTap = viewModel::chooseQuickSetting,
            onBrightnessStep = viewModel::stepBrightness,
            onCloseQuickSettings = viewModel::closeQuickSettings,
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
    /** The focused game's play totals and achievements, for the footer's stats line. */
    footer: FooterFacts? = null,
    /** The section an L2 or R2 jump just landed in, shown a moment over the shelf. */
    section: String? = null,
    /** The quick menu (L3) while it's open. */
    quickMenu: QuickMenuState? = null,
    onQuickMenuTap: (Int) -> Unit = {},
    onCloseQuickMenu: () -> Unit = {},
    /** The quick settings (R3) while open. */
    quickSettings: QuickSettingsState? = null,
    onQuickSettingTap: (Int) -> Unit = {},
    onBrightnessStep: (Int) -> Unit = {},
    onCloseQuickSettings: () -> Unit = {},
) {
    Box(Modifier.fillMaxSize()) {
        // While the insert animation has the disc or cartridge, the shelf's own goes back in its case.
        LibraryBody(
            view, platforms, games, focus, sync, downloads, notice, coverModel, artModel, emulatorFor,
            onSelectPlatform, onColumns, onSelectGame, if (insert != null) false else staticMedia, favourites,
            order.downloadedOnly, gamesFor, turn, footer,
        )
        SectionFlash(section, Modifier.align(Alignment.Center))
        if (quickSettings != null) QuickSettingsCard(quickSettings, onQuickSettingTap, onBrightnessStep, onCloseQuickSettings, Modifier.align(Alignment.CenterEnd))
        if (quickMenu != null) QuickMenuCard(quickMenu, platforms, onQuickMenuTap, onCloseQuickMenu, Modifier.align(Alignment.CenterStart))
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
    staticMedia: Boolean?,
    favourites: Set<Long>,
    downloadedOnly: Boolean,
    gamesFor: Long?,
    turn: ShelfTurn,
    footer: FooterFacts?,
) {
    if (view == LibraryView.SHELF) {
        ShelfLibrary(platforms, games, focus, sync, downloads, notice, coverModel, artModel, emulatorFor, onSelectGame, staticMedia, favourites, downloadedOnly, gamesFor, turn, footer)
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
                Hints.library(gridGame, gridGame?.let { downloads[it.id] }, emulatorFor, favourite = gridGame?.id in favourites, grid = true, details = Hints.LocalDetailsOnPage.current),
                Modifier.padding(top = 12.dp),
                wrap = true,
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
 * The shelf view, kept calm: the console's own tint as the background with a soft glow behind
 * the focused box from its cover, the console and the time at the top, the cases in the middle,
 * and underneath the focused game's logo (or title), one muted line, one stats line and the few
 * essential hints. Sorting, the view and the apps are on the bottom screen for touch.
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
    onSelectGame: (Int) -> Unit,
    staticMedia: Boolean?,
    favourites: Set<Long>,
    downloadedOnly: Boolean,
    gamesFor: Long?,
    turn: ShelfTurn,
    footer: FooterFacts?,
) {
    val shelf = platforms.getOrNull(focus.platformIndex)
    val game = games.getOrNull(focus.gameIndex)
    Box(Modifier.fillMaxSize()) {
        CalmBackground(
            tint = Color(CalmTop.tint(shelf?.slug)),
            glowFrom = game?.let(coverModel),
        )
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 14.dp)) {
            TopBar(
                platforms = platforms,
                selected = focus.platformIndex,
                shown = shelf?.let { shownCount(it, downloadedOnly, gamesFor, games.size) },
                downloadedOnly = downloadedOnly,
                sync = sync,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    platforms.isEmpty() -> EmptyLibrary(sync)
                    // Under "downloaded only", a console with nothing shown has nothing downloaded;
                    // otherwise an empty list (before the first query returns) draws nothing.
                    games.isEmpty() -> if (downloadedOnly) shelf?.takeIf { it.id > 0 }?.let { NothingDownloaded() }
                    else -> GameShelf(
                        games = games,
                        focusedIndex = focus.gameIndex,
                        active = true,
                        downloads = downloads,
                        coverModel = coverModel,
                        artModel = artModel,
                        onSelect = onSelectGame,
                        staticMedia = staticMedia,
                        shelfId = shelf?.id ?: 0L,
                        boxTurned = BoxTurn.isTurned(turn.turnedId, game),
                    )
                }
            }
            CalmFooter(
                game = game,
                console = game?.let { ContinuePlaying.consoleOf(it, platforms, shelf) } ?: shelf?.name.orEmpty(),
                logo = artModel(game?.logoPath),
                download = game?.let { downloads[it.id] },
                facts = footer?.takeIf { it.gameId == game?.id },
                notice = notice,
                emulatorFor = emulatorFor,
                favourite = game?.id in favourites,
            )
        }
    }
}

/**
 * The background: the console's [tint], darkening down to a floor under the shelf, with a soft
 * vignette, and a glow behind the focused box in its cover's colour ([glowFrom], the cover's
 * image model; a lighter tint until it is read, and in previews).
 */
@Composable
private fun CalmBackground(tint: Color, glowFrom: Any?) {
    val shownTint by androidx.compose.animation.animateColorAsState(tint, androidx.compose.animation.core.tween(BACKGROUND_FADE_MS), label = "tint")
    val glow = rememberCoverGlow(glowFrom)
    val shownGlow by androidx.compose.animation.animateColorAsState(
        glow ?: androidx.compose.ui.graphics.lerp(tint, Color.White, 0.35f),
        androidx.compose.animation.core.tween(BACKGROUND_FADE_MS),
        label = "glow",
    )
    Box(
        Modifier
            .fillMaxSize()
            .toEdge()
            .drawBehind {
                drawRect(
                    Brush.verticalGradient(
                        0f to androidx.compose.ui.graphics.lerp(shownTint, Color.Black, 0.35f),
                        0.72f to androidx.compose.ui.graphics.lerp(shownTint, Color.Black, 0.78f),
                        0.74f to Color(0xFF0B0B0E),
                        1f to Color(0xFF050507),
                    ),
                )
                drawRect(Brush.radialGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)), radius = size.maxDimension * 0.75f))
                drawRect(
                    Brush.radialGradient(
                        listOf(shownGlow.copy(alpha = 0.36f), shownGlow.copy(alpha = 0.1f), Color.Transparent),
                        center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height * 0.52f),
                        radius = size.minDimension * 0.68f,
                    ),
                )
            },
    )
}

/**
 * The glow's colour from the cover [model]: a tiny copy of it read from the art cache and
 * averaged (CalmTop.glow). Null until it is read, or in previews (where nothing is fetched).
 * The last colour stays while the next is read, so the glow never blinks off between games.
 */
@Composable
private fun rememberCoverGlow(model: Any?): Color? {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return null
    val context = androidx.compose.ui.platform.LocalContext.current
    var last by remember { mutableStateOf<Color?>(null) }
    LaunchedEffect(model) {
        if (model == null) return@LaunchedEffect
        val read = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val request = coil3.request.ImageRequest.Builder(context).data(model).size(16).allowHardware(false).build()
                val image = (coil3.SingletonImageLoader.get(context).execute(request) as? coil3.request.SuccessResult)?.image ?: return@runCatching null
                val bitmap = image.toBitmap()
                Color(CalmTop.glow(android.graphics.Bitmap.createScaledBitmap(bitmap, 1, 1, true).getPixel(0, 0)))
            }.getOrNull()
        }
        if (read != null) last = read
    }
    return last
}

/**
 * The top bar: the console (its name sliding in from the way it came; up and down go through
 * them) with its game count, a sync's state, and the time. Nothing else.
 */
@Composable
private fun TopBar(
    platforms: List<PlatformEntity>,
    selected: Int,
    /** How many of the selected console's games are on the shelf, when a filter leaves out some (else null). */
    shown: Int?,
    /** "Downloaded only" is on: the console's name says so. */
    downloadedOnly: Boolean,
    sync: SyncStatus,
) {
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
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
                    Text(label, style = MaterialTheme.typography.titleLarge, color = TOP_TEXT, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // A sync's state, quietly; after one failed, Y retries it.
        syncLabel(sync).takeIf { it.isNotEmpty() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = TOP_MUTED, modifier = Modifier.padding(end = 20.dp))
        }
        TopClock()
    }
}

/** The time, as the device shows it (12 or 24 hours), kept to the minute; fixed in previews. */
@Composable
private fun TopClock() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    if (!preview) {
        LaunchedEffect(Unit) {
            while (true) {
                kotlinx.coroutines.delay(60_000L - System.currentTimeMillis() % 60_000L)
                now = System.currentTimeMillis()
            }
        }
    }
    val text = if (preview) "10:24" else android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(now))
    Text(text, style = MaterialTheme.typography.titleMedium, color = TOP_MUTED)
}

/** How long the console's name takes to slide in. */
private const val STRIP_SLIDE_MS = 140

/** How long the background takes to change colour. */
private const val BACKGROUND_FADE_MS = 400

/** The top screen's text over its tinted background: near-white, and a muted grey. */
private val TOP_TEXT = Color.White.copy(alpha = 0.92f)
private val TOP_MUTED = Color.White.copy(alpha = 0.6f)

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

/**
 * Under the shelf, kept calm: the game's logo (where RomM has one, else its title), one muted
 * line (developer and year), one stats line from what is known ([facts]: time played, rating,
 * achievements; a field with nothing known is left out, never a placeholder), and the few
 * essential hints. A [notice] takes the stats line's place while it shows.
 */
@Composable
private fun CalmFooter(
    game: GameEntity?,
    console: String,
    logo: Any?,
    download: DownloadEntity?,
    facts: FooterFacts?,
    notice: String?,
    emulatorFor: (String) -> String?,
    favourite: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    FooterLayout(Modifier.fillMaxWidth().padding(top = 6.dp).testTag(CALM_FOOTER_TAG)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            var logoFailed by remember(logo) { mutableStateOf(false) }
            // The logo's height whether or not there is one, so the shelf above never moves between
            // a game with a logo and one with only its title.
            Box(Modifier.height(LOGO_HEIGHT).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                if (game != null && logo != null && !logoFailed) {
                    // A dark logo gets a soft light halo, so it reads on the dark background.
                    TitleLogo(
                        model = logo,
                        contentDescription = game.name,
                        alignment = Alignment.CenterStart,
                        onError = { logoFailed = true },
                        modifier = Modifier.fillMaxHeight().fillMaxWidth(0.55f),
                    )
                } else {
                    Text(
                        game?.name ?: " ",
                        style = MaterialTheme.typography.headlineSmall,
                        color = TOP_TEXT,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                game?.let { CalmTop.subtitle(it, console) } ?: console,
                style = MaterialTheme.typography.bodyLarge,
                color = TOP_MUTED,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val stats = game?.let {
                CalmTop.stats(it, facts?.totals, facts?.achievements, download)
                    ?: "No emulator for this console".takeIf { _ -> noEmulator(it, download, emulatorFor) }
            }
            Text(
                notice ?: stats ?: " ",
                style = MaterialTheme.typography.bodyMedium,
                color = if (notice != null) colors.primary else Color.White.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // One screen has the Details hint too: with large text the row may not fit, and wraps whole.
        val details = Hints.LocalDetailsOnPage.current
        HintRow(Hints.library(game, download, emulatorFor, favourite = favourite, details = details), Modifier.padding(bottom = 2.dp), wrap = details)
    }
}

/**
 * The footer's two parts: the game's text and the hints. Side by side, bottoms lined up, the
 * hints at the end and the text taking the rest, while that leaves the text [FOOTER_TEXT_MIN];
 * on a narrower screen (a 4:3 one) the hints go under the text instead, at the end, so the
 * title and the stats line aren't squeezed to a word.
 */
@Composable
private fun FooterLayout(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val (text, hints) = measurables
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width, maxHeight = constraints.maxHeight)
        val beside = FOOTER_HINTS_GAP.roundToPx()
        val hintsWidth = (hints.maxIntrinsicWidth(constraints.maxHeight) + beside).coerceAtMost(width)
        if (width - hintsWidth >= FOOTER_TEXT_MIN.roundToPx()) {
            val hintsPlaced = hints.measure(loose)
            val textWidth = width - hintsPlaced.width - beside
            val textPlaced = text.measure(loose.copy(minWidth = textWidth, maxWidth = textWidth))
            val height = maxOf(textPlaced.height, hintsPlaced.height)
            layout(width, height) {
                textPlaced.place(0, height - textPlaced.height)
                hintsPlaced.place(width - hintsPlaced.width, height - hintsPlaced.height)
            }
        } else {
            val textPlaced = text.measure(loose.copy(minWidth = width))
            val hintsPlaced = hints.measure(loose)
            val gap = FOOTER_STACK_GAP.roundToPx()
            layout(width, textPlaced.height + gap + hintsPlaced.height) {
                textPlaced.place(0, 0)
                hintsPlaced.place(width - hintsPlaced.width, textPlaced.height + gap)
            }
        }
    }
}

/** The least the footer's text keeps beside the hints before they go under it. */
private val FOOTER_TEXT_MIN = 240.dp

/** Between the footer's text and the hints beside it. */
private val FOOTER_HINTS_GAP = 16.dp

/** Between the footer's text and the hints under it. */
private val FOOTER_STACK_GAP = 8.dp

/** A game on this device that nothing here can play: no emulator for its console. */
private fun noEmulator(game: GameEntity, download: DownloadEntity?, emulatorFor: (String) -> String?): Boolean =
    !LocalShelves.isLocal(game) && download?.state == DownloadState.INSTALLED && emulatorFor(game.platformSlug) == null

/** The logo's height in the footer, kept for a title too. */
private val LOGO_HEIGHT = 64.dp

/** The shelf's footer, for tests that check it keeps its place. */
internal const val CALM_FOOTER_TAG = "calm-footer"

@Composable
private fun Header(title: String, sync: SyncStatus, subtitle: String?) {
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

/**
 * The section an L2 or R2 jump landed in (a letter, a kana row, 漢 or #), large over the shelf
 * for a moment, so a run of jumps shows where it is.
 */
@Composable
private fun SectionFlash(section: String?, modifier: Modifier = Modifier) {
    androidx.compose.animation.AnimatedVisibility(
        visible = section != null,
        enter = fadeIn(androidx.compose.animation.core.tween(90)),
        exit = fadeOut(androidx.compose.animation.core.tween(200)),
        modifier = modifier,
    ) {
        var shown by remember { mutableStateOf("") }
        if (section != null) shown = section
        Box(
            Modifier
                .size(160.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(Color.Black.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(shown, style = MaterialTheme.typography.displayLarge, color = Color.White)
        }
    }
}

/**
 * The quick menu (L3) over the library: a short list of ways to a game, or the most played games
 * with their time; the row the pad is on outlined, a tap choosing it. A help line says what the
 * hint row leaves out: L2 and R2 jump by section, the right stick turns the box.
 */
@Composable
internal fun QuickMenuCard(
    menu: QuickMenuState,
    platforms: List<PlatformEntity>,
    onTap: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .padding(start = 32.dp)
            .width(460.dp)
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.97f))
            .border(1.dp, colors.onSurface.copy(alpha = 0.12f), shape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val mostPlayed = menu.page == QuickMenu.Page.MOST_PLAYED
        Text(if (mostPlayed) "Most played" else "Quick menu", style = MaterialTheme.typography.titleLarge, color = colors.primary)
        val rows: List<Pair<String, String?>> = if (mostPlayed) {
            menu.mostPlayed.map { (game, ms) ->
                game.name to listOfNotNull(
                    "Played ${GameDetailsFormat.duration(ms)}",
                    platforms.firstOrNull { it.id == game.platformId }?.name,
                ).joinToString("  ·  ")
            }
        } else {
            menu.items.map { item ->
                if (item == QuickMenu.Item.DELETE && menu.deleteArmed) "Press A again to delete" to "The game's files leave this device" else item.label to null
            }
        }
        rows.forEachIndexed { index, (title, detail) ->
            val focused = index == menu.row
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(if (focused) colors.primary.copy(alpha = 0.18f) else Color.Transparent, RoundedCornerShape(10.dp))
                    .border(2.dp, if (focused) colors.primary else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTap(index) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1) }
            }
        }
        if (!mostPlayed) {
            Text(
                "L2 / R2 jump by letter  ·  right stick turns the box",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HintRow(
                listOf(ButtonHint(PadButton.A, "Choose"), ButtonHint(PadButton.B, if (mostPlayed) "Back" else "Close")),
                Modifier.weight(1f),
            )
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
 * The quick settings (R3) over the library: the screen's brightness (left and right step it; until
 * Genkan may change it, A opens Android's page to allow it), the home screen's sounds and haptics,
 * and AYN's own quick settings in the system's panel.
 */
@Composable
internal fun QuickSettingsCard(
    state: QuickSettingsState,
    onTap: (Int) -> Unit,
    onBrightnessStep: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .padding(end = 32.dp)
            .width(460.dp)
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.97f))
            .border(1.dp, colors.onSurface.copy(alpha = 0.12f), shape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Quick settings", style = MaterialTheme.typography.titleLarge, color = colors.primary)
        QuickSettings.Row.entries.forEachIndexed { index, row ->
            val focused = index == state.row
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (focused) colors.primary.copy(alpha = 0.18f) else Color.Transparent, RoundedCornerShape(10.dp))
                    .border(2.dp, if (focused) colors.primary else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTap(index) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(row.label, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    val detail = when (row) {
                        QuickSettings.Row.BRIGHTNESS -> if (state.brightness == null) "A: allow Genkan to change it" else null
                        QuickSettings.Row.AYN -> "Performance, fan and more, in the system's panel"
                        QuickSettings.Row.ANDROID -> "Wi-Fi, developer options and the rest"
                        else -> null
                    }
                    detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
                }
                when (row) {
                    QuickSettings.Row.BRIGHTNESS -> state.brightness?.let { level ->
                        SortArrow("‹", Modifier.padding(horizontal = 8.dp)) { onBrightnessStep(-1) }
                        Text("${QuickSettings.percent(level)}%", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                        SortArrow("›", Modifier.padding(start = 8.dp)) { onBrightnessStep(1) }
                    }
                    QuickSettings.Row.UI_SOUNDS -> Text(if (state.uiSounds) "On" else "Off", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    QuickSettings.Row.HAPTICS -> Text(if (state.haptics) "On" else "Off", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    QuickSettings.Row.AYN, QuickSettings.Row.ANDROID ->
                        Text("›", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HintRow(listOf(ButtonHint(PadButton.A, "Change"), ButtonHint(listOf(PadButton.B, PadButton.R3), "Close")), Modifier.weight(1f))
            Text(
                "Close",
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
                modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
            )
        }
    }
}
