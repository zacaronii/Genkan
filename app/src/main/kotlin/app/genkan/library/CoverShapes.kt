package app.genkan.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/**
 * Each platform's usual cover shape, as the shelf measured its covers: the median front's width
 * over height, by platform slug (lowercase). The shelf spaces its cases from it, so a platform
 * whose covers aren't the shape its box is listed with in [GameCase] (tall Super Famicom covers,
 * not the wide box) is packed as evenly as any other, from the first frame of the next visit.
 * Kept in the library's settings; loaded and saved by the home screen.
 */
object CoverShapes {
    /** The shapes learned, by slug. */
    val learned = MutableStateFlow<Map<String, Float>>(emptyMap())

    /** How many of a platform's covers must have loaded before their median counts. */
    const val MIN_COVERS = 3

    /** A newly measured shape replaces the learned one only when it moved by more than this. */
    const val CHANGE = 0.02f

    /** The shelf measured [aspect] as [slug]'s median: learned, unless it is about what was. */
    fun report(slug: String, aspect: Float) {
        if (!aspect.isFinite() || aspect <= 0f) return
        val key = slug.lowercase()
        learned.update { old -> if (old[key]?.let { abs(it - aspect) <= CHANGE } == true) old else old + (key to aspect) }
    }

    /** The median of [values], or null when there are none. */
    fun median(values: List<Float>): Float? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    /** The shapes as stored: one "slug=aspect" a line. */
    fun encode(shapes: Map<String, Float>): String =
        shapes.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${"%.3f".format(java.util.Locale.ROOT, it.value)}" }

    /** The shapes [stored] holds; a line that doesn't read is skipped. */
    fun decode(stored: String?): Map<String, Float> = stored.orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split('=')
        val aspect = parts.getOrNull(1)?.toFloatOrNull()
        if (parts.size == 2 && parts[0].isNotBlank() && aspect != null && aspect.isFinite() && aspect > 0f) parts[0] to aspect else null
    }.toMap()
}
