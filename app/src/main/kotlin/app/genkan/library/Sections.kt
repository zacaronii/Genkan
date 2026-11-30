package app.genkan.library

/**
 * A shelf's sections, for L2 and R2's jumps: a title's first letter (A to Z) for one in Latin
 * letters, its kana row (あ か さ た な は ま や ら わ) for one that starts in kana, 漢 for one that
 * starts in kanji, and # for a digit or anything else. A jump goes to the first game of the
 * previous or next section in the list as it stands, whatever its order.
 */
object Sections {
    /** The kana rows, each by its first kana and the kana in it (hiragana; katakana are folded in). */
    private val ROWS: List<Pair<String, String>> = listOf(
        "あ" to "あいうえおぁぃぅぇぉゔ",
        "か" to "かきくけこがぎぐげご",
        "さ" to "さしすせそざじずぜぞ",
        "た" to "たちつてとだぢづでどっ",
        "な" to "なにぬねの",
        "は" to "はひふへほばびぶべぼぱぴぷぺぽ",
        "ま" to "まみむめも",
        "や" to "やゆよゃゅょ",
        "ら" to "らりるれろ",
        "わ" to "わゐゑをんゎ",
    )
    private val ROW_OF: Map<Char, String> = buildMap { ROWS.forEach { (row, kana) -> kana.forEach { put(it, row) } } }

    /** Kanji's section. */
    const val KANJI = "漢"

    /** Digits' and everything else's section. */
    const val OTHER = "#"

    /** The section [title] (its sort title) falls in. */
    fun of(title: String): String {
        val c = title.trimStart().firstOrNull() ?: return OTHER
        val upper = c.uppercaseChar()
        return when {
            upper in 'A'..'Z' -> upper.toString()
            // Katakana fold onto hiragana: the same row.
            c in 'ァ'..'ヶ' -> ROW_OF[c - 0x60] ?: OTHER
            c in 'ぁ'..'ゖ' -> ROW_OF[c] ?: OTHER
            Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN -> KANJI
            else -> OTHER
        }
    }

    /**
     * Where a jump from [index] lands in [titles] (the shelf's sort titles, in order): forward
     * ([forward]) to the first title of the next section, or back to the first of this section,
     * or of the one before when already there. [index] itself at either end.
     */
    fun jump(titles: List<String>, index: Int, forward: Boolean): Int {
        if (titles.isEmpty()) return 0
        val at = index.coerceIn(0, titles.size - 1)
        val here = of(titles[at])
        return if (forward) {
            (at + 1 until titles.size).firstOrNull { of(titles[it]) != here } ?: at
        } else {
            val start = startOf(titles, at)
            if (start < at) start else if (start == 0) 0 else startOf(titles, start - 1)
        }
    }

    /** The first index of the run of one section that [index] is in. */
    private fun startOf(titles: List<String>, index: Int): Int {
        val section = of(titles[index])
        var i = index
        while (i > 0 && of(titles[i - 1]) == section) i--
        return i
    }
}
