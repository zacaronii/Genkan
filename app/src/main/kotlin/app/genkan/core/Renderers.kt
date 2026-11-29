package app.genkan.core

/**
 * One way a core draws: its options, and whether it's offered a Vulkan context. [label] is short
 * enough for a game's Graphics row.
 */
data class Renderer(
    val id: String,
    val label: String,
    val options: Map<String, String> = emptyMap(),
    val vulkan: Boolean = false,
)

/**
 * The renderers a core can draw with, apart from its tuning ladder (which is about resolution):
 * a game's Graphics on its details chooses one (GameGraphics), else the device's or the catalog's
 * step when it names one, else [defaultId]. Where Vulkan can't run, [fallbackId] draws instead.
 */
data class RendererAxis(
    val renderers: List<Renderer>,
    val defaultId: String,
    /** The renderer a Vulkan one gives way to when its context fails (CoreActivity's restart). */
    val fallbackId: String,
    /** The core's own value of each key a renderer sets, for the Game settings sheet. */
    val defaults: Map<String, String> = emptyMap(),
    /** Old ids of renderers that were renamed, so one kept under one (a choice, a catalog entry) still means it. */
    val aliases: Map<String, String> = emptyMap(),
) {
    init {
        require(renderers.isNotEmpty()) { "No renderer" }
        require(renderers.map { it.id }.toSet().size == renderers.size) { "Two renderers share an id" }
        require(renderers.any { it.id == defaultId }) { "No default renderer $defaultId" }
        require(renderers.any { it.id == fallbackId && !it.vulkan }) { "The fallback $fallbackId isn't a renderer without Vulkan" }
        require(renderers.all { defaults.keys.containsAll(it.options.keys) }) { "A renderer sets a key with no default" }
        require(aliases.values.all { id -> renderers.any { it.id == id } }) { "An alias names no renderer" }
    }

    fun renderer(id: String?): Renderer? = (aliases[id] ?: id).let { wanted -> renderers.firstOrNull { it.id == wanted } }

    val default: Renderer get() = renderer(defaultId)!!

    val fallback: Renderer get() = renderer(fallbackId)!!

    /** What [renderer] draws as when Vulkan can't run: itself, or the fallback for a Vulkan one. */
    fun withoutVulkan(renderer: Renderer): Renderer = if (renderer.vulkan) fallback else renderer

    /** The options [renderer] sets, over the core's own values of every key the axis touches. */
    fun assignment(renderer: Renderer): Map<String, String> = defaults + renderer.options
}

/**
 * Which renderer a game draws with, and where it came from (the same sources as a tuning step);
 * [vulkanFailedAt] when it's the fallback because Vulkan failed for the game then.
 */
data class ResolvedRenderer(val renderer: Renderer, val source: ResolvedTuning.Source, val vulkanFailedAt: Long? = null)

object RendererAxes {
    /**
     * The renderer for a game: the one chosen on its details ([chosen], GameGraphics), then the
     * device's own step for it ([override]) or the catalog's for its release ([bundled]) when either
     * names a renderer (before renderers had an axis of their own, they were tuning steps, and a
     * step kept then still counts), then the default.
     */
    fun resolve(
        axis: RendererAxis,
        chosen: String?,
        override: String? = null,
        bundled: String? = null,
        vulkanFailedAt: Long? = null,
    ): ResolvedRenderer {
        val picked = axis.renderer(chosen)?.let { ResolvedRenderer(it, ResolvedTuning.Source.CHOSEN) }
            ?: axis.renderer(override)?.let { ResolvedRenderer(it, ResolvedTuning.Source.OVERRIDE) }
            ?: axis.renderer(bundled)?.let { ResolvedRenderer(it, ResolvedTuning.Source.CATALOG) }
            ?: ResolvedRenderer(axis.default, ResolvedTuning.Source.DEFAULT)
        // Vulkan failed for the game (GameGraphics): it starts on the fallback, not on a failed start
        // again, until its Graphics is chosen again.
        if (picked.renderer.vulkan && vulkanFailedAt != null) return ResolvedRenderer(axis.fallback, picked.source, vulkanFailedAt)
        return picked
    }

    /** The choice after [current] on [axis]: Automatic, then each renderer in turn, then Automatic again. */
    fun next(axis: RendererAxis, current: String?): String? {
        val order = listOf(null) + axis.renderers.map { it.id }
        val at = order.indexOf(axis.renderer(current)?.id)
        return order[(at + 1) % order.size]
    }
}
