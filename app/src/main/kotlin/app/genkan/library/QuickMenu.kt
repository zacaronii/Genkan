package app.genkan.library

import kotlin.random.Random

/**
 * The quick menu (L3): a short list of ways to a game, over the library. Pure, so what it offers
 * and what a roll picks are tested without a screen.
 */
object QuickMenu {

    enum class Item(val label: String) {
        RANDOM("Random game"),
        RANDOM_HERE("Random game on this device"),
        RECENT("Continue playing"),
        FAVOURITES("Favourites"),
        MOST_PLAYED("Most played"),
        /** On one screen, where the reader has no screen of its own: the focused game's lines. */
        LINES("Lines"),
        DELETE("Delete download"),
        /** On one screen, where Y opens the details instead. */
        SYNC("Sync now"),
    }

    /** Which page is up: the list of [Item]s, or the most played games. */
    enum class Page { MAIN, MOST_PLAYED }

    /** How many games "Most played" lists. */
    const val MOST_PLAYED_COUNT = 10

    /**
     * What the menu offers now: a random game when the console has more than one ([games]), one on
     * this device when more than one is ([installed]): a roll of one could only land where it is; the two shelves when they're there ([hasRecent],
     * [hasFavourites]), "Most played" when anything has been played ([hasPlayed]), and deleting
     * the focused game's download when it's on this device ([focusedInstalled]), and a sync when
     * Y doesn't start one ([sync]: on one screen, Y opens the details); the focused game's lines
     * where the reader has no screen of its own ([lines]).
     */
    fun items(games: Int, installed: Int, hasRecent: Boolean, hasFavourites: Boolean, hasPlayed: Boolean, focusedInstalled: Boolean, sync: Boolean = false, lines: Boolean = false): List<Item> =
        buildList {
            if (games > 1) add(Item.RANDOM)
            if (installed > 1) add(Item.RANDOM_HERE)
            if (hasRecent) add(Item.RECENT)
            if (hasFavourites) add(Item.FAVOURITES)
            if (hasPlayed) add(Item.MOST_PLAYED)
            if (lines) add(Item.LINES)
            if (focusedInstalled) add(Item.DELETE)
            if (sync) add(Item.SYNC)
        }

    /**
     * A random game's index in [games] (the console's, as shown), only those whose ids are in
     * [allowed] when given, never the [current] one when there's another; null when none qualifies.
     */
    fun roll(games: List<GameEntity>, current: Int, allowed: Set<Long>? = null, random: Random = Random.Default): Int? {
        val candidates = games.indices.filter { allowed == null || games[it].id in allowed }
        val others = candidates.filter { it != current }.ifEmpty { candidates }
        return others.takeIf { it.isNotEmpty() }?.random(random)
    }
}

/**
 * The quick menu as drawn: its [page], the [items] on the main page and the [row] the pad is on,
 * the [mostPlayed] games with their time, and whether deleting is [deleteArmed] (a second A deletes).
 */
data class QuickMenuState(
    val items: List<QuickMenu.Item>,
    val row: Int = 0,
    val page: QuickMenu.Page = QuickMenu.Page.MAIN,
    val mostPlayed: List<Pair<GameEntity, Long>> = emptyList(),
    val deleteArmed: Boolean = false,
)
