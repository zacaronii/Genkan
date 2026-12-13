package app.genkan.core

import android.app.Application
import app.genkan.core.Ps2Cards.Cards
import app.genkan.core.Ps2Cards.Game
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Which memory card each PS2 game gets, and that none is lost, shared or empty without a word. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class Ps2CardsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var storage: File
    private lateinit var shared: File
    private val folder get() = File(storage, "Genkan/saves/lrps2")
    private val backups get() = File(storage, "Genkan/save-backups/lrps2")
    private val cards get() = Ps2Cards(storage, shared) { 1_700_000_000_000 }

    private val one = Game(1, "Sample (Japan).iso", "Sample", 1000)
    private val two = Game(2, "Sample (Japan).iso", "Sample, another", 2000)

    @Before
    fun folders() {
        storage = temp.newFolder("storage")
        shared = temp.newFolder("system")
    }

    private fun saved(mark: Int) = TestCards.saved(mark)
    private fun File.holds(bytes: ByteArray) = assertArrayEquals(bytes, readBytes())

    private fun ready(game: Game, library: List<Game> = listOf(game), open: Boolean = false) = cards.forLaunch(game, library, open).let {
        assertTrue("$it", it is Cards.Ready)
        it as Cards.Ready
    }

    private fun refused(game: Game) = (cards.forLaunch(game, listOf(game)) as Cards.Failed).reason

    @Test
    fun `with no shared card a game starts with a formatted one, after the game's file`() {
        val made = ready(one)
        assertEquals(File(folder, "Sample (Japan).ps2"), made.first)
        made.first.holds(Ps2Card.formatted(1_700_000_000_000))
        assertNull(made.second)
        assertNull(made.note)
    }

    @Test
    fun `blank shared cards are nothing to copy`() {
        for (name in listOf("Mcd001.ps2", "Mcd002.ps2")) File(shared, name).writeBytes(ByteArray(Ps2Card.SIZE) { -1 })
        val made = ready(one)
        made.first.holds(Ps2Card.formatted(1_700_000_000_000))
        assertNull(made.second)
        assertFalse(backups.exists())
    }

    @Test
    fun `a shared card with saves is copied whole, said once, and left as it is`() {
        val card = File(shared, "Mcd001.ps2").apply { writeBytes(saved(1)); setLastModified(1_600_000_000_000) }
        val made = ready(one)
        made.first.holds(saved(1))
        assertNull(made.second)
        assertEquals("Its memory card starts as a copy of the one all PS2 games had", made.note)
        File(backups, "shared/Mcd001.ps2").holds(saved(1))
        // What the game writes stays its own.
        made.first.writeBytes(saved(9))
        card.holds(saved(1))
        assertEquals(1_600_000_000_000, card.lastModified())
        val again = ready(one)
        again.first.holds(saved(9))
        assertNull(again.note)
        ready(two, listOf(one, two)).first.holds(saved(1))
    }

    @Test
    fun `slot 2's saves come along`() {
        File(shared, "Mcd002.ps2").writeBytes(saved(2))
        val made = ready(one)
        made.first.holds(Ps2Card.formatted(1_700_000_000_000))
        assertEquals(File(folder, "Sample (Japan) (card 2).ps2"), made.second)
        made.second!!.holds(saved(2))
        assertEquals(made.copy(note = null), ready(one))
    }

    @Test
    fun `a shared card that can't be read stops the start`() {
        File(shared, "Mcd001.ps2").mkdirs()
        assertTrue(refused(one).startsWith("Not started: its memory card"))
        assertFalse(File(folder, "Sample (Japan).ps2").exists())
        assertFalse(File(folder, Ps2Cards.LIST).exists())
    }

    @Test
    fun `a copy that can't be made stops the start, and the next one makes it`() {
        File(shared, "Mcd001.ps2").writeBytes(saved(1))
        // In the way of the file written beside the card's place.
        val inTheWay = File(folder, "Sample (Japan).ps2.genkan-part").apply { mkdirs(); File(this, "x").writeText("x") }
        refused(one)
        assertFalse(File(folder, "Sample (Japan).ps2").exists())
        assertFalse(File(folder, Ps2Cards.LIST).exists())
        inTheWay.deleteRecursively()
        ready(one).first.holds(saved(1))
    }

    @Test
    fun `a folder that can't be made stops the start`() {
        File(storage, "Genkan").writeText("a file")
        assertTrue(refused(one).contains("All files access"))
    }

    @Test
    fun `a list that can't be written stops the start, and the card made is the game's next time`() {
        val inTheWay = File(folder, Ps2Cards.LIST + ".genkan-part").apply { mkdirs(); File(this, "x").writeText("x") }
        refused(one)
        inTheWay.deleteRecursively()
        assertEquals("Sample (Japan).ps2", ready(one).first.name)
    }

    @Test
    fun `two games of one name have a card each`() {
        ready(one, listOf(one, two)).first.writeBytes(saved(1))
        val second = ready(two, listOf(one, two)).first
        assertEquals("Sample (Japan) (2).ps2", second.name)
        second.writeBytes(saved(2))
        ready(one, listOf(one, two)).first.holds(saved(1))
        ready(two, listOf(one, two)).first.holds(saved(2))
    }

    @Test
    fun `names that differ only in case, or in their type, are one name`() {
        ready(one)
        // Shared storage takes the two for one file.
        val other = Game(3, "SAMPLE (Japan).chd", "Third", 3)
        assertEquals("SAMPLE (Japan) (3).ps2", ready(other, listOf(one, other)).first.name)
    }

    @Test
    fun `a game isn't given another's second card`() {
        ready(one)
        val named = Game(4, "Sample (Japan) (card 2).iso", "Fourth", 4)
        assertEquals("Sample (Japan) (card 2) (4).ps2", ready(named, listOf(one, named)).first.name)
    }

    @Test
    fun `a renamed game keeps its card`() {
        val card = ready(one).first.apply { writeBytes(saved(1)) }
        val renamed = one.copy(file = "Sample 1 (Japan).iso")
        assertEquals(card, ready(renamed).first)
        // And again, from the name it has now: by its file and its title at once, the size being the same.
        assertEquals(card, ready(renamed.copy(file = "First.iso", name = "First")).first)
    }

    @Test
    fun `a new game of a renamed one's old name has its own card`() {
        ready(one).first.writeBytes(saved(1))
        val renamed = one.copy(file = "Sample 1 (Japan).iso")
        ready(renamed)
        val new = ready(two, listOf(renamed, two)).first
        assertEquals("Sample (Japan) (2).ps2", new.name)
        ready(renamed, listOf(renamed, two)).first.holds(saved(1))
    }

    @Test
    fun `a game with another id in RomM keeps its card, unless the old one is still there`() {
        ready(one).first.writeBytes(saved(1))
        val moved = one.copy(id = 50)
        assertNotEquals("Sample (Japan).ps2", ready(moved, listOf(one, moved)).first.name)
        // Another server: its id 1 is another game.
        val other = Game(1, "Other.iso", "Other", 5)
        File(folder, Ps2Cards.LIST).delete()
        ready(one)
        File(folder, "Sample (Japan) (50).ps2").delete()
        assertEquals("Other.ps2", ready(other, listOf(other, moved)).first.name)
        ready(moved, listOf(other, moved)).first.holds(saved(1))
    }

    @Test
    fun `cards are found by their names when the list is lost or can't be read`() {
        ready(one).first.writeBytes(saved(1))
        ready(two, listOf(one, two)).first.writeBytes(saved(2))
        for (left in listOf(null, "", "{\"cards\":", "{}")) {
            File(folder, Ps2Cards.LIST).run { if (left == null) delete() else writeText(left) }
            ready(two, listOf(one, two)).first.holds(saved(2))
            ready(one, listOf(one, two)).first.holds(saved(1))
        }
    }

    @Test
    fun `a list that can't be opened stops the start`() {
        File(folder, Ps2Cards.LIST).mkdirs()
        refused(one)
    }

    @Test
    fun `the card is copied before each play, not while the game is open`() {
        val card = ready(one).first
        ready(one)
        val last = File(backups, "Sample (Japan)/last-play.ps2")
        assertFalse("an empty card is nothing to keep", last.exists())
        card.writeBytes(saved(1))
        card.setLastModified(1_600_000_000_000)
        ready(one)
        last.holds(saved(1))
        assertEquals(1_600_000_000_000, last.lastModified())
        card.writeBytes(saved(2))
        ready(one, open = true)
        last.holds(saved(1))
        ready(one)
        last.holds(saved(2))
    }

    @Test
    fun `a play whose copy couldn't be kept says so and starts`() {
        ready(one).first.writeBytes(saved(1))
        backups.parentFile!!.mkdirs()
        backups.writeText("a file")
        assertEquals("No copy of its memory card could be kept", ready(one).note)
    }

    @Test
    fun `a card that's gone is made again, said, and its last copy stays`() {
        val card = ready(one).first.apply { writeBytes(saved(1)) }
        ready(one)
        card.writeBytes(ByteArray(0))
        val made = ready(one)
        made.first.holds(Ps2Card.formatted(1_700_000_000_000))
        assertEquals("Its memory card was gone: this is a new one (the old one's last copy is Genkan/save-backups/lrps2/Sample (Japan)/gone-1700000000000.ps2)", made.note)
        made.first.writeBytes(saved(2))
        ready(one)
        File(backups, "Sample (Japan)/gone-1700000000000.ps2").holds(saved(1))
        File(backups, "Sample (Japan)/last-play.ps2").holds(saved(2))
    }

    @Test
    fun `the second card stays when only the first is gone`() {
        File(shared, "Mcd002.ps2").writeBytes(saved(2))
        val made = ready(one)
        made.second!!.writeBytes(saved(3))
        made.first.delete()
        ready(one).second!!.holds(saved(3))
    }

    @Test
    fun `a card that can't be read stops the start`() {
        val card = ready(one).first
        card.delete()
        File(card, "x").apply { parentFile!!.mkdirs() }.writeText("x")
        assertTrue(refused(one).contains("can't be read"))
    }

    @Test
    fun `a long name leaves room for what comes after it`() {
        val long = Game(7, "あ".repeat(80) + ".iso", "Long", 7)
        val made = ready(long).first
        assertTrue(made.name.toByteArray().size < 210)
    }

    @Test
    fun `a folder's name has no type`() {
        assertEquals("Sample Vol.2.ps2", ready(Game(8, "Sample Vol.2", "Volume", 8)).first.name)
    }

    private val last get() = File(backups, "Sample (Japan)/last-play.ps2")
    private val firstCard get() = File(folder, "Sample (Japan).ps2")

    @Test
    fun `a damaged card never goes over its last good copy, and the game doesn't start`() {
        val damaged = mapOf(
            "cut short" to saved(2).copyOf(100_000),
            "broken chain" to TestCards.broken(2),
            "blank" to ByteArray(Ps2Card.SIZE) { -1 },
        )
        for ((what, bytes) in damaged) {
            File(storage, "Genkan").deleteRecursively()
            ready(one).first.writeBytes(saved(1))
            ready(one)
            last.holds(saved(1))
            firstCard.writeBytes(bytes)
            // Its time the same as the copy's, too: damage doesn't always change it.
            firstCard.setLastModified(last.lastModified())
            repeat(2) {
                val reason = refused(one)
                assertTrue("$what: $reason", reason.contains("Sample (Japan).ps2 in Genkan/saves/lrps2 is damaged") && reason.contains("Genkan/save-backups/lrps2/Sample (Japan)/last-play.ps2"))
            }
            last.holds(saved(1))
            firstCard.holds(bytes)
        }
        // As the message says: the copy put back plays again.
        firstCard.writeBytes(last.readBytes())
        assertNull(ready(one).note)
    }

    @Test
    fun `a damaged card with no copy says so, and deleted it's a new one`() {
        ready(one).first.writeBytes(TestCards.broken(1))
        assertTrue(refused(one).contains("no copy of it"))
        assertFalse(last.exists())
        firstCard.delete()
        assertEquals("Its memory card was gone: this is a new one", ready(one).note)
    }

    @Test
    fun `a blank card that never was more is the game's to format`() {
        ready(one).first.writeBytes(ByteArray(Ps2Card.SIZE) { -1 })
        assertNull(ready(one).note)
    }

    @Test
    fun `a damaged second card stops the start too, also when the first is gone`() {
        File(shared, "Mcd002.ps2").writeBytes(saved(2))
        val made = ready(one)
        ready(one)
        made.second!!.writeBytes(TestCards.broken(3))
        assertTrue(refused(one).contains("(card 2).ps2"))
        made.first.delete()
        assertTrue(refused(one).contains("(card 2).ps2"))
        assertFalse(made.first.exists())
        File(backups, "Sample (Japan) (card 2)/last-play.ps2").holds(saved(2))
    }

    @Test
    fun `a damaged shared card isn't given to a game, and that's said`() {
        File(shared, "Mcd001.ps2").writeBytes(TestCards.broken(1))
        File(shared, "Mcd002.ps2").writeBytes(saved(2))
        val made = ready(one)
        made.first.holds(Ps2Card.formatted(1_700_000_000_000))
        made.second!!.holds(saved(2))
        assertTrue(made.note!!, made.note!!.contains("is damaged and wasn't copied (it's in Genkan/save-backups/lrps2/shared/Mcd001.ps2)"))
        File(backups, "shared/Mcd001.ps2").holds(TestCards.broken(1))
        assertNull(ready(one).note)
    }

    @Test
    fun `a second card that's gone is said once, and its last copy stays`() {
        File(shared, "Mcd002.ps2").writeBytes(saved(2))
        val second = ready(one).second!!
        ready(one)
        for (gone in listOf<() -> Unit>({ second.delete() }, { second.writeBytes(ByteArray(0)) })) {
            second.writeBytes(saved(3))
            ready(one)
            gone()
            val start = ready(one)
            assertNull(start.second)
            assertEquals("Its second memory card was gone (the old one's last copy is Genkan/save-backups/lrps2/Sample (Japan) (card 2)/gone-1700000000000.ps2)", start.note)
            assertNull(ready(one).note)
            File(backups, "Sample (Japan) (card 2)/gone-1700000000000.ps2").holds(saved(3))
        }
    }

    @Test
    fun `with both cards gone, both last copies stay`() {
        File(shared, "Mcd002.ps2").writeBytes(saved(2))
        val made = ready(one)
        made.first.writeBytes(saved(4))
        made.second!!.writeBytes(saved(5))
        ready(one)
        made.first.delete()
        made.second!!.delete()
        val again = ready(one)
        again.second!!.holds(saved(2))
        assertTrue(again.note!!, again.note!!.contains("was gone: this is a new one") && again.note!!.contains("second memory card was gone"))
        ready(one)
        File(backups, "Sample (Japan)/gone-1700000000000.ps2").holds(saved(4))
        File(backups, "Sample (Japan) (card 2)/gone-1700000000000.ps2").holds(saved(5))
    }

    @Test
    fun `with the list lost, a card two games could own isn't guessed at`() {
        ready(one, listOf(one, two)).first.writeBytes(saved(1))
        File(folder, Ps2Cards.LIST).delete()
        val start = ready(two, listOf(one, two))
        assertEquals("Sample (Japan) (2).ps2", start.first.name)
        assertTrue(start.note!!, start.note!!.contains("Sample (Japan).ps2 may be this one's, so it wasn't used"))
        // The other has its own by now, so it's the first one's: still said.
        val first = ready(one, listOf(one, two))
        first.first.holds(saved(1))
        assertTrue(first.note!!, first.note!!.contains("Sample (Japan).ps2 was taken as this one's"))
        assertNull(ready(one, listOf(one, two)).note)
    }

    @Test
    fun `an empty card two games could own is taken without a word`() {
        ready(one, listOf(one, two))
        File(folder, Ps2Cards.LIST).delete()
        val start = ready(two, listOf(one, two))
        assertEquals("Sample (Japan).ps2", start.first.name)
        assertNull(start.note)
    }

    @Test
    fun `with the list lost, a card with the game's id is its own whatever else is there`() {
        ready(one, listOf(one, two)).first.writeBytes(saved(1))
        ready(two, listOf(one, two)).first.writeBytes(saved(2))
        File(folder, Ps2Cards.LIST).delete()
        val start = ready(two, listOf(one, two))
        start.first.holds(saved(2))
        assertNull(start.note)
        // And with the other game's gone, its name free.
        File(folder, Ps2Cards.LIST).delete()
        firstCard.delete()
        ready(two, listOf(one, two)).first.holds(saved(2))
    }
}
