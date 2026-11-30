package app.genkan.core

/**
 * Resume where you left off, in the built-in player: as a game is left (quit, Home, sleep) its
 * state is kept in its own file ([SaveStates.RESUME]), never in a slot of the player's; when the
 * game starts again it offers Continue (that state) or Start (as it boots), and Start deletes
 * nothing. The state is written whole before it replaces the one before (SaveStates.write), which
 * is kept as its `.bak`.
 */
object Resume {
    /** When the kept state was taken, when [read] (the resume file) is one this core can continue from; else null. */
    fun offer(read: SaveStates.Read): Long? = when (read) {
        is SaveStates.Read.Present -> read.savedAt
        is SaveStates.Read.State -> read.savedAt
        else -> null
    }

    /**
     * Whether leaving now keeps where the game is: it has loaded, its Continue/Start question has
     * been answered (a game left while asking is still where it booted, and the state kept before
     * stays), and it isn't already closing or failed.
     */
    fun keeps(loaded: Boolean, asking: Boolean, quitting: Boolean, failed: Boolean): Boolean =
        loaded && !asking && !quitting && !failed

    /** How a resume state taken now is kept. */
    enum class Keep {
        /** Newest, the kept ones moved along (the oldest let go). */
        ROTATE,
        /** In the newest's place, the others as they are. */
        REPLACE,
        /** Not at all: the kept ones stay as they are. */
        SKIP,
    }

    /** A play shorter than this (from the game's first frame, or the Continue/Start answer) is a short one. */
    const val SHORT_PLAY_MS = 60_000L

    /**
     * How a resume state taken now is kept, so a short play can't push a long one out:
     * - a play that already kept one replaces its own (a pause, then the quit: one rotation a play);
     * - a play of [SHORT_PLAY_MS] or more rotates;
     * - a short play that continued from the newest replaces it (it carries on from it);
     * - a short play that started fresh (Start by mistake, a quick look) keeps nothing, unless
     *   there's no resume state at all.
     */
    fun keepAs(keptThisPlay: Boolean, playedMs: Long, continued: Boolean, hasNewest: Boolean): Keep = when {
        keptThisPlay -> Keep.REPLACE
        playedMs >= SHORT_PLAY_MS || !hasNewest -> Keep.ROTATE
        continued -> Keep.REPLACE
        else -> Keep.SKIP
    }

    /** The question's choices, Continue first: the one picked first. */
    enum class Choice { CONTINUE, START }

    /** The choice after a move from [current] ([step] -1 or +1), staying at either end. */
    fun move(current: Choice, step: Int): Choice =
        Choice.entries[(current.ordinal + step).coerceIn(0, Choice.entries.size - 1)]
}
