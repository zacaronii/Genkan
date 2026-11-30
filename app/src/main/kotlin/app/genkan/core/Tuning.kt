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
) {
    init {
        require(steps.any { it.id == defaultId }) { "No default step $defaultId" }
        require(steps.all { defaults.keys.containsAll(it.options.keys) }) { "A step sets a key with no default" }
        require(aliases.values.all { id -> steps.any { it.id == id } }) { "An alias names no step" }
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
            copy(steps = kept, aliases = emptyMap())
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
        // 2x by default: measured on the Thor (a GameCube scene 10 minutes at full speed, 66 C; a
        // Wii scene at 70 C, its dips the same as at 1x). The learner steps a hot game down to 1x.
        defaultId = "efb-2x",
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
        // 2x by default: 1x, 2x and 3x all held full speed on the Thor (3x 10 minutes at 62 C on a
        // light scene); 2x keeps room for heavier ones, and the learner steps a hot game down.
        defaultId = "1280x960",
        defaults = mapOf("reicast_internal_resolution" to "640x480", "reicast_auto_skip_frame" to "disabled"),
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
        // 4x by default: 10 minutes at full speed on the Thor, the GPU at 3% and 53 C, on a light
        // game; a heavier 3D game that runs hot is stepped down by the learner.
        defaultId = "1920x1088",
        defaults = mapOf("ppsspp_internal_resolution" to "1440x816"),
    )

    // LRPS2's resolution. 1x by default: 2x held full speed on the Thor but reached 76 C in 10
    // minutes, and a PS2 game's slow stretches show at 1x already. 2x is a game's own choice, and the
    // learner steps a hot one back to 1x at its next start. Not live: the learner never tries 2x on
    // its own, and no round has measured the resolution changing as the game runs.
    private val lrps2 = TuningLadder(
        steps = listOf(
            TuningStep("2x", mapOf("pcsx2_upscale_multiplier" to "2x"), live = false, label = "2×"),
            TuningStep("default", emptyMap(), live = false, label = "1×"),
        ),
        defaultId = "default",
        defaults = mapOf("pcsx2_upscale_multiplier" to "1x (Native)"),
    )

    /** The ladder named [tuning] (a core's CoreDef.tuning); null for a core light enough to need none. */
    fun of(tuning: String): TuningLadder? = when (tuning) {
        "dolphin" -> dolphin
        "flycast" -> flycast
        "ppsspp" -> ppsspp
        "lrps2" -> lrps2
        else -> null
    }

    /**
     * The step for a game: the device's own choice for the game ([override], never a risky step),
     * then the catalog's for its release ([bundled]: a risky step only where it was measured on
     * this [device], else the safe step nearest it), then the core's default. A step the ladder
     * doesn't have counts as none. (A game's renderer is apart: RendererAxes.)
     */
    fun resolve(ladder: TuningLadder, override: String?, bundled: BundledTuning?, device: String): ResolvedTuning {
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
