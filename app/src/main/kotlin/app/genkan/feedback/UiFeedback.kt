package app.genkan.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import app.genkan.library.LibraryViewSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The home screen's sounds and haptics: [play] a [Cue]. Each has its own off switch in Settings
 * (sounds off and haptics on to begin with), and nothing plays unless the home screen is in front
 * ([foreground]), so a game or another app is never interrupted.
 *
 * The sounds are made in code (UiSounds), written once to files and loaded into a SoundPool the
 * first time sounds are on, so a held D-pad's ticks never wait on a decoder. The haptics are
 * Android's own predefined effects; a lighter one doesn't cut off a stronger one still playing.
 */
@Singleton
class UiFeedback @Inject constructor(
    @ApplicationContext private val context: Context,
    settings: LibraryViewSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val soundsOn: StateFlow<Boolean> = settings.uiSounds.stateIn(scope, SharingStarted.Eagerly, false)
    private val hapticsOn: StateFlow<Boolean> = settings.haptics.stateIn(scope, SharingStarted.Eagerly, true)

    /** Whether the home screen is in front; set by its activity. */
    @Volatile var foreground = false

    private val gate = CueGate()
    private var pool: SoundPool? = null
    private val loaded = HashMap<Cue, Int>()
    private val ready = HashSet<Int>()
    private var lastHapticAt = 0L
    private var lastHapticStrength = -1

    private val vibrator: Vibrator? by lazy {
        runCatching { context.getSystemService(VibratorManager::class.java)?.defaultVibrator }.getOrNull()?.takeIf { it.hasVibrator() }
    }

    /** Plays [cue]'s sound and haptic, as far as each is switched on and the gate lets it. */
    @Synchronized
    fun play(cue: Cue) {
        if (!foreground) return
        val sounds = soundsOn.value
        val haptics = hapticsOn.value
        if (!sounds && !haptics) return
        val now = SystemClock.uptimeMillis()
        if (!gate.allow(cue, now)) return
        if (sounds) sound(cue)
        if (haptics) haptic(cue, now)
    }

    private fun sound(cue: Cue) {
        val soundPool = pool ?: load().also { pool = it }
        val id = loaded[cue] ?: return
        // A sound still loading is skipped rather than played late.
        if (id in ready) soundPool.play(id, 1f, 1f, 1, 0, 1f)
    }

    /** The pool, with every cue's sound written (once) and loading. */
    private fun load(): SoundPool {
        val soundPool = SoundPool.Builder()
            .setMaxStreams(6)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .build()
        soundPool.setOnLoadCompleteListener { _, id, status -> if (status == 0) synchronized(this) { ready += id } }
        scope.launch(Dispatchers.IO) {
            val dir = File(context.filesDir, SOUNDS_DIR).apply { mkdirs() }
            for (cue in Cue.entries) {
                runCatching {
                    val file = File(dir, "${cue.name.lowercase()}.wav")
                    if (!file.isFile) file.writeBytes(UiSounds.wav(UiSounds.samples(cue)))
                    val id = soundPool.load(file.path, 1)
                    synchronized(this@UiFeedback) { loaded[cue] = id }
                }.onFailure { Log.w(TAG, "No sound for $cue: $it") }
            }
        }
        return soundPool
    }

    private fun haptic(cue: Cue, now: Long) {
        val vibrator = vibrator ?: return
        if (now - lastHapticAt < HAPTIC_HOLD_MS && cue.strength < lastHapticStrength) return
        lastHapticAt = now
        lastHapticStrength = cue.strength
        val effect = VibrationEffect.createPredefined(effectOf(cue))
        runCatching { vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)) }
    }

    companion object {
        private const val TAG = "UiFeedback"

        /** Where the made sounds are kept; a new version of them goes in a new folder. */
        const val SOUNDS_DIR = "ui-sounds-1"

        /** How long a haptic holds off lighter ones. */
        const val HAPTIC_HOLD_MS = 80L

        /** The predefined haptic for [cue]. */
        fun effectOf(cue: Cue): Int = when (cue) {
            Cue.MOVE, Cue.BACK, Cue.OPEN, Cue.CLOSE -> VibrationEffect.EFFECT_TICK
            Cue.CONSOLE, Cue.SELECT, Cue.FAVOURITE_OFF, Cue.DOWNLOAD_START -> VibrationEffect.EFFECT_CLICK
            Cue.END, Cue.ERROR -> VibrationEffect.EFFECT_HEAVY_CLICK
            Cue.FAVOURITE_ON, Cue.DOWNLOAD_DONE -> VibrationEffect.EFFECT_DOUBLE_CLICK
        }
    }
}
