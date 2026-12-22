package app.genkan.core

/**
 * The built-in player's pause menu, on the bottom screen (the top one when there's none): the
 * game is held while it's up. Its pages and rows, and what each row does; [PauseMenuScreen] draws
 * them and CoreActivity does what they say. Opened with Select + L2 ([PadChords]).
 */
object PauseMenu {
    enum class Page { MAIN, SAVE, LOAD, ACHIEVEMENTS }

    sealed interface Action {
        data object Continue : Action
        data object OpenSave : Action
        data object OpenLoad : Action
        data object OpenAchievements : Action
        /** A row that only says something (an achievement). */
        data object Nothing : Action
        data object Back : Action
        data class Save(val slot: Int) : Action
        data class Load(val slot: Int) : Action
        data object FastForward : Action
        data object Hardcore : Action
        data object Graphics : Action
        data object PlaysWith : Action
        /** Opens the reader over the game ([Info.readerHere]). */
        data object Reader : Action
        /** Opens the game's manual over the game ([Info.manual]). */
        data object Manual : Action
        data object Quit : Action
    }

    /** One row: its words, a second line ([detail]), a slot's picture when it has one, and whether it can be picked. */
    data class Row(
        val label: String,
        val detail: String? = null,
        val action: Action,
        val slot: Int? = null,
        val enabled: Boolean = true,
        /** An achievement's badge address, drawn beside it once kept (RaBadges). */
        val badge: String? = null,
    )

    /**
     * What the rows say: when each state was saved ([savedAt], by slot, including
     * [SaveStates.BEFORE_LOAD] and [SaveStates.RESUME]; absent is empty), whether fast-forward is
     * on, and the game's graphics and player choices (null where the game has no choice of them).
     */
    data class Info(
        val savedAt: Map<Int, Long> = emptyMap(),
        val fastForward: Boolean = false,
        val graphics: String? = null,
        val playsWith: String? = null,
        /** The game's RetroAchievements, when its session runs; null otherwise. */
        val achievements: List<app.genkan.cheevos.RaAchievement>? = null,
        /** RetroAchievements' hardcore, on or off, while its session runs; null for no session, or one that is softcore only. */
        val hardcore: Boolean? = null,
        /** Whether hardcore's rules hold now: no state loads, no fast-forward. */
        val hardcoreRules: Boolean = false,
        /** The states from before a newer save that couldn't be copied aside ([SaveStates.before]): not loaded in this play. */
        val held: Set<Int> = emptySet(),
        /** Whether the reader opens over the game ([ReaderPlace]): it has no screen of its own. */
        val readerHere: Boolean = false,
        /** Whether the game has a manual to open over it: only where the reader opens over the game too. */
        val manual: Boolean = false,
    )

    fun rows(page: Page, info: Info, clock: (Long) -> String): List<Row> = when (page) {
        Page.MAIN -> buildList {
            add(Row("Continue", action = Action.Continue))
            if (info.readerHere) add(Row("Reader", "Lines, lookups and the manual, over the game", Action.Reader))
            if (info.readerHere && info.manual) add(Row("Manual", "The game's manual, over the game", Action.Manual))
            add(Row("Save a state", action = Action.OpenSave))
            add(Row("Load a state", if (info.hardcoreRules) OFF_IN_HARDCORE else null, Action.OpenLoad, enabled = !info.hardcoreRules))
            info.achievements?.takeIf { it.isNotEmpty() }?.let { list ->
                add(Row("Achievements", "${list.count { it.unlocked }} of ${list.size} earned", Action.OpenAchievements))
            }
            add(
                Row(
                    "Fast-forward",
                    if (info.hardcoreRules) OFF_IN_HARDCORE else if (info.fastForward) "On" else "Off",
                    Action.FastForward,
                    enabled = !info.hardcoreRules,
                ),
            )
            info.hardcore?.let { on ->
                add(Row("Hardcore", if (on) "On · no state loads or fast-forward" else "Off · turning it on restarts the game", Action.Hardcore))
            }
            info.graphics?.let { add(Row("Graphics", "$it · from the next start", Action.Graphics)) }
            info.playsWith?.let { add(Row("Plays with", "$it · from the next start", Action.PlaysWith)) }
            add(Row("Quit", "Keeps where you are for Continue", Action.Quit))
        }
        Page.SAVE -> (1..SaveStates.SLOTS).map { slot ->
            Row("Slot $slot", info.savedAt[slot]?.let { "Saved ${clock(it)} · saving keeps it as its backup" } ?: "Empty", Action.Save(slot), slot)
        } + Row("Back", action = Action.Back)
        Page.LOAD -> buildList {
            fun left(label: String, at: Long, slot: Int) =
                Row(label, if (slot in info.held) NOT_COPIED else "Saved ${clock(at)}", Action.Load(slot), slot, enabled = slot !in info.held)
            info.savedAt[SaveStates.RESUME]?.let { add(left("Where you left off", it, SaveStates.RESUME)) }
            // The two kept before it: a Start chosen by mistake left the long session here.
            info.savedAt[SaveStates.RESUME_BEFORE]?.let { add(left("Where you left off before", it, SaveStates.RESUME_BEFORE)) }
            info.savedAt[SaveStates.RESUME_BEFORE_THAT]?.let { add(left("Where you left off before that", it, SaveStates.RESUME_BEFORE_THAT)) }
            for (slot in 1..SaveStates.SLOTS) {
                val at = info.savedAt[slot]
                add(Row("Slot $slot", at?.let { "Saved ${clock(it)}" } ?: "Empty", Action.Load(slot), slot, enabled = at != null))
            }
            info.savedAt[SaveStates.BEFORE_LOAD]?.let { add(Row("Before the last load", "Saved ${clock(it)}", Action.Load(SaveStates.BEFORE_LOAD), SaveStates.BEFORE_LOAD)) }
            add(Row("Back", action = Action.Back))
        }
        Page.ACHIEVEMENTS -> info.achievements.orEmpty().map {
            Row(
                (if (it.unlocked) "★ " else "") + it.title,
                listOf(it.description, "${it.points} point${if (it.points == 1) "" else "s"}", it.progress.takeIf { p -> p.isNotEmpty() && !it.unlocked })
                    .filterNotNull().filter { d -> d.isNotEmpty() }.joinToString(" · "),
                Action.Nothing,
                badge = it.badge.ifEmpty { null },
            )
        } + Row("Back", action = Action.Back)
    }

    const val OFF_IN_HARDCORE = "Off in hardcore"
    const val NOT_COPIED = "Not now: your newer save couldn't be copied"

    /**
     * The row after a move of [step] from [index], skipping rows that can't be picked: a fresh
     * press past an end wraps round, a held one ([repeatCount] above 0) stops there (Wrap).
     */
    fun move(rows: List<Row>, index: Int, step: Int, repeatCount: Int = 1): Int =
        app.genkan.input.Wrap.stepUsable(index, rows.size, step, repeatCount) { rows[it].enabled }

    /** The page a row's [action] leads to from [page]; null when it leaves the page as it is (or closes the menu). */
    fun pageAfter(page: Page, action: Action): Page? = when (action) {
        Action.OpenSave -> Page.SAVE
        Action.OpenLoad -> Page.LOAD
        Action.OpenAchievements -> Page.ACHIEVEMENTS
        Action.Back -> if (page == Page.MAIN) null else Page.MAIN
        else -> null
    }

    /** Whether [action] closes the menu (the game goes on, or ends). */
    fun closes(action: Action): Boolean =
        action == Action.Continue || action == Action.Quit || action == Action.Reader || action == Action.Manual || action is Action.Load
}
