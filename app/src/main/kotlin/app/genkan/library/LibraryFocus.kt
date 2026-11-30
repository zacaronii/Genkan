package app.genkan.library

import app.genkan.input.PadKey
import app.genkan.input.Wrap

/**
 * Where the gamepad is in the library: a console, and a game on it. There is no separate place
 * for the console list: up and down (or L1 and R1 on the grid) change console from wherever the
 * focus is. The ViewModel owns it; Compose focus is never used.
 */
data class LibraryFocus(
    val platformIndex: Int = 0,
    val gameIndex: Int = 0,
)

/** Pure focus moves, so navigation can be tested without a screen. */
object LibraryNavigator {

    /** How many games L1 and R1 jump on the shelf. */
    const val JUMP = 10

    /**
     * Returns the new focus, or null when the key is not one the library moves on. [columns] is the
     * grid's row length (ignored on the [LibraryView.SHELF]); [repeatCount] is the key event's own,
     * 0 for a fresh press.
     *
     * The shelf: up and down go through the console list (a fresh press past an end wraps round,
     * a held one stops there: Wrap), left and right through the console's games (faster while held:
     * [ShelfStepper]), L1 and R1 jump [JUMP] games. The grid needs up and down for its rows, so
     * there the D-pad moves in two dimensions and L1 and R1 change console.
     *
     * A console change lands on the console's first game; the ViewModel then puts the focus back
     * on the game it was last on there.
     */
    fun onKey(
        focus: LibraryFocus,
        key: PadKey,
        platformCount: Int,
        gameCount: Int,
        columns: Int,
        view: LibraryView = LibraryView.SHELF,
        repeatCount: Int = 0,
    ): LibraryFocus? = if (view == LibraryView.SHELF) {
        when (key) {
            PadKey.UP -> switchPlatform(focus, -1, platformCount, repeatCount)
            PadKey.DOWN -> switchPlatform(focus, 1, platformCount, repeatCount)
            PadKey.LEFT -> moveGame(focus, -ShelfStepper.step(repeatCount), gameCount)
            PadKey.RIGHT -> moveGame(focus, ShelfStepper.step(repeatCount), gameCount)
            PadKey.L1 -> moveGame(focus, -JUMP, gameCount)
            PadKey.R1 -> moveGame(focus, JUMP, gameCount)
            else -> null
        }
    } else {
        val cols = columns.coerceAtLeast(1)
        when (key) {
            PadKey.L1 -> switchPlatform(focus, -1, platformCount, repeatCount)
            PadKey.R1 -> switchPlatform(focus, 1, platformCount, repeatCount)
            PadKey.LEFT -> if (focus.gameIndex % cols == 0) focus else moveGame(focus, -1, gameCount)
            PadKey.RIGHT -> moveGame(focus, 1, gameCount)
            PadKey.UP -> if (focus.gameIndex >= cols) moveGame(focus, -cols, gameCount) else focus
            // Down lands on the last game when the row below is shorter; no row below, no move.
            PadKey.DOWN ->
                if (gameCount > 0 && focus.gameIndex / cols < (gameCount - 1) / cols) moveGame(focus, cols, gameCount) else focus
            else -> null
        }
    }

    /** [focus] moved [delta] games along a console of [gameCount], held at its ends. */
    private fun moveGame(focus: LibraryFocus, delta: Int, gameCount: Int): LibraryFocus =
        if (gameCount == 0) focus else focus.copy(gameIndex = (focus.gameIndex + delta).coerceIn(0, gameCount - 1))

    private fun switchPlatform(focus: LibraryFocus, delta: Int, platformCount: Int, repeatCount: Int): LibraryFocus {
        if (platformCount == 0) return focus
        val next = Wrap.step(focus.platformIndex, platformCount, delta, repeatCount)
        return if (next == focus.platformIndex) focus else LibraryFocus(platformIndex = next, gameIndex = 0)
    }
}

/**
 * How far one key event moves along the shelf. A tap moves one case; holding the D-pad sends
 * repeats about 20 times a second, and after a while each repeat skips more than one, so a long
 * shelf can be crossed without waiting.
 */
object ShelfStepper {
    /** Repeats (about 50 ms apart) held before each repeat moves two cases. */
    const val FAST_AFTER = 10
    /** Repeats held before each repeat moves four cases. */
    const val FASTER_AFTER = 30

    /** Cases to move for a key event with this [repeatCount] (0 for the first press). */
    fun step(repeatCount: Int): Int = when {
        repeatCount >= FASTER_AFTER -> 4
        repeatCount >= FAST_AFTER -> 2
        else -> 1
    }
}

/**
 * The game the focus is on in each console, by game id: kept as the focus moves, so coming back
 * to a console lands on its game, and a console's list changing under the focus (a sync, a sort
 * or filter, a download or play finishing) keeps it on the same game rather than the same place.
 */
class FocusMemory {
    private val last = HashMap<Long, Long>()

    /** The focus is on [games]' game at [index] in console [platformId]: remember it. */
    fun note(platformId: Long, games: List<GameEntity>, index: Int) {
        games.getOrNull(index)?.let { last[platformId] = it.id }
    }

    /** The focus is to go to [gameId] in console [platformId] (a jump from the quick menu), once its games are in. */
    fun remember(platformId: Long, gameId: Long) {
        last[platformId] = gameId
    }

    /**
     * Where the focus goes in console [platformId]'s [games] as they now are: on the game
     * remembered there, or, when it has gone (or none is), [index] held within the list.
     */
    fun place(platformId: Long, games: List<GameEntity>, index: Int): Int {
        if (games.isEmpty()) return 0
        val remembered = last[platformId]?.let { id -> games.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        return remembered ?: index.coerceIn(0, games.size - 1)
    }
}
