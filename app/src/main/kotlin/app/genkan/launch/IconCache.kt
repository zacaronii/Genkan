package app.genkan.launch

import java.util.concurrent.ConcurrentHashMap

/**
 * Each app's icon, read once and handed back the same each time it's asked for. Read anew on each
 * ask, an icon was a new picture each time the shelf drew its tiles (the package manager gives a
 * fresh one), which the image loader took for a new image: the tile showed the app's name between
 * the two, and moving through the list flickered. [load] reads one by an app's target; [clear]
 * forgets them all, as the app list is read again.
 */
class IconCache<T : Any>(private val load: (String) -> T?) {
    private val icons = ConcurrentHashMap<String, Any>()

    @Suppress("UNCHECKED_CAST")
    fun get(target: String): T? = icons.getOrPut(target) { load(target) ?: NONE }.takeIf { it !== NONE } as T?

    fun clear() = icons.clear()

    private companion object {
        /** An app with no icon, kept as such so it isn't read again. */
        val NONE = Any()
    }
}
