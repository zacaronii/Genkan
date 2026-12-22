package app.genkan.core

import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Holds the game and lets it go ([set], which waits for the emulation thread) in the order asked:
 * a quick touch and close of the popup must not end with the game held.
 */
class GameHold(private val scope: CoroutineScope, io: CoroutineDispatcher = Dispatchers.IO, private val set: (Boolean) -> Unit) {
    private val inOrder = io.limitedParallelism(1)

    /** Asks for it without waiting. */
    fun ask(held: Boolean) {
        scope.launch(inOrder) { set(held) }
    }

    /** Returns once it's so. */
    suspend fun now(held: Boolean) = withContext(inOrder) { set(held) }
}

/** Which lookup the popup over the game waits for: a slow one's answer can come when it's no longer wanted. */
class PopupTurn(
    /** Past every number an earlier player used: the launcher outlives them. */
    start: Long = SystemClock.elapsedRealtime(),
) {
    enum class Answer {
        SHOW,
        /** The player went on to something else (its menu, the reader, the background): not shown, and nothing is open. */
        DROP,
        /** A later tap has its own answer coming. */
        LATER,
    }

    /** The last lookup's number. */
    var latest = start
        private set

    /** A lookup starts; its number, for [answer]. */
    fun next(): Long = ++latest

    /** What to do with lookup [turn]'s answer, the player [inFront] with no menu over the game or not. */
    fun answer(turn: Long, inFront: Boolean): Answer = when {
        turn != latest -> Answer.LATER
        !inFront -> Answer.DROP
        else -> Answer.SHOW
    }
}

/**
 * What the popup shows, as the launcher keeps it for its buttons ([value]), by lookup number
 * ([PopupTurn]): a close and the next lookup are separate calls, and can arrive the other way round.
 */
class PopupShown<T : Any> {
    private var turn = Long.MIN_VALUE
    var value: T? = null

    /** Lookup [turn] starts, with nothing shown yet; false when a later one already has. */
    fun begin(turn: Long): Boolean {
        if (turn < this.turn) return false
        this.turn = turn
        value = null
        return true
    }

    /** The popup closed after lookup [turn]: a later one's stays. */
    fun closed(turn: Long) {
        if (turn >= this.turn) value = null
    }
}
