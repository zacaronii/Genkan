package app.genkan.cheevos

import com.swordfish.libretrodroid.Cheevos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadNoticeTest {
    private fun notice(result: Int, gameId: Int = 0, achievements: Int = 0, hardcore: Boolean = false, path: String = "/roms/game.iso") =
        AchievementsSession.loadNotice(result, gameId, achievements, unlocked = 2, hardcore = hardcore, path = path)

    @Test
    fun `a game RetroAchievements doesn't know stays quiet`() {
        assertNull(notice(Cheevos.RESULT_UNKNOWN_GAME))
        assertNull(notice(0, gameId = 12, achievements = 0))
        // In hardcore its rules lift, which is worth saying.
        assertTrue(notice(Cheevos.RESULT_UNKNOWN_GAME, hardcore = true)!!.contains("rules are off"))
    }

    @Test
    fun `a compressed disc image RetroAchievements can't read stays quiet`() {
        for (ext in listOf("rvz", "wia", "gcz", "ciso", "wbfs", "cso", "zso", "RVZ")) {
            assertNull(ext, notice(Cheevos.RESULT_INVALID_STATE, path = "/roms/a game (v1.0).$ext"))
        }
        assertEquals(
            "RetroAchievements can't identify this game's file. Hardcore's rules are off for this game",
            notice(Cheevos.RESULT_INVALID_STATE, hardcore = true, path = "/roms/game.rvz"),
        )
        // Any other failure of such a file is still one.
        assertEquals("RetroAchievements couldn't load this game's achievements", notice(-27, path = "/roms/game.rvz"))
    }

    @Test
    fun `a failure is said in Genkan's words`() {
        assertEquals("RetroAchievements can't identify this game's file", notice(Cheevos.RESULT_INVALID_STATE))
        assertEquals("RetroAchievements couldn't load this game's achievements", notice(-27))
    }

    @Test
    fun `rcheevos' own words never reach the notice`() {
        val said = mutableListOf<String>()
        val session = AchievementsSession(RaAccount("u", "t"), 16, "ua", say = { said += it })
        session.gameLoaded(Cheevos.RESULT_INVALID_STATE, "hash generation failed", "", 0, 0, 0)
        session.gameLoaded(Cheevos.RESULT_UNKNOWN_GAME, "Unknown game", "", 0, 0, 0)
        assertEquals(1, said.size)
        assertFalse(said.single().contains("hash generation"))
    }

    @Test
    fun `a game with achievements says how many are earned`() {
        assertEquals("RetroAchievements: 2 of 10 earned", notice(0, gameId = 12, achievements = 10))
    }
}
