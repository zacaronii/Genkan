package app.genkan.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The drive of a Disk System game on [sides] sides, as far as Genkan knows it: FCEUmm doesn't say
 * which side is in, only its states do. It starts on the first side; after that it's what Genkan
 * changed ([change]) or a state loaded ([loaded]).
 *
 * FCEUmm has two buttons for it: one takes the disk out or puts it in, the other picks the next side
 * while it's out. So a drive taken for another than it is gives the wrong side, or no disk at all.
 */
class FdsDrive(val sides: Int) {
    /** The side in, from 0, or picked while the drive is empty. */
    @Volatile var side = 0
        private set
    @Volatile private var empty = false

    /** What to press to have another side in: the disk [out] first, unless it is, then [turns] sides on, then in again. */
    data class Change(val out: Boolean, val turns: Int)

    /** Side [to] (from 0) is put in: what to press for it, null for a side the disk doesn't have. */
    fun change(to: Int): Change? {
        if (to !in 0 until sides) return null
        return Change(out = !empty, turns = Math.floorMod(to - side, sides)).also {
            side = to
            empty = false
        }
    }

    /** Whether side [index] is in, not only picked. */
    fun has(index: Int): Boolean = side == index && !empty

    /** The core was given [state], or gave it just now: its drive is as it says. One that doesn't say leaves this as it is. */
    fun loaded(state: ByteArray) {
        val (picked, inserted) = read(state) ?: return
        if (picked !in 0 until sides) return
        side = picked
        empty = inserted == EMPTY
    }

    companion object {
        private const val EMPTY = 0xFF
        private const val HEADER = 16
        /** A section: its kind (a byte) and its length; in it, values: their name (four letters) and length. */
        private const val SECTION = 5
        private const val VALUE = 8

        /**
         * The side picked and the one inserted ([EMPTY]: none) in an FCEUmm [state], null where it
         * doesn't say both. Walked by its lengths, not searched: the game's memory is in it too. A
         * state can come from anywhere, so any length past its end ends the walk.
         */
        private fun read(state: ByteArray): Pair<Int, Int>? {
            if (state.size < HEADER || String(state, 0, 3, Charsets.US_ASCII) != "FCS") return null
            val lengths = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN)
            var picked: Int? = null
            var inserted: Int? = null
            var section = HEADER
            while (section <= state.size - SECTION) {
                val length = lengths.getInt(section + 1)
                var value = section + SECTION
                if (length < 0 || length > state.size - value) break
                val end = value + length
                while (value <= end - VALUE) {
                    val size = lengths.getInt(value + 4)
                    val data = value + VALUE
                    if (size < 0 || size > end - data) break
                    if (size == 1) when (String(state, value, 4, Charsets.US_ASCII)) {
                        "SELD" -> picked = state[data].toInt() and 0xFF
                        "INDI" -> inserted = state[data].toInt() and 0xFF
                    }
                    value = data + size
                }
                section = end
            }
            return (picked ?: return null) to (inserted ?: return null)
        }
    }
}
