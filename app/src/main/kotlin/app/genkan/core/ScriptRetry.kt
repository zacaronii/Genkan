package app.genkan.core

/**
 * When a script that refused the game is tried again. A script checks the game's code in memory as
 * it loads, and some consoles have that code only after their BIOS has run (a PS1), so "another
 * build" at the start may only mean "not yet": it's tried once a second through the game's first
 * minute, and through a minute after each savestate load. Only a script that still refuses then is
 * not this game's. A cartridge's code is there from the start (its image, CartridgeImage), so its
 * refusal is final at once. Any other refusal (a later runtime, a region the host lacks, a syntax
 * error) is final.
 */
object ScriptRetry {
    const val EVERY_MS = 1_000L
    const val WINDOW_MS = 60_000L

    /** The player's answer when its core hasn't loaded the game yet: a script asked for too early, a slow start's. */
    const val NO_GAME = "no game is running"

    fun anotherBuild(error: String): Boolean = "another build" in error

    /**
     * Whether to try again after [error] at [nowMs], the game having started at [startedMs] and a
     * savestate last loaded at [stateLoadedMs] (null: none since); never for another build when its
     * code is there from the start ([fromStart]: a cartridge). A game not loaded yet is tried
     * through the first minute, whatever the console.
     */
    fun again(error: String, nowMs: Long, startedMs: Long, stateLoadedMs: Long?, fromStart: Boolean = false): Boolean = when {
        error == NO_GAME -> nowMs - startedMs < WINDOW_MS
        else -> !fromStart && anotherBuild(error) && (nowMs - startedMs < WINDOW_MS || (stateLoadedMs != null && nowMs - stateLoadedMs < WINDOW_MS))
    }
}
