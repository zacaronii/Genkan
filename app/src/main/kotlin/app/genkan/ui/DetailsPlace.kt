package app.genkan.ui

import app.genkan.home.ScreenMode

/**
 * Where the focused game's details show. With a second screen they're that screen's, beside the
 * library (LowerActivity). With one screen (or the second one off or handed back) they open as a
 * page of their own over the library, on Y.
 */
object DetailsPlace {
    /** Whether the details open as a page over the library: they have no screen of their own in [mode]. */
    fun onPage(mode: ScreenMode): Boolean = mode == ScreenMode.SINGLE
}
