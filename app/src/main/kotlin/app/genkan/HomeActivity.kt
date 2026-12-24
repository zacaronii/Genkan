package app.genkan

import android.hardware.display.DisplayManager
import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Environment
import app.genkan.ui.FullBoxShelf
import app.genkan.ui.HomeOffer
import app.genkan.ui.HomeOfferScreen
import app.genkan.ui.LibraryEvent
import android.app.role.RoleManager
import android.content.Intent
import android.os.Bundle
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import app.genkan.home.LauncherPresence
import app.genkan.home.DualScreenState
import app.genkan.download.DownloadQueue
import android.view.Display
import app.genkan.hardware.FocusDirectorActivity
import app.genkan.home.HomeAppComponent
import app.genkan.home.SecondaryHomeComponent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.genkan.input.HomeKeys
import app.genkan.input.PadKey
import app.genkan.input.StickTurn
import app.genkan.library.CoverShapes
import app.genkan.library.InsertKey
import app.genkan.ui.AnkiSettingsScreen
import app.genkan.ui.AnkiSettingsViewModel
import app.genkan.ui.AppViewModel
import app.genkan.ui.ReadingLogScreen
import app.genkan.ui.ReadingLogViewModel
import app.genkan.memory.SampleInbox
import app.genkan.ui.YomikataSettingsScreen
import app.genkan.ui.AnkiServerScreen
import app.genkan.ui.YomikataServersScreen
import app.genkan.ui.YomikataSettingsViewModel
import app.genkan.ui.WordsSettingsScreen
import app.genkan.ui.WordsSettingsViewModel
import app.genkan.ui.DictionariesScreen
import app.genkan.ui.DictionariesViewModel
import app.genkan.ui.LibraryScreen
import app.genkan.ui.LibraryViewModel
import app.genkan.ui.LoginScreen
import app.genkan.ui.LoginViewModel
import app.genkan.ui.Screen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import app.genkan.ui.GenkanTheme
import app.genkan.ui.SetupAction
import app.genkan.ui.SetupScreen
import app.genkan.ui.BottomBack
import app.genkan.ui.ConsoleScreen
import app.genkan.ui.HeadphonesScreen
import app.genkan.ui.NoticeScreen
import app.genkan.ui.TuningStepsScreen
import app.genkan.ui.TuningStepsViewModel
import app.genkan.ui.ConsoleViewModel
import app.genkan.ui.SetupViewModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

private const val TAG = "HomeActivity"
private const val REFOCUS_DELAY_MS = 600L

/** Screens that are forms, driven by Compose focus rather than a ViewModel. */
private val FORMS = setOf(Screen.LOGIN, Screen.ANKI, Screen.READING_LOG, Screen.RETROACHIEVEMENTS, Screen.YOMIKATA, Screen.YOMIKATA_SERVERS, Screen.ANKI_SERVER, Screen.WORDS, Screen.CONSOLE, Screen.HEADPHONES, Screen.NOTICE, Screen.TUNING_STEPS, Screen.DETAILS)

/** Top screen (display 0): the launcher. In Phase 0 it only hosts the setup screen. */
@AndroidEntryPoint
class HomeActivity : ComponentActivity() {

    @Inject lateinit var dualScreen: DualScreenState
    @Inject lateinit var launcher: LauncherPresence
    @Inject lateinit var sampleInbox: SampleInbox
    @Inject lateinit var downloadQueue: DownloadQueue
    @Inject lateinit var feedback: app.genkan.feedback.UiFeedback
    @Inject lateinit var readingKeeper: app.genkan.play.ReadingKeeper
    @Inject lateinit var nowPlaying: app.genkan.reader.NowPlaying
    @Inject lateinit var testMode: app.genkan.play.TestMode

    private val viewModel: SetupViewModel by viewModels()
    private val appViewModel: AppViewModel by viewModels()
    private val libraryViewModel: LibraryViewModel by viewModels()
    private val loginViewModel: LoginViewModel by viewModels()
    private val dictionariesViewModel: DictionariesViewModel by viewModels()
    private val ankiSettingsViewModel: AnkiSettingsViewModel by viewModels()
    private val readingLogViewModel: ReadingLogViewModel by viewModels()
    private val retroAchievementsViewModel: app.genkan.ui.RetroAchievementsViewModel by viewModels()
    private val yomikataSettingsViewModel: YomikataSettingsViewModel by viewModels()
    private val wordsSettingsViewModel: WordsSettingsViewModel by viewModels()
    private val consoleViewModel: ConsoleViewModel by viewModels()
    private val tuningStepsViewModel: TuningStepsViewModel by viewModels()
    private val headphonesViewModel: app.genkan.ui.HeadphonesViewModel by viewModels()
    /** The focused game's details, as a page on a device with one screen (Y in the library). */
    private val gameDetailsViewModel: app.genkan.ui.GameDetailsViewModel by viewModels()

    /** The reader on the Reading page, beside a game in an emulator app (a single screen's); made only there. */
    private val readerViewModel: app.genkan.ui.ReaderViewModel by viewModels()
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        readerViewModel.onAudioPermission(granted)
    }
    private val readingHeadphones: app.genkan.ui.HeadphonesViewModel by viewModels()

    private val roleRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        Log.d(TAG, "ROLE_HOME request returned ${it.resultCode}")
        dualScreen.refresh()
        startCompanionIfMissing()
        libraryViewModel.refreshLocal()
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private var askedForNotifications = false
    /** The Back now held down went to the bottom screen, so its release does too. */
    private var backToBottom = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        libraryViewModel.hasStorageAccess = { Environment.isExternalStorageManager() }
        // The Full box setting drives the shelf's.
        lifecycleScope.launch { viewModel.librarySettings.fullBox.collect { FullBoxShelf.on.value = it } }
        // The platforms' cover shapes the shelf spaces its cases by: loaded once, kept as they change.
        lifecycleScope.launch {
            val stored = viewModel.librarySettings.coverShapes.first()
            CoverShapes.learned.update { stored + it }
            CoverShapes.learned.collect { if (it != stored) viewModel.librarySettings.setCoverShapes(it) }
        }
        lifecycleScope.launch {
            libraryViewModel.events.collect { event ->
                when (event) {
                    LibraryEvent.NeedStorageAccess -> startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:$packageName".toUri())
                    )
                    LibraryEvent.NeedWriteSettings -> startActivity(
                        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, "package:$packageName".toUri())
                    )
                    LibraryEvent.OpenSystemQuickSettings -> openSystemQuickSettings()
                    LibraryEvent.OpenAndroidSettings -> openAndroidSettings()
                    LibraryEvent.OpenDetails -> appViewModel.openDetails()
                    is LibraryEvent.OpenLines -> openLines(event.game)
                    LibraryEvent.NeedNotifications -> if (!askedForNotifications &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        askedForNotifications = true
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }
        // Drawn to the edges; EdgeFrame keeps the content clear of the bars.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            GenkanTheme { app.genkan.ui.EdgeFrame {
                val screen by appViewModel.screen.collectAsStateWithLifecycle()
                when (screen) {
                    Screen.LOADING -> Unit
                    Screen.LOGIN -> LoginScreen(loginViewModel)
                    Screen.HOME_OFFER -> {
                        val status by dualScreen.status.collectAsStateWithLifecycle()
                        val row by appViewModel.homeOfferRow.collectAsStateWithLifecycle()
                        HomeOfferScreen(secondScreen = status.secondaryDisplayId != null, row = row, onAnswer = ::answerHomeOffer)
                    }
                    Screen.LIBRARY -> LibraryScreen(libraryViewModel)
                    Screen.SETTINGS -> SetupScreen(viewModel, onAction = ::run)
                    Screen.DICTIONARIES -> DictionariesScreen(dictionariesViewModel)
                    Screen.ANKI -> AnkiSettingsScreen(ankiSettingsViewModel)
                    Screen.READING_LOG -> ReadingLogScreen(readingLogViewModel)
                    Screen.RETROACHIEVEMENTS -> app.genkan.ui.RetroAchievementsScreen(retroAchievementsViewModel)
                    Screen.YOMIKATA -> YomikataSettingsScreen(yomikataSettingsViewModel)
                    Screen.YOMIKATA_SERVERS -> YomikataServersScreen(yomikataSettingsViewModel)
                    Screen.ANKI_SERVER -> AnkiServerScreen(ankiSettingsViewModel)
                    Screen.WORDS -> WordsSettingsScreen(wordsSettingsViewModel)
                    Screen.CONSOLE -> {
                        val state by viewModel.state.collectAsStateWithLifecycle()
                        ConsoleScreen(consoleViewModel, state, onAction = ::run)
                    }
                    Screen.HEADPHONES -> HeadphonesScreen(headphonesViewModel)
                    Screen.NOTICE -> NoticeScreen()
                    Screen.TUNING_STEPS -> TuningStepsScreen(tuningStepsViewModel)
                    // The library's own ways from the details (Sort & view, Apps, the backlog)
                    // are the bottom screen's; here B goes back to the library for them.
                    Screen.DETAILS -> {
                        val onPage by libraryViewModel.detailsOnPage.collectAsStateWithLifecycle()
                        // A second screen came (or came back): the details are its again.
                        LaunchedEffect(onPage) { if (!onPage) appViewModel.closeDetails() }
                        app.genkan.ui.GameDetailsScreen(
                            gameDetailsViewModel,
                            onShowReader = { gameDetailsViewModel.details.value?.focus?.game?.let(::openLines) },
                            chips = false,
                            padFocus = true,
                            lines = libraryViewModel.linesOffered.collectAsStateWithLifecycle().value,
                        )
                    }
                    // Back in Genkan from a game in an emulator app, its play kept going: its reading.
                    Screen.READING -> {
                        val reading by appViewModel.reading.collectAsStateWithLifecycle()
                        val status by dualScreen.status.collectAsStateWithLifecycle()
                        // A second screen came: the reader is the bottom screen's, and the play ends as there.
                        LaunchedEffect(status.secondScreenPresent) {
                            if (readingKeeper.onScreens(oneScreen = !status.secondScreenPresent)) reclaimFocusAfterGame()
                        }
                        reading?.let { app.genkan.ui.ReadingPage(it) { ReaderLayers() } }
                    }
                    // A game's lines from the library (one screen): the reader on a page, B back.
                    Screen.LINES -> {
                        val title by appViewModel.lines.collectAsStateWithLifecycle()
                        title?.let { app.genkan.ui.ReaderPage(app.genkan.ui.LinesPlace.header(it), app.genkan.ui.LinesPlace.hints) { ReaderLayers() } }
                    }
                }
            } }
        }
        holdFocusInTouchMode()
    }

    /**
     * When a touch is followed by a D-pad press, ViewRootImpl leaves touch mode by moving focus to
     * a focusable view and swallows that press before dispatchKeyEvent sees it. Keeping the root
     * Compose view focused in touch mode leaves nothing to move, so the first press after a tap
     * reaches the ViewModel like any other.
     */
    private fun holdFocusInTouchMode() {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) ?: return
        root.isFocusableInTouchMode = true
        // A focused view with no focus style of its own gets Android's default highlight, a grey
        // veil over the whole screen once the pad is used.
        root.defaultFocusHighlightEnabled = false
        root.requestFocus()
    }

    /**
     * The bottom panel counts as a screen only once it's on, and right after the Thor wakes it
     * can still read off as Home resumes: the companion is started when it turns on.
     */
    private val displayWatch = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = recheckCompanion()
        override fun onDisplayChanged(displayId: Int) = recheckCompanion()
        override fun onDisplayRemoved(displayId: Int) = Unit
    }

    private fun recheckCompanion() {
        dualScreen.refresh()
        startCompanionIfMissing()
    }

    override fun onPause() {
        // Sounds and haptics only while the home screen is in front: never over a game.
        feedback.foreground = false
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayWatch)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        libraryViewModel.refreshQuickSettings()
        feedback.foreground = true
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayWatch, null)
        dualScreen.refresh()
        viewModel.refresh()
        startCompanionIfMissing()
        lifecycleScope.launch {
            // On one screen (the hardware's), a game in an emulator app goes on while its reading is
            // read here; any other play ends, as it always has.
            val oneScreen = !dualScreen.status.value.secondScreenPresent
            if (readingKeeper.onResume(oneScreen) == app.genkan.play.ReadingKeeper.Resumed.ENDED) reclaimFocusAfterGame()
        }
        // Back from a game: memory samples it saved go to the Yomikata inbox, if one is set.
        lifecycleScope.launch { sampleInbox.send() }
        // Downloads queued while Android wouldn't start the service (Genkan in the background)
        // start now that Genkan is in front.
        downloadQueue.resume()
    }

    /**
     * Started and stopped rather than resumed and paused: FocusDirector is translucent, so the
     * launcher only pauses under it, and the bottom screen shouldn't flip on every tap.
     */
    override fun onStart() {
        super.onStart()
        launcher.started(this)
    }

    override fun onStop() {
        launcher.stopped(this)
        super.onStop()
    }

    /**
     * When a game closes, Android can hand input focus to the bottom screen, the other display
     * still showing something, so the controller stops driving the library. Pull it back once
     * the window settles. The wait also keeps the FocusDirector window clear of the emulator's
     * removal (the Thor's 400 ms add/remove crash, T5).
     */
    /** The reader with what goes over it (the playing game's manual, the looks), as the bottom screen has it. */
    @androidx.compose.runtime.Composable
    private fun ReaderLayers() {
        app.genkan.ui.ReaderScreen(
            viewModel = readerViewModel,
            onAskCaptureConsent = { startActivity(Intent(this@HomeActivity, app.genkan.capture.CaptureConsentActivity::class.java)) },
            onAskAudioPermission = { audioPermission.launch(Manifest.permission.RECORD_AUDIO) },
            headphones = readingHeadphones,
        )
        app.genkan.ui.PlayManualLayer(readerViewModel.manual, readerViewModel)
        app.genkan.ui.ReaderLookPicker(readerViewModel)
    }

    /**
     * [game]'s lines on their page: the reader shows the lines of the game last played, so [game]
     * becomes it, as its start would make it (a test play while a device round's switch is on).
     */
    private fun openLines(game: app.genkan.library.GameEntity) {
        // Never off a live play: the buttons are hidden then, and a late press does nothing.
        if (!libraryViewModel.linesOffered.value) return
        nowPlaying.started(game.id, game.name, game.platformSlug, test = testMode.active())
        appViewModel.openLines(game.name)
    }

    /** The Reading page's B: the play ends as a return to Genkan ends it elsewhere (upload, save sync), and the library shows. */
    private fun endPlay() {
        lifecycleScope.launch { if (readingKeeper.endPlay()) reclaimFocusAfterGame() }
    }

    /** The Reading page's A: the emulator back as it was; one that's gone ends the play, saying so. */
    private fun backToGame() {
        val reading = appViewModel.reading.value ?: return
        val launch = runCatching { packageManager.getLaunchIntentForPackage(reading.emulatorPackage) }.getOrNull()
        val started = when (val back = app.genkan.ui.ReadingPlace.back(launch)) {
            is app.genkan.ui.ReadingPlace.Back.Resume -> runCatching { startActivity(back.intent) }
                .onFailure { Log.w(TAG, "Couldn't go back to ${reading.emulatorPackage}: $it") }.isSuccess
            app.genkan.ui.ReadingPlace.Back.Gone -> false
        }
        if (!started) {
            endPlay()
            libraryViewModel.note(app.genkan.ui.ReadingPlace.GONE_NOTE)
        }
    }

    private fun reclaimFocusAfterGame() {
        window.decorView.postDelayed({
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && !hasWindowFocus()) {
                Log.d(TAG, "Back from a game without focus; reclaiming it")
                FocusDirectorActivity.launchOnDisplay(this, Display.DEFAULT_DISPLAY)
            }
        }, REFOCUS_DELAY_MS)
    }

    private fun startCompanionIfMissing() {
        dualScreen.startCompanionIfMissing(this)
    }

    /**
     * Android's own settings page, for what Genkan as Home leaves no other way to: Wi-Fi, developer
     * options (wireless debugging) and the rest. Settings and the quick settings both open it.
     */
    private fun openAndroidSettings() {
        val opened = runCatching {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!opened) libraryViewModel.showNotice("Android's settings didn't open")
    }

    /**
     * The system's Quick Settings panel, where AYN keeps its own (performance, fan): opened the way
     * the status bar opens it. Android has no public call for this, so it goes through the status
     * bar service's own method, which EXPAND_STATUS_BAR allows; where that is refused, the library
     * says so.
     */
    @SuppressLint("WrongConstant")
    private fun openSystemQuickSettings() {
        val opened = runCatching {
            val statusBar = getSystemService("statusbar") ?: return@runCatching false
            statusBar.javaClass.getMethod("expandSettingsPanel").invoke(statusBar)
            true
        }.getOrDefault(false)
        if (!opened) libraryViewModel.showNotice("Swipe down from the top for AYN's quick settings")
    }

    /** The right stick on the library: pushed left or right, it turns the focused box (StickTurn). */
    private val stickTurn = StickTurn()

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        val joystick = event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK) && event.action == android.view.MotionEvent.ACTION_MOVE
        if (joystick && appViewModel.screen.value == Screen.LIBRARY) {
            if (stickTurn.onAxis(event.getAxisValue(android.view.MotionEvent.AXIS_Z))) libraryViewModel.turnBox()
        }
        return super.dispatchGenericMotionEvent(event)
    }

    /**
     * The only key sink on this screen. The library and settings never use Compose focus; their
     * ViewModels own the focus index. The login form is the exception and keeps Compose focus,
     * so its keys fall through to the view hierarchy.
     *
     * RestrictedApi is a lint false positive: the restriction sits on androidx.core's
     * KeyEventDispatcher.Component, not on the public Activity.dispatchKeyEvent.
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (HomeKeys.isSystemHome(event)) return super.dispatchKeyEvent(event)
        // The system's Back (the gesture, on either screen) closes what is open on the bottom
        // screen first: that window never has focus, so its Back arrives here. The pad's B doesn't,
        // nor the Back the system makes from a B nothing took (FLAG_FALLBACK). Only a first press
        // closes: a held Back can't close two viewers.
        val systemBack = event.keyCode == KeyEvent.KEYCODE_BACK && event.flags and KeyEvent.FLAG_FALLBACK == 0
        if (systemBack && (BottomBack.active || backToBottom)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) backToBottom = BottomBack.handle()
            else if (event.action == KeyEvent.ACTION_UP) backToBottom = false
            return true
        }
        val pad = PadKey.from(event.keyCode)
        val screen = appViewModel.screen.value
        // Forms use Compose focus, whose buttons and text fields answer DPAD_CENTER, not A.
        if (pad == PadKey.A && screen in FORMS) return super.dispatchKeyEvent(asCenter(event))
        if (screen == Screen.LOGIN && pad != PadKey.START) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return pad != null || super.dispatchKeyEvent(event)
        when (screen) {
            Screen.LIBRARY -> {
                // A fresh press of any pad button skips the insert animation and does nothing else;
                // a held button's repeats are used up; other keys (volume) go on as usual.
                val insertKey = InsertKey.decide(libraryViewModel.insert.value != null, pad != null, event.repeatCount)
                if (insertKey == InsertKey.SKIP) libraryViewModel.skipInsert()
                else if (insertKey == InsertKey.CONSUME) Unit
                else if (pad == PadKey.START) {
                    // The status card's servers, checked as Settings opens.
                    viewModel.checkServers()
                    appViewModel.openSettings()
                }
                else if (pad == null || !libraryViewModel.onKey(pad, event.repeatCount, fromBack = event.keyCode == KeyEvent.KEYCODE_BACK)) return super.dispatchKeyEvent(event)
            }
            // B steps from a group's rows back to the group list, and only then out of settings.
            Screen.SETTINGS -> {
                val result = pad?.takeIf { it != PadKey.START }?.let { viewModel.onKey(it, event.repeatCount) }
                when {
                    pad == PadKey.START -> appViewModel.closeSettings()
                    result?.consumed == true -> result.action?.let(::run)
                    pad == PadKey.B -> appViewModel.closeSettings()
                    else -> return super.dispatchKeyEvent(event)
                }
            }
            // A form: the D-pad moves Compose focus between its fields.
            Screen.ANKI, Screen.READING_LOG, Screen.RETROACHIEVEMENTS, Screen.YOMIKATA, Screen.YOMIKATA_SERVERS, Screen.ANKI_SERVER, Screen.WORDS, Screen.CONSOLE, Screen.HEADPHONES, Screen.NOTICE, Screen.TUNING_STEPS -> when (pad) {
                // B closes the keyboard first, or a console's list of looks, and only then the page.
                PadKey.B -> if (!hideKeyboard() && !(screen == Screen.CONSOLE && consoleViewModel.closePicker())) appViewModel.closePage()
                PadKey.START -> appViewModel.closeSettings()
                else -> return super.dispatchKeyEvent(event)
            }
            Screen.DICTIONARIES -> when {
                pad == PadKey.B -> appViewModel.closePage()
                pad == PadKey.START -> appViewModel.closeSettings()
                pad == null || !dictionariesViewModel.onKey(pad) -> return super.dispatchKeyEvent(event)
            }
            // The details page: the D-pad moves Compose focus between its buttons, A presses (FORMS);
            // B closes what's open over it (a sheet, the manual, a screenshot), then the page.
            Screen.DETAILS -> when (pad) {
                PadKey.B -> BottomBack.onB(event.repeatCount) { appViewModel.closeDetails() }
                PadKey.START -> {
                    viewModel.checkServers()
                    appViewModel.openSettings()
                }
                else -> return super.dispatchKeyEvent(event)
            }
            // The Reading page: A back to the game, B closes what's open over the reader (the
            // manual, a look list), then ends the play.
            Screen.READING -> when (pad) {
                PadKey.A -> if (BottomBack.active) return super.dispatchKeyEvent(event) else backToGame()
                PadKey.B -> BottomBack.onB(event.repeatCount) { endPlay() }
                PadKey.START -> {
                    viewModel.checkServers()
                    appViewModel.openSettings()
                }
                else -> return super.dispatchKeyEvent(event)
            }
            // A game's lines: B closes what's open over the reader, then the page.
            Screen.LINES -> when (pad) {
                PadKey.B -> BottomBack.onB(event.repeatCount) { appViewModel.closeLines() }
                PadKey.START -> {
                    viewModel.checkServers()
                    appViewModel.openSettings()
                }
                else -> return super.dispatchKeyEvent(event)
            }
            Screen.LOGIN -> appViewModel.openSettings()
            Screen.HOME_OFFER -> {
                if (pad == null) return super.dispatchKeyEvent(event)
                appViewModel.onHomeOfferKey(pad, event.repeatCount)?.let(::answerHomeOffer)
            }
            Screen.LOADING -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    /** True when the on-screen keyboard was up and is now hidden. */
    private fun hideKeyboard(): Boolean {
        val root = window.decorView
        val visible = ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (visible) WindowCompat.getInsetsController(window, root).hide(WindowInsetsCompat.Type.ime())
        return visible
    }

    private fun asCenter(event: KeyEvent) = KeyEvent(
        event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_DPAD_CENTER,
        event.repeatCount, event.metaState, event.deviceId, event.scanCode, event.flags, event.source,
    )

    private fun run(action: SetupAction) {
        when (action) {
            SetupAction.ENABLE_HOME -> enableHome()
            SetupAction.DISABLE_HOME -> disableHome()
            SetupAction.SYNC_LIBRARY -> lifecycleScope.launch { viewModel.librarySync.sync() }
            SetupAction.DICTIONARIES -> appViewModel.openPage(Screen.DICTIONARIES)
            SetupAction.ANKI -> appViewModel.openPage(Screen.ANKI)
            SetupAction.READING_LOG -> appViewModel.openPage(Screen.READING_LOG)
            SetupAction.RETROACHIEVEMENTS -> appViewModel.openPage(Screen.RETROACHIEVEMENTS)
            SetupAction.YOMIKATA -> appViewModel.openPage(Screen.YOMIKATA)
            SetupAction.YOMIKATA_SERVERS -> appViewModel.openPage(Screen.YOMIKATA_SERVERS)
            SetupAction.ANKI_SERVER -> appViewModel.openPage(Screen.ANKI_SERVER)
            SetupAction.WORDS -> appViewModel.openPage(Screen.WORDS)
            SetupAction.CONSOLE -> viewModel.focusedConsole()?.let {
                consoleViewModel.show(it)
                appViewModel.openPage(Screen.CONSOLE)
            }
            SetupAction.LEARNING -> lifecycleScope.launch {
                viewModel.playerSettings.setLearning(!viewModel.playerSettings.learning.first())
            }
            SetupAction.HEADPHONES -> appViewModel.openPage(Screen.HEADPHONES)
            SetupAction.ANDROID_SETTINGS -> openAndroidSettings()
            SetupAction.NOTICE -> appViewModel.openPage(Screen.NOTICE)
            SetupAction.TUNING_STEPS -> appViewModel.openPage(Screen.TUNING_STEPS)
            SetupAction.CLEAR_MANUALS -> if (viewModel.confirmed(action)) viewModel.clearManuals()
            SetupAction.CLEAR_ART -> if (viewModel.confirmed(action)) viewModel.clearArt()
            SetupAction.SAVE_LOG -> viewModel.saveLog()
            SetupAction.USAGE_ACCESS -> startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, "package:$packageName".toUri())
            )
            SetupAction.SHIZUKU -> viewModel.privileged.requestPermission()
            SetupAction.PSP_DEBUGGER -> lifecycleScope.launch {
                viewModel.ppssppText.setEnabled(!viewModel.ppssppText.enabled.first())
            }
            SetupAction.AZAHAR_RPC -> lifecycleScope.launch {
                viewModel.azaharText.setEnabled(!viewModel.azaharText.enabled.first())
            }
            SetupAction.ARMSX2_PINE -> lifecycleScope.launch {
                viewModel.armsxText.setEnabled(!viewModel.armsxText.enabled.first())
            }
            SetupAction.FACE_A_ON_RIGHT -> lifecycleScope.launch {
                viewModel.playerSettings.setAOnRight(!viewModel.playerSettings.aOnRight.first())
            }
            SetupAction.BUILT_IN_PLAYER -> lifecycleScope.launch {
                viewModel.playerSettings.setEnabled(!viewModel.playerSettings.isEnabled())
            }
            SetupAction.UI_SOUNDS -> lifecycleScope.launch {
                viewModel.librarySettings.setUiSounds(!viewModel.librarySettings.uiSounds.first())
            }
            SetupAction.HAPTICS -> lifecycleScope.launch {
                viewModel.librarySettings.setHaptics(!viewModel.librarySettings.haptics.first())
            }
            SetupAction.INSERT_ANIMATION -> lifecycleScope.launch {
                viewModel.librarySettings.setInsertAnimation(!viewModel.librarySettings.insertAnimation.first())
            }
            SetupAction.FULL_BOX -> lifecycleScope.launch {
                viewModel.librarySettings.setFullBox(!viewModel.librarySettings.fullBox.first())
            }
            SetupAction.PREFETCH_MANUALS -> lifecycleScope.launch {
                viewModel.librarySettings.setPrefetchManuals(!viewModel.librarySettings.prefetchManuals.first())
            }
            SetupAction.SIGN_OUT -> {
                viewModel.romm.signOut()
                appViewModel.closeSettings()
            }
        }
    }

    private fun answerHomeOffer(answer: HomeOffer.Answer) {
        appViewModel.homeOfferAnswered()
        if (answer == HomeOffer.Answer.YES) enableHome()
    }

    private fun enableHome() {
        HomeAppComponent.setEnabled(this, true)
        dualScreen.reprobe()
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
            roleRequest.launch(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))
        } else {
            dualScreen.refresh()
            startCompanionIfMissing()
        }
    }

    private fun disableHome() {
        SecondaryHomeComponent.setEnabled(this, false)
        HomeAppComponent.setEnabled(this, false)
        dualScreen.refresh()
        startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
