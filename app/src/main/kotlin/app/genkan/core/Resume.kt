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

    /** The question's choices, Continue first: the one picked first. */
    enum class Choice { CONTINUE, START }

    /** The choice after a move from [current] ([step] -1 or +1), staying at either end. */
    fun move(current: Choice, step: Int): Choice =
        Choice.entries[(current.ordinal + step).coerceIn(0, Choice.entries.size - 1)]
}
