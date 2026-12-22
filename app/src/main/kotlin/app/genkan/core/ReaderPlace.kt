package app.genkan.core

import app.genkan.home.DualScreenStatus
import app.genkan.home.ScreenMode
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/**
 * Where the reader is during a game in the built-in player. With a second screen it has that
 * screen (LowerActivity). Without one (one screen, or the second one off or handed back) it opens
 * as a panel over the game (ReaderPanelActivity), and the game is paused while it's open.
 */
object ReaderPlace {
    /** Whether the reader opens over the game: it has no screen of its own in [mode]. */
    fun onPlayer(mode: ScreenMode): Boolean = mode == ScreenMode.SINGLE

    /** How long the screens stay as they are before the player hears of it: the companion made again is no change. */
    const val SETTLED_MS = 500L

    /**
     * The running player's session each time it should ask again where the reader is: once after it
     * attaches, and whenever that changes. A launcher that restarts under a game knows of no second
     * screen until the companion is placed again, which can be after the player has asked.
     */
    @OptIn(FlowPreview::class)
    fun changes(game: Flow<CoreGame?>, status: Flow<DualScreenStatus>): Flow<ICoreSession> =
        combine(
            game.map { it?.session }.distinctUntilChanged(),
            status.map { onPlayer(it.mode) }.distinctUntilChanged(),
        ) { session, onPlayer -> session to onPlayer }
            .debounce(SETTLED_MS)
            .distinctUntilChanged()
            .map { it.first }
            .filterNotNull()

    /** Whether a panel opened [forManual] was made again without it: neither [open] nor [fetching], as after the launcher's process ended. */
    fun manualLost(forManual: Boolean, open: Boolean, fetching: Boolean): Boolean = forManual && !open && !fetching

    /** The share of the screen's height the panel takes, from the top: the game's message window, mostly low, stays in sight. */
    const val PANEL_SHARE = 0.5f
}
