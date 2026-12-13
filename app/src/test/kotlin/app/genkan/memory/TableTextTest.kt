package app.genkan.memory

import app.genkan.yomikata.CharTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TableTextTest {

    // Human's codes (Yomikata tables/human-kana.tbl): kana in gojuon order from 0x0050, high byte first.
    private val table = CharTable.parse(
        listOf(
            "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん"
                .mapIndexed { i, c -> "%04X=%c".format(0x50 + i, c) }.joinToString("\n") +
                "\n0088=だ\n008D=ば\n009C=ゃ\n009F=っ\n0003=・\n",
        ),
    )

    private fun codes(vararg parts: Any): ByteArray = parts.flatMap { part ->
        when (part) {
            is String -> part.map { c -> listOf(0x50 + "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん".indexOf(c).also { require(it >= 0) { "$c" } }) }
                .flatten().map { it }.let { list -> list.flatMap { listOf((it shr 8).toByte(), it.toByte()) } }
            is Int -> listOf((part shr 8).toByte(), part.toByte())
            else -> error(part)
        }
    }.toByteArray()

    // Moonlight Syndrome's first line: 「・・・あんなのだったら / もっと早く帰ってくればよかった」.
    private val line = codes(0xFFFA, 0x0001, 0x0003, 0x0003, 0x0003, "あんなの", 0x0088, 0x009F, "たら", 0xFFFE,
        "も", 0x009F, "と", 0x0104, "く", 0x0105, 0x009F, "てくれ", 0x008D, "よか", 0x009F, "た", 0x0042, 0xFFFF)

    @Test
    fun `the kana come from the table and the kanji from OCR`() {
        val reader = TableText(table)
        val ram = byteArrayOf(0x11) + line + ByteArray(8) // odd address, as in the game's buffer
        val ocr = "o.あんなのだったらもっと早く帰ってくればよなった▼"
        val probe = reader.probes(ocr).first()
        val hit = MemoryScan.find(ram, probe).single()
        assertEquals(1, hit % 2)
        val tokens = reader.tokens(ram, 1, ram.size)
        assertEquals("・・・あんなのだったらもっと早く帰ってくればよかった", reader.correct(tokens, ocr))
        assertEquals(mapOf("0104" to '早', "0105" to '帰'), reader.learned()) // ▼ isn't learned for 0042
    }

    @Test
    fun `kanji two lines agreed on beat a misreading`() {
        val reader = TableText(table)
        val tokens = reader.tokens(line, 0, line.size)
        reader.correct(tokens, "あんなのだったらもっと早く帰ってくればよかった")
        reader.correct(tokens, "あんなのだったらもっと早く帰ってくればよかった")
        assertEquals("・・・あんなのだったらもっと早く帰ってくればよかった", reader.correct(tokens, "あんなのだったらもっと旱く帰ってくればよかった"))
    }

    @Test
    fun `a little-endian table's controls end its lines`() {
        // Twilight Syndrome's codes (Yomikata tables/ps1/SLPS-00102.tbl): あ = 01 00, controls 0x8xxx.
        val kana = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん"
        val twilight = CharTable.parse(listOf(kana.mapIndexed { i, c -> "%02X00=%c".format(1 + i, c) }.joinToString("\n")))
        fun le(text: String) = text.flatMap { c -> listOf((kana.indexOf(c) + 1).toByte(), 0) }.toByteArray()
        val ram = le("ほかのせりふ") + byteArrayOf(0x00, 0x81.toByte()) + le("うしろから") + byteArrayOf(0x22, 0x01) + le("こえてくる") + byteArrayOf(0x08, 0x84.toByte()) + le("つぎのせりふ")
        val reader = TableText(twilight)
        assertEquals("うしろから聞こえてくる", reader.correct(reader.tokens(ram, 0, ram.size), "うしろから聞こえてくる"))
    }

    @Test
    fun `other text isn't forced onto the codes`() {
        val reader = TableText(table)
        assertNull(reader.correct(reader.tokens(line, 0, line.size), "まったくちがうせりふをいう"))
    }

    // Made up: kana in one byte, kanji in two, the second of which can be a kana's code (the catalog's `cut` and its test).
    private val mixed = CharTable.parse(listOf("4A=あ\n4B=い\n4C=う\n4D=え\n4E=お\n4F=か\nF90C=山\nF94A=川\n/00\n"))

    private fun hex(s: String) = s.split(" ").filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun said(tokens: List<TableText.Token>) = tokens.joinToString(" ") {
        when (it) {
            is TableText.Token.Known -> it.text
            is TableText.Token.Unknown -> "?${it.code}"
            is TableText.Token.Control -> "/${it.code}"
        }
    }

    @Test
    fun `codes of two widths are cut as the catalog cuts them`() {
        val reader = TableText(mixed, unit = 1)
        fun cut(data: String) = hex(data).let { said(reader.tokens(it, 0, it.size)) }
        // A kanji whose second byte is a kana's code; one the table lacks; a byte it lacks; half a code last.
        assertEquals("あ 山 川 い ?F9FF あ ?77 /00", cut("4A F9 0C F9 4A 4B F9 FF 4A 77 00 F9"))
        for ((data, codes) in listOf("4A" to "あ", "F9 0C 4A" to "山 あ", "4A 00" to "あ /00", "4A F9" to "あ", "F9" to "", "" to "")) {
            assertEquals(data, codes, cut(data))
        }
        // The end given is the end, also in the middle of a code.
        assertEquals("あ", said(reader.tokens(hex("4A F9 0C"), 0, 2)))
    }

    @Test
    fun `a line of two widths keeps its kanji, from wherever the codes are cut`() {
        // From the second byte of the code before: not read together with what was found.
        assertEquals("あ い", said(TableText(mixed, unit = 1).let { hex("F9 F9 4A 4B").let { ram -> it.tokensAround(ram, hit = 2, before = 1, until = ram.size) } }))
        val line = "4A F9 4A 4B F9 0C 4A 4B 4C 4D 4E F9 FF 4F"
        val ocr = "あ川い山あいうえお海か"
        for (ahead in listOf("", "00", "00 00", "F9 0C 00", "4B F9 0C 00")) {
            val reader = TableText(mixed, unit = 1)
            val ram = hex("$ahead $line 00 4A 4A")
            val hit = MemoryScan.find(ram, reader.probes(ocr).first()).single()
            for (before in 0..hit) {
                val text = reader.correct(reader.tokensAround(ram, hit, before, ram.size), ocr)
                if (before >= hex(ahead).let { hit - it.size }) assertEquals("[$ahead] $before", ocr, text)
                // Cut off on the way: never a kanji's second byte as a kana.
                else assertEquals("[$ahead] $before", true, text == null || ocr.endsWith(text))
            }
        }
    }
}
