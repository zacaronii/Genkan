package app.genkan.core

import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * Moves a game's states between its core ([take], [give]) and [states], one in memory at a time: a
 * Wii's at 2x is over 130 MB, and the player's whole Java heap 256 MB. So each step that has a
 * state in hand is a function of its own, which gives back no more than how it went: a variable of a
 * caller that goes on is kept until that caller returns in a build that can be debugged, used again or
 * not. And one at a time across threads (leaving the game while it loads a slot).
 */
class StateMover(private val states: SaveStates, private val take: () -> ByteArray, private val give: (ByteArray) -> Boolean) {

    sealed interface Loaded {
        data class Done(val savedAt: Long) : Loaded
        /** The core refused it; [back]: it was given the state it was in before again. */
        data class Refused(val back: Boolean) : Loaded
        /** Nothing was given to the core. */
        data class NotRead(val read: SaveStates.Read) : Loaded
    }

    /** Takes the core's state into [slot] ([SaveStates.write]); its size, 0 when the core gave none. */
    @Synchronized fun keep(slot: Int, rotate: Boolean = true): Int {
        val state = take()
        if (state.isNotEmpty()) states.write(slot, state, rotate)
        return state.size
    }

    /** Takes the core's state into [file], gzipped, for a memory snapshot; its size, 0 when the core gave none. */
    @Synchronized fun keepIn(file: File): Long {
        val state = take()
        if (state.isNotEmpty()) GZIPOutputStream(file.outputStream()).use { it.write(state) }
        return state.size.toLong()
    }

    /** Gives the core [slot]'s state, where it is first kept in [SaveStates.BEFORE_LOAD], and given back when it refuses. */
    @Synchronized fun load(slot: Int): Loaded {
        val kept = slot != SaveStates.BEFORE_LOAD && runCatching { keep(SaveStates.BEFORE_LOAD) > 0 }.getOrDefault(false)
        val loaded = hand(slot)
        // A core that refuses a state may have read part of it: the game goes back to where it was.
        return if (loaded is Loaded.Refused && kept) Loaded.Refused(back = hand(SaveStates.BEFORE_LOAD) is Loaded.Done) else loaded
    }

    /** Gives the core [slot]'s state, and nothing more: for a game that only just started. */
    @Synchronized fun hand(slot: Int): Loaded = try {
        when (val read = states.read(slot)) {
            is SaveStates.Read.State -> if (give(read.bytes)) Loaded.Done(read.savedAt) else Loaded.Refused(back = false)
            else -> Loaded.NotRead(read)
        }
    } catch (e: OutOfMemoryError) {
        // The game plays on as it was: no reason to end it.
        Loaded.NotRead(SaveStates.Read.Unreadable("there isn't enough memory for it"))
    }
}
