package app.genkan.play

/** The open play, as the Reading page needs it (SessionTracker's; a fake's in tests). */
interface OpenPlays {
    /** The play still open, if any: a test play opens none. */
    suspend fun openPlay(): PlaySessionEntity?

    /** Null while [open] can still be going on; else the time it ended by (PlayKeep.staleEnd). */
    suspend fun staleEnd(open: PlaySessionEntity): Long?

    /** Closes the open play, as of [endBy] (now when null), and starts its upload. True when one was closed. */
    suspend fun endOpen(endBy: Long?): Boolean
}

/** When a play kept open for the Reading page has outlived its game, with nothing to say so. */
object PlayKeep {
    /** With usage access: the game hasn't been in front for this long. A long read, not a whole day. */
    const val UNSEEN_MS = 6 * 60 * 60 * 1000L

    /** Without usage access, nothing says when the game was last in front: the play's whole age. */
    const val UNTRACKED_MS = 12 * 60 * 60 * 1000L

    /**
     * Null while the play started at [startedAt] can still be going on at [now]; else the time it
     * ended by. The device booted at [bootAt] after it started: no game outlives a reboot, so it
     * ended then. Its emulator last left the front at [lastSeen] (null without usage access): gone
     * [UNSEEN_MS] since, it ended then. With nothing to go by, [UNTRACKED_MS] after its start ends it now.
     */
    fun staleEnd(startedAt: Long, now: Long, bootAt: Long, lastSeen: Long?): Long? = when {
        bootAt > startedAt -> bootAt
        lastSeen != null -> lastSeen.takeIf { now - it > UNSEEN_MS }
        now - startedAt > UNTRACKED_MS -> now
        else -> null
    }
}
