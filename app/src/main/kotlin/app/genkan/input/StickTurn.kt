package app.genkan.input

import kotlin.math.abs

/**
 * The right stick pushed left or right, once per push: what turns the library's focused box
 * round. Generous on purpose: a push counts only past [FIRE] (three quarters of the way), and the
 * stick must come back under [REARM] before the next one does, so a resting or drifting stick,
 * or one brushed while reaching for a button, never turns a box.
 */
class StickTurn {
    private var armed = true

    /** The stick's horizontal position now (-1 to 1); true when this is a push that turns the box. */
    fun onAxis(x: Float): Boolean {
        if (!x.isFinite()) return false
        if (armed && abs(x) >= FIRE) {
            armed = false
            return true
        }
        if (abs(x) < REARM) armed = true
        return false
    }

    companion object {
        const val FIRE = 0.75f
        const val REARM = 0.3f
    }
}
