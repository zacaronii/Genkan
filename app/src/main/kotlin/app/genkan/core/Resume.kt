package app.genkan.core

import android.view.KeyEvent

/** The game's save is another, newer one than where it was left: a copy of it was made as the game started ([COPIED]), or couldn't be. */
enum class NewerSave { COPIED, NOT_COPIED }

/**
 * Resume where you left off, in the built-in player: as a game is left (quit, Home, sleep) its
 * state is kept in its own file ([SaveStates.RESUME]), never in a slot of the player's; when the
 * game starts again it offers Continue (that state) or Start (as it boots), and Start deletes
 * nothing. The state is written whole before it replaces the one before (SaveStates.write), which
 * is kept as its `.bak`.
 *
 * When the save isn't the one the game was left with, but a newer one (RomM's came down, or the game
 * was played elsewhere), going on from the state and saving there would replace it. Then Start comes
 * first, Continue says so and asks once more, and the newer save is copied aside before the game
 * starts ([NewerSave], SaveSync.newerThanResume). With no copy there's no Continue.
 */
object Resume {
    /** When the kept state was taken, when [read] (the resume file) is one this core can continue from; else null. */
    fun offer(read: SaveStates.Read): Long? = when (read) {
        is SaveStates.Read.Present -> read.savedAt
        is SaveStates.Read.State -> read.savedAt
        else -> null
    }

    /**
     * Whether leaving now keeps where the game is: it has loaded, its Continue/Start question has
     * been answered (a game left while asking is still where it booted, and the state kept before
     * stays), and it isn't already closing or failed.
     */
    fun keeps(loaded: Boolean, asking: Boolean, quitting: Boolean, failed: Boolean): Boolean =
        loaded && !asking && !quitting && !failed

    /** How a resume state taken now is kept. */
    enum class Keep {
        /** Newest, the kept ones moved along (the oldest let go). */
        ROTATE,
        /** In the newest's place, the others as they are. */
        REPLACE,
        /** Not at all: the kept ones stay as they are. */
        SKIP,
    }

    /** A play shorter than this (from the game's first frame, or the Continue/Start answer) is a short one. */
    const val SHORT_PLAY_MS = 60_000L

    /**
     * How a resume state taken now is kept, so a short play can't push a long one out:
     * - while the newest waits for its discs ([SaveStates.missing], [waiting]), nothing is kept over it,
     *   unless the player chose to have this play kept ([Choice.START_KEPT], [chosen]): then it is, however short;
     * - a play that already kept one replaces its own (a pause, then the quit: one rotation a play);
     * - a play of [SHORT_PLAY_MS] or more rotates;
     * - a short play that continued from the newest replaces it (it carries on from it);
     * - a short play that started fresh (Start by mistake, a quick look) keeps nothing, unless
     *   there's no resume state at all.
     */
    fun keepAs(keptThisPlay: Boolean, playedMs: Long, continued: Boolean, hasNewest: Boolean, waiting: Boolean = false, chosen: Boolean = false): Keep = when {
        waiting && !chosen -> Keep.SKIP
        keptThisPlay -> Keep.REPLACE
        playedMs >= SHORT_PLAY_MS || !hasNewest || chosen -> Keep.ROTATE
        continued -> Keep.REPLACE
        else -> Keep.SKIP
    }

    /**
     * The question's choices; [BACK] is only in the second one, asked for a [NewerSave]. [START_KEPT]
     * is only offered over a state that waits for its discs: this play is kept in its place, and it
     * moves back along the kept ones. Without it a game whose disc never comes back would never continue again.
     */
    enum class Choice { CONTINUE, START, START_KEPT, BACK }

    /**
     * The question as it stands: [newer] as the game started, and whether Continue was chosen over it
     * and is asked again ([again]). [discs]: the state can't be continued from with the discs here,
     * said as [DiscNote.missing] does.
     */
    data class Question(val savedAt: String, val newer: NewerSave? = null, val again: Boolean = false, val discs: String? = null) {
        /** Its choices, left to right; the first is the one picked first. */
        val choices: List<Choice> = when {
            discs != null -> listOf(Choice.START, Choice.START_KEPT)
            again -> listOf(Choice.BACK, Choice.CONTINUE)
            newer == NewerSave.COPIED -> listOf(Choice.START, Choice.CONTINUE)
            newer == NewerSave.NOT_COPIED -> listOf(Choice.START)
            else -> listOf(Choice.CONTINUE, Choice.START)
        }

        val text: String = when {
            discs != null -> "You left this game at $savedAt\non $discs, so you can't continue from there now.\n" +
                "Start: that place stays, and where you stop this time isn't kept.\n" +
                "Start and keep my place: you continue from where you stop this time. The old place moves back in the list under Load."
            again -> "Your save is newer than where you left off.\nIf you go on from there and save in the game, the newer save is replaced.\n" +
                "A copy of it is in Genkan/save-backups."
            newer == NewerSave.COPIED -> "You left this game at $savedAt\nYour save is newer than that"
            newer == NewerSave.NOT_COPIED -> "You left this game at $savedAt\nYour save is newer than that and couldn't be copied, so you can't continue from there now"
            else -> "You left this game at $savedAt"
        }

        fun label(choice: Choice): String = when (choice) {
            Choice.CONTINUE -> if (newer != null && !again) "Continue from before the newer save" else "Continue"
            Choice.START -> "Start"
            Choice.START_KEPT -> "Start and keep my place"
            Choice.BACK -> "Back"
        }

        /** The choice after a move from [current] ([step] -1 or +1), staying at either end. */
        fun move(current: Choice, step: Int): Choice = choices[(choices.indexOf(current) + step).coerceIn(choices.indices)]

        /** What [choice] leads to: another question, or null when it's answered (the state is loaded on CONTINUE alone). */
        fun next(choice: Choice): Question? = when {
            choice == Choice.BACK -> copy(again = false)
            choice == Choice.CONTINUE && newer != null && !again -> copy(again = true)
            else -> null
        }
    }

    /** What a key pressed while the question is up does. */
    sealed interface QuestionKey {
        data class Move(val step: Int) : QuestionKey
        /** The choice the question is on. */
        data object Answer : QuestionKey
        /** Select+Start, the player's quit chord: it closes the game as it does anywhere else. */
        data object Quit : QuestionKey
        data object Nothing : QuestionKey
    }

    /**
     * A fresh press of [keyCode] while the question is up, with Select held down or not
     * ([selectHeld]): left and right (D-pad, shoulders) move, a face button or Start answers, and
     * Start with Select held quits.
     */
    fun questionKey(keyCode: Int, selectHeld: Boolean): QuestionKey = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BUTTON_L1 -> QuestionKey.Move(-1)
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_R1 -> QuestionKey.Move(+1)
        KeyEvent.KEYCODE_BUTTON_START -> if (selectHeld) QuestionKey.Quit else QuestionKey.Answer
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> QuestionKey.Answer
        else -> QuestionKey.Nothing
    }
}
