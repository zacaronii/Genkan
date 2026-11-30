package app.genkan.core

/** Where a game's setting gets its value, as its Game settings sheet says it. */
enum class SettingSource(val label: String) {
    DEFAULT("default"),
    CATALOG("catalog"),
    LEARNER("learned"),
    CONSOLE("console"),
    GAME("this game"),
}

/**
 * One row of a game's settings: [key] is the core option's, or [GRAPHICS] for the renderer
 * (GameGraphics, CoreDef.renderers); [value] what it is now, said as Genkan says it, and [source] why.
 */
data class SettingRow(val key: String, val label: String, val value: String, val source: SettingSource)

/** A game's settings in the built-in player, each with where its value comes from. */
object GameSettings {
    /** The key of the renderer's row, which GameGraphics keeps rather than OptionPins. */
    const val GRAPHICS = "graphics"

    /** A game button's row key: "button:" and its key code (ButtonMap). */
    const val BUTTON = "button:"

    /**
     * A game's button rows: each of its console's game buttons and the device button that presses
     * it, from the game's own map, else its console's, else the device's own after the layout.
     */
    fun buttonRows(platform: String, aOnRight: Boolean, console: Map<Int, Int>?, game: Map<Int, Int>?): List<SettingRow> {
        val map = ButtonMap.effective(game ?: console ?: emptyMap(), aOnRight)
        val source = when {
            game != null -> SettingSource.GAME
            console != null -> SettingSource.CONSOLE
            else -> SettingSource.DEFAULT
        }
        return ButtonMap.buttonsOf(platform).map { button ->
            SettingRow("$BUTTON$button", "Button ${ButtonMap.label(button)}", "the device's ${ButtonMap.label(map.getValue(button))}", source)
        }
    }

    /** The key of the row choosing what plays the game (GamePlayers): a built-in core or the app. */
    const val PLAYS_WITH = "plays_with"

    /**
     * The "Plays with" row of a game of [platform], whose own choice is [game] (null: Automatic) and
     * whose console's is in [console]; null where the console has one way to play.
     */
    fun playsWith(platform: String, console: Map<String, String>, game: String?, debug: Boolean = app.genkan.BuildConfig.DEBUG): SettingRow? {
        val options = PlayerChoice.options(platform, debug)
        if (options.size < 2) return null
        val own = options.firstOrNull { it.value == game }
        if (own != null) return SettingRow(PLAYS_WITH, "Plays with", own.label, SettingSource.GAME)
        val chosen = options.firstOrNull { it.value == console[platform] }
        val current = chosen ?: options.first()
        return SettingRow(PLAYS_WITH, "Plays with", current.label, if (chosen != null) SettingSource.CONSOLE else SettingSource.DEFAULT)
    }

    /**
     * [def]'s rows for a game that starts at [resolved] on [ladder] (null: the core has none) and
     * draws with [drawing] (null: the core has one way to draw), with its console's and its own
     * pins: the renderer where the core has a choice of them, then each of [options] (the offered
     * ones). A pin wins (the game's over the console's), then the step or the renderer, when it sets
     * the key and didn't come from the core's default, then the core's own value.
     */
    fun rows(
        def: CoreDef,
        ladder: TuningLadder?,
        resolved: ResolvedTuning?,
        options: List<CoreOption>,
        console: Map<String, String>,
        game: Map<String, String>,
        drawing: ResolvedRenderer? = null,
    ): List<SettingRow> = buildList {
        if (def.renderers != null && drawing != null) {
            val label = drawing.vulkanFailedAt?.let { failedLabel(drawing.renderer.label, it) } ?: drawing.renderer.label
            add(SettingRow(GRAPHICS, "Graphics", label, stepSource(drawing.source)))
        }
        for (option in options) {
            val stepped = resolved?.takeIf { it.source != ResolvedTuning.Source.DEFAULT && option.key in it.step.options }
            val drawn = drawing?.takeIf { it.source != ResolvedTuning.Source.DEFAULT && option.key in it.renderer.options }
            val (value, source) = when {
                option.key in game -> game.getValue(option.key) to SettingSource.GAME
                option.key in console -> console.getValue(option.key) to SettingSource.CONSOLE
                drawn != null -> drawn.renderer.options.getValue(option.key) to stepSource(drawn.source)
                stepped != null -> stepped.step.options.getValue(option.key) to stepSource(stepped.source)
                else -> (def.variables[option.key] ?: ladder?.defaults?.get(option.key) ?: def.renderers?.defaults?.get(option.key) ?: option.default) to SettingSource.DEFAULT
            }
            add(SettingRow(option.key, option.label, option.labelOf(value), source))
        }
    }

    /** "GL (Vulkan failed on Nov 29)": the fallback drawn with since Vulkan failed for the game at [at]. */
    fun failedLabel(label: String, at: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val day = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        return "$label (Vulkan failed on ${java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.ENGLISH).format(day)})"
    }

    private fun stepSource(source: ResolvedTuning.Source): SettingSource = when (source) {
        ResolvedTuning.Source.CHOSEN -> SettingSource.GAME
        ResolvedTuning.Source.OVERRIDE -> SettingSource.LEARNER
        ResolvedTuning.Source.CATALOG -> SettingSource.CATALOG
        ResolvedTuning.Source.DEFAULT -> SettingSource.DEFAULT
    }
}
