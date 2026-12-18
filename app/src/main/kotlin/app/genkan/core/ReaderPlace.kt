package app.genkan.core

import app.genkan.home.ScreenMode

/**
 * Where the reader is during a game in the built-in player. With a second screen it has that
 * screen (LowerActivity). Without one (one screen, or the second one off or handed back) it opens
 * as a panel over the game (ReaderPanelActivity), and the game is paused while it's open.
 */
object ReaderPlace {
    /** Whether the reader opens over the game: it has no screen of its own in [mode]. */
    fun onPlayer(mode: ScreenMode): Boolean = mode == ScreenMode.SINGLE

    /** The share of the screen's height the panel takes, from the top: the game's message window, mostly low, stays in sight. */
    const val PANEL_SHARE = 0.5f
}
