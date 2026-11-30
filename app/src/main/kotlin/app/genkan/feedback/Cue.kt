package app.genkan.feedback

/**
 * What just happened on the home screen, for its sound and its haptic. Each has its own short
 * sound (UiSounds) and one of Android's predefined haptics, ranked by [strength] so a lighter one
 * never cuts off a stronger one still playing.
 */
enum class Cue(val strength: Int) {
    /** The focus moved one place: a game, a row, an app. */
    MOVE(0),
    /** Another console. */
    CONSOLE(1),
    /** A press at the end of a list, where nothing moved: the bump. */
    END(2),
    /** A choice made: a game started, a setting changed. */
    SELECT(1),
    /** Back out of something. */
    BACK(0),
    /** A panel or the drawer opened. */
    OPEN(1),
    /** A panel or the drawer closed. */
    CLOSE(0),
    FAVOURITE_ON(2),
    FAVOURITE_OFF(1),
    DOWNLOAD_START(1),
    DOWNLOAD_DONE(2),
    /** Something that couldn't be done. */
    ERROR(2),
}

/**
 * Which cues play, and when: pure, so the rules are tested without a speaker. A move plays at most
 * once every [MOVE_GAP_MS], so a held D-pad ticks evenly rather than piling up; the end bump plays
 * once, then stays quiet until the focus moves again; everything else plays every time.
 */
class CueGate {
    private var lastMoveAt = Long.MIN_VALUE / 2
    private var bumped = false

    /** Whether [cue] at [nowMs] plays. */
    fun allow(cue: Cue, nowMs: Long): Boolean = when (cue) {
        Cue.END -> if (bumped) false else {
            bumped = true
            true
        }
        Cue.MOVE -> {
            bumped = false
            if (nowMs - lastMoveAt >= MOVE_GAP_MS) {
                lastMoveAt = nowMs
                true
            } else {
                false
            }
        }
        else -> {
            bumped = false
            true
        }
    }

    companion object {
        /** The fewest milliseconds between two move ticks. */
        const val MOVE_GAP_MS = 35L
    }
}
