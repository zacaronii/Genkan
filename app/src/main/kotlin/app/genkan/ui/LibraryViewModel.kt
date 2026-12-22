package app.genkan.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.genkan.art.ArtLoaders
import app.genkan.art.RomMArt
import app.genkan.art.ShelfPrefetch
import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadQueue
import app.genkan.download.DownloadState
import app.genkan.feedback.Cue
import app.genkan.feedback.UiFeedback
import app.genkan.input.PadKey
import app.genkan.input.Wrap
import app.genkan.launch.GameLauncher
import app.genkan.launch.GameNative
import app.genkan.launch.AppDrawer
import app.genkan.launch.AppChoices
import app.genkan.launch.AppFavorites
import app.genkan.launch.DrawerApp
import app.genkan.launch.DrawerRow
import app.genkan.launch.EmulatorCatalog
import app.genkan.launch.EmulatorDef
import android.app.ActivityManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import app.genkan.launch.HookKit
import app.genkan.launch.LocalShelves
import app.genkan.launch.LaunchResult
import app.genkan.play.PlaySessionDao
import app.genkan.play.SessionTracker
import app.genkan.reader.NowPlaying
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import android.animation.ValueAnimator
import android.os.SystemClock
import app.genkan.home.LauncherPresence
import app.genkan.launch.LaunchPlan
import app.genkan.library.ArtworkWarmer
import app.genkan.library.ContinuePlaying
import app.genkan.library.FavouriteDao
import app.genkan.library.Favourites
import app.genkan.library.GameCase
import app.genkan.library.InsertTimeline
import app.genkan.library.MediaKind
import kotlinx.coroutines.flow.first
import app.genkan.library.FocusedGame
import app.genkan.saves.SaveSync
import app.genkan.azahar.AzaharText
import app.genkan.ppsspp.PpssppText
import kotlinx.coroutines.withTimeoutOrNull
import app.genkan.library.GameEntity
import app.genkan.library.LibraryDao
import app.genkan.library.LibraryFocus
import app.genkan.library.FocusMemory
import app.genkan.library.QuickMenu
import app.genkan.library.QuickMenuState
import app.genkan.library.QuickSettings
import app.genkan.library.QuickSettingsState
import app.genkan.library.Sections
import app.genkan.library.LibraryNavigator
import app.genkan.library.LibraryOrder
import app.genkan.library.OrderPanel
import app.genkan.library.LibrarySync
import app.genkan.library.LibraryView
import app.genkan.library.LibraryViewSettings
import app.genkan.library.PlatformEntity
import app.genkan.library.SyncStatus
import app.genkan.romm.RomMSession
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class LibraryEvent {
    /** Downloads need "All files access" so emulators can read the shared ROMs folder. */
    data object NeedStorageAccess : LibraryEvent()
    /** Ask once, so the download progress notification is visible. */
    data object NeedNotifications : LibraryEvent()
    /** The quick settings' brightness needs "Modify system settings": Android's page for it. */
    data object NeedWriteSettings : LibraryEvent()
    /** The quick settings' "AYN quick settings": the system's own Quick Settings panel. */
    data object OpenSystemQuickSettings : LibraryEvent()
    data object OpenAndroidSettings : LibraryEvent()
    /** Y on one screen: the focused game's details, as a page of their own. */
    data object OpenDetails : LibraryEvent()
    /** The quick menu's "Lines" (one screen): [game]'s lines in the reader, on a page. */
    data class OpenLines(val game: GameEntity) : LibraryEvent()
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    dao: LibraryDao,
    playSessions: PlaySessionDao,
    private val favouriteDao: FavouriteDao,
    private val session: RomMSession,
    private val librarySync: LibrarySync,
    private val downloadQueue: DownloadQueue,
    private val gameLauncher: GameLauncher,
    private val localShelves: LocalShelves,
    private val hookKit: HookKit,
    private val sessionTracker: SessionTracker,
    private val testMode: app.genkan.play.TestMode,
    private val nowPlaying: NowPlaying,
    private val focusedGame: FocusedGame,
    private val builtInPlayer: app.genkan.core.BuiltInPlayer,
    private val readingKeeper: app.genkan.play.ReadingKeeper,
    private val saveSync: SaveSync,
    private val ppssppText: PpssppText,
    private val azaharText: AzaharText,
    private val artworkWarmer: ArtworkWarmer,
    private val viewSettings: LibraryViewSettings,
    private val launcherPresence: LauncherPresence,
    private val artLoaders: ArtLoaders,
    private val shelfPrefetch: ShelfPrefetch,
    private val appFavorites: AppFavorites,
    /** The home screen's sounds and haptics. */
    private val feedback: UiFeedback,
    dualScreen: app.genkan.home.DualScreenState,
) : ViewModel() {

    /** Whether the details open as a page here (DetailsPlace): no second screen to show them. */
    val detailsOnPage: StateFlow<Boolean> = dualScreen.status
        .map { DetailsPlace.onPage(it.mode) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, DetailsPlace.onPage(dualScreen.status.value.mode))

    /** Whether a game's lines are offered (the quick menu's and the details page's "Lines"): LinesPlace.offered. */
    val linesOffered: StateFlow<Boolean> = combine(detailsOnPage, readingKeeper.reading, builtInPlayer.game) { onPage, reading, game ->
        LinesPlace.offered(oneScreen = onPage, keptPlay = reading != null, builtInHeld = game != null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val local = MutableStateFlow(LocalShelves.Shelves(emptyList(), emptyMap()))

    private val _drawerOpen = MutableStateFlow(false)
    /** Whether the app drawer is open over the library (B on the console strip, or the Apps buttons). */
    val drawerOpen: StateFlow<Boolean> = _drawerOpen.asStateFlow()

    private val _drawerFocus = MutableStateFlow(AppDrawer.Focus())
    /** The app the pad is on in the drawer. */
    val drawerFocus: StateFlow<AppDrawer.Focus> = _drawerFocus.asStateFlow()

    private val _showHidden = MutableStateFlow(false)
    /** Whether the drawer lists the hidden apps too (Select); off each time it opens. */
    val drawerShowHidden: StateFlow<Boolean> = _showHidden.asStateFlow()

    private val _drawerMenu = MutableStateFlow<DrawerApp?>(null)
    /** The app a long press opened the drawer's menu for (pin, hide), or null. */
    val drawerMenu: StateFlow<DrawerApp?> = _drawerMenu.asStateFlow()

    /** The owner's pins and hidden or shown apps. */
    val drawerChoices: StateFlow<AppChoices> = appFavorites.choices.stateIn(viewModelScope, SharingStarted.Eagerly, AppChoices())

    private val drawerEmulators: Set<String> = EmulatorCatalog.emulators.map { it.packageName }.toSet()

    /** The drawer's rows (AppDrawer.rows): pinned first, then emulators, tools, games, those shown by choice, and the hidden when asked. */
    val drawerRows: StateFlow<List<Pair<DrawerRow, List<DrawerApp>>>> =
        combine(local, drawerChoices, _showHidden) { shelves, choices, hidden ->
            AppDrawer.rows(shelves.apps, choices, drawerEmulators, hidden)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** An app's icon for a drawer tile, the same picture each time. */
    fun drawerIcon(app: DrawerApp): Any? = localShelves.iconOf(app.target)

    fun openDrawer() {
        if (local.value.apps.isEmpty()) return
        feedback.play(Cue.OPEN)
        _showHidden.value = false
        _drawerMenu.value = null
        _drawerFocus.value = AppDrawer.Focus()
        _drawerOpen.value = true
    }

    fun closeDrawer() {
        _drawerMenu.value = null
        _drawerOpen.value = false
    }

    /** Opens [app] on the top screen; the drawer closes behind it. */
    fun openApp(app: DrawerApp) {
        if (localShelves.launchApp(app.target)) {
            feedback.play(Cue.SELECT)
            closeDrawer()
            show("Opening ${app.label}…")
        } else {
            feedback.play(Cue.ERROR)
            show("Couldn't open ${app.label}")
        }
    }

    /**
     * Keeps the pad on [app] once [after] changes the rows (a pin, a hide, the hidden row coming
     * or going): in the row it was in if it's still there, else wherever it now is, else on the
     * nearest place.
     */
    private fun refocusDrawer(app: DrawerApp?, after: List<Pair<DrawerRow, List<DrawerApp>>>) {
        val row = drawerRows.value.getOrNull(_drawerFocus.value.row)?.first?.takeIf { it != DrawerRow.PINNED }
        val kept = app?.let { AppDrawer.focusOf(after, it.target, row) }
        _drawerFocus.value = kept ?: if (after.isEmpty()) AppDrawer.Focus() else {
            val r = _drawerFocus.value.row.coerceIn(0, after.size - 1)
            AppDrawer.Focus(r, _drawerFocus.value.column.coerceIn(0, after[r].second.size - 1))
        }
    }

    /** Pins [app] to the top row, or unpins it; the pad stays on it. */
    fun togglePin(app: DrawerApp) {
        val choices = drawerChoices.value
        val pinned = app.target in choices.pinned
        refocusDrawer(app, AppDrawer.rows(local.value.apps, AppDrawer.togglePin(choices, app.target), drawerEmulators, _showHidden.value))
        viewModelScope.launch { appFavorites.togglePin(app.target) }
        _drawerMenu.value = null
        show(if (pinned) "${app.label}: unpinned" else "${app.label}: pinned")
    }

    /** Hides [app], or shows it when it was hidden; the pad stays on it while it's listed. */
    fun toggleHidden(app: DrawerApp) {
        val choices = drawerChoices.value
        val hiding = AppDrawer.visible(app, choices, drawerEmulators)
        refocusDrawer(app, AppDrawer.rows(local.value.apps, AppDrawer.toggleHidden(choices, app, drawerEmulators), drawerEmulators, _showHidden.value))
        viewModelScope.launch { appFavorites.toggleHidden(app, drawerEmulators) }
        _drawerMenu.value = null
        show(if (hiding) "${app.label}: hidden" else "${app.label}: shown")
    }

    /** "Show hidden apps" on or off; the pad stays on its app. */
    fun toggleShowHidden() {
        val focused = drawerRows.value.getOrNull(_drawerFocus.value.row)?.second?.getOrNull(_drawerFocus.value.column)
        val on = !_showHidden.value
        refocusDrawer(focused, AppDrawer.rows(local.value.apps, drawerChoices.value, drawerEmulators, on))
        _showHidden.value = on
    }

    /** A long press on a drawer tile: its menu (pin, hide), for touch. */
    fun openDrawerMenu(app: DrawerApp) {
        _drawerMenu.value = app
    }

    fun closeDrawerMenu() {
        _drawerMenu.value = null
    }

    /** The drawer has the pad while open: arrows move, A opens, X pins, Y hides or shows, Select shows the hidden, B closes. */
    private fun onDrawerKey(key: PadKey, repeatCount: Int): Boolean {
        val rows = drawerRows.value
        val focus = _drawerFocus.value
        val focused = rows.getOrNull(focus.row)?.second?.getOrNull(focus.column)
        // The long press's menu is touch's; any key closes it.
        if (_drawerMenu.value != null) {
            _drawerMenu.value = null
            return true
        }
        when (key) {
            PadKey.B -> if (repeatCount == 0) {
                feedback.play(Cue.CLOSE)
                closeDrawer()
            }
            PadKey.A -> if (repeatCount == 0) focused?.let(::openApp)
            PadKey.X -> if (repeatCount == 0) focused?.let { feedback.play(Cue.SELECT); togglePin(it) }
            PadKey.Y -> if (repeatCount == 0) focused?.let { feedback.play(Cue.SELECT); toggleHidden(it) }
            PadKey.SELECT -> if (repeatCount == 0) {
                feedback.play(Cue.SELECT)
                toggleShowHidden()
            }
            else -> AppDrawer.move(focus, key, rows.map { it.second.size }, repeatCount)?.let {
                feedback.play(if (it == focus) Cue.END else Cue.MOVE)
                _drawerFocus.value = it
            }
        }
        return true
    }

    /** A tap on a drawer tile: focus it and open it. */
    fun tapDrawerApp(row: Int, column: Int) {
        _drawerFocus.value = AppDrawer.Focus(row, column)
        drawerRows.value.getOrNull(row)?.second?.getOrNull(column)?.let(::openApp)
    }

    val downloads: StateFlow<Map<Long, DownloadEntity>> = downloadQueue.downloads

    private val _events = MutableSharedFlow<LibraryEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LibraryEvent> = _events.asSharedFlow()

    private val _notice = MutableStateFlow<String?>(null)
    /** A short message under the title, e.g. a favourite marked. Clears itself. */
    val notice: StateFlow<String?> = _notice.asStateFlow()
    private var noticeJob: Job? = null

    /** Set by the activity: whether Genkan may write to shared storage. */
    var hasStorageAccess: () -> Boolean = { true }

    private val _focus = MutableStateFlow(LibraryFocus())
    val focus: StateFlow<LibraryFocus> = _focus.asStateFlow()

    private val _insert = MutableStateFlow<InsertState?>(null)
    /** The insert animation playing over the library while a game starts, or null. */
    val insert: StateFlow<InsertState?> = _insert.asStateFlow()

    /** The game being started; one at a time. */
    private var launchJob: Job? = null
    /** When the launch began, on the elapsed-realtime clock, and when (since then) it was skipped. */
    private var launchStartedAt = 0L
    private val skippedAt = MutableStateFlow<Long?>(null)

    /**
     * Skips the insert animation when one is playing (see [InsertKey] for which keys may). True
     * when it was.
     */
    fun skipInsert(): Boolean {
        val state = _insert.value ?: return false
        if (!state.skipped) {
            skippedAt.value = SystemClock.elapsedRealtime() - launchStartedAt
            _insert.value = state.copy(skipped = true)
        }
        return true
    }

    /** The shelf or the grid, as last left; the shelf until the stored choice has been read. */
    val view: StateFlow<LibraryView> = viewSettings.view.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryView.DEFAULT)

    /** The Full box setting: whether R3 can turn a box, for the key and the hint. */
    val fullBox: StateFlow<Boolean> = viewSettings.fullBox.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _turnedId = MutableStateFlow<Long?>(null)
    /** The game whose full box is turned to its back (R3), if any; see [BoxTurn]. */
    val turnedId: StateFlow<Long?> = _turnedId.asStateFlow()


    /** Switches between the shelf and the grid, and remembers the choice. */
    fun toggleView() {
        val next = view.value.toggled()
        viewModelScope.launch { viewSettings.setView(next) }
    }

    /** The games on the "Continue playing" shelf, RomM's and PC games, most recently played first. */
    private val recent: StateFlow<List<GameEntity>> =
        combine(
            playSessions.recentPlays(ContinuePlaying.MIN_PLAY_MS),
            playSessions.recentlyPlayed(ContinuePlaying.MIN_PLAY_MS, ContinuePlaying.MAX_GAMES),
            local,
        ) { plays, romm, shelves -> ContinuePlaying.merge(plays, romm, shelves.games[LocalShelves.PC_ID].orEmpty()) }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The games on the "Favourites" shelf, by title. */
    private val favourites: StateFlow<List<GameEntity>> =
        favouriteDao.games().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Every game marked as a favourite, for what R2 and the hints say. */
    val favouriteIds: StateFlow<Set<Long>> =
        favouriteDao.ids().map { it.toSet() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Whether the player has moved the focus yet; until then the library opens on "Continue playing". */
    private var moved = false

    /**
     * "Favourites" first once a game is marked, then "Continue playing" once one has been played
     * (where the library opens), then PC games (the visual novels live there), then RomM's platforms. Apps are in the drawer.
     */
    val platforms: StateFlow<List<PlatformEntity>> =
        combine(dao.platforms(), local, recent, favourites) { romm, shelves, played, marked ->
            listOfNotNull(
                Favourites.platform(marked.size).takeIf { marked.isNotEmpty() },
                ContinuePlaying.platform(played.size).takeIf { played.isNotEmpty() },
            ) +
                shelves.platforms.filter { it.id == LocalShelves.PC_ID } + romm
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The sort and filter for consoles' games, as last left. */
    val order: StateFlow<LibraryOrder> = viewSettings.order.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryOrder())

    /** The games on this device, for "downloaded only". */
    private val installed = downloadQueue.downloads
        .map { rows -> rows.filterValues { it.state == DownloadState.INSTALLED }.keys }
        .distinctUntilChanged()

    /** Each game's latest play here, for "last played". */
    private val lastPlayed = playSessions.lastPlayedByGame().map { rows -> rows.associate { it.romId to it.lastPlayed } }

    private val _orderPanel = MutableStateFlow<Int?>(null)
    /** The "Sort & filter" panel's focused row while it is open (0 the sort, 1 the filter), else null. */
    val orderPanel: StateFlow<Int?> = _orderPanel.asStateFlow()

    /** The focus the last key moved to, and whether a held key's repeat moved it there. */
    private data class KeyStep(val focus: LibraryFocus?, val repeat: Boolean)

    /**
     * The last key's step. A focus counts as a repeat's only while it is the one this step led to:
     * a tap, a reload of the shelf or a new order moving it is not a key's, and shows at once.
     */
    private val keyStep = MutableStateFlow(KeyStep(null, repeat = false))

    /** The bottom screen's next focus, and whether a held key's repeat moved it. */
    private data class FollowedFocus(val focus: FocusedGame.Focus?, val repeat: Boolean)

    /** The game the focus is on in each console, so it comes back there and follows its game as the list changes. */
    private val memory = FocusMemory()

    /**
     * The selected shelf's games, with the shelf they are of. Switching shelves keeps the last
     * shelf's list until the new one's first query returns; the id says which one this is.
     */
    val shelf: StateFlow<ShelfGames> =
        combine(platforms, _focus.map { it.platformIndex }.distinctUntilChanged()) { list, index -> list.getOrNull(index) }
            .map { it?.id }
            .distinctUntilChanged()
            .flatMapLatest { id ->
                when {
                    id == null -> flowOf(emptyList())
                    id == ContinuePlaying.ID -> recent
                    id == Favourites.ID -> favourites
                    id < 0 -> local.map { it.games[id].orEmpty() }
                    // A console's games in the chosen order; the other shelves keep their own.
                    else -> combine(dao.games(id), order, installed, lastPlayed) { list, o, here, played -> o.arrange(list, here, played) }
                }.map { ShelfGames(id, it) }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, ShelfGames(null, emptyList()))

    val games: StateFlow<List<GameEntity>> = shelf.map { it.games }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * The focused game's footer facts: its time played here and the achievements earned (from the
     * list kept the last time it played with them), once the focus rests on it a moment, so a held
     * D-pad doesn't query for every case it passes.
     */
    val footerFacts: StateFlow<FooterFacts?> =
        combine(_focus, games) { focus, list -> list.getOrNull(focus.gameIndex)?.id }
            .distinctUntilChanged()
            .flatMapLatest { id ->
                if (id == null) flowOf<FooterFacts?>(null)
                else kotlinx.coroutines.flow.flow<FooterFacts?> {
                    delay(FOOTER_SETTLE_MS)
                    emitAll(playSessions.totals(id).map<app.genkan.play.PlayTotals, FooterFacts?> { totals -> FooterFacts(id, totals, achievementsOf(id)) })
                }
            }
            .flowOn(kotlinx.coroutines.Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Earned to total from the game's kept achievement list (RetroAchievements.cacheFile), or null without one. */
    private fun achievementsOf(romId: Long): Pair<Int, Int>? {
        if (romId < 0) return null
        val file = app.genkan.cheevos.RetroAchievements.cacheFile(context.filesDir, romId).takeIf { it.isFile } ?: return null
        val list = runCatching { app.genkan.cheevos.RetroAchievements.parse(file.readText()) }.getOrNull() ?: return null
        return list.takeIf { it.isNotEmpty() }?.let { all -> all.count { it.unlocked } to all.size }
    }

    init {
        viewModelScope.launch { sessionTracker.ended.collect(::onPlayEnded) }
        // The focused console's games arrive or change (its first load, a sync, a sort or filter,
        // a download or play finishing): the focus goes to the game it was last on there, or
        // stays near its place when that game has gone.
        viewModelScope.launch {
            shelf.collect { (id, list) ->
                if (id == null || id != platforms.value.getOrNull(_focus.value.platformIndex)?.id) return@collect
                _focus.update { focus ->
                    val index = memory.place(id, list, focus.gameIndex)
                    memory.note(id, list, index)
                    if (index == focus.gameIndex) focus else focus.copy(gameIndex = index)
                }
            }
        }
        // The strip changes under the focus: "Continue playing" appears, a local shelf loads.
        viewModelScope.launch {
            var before = emptyList<PlatformEntity>()
            platforms.collect { after ->
                _focus.update { ContinuePlaying.refocus(it, before, after, moved) }
                before = after
            }
        }
        refreshLocal()
        // A download that finishes says so (its sound and haptic, while the home screen is in front).
        viewModelScope.launch {
            var before = emptyMap<Long, DownloadState>()
            downloadQueue.downloads.collect { rows ->
                val now = rows.mapValues { it.value.state }
                if (now.any { (id, state) -> state == DownloadState.INSTALLED && before[id] == DownloadState.RUNNING }) feedback.play(Cue.DOWNLOAD_DONE)
                before = now
            }
        }
        // The bottom screen shows the focused game while the launcher is in front. A step after a
        // rest shows at once; steps that follow it closely (a held D-pad) wait for the focus to
        // pause: both screens draw on this one main thread, and redrawing the details (their
        // queries, cover and summary) on every step of a held D-pad costs the shelf frames.
        viewModelScope.launch {
            combine(_focus, keyStep, games, platforms) { focus, step, list, shelves ->
                val game = list.getOrNull(focus.gameIndex) ?: list.firstOrNull()
                val shown = game?.let { FocusedGame.Focus(it, ContinuePlaying.consoleOf(it, shelves, shelves.getOrNull(focus.platformIndex)), coverModel(it)) }
                // A held D-pad's repeat never shows at once: its first comes 400 ms after the
                // press, and rebuilding the details then costs the shelf frames as it starts to scroll.
                FollowedFocus(shown, repeat = step.focus == focus && step.repeat)
            }.distinctUntilChanged { a, b -> a.focus == b.focus }
                .restThrottle(DETAILS_FOLLOW_MS, atOnce = { !it.repeat })
                .collect { focusedGame.set(it.focus) }
        }
        // The bottom screen's Play / Download button does what A does on that game.
        viewModelScope.launch {
            focusedGame.playRequests.collect { id -> games.value.firstOrNull { it.id == id }?.let(::primaryAction) }
        }
        viewModelScope.launch {
            // The bottom screen's "Apps" opens the drawer here, on the top screen.
            focusedGame.appsRequested.collect { asked ->
                if (asked) {
                    openDrawer()
                    focusedGame.appsOpened()
                }
            }
        }
        viewModelScope.launch {
            // The bottom screen's "Sort & view" opens the panel here, on the top screen.
            focusedGame.sortViewRequested.collect { asked ->
                if (asked) {
                    closeDrawer()
                    if (_orderPanel.value == null) _orderPanel.value = 0
                    focusedGame.sortViewOpened()
                }
            }
        }
        // A turned box turns back when the focus moves (or the shelf changes).
        viewModelScope.launch {
            _focus.map { it.platformIndex to it.gameIndex }.distinctUntilChanged().collect { _turnedId.value = BoxTurn.onFocusMoved() }
        }
        // The artwork around the focused game: ahead of it while it moves, all the shelf shows
        // once it rests.
        viewModelScope.launch {
            // The Full box setting too: switching it (or the store's first read) warms again.
            combine(_focus.map { it.gameIndex }.distinctUntilChanged(), games, viewSettings.fullBox) { index, list, box -> Triple(list, index, box) }
                .collectLatest { (list, index, box) ->
                    val at = index.coerceIn(0, (list.size - 1).coerceAtLeast(0))
                    // R3 can turn the focused full box to its back at any time, so its back is warmed
                    // too, once the focus rests: not for every game a held direction passes.
                    artworkWarmer.warmAround(list, at, moving = true, fullBox = box)
                    delay(WARM_REST_MS)
                    artworkWarmer.warmAround(list, at, moving = false, fullBox = box, showsBack = box)
                }
        }
        // The whole opened shelf's art, fetched ahead in the background (and checked once a day):
        // started again for each shelf, from where the focus is.
        viewModelScope.launch {
            combine(games, viewSettings.fullBox) { list, box -> list to box }
                .distinctUntilChanged()
                .collectLatest { (list, box) -> if (list.isNotEmpty()) shelfPrefetch.start(list, _focus.value.gameIndex, box) }
        }
    }

    override fun onCleared() {
        shelfPrefetch.stop()
        super.onCleared()
    }

    /** Re-reads GameNative's export and the app list; cheap, so it runs on every resume. */
    fun refreshLocal() {
        viewModelScope.launch { local.value = localShelves.load() }
    }

    val syncStatus: StateFlow<SyncStatus> = librarySync.status

    /** Set by the grid from its measured width, so up/down move by whole rows. */
    var columns: Int = 1

    /** What the card shows: an app's icon, a Steam cover's URL, or a RomM cover ([RomMArt]). */
    fun coverModel(game: GameEntity): Any? = when {
        game.platformSlug == LocalShelves.APPS_SLUG -> localShelves.appIcon(game)
        LocalShelves.isLocal(game) -> game.coverPath
        else -> artModel(game.coverPath)
    }

    /**
     * A RomM asset path (a cover, spine, logo or disc cut-out) as [RomMArt], at the version the
     * daily check has reached for it, or null without one or while signed out.
     */
    fun artModel(path: String?): Any? = session.currentAccount()?.let {
        RomMArt.of(path)?.let { art -> art.copy(version = artLoaders.versions.value[art.key] ?: 0) }
    }

    /** Raised when a file was found replaced on the server: the screens make their art again. */
    val artVersions: StateFlow<Map<String, Int>> = artLoaders.versions

    /**
     * Handles a gamepad key; [repeatCount] is the key event's, so a held D-pad can speed up along
     * the shelf. [fromBack] is Android's Back (a key or gesture), which comes as B but isn't the
     * pad's: it doesn't open the app drawer. Returns false for keys the library doesn't use.
     */
    fun onKey(key: PadKey, repeatCount: Int = 0, fromBack: Boolean = false): Boolean {
        // The activity decides what a key does to the insert animation; nothing else moves under it.
        if (_insert.value != null) return true
        // The "Sort & filter" panel has the pad while it is open, the app drawer likewise.
        _orderPanel.value?.let { row -> return onOrderPanelKey(row, key, repeatCount) }
        if (_drawerOpen.value) return onDrawerKey(key, repeatCount)
        _quickMenu.value?.let { return onQuickMenuKey(it, key, repeatCount) }
        _quickSettings.value?.let { return onQuickSettingsKey(it, key, repeatCount) }
        // R3 (the right stick's click) opens the quick settings.
        if (key == PadKey.R3) {
            if (repeatCount == 0) openQuickSettings()
            return true
        }
        // L3 (the left stick's click) opens the quick menu.
        if (key == PadKey.L3) {
            if (repeatCount == 0) openQuickMenu()
            return true
        }
        // The pad's B, which has nothing to go back to here, opens the app drawer.
        if (AppDrawer.opens(key, repeatCount, fromBack)) {
            openDrawer()
            return true
        }
        // Y: the focused game's details on one screen (sync is in the quick menu there); a sync otherwise.
        if (key == PadKey.Y) {
            if (!detailsOnPage.value) sync()
            else if (repeatCount == 0 && games.value.getOrNull(_focus.value.gameIndex) != null) {
                feedback.play(Cue.OPEN)
                _events.tryEmit(LibraryEvent.OpenDetails)
            }
            return true
        }
        if (key == PadKey.SELECT) {
            // Select closes a lingering emulator when one is offered; otherwise it opens "Sort & view".
            if (lingering != null) {
                closeLingering()
            } else if (repeatCount == 0) {
                feedback.play(Cue.OPEN)
                _orderPanel.value = 0
            }
            return true
        }
        if (key == PadKey.L2 || key == PadKey.R2) {
            jumpSection(forward = key == PadKey.R2)
            return true
        }
        val focusedGame = games.value.getOrNull(_focus.value.gameIndex)
        if (focusedGame != null && key == PadKey.A) {
            primaryAction(focusedGame); return true
        }
        if (key == PadKey.X) {
            // Only on a RomM game; the hints don't offer it on an app or PC game.
            val game = focusedGame?.takeIf(Favourites::canMark) ?: return false
            if (repeatCount == 0) toggleFavourite(game)
            return true
        }
        val before = _focus.value
        val next = LibraryNavigator.onKey(before, key, platforms.value.size, games.value.size, columns, view.value, repeatCount)
            ?: return false
        feedback.play(
            when {
                next == before -> Cue.END
                next.platformIndex != before.platformIndex -> Cue.CONSOLE
                else -> Cue.MOVE
            },
        )
        moveTo(next, repeat = repeatCount > 0)
        return true
    }

    /**
     * The focus to [next], by a key ([repeat] when a held key's repeat moved it) or a tap. Within
     * a console the game is remembered there; a new console's game is placed once its games are
     * in (the shelf's collector).
     */
    private fun moveTo(next: LibraryFocus, repeat: Boolean = false) {
        moved = true
        // Said with the focus it led to, so the details can tell a held D-pad's repeat from a press.
        keyStep.value = KeyStep(next, repeat = repeat)
        _focus.value = next
        val id = platforms.value.getOrNull(next.platformIndex)?.id ?: return
        if (shelf.value.platformId == id) memory.note(id, shelf.value.games, next.gameIndex)
    }

    private val uiSoundsOn = viewSettings.uiSounds.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val hapticsOn = viewSettings.haptics.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _quickSettings = MutableStateFlow<QuickSettingsState?>(null)
    /** The quick settings (R3) while open, else null. */
    val quickSettings: StateFlow<QuickSettingsState?> = _quickSettings.asStateFlow()

    /** The system brightness, when Genkan may change it ("Modify system settings"); else null. */
    private fun systemBrightness(): Int? = runCatching {
        if (!android.provider.Settings.System.canWrite(context)) null
        else android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull()

    fun openQuickSettings() {
        feedback.play(Cue.OPEN)
        _quickSettings.value = QuickSettingsState(brightness = systemBrightness(), uiSounds = uiSoundsOn.value, haptics = hapticsOn.value)
    }

    fun closeQuickSettings() {
        _quickSettings.value = null
    }

    /** Back from Android's permission page (or anywhere): the brightness row reads again. */
    fun refreshQuickSettings() {
        _quickSettings.update { it?.copy(brightness = systemBrightness()) }
    }

    /** The quick settings have the pad while open: up and down pick, left and right set the brightness, A changes, B or R3 close. */
    private fun onQuickSettingsKey(state: QuickSettingsState, key: PadKey, repeatCount: Int): Boolean {
        val fresh = repeatCount == 0
        val row = QuickSettings.Row.entries[state.row]
        when (key) {
            PadKey.UP, PadKey.DOWN -> {
                val to = Wrap.step(state.row, QuickSettings.Row.entries.size, if (key == PadKey.UP) -1 else 1, repeatCount)
                feedback.play(if (to == state.row) Cue.END else Cue.MOVE)
                _quickSettings.value = state.copy(row = to)
            }
            PadKey.LEFT, PadKey.RIGHT -> if (row == QuickSettings.Row.BRIGHTNESS) stepBrightness(if (key == PadKey.LEFT) -1 else 1)
            PadKey.A -> if (fresh) chooseQuickSetting(state.row)
            PadKey.B, PadKey.R3 -> if (fresh) {
                feedback.play(Cue.CLOSE)
                closeQuickSettings()
            }
            else -> Unit
        }
        return true
    }

    /** The brightness a step up or down (QuickSettings.step), written to the system's. */
    fun stepBrightness(direction: Int) {
        val state = _quickSettings.value ?: return
        val now = state.brightness ?: run {
            _events.tryEmit(LibraryEvent.NeedWriteSettings)
            return
        }
        val to = QuickSettings.step(now, direction)
        feedback.play(if (to == now) Cue.END else Cue.MOVE)
        val written = runCatching {
            android.provider.Settings.System.putInt(context.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, to)
        }.getOrDefault(false)
        if (written) _quickSettings.value = state.copy(brightness = to)
    }

    /** The quick settings' [row] chosen (A, or a tap). */
    fun chooseQuickSetting(row: Int) {
        val state = _quickSettings.value ?: return
        _quickSettings.value = state.copy(row = row)
        when (QuickSettings.Row.entries.getOrNull(row)) {
            QuickSettings.Row.BRIGHTNESS -> if (state.brightness == null) _events.tryEmit(LibraryEvent.NeedWriteSettings)
            QuickSettings.Row.UI_SOUNDS -> {
                val on = !state.uiSounds
                _quickSettings.value = state.copy(row = row, uiSounds = on)
                viewModelScope.launch {
                    viewSettings.setUiSounds(on)
                    // Heard (and felt) once it's on.
                    feedback.play(Cue.SELECT)
                }
            }
            QuickSettings.Row.HAPTICS -> {
                val on = !state.haptics
                _quickSettings.value = state.copy(row = row, haptics = on)
                viewModelScope.launch {
                    viewSettings.setHaptics(on)
                    feedback.play(Cue.SELECT)
                }
            }
            QuickSettings.Row.AYN -> {
                feedback.play(Cue.SELECT)
                closeQuickSettings()
                _events.tryEmit(LibraryEvent.OpenSystemQuickSettings)
            }
            QuickSettings.Row.ANDROID -> {
                feedback.play(Cue.SELECT)
                closeQuickSettings()
                _events.tryEmit(LibraryEvent.OpenAndroidSettings)
            }
            null -> Unit
        }
    }

    /** The games played longest here, for the quick menu's "Most played". */
    private val mostPlayed: StateFlow<List<app.genkan.play.PlayedGame>> =
        playSessions.mostPlayed(QuickMenu.MOST_PLAYED_COUNT).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _quickMenu = MutableStateFlow<QuickMenuState?>(null)
    /** The quick menu (L3) while it's open, else null. */
    val quickMenu: StateFlow<QuickMenuState?> = _quickMenu.asStateFlow()

    private fun installedIds(): Set<Long> = downloads.value.filterValues { it.state == DownloadState.INSTALLED }.keys

    /** Opens the quick menu with what it can offer now (QuickMenu.items). */
    fun openQuickMenu() {
        val list = games.value
        val here = installedIds()
        val focused = list.getOrNull(_focus.value.gameIndex)
        val ids = platforms.value.map { it.id }
        val items = QuickMenu.items(
            games = list.size,
            installed = list.count { it.id in here },
            hasRecent = ContinuePlaying.ID in ids,
            hasFavourites = Favourites.ID in ids,
            hasPlayed = mostPlayed.value.isNotEmpty(),
            focusedInstalled = focused?.id in here,
            sync = detailsOnPage.value,
            lines = linesOffered.value && focused != null,
        )
        if (items.isEmpty()) return
        feedback.play(Cue.OPEN)
        _quickMenu.value = QuickMenuState(items)
    }

    fun closeQuickMenu() {
        _quickMenu.value = null
    }

    /** The quick menu has the pad while open: up and down pick (wrapping), A chooses, B steps back or closes, L3 closes. */
    private fun onQuickMenuKey(menu: QuickMenuState, key: PadKey, repeatCount: Int): Boolean {
        val fresh = repeatCount == 0
        val size = if (menu.page == QuickMenu.Page.MAIN) menu.items.size else menu.mostPlayed.size
        when (key) {
            PadKey.UP, PadKey.DOWN -> {
                val to = Wrap.step(menu.row, size, if (key == PadKey.UP) -1 else 1, repeatCount)
                feedback.play(if (to == menu.row) Cue.END else Cue.MOVE)
                _quickMenu.value = menu.copy(row = to, deleteArmed = false)
            }
            PadKey.A -> if (fresh) chooseQuickMenu(menu.row)
            PadKey.B -> if (fresh) {
                feedback.play(if (menu.page == QuickMenu.Page.MAIN) Cue.CLOSE else Cue.BACK)
                _quickMenu.value = if (menu.page == QuickMenu.Page.MAIN) null else menu.copy(page = QuickMenu.Page.MAIN, row = menu.items.indexOf(QuickMenu.Item.MOST_PLAYED).coerceAtLeast(0))
            }
            PadKey.L3 -> if (fresh) {
                feedback.play(Cue.CLOSE)
                closeQuickMenu()
            }
            else -> Unit
        }
        return true
    }

    /** The quick menu's [row] chosen (A, or a tap). */
    fun chooseQuickMenu(row: Int) {
        val menu = _quickMenu.value ?: return
        if (menu.page == QuickMenu.Page.MOST_PLAYED) {
            menu.mostPlayed.getOrNull(row)?.first?.let { game ->
                feedback.play(Cue.SELECT)
                closeQuickMenu()
                goToGame(game)
            }
            return
        }
        val focus = _focus.value
        when (menu.items.getOrNull(row)) {
            QuickMenu.Item.RANDOM, QuickMenu.Item.RANDOM_HERE -> {
                val onlyHere = menu.items[row] == QuickMenu.Item.RANDOM_HERE
                val to = QuickMenu.roll(games.value, focus.gameIndex, if (onlyHere) installedIds() else null)
                feedback.play(if (to == null) Cue.ERROR else Cue.SELECT)
                closeQuickMenu()
                to?.let { moveTo(focus.copy(gameIndex = it)) }
            }
            QuickMenu.Item.RECENT, QuickMenu.Item.FAVOURITES -> {
                val id = if (menu.items[row] == QuickMenu.Item.RECENT) ContinuePlaying.ID else Favourites.ID
                feedback.play(Cue.CONSOLE)
                closeQuickMenu()
                platforms.value.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { moveTo(LibraryFocus(platformIndex = it)) }
            }
            QuickMenu.Item.MOST_PLAYED -> {
                feedback.play(Cue.OPEN)
                _quickMenu.value = menu.copy(
                    page = QuickMenu.Page.MOST_PLAYED,
                    row = 0,
                    mostPlayed = mostPlayed.value.map { it.game to it.playedMs },
                )
            }
            QuickMenu.Item.DELETE -> {
                val game = games.value.getOrNull(focus.gameIndex) ?: return
                if (menu.deleteArmed) {
                    feedback.play(Cue.SELECT)
                    closeQuickMenu()
                    val stayed = downloadQueue.delete(game.id)
                    show("Deleted ${game.name}")
                    viewModelScope.launch { if (runCatching { stayed.await() }.getOrDefault(false)) show(GameDetailsFormat.deletedButState(game.name)) }
                } else {
                    feedback.play(Cue.ERROR)
                    _quickMenu.value = menu.copy(deleteArmed = true)
                }
            }
            QuickMenu.Item.SYNC -> {
                feedback.play(Cue.SELECT)
                closeQuickMenu()
                sync()
            }
            QuickMenu.Item.LINES -> {
                val game = games.value.getOrNull(_focus.value.gameIndex)
                closeQuickMenu()
                if (game != null && linesOffered.value) {
                    feedback.play(Cue.SELECT)
                    _events.tryEmit(LibraryEvent.OpenLines(game))
                }
            }
            null -> Unit
        }
    }

    /** To [game] on its own console (the quick menu's "Most played"): the console, then the game once its list is in. */
    private fun goToGame(game: GameEntity) {
        val index = platforms.value.indexOfFirst { it.id == game.platformId }.takeIf { it >= 0 } ?: return
        memory.remember(game.platformId, game.id)
        if (index == _focus.value.platformIndex) {
            games.value.indexOfFirst { it.id == game.id }.takeIf { it >= 0 }?.let { moveTo(_focus.value.copy(gameIndex = it)) }
        } else {
            moveTo(LibraryFocus(platformIndex = index))
        }
    }

    private val _section = MutableStateFlow<String?>(null)
    /** The section a jump just landed in (L2, R2), shown a moment over the shelf; null otherwise. */
    val section: StateFlow<String?> = _section.asStateFlow()
    private var sectionJob: Job? = null

    /** L2 and R2: to the start of this section (or the one before) or of the next (Sections). */
    private fun jumpSection(forward: Boolean) {
        val list = games.value
        if (list.isEmpty()) return
        val before = _focus.value
        val to = Sections.jump(list.map { it.sortTitle }, before.gameIndex, forward)
        feedback.play(if (to == before.gameIndex) Cue.END else Cue.CONSOLE)
        if (to != before.gameIndex) moveTo(before.copy(gameIndex = to))
        _section.value = Sections.of(list[to].sortTitle)
        sectionJob?.cancel()
        sectionJob = viewModelScope.launch {
            delay(SECTION_SHOWN_MS)
            _section.value = null
        }
    }

    /**
     * The right stick pushed left or right (StickTurn): the focused game's full box turns round,
     * to its back and again.
     */
    fun turnBox() {
        // Not under a panel, the drawer or the insert animation, where the box isn't what's in hand.
        if (_orderPanel.value != null || _drawerOpen.value || _insert.value != null || view.value != LibraryView.SHELF) return
        val game = games.value.getOrNull(_focus.value.gameIndex)
        _turnedId.value = BoxTurn.onR3(_turnedId.value, game, fullBox.value)
    }

    /** A tap on a console: it becomes the focused one, on the game it was last on. */
    fun selectPlatform(index: Int) {
        if (index == _focus.value.platformIndex) return
        moveTo(LibraryFocus(platformIndex = index, gameIndex = 0))
    }

    /** A tap on a game focuses it; a tap on the focused game acts like A. */
    fun selectGame(index: Int) {
        val wasFocused = _focus.value.gameIndex == index
        moveTo(_focus.value.copy(gameIndex = index))
        if (wasFocused) games.value.getOrNull(index)?.let(::primaryAction)
    }

    private fun primaryAction(game: GameEntity) {
        if (LocalShelves.isLocal(game)) {
            // PC games read their text through the hook kit on D:; refresh it while the game loads.
            if (game.platformSlug == LocalShelves.PC_SLUG && hasStorageAccess()) viewModelScope.launch { hookKit.install() }
            if (localShelves.launch(game)) {
                feedback.play(Cue.SELECT)
                // A PC game's play is timed like an emulator's, under its local id, for "Continue playing".
                // A device round's (TestMode) is recorded nowhere.
                val test = testMode.active()
                if (game.platformSlug == LocalShelves.PC_SLUG) viewModelScope.launch { sessionTracker.begin(game.id, GameNative.PACKAGE, test) }
                nowPlaying.started(game.id, game.name, game.platformSlug, test)
                show("Opening ${game.name}…")
            } else {
                feedback.play(Cue.ERROR)
                show("Couldn't open ${game.name}")
            }
            return
        }
        when (downloads.value[game.id]?.state) {
            DownloadState.QUEUED, DownloadState.RUNNING -> {
                feedback.play(Cue.BACK)
                downloadQueue.cancel(game.id); show("Download cancelled")
            }
            DownloadState.INSTALLED -> {
                feedback.play(Cue.SELECT)
                launch(game)
            }
            null, DownloadState.FAILED -> {
                if (!hasStorageAccess()) {
                    feedback.play(Cue.ERROR)
                    _events.tryEmit(LibraryEvent.NeedStorageAccess)
                    show("Allow \"All files access\" for Genkan, then press A again")
                    return
                }
                _events.tryEmit(LibraryEvent.NeedNotifications)
                feedback.play(Cue.DOWNLOAD_START)
                downloadQueue.enqueue(game)
            }
        }
    }

    /** Name of the emulator A would start for [platformSlug], or null when none is installed. */
    fun emulatorFor(platformSlug: String): String? = gameLauncher.installedEmulatorFor(platformSlug)?.first?.displayName

    /**
     * Starts an installed [game]. The one path for A and the bottom screen's Play button.
     *
     * The insert animation plays while the game gets ready (its save pulled from RomM, the emulator
     * chosen, firmware fetched), and the game starts as [InsertTimeline] says: when both are done
     * for the built-in player, and a little before the animation ends for an emulator app, so its
     * window lands as the animation finishes. The bottom screen goes to the reader as it begins.
     */
    private fun launch(game: GameEntity) {
        val download = downloads.value[game.id] ?: return
        if (launchJob?.isActive == true) return
        launchJob = viewModelScope.launch {
            val animationMs = InsertTimeline.animationMs(viewSettings.insertAnimation.first(), ValueAnimator.getDurationScale())
            launchStartedAt = SystemClock.elapsedRealtime()
            skippedAt.value = null
            focusedGame.setLaunching(game.id)
            if (animationMs > 0) {
                _insert.value = InsertState(
                    gameId = game.id,
                    title = game.name,
                    kind = MediaKind.forSlug(game.platformSlug),
                    spec = GameCase.specFor(game.platformSlug),
                    physical = artModel(game.physicalPath),
                    logo = artModel(game.logoPath),
                    durationMs = animationMs,
                )
            }
            var launched = false
            try {
                show("Checking ${game.name}'s save…")
                // What the save folders hold before the play: noted whether RomM answers or not.
                runCatching { withTimeoutOrNull(SNAPSHOT_TIMEOUT_MS) { saveSync.beforeLaunch(game.id, game.platformSlug) } }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                // Pull a newer save from RomM first; a slow or absent server never holds the game up.
                withTimeoutOrNull(SAVE_SYNC_TIMEOUT_MS) {
                    saveSync.sync(game.id, atStart = true)
                    if (game.platformSlug == "psp") ppssppText.beforeLaunch()
                    if (game.platformSlug == "3ds") azaharText.beforeLaunch()
                }
                // Its player reads the save from here on: an answer RomM gives late waits for the play's end.
                saveSync.gameStarting(game.id)
                // The save it starts with, against the one it was left with: Continue asks first when it's a newer one.
                // It keeps its own time limit: no answer is "the same save", and a slow copy mustn't end as that.
                val newerSave = saveSync.newerThanResume(game.id, game.platformSlug)
                val result = when (val plan = gameLauncher.prepare(game, download, newerSave)) {
                    is LaunchPlan.Unavailable -> plan.result
                    is LaunchPlan.Ready -> {
                        val readyAt = sinceLaunch()
                        val timeline = InsertTimeline.forLaunch(animationMs, plan.builtIn)
                        waitUntil { timeline.launchAt(readyAt, skippedAt.value) }
                        plan.start().also { result ->
                            if (result is LaunchResult.Launched) {
                                waitUntil { timeline.cutAt(readyAt, skippedAt.value) }
                                // The last frame (a disc still spinning) stays up until the game's
                                // window has the screen, so the shelf never shows in between.
                                if (_insert.value != null) {
                                    withTimeoutOrNull(OVERLAY_HOLD_MS) { launcherPresence.inFront.first { !it } }
                                }
                            }
                        }
                    }
                }
                when (result) {
                    is LaunchResult.Launched -> {
                        launched = true
                        // A device round's (TestMode) is recorded nowhere.
                        val test = testMode.active()
                        sessionTracker.begin(game.id, result.emulator.packageName, test)
                        nowPlaying.started(game.id, game.name, game.platformSlug, test)
                        show("Starting ${game.name} in ${result.emulator.displayName}…" + (result.note?.let { " ($it)" } ?: ""))
                    }
                    is LaunchResult.NoEmulator -> show(
                        if (result.suggestions.isEmpty()) "Genkan can't launch this platform yet"
                        else "Install ${result.suggestions.map { it.displayName.substringBefore(" (") }.distinct().joinToString(" or ")} to play this"
                    )
                    is LaunchResult.Failed -> show(result.message)
                }
            } finally {
                _insert.value = null
                if (!launched) focusedGame.setLaunching(null)
                saveSync.gameStarted(game.id)
            }
            // Nothing started: A works again straight away.
            if (!launched) {
                saveSync.notPlayed(game.id)
                return@launch
            }
            // The bottom screen stays on the reader until the game has the top screen; then the
            // usual rule (details only while the launcher is in front) takes over.
            withTimeoutOrNull(LAUNCHING_HOLD_MS) { launcherPresence.inFront.first { !it } }
            focusedGame.setLaunching(null)
        }
    }

    private fun sinceLaunch(): Long = SystemClock.elapsedRealtime() - launchStartedAt

    /** Suspends until [due] (ms since the launch began); a skip can bring it earlier, so it is re-read. */
    private suspend fun waitUntil(due: () -> Long) {
        while (true) {
            val wait = due() - sinceLaunch()
            if (wait <= 0) return
            val seen = skippedAt.value
            withTimeoutOrNull(wait) { skippedAt.first { it != seen } }
        }
    }

    /**
     * Up and down pick a row (wrapping on a fresh press, stopping at the ends when held); left,
     * right and A change it once per press, so a held button doesn't race through the sorts (on
     * the View row, any of them switches shelf and grid); B or Select closes; every other key waits.
     */
    private fun onOrderPanelKey(row: Int, key: PadKey, repeatCount: Int): Boolean {
        val fresh = repeatCount == 0
        when (key) {
            PadKey.UP, PadKey.DOWN -> {
                val to = Wrap.step(row, OrderPanel.ROWS, if (key == PadKey.UP) -1 else 1, repeatCount)
                feedback.play(if (to == row) Cue.END else Cue.MOVE)
                _orderPanel.value = to
            }
            PadKey.LEFT -> if (fresh) { feedback.play(Cue.SELECT); changeOrderRow(row, -1) }
            PadKey.RIGHT, PadKey.A -> if (fresh) { feedback.play(Cue.SELECT); changeOrderRow(row, 1) }
            PadKey.B, PadKey.SELECT -> if (fresh) { feedback.play(Cue.CLOSE); closeOrderPanel() }
            else -> Unit
        }
        return true
    }

    /** A change on the "Sort & view" panel's [row]: the sort or the filter, or on [OrderPanel.VIEW] the view. */
    fun changeOrderRow(row: Int, step: Int) {
        if (row == OrderPanel.VIEW) toggleView() else setOrder(OrderPanel.change(order.value, row, step))
    }

    /** Opens or closes the "Sort & view" panel (Select, or a tap on its Close). */
    fun toggleOrderPanel() {
        if (_orderPanel.value == null) _orderPanel.value = 0 else closeOrderPanel()
    }

    private fun closeOrderPanel() {
        _orderPanel.value = null
    }

    /** A new sort or filter: the shelf rearranges, and the focus follows its game (FocusMemory). */
    fun setOrder(next: LibraryOrder) {
        viewModelScope.launch { viewSettings.setOrder(next) }
    }

    /** Marks [game] as a favourite, or unmarks it. */
    private fun toggleFavourite(game: GameEntity) {
        viewModelScope.launch {
            val marked = favouriteDao.toggle(game.id, System.currentTimeMillis())
            feedback.play(if (marked) Cue.FAVOURITE_ON else Cue.FAVOURITE_OFF)
            show(if (marked) "Added ${game.name} to favourites" else "Removed ${game.name} from favourites")
        }
    }

    /**
     * An emulator that draws on both screens (Azahar) keeps its bottom-screen window after Home,
     * over the companion, until its process ends. Genkan can't close another app's window, and
     * ending the process on its own could lose unsaved play, so it asks.
     */
    private var lingering: EmulatorDef? = null

    private fun onPlayEnded(ended: SessionTracker.Ended) {
        val emulator = EmulatorCatalog.emulators.firstOrNull { it.packageName == ended.emulatorPackage } ?: return
        if (!emulator.drawsBothScreens) return
        lingering = emulator
        noticeJob?.cancel()
        _notice.value = "Select: close ${emulator.displayName} (it still has the bottom screen)"
    }

    /** A short notice under the title, from the activity. */
    fun showNotice(message: String) = show(message)

    private fun closeLingering() {
        val emulator = lingering ?: return
        lingering = null
        // Only a process in the background can be ended this way; a running game is never touched.
        context.getSystemService(ActivityManager::class.java).killBackgroundProcesses(emulator.packageName)
        show("Closed ${emulator.displayName}")
    }

    /** [message] in the library's line, from elsewhere (the Reading page's end). */
    fun note(message: String) = show(message)

    private fun show(message: String) {
        lingering = null
        noticeJob?.cancel()
        _notice.value = message
        noticeJob = viewModelScope.launch {
            delay(NOTICE_MS)
            _notice.value = null
        }
    }

    private companion object {
        /** How long a jump's section stays on screen. */
        const val SECTION_SHOWN_MS = 700L
        /** How long the focus rests on a game before its footer facts are looked up. */
        const val FOOTER_SETTLE_MS = 150L
        const val NOTICE_MS = 4_000L
        /** How long the focus rests before the artwork warmer stops looking ahead. */
        const val WARM_REST_MS = 250L
        const val SAVE_SYNC_TIMEOUT_MS = 15_000L
        const val SNAPSHOT_TIMEOUT_MS = 5_000L
        /** The longest the bottom screen waits on the reader for a started game to take the top screen. */
        const val LAUNCHING_HOLD_MS = 5_000L
        /** The longest the animation's last frame waits for a started game's window. */
        const val OVERLAY_HOLD_MS = 3_000L
    }

    fun sync() {
        refreshLocal()
        viewModelScope.launch { librarySync.sync() }
    }
}

/** A shelf's games ([games]) and the shelf they are of ([platformId]; null before there is one). */
data class ShelfGames(val platformId: Long?, val games: List<GameEntity>)

/** The focused game's footer facts ([LibraryViewModel.footerFacts]): its play totals here, and its achievements earned to total. */
data class FooterFacts(val gameId: Long, val totals: app.genkan.play.PlayTotals?, val achievements: Pair<Int, Int>?)
