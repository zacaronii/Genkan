// The default-display placement check is adapted from Argosy Launcher (GPL-3.0) @ 3480817:
// app/src/main/kotlin/com/nendo/argosy/hardware/SecondaryHomeActivity.kt
package app.genkan

import android.Manifest
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import app.genkan.capture.CaptureConsentActivity
import app.genkan.hardware.FocusDirectorActivity
import app.genkan.hardware.RefocusGate
import app.genkan.home.DualScreenState
import app.genkan.home.HomeAppComponent
import app.genkan.home.HomeGuard
import app.genkan.ui.HomeLostNotice
import android.app.role.RoleManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import app.genkan.ui.GenkanTheme
import app.genkan.ui.EdgeFrame
import app.genkan.ui.CompanionMode
import app.genkan.ui.GameDetailsScreen
import app.genkan.ui.GameDetailsViewModel
import app.genkan.ui.LookupManual
import app.genkan.ui.PlayManualLayer
import app.genkan.ui.ReaderLookPicker
import app.genkan.ui.ReaderScreen
import app.genkan.ui.ReaderViewModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

private const val TAG = "LowerActivity"

/**
 * Wait after the companion comes to the front before handing focus back: its window was just
 * added, and removing FocusDirector's within ~400 ms of that crashes the Thor (T5).
 */
private const val RESUME_REFOCUS_MS = 600L

/**
 * Bottom screen: the reading companion. Started by the OS through SECONDARY_HOME once Genkan
 * is the default home. Never finish() it to get rid of it; [DualScreenState.releaseLower]
 * disables the component instead (T1).
 */
@AndroidEntryPoint
class LowerActivity : ComponentActivity() {

    @Inject lateinit var dualScreen: DualScreenState

    private val reader: ReaderViewModel by viewModels()
    private val details: GameDetailsViewModel by viewModels()
    private val headphones: app.genkan.ui.HeadphonesViewModel by viewModels()
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        reader.onAudioPermission(granted)
    }

    private val handler = Handler(Looper.getMainLooper())

    /** Another app has become the home app (HomeGuard): the notice covers the reader. */
    private val homeLost = MutableStateFlow(false)
    private val refocusGate = RefocusGate()
    private val refocus = Runnable {
        refocusGate.markLaunched(SystemClock.uptimeMillis())
        FocusDirectorActivity.launchOnDisplay(this, Display.DEFAULT_DISPLAY)
    }

    private val ownDisplayId: Int get() = display.displayId

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (releaseIfOnDefaultDisplay()) return
        dualScreen.onLowerPlaced(ownDisplayId)
        // Controller input follows the focused screen (T3). A window that can't take focus
        // still gets touches, and touching it leaves focus where it was, so a tap on the bottom
        // screen no longer pulls the pad away from the top one. Handing focus back after each
        // tap launched a window over the game instead, and PPSSPP paused and redrew for it.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)

        // Taps on the text over the game, also while this screen shows a game's details.
        lifecycleScope.launch { reader.lookUpTaps() }

        // While showing: still Genkan's home? Another launcher can take the role as it opens.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val roles = getSystemService(RoleManager::class.java)
                    val lost = roles != null && HomeGuard.lost(roles.isRoleAvailable(RoleManager.ROLE_HOME), roles.isRoleHeld(RoleManager.ROLE_HOME))
                    if (lost != homeLost.value) Log.i(TAG, if (lost) "Another app holds the home role" else "Genkan holds the home role")
                    homeLost.value = lost
                    delay(HomeGuard.CHECK_MS)
                }
            }
        }

        // Drawn to the edges; EdgeFrame keeps the content clear of the bars.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            GenkanTheme { EdgeFrame {
                val lost by homeLost.collectAsStateWithLifecycle()
                if (lost) {
                    HomeLostNotice(onMakeHome = ::makeHomeAgain, onClose = { dualScreen.releaseLower() })
                    return@EdgeFrame
                }
                val mode by details.mode.collectAsStateWithLifecycle()
                val canShowDetails by details.canShowDetails.collectAsStateWithLifecycle()
                when (mode) {
                    CompanionMode.DETAILS -> GameDetailsScreen(
                        details,
                        onShowReader = details::showReader,
                        onOpenApps = ::openAppsOnTop,
                        onOpenSortView = ::openSortViewOnTop,
                        // A tap on a word in the manual looks it up, counted for the game shown.
                        manualView = { file, close ->
                            val game by details.details.collectAsStateWithLifecycle()
                            val shown = game?.focus?.game
                            LookupManual(file, reader, onClose = close, gameKey = shown?.id?.let { "game:$it" }, gameTitle = shown?.name)
                        },
                    )
                    CompanionMode.READER -> Box(Modifier.fillMaxSize()) {
                        ReaderScreen(
                            viewModel = reader,
                            onAskCaptureConsent = { startActivity(Intent(this@LowerActivity, CaptureConsentActivity::class.java)) },
                            onAskAudioPermission = { audioPermission.launch(Manifest.permission.RECORD_AUDIO) },
                            onShowGame = details::showDetails.takeIf { canShowDetails },
                            headphones = headphones,
                        )
                        // The playing game's manual, over the reader; its words look up through it.
                        PlayManualLayer(reader.manual, reader)
                        // The looks to try while playing, over the reader.
                        ReaderLookPicker(reader)
                    }
                }
            } }
        }
    }

    /**
     * Re-reported on every resume, not only in onCreate: when the screens sleep the bottom
     * display reads as off and [DualScreenState.refresh] forgets the companion, and the launcher
     * then restarts it on wake. That brings this same instance back, so onCreate never runs.
     */
    /** Asks for the home role again, as the setup screen's "Enable Genkan as Home" does. */
    /**
     * The bottom screen's "Apps": the drawer opens on the top screen, with Genkan's home brought
     * to the front there first, so it never opens behind an emulator or another app.
     */
    private fun openAppsOnTop() {
        details.openApps()
        bringHomeForward()
    }

    /** The bottom screen's "Sort & view": the library's panel, on the top screen with home brought to the front. */
    private fun openSortViewOnTop() {
        details.openSortView()
        bringHomeForward()
    }

    /** Genkan's home to the front on the top screen, over whatever app is there. */
    private fun bringHomeForward() {
        val home = Intent(this, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { startActivity(home, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()) }
            .onFailure { Log.w(TAG, "Couldn't bring home to the front: $it") }
    }

    private fun makeHomeAgain() {
        HomeAppComponent.setEnabled(this, true)
        val roles = getSystemService(RoleManager::class.java) ?: return
        runCatching { startActivity(roles.createRequestRoleIntent(RoleManager.ROLE_HOME)) }
            .onFailure { Log.w(TAG, "No home role request: $it") }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        dualScreen.onLowerPlaced(ownDisplayId)
        // Coming to the front (Home, wake, a respawn) still moves the focused screen down here,
        // where no window can take the pad, so hand it back to the top one.
        handler.removeCallbacks(refocus)
        handler.postDelayed(refocus, maxOf(RESUME_REFOCUS_MS, refocusGate.delayFor(SystemClock.uptimeMillis())))
    }

    override fun onPause() {
        handler.removeCallbacks(refocus)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refocus)
        if (!isChangingConfigurations) dualScreen.onLowerGone(ownDisplayId)
        super.onDestroy()
    }

    /**
     * The companion is only ever placed on the secondary display, so landing on the default one
     * means the OS refused that placement (T2). Left running it would cover the launcher and be
     * relaunched in a loop, so release the component and drop to single-screen instead.
     */
    private fun releaseIfOnDefaultDisplay(): Boolean {
        if (ownDisplayId != Display.DEFAULT_DISPLAY) return false
        Log.w(TAG, "Companion placed on the default display; falling back to single-screen")
        dualScreen.onLowerPlaced(Display.DEFAULT_DISPLAY)
        dualScreen.releaseLower()
        finish()
        return true
    }
}
