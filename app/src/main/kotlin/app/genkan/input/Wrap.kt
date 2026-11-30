package app.genkan.input

/**
 * How a list moves at its ends, the same in every menu: a fresh press past an end wraps round to
 * the other end, and a held direction (a key's repeats) stops at the end, so holding down to
 * reach the bottom never flies past it to the top.
 */
object Wrap {

    /**
     * The index after a step of [delta] from [index] in a list of [size]; [repeatCount] is the key
     * event's (0 for a fresh press). A step of more than one keeps to the list when held and wraps
     * by its remainder when fresh.
     */
    fun step(index: Int, size: Int, delta: Int, repeatCount: Int): Int {
        if (size <= 0) return 0
        val from = index.coerceIn(0, size - 1)
        val to = from + delta
        if (to in 0 until size) return to
        return if (repeatCount == 0) Math.floorMod(to, size) else to.coerceIn(0, size - 1)
    }

    /**
     * Like [step] over [size] rows of which only those [usable] can be landed on: rows that can't
     * are skipped. A held direction stops at the last usable row; a fresh press wraps to the first
     * usable one from the other end. [index] itself when no other row is usable.
     */
    fun stepUsable(index: Int, size: Int, delta: Int, repeatCount: Int, usable: (Int) -> Boolean): Int {
        if (size <= 0 || delta == 0) return index
        val dir = if (delta > 0) 1 else -1
        var at = index
        repeat(size) {
            val next = at + dir
            at = when {
                next in 0 until size -> next
                repeatCount == 0 -> Math.floorMod(next, size)
                else -> return index
            }
            if (at == index) return index
            if (usable(at)) return at
        }
        return index
    }
}
