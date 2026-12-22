package app.genkan.core

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import app.genkan.audio.GameAudioRecorder
import app.genkan.manual.PlayManual
import app.genkan.ui.BottomBack
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/** Where the built-in player's process checks in with the reader: its session, and its sound. */
@AndroidEntryPoint
class CoreHostService : Service() {

    @Inject lateinit var player: BuiltInPlayer
    @Inject lateinit var audio: GameAudioRecorder
    @Inject lateinit var manual: PlayManual
    @Inject lateinit var dualScreen: app.genkan.home.DualScreenState
    @Inject lateinit var popup: PlayerPopup

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            ReaderPlace.changes(player.game, dualScreen.status).collect { runCatching { it.readerPlaceChanged() } }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun piped(script: String) = Piped.send(script.encodeToByteArray(), scope)

    private val binder = object : ICoreHost.Stub() {
        override fun attach(session: ICoreSession, romId: Long, coreId: String, look: String, split: Boolean) {
            val core = CoreCatalog.byId(coreId)?.asPlayed(split) ?: return
            player.attach(session, romId, core, ScreenLook.of(look))
        }

        override fun audio(pcm: ByteArray, sampleRate: Int, endMs: Long) {
            audio.feed(pcm, sampleRate, endMs)
        }


        override fun scriptEvents(events: Array<String>) {
            player.scriptEvents(events.map { line -> line.substringBefore('\t').toInt() to line.substringAfter('\t') })
        }

        override fun scriptStateLoaded() {
            player.scriptStateLoaded()
        }

        override fun relaunch(intent: Intent) {
            player.relaunchWhenGone(applicationContext, intent)
        }

        override fun overlayTap(text: String, offset: Int) {
            player.overlayTapped(text, offset)
        }

        override fun hasManual(): Boolean = manual.game.value != null

        override fun manualOpen(): Boolean = manual.open.value != null

        override fun setManual(open: Boolean) {
            runBlocking(Dispatchers.Main) { if (open) manual.show() else manual.hide() }
        }

        override fun readerOnPlayer(): Boolean = ReaderPlace.onPlayer(dualScreen.status.value.mode)

        // Binder threads, not the main one: waiting for the dictionaries here holds nothing else up.
        override fun popupLookup(text: String, offset: Int, turn: Long): ParcelFileDescriptor? = runBlocking { popup.lookUp(text, offset, turn) }?.let(::piped)

        override fun popupAction(kind: String, index: Int, arg: String, entries: Long): ParcelFileDescriptor? = runBlocking { popup.act(kind, index, arg, entries) }?.let(::piped)

        override fun popupMedia(path: String): ParcelFileDescriptor? = runBlocking { popup.media(path) }?.let { Piped.send(it, scope) }

        override fun popupClosed(turn: Long) {
            popup.closed(turn)
        }

        // The bottom screen's viewers live on the main thread, as BottomBack wants.
        override fun bottomBack(): Boolean = runBlocking(Dispatchers.Main) { BottomBack.handle() }
    }

    override fun onBind(intent: Intent): IBinder = binder
}
