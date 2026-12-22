package app.genkan

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import app.genkan.capture.CaptureConsentActivity
import app.genkan.core.BuiltInPlayer
import app.genkan.core.ReaderPlace
import app.genkan.home.DualScreenState
import app.genkan.manual.ManualFetch
import app.genkan.ui.GenkanTheme
import app.genkan.ui.HeadphonesViewModel
import app.genkan.ui.PlayManualLayer
import app.genkan.ui.ReaderLookPicker
import app.genkan.ui.ReaderScreen
import app.genkan.ui.ReaderViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The reader over a game in the built-in player, on a device whose reader has no screen of its own
 * ([ReaderPlace]): the same reader as the bottom screen's, sliding down over the top part of the
 * game. A tap on a word on the game opens it with that word looked up; the player's Lines button,
 * a stick click or its pause menu's Reader opens it for the lines read so far. Android pauses the
 * game under it. Back, a stick click or a tap on the game closes it, and the game goes on.
 *
 * The pause menu's Manual opens it on the game's manual instead ([EXTRA_MANUAL]). While a manual
 * is open the panel takes the whole screen, its pages being too small in half of it; a panel
 * opened for the manual closes with it, back to the game.
 */
@AndroidEntryPoint
class ReaderPanelActivity : ComponentActivity() {

    @Inject lateinit var player: BuiltInPlayer
    @Inject lateinit var dualScreen: DualScreenState

    private val reader: ReaderViewModel by viewModels()
    private val headphones: HeadphonesViewModel by viewModels()
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        reader.onAudioPermission(granted)
    }

    /** Opened for the manual (the pause menu's Manual): closing the manual closes the panel too. */
    private var forManual = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        forManual = savedInstanceState?.getBoolean(EXTRA_MANUAL) ?: intent.getBooleanExtra(EXTRA_MANUAL, false)
        if (savedInstanceState == null && forManual) reader.manual.show()
        // Made again in a new process, the manual it was opened for is gone: back to the game.
        else if (ReaderPlace.manualLost(forManual, open = reader.manual.open.value != null, fetching = reader.manual.fetch.value is ManualFetch.Busy)) {
            finish()
            return
        }
        // The whole screen while a manual is open; for one opened from the pause menu, its closing is the panel's.
        lifecycleScope.launch {
            var wasOpen = false
            reader.manual.open.collect { file ->
                if (file == null && wasOpen && forManual) finish() else fitTo(manual = file != null)
                wasOpen = file != null
            }
        }
        // The game ended under it (quit, or its process gone): nothing left to read beside.
        lifecycleScope.launch {
            player.game.first { it == null }
            finish()
        }
        if (savedInstanceState == null) lookUp(intent)
        setContent {
            GenkanTheme {
                Box(Modifier.fillMaxSize()) {
                    ReaderScreen(
                        viewModel = reader,
                        onAskCaptureConsent = { startActivity(Intent(this@ReaderPanelActivity, CaptureConsentActivity::class.java)) },
                        onAskAudioPermission = { audioPermission.launch(Manifest.permission.RECORD_AUDIO) },
                        headphones = headphones,
                    )
                    PlayManualLayer(reader.manual, reader)
                    ReaderLookPicker(reader)
                }
            }
        }
        // After the content: a floating window's size is set back to wrap-content (at a dialog's
        // narrow minimum width) when its decor is made, so a size set before it doesn't hold.
        fitTo(manual = reader.manual.open.value != null)
        window.setGravity(Gravity.TOP)
    }

    /** The panel's height: the top part of the game, or the whole screen for a [manual]. */
    private fun fitTo(manual: Boolean) {
        val height = if (manual) WindowManager.LayoutParams.MATCH_PARENT else (resources.displayMetrics.heightPixels * ReaderPlace.PANEL_SHARE).toInt()
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, height)
    }

    /**
     * However it closes, the manual closes with it: left open, the next Reader would show it instead.
     * Not where the bottom screen came back under the panel: the manual is one for both, and that
     * screen has it open now.
     */
    override fun finish() {
        if (ReaderPlace.onPlayer(dualScreen.status.value.mode)) reader.manual.hide()
        super.finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(EXTRA_MANUAL, forManual)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_MANUAL, false)) {
            forManual = true
            reader.manual.show()
        }
        lookUp(intent)
    }

    /** A word tapped on the game: looked up here, on its line when the backlog has it. */
    private fun lookUp(intent: Intent) {
        val text = intent.getStringExtra(EXTRA_TEXT) ?: return
        reader.lookUpOnScreen(text, intent.getIntExtra(EXTRA_OFFSET, 0))
    }

    /** A stick click closes the panel, as one opened it. RestrictedApi is lint's false positive, as in HomeActivity. */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_THUMBL || event.keyCode == KeyEvent.KEYCODE_BUTTON_THUMBR) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        /** The line and the character tapped on the game, to look up as the panel opens. */
        const val EXTRA_TEXT = "text"
        const val EXTRA_OFFSET = "offset"
        /** Opened on the game's manual (the pause menu's Manual), closing with it. */
        const val EXTRA_MANUAL = "manual"
    }
}
