package app.genkan.launch

import android.content.pm.ApplicationInfo
import app.genkan.input.PadKey

/** One app in the drawer: its name, what it opens (AppEntry.target), and Android's category for it (ApplicationInfo.category). */
data class DrawerApp(val label: String, val target: String, val category: Int = ApplicationInfo.CATEGORY_UNDEFINED) {
    val packageName: String get() = AppsShelf.component(target)?.first ?: target
}

/** A row of the drawer, top to bottom; an empty one isn't shown. */
enum class DrawerRow(val title: String) {
    FAVORITES("Favorites"),
    THOR("Thor"),
    EMULATORS("Emulators"),
    MEDIA("Media"),
    OTHER("Other"),
}

/**
 * The app drawer: the Apps shelf's apps in rows, the owner's Favorites first (in the order pinned),
 * then the Thor's own tools, emulators, media, and the rest; a row with nothing in it isn't shown.
 * Pure, so the rows and the pad's moves are tested without a screen.
 */
object AppDrawer {

    /** The row [app] belongs in, past Favorites: an emulator Genkan knows ([emulators], by package) or Android files as a game. */
    fun rowOf(app: DrawerApp, emulators: Set<String>, tools: List<AppsShelf.Tool> = AppsShelf.THOR_TOOLS): DrawerRow = when {
        tools.any { it.target == app.target } -> DrawerRow.THOR
        app.packageName in emulators || app.category == ApplicationInfo.CATEGORY_GAME -> DrawerRow.EMULATORS
        app.category == ApplicationInfo.CATEGORY_AUDIO || app.category == ApplicationInfo.CATEGORY_VIDEO ||
            app.category == ApplicationInfo.CATEGORY_IMAGE -> DrawerRow.MEDIA
        else -> DrawerRow.OTHER
    }

    /**
     * The drawer's rows from [apps] (by name, as the shelf gives them) and the [favorites] pinned
     * (targets, in pin order; one no longer installed is left out). A favorite stays in its own
     * row too. Only rows with apps.
     */
    fun rows(apps: List<DrawerApp>, favorites: List<String>, emulators: Set<String>): List<Pair<DrawerRow, List<DrawerApp>>> {
        val byTarget = apps.associateBy { it.target }
        val pinned = favorites.distinct().mapNotNull(byTarget::get)
        val grouped = apps.groupBy { rowOf(it, emulators) }
        return (listOf(DrawerRow.FAVORITES to pinned) + DrawerRow.entries.drop(1).map { it to grouped[it].orEmpty() })
            .filter { it.second.isNotEmpty() }
    }

    /** Where the pad is in the drawer: a row, and an app in it. */
    data class Focus(val row: Int = 0, val column: Int = 0)

    /**
     * The focus after [key] on rows of [sizes]: left and right along a row, up and down between rows
     * (onto the nearest app, the last one when the row is shorter). Null for a key that doesn't move.
     */
    fun move(focus: Focus, key: PadKey, sizes: List<Int>): Focus? {
        if (sizes.isEmpty()) return null
        val row = focus.row.coerceIn(0, sizes.size - 1)
        val column = focus.column.coerceIn(0, (sizes[row] - 1).coerceAtLeast(0))
        return when (key) {
            PadKey.LEFT -> Focus(row, (column - 1).coerceAtLeast(0))
            PadKey.RIGHT -> Focus(row, (column + 1).coerceAtMost(sizes[row] - 1))
            PadKey.UP -> (row - 1).takeIf { it >= 0 }?.let { Focus(it, column.coerceAtMost(sizes[it] - 1)) } ?: Focus(row, column)
            PadKey.DOWN -> (row + 1).takeIf { it < sizes.size }?.let { Focus(it, column.coerceAtMost(sizes[it] - 1)) } ?: Focus(row, column)
            else -> null
        }
    }

    /**
     * Where [target] is in [rows], kept in the row it was in ([row]) when it's still there, else
     * the first row that has it: pinning or unpinning adds or takes away Favorites above, and the
     * pad stays on the app rather than on whatever took its place. Null when it's gone.
     */
    fun focusOf(rows: List<Pair<DrawerRow, List<DrawerApp>>>, target: String, row: DrawerRow?): Focus? {
        val inRow = rows.indexOfFirst { it.first == row }.takeIf { it >= 0 }?.let { r -> rows[r].second.indexOfFirst { it.target == target }.takeIf { it >= 0 }?.let { Focus(r, it) } }
        if (inRow != null) return inRow
        rows.forEachIndexed { r, (_, apps) -> apps.indexOfFirst { it.target == target }.takeIf { it >= 0 }?.let { return Focus(r, it) } }
        return null
    }

    /**
     * Whether [key] opens the drawer: on the strip's "Apps" ([onApps]), A wherever the pad is (on
     * the strip, or left on the games pane by R1 from a console's games, of which Apps has none), or
     * on the strip ([onStrip]) the key that goes into a console's games (down on the [shelf], right
     * on the grid). Not a held key's repeat.
     */
    fun opens(onApps: Boolean, onStrip: Boolean, key: PadKey, shelf: Boolean, repeatCount: Int): Boolean =
        onApps && repeatCount == 0 && (key == PadKey.A || (onStrip && key == if (shelf) PadKey.DOWN else PadKey.RIGHT))

    /** [favorites] with [target] pinned at the end, or taken out when it was pinned. */
    fun togglePin(favorites: List<String>, target: String): List<String> =
        if (target in favorites) favorites - target else favorites + target
}
