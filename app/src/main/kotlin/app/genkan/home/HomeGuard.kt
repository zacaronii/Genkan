package app.genkan.home

/**
 * Whether Genkan has lost Home: another app holds the home role (a launcher opened from somewhere,
 * the Thor's own taking it as it starts). Then Home brings that app up on the top screen, not
 * Genkan, and the bottom screen shouldn't go on as if it were still Genkan's.
 */
object HomeGuard {
    /** How often the bottom screen checks while it's showing. */
    const val CHECK_MS = 3_000L

    /** Lost when the device has the role at all ([available]) and Genkan doesn't hold it ([held]). */
    fun lost(available: Boolean, held: Boolean): Boolean = available && !held
}
