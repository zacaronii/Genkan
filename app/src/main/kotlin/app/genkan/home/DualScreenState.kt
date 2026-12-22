package app.genkan.home

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.Display
import app.genkan.display.DisplayRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

enum class ScreenMode { SINGLE, DUAL }

data class DualScreenStatus(
    val mode: ScreenMode = ScreenMode.SINGLE,
    /** Display the companion is running on, or null while it is not running. */
    val lowerDisplayId: Int? = null,
    /** The real secondary screen, whether or not the companion is on it. */
    val secondaryDisplayId: Int? = null,
    val isDefaultHome: Boolean = false,
    val homeAliasEnabled: Boolean = false,
    val companionEnabled: Boolean = true,
    /**
     * Fallback latch: false once the OS has refused to place the companion on the secondary
     * display (T2). Cleared only by [DualScreenReducer.reprobe].
     */
    val secondaryUsable: Boolean = true,
    /**
     * The device has a second real screen, on or off, whatever [mode] says: [mode] is DUAL only
     * once the companion is placed, which a restart, a sleeping lower screen or an emulator that
     * took it holds back.
     */
    val secondScreenPresent: Boolean = false,
)

/** Pure state transitions, kept apart from Android so they can be unit tested. */
object DualScreenReducer {

    fun onLowerPlaced(status: DualScreenStatus, displayId: Int): DualScreenStatus =
        if (displayId == Display.DEFAULT_DISPLAY) {
            status.copy(
                mode = ScreenMode.SINGLE,
                lowerDisplayId = null,
                companionEnabled = false,
                secondaryUsable = false,
            )
        } else {
            status.copy(mode = ScreenMode.DUAL, lowerDisplayId = displayId)
        }

    fun onLowerGone(status: DualScreenStatus, displayId: Int): DualScreenStatus =
        if (status.lowerDisplayId == displayId) {
            status.copy(mode = ScreenMode.SINGLE, lowerDisplayId = null)
        } else {
            status
        }

    fun onReleased(status: DualScreenStatus): DualScreenStatus =
        status.copy(mode = ScreenMode.SINGLE, lowerDisplayId = null, companionEnabled = false)

    /**
     * The display the companion should be started on, or null: it's running already, Genkan
     * isn't home, the bottom screen was handed back, or the OS has refused to place it there.
     */
    fun companionTarget(status: DualScreenStatus): Int? {
        if (!status.isDefaultHome || !status.companionEnabled || !status.secondaryUsable) return null
        if (status.lowerDisplayId != null) return null
        return status.secondaryDisplayId
    }

    fun reprobe(status: DualScreenStatus): DualScreenStatus =
        status.copy(secondaryUsable = true, companionEnabled = true)

    fun withEnvironment(
        status: DualScreenStatus,
        isDefaultHome: Boolean,
        homeAliasEnabled: Boolean,
        companionEnabled: Boolean,
        secondaryDisplayId: Int?,
        secondScreenPresent: Boolean = secondaryDisplayId != null,
    ): DualScreenStatus {
        val lowerStillThere = status.lowerDisplayId != null && status.lowerDisplayId == secondaryDisplayId
        return status.copy(
            isDefaultHome = isDefaultHome,
            homeAliasEnabled = homeAliasEnabled,
            companionEnabled = companionEnabled,
            secondaryDisplayId = secondaryDisplayId,
            secondScreenPresent = secondScreenPresent || secondaryDisplayId != null,
            mode = if (lowerStillThere) ScreenMode.DUAL else ScreenMode.SINGLE,
            lowerDisplayId = status.lowerDisplayId.takeIf { lowerStillThere },
        )
    }
}

/**
 * The single source of truth for the two screens. Both activities read [status]; neither keeps
 * its own copy of "is the companion up".
 */
@Singleton
class DualScreenState @Inject constructor(
    @ApplicationContext private val context: Context,
    private val displays: DisplayRepository,
) {
    private val _status = MutableStateFlow(DualScreenStatus())
    val status: StateFlow<DualScreenStatus> = _status.asStateFlow()

    fun refresh() = _status.update {
        DualScreenReducer.withEnvironment(
            it,
            isDefaultHome = SecondaryHomeComponent.isDefaultHome(context),
            homeAliasEnabled = HomeAppComponent.isEnabled(context),
            companionEnabled = SecondaryHomeComponent.isEnabled(context),
            secondaryDisplayId = displays.secondaryDisplayId(),
            secondScreenPresent = displays.hasSecondScreen(),
        )
    }

    fun onLowerPlaced(displayId: Int) = _status.update { DualScreenReducer.onLowerPlaced(it, displayId) }

    fun onLowerGone(displayId: Int) = _status.update { DualScreenReducer.onLowerGone(it, displayId) }

    /** Hands the bottom screen back to the system (T1). */
    fun releaseLower() {
        SecondaryHomeComponent.setEnabled(context, false)
        _status.update(DualScreenReducer::onReleased)
    }

    fun reprobe() {
        SecondaryHomeComponent.setEnabled(context, true)
        _status.update(DualScreenReducer::reprobe)
    }

    /**
     * Android starts SECONDARY_HOME by itself only when it next sends Home to that display
     * (boot, display added), so a stock secondary launcher already running keeps the screen
     * when the companion is gone (Genkan stopped or updated). Starts the companion there
     * directly; true if it was started. If the OS puts it on the default display instead,
     * LowerActivity latches single-screen and this stops retrying.
     */
    fun startCompanionIfMissing(from: Context = context): Boolean {
        val target = DualScreenReducer.companionTarget(_status.value) ?: return false
        Log.d(TAG, "Starting companion on display $target")
        val intent = Intent(from, app.genkan.LowerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        from.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(target).toBundle())
        return true
    }

    /**
     * Before an emulator app starts: the companion on the bottom screen, waited for up to
     * [timeoutMs]. It takes no focus, so a touch on the bottom screen leaves the pad with the
     * game on the top one; a stock secondary launcher there instead takes focus at the first
     * touch, and the pad's buttons go to it.
     */
    suspend fun ensureCompanion(timeoutMs: Long = COMPANION_WAIT_MS) {
        refresh()
        if (!startCompanionIfMissing()) return
        val placed = withTimeoutOrNull(timeoutMs) { status.first { it.lowerDisplayId != null || !it.secondaryUsable } }
        if (placed == null) Log.w(TAG, "The companion wasn't placed in ${timeoutMs} ms; launching anyway")
    }

    private companion object {
        const val TAG = "DualScreenState"
        const val COMPANION_WAIT_MS = 1_500L
    }
}
