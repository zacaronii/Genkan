package app.genkan.cheevos

import app.genkan.core.PauseMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RetroAchievementsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `consoles map to RetroAchievements' own ids, and an unknown one to none`() {
        assertEquals(3, RetroAchievements.consoleId("snes"))
        assertEquals(5, RetroAchievements.consoleId("gba"))
        assertEquals(12, RetroAchievements.consoleId("psx"))
        assertEquals(21, RetroAchievements.consoleId("ps2"))
        assertEquals(16, RetroAchievements.consoleId("ngc"))
        assertEquals(62, RetroAchievements.consoleId("3ds"))
        assertNull(RetroAchievements.consoleId("switch"))
    }

    @Test
    fun `the user agent names Genkan with a numeric version, the system and rcheevos`() {
        val agent = RetroAchievements.userAgent("0.0.1", "13")
        assertEquals("Genkan/0.0.1 (Android 13) rcheevos/12.5", agent)
        assertTrue(Regex("""^Genkan/\d+(\.\d+)* \(""").containsMatchIn(agent))
    }

    @Test
    fun `the native list reads, as a list or one achievement, and junk is none`() {
        val json = """[{"id":12,"points":5,"unlocked":true,"unlockTime":1796000000,"progress":"","title":"First \"step\"","description":"Do it","badge":"https://x/b.png"},
            {"id":13,"points":10,"unlocked":false,"unlockTime":0,"progress":"3/10","title":"More","description":"Again","badge":"https://x/l.png"}]"""
        val list = RetroAchievements.parse(json)
        assertEquals(2, list.size)
        assertEquals("First \"step\"", list[0].title)
        assertTrue(list[0].unlocked)
        assertEquals("3/10", list[1].progress)
        assertEquals(12, RetroAchievements.parse("""{"id":12,"points":5,"title":"One"}""").single().id)
        assertTrue(RetroAchievements.parse("not json").isEmpty())
    }

    @Test
    fun `the server's warnings aren't achievements`() {
        val warning = """{"id":101000001,"points":0,"title":"Warning: Example","description":"Not accepted"}"""
        assertTrue(RetroAchievements.parse(warning).isEmpty())
        assertEquals(listOf(12), RetroAchievements.parse("""[$warning,{"id":12,"points":5,"title":"One"}]""").map { it.id })
    }

    @Test
    fun `a sign-in keeps the name and token, or says why not`() {
        val done = RetroAchievements.signInAnswer("""{"Success":true,"User":"player","Token":"abc123","Score":10}""")
        assertEquals(RetroAchievements.SignIn.Done(RaAccount("player", "abc123")), done)
        val refused = RetroAchievements.signInAnswer("""{"Success":false,"Error":"Invalid User/Password combination. Please try again"}""")
        assertEquals("Invalid User/Password combination. Please try again", (refused as RetroAchievements.SignIn.Refused).reason)
        assertTrue(RetroAchievements.signInAnswer("<html>") is RetroAchievements.SignIn.Refused)
    }

    @Test
    fun `the account file holds the name and token only, and signing out deletes it`() {
        val file = File(folder.root, RaAccounts.FILE)
        val accounts = RaAccounts(file)
        assertNull(accounts.read())
        accounts.save(RaAccount("player", "abc123"))
        assertEquals(RaAccount("player", "abc123"), RaAccounts(file).read())
        assertFalse(file.readText().contains("password", ignoreCase = true))
        assertEquals(setOf("user", "token"), org.json.JSONObject(file.readText()).keys().asSequence().toSet())
        accounts.save(null)
        assertFalse(file.exists())
        assertNull(accounts.account.value)
    }

    @Test
    fun `the pause menu lists the game's achievements, and its main page says how many are earned`() {
        val list = listOf(
            RaAchievement(1, "Done", "Did it", 5, true, 1, "", ""),
            RaAchievement(2, "Not yet", "Do more", 1, false, 0, "2/5", ""),
        )
        val clock: (Long) -> String = { "t" }
        val main = PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(achievements = list), clock)
        assertEquals("1 of 2 earned", main.single { it.label == "Achievements" }.detail)
        assertTrue(PauseMenu.rows(PauseMenu.Page.MAIN, PauseMenu.Info(), clock).none { it.label == "Achievements" })
        val page = PauseMenu.rows(PauseMenu.Page.ACHIEVEMENTS, PauseMenu.Info(achievements = list), clock)
        assertEquals(listOf("★ Done", "Not yet", "Back"), page.map { it.label })
        assertEquals("Did it · 5 points", page[0].detail)
        assertEquals("Do more · 1 point · 2/5", page[1].detail)
        assertEquals(PauseMenu.Page.ACHIEVEMENTS, PauseMenu.pageAfter(PauseMenu.Page.MAIN, PauseMenu.Action.OpenAchievements))
        assertEquals("Achievement unlocked: Done · 5 points", AchievementsSession.unlockNotice(list[0]))
    }
}
