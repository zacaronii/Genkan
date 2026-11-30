package app.genkan.core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.playerStore: DataStore<Preferences> by preferencesDataStore(name = "player")

/** Whether games the built-in player can run start there instead of in an installed emulator. */
@Singleton
class PlayerSettings @Inject constructor(@ApplicationContext private val context: Context) {

    /** On for a fresh install unless switched off; an updated install keeps what it had ([settleDefault]). */
    val enabled: Flow<Boolean> = context.playerStore.data.map { it[ENABLED] == true }

    suspend fun isEnabled(): Boolean = enabled.first()

    /**
     * Keeps the switch's first value, once: on for a fresh install, off for one updated from a
     * version where it was off unless switched on, so an update changes nothing. A value already
     * kept (switched either way) stays as it is.
     */
    suspend fun settleDefault(freshInstall: Boolean) {
        context.playerStore.edit { prefs -> if (prefs[ENABLED] == null) prefs[ENABLED] = BuiltInDefault.on(freshInstall) }
    }

    suspend fun setEnabled(on: Boolean) {
        context.playerStore.edit { it[ENABLED] = on }
    }

    /** Whether lines missing from memory are saved as Yomikata samples ([app.genkan.memory.TextSamples]). */
    val samples: Flow<Boolean> = context.playerStore.data.map { it[SAMPLES] == true }

    suspend fun samplesEnabled(): Boolean = samples.first()

    suspend fun setSamples(on: Boolean) {
        context.playerStore.edit { it[SAMPLES] = on }
    }

    /**
     * The consoles (platform slugs) whose sound is played without asking for a low-latency stream.
     * Low latency is asked for by default, as before; a device that can't give it gets a plain
     * stream anyway (see the player's sound log).
     */
    val lowLatencyOff: Flow<Set<String>> = context.playerStore.data.map { it[LOW_LATENCY_OFF].orEmpty() }

    suspend fun lowLatency(platform: String): Boolean = platform !in lowLatencyOff.first()

    suspend fun setLowLatency(platform: String, on: Boolean) {
        context.playerStore.edit { prefs ->
            val off = prefs[LOW_LATENCY_OFF].orEmpty()
            prefs[LOW_LATENCY_OFF] = if (on) off - platform else off + platform
        }
    }

    /**
     * Whether the built-in player learns each game's step on its core's ladder as it's played
     * ([TuningLearner]): on unless turned off.
     */
    val learning: Flow<Boolean> = context.playerStore.data.map { it[LEARNING] != false }

    suspend fun learns(): Boolean = learning.first()

    suspend fun setLearning(on: Boolean) {
        context.playerStore.edit { it[LEARNING] = on }
    }

    /** The device's A is its right button (Nintendo layout); no: the bottom one (Xbox layout, as before). */
    val aOnRight: Flow<Boolean> = context.playerStore.data.map { it[A_ON_RIGHT] == true }

    suspend fun setAOnRight(on: Boolean) {
        context.playerStore.edit { it[A_ON_RIGHT] = on }
    }

    /** The consoles (platform slugs) whose A/B and X/Y are swapped from the device's layout. */
    val faceSwapped: Flow<Set<String>> = context.playerStore.data.map { it[FACE_SWAPPED].orEmpty() }

    suspend fun toggleFaceSwap(platform: String) {
        context.playerStore.edit { prefs ->
            val on = prefs[FACE_SWAPPED].orEmpty()
            prefs[FACE_SWAPPED] = if (platform in on) on - platform else on + platform
        }
    }

    /** The consoles whose stick-as-D-pad is turned the other way from its default (CoreDef.dpadOnly). */
    val stickDpadFlipped: Flow<Set<String>> = context.playerStore.data.map { it[STICK_DPAD_FLIPPED].orEmpty() }

    suspend fun toggleStickDpad(platform: String) {
        context.playerStore.edit { prefs ->
            val on = prefs[STICK_DPAD_FLIPPED].orEmpty()
            prefs[STICK_DPAD_FLIPPED] = if (platform in on) on - platform else on + platform
        }
    }

    /** Whether [platform]'s left stick also presses the D-pad: on for a console whose pad has none, unless switched. */
    suspend fun stickAsDpad(platform: String, dpadOnly: Boolean): Boolean = StickDpad.on(dpadOnly, platform in stickDpadFlipped.first())

    /** Whether [platform]'s game is played with A on the right ([FaceButtons.aOnRight]). */
    /**
     * What plays each console, by platform: a built-in core's id, or CoreCatalog.EXTERNAL for its
     * emulator app. A console not in it plays on its first core (CoreCatalog.forPlatform).
     */
    val coreChoice: Flow<Map<String, String>> = context.playerStore.data.map { prefs ->
        prefs[CORE_CHOICE].orEmpty().mapNotNull { entry -> entry.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    }

    /** Plays [platform]'s games with [choice] (a core id, or CoreCatalog.EXTERNAL); null, its first core again. */
    suspend fun setCoreChoice(platform: String, choice: String?) {
        context.playerStore.edit { prefs ->
            val others = prefs[CORE_CHOICE].orEmpty().filterNot { it.startsWith("$platform=") }.toSet()
            prefs[CORE_CHOICE] = if (choice == null) others else others + "$platform=$choice"
        }
    }

    suspend fun aOnRight(platform: String): Boolean = FaceButtons.aOnRight(aOnRight.first(), platform in faceSwapped.first())

    private companion object {
        val A_ON_RIGHT = booleanPreferencesKey("a_on_right")
        val CORE_CHOICE = stringSetPreferencesKey("core_choice")
        val FACE_SWAPPED = stringSetPreferencesKey("face_swapped")
        val STICK_DPAD_FLIPPED = stringSetPreferencesKey("stick_dpad_flipped")
        val LOW_LATENCY_OFF = stringSetPreferencesKey("low_latency_off")
        val ENABLED = booleanPreferencesKey("enabled")
        val SAMPLES = booleanPreferencesKey("yomikata_samples")
        val LEARNING = booleanPreferencesKey("learning")
    }
}

/** The built-in player switch's first value, kept once ([PlayerSettings.settleDefault]). */
object BuiltInDefault {
    /** On for a fresh install; off for one updated from a version where it was off until switched on. */
    fun on(freshInstall: Boolean): Boolean = freshInstall

    /** Whether the app has never been updated since it was installed: an install, not an update. */
    fun isFreshInstall(firstInstallTime: Long, lastUpdateTime: Long): Boolean = firstInstallTime == lastUpdateTime
}

/** Stick as D-pad: a console's default (its pad has no stick), turned the other way when switched. */
object StickDpad {
    fun on(dpadOnly: Boolean, flipped: Boolean): Boolean = dpadOnly != flipped
}
