package app.genkan.launch

import android.content.pm.ApplicationInfo
import app.genkan.input.PadKey
import app.genkan.input.Wrap

/** One app in the drawer: its name, what it opens (AppEntry.target), and Android's category for it (ApplicationInfo.category). */
data class DrawerApp(val label: String, val target: String, val category: Int = ApplicationInfo.CATEGORY_UNDEFINED) {
    val packageName: String get() = AppsShelf.component(target)?.first ?: target
}

/** A row of the drawer, top to bottom; an empty one isn't shown. */
enum class DrawerRow(val title: String) {
    PINNED("Pinned"),
    EMULATORS("Emulators"),
    TOOLS("Tools"),
    GAMES("Games"),
    /** Apps hidden by default that the owner chose to show. */
    OTHER("Other"),
    /** Every app not shown, while "Show hidden apps" is on. */
    HIDDEN("Hidden"),
}

/**
 * What the owner chose in the drawer, by target: the apps [pinned] (in pin order), those [hidden]
 * though shown by default, and those [shown] though hidden by default.
 */
data class AppChoices(
    val pinned: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val shown: Set<String> = emptySet(),
)

/**
 * The app drawer, tucked away from the console strip: an emulation front end's apps, the rest
 * hidden. Shown by default are emulators, the tools a handheld like this one runs on (Shizuku,
 * Obtainium, Tailscale, the Thor's own), and Android's games; every other app (calendar, clock,
 * files, the store…) is hidden until "Show hidden apps" lists it in a row of its own. Any app can
 * be pinned to the top row, or hidden or shown for good. Pure, so the rows and the pad's moves are
 * tested without a screen.
 */
object AppDrawer {

    /** Tools an emulation handheld runs on, by package: Shizuku, Obtainium (its two builds), Tailscale. */
    val TOOLS = setOf(
        "moe.shizuku.privileged.api",
        "dev.imranr.obtainium",
        "dev.imranr.obtainium.fdroid",
        "com.tailscale.ipn",
    )

    /**
     * Emulators by package, past those Genkan launches itself (EmulatorCatalog): a list kept by
     * hand, and families by prefix (each build of RetroArch, PPSSPP, Dolphin, Citra…).
     */
    val EMULATORS = setOf(
        "app.gamenative",
        "com.swordfish.lemuroid",
        "me.magnum.melonds",
        "com.flycast.emulator",
        "org.mupen64plusae.v3.fzurita",
        "org.mupen64plusae.v3.fzurita.pro",
        "xyz.aethersx2.android",
        "info.cemu.cemu",
        "org.vita3k.emulator",
        "dev.eden.eden_emulator",
        "com.winlator",
        "org.scummvm.scummvm",
        "io.github.lime3ds.android",
        "skyline.emu",
        "com.seleuco.mame4droid",
        "it.dbtecno.pizzaboypro",
        "it.dbtecno.pizzaboygbapro",
        "com.dsemu.drastic",
    )
    val EMULATOR_PREFIXES = listOf(
        "com.retroarch",
        "org.ppsspp.",
        "org.dolphinemu.",
        "org.citra.",
        "org.yuzu.",
        "com.explusalpha.",
        "org.azahar_emu.",
        "com.github.stenzek.",
        "com.armsx2",
        "come.nanodata.armsx2",
    )

    /** Whether [packageName] is an emulator: one Genkan launches ([known]) or one of [EMULATORS]. */
    fun isEmulator(packageName: String, known: Set<String>): Boolean =
        packageName in known || packageName in EMULATORS || EMULATOR_PREFIXES.any { packageName.startsWith(it) }

    /**
     * The row [app] is shown in by default: emulators ([emulators] by package, or one listed
     * here), tools (the Thor's own, [TOOLS]), Android's games; null for an app hidden by default.
     */
    fun kindOf(app: DrawerApp, emulators: Set<String>, tools: List<AppsShelf.Tool> = AppsShelf.THOR_TOOLS): DrawerRow? = when {
        isEmulator(app.packageName, emulators) -> DrawerRow.EMULATORS
        tools.any { it.target == app.target } || app.packageName in TOOLS -> DrawerRow.TOOLS
        app.category == ApplicationInfo.CATEGORY_GAME -> DrawerRow.GAMES
        else -> null
    }

    /** Whether [app] is shown: pinned, or not hidden and shown by default or by choice. */
    fun visible(app: DrawerApp, choices: AppChoices, emulators: Set<String>): Boolean =
        app.target in choices.pinned ||
            (app.target !in choices.hidden && (kindOf(app, emulators) != null || app.target in choices.shown))

    /**
     * The drawer's rows from [apps] (by name, as the shelf gives them) and the owner's [choices]:
     * the pinned first (in pin order; one no longer installed is left out), then the apps shown,
     * each in its row (a pinned one stays in its own too), and with [showHidden] the rest. Only
     * rows with apps.
     */
    fun rows(apps: List<DrawerApp>, choices: AppChoices, emulators: Set<String>, showHidden: Boolean = false): List<Pair<DrawerRow, List<DrawerApp>>> {
        val byTarget = apps.associateBy { it.target }
        val pinned = choices.pinned.distinct().mapNotNull(byTarget::get)
        val (shown, hidden) = apps.partition { visible(it, choices, emulators) }
        val grouped = shown.groupBy { kindOf(it, emulators) ?: DrawerRow.OTHER }
        val middle = listOf(DrawerRow.EMULATORS, DrawerRow.TOOLS, DrawerRow.GAMES, DrawerRow.OTHER).map { it to grouped[it].orEmpty() }
        return (listOf(DrawerRow.PINNED to pinned) + middle + (DrawerRow.HIDDEN to if (showHidden) hidden else emptyList()))
            .filter { it.second.isNotEmpty() }
    }

    /** Where the pad is in the drawer: a row, and an app in it. */
    data class Focus(val row: Int = 0, val column: Int = 0)

    /**
     * The focus after [key] on rows of [sizes]: left and right along a row (stopping at its ends),
     * up and down between rows (onto the nearest app, the last one when the row is shorter),
     * wrapping round on a fresh press and stopping at the ends when held ([repeatCount], Wrap).
     * Null for a key that doesn't move.
     */
    fun move(focus: Focus, key: PadKey, sizes: List<Int>, repeatCount: Int = 1): Focus? {
        if (sizes.isEmpty()) return null
        val row = focus.row.coerceIn(0, sizes.size - 1)
        val column = focus.column.coerceIn(0, (sizes[row] - 1).coerceAtLeast(0))
        return when (key) {
            PadKey.LEFT -> Focus(row, (column - 1).coerceAtLeast(0))
            PadKey.RIGHT -> Focus(row, (column + 1).coerceAtMost(sizes[row] - 1))
            PadKey.UP, PadKey.DOWN -> {
                val to = Wrap.step(row, sizes.size, if (key == PadKey.UP) -1 else 1, repeatCount)
                Focus(to, column.coerceAtMost(sizes[to] - 1))
            }
            else -> null
        }
    }

    /**
     * Where [target] is in [rows], kept in the row it was in ([row]) when it's still there, else
     * the first row that has it: pinning, hiding or showing adds or takes away rows, and the pad
     * stays on the app rather than on whatever took its place. Null when it's gone.
     */
    fun focusOf(rows: List<Pair<DrawerRow, List<DrawerApp>>>, target: String, row: DrawerRow?): Focus? {
        val inRow = rows.indexOfFirst { it.first == row }.takeIf { it >= 0 }?.let { r -> rows[r].second.indexOfFirst { it.target == target }.takeIf { it >= 0 }?.let { Focus(r, it) } }
        if (inRow != null) return inRow
        rows.forEachIndexed { r, (_, apps) -> apps.indexOfFirst { it.target == target }.takeIf { it >= 0 }?.let { return Focus(r, it) } }
        return null
    }

    /**
     * Whether [key] opens the drawer from the library: the pad's B on the console strip
     * ([onStrip]), where it does nothing else. Not Android's Back ([fromBack], a key or gesture
     * that arrives as B), and not a held key's repeat.
     */
    fun opens(onStrip: Boolean, key: PadKey, repeatCount: Int, fromBack: Boolean = false): Boolean =
        onStrip && key == PadKey.B && repeatCount == 0 && !fromBack

    /** [choices] with [target] pinned at the end (and shown), or taken out when it was pinned. */
    fun togglePin(choices: AppChoices, target: String): AppChoices =
        if (target in choices.pinned) choices.copy(pinned = choices.pinned - target)
        else choices.copy(pinned = choices.pinned + target, hidden = choices.hidden - target)

    /**
     * [choices] with [app] hidden when it is [visible], else shown. Hiding unpins it; showing an
     * app hidden by default keeps it among those shown.
     */
    fun toggleHidden(choices: AppChoices, app: DrawerApp, emulators: Set<String>): AppChoices =
        if (visible(app, choices, emulators)) {
            choices.copy(pinned = choices.pinned - app.target, hidden = choices.hidden + app.target, shown = choices.shown - app.target)
        } else {
            choices.copy(hidden = choices.hidden - app.target, shown = if (kindOf(app, emulators) == null) choices.shown + app.target else choices.shown)
        }
}
