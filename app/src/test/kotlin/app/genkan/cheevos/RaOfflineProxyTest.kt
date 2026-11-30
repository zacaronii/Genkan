package app.genkan.cheevos

import app.genkan.ui.AchievementsText
import app.genkan.ui.ProxyLine
import app.genkan.ui.RetroAchievementsText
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
