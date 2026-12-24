package app.genkan.core

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.os.SharedMemory
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroView.GLRetroEvents
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.GenkanTap
import com.swordfish.libretrodroid.Variable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The built-in player: one game in a libretro core, on the top screen, in its own process
 * (`:core`). The core can't be unloaded and loaded again in one process, so quitting ends the
 * process. The reader in Genkan's main process reads the game's memory and frames through the
 * session this hands to [CoreHostService], and gets its sound from there too.
 */
class CoreActivity : ComponentActivity() {

    private lateinit var retroView: GLRetroView
    private lateinit var core: CoreDef
    /** A DS's (or 3DS's) two screens drawn whole here, there being no second display (CoreDef.onOneScreen). */
    private var screensWhole = false
    private lateinit var saveFile: File
    /** The core's own saves folder: the owner's, or a test play's scratch one. */
    private lateinit var savesFolder: File
    /** A test play: everything it writes goes to scratch (TestSaves), marked on screen. */
    private var testSaves = false
    private var romId = 0L
    /** What the game is drawn with: the launcher's choice, or the reader's while it plays. */
    private var look = ScreenLook.DEFAULT
    @androidx.annotation.VisibleForTesting internal var host: ICoreHost? = null
    /** The last script load's outcome as logged, so a refusal tried again isn't logged each time. */
    @Volatile private var lastScriptLine: String? = null
    /** The core is offered Vulkan: its ladder step asks for it, and it hasn't failed this game. */
    private var vulkan = false
    private lateinit var saver: SramSaver
    /** The cartridge's clock beside its battery save (CoreSaves.clockFor), for a game that has one. */
    private lateinit var clockSaver: SramSaver
    /** The line of text over the game: unpacking, a failed load, no sound. */
    private lateinit var notice: TextView
    private lateinit var root: FrameLayout
    @Volatile private var quitting = false
    /** Whether the player was told, as the game closed, that its save couldn't be written. */
    private var saidNotSaved = false
    /** Between onPause and onResume: the game isn't on screen. */
    @Volatile private var paused = false
    /** Whether the menu or the popup holds the game ([gameHold]): on screen, but the core runs no frame. */
    @Volatile private var held = false
    /** How often it was paused or held: what was sent to the game across one may never have reached it. */
    @Volatile private var pauses = 0
    /** A Disk System game's drive, when it has more than one side ([swapFdsSide]); null for any other game. */
    @Volatile private var fdsDrive: FdsDrive? = null
    /** The game couldn't be played: its reason is on screen until the player closes. */
    @Volatile private var failed = false
    private var deviceCallback: AudioDeviceCallback? = null

    /** Select + a button: save states, fast-forward, quit ([PadChords]). */
    private val chords = PadChords()
    private lateinit var states: SaveStates
    /** Every state taken from the core or given to it goes through here, one in memory at a time. */
    private val mover by lazy { StateMover(states, { retroView.serializeState() }, ::discNow, ::giveState) }
    /** How many discs the game has here; null until it has loaded. */
    @Volatile private var discsHere: Int? = null
    /** A disc being changed ([swapDisk] of the session): the drive is open until it's done. */
    @Volatile private var discSwap: kotlinx.coroutines.Job? = null
    @Volatile private var discGoingIn = -1
    /** Disc or side [index] (from 0) asked for, the drive left empty for [emptyMs]. */
    private class DiscAsked(val index: Int, val emptyMs: Int)
    /** Asked for while the game was paused (the reader over it): changed once it runs again ([putAskedDiscIn]). */
    @Volatile private var discAsked: DiscAsked? = null
    /** The last one asked for: an earlier one is never put in after it. Null once a state loaded brought its own. */
    private var discLatest: DiscAsked? = null
    private var discWait: kotlinx.coroutines.Job? = null
    /** Over [paused], [held], [discAsked] and [discLatest]: a disc asked for as the game pauses or goes on is never left out. */
    private val discLock = Any()
    /** The resume state's disc wasn't taken by the core: the state stays as it is, whatever this play does. */
    @Volatile private var resumeDiscNotTaken = false
    /** The player chose to have this play kept over a resume state that waits for its discs ([Resume.Choice.START_KEPT]). */
    @Volatile private var keepOverWaiting = false
    /** The slot the state shortcuts save to and load from; [SaveStates.BEFORE_LOAD] undoes a load. */
    private var slot = 1
    private var fastForward = 1
    /** A state being saved or loaded: a quit waits for it, so the process isn't ended halfway through its file. */
    private var stateWork: kotlinx.coroutines.Job? = null
    /** The pause menu ([PauseMenu]), on the bottom display or over the game; the game is held while it's up. */
    private var menuScreen: PauseMenuScreen? = null
    private var menuOverlay: PauseMenuView? = null
    private var menuOpening = false
    private var menuPage = PauseMenu.Page.MAIN
    private var menuIndex = 0
    private var menuInfo = PauseMenu.Info()
    private var menuStickStep = 0
    private val menuPictures = mutableMapOf<Int, android.graphics.Bitmap?>()
    private val menuBadges = mutableMapOf<String, android.graphics.Bitmap>()
    private val badges by lazy { app.genkan.cheevos.RaBadges(app.genkan.cheevos.RaBadges.dir(filesDir)) }
    /** Fast-forward turned on in the menu (not held on R2): it stays on until turned off there. */
    // This play, for how its resume state is kept (Resume.keepAs): when it started (the first
    // frame, or the Continue/Start answer), whether it continued from the newest, and whether it
    // has kept one already.
    @Volatile private var playStartedAt = Long.MAX_VALUE
    @Volatile private var continuedThisPlay = false
    @Volatile private var keptThisPlay = false
    /** A state was loaded in this play, from anywhere: where it's left may be from before the save it started with. */
    @Volatile private var loadedThisPlay = false
    private var fastForwardOn = false
    private val menuView: PauseMenuView? get() = menuScreen?.view ?: menuOverlay
    /** RetroAchievements for the game, when an account is signed in and RetroAchievements knows the console. */
    private var achievements: app.genkan.cheevos.AchievementsSession? = null
    /** The Continue/Start question is up ([Resume]): the pad answers it, and leaving keeps nothing. */
    @Volatile private var resumeAsking = false
    private var resumeChoice = Resume.Choice.CONTINUE
    /** The save this play started with is newer than where the game was left, and couldn't be copied aside. */
    @Volatile private var resumeHeld = false
    /** The question as it's asked now. */
    private var resumeAsked: Resume.Question? = null
    /** When the game last came back to the front (uptime ms): a pause soon after has nothing new to keep. */
    @Volatile private var resumedAt = 0L
    /** Where the stick or hat was last (-1, 0, 1): one move per push. */
    private var resumeStickStep = 0
    private var resumeQuestion: android.widget.LinearLayout? = null
    private var resumePicture: android.graphics.Bitmap? = null
    /** One write of the resume state at a time. */
    private val resumeLock = kotlinx.coroutines.sync.Mutex()
    /** Keeps where the game is just before Android pauses it ([keepResumeBeforePause]). */
    private val pauseWatch = object : android.app.Application.ActivityLifecycleCallbacks {
        override fun onActivityPrePaused(activity: android.app.Activity) = keepResumeBeforePause()
        override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: android.app.Activity) = Unit
        override fun onActivityResumed(activity: android.app.Activity) = Unit
        override fun onActivityPaused(activity: android.app.Activity) = Unit
        override fun onActivityStopped(activity: android.app.Activity) = Unit
        override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: android.app.Activity) = Unit
    }
    /** What a Back closes before it quits: the popup over the game, or something on the bottom screen ([closedOnBottom]). */
    private val backPress = BackPress(closedPopup = { menuView == null && popup?.back() == true }, closedOnBottom = ::closedOnBottom) {
        // Still opening, it has no page to go back from: the Back is taken all the same, not a quit.
        // (Asked before: on its first page, Back closes the menu.)
        val up = menuView != null
        if (up) menuAction(PauseMenu.Action.Back)
        up || menuOpening
    }
    /** Whether the stick clicks step the bottom screen: on consoles whose own pad has none. */
    private var stickCycles = false
    private var lowerScreen: LowerScreen? = null
    /**
     * A capture waiting for its frame (see captureTo), run on the emulation thread after each
     * frame until it says it's done: the frame just drawn and the memory then are one moment.
     */
    /** Frames the game has run, the count a Yomikata script is told. */
    @Volatile private var framesRun = 0L
    /** A savestate was loaded: the script is told before its next frame. */
    @Volatile private var scriptStateLoaded = false
    /** The last seconds of the game's picture (see [FrameRing]), for a card's animated Picture. */
    private val frameRing = FrameRing()
    /** How fast the game runs, a second at a time (see [PlayerStats]). */
    private val stats = PlayerStats()
    /** The reader's own work between frames since the last second's stats: the script, the ring's shots. */
    private val scriptNanos = java.util.concurrent.atomic.AtomicLong()
    private val ringNanos = java.util.concurrent.atomic.AtomicLong()
    /** What the player does to keep the game at speed (all on, but for a debug build's tuning file). */
    private val switches by lazy { TuningSwitches.read(this, app.genkan.BuildConfig.DEBUG) }
    /** Performance hints for the frame's work: the emulation thread (known after its first frame) and the core's busy workers. */
    @Volatile private var hints: PerformanceHints? = null
    /** The core's own frame rate, once the game runs; the display is asked to keep to it. */
    @Volatile private var contentRate = 0f
    @Volatile private var emulationTid = 0
    private var hintThreads: Set<Int> = emptySet()
    @Volatile private var capture: (() -> Boolean)? = null
    /** The frame the last capture took, beside its memory; what keptFrame() gives. */
    @Volatile private var captured: KeptFrame? = null
    /** The overlay over the game, for a core with one picture (not yet a DS's two screens). */
    private var overlay: OverlayView? = null
    /** The core's ladder step the game runs at (see [TuningLadders]); null for a core with no ladder. */
    @Volatile private var tuningStep: String? = null
    /** What the game draws with (CoreDef.renderers): the one it was started with, or the fallback after Vulkan failed. */
    private var renderer: Renderer? = null
    /** The Wii controller plugged in (WiiController); null for another console. */
    @Volatile private var wiiController: String? = null
    /** Learns the game's step as it's played (null: off, or no ladder); its kept steps go to [tuningStore]. */
    @Volatile private var learner: TuningLearner? = null
    /** The core options set for this game or its console (OptionPins), which nothing else changes. */
    private var pins: Map<String, String> = emptyMap()
    private val heat = HeatCeiling()
    private val tuningStore by lazy { TuningStore(File(filesDir, "tuning")) }

    /**
     * Made again by Android after the player's process ended in the background, from the start it had
     * then: that one's answers (which save is newer, a test play or not) are from back then, and the
     * start the player was opened with now, if any, comes right after ([onNewIntent]). Until then
     * nothing is opened, read or written.
     */
    private var unsettled = false
    /** The game being played, as it was started: never read again from an intent. */
    private var startedRom: File? = null
    /** The file the core plays: [startedRom], or what was unpacked from it. */
    private lateinit var gameFile: File
    /** Another start that came while this game is open: made once this one's process has ended. */
    private var nextStart: Intent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            unsettled = true
            return
        }
        start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (unsettled) {
            Log.i(TAG, "The player had ended: the new start counts, not the one it had")
            unsettled = false
            setIntent(intent)
            start()
            return
        }
        if (isFinishing && !::core.isInitialized) return
        // The same game, still open: it's back in front, and goes on.
        if (!quitting && PlayerStart.sameAs(startedRom, testSaves, intent)) return
        // Another game, or this one with other saves: this process holds one core. The game is kept
        // and closed under what it was started with, and the launcher's process makes the new start.
        if (host == null) {
            Log.w(TAG, "Another start while a game is open, and the launcher isn't reached: not started")
            say(PlayerMessages.CLOSE_FIRST, NOTE_MS)
            return
        }
        Log.i(TAG, "Another start: this game is kept and closed first")
        nextStart = intent
        quit()
    }

    /** Asks the launcher's process for the start that waited for this game to close. */
    private fun makeNextStart() {
        val next = nextStart ?: return
        nextStart = null
        try {
            host?.relaunch(next) ?: Log.w(TAG, "The launcher isn't reached: the other game isn't started")
        } catch (e: RemoteException) {
            Log.w(TAG, "The launcher isn't reached: the other game isn't started")
        }
    }

    /** Opens the game [intent] names, with the saves it says: the one place a start is read. */
    private fun start() {
        val rom = intent.getStringExtra(EXTRA_ROM)?.let(::File)
        val platform = intent.getStringExtra(EXTRA_PLATFORM).orEmpty()
        stickCycles = BottomCycle.takesStickClicks(platform)
        // The core the launcher chose (a debug build may try another for the console), else the console's.
        val chosen = CoreCatalog.byId(intent.getStringExtra(EXTRA_CORE))?.takeIf { platform in it.platforms } ?: CoreCatalog.forPlatform(platform)
        // A DS's (or 3DS's) two screens: split over two displays where there are two, else drawn whole here.
        val def = chosen?.let { if (it.splitScreens && LowerScreen.displayFor(this) == null) it.onOneScreen() else it }
        screensWhole = chosen?.splitScreens == true && def?.splitScreens == false
        if (rom == null || !rom.isFile || def == null) {
            Log.w(TAG, "Nothing to play: $rom on $platform")
            finish()
            return
        }
        core = def
        startedRom = rom
        romId = intent.getLongExtra(EXTRA_ROM_ID, 0)
        val ladder = TuningLadders.of(def.tuning)
        tuningStep = ladder?.let { it.step(intent.getStringExtra(EXTRA_TUNING_STEP))?.id ?: it.defaultId }
        // The renderer it was started with; where Vulkan failed (the restart), the core's fallback,
        // whose options replace the Vulkan one's (a core told to draw with Vulkan on a GL context
        // can't load).
        val noVulkan = intent.getBooleanExtra(EXTRA_NO_VULKAN, false)
        renderer = def.renderers?.let { axis ->
            val started = axis.renderer(intent.getStringExtra(EXTRA_RENDERER)) ?: axis.default
            if (noVulkan) axis.withoutVulkan(started) else started
        }
        renderer?.let { Log.i(TAG, "Renderer ${it.id}" + if (noVulkan) " (Vulkan failed)" else "") }
        vulkan = renderer?.vulkan == true
        // Marked before the core sets Vulkan up, cleared once it draws or the game closes: a mark
        // left means the process died on the way (GameGraphics.settleVulkanStart).
        if (vulkan && romId > 0) runCatching { graphicsStore.vulkanStarting(romId, System.currentTimeMillis()) }
        // The learner moves a hot game a step lighter on its ladder, which is about resolution only:
        // never to another renderer.
        val learns = intent.getBooleanExtra(EXTRA_LEARN, false)
        // The options the owner set (OptionPins): over the step's, and out of the learner's reach.
        pins = OptionPins.decode(intent.getStringExtra(EXTRA_PINS))
        if (pins.isNotEmpty()) Log.i(TAG, "Options set for this game: $pins")
        if (ladder != null && learns) learner = TuningLearner(ladder.without(pins.keys), tuningStep!!)
        look = ScreenLook.of(intent.getStringExtra(EXTRA_LOOK))
        // Where it writes: the owner's saves, or for a test play a scratch copy of them (TestSaves),
        // copied in and never back. A test play whose copy can't be made doesn't start.
        val real = TestSaves.Paths(
            saveFile = CoreSaves.fileFor(platform, def, rom),
            savesDirectory = CoreSaves.directoryFor(def, File(filesDir, "saves/${def.id}")),
            statesDirectory = SaveStates.dirFor(File(filesDir, SaveStates.FOLDER), def.id, GameFile.keyFor(romId, rom)),
        )
        testSaves = intent.getBooleanExtra(EXTRA_TEST, false)
        val paths = TestSaves.pathsFor(testSaves, File(filesDir, TestSaves.FOLDER), def.id, GameFile.keyFor(romId, rom), real)
        if (testSaves && !TestSaves.prepare(real, paths)) {
            Log.w(TAG, "Test play: its scratch saves couldn't be made; not started")
            android.widget.Toast.makeText(this, "Test play not started: its scratch saves couldn't be made", android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        if (testSaves) Log.i(TAG, "Test play: saves in ${paths.statesDirectory.parentFile}")
        saveFile = paths.saveFile
        savesFolder = paths.savesDirectory
        states = SaveStates(paths.statesDirectory, def.id, ::countDiscs)
        states.restoreSlots()
        // Registered after the lifecycle's own watcher, so it's told first of a pause (Android
        // tells an activity's watchers of a pause in reverse): the game still runs then.
        registerActivityLifecycleCallbacks(pauseWatch)
        fastForward = PadChords.fastForwardSpeed(platform)

        notice = TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE)
            setShadowLayer(4f, 0f, 0f, android.graphics.Color.BLACK)
            textSize = 18f
            setPadding(32, 24, 32, 24)
            visibility = View.GONE
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(notice, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.START))
        }
        setContentView(root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // A zipped game is unpacked first: the cores read the file as it is.
        lifecycleScope.launch {
            val cacheRoot = GameFile.cacheRoot(noBackupFilesDir)
            if (!def.takes(rom.name)) say("Unpacking…")
            val prepared = kotlinx.coroutines.withContext(Dispatchers.IO) { GameFile.prepare(def, rom, cacheRoot, GameFile.keyFor(romId, rom)) }
            val system = kotlinx.coroutines.withContext(Dispatchers.IO) { systemFolder(def) }
            if (system == null) {
                Log.w(TAG, "Test play: its scratch system folder couldn't be made; not started")
                return@launch fail("Test play not started: its copy of the system files couldn't be made")
            }
            val cards = kotlinx.coroutines.withContext(Dispatchers.IO) { memoryCards(def) }
                ?: return@launch fail(if (testSaves) "Test play not started: its memory card couldn't be made" else PlayerMessages.NO_CARD)
            when (prepared) {
                is GameFile.Prepared.Unplayable -> fail(prepared.reason)
                is GameFile.Prepared.Ready -> {
                    val card = intent.getStringExtra(EXTRA_CARD_NOTE)
                    say(listOfNotNull(prepared.note, card).joinToString("\n").ifEmpty { null }, if (card == null) NOTE_MS else WARM_NOTICE_MS)
                    play(def, rom, prepared.file, system, cards)
                }
            }
        }
    }

    /** The Wii controller the launch chose for the game ([EXTRA_WII_CONTROLLER]), for a core that takes one. */
    private fun wiiControllerOf(def: CoreDef): Map<String, String> =
        WiiController.of(intent.getStringExtra(EXTRA_WII_CONTROLLER))
            ?.takeIf { WiiController.OPTION in def.variables }
            ?.let { mapOf(WiiController.OPTION to it) }
            .orEmpty()

    /**
     * The folder [def] finds its system files in, its bundled ones unpacked there. Cores write there
     * too (a console's clock and settings), so a test play gets a scratch copy; null when that can't be made.
     */
    private fun systemFolder(def: CoreDef): File? {
        val real = File(filesDir, "system").apply { mkdirs() }
        def.assets?.let { (zip, folder) -> CoreAssets.unpack(this, zip, File(real, folder)) }
        if (!testSaves) return real
        val others = CoreCatalog.cores.mapNotNull { it.assets?.second }.toSet() - setOfNotNull(def.assets?.second)
        return TestSaves.systemCopy(real, File(filesDir, TestSaves.FOLDER), without = others)
    }

    /**
     * The options that give [def] the game's memory cards (Ps2Cards): those the launcher made ready,
     * or a test play's new one. Null when there's none: without, the core would use the card all
     * games shared before. Empty for a core whose games have no such cards.
     */
    private fun memoryCards(def: CoreDef): Map<String, String>? {
        if (!def.ownCards) return emptyMap()
        if (testSaves) return TestSaves.ps2Card(savesFolder)?.let { Ps2Cards.options(it, null) }
        val (first, second) = listOf(EXTRA_CARD_1, EXTRA_CARD_2).map { name -> intent.getStringExtra(name)?.let(::File) }
        if (listOfNotNull(first, second).any { it.length() == 0L }) return null
        return first?.let { Ps2Cards.options(it, second) }
    }

    /** Starts [def] on [game], the file it plays (unpacked from [rom] when that is a zip), with its system files in [system] and the options for its memory [cards]. */
    private fun play(def: CoreDef, rom: File, game: File, system: File, cards: Map<String, String>) {
        gameFile = game
        // Read now, from the file the core plays: the reader asks for it to find the game's catalog entry.
        cartridge = CartridgeId.of(intent.getStringExtra(EXTRA_PLATFORM).orEmpty(), game)
        // A Disk System game's sides, which FCEUmm changes by its own buttons, not libretro's disk control.
        fdsDrive = if (intent.getStringExtra(EXTRA_PLATFORM) == "fds") FdsDisk.sides(game).takeIf { it > 1 }?.let(::FdsDrive) else null
        cartridge?.let { Log.i(TAG, "Game id from its file: ${it.id}, build ${it.build ?: it.headerCrc32}") }
        val served = CartridgeImage.served(intent.getStringExtra(EXTRA_PLATFORM).orEmpty(), game)
        GenkanTap.setCartridge(served?.image, served?.pieces?.flatMap { listOf(it.address, it.offset.toLong(), it.length.toLong()) }?.toLongArray())
        // The process may have played a game before this one: its sound problem isn't this one's.
        GenkanTap.clearAudioProblem()

        GenkanTap.setSplitScreens(def.splitScreens)
        GenkanTap.setLowerOnTop(def.lowerOnTop)
        GenkanTap.setStretchesOverMap(def.ramOverMap)
        GenkanTap.setKeepPointer(def.keepPointer)
        GenkanTap.setSystemRamStretches(def.ramStretches.flatMap { listOf(it.address, it.offset, it.length) }.toLongArray(), def.ramWordSize)
        GenkanTap.setVideoRamWordSize(def.videoRamWordSize)
        GenkanTap.setReadsWhole(def.readsWhole)
        val data = GLRetroViewData(this).apply {
            // The linker finds a bare name among the APK's own libraries.
            coreFilePath = def.library
            gameFilePath = game.absolutePath
            systemDirectory = system.absolutePath
            savesDirectory = savesFolder.apply { mkdirs() }.absolutePath
            val controller = wiiControllerOf(def)
            wiiController = controller[WiiController.OPTION] ?: def.variables[WiiController.OPTION]
            val drawsWith = renderer?.let { def.renderers?.assignment(it) } ?: emptyMap()
            val step = tuningStep?.let { TuningLadders.of(def.tuning)?.assignment(it) } ?: emptyMap()
            variables = (def.optionsFor(controller, step, drawsWith, pins, testSaves) + cards)
                .map { (key, value) -> Variable(key, value) }.toTypedArray()
            portDevices = def.portDevices.toIntArray()
            sticksOnly = def.sticksOnly
            stickAsDpad = intent.getBooleanExtra(EXTRA_STICK_DPAD, def.dpadOnly)
            saveRAMState = CoreSaves.contentOf(saveFile)
            rtcState = CoreSaves.contentOf(CoreSaves.clockFor(saveFile))
            shader = look.shader(::readAsset)
            // Per console (Settings > Playing): low latency unless it was switched off there, or the
            // core's sound comes in lumps too big for it (CoreDef.lowLatencySound).
            preferLowLatencyAudio = def.lowLatencySound && intent.getBooleanExtra(EXTRA_LOW_LATENCY, true)
            rumbleEventsEnabled = false
            vulkan = this@CoreActivity.vulkan
            vulkanFailure = if (this@CoreActivity.vulkan) switches.vulkanFailure else 0
        }
        saver = SramSaver(
            saveFile, loaded = ::gameLoaded, read = { retroView.serializeSRAM(useEmulationThread = false) }, last = data.saveRAMState,
            // A test play's scratch copy has the real save it was made from.
            previous = if (testSaves) null else CoreSaves.previousFor(def, saveFile),
        )
        // A game without a clock gives none, and nothing is written.
        clockSaver = SramSaver(CoreSaves.clockFor(saveFile), loaded = ::gameLoaded, read = { retroView.serializeRTC(useEmulationThread = false) }, last = data.rtcState)
        retroView = GLRetroView(this, data).apply {
            isFocusable = true
            // Touch mode (the bottom screen was tapped last) must not leave it without focus.
            isFocusableInTouchMode = true
            setOnKeyListener { _, _, event -> onPadKey(event) }
            // Settings > Playing: which of the device's face buttons is the core's A.
            val aOnRight = intent.getBooleanExtra(EXTRA_A_ON_RIGHT, false)
            // The game's (or its console's) button map, when one is set; else the face buttons' layout.
            val moved = intent.getStringExtra(EXTRA_BUTTONS)?.let { ButtonMap.deviceToGame(ButtonMap.effective(ButtonMap.decode(it), aOnRight)) }
            keyMap = { code -> moved?.get(code) ?: FaceButtons.map(code, aOnRight) }
            // The upper screen of a DS takes no touches: the lower one does, on the bottom display.
            if (def.splitScreens) setOnTouchListener(ignoreTouches)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = backPress.onBack(::quit)
        })
        lifecycle.addObserver(retroView)
        // OCR reads the view's own frame (see frame()), so its fractions are the view's.
        // Over a DS split across two displays too: its upper screen's lines, the only ones here.
        overlay = OverlayView(this) { hit -> tapped(hit) }.apply {
            // A DS drawn whole (one screen): its lower screen takes touches for the game, lookups only above it.
            if (screensWhole) takesTap = { _, y -> GenkanTap.pictureBounds()?.let { OneScreen.onUpper(y, it) } ?: true }
        }
        root.addView(retroView, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (testSaves) root.addView(testSaveMark(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP or android.view.Gravity.START))
        overlay?.let { root.addView(it, 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        // Shown only where the reader opens over the game (checkReaderPlace).
        overlay?.let { readerButton = readerButton().also { root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.END)) } }
        // Over the game and its overlay, used where the reader opens over the game (readerHere) or is under a DS's lower screen.
        overlay?.let { popup = PlayerPopupView(this, lifecycleScope, { host }, ::popupTouched, ::popupClosed).also { root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) } }
        retroView.requestFocus()
        // A load that fails says why on screen, then closes: never a silent black screen.
        lifecycleScope.launch {
            retroView.getGLRetroErrors().collect { code ->
                if (code == GLRetroView.ERROR_VULKAN && vulkan) restartOnGl() else fail(PlayerMessages.loadError(code, def.displayName))
            }
        }
        if (vulkan) {
            lifecycleScope.launch {
                retroView.getGLRetroEvents().first { it == GLRetroEvents.FrameRendered }
                val refused = !retroView.usesVulkan()
                Log.i(TAG, "Renderer: ${if (refused) "GL (Vulkan refused)" else "Vulkan"}")
                if (refused) rememberVulkanFailure()
                endVulkanStart()
            }
        }
        lifecycleScope.launch {
            retroView.getGLRetroEvents().first { it == GLRetroEvents.FrameRendered }
            playStartedAt = android.os.SystemClock.uptimeMillis()
            offerResume()
            // Its memory map is in by its first frame: RetroAchievements can look at it now.
            startAchievements(game.absolutePath)
        }
        // The popup's page, made ahead of the first word once the game runs, when the main thread
        // has nothing else to do: the first lookup then doesn't wait for WebView to start.
        lifecycleScope.launch {
            retroView.getGLRetroEvents().first { it == GLRetroEvents.FrameRendered }
            kotlinx.coroutines.delay(PopupWarm.AFTER_FIRST_FRAME_MS)
            if (!PopupWarm.wanted(popup != null, readerHere, core.splitScreens)) return@launch
            android.os.Looper.myQueue().addIdleHandler {
                if (!isFinishing && !isDestroyed) popup?.warm()
                false
            }
        }
        logOutputs()
        watchSound()
        if (switches.frameRate) {
            // A surface made again (after a pause) is asked again.
            retroView.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(holder: android.view.SurfaceHolder) = keepFrameRate()
                override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) = Unit
            })
        }
        if (switches.gameState) gameState(loading = true)
        retroView.afterFrame = {
            if (emulationTid == 0) {
                emulationTid = Process.myTid()
                if (switches.priority) raisePriority()
            }
            hints?.report(GenkanTap.lastStepNanos())
            capture?.let { if (it()) capture = null }
            // A Yomikata script reads the game between two frames (its events, logged for now).
            if (scriptStateLoaded) {
                scriptStateLoaded = false
                GenkanTap.scriptStateLoaded()
                try {
                    host?.scriptStateLoaded()
                } catch (e: RemoteException) {
                    host = null
                }
            }
            val scriptStarted = System.nanoTime()
            val events = GenkanTap.scriptFrame(framesRun++)
            scriptNanos.addAndGet(System.nanoTime() - scriptStarted)
            if (events.isNotEmpty()) {
                // The script's own log lines go to logcat here; everything goes to the reader.
                events.filter { it.first == ScriptEvents.LOG }.forEach { Log.i(TAG, "Script log: ${it.second}") }
                try {
                    host?.scriptEvents(events.map { "${it.first}\t${it.second}" }.toTypedArray())
                } catch (e: RemoteException) {
                    host = null
                }
            }
            // The last seconds of the picture, small, for a card's animated Picture.
            val now = android.os.SystemClock.uptimeMillis()
            if (frameRing.due(now)) {
                val started = System.nanoTime()
                retroView.readShownFrameScaled(FrameRing.WIDTH)?.let { frameRing.add(it, now, System.nanoTime() - started) }
                ringNanos.addAndGet(System.nanoTime() - started)
            }
        }
        lifecycleScope.launch(Dispatchers.IO) { measure() }
        if (def.splitScreens) {
            lowerScreen = LowerScreen.displayFor(this)?.let { LowerScreen(this, it, def.lowerOnTop, def.lowerCrop) }?.apply { show() }
        }

        bindService(Intent(this, CoreHostService::class.java), connection, Context.BIND_AUTO_CREATE)
        lifecycleScope.launch(Dispatchers.IO) { sendAudio() }
        lifecycleScope.launch(Dispatchers.IO) {
            // A crash or a kill loses at most this much play since the last save.
            while (isActive) {
                delay(SAVE_EVERY_MS)
                save()
            }
        }
        Log.i(TAG, "Playing ${rom.name} in ${def.displayName}; save at $saveFile")
    }

    /** Whether the core has a game in it: until then (and for good, when the load failed) it isn't asked for its memory. */
    private fun gameLoaded(): Boolean = ::retroView.isInitialized && retroView.gameLoaded

    /** Says when the sound stream wouldn't open or stopped ([GenkanTap.audioProblem]). */
    private fun watchSound() {
        lifecycleScope.launch {
            var problem: String? = null
            while (isActive) {
                val nowProblem = GenkanTap.audioProblem()
                if (nowProblem != problem && !quitting) {
                    problem = nowProblem
                    nowProblem?.let {
                        Log.w(TAG, "No sound: $it")
                        say(PlayerMessages.noSound(it), NOTE_MS)
                    }
                }
                delay(SOUND_EVERY_MS)
            }
        }
    }

    /** Shows [text] over the game, for [forMs] or until the next; null hides it. */
    private fun say(text: String?, forMs: Long? = null) {
        notice.text = text
        notice.visibility = if (text == null) View.GONE else View.VISIBLE
        if (text != null && forMs != null) {
            lifecycleScope.launch {
                delay(forMs)
                if (notice.text == text) say(null)
            }
        }
    }

    /**
     * The game's Vulkan context failed after it loaded (a device that couldn't be made, or was
     * lost): it says so and starts again on GL, through the launcher's process, once this one has
     * ended. Nothing is saved: the core stopped mid-frame (a PS2's memory cards are the core's own
     * files, written as the game saves).
     */
    private fun restartOnGl() {
        if (quitting) return
        quitting = true
        failed = true
        Log.w(TAG, "Vulkan failed: starting again on GL")
        rememberVulkanFailure()
        say(PlayerMessages.VULKAN_RESTART)
        val again = Intent(intent).putExtra(EXTRA_NO_VULKAN, true)
        val asked = try {
            host?.relaunch(again)
            host != null
        } catch (e: RemoteException) {
            false
        }
        if (!asked) Log.w(TAG, "Reader unreachable: the game isn't started again")
        lifecycleScope.launch {
            delay(FAIL_SHOW_MS)
            finish()
        }
    }

    /**
     * Vulkan failed for this game for real (not forced by a debug build's switch): its next start
     * draws with its core's fallback until its Graphics is chosen again (GameGraphics).
     */
    private fun rememberVulkanFailure() {
        endVulkanStart()
        if (switches.vulkanFailure != 0 || romId <= 0) return
        runCatching { graphicsStore.vulkanFailed(romId, System.currentTimeMillis()) }
            .onFailure { Log.w(TAG, "Couldn't keep the Vulkan failure: $it") }
        Log.i(TAG, "Vulkan failure kept for rom $romId")
    }

    private val graphicsStore by lazy { GameGraphics(File(filesDir, "tuning")) }

    /** The Vulkan start is over (drawn, failed, or the game closed): no mark left behind. */
    private fun endVulkanStart() {
        if (vulkan && romId > 0) runCatching { graphicsStore.vulkanStartEnded(romId) }
    }

    /** "TEST SAVE", small in a corner: a test play's saves are scratch ones (TestSaves). */
    private fun testSaveMark() = TextView(this).apply {
        text = "TEST SAVE"
        textSize = 11f
        setTextColor(android.graphics.Color.WHITE)
        setBackgroundColor(0x99B00020.toInt())
        setPadding(12, 4, 12, 4)
    }

    /** The game can't be played: says why, then closes. Nothing is saved: nothing was played. */
    private fun fail(reason: String) {
        if (quitting) return
        quitting = true
        failed = true
        Log.w(TAG, "Can't play: $reason")
        say(reason)
        lifecycleScope.launch {
            delay(FAIL_SHOW_MS)
            finish()
        }
    }

    /**
     * The outputs sound can go to, by id and type, and where media goes now; and each output
     * added or removed while the game runs. The audio log names the stream's device by id: the
     * two together say whether the stream plays where media is routed.
     */
    private fun logOutputs() {
        val audio = getSystemService(AudioManager::class.java)
        fun describe(devices: Array<AudioDeviceInfo>) = devices.joinToString { "${it.id} ${PlayerMessages.outputType(it.type)}" }
        fun mediaRoute() = audio.getAudioDevicesForAttributes(
            android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build(),
        ).joinToString { "${it.id} ${PlayerMessages.outputType(it.type)}" }
        Log.i(TAG, "Audio outputs: ${describe(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS))}; media goes to ${mediaRoute()}")
        deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) {
                Log.i(TAG, "Audio outputs added: ${describe(added.filter { it.isSink }.toTypedArray())}; media goes to ${mediaRoute()}")
            }

            override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) {
                Log.i(TAG, "Audio outputs removed: ${describe(removed.filter { it.isSink }.toTypedArray())}; media goes to ${mediaRoute()}")
            }
        }.also { audio.registerAudioDeviceCallback(it, null) }
    }

    /**
     * A tap on the overlay: the reader looks the word up; where it has no screen of its own, the
     * word's entries show in a popup over the game instead, and the game runs on. A split DS's
     * too: its lower screen covers the reader on the other display.
     */
    private fun tapped(hit: app.genkan.ocr.ScreenText.Hit) {
        if (readerHere || core.splitScreens) return lookUpInPopup(hit)
        try {
            host?.overlayTap(hit.text, hit.offset)
        } catch (e: RemoteException) {
            host = null
        }
    }

    /** The popup over the game, where the reader is over it too ([readerHere]). */
    private var popup: PlayerPopupView? = null
    /** Whether the popup holds the game: from its first touch until it closes. */
    private var popupHolds = false
    private val popupTurn = PopupTurn()
    private val gameHold = GameHold(lifecycleScope) { hold ->
        if (hold) synchronized(discLock) {
            held = true
            pauses++
        }
        retroView.setHeld(hold)
        if (!hold) held = false
    }
    /** Whether the popup's word came from the overlay's panel (a choice's answers), not a line. */
    private var popupFromPanel = false

    /** Looks [hit] up for the popup, which shows by its line; nothing found closes it. */
    private fun lookUpInPopup(hit: app.genkan.ocr.ScreenText.Hit) {
        val view = popup ?: return
        val turn = popupTurn.next()
        lifecycleScope.launch {
            val script = kotlinx.coroutines.withContext(Dispatchers.IO) {
                try {
                    host?.popupLookup(hit.text, hit.offset, turn)?.let(Piped::text)
                } catch (e: RemoteException) {
                    null
                } catch (e: java.io.IOException) {
                    null
                }
            }
            when (popupTurn.answer(turn, inFront = !paused && !quitting && menuView == null && !menuOpening)) {
                PopupTurn.Answer.LATER -> return@launch
                PopupTurn.Answer.DROP -> {
                    // The launcher keeps no word as shown, either.
                    if (script != null) runCatching { host?.popupClosed(turn) }
                    return@launch
                }
                PopupTurn.Answer.SHOW -> Unit
            }
            if (script == null) return@launch view.close()
            val line = hit.line
            popupFromPanel = line == null
            // A panel row has no box of its own: the popup sits as for a line across the top.
            if (line != null) view.show(script, hit.text, line.left, line.top, line.right, line.bottom)
            else view.show(script, hit.text, 0.5f, 0f, 0.5f, 0.1f)
        }
    }

    /** The popup was touched: the game holds while it's read, until it closes. */
    private fun popupTouched() {
        if (popupHolds) return
        popupHolds = true
        gameHold.ask(true)
    }

    private fun popupClosed() {
        // The pause menu holds the game itself and lets it go as it closes.
        if (popupHolds && menuView == null && !menuOpening) gameHold.ask(false)
        popupHolds = false
        // The pad stays with the game, whatever the page did with focus.
        retroView.requestFocus()
        try {
            host?.popupClosed(popupTurn.latest)
        } catch (e: RemoteException) {
            host = null
        }
    }

    /**
     * Whether the reader opens over the game ([ReaderPlace]): asked of the launcher once it's
     * reached, again each time the player comes to the front, and when the launcher says it may have
     * changed (a second screen gone or come back, or the launcher itself started again). Its boxes are then not drawn, and the reader's button shows.
     */
    @Volatile private var readerHere = false
    private var readerButton: View? = null

    private var readerCheck: kotlinx.coroutines.Job? = null

    private fun checkReaderPlace() {
        // The latest answer counts.
        readerCheck?.cancel()
        readerCheck = lifecycleScope.launch {
            val here = kotlinx.coroutines.withContext(Dispatchers.IO) { lowerScreen == null && readerOnPlayer() }
            readerHere = here
            overlay?.boxesShown = !here
            if (!here) popup?.close()
            readerButton?.visibility = if (here) View.VISIBLE else View.GONE
        }
    }

    /** The reader's button, small in the bottom corner: the lines read so far, over the game. */
    private fun readerButton() = TextView(this).apply {
        text = "Lines"
        textSize = 12f
        setTextColor(android.graphics.Color.argb(200, 255, 255, 255))
        setBackgroundColor(android.graphics.Color.argb(90, 0, 0, 0))
        setPadding(24, 12, 24, 12)
        isFocusable = false
        visibility = View.GONE
        setOnClickListener { openReader() }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val h = ICoreHost.Stub.asInterface(binder)
            host = h
            try {
                h.attach(session, romId, core.id, look.name, core.splitScreens)
            } catch (e: RemoteException) {
                Log.w(TAG, "Reader unreachable: $e")
            }
            checkReaderPlace()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            host = null
        }
    }

    /** The game's sound to the reader, a tenth of a second at a time. */
    private suspend fun sendAudio() {
        val samples = ShortArray(MAX_AUDIO_SAMPLES)
        while (lifecycleScope.coroutineContext.isActive) {
            delay(AUDIO_EVERY_MS)
            val n = GenkanTap.drainAudio(samples)
            val rate = GenkanTap.audioSampleRate()
            val h = host ?: continue
            if (n == 0 || rate == 0) continue
            val pcm = ByteArray(n * 2)
            for (i in 0 until n) {
                pcm[i * 2] = samples[i].toByte()
                pcm[i * 2 + 1] = (samples[i].toInt() shr 8).toByte()
            }
            try {
                h.audio(pcm, rate, System.currentTimeMillis())
            } catch (e: RemoteException) {
                host = null
            }
        }
    }

    /** A cartridge's header id (a Super Famicom's, a GBA's), read as it starts. */
    @Volatile private var cartridge: CartridgeId? = null

    private val session = object : ICoreSession.Stub() {
        override fun readerPlaceChanged() = runOnUiThread { checkReaderPlace() }

        // A cartridge's from its header; else the one the core named (a PS2 disc's serial and CRC).
        override fun cartridgeId(): String? = cartridge?.wire() ?: GenkanTap.gameId()

        override fun loadScript(name: String, source: ByteArray, data: Bundle, gameId: String, buildId: String?): String? {
            if (!gameLoaded()) return ScriptRetry.NO_GAME
            val files = data.keySet().associateWith { data.getByteArray(it) ?: ByteArray(0) }
            val result = AtomicReference<String?>()
            val done = CountDownLatch(1)
            // On the emulation thread, between two frames: the script checks the game's memory as it loads.
            retroView.queueEvent {
                result.set(
                    GenkanTap.scriptLoad(
                        name, source, files, ScriptEvents.catalogPlatform(core.platforms.first()), gameId, buildId,
                        core.pointerMask, core.ramBase,
                    ),
                )
                done.countDown()
            }
            if (!done.await(SCRIPT_LOAD_WAIT_MS, TimeUnit.MILLISECONDS)) return "the game didn't run a frame to load it in"
            val error = result.get()
            // A refusal said once: a disc console's script is tried again through the first minute.
            val line = if (error == null) "Script $name loaded for $gameId" else "Script $name didn't load: $error"
            if (line != lastScriptLine) Log.i(TAG, line)
            lastScriptLine = line
            return error
        }

        override fun scriptLevel(): Int = GenkanTap.scriptLevel()

        // A split DS's script lays its texts out in the whole stacked frame: the bounds it would have,
        // so the upper screen's lines land on the half drawn here and the lower one's fall outside.
        override fun pictureBounds(): FloatArray? =
            GenkanTap.pictureBounds()?.let { if (core.splitScreens) SplitPicture.whole(it, core.lowerOnTop) else it }

        override fun setTuningStep(step: String): Boolean {
            val moved = moveToStep(step)
            // Set from outside (the catalog's step, a debug build): learning starts again from it.
            if (moved && learner != null) TuningLadders.of(core.tuning)?.let { learner = TuningLearner(it.without(pins.keys), tuningStep!!) }
            return moved
        }

        override fun setWiiController(choice: String): Boolean {
            val controller = WiiController.of(choice) ?: return false
            if (WiiController.OPTION !in core.variables || !::retroView.isInitialized) return false
            // Plugged in again, the same controller would only drop the game's input for a moment.
            if (controller == wiiController) return true
            wiiController = controller
            // Dolphin plugs the new controller into its ports as the game runs.
            retroView.updateVariables(Variable(WiiController.OPTION, controller))
            Log.i(TAG, "Wii controller: $controller")
            return true
        }

        override fun disks(): IntArray {
            if (!gameLoaded()) return IntArray(0)
            // One still to be changed counts as in: it is by the time the game goes on.
            val asked = discAsked?.index
            fdsDrive?.let { return intArrayOf(it.sides, asked ?: it.side) }
            val count = retroView.getAvailableDisks()
            return if (count > 1) intArrayOf(count, asked ?: retroView.getCurrentDisk()) else IntArray(0)
        }

        override fun swapDisk(index: Int, emptyMs: Int): Boolean {
            if (!gameLoaded()) return false
            if (index !in 0 until (fdsDrive?.sides ?: retroView.getAvailableDisks())) return false
            val asked = DiscAsked(index, emptyMs)
            synchronized(discLock) { discLatest = asked }
            return changeDisc(asked)
        }

        override fun unloadScript() {
            retroView.queueEvent { GenkanTap.scriptUnload() }
        }

        override fun recentGif(path: String, millis: Int): Boolean {
            // Only into the Anki media folder, which both processes share.
            val file = java.io.File(path)
            if (file.parentFile?.canonicalPath != java.io.File(filesDir, "anki-media").canonicalPath) return false
            val frames = frameRing.recent(millis.toLong(), android.os.SystemClock.uptimeMillis())
            if (frames.size < MIN_GIF_FRAMES) return false
            return try {
                file.outputStream().buffered().use { app.genkan.anki.GifEncoder.encode(frames, FrameRing.INTERVAL_MS.toInt(), it) }
                true
            } catch (e: Exception) {
                Log.w(TAG, "No GIF: $e")
                file.delete()
                false
            }
        }

        override fun regions(): LongArray =
            GenkanTap.regions().flatMap { listOf(it.start, it.length, if (it.mirror) 1L else 0L) }.toLongArray()

        override fun read(address: Long, size: Int): ByteArray? {
            if (size !in 1..MAX_READ) return null
            val out = ByteArray(size)
            return out.takeIf { GenkanTap.readMemory(address, it, size) }
        }

        override fun frame(): Bundle? {
            // Both of a DS's screens, as the core drew them: the reader looks at either.
            if (core.splitScreens) return keptFrameBundle()
            if (!gameLoaded()) return null
            val result = AtomicReference<Bundle?>()
            val done = CountDownLatch(1)
            retroView.grabFrame { pixels, width, height ->
                result.set(frameBundle(pixels, width, height))
                done.countDown()
            }
            // A paused game draws nothing: no frame then.
            return if (done.await(FRAME_WAIT_MS, TimeUnit.MILLISECONDS)) result.get() else null
        }

        override fun quit() {
            // The activity's own: this one would call itself.
            runOnUiThread { this@CoreActivity.quit() }
        }

        override fun setLook(name: String) {
            val next = ScreenLook.of(name)
            runOnUiThread {
                look = next
                if (::retroView.isInitialized) retroView.shader = next.shader(::readAsset)
            }
        }

        override fun showPanel(panelJson: String) {
            val panel = OverlayPanel.fromJson(panelJson)
            runOnUiThread {
                overlay?.showPanel(panel)
                // A popup from the panel goes with the panel's answer it came from.
                popup?.takeIf { it.open && popupFromPanel && panel?.items?.contains(it.lineText) != true }?.close()
            }
        }

        override fun showOverlay(screenTextJson: String) {
            val text = runCatching { app.genkan.ocr.ScreenText.fromJson(screenTextJson) }.getOrNull() ?: return
            Log.d(TAG, "Overlay: ${text.lines.size} lines" + if (overlay == null) ", no overlay here" else "")
            runOnUiThread {
                overlay?.show(text)
                // The game's text moved on: the popup goes with its line, unless it's being read (the game holds).
                popup?.takeIf { it.open && !popupFromPanel && !popupHolds && text.lines.none { line -> line.text == it.lineText } }?.close()
            }
        }

        override fun nativeFrame(): Bundle? {
            if (core.splitScreens) return keptFrameBundle(scaled = false)
            GenkanTap.requestFrame()
            val until = System.currentTimeMillis() + FRAME_WAIT_MS
            while (System.currentTimeMillis() < until) {
                if (GenkanTap.frameSize() != null) return keptFrameBundle(scaled = false)
                Thread.sleep(10)
            }
            return null
        }

        override fun videoSize(): Long = GenkanTap.videoRamSize()

        override fun saveStateTo(path: String): Long {
            // Only into Genkan's own snapshot folder, which both processes share.
            val file = java.io.File(path)
            if (file.parentFile?.canonicalPath != java.io.File(filesDir, "yomikata-snapshots").canonicalPath) return -1
            if (!gameLoaded()) return -1
            return try {
                mover.keepIn(file).takeIf { it > 0 } ?: -1
            } catch (e: Exception) {
                Log.w(TAG, "No savestate: $e")
                file.delete()
                -1
            }
        }

        override fun captureTo(path: String, address: Long, length: Int): Boolean {
            // Only into Genkan's own snapshot folder, which both processes share.
            val file = java.io.File(path)
            if (file.parentFile?.canonicalPath != java.io.File(filesDir, "yomikata-snapshots").canonicalPath) return false
            if (length <= 0) return false
            val ram = ByteArray(length)
            // The video RAM too, from the same frame, when the core gives it out.
            val vram = GenkanTap.videoRamSize().takeIf { it in 1..MAX_VRAM }?.let { ByteArray(it.toInt()) }
            var read = false
            val done = CountDownLatch(1)
            captured = null
            var requested = false
            capture = capture@{
                // The request is made here, on the emulation thread, between two frames: the
                // next frame is the one kept, and its memory is what this copies after it.
                if (!requested) {
                    GenkanTap.requestFrame()
                    requested = true
                    return@capture false
                }
                // The emulation thread waits here, so nothing moves while the frame and the
                // memory are copied. A core that draws with GL (Dolphin, PPSSPP) hands over no
                // pixels to keep: the frame is read off the screen instead, as shown.
                captured = keptPixels() ?: shownPixels() ?: return@capture false
                var at = 0
                val chunk = ByteArray(CAPTURE_CHUNK)
                while (at < length) {
                    val n = minOf(CAPTURE_CHUNK, length - at)
                    if (GenkanTap.readMemory(address + at, chunk, n)) {
                        chunk.copyInto(ram, at, 0, n)
                        read = true
                    }
                    at += n
                }
                if (vram != null && !GenkanTap.readVideoRam(0, vram, vram.size)) vram.fill(0)
                done.countDown()
                true
            }
            if (!done.await(CAPTURE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                // A paused game draws no frame: nothing was taken.
                capture = null
                return false
            }
            // Memory the core doesn't map there: no capture, rather than a dump of zeros.
            if (!read) return false
            return try {
                file.writeBytes(ram)
                vram?.let { java.io.File(path + BuiltInPlayer.VRAM_SUFFIX).writeBytes(it) }
                true
            } catch (e: Exception) {
                Log.w(TAG, "No capture: $e")
                file.delete()
                false
            }
        }

        override fun keptFrame(): Bundle? = captured?.let { frameBundleOf(it, scaled = false) }

        override fun readVideo(offset: Long, size: Int): ByteArray? {
            if (size !in 1..MAX_READ) return null
            val out = ByteArray(size)
            return out.takeIf { GenkanTap.readVideoRam(offset, it, size) }
        }
    }

    /** GL's rows come bottom first: they go into shared memory top first, as a Bitmap wants them. */
    private fun frameBundle(pixels: ByteBuffer, width: Int, height: Int): Bundle {
        val row = width * 4
        val memory = SharedMemory.create("genkan-frame", row * height)
        val out = memory.mapReadWrite()
        val line = ByteArray(row)
        for (y in 0 until height) {
            pixels.position((height - 1 - y) * row)
            pixels.get(line)
            out.put(line)
        }
        SharedMemory.unmap(out)
        memory.setProtect(android.system.OsConstants.PROT_READ)
        return Bundle().apply {
            putInt(BuiltInPlayer.FRAME_WIDTH, width)
            putInt(BuiltInPlayer.FRAME_HEIGHT, height)
            putParcelable(BuiltInPlayer.FRAME_PIXELS, memory)
        }
    }

    /** The core's whole stacked frame, enlarged so small text is big enough to read. */
    private fun keptFrameBundle(scaled: Boolean = true): Bundle? = keptPixels()?.let { frameBundleOf(it, scaled) }

    /** A copy of the frame GenkanTap kept last, or null when it has none. */
    private fun keptPixels(): KeptFrame? {
        val (width, height) = GenkanTap.frameSize() ?: return null
        val pixels = ByteBuffer.allocateDirect(width * height * 4)
        if (!GenkanTap.copyFrame(pixels, 0, height)) return null
        return KeptFrame(pixels, width, height)
    }

    /** The frame on screen, top row first, read on the emulation thread right after it was drawn. */
    private fun shownPixels(): KeptFrame? {
        val (bottomUp, width, height) = retroView.readShownFrame() ?: return null
        return KeptFrame(TopDown.of(bottomUp, width, height), width, height)
    }

    private class KeptFrame(val pixels: ByteBuffer, val width: Int, val height: Int)

    private fun frameBundleOf(frame: KeptFrame, scaled: Boolean): Bundle {
        val (pixels, width, height) = Triple(frame.pixels, frame.width, frame.height)
        val scale = if (scaled) (MIN_FRAME_SIDE + width - 1) / width else 1
        val row = width * 4
        val memory = SharedMemory.create("genkan-frame", row * scale * height * scale)
        val out = memory.mapReadWrite()
        val line = ByteArray(row)
        val wide = ByteArray(row * scale)
        for (y in 0 until height) {
            pixels.position(y * row)
            pixels.get(line)
            for (x in 0 until width) for (k in 0 until scale) line.copyInto(wide, (x * scale + k) * 4, x * 4, x * 4 + 4)
            repeat(scale) { out.put(wide) }
        }
        SharedMemory.unmap(out)
        memory.setProtect(android.system.OsConstants.PROT_READ)
        return Bundle().apply {
            putInt(BuiltInPlayer.FRAME_WIDTH, width * scale)
            putInt(BuiltInPlayer.FRAME_HEIGHT, height * scale)
            putParcelable(BuiltInPlayer.FRAME_PIXELS, memory)
        }
    }

    /** Writes the game's battery save when it changed since the last write; not before a game has loaded. */
    private fun save(pausing: Boolean = false) {
        if (::saver.isInitialized) saver.save()
        if (::clockSaver.isInitialized) clockSaver.save()
        val problem = (if (::saver.isInitialized) saver.problem else null) ?: (if (::clockSaver.isInitialized) clockSaver.problem else null) ?: return
        val leaving = quitting || isFinishing
        val text = PlayerMessages.notSaved(problem, leaving)
        runOnUiThread {
            val place = PlayerMessages.notSavedPlace(leaving, said = saidNotSaved, pausing = pausing, paused = paused, focus = hasWindowFocus())
            saidNotSaved = leaving
            when (place) {
                PlayerMessages.Place.GAME -> say(text, NOTE_MS)
                PlayerMessages.Place.OVER_ALL -> android.widget.Toast.makeText(applicationContext, text, android.widget.Toast.LENGTH_LONG).show()
                PlayerMessages.Place.NOWHERE -> Unit
            }
        }
    }

    private fun quit() {
        // A failed load's reason is up: Back closes at once, with nothing to save.
        if (failed) {
            finish()
            return
        }
        if (quitting) return
        // A state still being written finishes first: the process ends with the activity.
        stateWork?.takeIf { it.isActive }?.let { work ->
            lifecycleScope.launch {
                work.join()
                quit()
            }
            return
        }
        val keep = Resume.keeps(gameLoaded(), resumeAsking, quitting = false, failed = failed)
        quitting = true
        save()
        if (!keep) return finish()
        lifecycleScope.launch {
            val waiting = !keepOverWaiting && kotlinx.coroutines.withContext(Dispatchers.IO) { resumeWaits() }
            // Over the launcher: with nothing to keep, the player closes before its own line could be read.
            if (waiting) android.widget.Toast.makeText(applicationContext, "Where you left off before stays kept, not where you are now", android.widget.Toast.LENGTH_LONG).show()
            else say("Keeping where you are…")
            kotlinx.coroutines.withTimeoutOrNull(QUIT_RESUME_WAIT_MS) { kotlinx.coroutines.withContext(Dispatchers.IO) { keepResume() } }
                ?: Log.w(TAG, "Resume state not kept in time: the one before stays")
            finish()
        }
    }

    /**
     * Takes where the game is and keeps it as its resume state (SaveStates.RESUME, never a slot):
     * written whole before it replaces the one before, so a failed write leaves that one as it was.
     */
    private suspend fun keepResume() = resumeLock.withLock {
        try {
            val played = android.os.SystemClock.uptimeMillis() - playStartedAt
            val waiting = resumeWaits()
            val keep = Resume.keepAs(keptThisPlay, played, continuedThisPlay, states.savedAt(SaveStates.RESUME) != null, waiting, keepOverWaiting)
            if (waiting && keep == Resume.Keep.SKIP) {
                Log.i(TAG, "The resume state waits for its disc (${states.disc(SaveStates.RESUME)?.label}): it stays, this play's isn't kept")
                return@withLock
            }
            if (keep == Resume.Keep.SKIP) {
                Log.i(TAG, "A short play from the start (${played / 1000} s): the kept resume states stay")
                return@withLock
            }
            val size = mover.keep(SaveStates.RESUME, rotate = keep == Resume.Keep.ROTATE)
            if (size == 0) {
                Log.i(TAG, "${core.displayName} gave no state: no resume state kept")
            } else {
                keptThisPlay = true
                states.markResume(fromStart = !loadedThisPlay)
                // The screen as it was left, for the Load page and the Continue question.
                keepSlotPicture(SaveStates.RESUME)
                Log.i(TAG, "Resume state kept ($size bytes, $keep)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Resume state not kept, the one before stays: $e")
        }
    }

    /**
     * Just before Android pauses the game (Home, sleep, another app on top), while it still runs:
     * its state is taken for the resume state. The wait is short, so leaving stays quick; a state
     * not taken by then is taken when the game runs again, and written then.
     */
    private fun keepResumeBeforePause() {
        // Also when Android makes the screen again: the process ends with the old one (onDestroy).
        if (!Resume.keeps(gameLoaded(), resumeAsking, quitting, failed)) return
        // Back in front only a moment (waking, the bottom screen handing the pad back): the state
        // kept as it left is still where it is.
        if (android.os.SystemClock.uptimeMillis() - resumedAt < RESUMED_QUIET_MS) return
        val taken = CountDownLatch(1)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                keepResume()
            } finally {
                taken.countDown()
            }
        }
        if (!taken.await(PAUSE_RESUME_WAIT_MS, TimeUnit.MILLISECONDS)) Log.i(TAG, "Resume state still being written as the game pauses")
    }

    /**
     * Starts RetroAchievements for the game at [path]: with an account signed in (Settings), for a
     * console RetroAchievements knows, and never for a test play (its unlocks would count on the
     * owner's account).
     */
    private fun startAchievements(path: String) {
        if (testSaves || achievements != null) return
        val account = app.genkan.cheevos.RaAccounts(File(filesDir, app.genkan.cheevos.RaAccounts.FILE)).read() ?: return
        val consoleId = app.genkan.cheevos.RetroAchievements.consoleId(intent.getStringExtra(EXTRA_PLATFORM).orEmpty()) ?: return
        val settings = app.genkan.cheevos.RaSettings(this)
        val hardcore = settings.hardcore()
        // Through RAOfflineProxy when chosen and it runs (softcore only: hardcore goes directly); else RetroAchievements itself, said so.
        val viaProxy = settings.viaProxy()
        val host = if (viaProxy && !hardcore) app.genkan.cheevos.RaOfflineProxy.serverFor(app.genkan.cheevos.RaOfflineProxy.status(this)) else null
        if (viaProxy && hardcore) say("Hardcore: achievements go to RetroAchievements directly (RAOfflineProxy is softcore only)", NOTE_MS)
        else if (viaProxy && host == null) say("RAOfflineProxy isn't running: achievements go to RetroAchievements directly", NOTE_MS)
        val session = app.genkan.cheevos.AchievementsSession(
            account, consoleId,
            app.genkan.cheevos.RetroAchievements.userAgent(app.genkan.BuildConfig.VERSION_NAME, android.os.Build.VERSION.RELEASE),
            say = { text -> runOnUiThread { say(text, NOTE_MS) } },
            host = host,
            cache = app.genkan.cheevos.RetroAchievements.cacheFile(filesDir, romId),
            hardcore = hardcore,
            knownHash = intent.getStringExtra(EXTRA_RA_HASH),
        )
        achievements = session
        lifecycleScope.launch(Dispatchers.IO) {
            if (!session.start(path)) Log.w(TAG, "RetroAchievements didn't start")
        }
    }

    /**
     * Whether this game starts in hardcore: RetroAchievements will run for it (an account, a console
     * it knows, not a test play) with hardcore on. Asked before its session starts.
     */
    private fun hardcoreAtStart(): Boolean =
        !testSaves &&
            app.genkan.cheevos.RetroAchievements.consoleId(intent.getStringExtra(EXTRA_PLATFORM).orEmpty()) != null &&
            app.genkan.cheevos.RaAccounts(File(filesDir, app.genkan.cheevos.RaAccounts.FILE)).read() != null &&
            app.genkan.cheevos.RaSettings(this).hardcore()

    /** Whether hardcore's rules hold now: no Continue, no state loads, no fast-forward. */
    private fun hardcoreRules(): Boolean = achievements?.rulesApply ?: false

    /** The game has drawn: when it was left before with a state kept, it asks Continue or Start. */
    private suspend fun offerResume() {
        if (quitting || failed) return
        // Hardcore starts every game from its start: no Continue (where it was left stays kept).
        val hardcoreSkip = kotlinx.coroutines.withContext(Dispatchers.IO) { if (hardcoreAtStart()) states.savedAt(SaveStates.RESUME) != null else null }
        if (hardcoreSkip != null) {
            if (hardcoreSkip) say("Hardcore: the game starts from the beginning (no Continue)", NOTE_MS)
            return
        }
        val savedAt = kotlinx.coroutines.withContext(Dispatchers.IO) { Resume.offer(states.peek(SaveStates.RESUME)) } ?: return
        val picture = kotlinx.coroutines.withContext(Dispatchers.IO) {
            states.picture(SaveStates.RESUME).takeIf { it.isFile }?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
        }
        resumeAsking = true
        val newer = intent.getStringExtra(EXTRA_NEWER_SAVE)?.let { name -> NewerSave.entries.firstOrNull { it.name == name } }
        resumeHeld = newer == NewerSave.NOT_COPIED
        val discs = kotlinx.coroutines.withContext(Dispatchers.IO) { states.missing(SaveStates.RESUME)?.let(::otherDiscs) }
        askResume(Resume.Question(clock(savedAt), newer, discs = discs), picture)
        Log.i(TAG, "Resume offered: state from ${clock(savedAt)}" + (newer?.let { ", the save is newer ($it)" } ?: "") + (discs?.let { ", not from here: $it" } ?: ""))
    }

    /** Puts [asked] up, in place of the question before it, over the screen as it was left ([picture]). */
    private fun askResume(asked: Resume.Question, picture: android.graphics.Bitmap?) {
        resumeQuestion?.let { root.removeView(it) }
        resumeAsked = asked
        resumePicture = picture
        resumeChoice = asked.choices.first()
        val density = resources.displayMetrics.density
        val width = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val height = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        // As wide as it needs: by default a column's children are as wide as the column, which the
        // picture's width then sets, and the words keep the height they had on fewer lines.
        fun asItNeeds() = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val question = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt())
            setPadding(48, 36, 48, 36)
            addView(TextView(context).apply {
                text = asked.text
                setTextColor(android.graphics.Color.WHITE)
                textSize = 20f
                gravity = android.view.Gravity.CENTER
                maxWidth = minOf((RESUME_WORDS_DP * density).toInt(), width * 4 / 5)
            }, asItNeeds())
            val row = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER
                setPadding(0, 24, 0, 0)
            }
            for (choice in asked.choices) {
                row.addView(TextView(context).apply {
                    text = asked.label(choice)
                    tag = choice
                    textSize = 22f
                    setPadding(40, 16, 40, 16)
                    setOnClickListener { answerResume(choice) }
                })
            }
            addView(row, asItNeeds())
        }
        // The screen as it was left, when it was kept, in the height the words and the choices leave.
        if (picture != null) {
            question.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val below = (16 * density).toInt()
            val left = height - question.measuredHeight - 2 * below
            val wide = minOf(RESUME_PICTURE_DP * density, left * picture.width / picture.height.toFloat()).toInt()
            if (left >= RESUME_PICTURE_LEAST_DP * density) {
                question.addView(
                    android.widget.ImageView(this).apply {
                        setImageBitmap(picture)
                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        contentDescription = "Where you left off"
                    },
                    0,
                    android.widget.LinearLayout.LayoutParams(wide, wide * picture.height / picture.width).apply { bottomMargin = below },
                )
            }
        }
        resumeQuestion = question
        root.addView(question, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        showResumeChoice()
    }

    private fun showResumeChoice() {
        // The choices' row is the question's last child (after its picture, when it has one, and its words).
        val question = resumeQuestion ?: return
        val row = (question.getChildAt(question.childCount - 1) as? ViewGroup) ?: return
        for (i in 0 until row.childCount) {
            val view = row.getChildAt(i) as TextView
            val picked = view.tag == resumeChoice
            view.setTextColor(if (picked) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            view.setBackgroundColor(if (picked) android.graphics.Color.WHITE else android.graphics.Color.TRANSPARENT)
        }
    }

    /** Select is held down while the question is up: Start then quits (Resume.questionKey). */
    private var resumeSelectHeld = false

    /**
     * The pad while the question is up: left and right (D-pad, stick, shoulders) move, a face
     * button or Start picks, and Select+Start quits as it does anywhere else.
     */
    private fun resumeKey(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_SELECT) {
            resumeSelectHeld = event.action == KeyEvent.ACTION_DOWN
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
        when (val key = Resume.questionKey(event.keyCode, resumeSelectHeld)) {
            is Resume.QuestionKey.Move -> moveResume(key.step)
            Resume.QuestionKey.Answer -> answerResume(resumeChoice)
            Resume.QuestionKey.Quit -> quit()
            Resume.QuestionKey.Nothing -> Unit
        }
        return true
    }

    private fun moveResume(step: Int) {
        resumeChoice = resumeAsked?.move(resumeChoice, step) ?: return
        showResumeChoice()
    }

    /** Continue loads the resume state (a failed load leaves the game as it booted, and the state as it is); Start plays on. */
    private fun answerResume(choice: Resume.Choice) {
        if (!resumeAsking) return
        resumeAsked?.next(choice)?.let { return askResume(it, resumePicture) }
        resumeQuestion?.let { root.removeView(it) }
        resumeQuestion = null
        resumePicture = null
        // The play starts with the answer: the question's time isn't play.
        playStartedAt = android.os.SystemClock.uptimeMillis()
        if (choice != Resume.Choice.CONTINUE) {
            keepOverWaiting = choice == Resume.Choice.START_KEPT
            resumeAsking = false
            Log.i(TAG, "Resume: Start" + if (keepOverWaiting) ", this play kept over the state that waits for its disc" else "")
            return
        }
        stateWork = lifecycleScope.launch(Dispatchers.IO) {
            val note = when (val loaded = overSave { mover.hand(SaveStates.RESUME) }) {
                null -> "Couldn't continue: ${unwritten()}"
                is StateMover.Loaded.Done -> {
                    scriptStateLoaded = true
                    continuedThisPlay = true
                    loadedThisPlay = true
                    "Continued from ${clock(loaded.savedAt)}"
                }
                is StateMover.Loaded.Refused -> "Couldn't continue: ${core.displayName} refused the state"
                is StateMover.Loaded.OtherDiscs -> "Couldn't continue: you left it on ${otherDiscs(loaded.disc)}"
                is StateMover.Loaded.DiscNotTaken -> {
                    resumeDiscNotTaken = true
                    "Couldn't continue: ${core.displayName} didn't take ${loaded.disc?.label}"
                }
                is StateMover.Loaded.NotRead -> when (val read = loaded.read) {
                    SaveStates.Read.Empty -> "Couldn't continue: the state is gone"
                    is SaveStates.Read.OtherCore -> "Couldn't continue: it was saved by another core (${read.core})"
                    is SaveStates.Read.Unreadable -> "Couldn't continue: ${read.reason}"
                    else -> "Couldn't continue"
                }
            }
            resumeAsking = false
            Log.i(TAG, "Resume: $note")
            runOnUiThread { say(note, NOTE_MS) }
        }
    }

    /**
     * The system's Back closes what is open on the bottom screen (the manual, in the launcher's
     * process) before it would quit the game: only a first press, never the Back the system makes
     * from an unhandled pad button (FLAG_FALLBACK), and the release of a press that closed
     * something is swallowed so it doesn't quit too. RestrictedApi is lint's false positive, as
     * in HomeActivity.
     */
    /** The D-pad's hat and the left stick move the Continue/Start question's choice while it's up. */
    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        // The pause menu: the hat and the left stick move up and down, once per push.
        if (menuView != null) {
            val y = event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y).takeIf { it != 0f } ?: event.getAxisValue(android.view.MotionEvent.AXIS_Y)
            val step = when {
                y <= -0.5f -> -1
                y >= 0.5f -> 1
                else -> 0
            }
            if (step != 0 && step != menuStickStep) moveMenu(step, repeatCount = 0)
            menuStickStep = step
            return true
        }
        if (resumeQuestion == null) return super.dispatchGenericMotionEvent(event)
        val x = event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X).takeIf { it != 0f } ?: event.getAxisValue(android.view.MotionEvent.AXIS_X)
        val step = when {
            x <= -0.5f -> -1
            x >= 0.5f -> 1
            else -> 0
        }
        if (step != 0 && step != resumeStickStep) moveResume(step)
        resumeStickStep = step
        return true
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val fallback = event.flags and KeyEvent.FLAG_FALLBACK != 0
        if (event.keyCode == KeyEvent.KEYCODE_BACK && backPress.onKey(event.action, event.repeatCount, fallback)) return true
        // The pause menu takes the pad while it's up, Back included (it goes back a page).
        if (menuView != null) return menuKey(event)
        // The Continue/Start question takes the pad while it's up; Back still closes the game.
        if (resumeQuestion != null && event.keyCode != KeyEvent.KEYCODE_BACK) return resumeKey(event)
        return super.dispatchKeyEvent(event)
    }

    /**
     * Asks the launcher's process to close what is open on the bottom screen; true when it did.
     * Waits at most [BOTTOM_BACK_WAIT_MS]: a slow or gone launcher counts as nothing closed, so
     * Back still quits the game. A launcher that answers later may still close the manual, so that
     * one press then both closes it and quits: accepted, as better than Back doing nothing.
     */
    private fun closedOnBottom(): Boolean {
        val h = host ?: return false
        val answer = AtomicBoolean(false)
        val done = CountDownLatch(1)
        Thread {
            answer.set(runCatching { h.bottomBack() }.getOrDefault(false))
            done.countDown()
        }.start()
        return done.await(BOTTOM_BACK_WAIT_MS, TimeUnit.MILLISECONDS) && answer.get()
    }

    /** Select held while Start goes down: save and quit. Seen before the core gets the keys. */
    private fun onPadKey(event: KeyEvent): Boolean {
        // Either stick's click steps the bottom display through what it can show (see [BottomCycle]):
        // on a DS its lower screen, the reader and the manual; elsewhere the reader and the manual.
        // A game that isn't a DS and has no manual keeps its stick clicks.
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_THUMBL || event.keyCode == KeyEvent.KEYCODE_BUTTON_THUMBR) {
            // A PlayStation game's pad has stick clicks of its own: they stay the game's.
            if (!stickCycles) return false
            val lower = lowerScreen
            // No second screen for the reader: the click opens it over the game ([ReaderPlace]).
            if (lower == null && readerHere) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) openReader()
                return true
            }
            val h = host
            val hasManual = h?.let { runCatching { it.hasManual() }.getOrDefault(false) } == true
            if (lower == null && !hasManual) return false
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val manualOpen = h?.let { runCatching { it.manualOpen() }.getOrDefault(false) } == true
                val now = when {
                    lower?.isShowing == true -> BottomCycle.GAME
                    manualOpen -> BottomCycle.MANUAL
                    else -> BottomCycle.READER
                }
                when (BottomCycle.next(now, ds = lower != null, hasManual = hasManual)) {
                    BottomCycle.GAME -> {
                        if (manualOpen) runCatching { h?.setManual(false) }
                        lower?.show()
                    }
                    BottomCycle.READER -> {
                        lower?.hide()
                        if (manualOpen) runCatching { h?.setManual(false) }
                    }
                    BottomCycle.MANUAL -> {
                        lower?.hide()
                        runCatching { h?.setManual(true) }
                    }
                }
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        val verdict = chords.key(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount)
        verdict.started?.let(::startShortcut)
        verdict.ended.forEach(::endShortcut)
        if (verdict.tapSelect) tapSelect(event)
        return verdict.consume
    }

    private fun startShortcut(shortcut: PadChords.Shortcut) {
        when (shortcut) {
            PadChords.Shortcut.MENU -> openMenu()
            PadChords.Shortcut.QUIT -> quit()
            PadChords.Shortcut.SAVE_STATE -> if (stateWork?.isActive != true) stateWork = lifecycleScope.launch(Dispatchers.IO) {
                val into = slot
                if (saveState()) keepSlotPicture(into)
            }
            PadChords.Shortcut.LOAD_STATE -> if (hardcoreRules()) say("Loading a state is off in hardcore", NOTE_MS)
            else if (stateWork?.isActive != true) stateWork = lifecycleScope.launch(Dispatchers.IO) { loadState() }
            PadChords.Shortcut.NEXT_SLOT -> pickSlot(slot + 1)
            PadChords.Shortcut.PREVIOUS_SLOT -> pickSlot(slot - 1)
            PadChords.Shortcut.FAST_FORWARD -> if (hardcoreRules()) say("Fast-forward is off in hardcore", NOTE_MS)
            else if (gameLoaded()) {
                // Muted while it runs: the cheapest way, as the sound would play at the game's speed.
                retroView.audioEnabled = false
                retroView.frameSpeed = fastForward
            }
        }
    }

    private fun endShortcut(shortcut: PadChords.Shortcut) {
        // Let go of R2: back to the menu's fast-forward, on or off.
        if (shortcut == PadChords.Shortcut.FAST_FORWARD && gameLoaded()) applyFastForward()
    }

    /**
     * Changes the disc, or a Disk System disk's side, to the one [asked] for; false when the core
     * won't. A paused or held game runs no frame, so it would see neither the drive open nor a button
     * pressed: the change then waits until it goes on.
     */
    private fun changeDisc(asked: DiscAsked): Boolean {
        val drive = fdsDrive
        // Asked of the core before the lock: that waits for the emulation thread.
        val discIn = drive == null && retroView.getCurrentDisk() == asked.index
        val since = synchronized(discLock) {
            // Another was asked for since: that one is put in.
            if (discLatest !== asked) return true
            val stopped = paused || held
            val settled = discSwap?.isActive != true
            val isIn = drive?.has(asked.index) ?: discIn
            // Asked back to the one in before the game went on: nothing to change. (With a change
            // on its way, what is in isn't known until that one has ended.)
            discAsked = if (stopped) asked.takeUnless { settled && isIn } else null
            // Going on from a pause, onResume sees to it; from a hold, nothing else does.
            if (stopped) {
                if (!paused) runOnUiThread { putAskedDiscIn() }
                return true
            }
            pauses
        }
        if (drive != null) {
            swapFdsSide(drive, asked, since)
            return true
        }
        // The drive stays open a while, as a hand takes one disk out and puts the next in: a game
        // that waits to see it empty (a Disk System one, before the other side) sees that.
        if (!retroView.ejectDisk()) return false
        discGoingIn = asked.index
        discSwap = lifecycleScope.launch(Dispatchers.Default) {
            delay(asked.emptyMs.coerceIn(0, MAX_DISK_OUT_MS).toLong())
            val inserted = retroView.insertDisk(asked.index)
            discGoingIn = -1
            Log.i(TAG, "Disk ${asked.index + 1}: ${if (inserted) "in" else "not taken by the core"}")
        }
        return true
    }

    /** A state loaded brought its own disc: one asked for before isn't put in after it. */
    private fun dropAskedDisc() = synchronized(discLock) {
        discAsked = null
        discLatest = null
    }

    /** Changes the disc asked for while the game was stopped, once it runs again with nothing holding it. */
    private fun putAskedDiscIn() {
        if (discAsked == null) return
        discWait?.cancel()
        discWait = lifecycleScope.launch {
            var from = framesRun
            while (true) {
                delay(SELECT_TAP_MS)
                // Held, the last picture is drawn again and counted, but the core doesn't run.
                if (held || menuOpening || stateWork?.isActive == true) from = framesRun
                else if (framesRun >= from + 2) break
            }
            val asked = discAsked ?: return@launch
            val changed = kotlinx.coroutines.withContext(Dispatchers.Default) { changeDisc(asked) }
            if (!changed) say("This game's disk couldn't be changed", NOTE_MS)
        }
    }

    /**
     * A Disk System game's side changed as FCEUmm has it done, by its own buttons on the first pad
     * (libretro-fceumm's input: R takes the disk out or puts it in, L turns to the next side while
     * it's out): out, the drive left empty a while, turned to the side [asked] for, in. [drive]
     * knows the side in. A pause or a hold on the way (another since the [since]th) loses presses: the
     * core's own state then says where the drive is, and the rest is done once the game goes on.
     */
    private fun swapFdsSide(drive: FdsDrive, asked: DiscAsked, since: Int) {
        // A state loaded meanwhile waits for it, as for any disk ([giveState]).
        val before = discSwap
        discSwap = lifecycleScope.launch {
            if (before?.isActive == true) {
                // Another is asked for now: it ends where it is, and the core's state says where that is.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    before.cancel()
                    before.join()
                }
                drive.loaded(kotlinx.coroutines.withContext(Dispatchers.IO) { retroView.serializeState() })
                if (drive.has(asked.index)) return@launch
            }
            suspend fun press(keyCode: Int): Boolean {
                if (pauses == since) pressForGame(keyCode)
                return pauses == since
            }
            val change = drive.change(asked.index) ?: return@launch
            var seen = !change.out || press(KeyEvent.KEYCODE_BUTTON_R1)
            if (seen) delay(asked.emptyMs.coerceIn(0, MAX_DISK_OUT_MS).toLong())
            repeat(change.turns) { seen = seen && press(KeyEvent.KEYCODE_BUTTON_L1) }
            if (seen && press(KeyEvent.KEYCODE_BUTTON_R1)) {
                Log.i(TAG, "Disk System: side ${asked.index + 1} of ${drive.sides} in")
                return@launch
            }
            drive.loaded(kotlinx.coroutines.withContext(Dispatchers.IO) { retroView.serializeState() })
            if (drive.has(asked.index)) return@launch
            Log.i(TAG, "Disk System: paused before side ${asked.index + 1} was in")
            val goesOn = synchronized(discLock) {
                if (discLatest !== asked) return@launch
                discAsked = asked
                !paused
            }
            if (goesOn) putAskedDiscIn()
        }
    }

    /** A press of [keyCode] on the first pad, held a few frames so the core sees it, and let go. */
    private suspend fun pressForGame(keyCode: Int) {
        retroView.sendKeyEvent(KeyEvent.ACTION_DOWN, keyCode, 0)
        try {
            delay(SELECT_TAP_MS)
        } finally {
            // Let go, and seen so, also when the change is given up for another.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                retroView.sendKeyEvent(KeyEvent.ACTION_UP, keyCode, 0)
                delay(SELECT_TAP_MS)
            }
        }
    }

    /** Select let go with no shortcut used: the game gets its press, held for a few frames so it sees it. */
    private fun tapSelect(event: KeyEvent) {
        if (!gameLoaded()) return
        val port = (event.device?.controllerNumber ?: 0) - 1
        if (port < 0) return
        retroView.sendKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_SELECT, port)
        lifecycleScope.launch {
            delay(SELECT_TAP_MS)
            retroView.sendKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_SELECT, port)
        }
    }

    /** Slots 1 to 4, then the state before the last load; the note says what each holds. */
    private fun pickSlot(next: Int) {
        slot = Math.floorMod(next, SaveStates.SLOTS + 1)
        val name = slotName(slot)
        say(states.savedAt(slot)?.let { "$name · saved ${clock(it)}" } ?: "$name · empty", NOTE_MS)
    }

    private fun slotName(slot: Int) = when (slot) {
        SaveStates.BEFORE_LOAD -> "Before the last load"
        SaveStates.RESUME -> "Where you left off"
        SaveStates.RESUME_BEFORE -> "Where you left off before"
        SaveStates.RESUME_BEFORE_THAT -> "Where you left off before that"
        else -> "Slot $slot"
    }

    /** The game runs at the menu's fast-forward speed when it's on, muted, else as it is. */
    private fun applyFastForward() {
        retroView.frameSpeed = if (fastForwardOn) fastForward else 1
        retroView.audioEnabled = !fastForwardOn
    }

    /** Opens the pause menu, holding the game: on the bottom display, or over the game when there's none. */
    private fun openMenu() {
        if (!gameLoaded() || failed || quitting || resumeQuestion != null || menuView != null || menuOpening) return
        menuOpening = true
        // The menu holds the game now: the popup goes, leaving the hold to the menu.
        popupHolds = false
        popup?.close()
        lifecycleScope.launch {
            gameHold.now(true)
            menuInfo = kotlinx.coroutines.withContext(Dispatchers.IO) { menuInfoNow() }
            menuPage = PauseMenu.Page.MAIN
            menuIndex = 0
            val display = LowerScreen.displayFor(this@CoreActivity)
            if (display != null) {
                menuScreen = PauseMenuScreen(this@CoreActivity, display).apply { show() }
            } else {
                menuOverlay = PauseMenuView(this@CoreActivity).also { root.addView(it, PauseMenuScreen.overlayParams()) }
            }
            menuOpening = false
            drawMenu()
            Log.i(TAG, "Pause menu open")
        }
    }

    /** Closes the pause menu; the game goes on unless [release] is false (a load or a quit does that itself). */
    private fun closeMenu(release: Boolean = true) {
        menuScreen?.dismiss()
        menuScreen = null
        menuOverlay?.let { root.removeView(it) }
        menuOverlay = null
        menuPictures.clear()
        retroView.requestFocus()
        if (release) gameHold.ask(false)
        Log.i(TAG, "Pause menu closed")
    }

    /** What the menu's rows say now: each state's time, fast-forward, the game's graphics and player choices. */
    private fun menuInfoNow(): PauseMenu.Info {
        val slots = (1..SaveStates.SLOTS) + SaveStates.BEFORE_LOAD + SaveStates.RESUME + SaveStates.RESUME_BEFORE + SaveStates.RESUME_BEFORE_THAT
        val tuning = File(filesDir, "tuning")
        val graphics = core.renderers?.let { axis -> axis.renderer(GameGraphics(tuning).choice(romId))?.label ?: "Automatic" }
        val platform = intent.getStringExtra(EXTRA_PLATFORM).orEmpty()
        val playsWith = PlayerChoice.options(platform).takeIf { it.size > 1 }?.let { options ->
            val own = GamePlayers(tuning).choice(romId)
            options.firstOrNull { it.value == own }?.label ?: "Automatic"
        }
        menuPictures.clear()
        return PauseMenu.Info(
            savedAt = slots.mapNotNull { slot -> states.savedAt(slot)?.let { slot to it } }.toMap(),
            fastForward = fastForwardOn,
            graphics = graphics,
            playsWith = playsWith,
            achievements = achievements?.takeIf { it.active }?.achievements(),
            hardcore = achievements?.takeIf { !it.softcoreOnly }?.hardcore,
            hardcoreRules = hardcoreRules(),
            held = heldStates(),
            readerHere = readerHere,
            manual = readerHere && host?.let { runCatching { it.hasManual() }.getOrDefault(false) } == true,
        )
    }

    /** Whether the reader has no screen of its own, so it opens over the game; false when the launcher can't be asked. */
    private fun readerOnPlayer(): Boolean = host?.let { runCatching { it.readerOnPlayer() }.getOrDefault(false) } == true

    /**
     * The reader over the game, in the launcher's process. It covers part of the player, which
     * Android pauses for it: the game holds, and goes on when the reader closes.
     */
    private fun openReader(hit: app.genkan.ocr.ScreenText.Hit? = null, manual: Boolean = false) {
        popup?.close()
        val intent = Intent(this, app.genkan.ReaderPanelActivity::class.java)
        if (manual) intent.putExtra(app.genkan.ReaderPanelActivity.EXTRA_MANUAL, true)
        hit?.let { intent.putExtra(app.genkan.ReaderPanelActivity.EXTRA_TEXT, it.text).putExtra(app.genkan.ReaderPanelActivity.EXTRA_OFFSET, it.offset) }
        runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "No reader over the game: $it") }
    }

    /** The states a play started with a newer save that couldn't be copied doesn't load. */
    private fun heldStates(): Set<Int> = if (resumeHeld) SaveStates.before(thisPlay = keptThisPlay) else emptySet()

    /** A load or a restart is done: the game goes on, unless the menu or the popup came up meanwhile and lets it go itself. */
    private fun letGo() = runOnUiThread {
        if (menuView == null && !menuOpening && !popupHolds) gameHold.ask(false)
    }

    private fun menuRows() = PauseMenu.rows(menuPage, menuInfo, ::clock)

    private fun drawMenu() {
        val view = menuView ?: return
        val rows = menuRows()
        menuIndex = menuIndex.coerceIn(0, rows.size - 1)
        val title = when (menuPage) {
            PauseMenu.Page.MAIN -> "Paused"
            PauseMenu.Page.SAVE -> "Save a state"
            PauseMenu.Page.LOAD -> "Load a state"
            PauseMenu.Page.ACHIEVEMENTS -> "Achievements"
        }
        view.show(title, rows, menuIndex, ::menuPicture, ::menuBadge) { index ->
            menuIndex = index
            pickMenu()
        }
    }

    /** An achievement's badge once kept (a badge not kept yet is fetched as its page opens). */
    private fun menuBadge(url: String): android.graphics.Bitmap? = menuBadges[url] ?: badges.cached(url)
        ?.let { android.graphics.BitmapFactory.decodeFile(it.path) }?.also { menuBadges[url] = it }

    /** Fetches the badges the achievements page shows and isn't keeping yet, then draws it again. */
    private fun fetchBadges() {
        val urls = menuInfo.achievements.orEmpty().map { it.badge }.filter { it.isNotEmpty() && badges.cached(it) == null }.distinct()
        if (urls.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val fetched = urls.count { badges.fetch(it) != null }
            Log.i(TAG, "Badges fetched: $fetched of ${urls.size}")
            if (fetched > 0) runOnUiThread { if (menuView != null && menuPage == PauseMenu.Page.ACHIEVEMENTS) drawMenu() }
        }
    }

    private fun menuPicture(slot: Int): android.graphics.Bitmap? = menuPictures.getOrPut(slot) {
        states.picture(slot).takeIf { it.isFile }?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
    }

    /** The pad while the menu is up: up and down move, the console's A picks, its B goes back, L2 closes. */
    private fun menuKey(event: KeyEvent): Boolean {
        // Keys let go keep the shortcuts' count of what's held (the menu opened on Select + L2).
        if (event.action == KeyEvent.ACTION_UP) chords.key(event.keyCode, false)
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val key = FaceButtons.map(event.keyCode, intent.getBooleanExtra(EXTRA_A_ON_RIGHT, false))
        when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> moveMenu(-1, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_DOWN -> moveMenu(+1, event.repeatCount)
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER ->
                if (event.repeatCount == 0) pickMenu()
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> if (event.repeatCount == 0) menuAction(PauseMenu.Action.Back)
            KeyEvent.KEYCODE_BUTTON_L2 -> if (event.repeatCount == 0) closeMenu()
        }
        return true
    }

    private fun moveMenu(step: Int, repeatCount: Int) {
        menuIndex = PauseMenu.move(menuRows(), menuIndex, step, repeatCount)
        drawMenu()
    }

    private fun pickMenu() {
        val row = menuRows().getOrNull(menuIndex)?.takeIf { it.enabled } ?: return
        menuAction(row.action)
    }

    /** Does what a menu row says. */
    private fun menuAction(action: PauseMenu.Action) {
        if (menuView == null) return
        PauseMenu.pageAfter(menuPage, action)?.let { page ->
            menuPage = page
            menuIndex = 0
            if (page == PauseMenu.Page.ACHIEVEMENTS) fetchBadges()
            return drawMenu()
        }
        when (action) {
            PauseMenu.Action.Continue, PauseMenu.Action.Back -> closeMenu()
            is PauseMenu.Action.Save -> if (stateWork?.isActive != true) stateWork = lifecycleScope.launch(Dispatchers.IO) {
                slot = action.slot
                if (saveState()) keepSlotPicture(action.slot)
                menuInfo = menuInfoNow()
                runOnUiThread { drawMenu() }
            }
            is PauseMenu.Action.Load -> if (stateWork?.isActive != true) {
                closeMenu(release = false)
                stateWork = lifecycleScope.launch(Dispatchers.IO) {
                    // Where the game was left isn't a slot: a state saved next must not go over it.
                    if (action.slot >= SaveStates.BEFORE_LOAD) slot = action.slot
                    loadState(action.slot)
                    letGo()
                }
            }
            PauseMenu.Action.Hardcore -> achievements?.takeIf { !it.softcoreOnly }?.let { session ->
                val on = !session.hardcore
                // As a load: not while a state is being saved or loaded, which the restart would have to wait for.
                if (on && stateWork?.isActive == true) return@let
                lifecycleScope.launch(Dispatchers.IO) { app.genkan.cheevos.RaSettings(this@CoreActivity).setHardcore(on) }
                if (!on) {
                    session.setHardcore(false)
                    menuInfo = menuInfo.copy(hardcore = false, hardcoreRules = false)
                    drawMenu()
                    return@let
                }
                // Hardcore from here: the game starts again, as it must, with fast-forward off.
                closeMenu(release = false)
                fastForwardOn = false
                applyFastForward()
                stateWork = lifecycleScope.launch(Dispatchers.IO) {
                    session.setHardcore(true)
                    retroView.reset()
                    session.gameReset()
                    letGo()
                    runOnUiThread { say("Hardcore on: the game started again", NOTE_MS) }
                }
            }
            PauseMenu.Action.FastForward -> if (!hardcoreRules()) {
                fastForwardOn = !fastForwardOn
                applyFastForward()
                menuInfo = menuInfo.copy(fastForward = fastForwardOn)
                drawMenu()
            }
            PauseMenu.Action.Graphics -> lifecycleScope.launch(Dispatchers.IO) {
                val axis = core.renderers ?: return@launch
                val graphics = GameGraphics(File(filesDir, "tuning"))
                graphics.set(romId, RendererAxes.next(axis, graphics.choice(romId)))
                menuInfo = menuInfoNow()
                runOnUiThread { drawMenu() }
            }
            PauseMenu.Action.PlaysWith -> lifecycleScope.launch(Dispatchers.IO) {
                val players = GamePlayers(File(filesDir, "tuning"))
                players.set(romId, PlayerChoice.gameNext(intent.getStringExtra(EXTRA_PLATFORM).orEmpty(), players.choice(romId)))
                menuInfo = menuInfoNow()
                runOnUiThread { drawMenu() }
            }
            PauseMenu.Action.Quit -> {
                closeMenu(release = false)
                quit()
            }
            PauseMenu.Action.Reader -> {
                closeMenu()
                openReader()
            }
            PauseMenu.Action.Manual -> {
                closeMenu()
                openReader(manual = true)
            }
            PauseMenu.Action.OpenSave, PauseMenu.Action.OpenLoad, PauseMenu.Action.OpenAchievements, PauseMenu.Action.Nothing -> Unit
        }
    }

    /** [SaveStates]' number of discs here: the game's files', or the core's for a file that can hold several. */
    private fun countDiscs(): Int? = discsHere ?: run {
        if (!gameLoaded()) return null
        (app.genkan.launch.LaunchCommandBuilder.discsOf(gameFile) ?: maxOf(1, retroView.getAvailableDisks())).also { discsHere = it }
    }

    private fun otherDiscs(disc: DiscNote): String = disc.missing(countDiscs() ?: 1)

    /** Whether the kept resume state waits for a disc that isn't here: nothing is kept over it. */
    private fun resumeWaits(): Boolean = resumeDiscNotTaken || states.missing(SaveStates.RESUME) != null

    /** The disc in, for a state taken now, or the one going in; null for a game on one, and where the core counts other discs than the files. */
    private fun discNow(): DiscNote? {
        val count = retroView.getAvailableDisks()
        if (count < 2 || count != countDiscs()) return null
        return DiscNote.at(discGoingIn.takeIf { it >= 0 } ?: retroView.getCurrentDisk(), count)
    }

    /**
     * Gives the core [state], with disc [disc] (from 0) in first when the state says which. Only from
     * [stateWork], on a background thread: it waits for a disc going in, which the emulation thread puts in.
     */
    @androidx.annotation.WorkerThread
    private fun giveState(state: ByteArray, disc: Int?): StateMover.Given {
        // A disc on its way in would go into the drive after the state's.
        discSwap?.let { kotlinx.coroutines.runBlocking { it.join() } }
        if (disc == null) {
            if (!retroView.unserializeState(state)) return StateMover.Given.REFUSED
            // The core has the state's side in; its own buttons go on from there.
            fdsDrive?.loaded(state)
            dropAskedDisc()
            return StateMover.Given.DONE
        }
        return when (retroView.unserializeStateWithDisk(state, disc)) {
            GLRetroView.StateWithDisk.LOADED -> {
                dropAskedDisc()
                StateMover.Given.DONE
            }
            GLRetroView.StateWithDisk.REFUSED -> StateMover.Given.REFUSED
            GLRetroView.StateWithDisk.DISK_NOT_TAKEN -> StateMover.Given.NO_DISC
        }
    }

    private fun clock(at: Long): String =
        android.text.format.DateUtils.formatDateTime(this, at, android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)

    /** Saves the game's state into the slot picked; what it held stays as its .bak. True when it saved. */
    private fun saveState(): Boolean {
        if (!gameLoaded()) return false
        if (slot == SaveStates.BEFORE_LOAD) {
            runOnUiThread { say("Pick slot 1 to ${SaveStates.SLOTS} to save into", NOTE_MS) }
            return false
        }
        var saved = false
        val note = try {
            if (mover.keep(slot) == 0) "${core.displayName} can't save its state" else {
                saved = true
                "Saved to slot $slot · ${clock(System.currentTimeMillis())}"
            }
        } catch (e: Exception) {
            Log.w(TAG, "No state saved: $e")
            "Couldn't save to slot $slot: ${e.message}"
        }
        Log.i(TAG, note)
        runOnUiThread { say(note, NOTE_MS) }
        return saved
    }

    /** Keeps the screen as it was, small, as [slot]'s picture for the menu: the newest frame the ring holds. */
    @androidx.annotation.WorkerThread
    private fun keepSlotPicture(slot: Int) {
        val frame = frameRing.latest() ?: return
        runCatching { states.writePicture(slot, slotPicture(frame)) }.onFailure { Log.w(TAG, "No picture for slot $slot: $it") }
    }

    /** A frame as a slot's picture: PNG, at most [SLOT_PICTURE_WIDTH] wide. */
    @androidx.annotation.WorkerThread
    private fun slotPicture(frame: app.genkan.anki.GifEncoder.Frame): ByteArray {
        val full = android.graphics.Bitmap.createBitmap(frame.argb, frame.width, frame.height, android.graphics.Bitmap.Config.ARGB_8888)
        val width = minOf(SLOT_PICTURE_WIDTH, frame.width)
        val small = android.graphics.Bitmap.createScaledBitmap(full, width, maxOf(1, frame.height * width / frame.width), true)
        return java.io.ByteArrayOutputStream().also { small.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /**
     * Runs [load], which puts a state's save RAM, and the cartridge's clock when it has one, in place
     * of the game's; null, with nothing given to the core, when the game's couldn't be written: it's
     * nowhere else, and would be lost.
     */
    private fun overSave(load: () -> StateMover.Loaded): StateMover.Loaded? = saver.whileLoading {
        clockSaver.whileLoading {
            if (saver.problem != null || clockSaver.problem != null) null
            else load().also {
                if (it is StateMover.Loaded.Done) {
                    saver.stateLoaded()
                    clockSaver.stateLoaded()
                }
            }
        }
    }

    private fun unwritten() = "the game's own save isn't written yet" + (saver.problem ?: clockSaver.problem)?.let { " ($it)" }.orEmpty()

    /**
     * Loads [slot], the one picked unless said. The state the game is in goes to [SaveStates.BEFORE_LOAD] first, and the
     * battery save is written if the game changed it; a load that fails leaves the game as it was.
     */
    private fun loadState(slot: Int = this.slot) {
        if (!gameLoaded()) return
        // The last guard: every way to a load comes here.
        if (hardcoreRules()) return runOnUiThread { say("Loading a state is off in hardcore", NOTE_MS) }
        if (slot in heldStates()) return runOnUiThread { say(PauseMenu.NOT_COPIED, NOTE_MS) }
        val name = slotName(slot)
        // Its header first: only a state this core can load goes on to be read.
        val note = when (val peeked = states.peek(slot)) {
            SaveStates.Read.Empty -> "$name is empty"
            is SaveStates.Read.OtherCore -> "Couldn't load $name: it was saved by another core (${peeked.core})"
            is SaveStates.Read.Unreadable -> "Couldn't load $name: ${peeked.reason}"
            else -> {
                save()
                when (val loaded = overSave { mover.load(slot) }) {
                    null -> "Couldn't load $name: ${unwritten()}"
                    is StateMover.Loaded.Done -> {
                        // Where it was left, loaded from the menu: this play carries on from it.
                        if (slot == SaveStates.RESUME) continuedThisPlay = true
                        loadedThisPlay = true
                        // The script forgets what it believed was on screen before its next frame.
                        scriptStateLoaded = true
                        "Loaded $name · saved ${clock(loaded.savedAt)}"
                    }
                    is StateMover.Loaded.Refused -> {
                        if (loaded.back) scriptStateLoaded = true
                        "Couldn't load $name: ${core.displayName} refused it"
                    }
                    is StateMover.Loaded.OtherDiscs -> "Couldn't load $name: it was saved on ${otherDiscs(loaded.disc)}"
                    is StateMover.Loaded.DiscNotTaken -> {
                        if (loaded.back) scriptStateLoaded = true
                        "Couldn't load $name: ${core.displayName} didn't take ${loaded.disc?.label}"
                    }
                    is StateMover.Loaded.NotRead -> when (val read = loaded.read) {
                        is SaveStates.Read.Unreadable -> "Couldn't load $name: ${read.reason}"
                        else -> "Couldn't load $name"
                    }
                }
            }
        }
        Log.i(TAG, note)
        runOnUiThread { say(note, NOTE_MS) }
    }


    /** An asset's text: a RetroArch shader's file for a [ScreenLook]. */
    private fun readAsset(path: String): String = assets.open(path).bufferedReader().use { it.readText() }

    override fun onResume() {
        super.onResume()
        synchronized(discLock) { paused = false }
        // Opened again with no start of its own: the old one's answers can't be used, and only the
        // launcher can look at the saves again.
        if (unsettled) {
            Log.i(TAG, "The player had ended, and no new start came: closed")
            android.widget.Toast.makeText(this, PlayerMessages.START_AGAIN, android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        resumedAt = android.os.SystemClock.uptimeMillis()
        if (host != null) checkReaderPlace()
        putAskedDiscIn()
    }

    override fun onPause() {
        popup?.close()
        save(pausing = true)
        synchronized(discLock) {
            paused = true
            pauses++
        }
        super.onPause()
    }

    /** Memory runs short (or the game left the screen): the popup's page goes if it isn't showing. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (PopupWarm.drops(level) && popup?.dropIfIdle() == true) Log.i(TAG, "Popup page let go (trim level $level)")
    }

    override fun onDestroy() {
        // Closed before it drew (or it drew): not a crash.
        endVulkanStart()
        hints?.close()
        hints = null
        deviceCallback?.let { getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(it) }
        deviceCallback = null
        lowerScreen?.dismiss()
        lowerScreen = null
        unregisterActivityLifecycleCallbacks(pauseWatch)
        achievements?.stop()
        achievements = null
        menuScreen?.dismiss()
        menuScreen = null
        popup?.destroy()
        popup = null
        super.onDestroy()
        if (::core.isInitialized) {
            makeNextStart()
            runCatching { unbindService(connection) }
            // The core can't be loaded again in this process: end it, and the reader sees the game go.
            // Also when Android only takes the screen away: made again here, it would load a second one.
            Process.killProcess(Process.myPid())
        }
    }

    /** The emulation (GL) thread at urgent display priority, or display priority where that isn't allowed; on that thread. */
    private fun raisePriority() {
        val given = listOf(Process.THREAD_PRIORITY_URGENT_DISPLAY, Process.THREAD_PRIORITY_DISPLAY).firstOrNull {
            runCatching { Process.setThreadPriority(it) }.isSuccess && Process.getThreadPriority(Process.myTid()) == it
        }
        Log.i(STATS_TAG, "Emulation thread ${Process.myTid()} priority ${given ?: "unchanged"}")
    }

    /** Moves the game to ladder step [step] as it runs; false when the core can only take it at start. */
    @Synchronized
    private fun moveToStep(step: String): Boolean {
        val ladder = TuningLadders.of(core.tuning) ?: return false
        val next = ladder.step(step) ?: return false
        if (next.id == tuningStep) return true
        // Leaving a step the core reads only at start needs a start too.
        if (!next.live || ladder.step(tuningStep)?.live == false || !::retroView.isInitialized) return false
        retroView.updateVariables(*(ladder.assignment(next.id) - pins.keys).map { (key, value) -> Variable(key, value) }.toTypedArray())
        Log.i(TAG, "Tuning step ${tuningStep} -> ${next.id}, as the game runs")
        tuningStep = next.id
        return true
    }

    /** A learner's [decision]: the step now, and a kept one remembered for the game's next start. */
    private fun learned(decision: TuningLearner.Decision) {
        if (decision.nextStart) {
            // A step the core takes only at start: remembered, and said, since it trades speed for heat.
            Log.i(TAG, "Learning: ${decision.why}")
            if (romId > 0) tuningStore.setOverride(romId, decision.step, "learned: ${decision.why}")
            val label = TuningLadders.of(core.tuning)?.step(decision.step)?.label ?: decision.step
            runOnUiThread { say(PlayerMessages.runningWarm(label), WARM_NOTICE_MS) }
            return
        }
        if (!moveToStep(decision.step)) return
        Log.i(TAG, "Learning: ${decision.why}" + if (decision.keep) ", kept" else "")
        if (decision.keep && romId > 0) tuningStore.setOverride(romId, decision.step, "learned: ${decision.why}")
    }

    /** Asks the display to keep to the game's own rate (60 Hz, not the screen's 120), so frames are paced evenly. */
    private fun keepFrameRate() {
        val rate = contentRate.takeIf { it > 0f } ?: return
        runCatching { retroView.holder.surface.takeIf { it.isValid }?.setFrameRate(rate, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
            .onFailure { Log.w(STATS_TAG, "No frame rate: $it") }
    }

    /** Tells the system the game is loading (it may speed loads up) or being played. */
    private fun gameState(loading: Boolean) {
        runCatching {
            getSystemService(android.app.GameManager::class.java)?.setGameState(
                android.app.GameState(loading, if (loading) android.app.GameState.MODE_NONE else android.app.GameState.MODE_GAMEPLAY_INTERRUPTIBLE),
            )
        }
    }

    /** Each second: how fast the game ran (logged in debug builds, with the CPU's clock and heat). */
    private suspend fun measure() {
        var last = System.nanoTime()
        var loading = switches.gameState
        val threads = ThreadLoad()
        threads.sample(0)
        GenkanTap.frameStats()
        while (true) {
            delay(STATS_EVERY_MS)
            val now = System.nanoTime()
            val v = GenkanTap.frameStats()
            val busy = threads.sample(now - last)
            hints?.let { h -> HintThreads.choose(emulationTid.takeIf { it != 0 }, busy, hintThreads)?.let { hintThreads = it; h.use(it) } }
            val row = stats.add(
                PlayerStats.Sample(
                    runs = v[0], runNanos = v[1], longestNanos = v[2], p95Nanos = v[3], steps = v[4], contentFpsMilli = v[5],
                    elapsedNanos = now - last, scriptNanos = scriptNanos.getAndSet(0), ringNanos = ringNanos.getAndSet(0),
                    busiest = busy.firstOrNull(), gpuBusyPercent = DeviceHeat.gpuBusyPercent(), gpuMhz = DeviceHeat.gpuMhz(),
                    paced = v[6], audioFrames = v[7], sampleRateMilli = v[8], dryReads = v[9],
                ),
            )
            last = now
            if (row != null && contentRate == 0f) {
                // The first second the game ran: its rate is known now.
                contentRate = (v[5] / 1000f).takeIf { it > 0f } ?: DEFAULT_RATE
                if (switches.hints) hints = PerformanceHints(this, (1e9 / contentRate).toLong())
                if (switches.frameRate) runOnUiThread { keepFrameRate() }
            }
            if (row != null && loading) {
                loading = false
                gameState(loading = false)
            }
            // Learning or not, on any step: at the device's limit the player is told.
            if (heat.second(DeviceHeat.hottestCpuC())) {
                Log.i(TAG, "At ${HeatCeiling.LIMIT_C} °C for ${HeatCeiling.WINDOW} s")
                runOnUiThread { say(PlayerMessages.tooHot(HeatCeiling.LIMIT_C), WARM_NOTICE_MS) }
            }
            learner?.let { l ->
                if (row == null) l.paused()
                else l.second(TuningLearner.Second(row.speed, row.busiest?.share, row.gpuBusyPercent, DeviceHeat.hottestCpuC(), DeviceHeat.fastestMhz()))?.let(::learned)
            }
            if (row != null && app.genkan.BuildConfig.DEBUG) {
                Log.i(STATS_TAG, "${row.line()} | cpu ${DeviceHeat.fastestMhz() ?: "?"} MHz, ${DeviceHeat.hottestCpuC() ?: "?"} °C" + if (stats.behind) " | behind" else "")
            }
        }
    }

    companion object {
        private const val TAG = "CoreActivity"
        private const val STATS_TAG = "PlayerStats"
        private const val STATS_EVERY_MS = 1_000L
        /** How long the running-warm notice stays up. */
        private const val WARM_NOTICE_MS = 8_000L
        /** The rate assumed when a core doesn't give its own. */
        private const val DEFAULT_RATE = 60f
        const val EXTRA_ROM = "rom"
        const val EXTRA_ROM_ID = "rom_id"
        /** RomM's RetroAchievements hash, for a file that can't be hashed here (RetroAchievements.knownHash). */
        const val EXTRA_RA_HASH = "ra_hash"
        /** Whether the player learns the game's step as it's played ([TuningLearner]). */
        const val EXTRA_LEARN = "learn"
        /** The core's ladder step to start at (see [GameTuning]); absent, its default. */
        const val EXTRA_TUNING_STEP = "tuning_step"
        /** A test play (TestMode): its saves go to scratch (TestSaves). */
        const val EXTRA_TEST = "test"
        /** The game's save is newer than where it was left ([NewerSave], by name); absent, it's the same one. */
        const val EXTRA_NEWER_SAVE = "newer_save"
        /** The renderer to draw with (CoreDef.renderers); none: the core's default. */
        const val EXTRA_RENDERER = "renderer"
        /** The core options set for the game and its console (OptionPins.encode); absent, none. */
        const val EXTRA_PINS = "pins"
        /** The game goes back to GL: its Vulkan context failed (see [restartOnGl]). */
        const val EXTRA_NO_VULKAN = "no_vulkan"
        /** A Wii game's controller (WiiController, see [GameWiiController]); absent, the core's default. */
        const val EXTRA_WII_CONTROLLER = "wii_controller"
        /** The PS2 game's memory cards (Ps2Cards), by path; the second absent when it has none. */
        const val EXTRA_CARD_1 = "card_1"
        const val EXTRA_CARD_2 = "card_2"
        /** What to say about them as the game starts; absent, nothing. */
        const val EXTRA_CARD_NOTE = "card_note"
        const val EXTRA_PLATFORM = "platform"
        /** The core to play with, by id (CoreDef.id); absent, the platform's. */
        const val EXTRA_CORE = "core"
        /** The [ScreenLook] to draw the game with, by name. */
        const val EXTRA_LOOK = "look"
        /** Whether to ask for a low-latency sound stream (the console's setting); yes when absent. */
        const val EXTRA_LOW_LATENCY = "low_latency"
        /** Whether the device's A is its right button; no (the bottom one) when absent. */
        const val EXTRA_A_ON_RIGHT = "a_on_right"
        /** Whether the left stick also presses the D-pad ([StickDpad]). */
        const val EXTRA_STICK_DPAD = "stick_dpad"
        /** The button map the game plays with ([ButtonMap.encode]); absent for the device's own. */
        const val EXTRA_BUTTONS = "buttons"
        private const val MAX_READ = 64 * 1024
        private const val FRAME_WAIT_MS = 500L
        /** How long Back waits for the launcher to say whether it closed something on the bottom screen. */
        private const val BOTTOM_BACK_WAIT_MS = 300L
        private const val CAPTURE_WAIT_MS = 2_000L
        private const val CAPTURE_CHUNK = 1 shl 20
        /** The most video RAM a capture copies (a PS1's is 1 MB). */
        private const val MAX_VRAM = 4L shl 20
        /** A script's load, waiting for the emulation thread. */
        private const val SCRIPT_LOAD_WAIT_MS = 5_000L
        /** Fewer frames than this is a still, which the card takes as WebP instead. */
        private const val MIN_GIF_FRAMES = 5
        private const val AUDIO_EVERY_MS = 100L
        /** How long a failed load's reason stays up before the player closes. */
        private const val FAIL_SHOW_MS = 5_000L
        /** How long a note (which file of a zip is played) stays up. */
        private const val NOTE_MS = 4_000L
        /** The Continue question's picture width, in dp. */
        private const val RESUME_PICTURE_DP = 360f
        /** With less height than this left for it, the question has no picture. */
        private const val RESUME_PICTURE_LEAST_DP = 60f
        /** How wide the question's words go before they take another line. */
        private const val RESUME_WORDS_DP = 560f
        /** How long a quit waits for the resume state to be taken and written before it closes anyway. */
        private const val QUIT_RESUME_WAIT_MS = 15_000L
        /** How long a pause waits for the resume state to be taken (the game is paused after). */
        private const val PAUSE_RESUME_WAIT_MS = 1_500L
        /** A slot's picture's width at most, in pixels. */
        private const val SLOT_PICTURE_WIDTH = 320
        /** A pause this soon after the game came back has nothing new to keep. */
        private const val RESUMED_QUIET_MS = 5_000L
        /** How often the sound stream is looked at, for the note when it can't play. */
        private const val SOUND_EVERY_MS = 1_000L
        private const val MAX_AUDIO_SAMPLES = 48_000
        private const val SAVE_EVERY_MS = 30_000L
        /** The longest a swap leaves the drive empty. */
        private const val MAX_DISK_OUT_MS = 5_000
        /** How long a lone Select press is held for the game: a few frames, so a core polling once a frame sees it. */
        private const val SELECT_TAP_MS = 80L
        /** A kept frame is enlarged to at least this wide for the reader's OCR. */
        private const val MIN_FRAME_SIDE = 720
        @SuppressLint("ClickableViewAccessibility")
        private val ignoreTouches = View.OnTouchListener { _, _ -> true }
    }
}

/**
 * What the bottom display shows during a game in the built-in player, as the stick click steps it
 * (on consoles without stick clicks of their own, [takesStickClicks]).
 */
enum class BottomCycle {
    /** A DS's lower screen, taking touches for the game. */
    GAME,
    READER,
    MANUAL,
    ;

    companion object {
        /** Consoles whose own pad has no stick clicks; a PlayStation's (DualShock) has. */
        private val NO_STICK_CLICKS = setOf("gb", "gbc", "gba", "snes", "sfam", "nds", "3ds", "psp", "tg16", "turbografx-cd", "saturn", "dc", "n64", "nes", "famicom", "fds", "genesis", "genesis-slash-megadrive", "megadrive")

        /** Whether the stick clicks step the bottom screen for [platform], rather than going to the game. */
        fun takesStickClicks(platform: String): Boolean = platform in NO_STICK_CLICKS

        /**
         * After [now]: on a DS ([ds]), its lower screen, the reader, the manual (when the game has
         * one), and round again; elsewhere the reader and the manual.
         */
        fun next(now: BottomCycle, ds: Boolean, hasManual: Boolean): BottomCycle = when (now) {
            GAME -> READER
            READER -> if (hasManual) MANUAL else if (ds) GAME else READER
            MANUAL -> if (ds) GAME else READER
        }
    }
}

/**
 * What the player does with a system Back: the first press closes the popup over the game
 * ([closedPopup]), else asks [closedOnBottom] (the launcher closes what is open on the bottom
 * screen); when either closed something, that press's repeats and
 * release are taken too, so the same press doesn't also quit. A held press's repeats and the Back
 * the system makes from an unhandled pad button (fallback) never ask. A Back with no key of its own
 * (the gesture) comes to [onBack].
 */
internal class BackPress(
    private val closedPopup: () -> Boolean,
    private val closedOnBottom: () -> Boolean,
    /** The pause menu, when it's up, goes back a page (or closes); its keys come to it by themselves. */
    private val menuBack: () -> Boolean,
) {
    private var taken = false

    /** A Back that no key brought, or that [onKey] passed on: the popup closes, or the menu goes back, else the game closes. */
    fun onBack(quit: () -> Unit) {
        if (!closedPopup() && !menuBack()) quit()
    }

    /** Whether the Back event ([action], [repeatCount], [fallback]) is taken here; false passes it on (and Back quits). */
    fun onKey(action: Int, repeatCount: Int, fallback: Boolean): Boolean {
        if (fallback) return false
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
            taken = closedPopup() || closedOnBottom()
            return taken
        }
        if (action == KeyEvent.ACTION_UP && taken) {
            taken = false
            return true
        }
        return taken
    }
}
