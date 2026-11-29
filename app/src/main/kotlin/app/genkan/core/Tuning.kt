package app.genkan.core

/**
 * One step of a core's ladder: the core options that set it, over the core's own (see
 * [TuningLadder.assignment]). A [risky] step may break how a game looks or runs, so it is never
 * taken on its own: only from a catalog profile measured on this device. A [live] step the core
 * applies while the game runs; another waits for the next start.
 */
data class TuningStep(
    val id: String,
    val options: Map<String, String>,
    val risky: Boolean = false,
    val live: Boolean = true,
    /** What the step does, short enough for a button on the game's details (resolutions as the console's times). */
    val label: String = id,
    /** The core is offered Vulkan (only a core that has it: CoreDef.vulkan). */
    val vulkan: Boolean = false,
)

/**
 * A core's steps, from the best-looking to the lightest, with the core's own [defaultId] among
 * them. [defaults] are the values every key the ladder touches has without a step, so going back
 * to a step sets them again.
 */
data class TuningLadder(
    val steps: List<TuningStep>,
    val defaultId: String,
    val defaults: Map<String, String>,
    /** Old ids of steps that were renamed, so a step kept under one (an override, a catalog entry) still means it. */
    val aliases: Map<String, String> = emptyMap(),
    /**
     * The steps that are each a renderer, in the order a game's Graphics offers them (GameGraphics);
     * none for a ladder of resolutions.
     */
    val renderers: List<String> = emptyList(),
) {
    init {
        require(steps.any { it.id == defaultId }) { "No default step $defaultId" }
        require(steps.all { defaults.keys.containsAll(it.options.keys) }) { "A step sets a key with no default" }
        require(aliases.values.all { id -> steps.any { it.id == id } }) { "An alias names no step" }
        require(renderers.all { id -> steps.any { it.id == id && !it.risky } }) { "A renderer names no safe step" }
    }

    fun step(id: String?): TuningStep? = (aliases[id] ?: id).let { wanted -> steps.firstOrNull { it.id == wanted } }

    val default: TuningStep get() = step(defaultId)!!

    /**
     * The ladder without the steps that set any of [pinned] (keys the owner set, OptionPins): what
     * the learner may move a game along. The default step stays, whatever it sets.
     */
    fun without(pinned: Set<String>): TuningLadder =
        if (pinned.isEmpty()) this
        else steps.filter { it.id == defaultId || it.options.keys.none(pinned::contains) }.let { kept ->
            copy(steps = kept, aliases = emptyMap(), renderers = renderers.filter { id -> kept.any { it.id == id } })
        }

    /** Every key the ladder touches, as [id] sets it (the defaults for those it leaves). */
    fun assignment(id: String): Map<String, String> = defaults + (step(id)?.options ?: emptyMap())

    /**
     * The safe step nearest [id] on the way to the default, [id] itself when it's safe: what a
     * risky step falls back to where it wasn't measured.
     */
    fun safeToward(id: String): TuningStep {
        val from = steps.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return default
        val home = steps.indexOf(default)
        val path = if (from <= home) (from..home) else (from downTo home)
        return path.map { steps[it] }.first { !it.risky }
    }
}

/** A catalog entry's step for a core, and the device it was measured on (a risky step needs one). */
data class BundledTuning(val step: String, val measuredOn: String?)

/** Which step a game gets, and where it came from. */
data class ResolvedTuning(val step: TuningStep, val source: Source) {
    enum class Source { CHOSEN, OVERRIDE, CATALOG, DEFAULT }
}

object TuningLadders {
    // Dolphin's libretro code re-reads these as the game runs (DolphinLibretro/Main.cpp's IsUpdated
    // checks). Its EFB scale changes then with Genkan's patch (patches/dolphin), measured on the
    // Thor both ways. VI skip acts only once a game falls behind, which no round has shown yet: its
    // steps wait for a restart.
    private val dolphin = TuningLadder(
        steps = listOf(
            TuningStep("efb-2x", mapOf("dolphin_efb_scale" to "2"), label = "2×"),
            TuningStep("default", emptyMap(), label = "1×"),
            TuningStep("vi-skip", mapOf("dolphin_vi_skip" to "enabled"), risky = true, live = false, label = "VI skip"),
            TuningStep("vi-skip-cpu-80", mapOf("dolphin_vi_skip" to "enabled", "dolphin_cpu_clock_rate" to "0.80"), risky = true, live = false, label = "VI skip, CPU 80%"),
        ),
        defaultId = "default",
        defaults = mapOf("dolphin_efb_scale" to "1", "dolphin_vi_skip" to "disabled", "dolphin_cpu_clock_rate" to "1.00"),
    )

    // Flycast re-reads its resolution on every options update and announces its new geometry, so
    // its steps may well apply as the game runs; until a round on the device shows a change both
    // ways (and an unchanged picture after a step down), they wait for a restart.
    private val flycast = TuningLadder(
        steps = listOf(
            TuningStep("1920x1440", mapOf("reicast_internal_resolution" to "1920x1440"), live = false, label = "3×"),
            TuningStep("1280x960", mapOf("reicast_internal_resolution" to "1280x960"), live = false, label = "2×"),
            TuningStep("default", emptyMap(), live = false, label = "1×"),
            TuningStep("320x240", mapOf("reicast_internal_resolution" to "320x240"), live = false, label = "½×"),
            TuningStep("auto-skip", mapOf("reicast_internal_resolution" to "320x240", "reicast_auto_skip_frame" to "some"), risky = true, live = false, label = "½×, frame skip"),
        ),
        defaultId = "default",
        defaults = mapOf("reicast_internal_resolution" to "640x480", "reicast_auto_skip_frame" to "disabled"),
    )

    // LRPS2 draws with Vulkan by default ("Auto", libretrodroid offering Vulkan as its preferred
    // context): full speed through the Thor's slow stretch, and the coolest of the three. Where
    // Vulkan can't run, the same step gets GL (the probe refuses it, or the game starts again on
    // GL), the step lighter on the GPU-bound frame though slower in that stretch (75-90%). Its GS
    // on 6 CPU threads ("Software (HW)") also holds full speed but ran past 85 C: it stays to be
    // chosen, never the default. The renderer is chosen at start: all wait for a restart. The
    // learner doesn't run on the Vulkan step (CoreActivity), so it never moves a game off it.
    private val lrps2 = TuningLadder(
        steps = listOf(
            TuningStep("vulkan", emptyMap(), live = false, label = "Vulkan", vulkan = true),
            TuningStep("software", mapOf("pcsx2_renderer" to "Software (HW)"), live = false, label = "Software"),
            TuningStep("gl", emptyMap(), live = false, label = "GL"),
        ),
        defaultId = "vulkan",
        defaults = mapOf("pcsx2_renderer" to "Auto", "pcsx2_sw_renderer_threads" to "6"),
        // Software was the default step, "default", until Vulkan was.
        aliases = mapOf("default" to "software"),
        renderers = listOf("vulkan", "gl", "software"),
    )

    // Azahar draws a 3DS game on Vulkan by default: on GL, some boots of a game showed a one-frame
    // darker picture now and then on the Thor, none in six Vulkan boots. GL stays a renderer to
    // choose for a game, and where a Vulkan context fails the game restarts on it (restartOnGl).
    private val azahar = TuningLadder(
        steps = listOf(
            TuningStep("vulkan", mapOf("citra_graphics_api" to "Vulkan"), live = false, label = "Vulkan", vulkan = true),
            TuningStep("gl", mapOf("citra_graphics_api" to "OpenGL"), live = false, label = "GL"),
        ),
        defaultId = "vulkan",
        defaults = mapOf("citra_graphics_api" to "Auto"),
        renderers = listOf("vulkan", "gl"),
    )

    // PPSSPP's core aborts when its resolution changes as the game runs (measured on the Thor):
    // its steps wait for a restart.
    private val ppsspp = TuningLadder(
        steps = listOf(
            TuningStep("1920x1088", mapOf("ppsspp_internal_resolution" to "1920x1088"), live = false, label = "4×"),
            TuningStep("default", emptyMap(), live = false, label = "3×"),
            TuningStep("960x544", mapOf("ppsspp_internal_resolution" to "960x544"), live = false, label = "2×"),
            TuningStep("480x272", mapOf("ppsspp_internal_resolution" to "480x272"), live = false, label = "1×"),
        ),
        defaultId = "default",
        defaults = mapOf("ppsspp_internal_resolution" to "1440x816"),
    )

    /** The ladder named [tuning] (a core's CoreDef.tuning); null for a core light enough to need none. */
    fun of(tuning: String): TuningLadder? = when (tuning) {
        "dolphin" -> dolphin
        "flycast" -> flycast
        "lrps2" -> lrps2
        "ppsspp" -> ppsspp
        "azahar_libretro" -> azahar
        else -> null
    }

    /**
     * The step for a game: the renderer chosen for it on its details ([chosen], GameGraphics), then
     * the device's own choice for the game ([override], never a risky step),
     * then the catalog's for its release ([bundled]: a risky step only where it was measured on
     * this [device], else the safe step nearest it), then the core's default. A step the ladder
     * doesn't have counts as none.
     */
    fun resolve(ladder: TuningLadder, override: String?, bundled: BundledTuning?, device: String, chosen: String? = null): ResolvedTuning {
        ladder.step(chosen)?.takeIf { it.id in ladder.renderers }?.let { return ResolvedTuning(it, ResolvedTuning.Source.CHOSEN) }
        ladder.step(override)?.takeIf { !it.risky }?.let { return ResolvedTuning(it, ResolvedTuning.Source.OVERRIDE) }
        val fromCatalog = bundled?.let { ladder.step(it.step) }
        if (fromCatalog != null) {
            val measuredHere = !bundled.measuredOn.isNullOrBlank() && bundled.measuredOn == device
            val step = if (!fromCatalog.risky || measuredHere) fromCatalog else ladder.safeToward(fromCatalog.id)
            return ResolvedTuning(step, ResolvedTuning.Source.CATALOG)
        }
        return ResolvedTuning(ladder.default, ResolvedTuning.Source.DEFAULT)
    }
}
