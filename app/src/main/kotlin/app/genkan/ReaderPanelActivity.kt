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
 */
@AndroidEntryPoint
class ReaderPanelActivity : ComponentActivity() {

    @Inject lateinit var player: BuiltInPlayer

    private val reader: ReaderViewModel by viewModels()
    private val headphones: HeadphonesViewModel by viewModels()
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        reader.onAudioPermission(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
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
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * ReaderPlace.PANEL_SHARE).toInt())
        window.setGravity(Gravity.TOP)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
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
    }
}
