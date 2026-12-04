package app.genkan.cheevos

import app.genkan.library.GameEntity
import com.swordfish.libretrodroid.Cheevos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** RomM's hash, for a game whose file can't be hashed on the device: when it's used, and when never. */
class KnownHashTest {
    @get:Rule val folder = TemporaryFolder()

    private val hash = "0123456789abcdef0123456789abcdef"
    private fun game(size: Long, raHash: String? = hash) =
        GameEntity(1, 11, "ngc", "Example Quest", "example quest", "example.rvz", size, null, false, raHash = raHash)

    private fun file(name: String, size: Int = 100) = File(folder.root, name).apply { writeBytes(ByteArray(size)) }

    @Test
    fun `only for a format that can't be hashed, at the size RomM hashed`() {
        assertEquals(hash, RetroAchievements.knownHash(game(100), file("a game (v1.0).rvz")))
        assertNull("another size", RetroAchievements.knownHash(game(101), file("a.rvz")))
        assertNull("a file that can be hashed", RetroAchievements.knownHash(game(100), file("a.iso")))
        assertNull("no hash", RetroAchievements.knownHash(game(100, raHash = null), file("a.rvz")))
        assertNull("not a hash", RetroAchievements.knownHash(game(100, raHash = "x"), file("a.rvz")))
        assertNull("no file", RetroAchievements.knownHash(game(0), File(folder.root, "gone.rvz")))
    }

    @Test
    fun `a playlist is judged by the disc it lists`() {
        for (ext in listOf("rvz", "wia", "gcz", "ciso", "wbfs", "cso", "zso", "RVZ")) assertTrue(ext, RetroAchievements.unreadable(file("disc.$ext")))
        assertFalse(RetroAchievements.unreadable(file("disc.chd")))
        val list = File(folder.root, "game.m3u").apply { writeText("# discs\ndisc.cso\n") }
        assertTrue(RetroAchievements.unreadable(list))
        list.writeText("disc.chd\n")
        assertFalse(RetroAchievements.unreadable(list))
        assertFalse(RetroAchievements.unreadable(File(folder.root, "gone.m3u")))
    }

    private val loaded = LinkedBlockingQueue<String>()
    private val said = mutableListOf<String>()
    private fun session(hardcore: Boolean = false, known: String? = hash) =
        AchievementsSession(RaAccount("u", "t"), 16, "ua", say = { said += it }, hardcore = hardcore, knownHash = known, loadByHash = loaded::add)

    private fun AchievementsSession.hashFails() = gameLoaded(Cheevos.RESULT_INVALID_STATE, "hash generation failed", "", 0, 0, 0)

    @Test
    fun `a file that can't be hashed loads by RomM's hash, quietly and once`() {
        val session = session()
        session.hashFails()
        assertEquals(hash, loaded.poll(5, TimeUnit.SECONDS))
        assertTrue(said.isEmpty())
        session.gameLoaded(0, "", "Example Quest", 1234, 10, 2)
        assertEquals(listOf("RetroAchievements: 2 of 10 earned"), said)
        session.hashFails()
        assertNull(loaded.poll(200, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `never in hardcore, and hardcore can't be turned on after it`() {
        val hardcore = session(hardcore = true)
        hardcore.hashFails()
        assertNull(loaded.poll(200, TimeUnit.MILLISECONDS))
        assertFalse(hardcore.rulesApply)
        assertTrue(said.single().contains("rules are off"))

        val softcore = session()
        softcore.hashFails()
        assertTrue(softcore.softcoreOnly)
        softcore.setHardcore(true)
        assertFalse(softcore.hardcore)
    }

    @Test
    fun `any other failure doesn't use it`() {
        session().gameLoaded(Cheevos.RESULT_UNKNOWN_GAME, "Unknown game", "", 0, 0, 0)
        session().gameLoaded(-32, "offline", "", 0, 0, 0)
        session(known = null).hashFails()
        assertNull(loaded.poll(200, TimeUnit.MILLISECONDS))
    }
}
