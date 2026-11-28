package app.genkan.core

/** One value of a [CoreOption]: the core's own value, and what Genkan calls it. */
data class OptionValue(val value: String, val label: String)

/**
 * A core option the owner can set for a console or a game (OptionPins): [key] is the core's, [values]
 * the ones offered, [default] the one it has when nothing sets it. A [live] option applies as the game
 * runs; any other waits for the next start. Set, it's pinned: no ladder step changes it (the learner
 * leaves the steps touching it alone, TuningLadder.without). Offered only once [measured] on the
 * device: its speed and heat against the default, noted beside it.
 */
data class CoreOption(
    val core: String,
    val key: String,
    val label: String,
    val values: List<OptionValue>,
    val default: String,
    val live: Boolean = false,
    val measured: Boolean = false,
) {
    init {
        require(values.any { it.value == default }) { "$key's default isn't one of its values" }
    }

    fun labelOf(value: String?): String = values.firstOrNull { it.value == value }?.label ?: value.orEmpty()

    /** The value after [current]: unset (the default, or what tuning gives), then each value in turn, then unset again. */
    fun next(current: String?): String? {
        val order = listOf<String?>(null) + values.map { it.value }
        return order[(order.indexOf(current.takeIf { c -> values.any { it.value == c } }) + 1) % order.size]
    }
}

/** The options each core offers, by core id; none offered until measured on the device. */
object CoreOptions {
    private fun v(vararg pairs: Pair<String, String>) = pairs.map { (value, label) -> OptionValue(value, label) }

    // LRPS2 (libretro_core_options.h at the pinned commit). Measured on the Thor 2026-11-28 on one PS2
    // game from a save state, on GL, 60 s each after a 10 s settle: speed, sound, dry reads, GPU, and
    // the CPU's heat (steady over the last 20 s; peak, whose watchdog reading includes the state's
    // load). The default ran 100% speed, sound 100%, GPU 26%, steady 56-58 °C, peaks 75-81 °C. The
    // speed hacks (EE speed, cycle skip, MTVU, instant VU1, read-backs) showed no gain in that light
    // scene and can break games: not offered until a heavy scene shows what they're for.
    private val lrps2 = listOf(
        // 2×: 100% speed, GPU 56-59%, steady 58 °C, peaks 79-82 °C over three runs. 4× isn't offered: GPU
        // 87%, 123 dry reads in a minute (gaps in the sound), and the watchdog's 85 °C stop.
        CoreOption("lrps2", "pcsx2_upscale_multiplier", "Resolution", v("1x (Native)" to "1×", "2x" to "2×"), "1x (Native)", measured = true),
        CoreOption("lrps2", "pcsx2_ee_cycle_rate", "EE speed", v("75% (Underclock)" to "75%", "100% (Normal Speed)" to "100%", "130% (Overclock)" to "130%"), "100% (Normal Speed)"),
        CoreOption("lrps2", "pcsx2_ee_cycle_skip", "EE cycle skip", v("disabled" to "Off", "Mild Underclock" to "Mild", "Moderate Underclock" to "Moderate"), "disabled"),
        // On by default on arm64, where the native VU1 recompiler drives VU1.
        CoreOption("lrps2", "pcsx2_mtvu", "VU1 on its own thread", v("enabled" to "On", "disabled" to "Off"), "enabled"),
        CoreOption("lrps2", "pcsx2_instant_vu1", "Instant VU1", v("enabled" to "On", "disabled" to "Off"), "enabled"),
        // Minimum to High: 100% speed, GPU 26%, steady 57 °C, peaks 61-63 °C (75-83 °C with the load).
        CoreOption("lrps2", "pcsx2_blending_accuracy", "Blending", v("Minimum" to "Minimum", "Basic" to "Basic", "Medium" to "Medium", "High" to "High"), "Basic", measured = true),
        // Nearest and forced bilinear: 100% speed, GPU 26-27%, steady 56-57 °C, peaks 61-63 °C (78-79 °C with the load).
        CoreOption("lrps2", "pcsx2_texture_filtering", "Texture filtering", v("Nearest" to "Nearest", "Bilinear (PS2)" to "Bilinear (PS2)", "Bilinear (Forced)" to "Bilinear"), "Bilinear (PS2)", measured = true),
        CoreOption("lrps2", "pcsx2_hw_download_mode", "Read-backs", v("Accurate" to "Accurate", "Unsynchronized" to "Unsynchronized"), "Accurate"),
        // 16:9 (the game database's patch): 100% speed, GPU 26%, steady 56 °C, peaks 62 °C (83 °C with the load); the picture fills the wider frame.
        CoreOption("lrps2", "pcsx2_widescreen_hint", "Widescreen", v("disabled" to "Off", "enabled (16:9)" to "16:9"), "disabled", measured = true),
    )

    val all: List<CoreOption> = lrps2

    /** Every option [core] has, offered or not (a debug broadcast can pin any for a round). */
    fun of(core: String): List<CoreOption> = all.filter { it.core == core }

    /** The options [core] offers in Settings and a game's settings: the measured ones. */
    fun offered(core: String): List<CoreOption> = of(core).filter { it.measured }

    fun option(core: String, key: String): CoreOption? = of(core).firstOrNull { it.key == key }
}
