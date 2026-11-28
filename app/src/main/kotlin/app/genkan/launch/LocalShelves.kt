package app.genkan.launch

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import app.genkan.library.GameEntity
import app.genkan.library.PlatformEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shelves that come from the device rather than RomM: GameNative's PC games and the installed
 * Android apps. They are shown as extra platforms in the library with negative ids.
 */
@Singleton
class LocalShelves @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** The local shelves, and [apps] for the drawer (the Apps shelf's entries with Android's category for each). */
    data class Shelves(val platforms: List<PlatformEntity>, val games: Map<Long, List<GameEntity>>, val apps: List<DrawerApp> = emptyList())

    suspend fun load(): Shelves = withContext(Dispatchers.IO) {
        // An app updated since may have a new icon.
        icons.clear()
        val pc = if (isInstalled(GameNative.PACKAGE)) {
            GameNative.readMarkers(GameNative.steamFolder(Environment.getExternalStorageDirectory())).map { game ->
                entry(id = -game.appId.toLong() - APP_ID_OFFSET, platformId = PC_ID, slug = PC_SLUG, name = game.title, cover = game.coverUrl, fsName = game.appId.toString())
            }
        } else emptyList()
        val entries = launchableApps()
        val drawer = entries.map { app -> DrawerApp(app.label, app.target, categoryOf(AppsShelf.component(app.target)?.first ?: app.target)) }
        val apps = entries.map { app ->
            entry(id = -(app.target.hashCode().toLong() and 0x7fffffff) - 1, platformId = APPS_ID, slug = APPS_SLUG, name = app.label, cover = null, fsName = app.target)
        }
        val platforms = listOfNotNull(
            PlatformEntity(PC_ID, PC_SLUG, null, "PC", pc.size, null).takeIf { pc.isNotEmpty() },
            PlatformEntity(APPS_ID, APPS_SLUG, null, "Apps", apps.size, null).takeIf { apps.isNotEmpty() },
        )
        // The apps are the drawer's, opened from the strip's "Apps": none in the games list.
        Shelves(platforms, mapOf(PC_ID to pc, APPS_ID to emptyList()), drawer)
    }

    /** The intent that opens a local shelf entry, or null for a RomM game. */
    fun launchIntentFor(game: GameEntity): Intent? = when (game.platformSlug) {
        PC_SLUG -> game.fsName?.toIntOrNull()?.let { GameNative.launchIntent(PcGame(it, game.name)) }
        APPS_SLUG -> game.fsName?.let { target ->
            // A tool by its component (AppsShelf.THOR_TOOLS), else the package's own launcher entry.
            AppsShelf.component(target)?.let { (pkg, cls) -> Intent(Intent.ACTION_MAIN).setClassName(pkg, cls) }
                ?: context.packageManager.getLaunchIntentForPackage(target)
        }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        else -> null
    }

    /** Opens an app by its target (AppEntry.target) on the top screen. False when it's gone. */
    fun launchApp(target: String): Boolean {
        val intent = (AppsShelf.component(target)?.let { (pkg, cls) -> Intent(Intent.ACTION_MAIN).setClassName(pkg, cls) }
            ?: context.packageManager.getLaunchIntentForPackage(target))?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        return runCatching { context.startActivity(intent, topScreenOptions()) }.isSuccess
    }

    /** An app's icon by its target, for the drawer's tiles: the same picture each time (IconCache). */
    fun iconOf(target: String): android.graphics.drawable.Drawable? = icons.get(target)

    private fun categoryOf(pkg: String): Int =
        runCatching { context.packageManager.getApplicationInfo(pkg, 0).category }.getOrDefault(android.content.pm.ApplicationInfo.CATEGORY_UNDEFINED)

    /** Opens a PC game or app on the top screen. False when its launcher is gone. */
    fun launch(game: GameEntity): Boolean {
        val intent = launchIntentFor(game) ?: return false
        return runCatching { context.startActivity(intent, topScreenOptions()) }.isSuccess
    }

    /** An app's icon, the same picture each time (IconCache), for its tile. */
    fun appIcon(game: GameEntity): android.graphics.drawable.Drawable? =
        if (game.platformSlug == APPS_SLUG) game.fsName?.let(icons::get) else null

    private val icons = IconCache { target ->
        runCatching { context.packageManager.getApplicationIcon(AppsShelf.component(target)?.first ?: target) }.getOrNull()
    }

    /** What the Apps shelf offers (AppsShelf): no home screen, the device's own tools by plain names. */
    private fun launchableApps(): List<AppEntry> {
        val pm = context.packageManager
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .map { pkg -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() to pkg }
        val homes = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .toSet()
        // A tool another app can't open (its activity doesn't resolve for anyone but its own launcher) is left out.
        val opens = { tool: AppsShelf.Tool -> pm.resolveActivity(Intent(Intent.ACTION_MAIN).setClassName(tool.packageName, tool.className), 0) != null }
        return AppsShelf.entries(launchable, homes, context.packageName, ::isInstalled, opens = opens)
    }

    private fun isInstalled(pkg: String) = try {
        context.packageManager.getPackageInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun entry(id: Long, platformId: Long, slug: String, name: String, cover: String?, fsName: String) =
        GameEntity(id, platformId, slug, name, name.lowercase(), fsName, 0, cover, false)

    companion object {
        const val PC_ID = -1L
        const val APPS_ID = -2L
        const val PC_SLUG = "genkan-pc"
        const val APPS_SLUG = "genkan-apps"
        private const val APP_ID_OFFSET = 1_000_000_000L

        fun isLocal(game: GameEntity) = game.platformId < 0
    }
}
