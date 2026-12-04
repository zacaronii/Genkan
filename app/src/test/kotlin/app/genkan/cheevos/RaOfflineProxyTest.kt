package app.genkan.cheevos

import app.genkan.ui.AchievementsText
import app.genkan.ui.ProxyLine
import app.genkan.ui.RetroAchievementsText
import com.swordfish.libretrodroid.Cheevos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RaOfflineProxyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `the proxy's status reads, and junk is none`() {
        val status = RaOfflineProxy.parse(
            """{"running":true,"shouldBeRunning":true,"online":false,"host":"127.0.0.1:8080","queue":{"count":0},"pendingAwards":{"count":3,"state":"waiting"}}""",
        )
        assertEquals(RaOfflineProxy.Status(running = true, online = false, host = "127.0.0.1:8080", pending = 3), status)
        assertNull(RaOfflineProxy.parse("not json"))
        assertEquals(0, RaOfflineProxy.parse("""{"running":false}""")!!.pending)
    }

    @Test
    fun `rcheevos is pointed at the proxy's host over HTTP, only while it runs`() {
        assertEquals("http://127.0.0.1:8080", RaOfflineProxy.serverFor(RaOfflineProxy.Status(true, true, "127.0.0.1:8080", 0)))
        assertEquals("http://127.0.0.1:9000", RaOfflineProxy.serverFor(RaOfflineProxy.Status(true, true, "http://127.0.0.1:9000", 0)))
        assertNull(RaOfflineProxy.serverFor(RaOfflineProxy.Status(false, true, "127.0.0.1:8080", 0)))
        assertNull(RaOfflineProxy.serverFor(RaOfflineProxy.Status(true, true, null, 0)))
        assertNull(RaOfflineProxy.serverFor(null))
    }

    @Test
    fun `the server choice is kept, direct until switched`() {
        val file = File(folder.root, RaSettings.FILE)
        assertFalse(RaSettings(file).viaProxy())
        RaSettings(file).setViaProxy(true)
        assertTrue(RaSettings(file).viaProxy())
        RaSettings(file).setViaProxy(false)
        assertFalse(RaSettings(file).viaProxy())
    }

    @Test
    fun `hardcore is off until turned on, and keeps the server choice`() {
        val file = File(folder.root, RaSettings.FILE)
        assertFalse(RaSettings(file).hardcore())
        RaSettings(file).setViaProxy(true)
        RaSettings(file).setHardcore(true)
        assertTrue(RaSettings(file).hardcore())
        assertTrue(RaSettings(file).viaProxy())
        RaSettings(file).setHardcore(false)
        assertFalse(RaSettings(file).hardcore())
        assertTrue(RaSettings(file).viaProxy())
    }

    @Test
    fun `hardcore's rules hold from the start, and lift only when no achievements will run`() {
        fun session(hardcore: Boolean) = AchievementsSession(RaAccount("u", "t"), 7, "ua", say = {}, hardcore = hardcore)
        assertFalse(session(false).rulesApply)
        val known = session(true)
        assertTrue(known.rulesApply)
        known.gameLoaded(0, "", "", 1234, 10, 2)
        assertTrue(known.rulesApply)
        val unknown = session(true)
        unknown.gameLoaded(Cheevos.RESULT_UNKNOWN_GAME, "Unknown game", "", 0, 0, 0)
        assertFalse(unknown.rulesApply)
        val failed = session(true)
        failed.gameLoaded(-1, "offline", "", 0, 0, 0)
        assertFalse(failed.rulesApply)
        val refused = session(true)
        refused.loggedIn(-1, "bad token")
        assertFalse(refused.rulesApply)
    }

    @Test
    fun `the settings say plainly what hardcore does, and that it may count as softcore`() {
        assertEquals("Hardcore: off", RetroAchievementsText.hardcoreRow(false))
        val note = RetroAchievementsText.HARDCORE_NOTE
        for (part in listOf("no Continue", "no state loads", "no fast-forward", "restarts the game", "as softcore until it recognises Genkan", "softcore only")) {
            assertTrue(part, note.contains(part))
        }
    }

    @Test
    fun `the settings say where unlocks go and what the proxy holds`() {
        assertEquals("Server: RetroAchievements directly", RetroAchievementsText.serverRow(false))
        assertTrue(RetroAchievementsText.serverRow(true).contains("softcore only"))
        assertTrue(RetroAchievementsText.proxyLine(ProxyLine.NotInstalled).startsWith("RAOfflineProxy isn't installed"))
        assertEquals(
            "RAOfflineProxy is running, offline, 2 unlocks waiting to be sent.",
            RetroAchievementsText.proxyLine(ProxyLine.Found(RaOfflineProxy.Status(true, false, "h", 2))),
        )
        assertTrue(RetroAchievementsText.proxyLine(ProxyLine.Found(RaOfflineProxy.Status(false, false, null, 0))).contains("not running"))
    }

    @Test
    fun `the details show the last seen list, and where it's kept`() {
        val list = listOf(RaAchievement(1, "One", "Did it", 5, true, 1, "", ""), RaAchievement(2, "Two", "", 10, false, 0, "1/3", ""))
        assertEquals("Achievements: 1 of 2 earned", AchievementsText.button(list))
        assertEquals("1 of 2 earned · 5 of 15 points, as last seen while playing", AchievementsText.summary(list))
        assertEquals("10 points · 1/3", AchievementsText.detail(list[1]))
        assertEquals(File(File(folder.root, "retroachievements"), "42.json"), RetroAchievements.cacheFile(folder.root, 42))
    }
}
