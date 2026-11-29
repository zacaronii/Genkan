package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GamePlayersTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a game's own player is kept, read again from the file, and goes back to Automatic`() {
        val dir = File(folder.root, "tuning")
        GamePlayers(dir).set(42, CoreCatalog.EXTERNAL)
        GamePlayers(dir).set(7, "lrps2")
        assertEquals(CoreCatalog.EXTERNAL, GamePlayers(dir).choice(42))
        assertEquals("lrps2", GamePlayers(dir).choice(7))
        GamePlayers(dir).set(42, null)
        assertNull(GamePlayers(dir).choice(42))
        assertEquals("lrps2", GamePlayers(dir).choice(7))
    }

    @Test
    fun `no file, or one that doesn't read, is Automatic for every game`() {
        val dir = File(folder.root, "tuning").apply { mkdirs() }
        assertNull(GamePlayers(dir).choice(42))
        File(dir, GamePlayers.FILE).writeText("{not json")
        assertNull(GamePlayers(dir).choice(42))
    }

    @Test
    fun `a game's choice wins over its console's, and Automatic follows the console`() {
        try {
            // The console on the built-in core: a game set to the app goes to the app, the others stay.
            CoreCatalog.choice = emptyMap()
            assertNull(CoreCatalog.forGame("ps2", CoreCatalog.EXTERNAL, debug = false))
            assertEquals("lrps2", CoreCatalog.forGame("ps2", null, debug = false)!!.id)
            // The console on the app: a game set to the built-in core still plays there.
            CoreCatalog.choice = mapOf("ps2" to CoreCatalog.EXTERNAL)
            assertEquals("lrps2", CoreCatalog.forGame("ps2", "lrps2", debug = false)!!.id)
            assertNull(CoreCatalog.forGame("ps2", null, debug = false))
            // A choice that isn't one of the console's cores (since dropped) counts as Automatic.
            assertNull(CoreCatalog.forGame("ps2", "gone", debug = false))
        } finally {
            CoreCatalog.choice = emptyMap()
        }
    }

    @Test
    fun `a game's row cycles Automatic, each way its console has, and Automatic again`() {
        assertEquals("lrps2", PlayerChoice.gameNext("ps2", null, debug = false))
        assertEquals(CoreCatalog.EXTERNAL, PlayerChoice.gameNext("ps2", "lrps2", debug = false))
        assertNull(PlayerChoice.gameNext("ps2", CoreCatalog.EXTERNAL, debug = false))
        assertEquals("lrps2", PlayerChoice.gameNext("ps2", "gone", debug = false))
    }

    @Test
    fun `the Plays with row says the game's own, else its console's or the default, and is there only with a choice`() {
        assertEquals(
            SettingRow(GameSettings.PLAYS_WITH, "Plays with", "ARMSX2", SettingSource.GAME),
            GameSettings.playsWith("ps2", emptyMap(), CoreCatalog.EXTERNAL, debug = false),
        )
        assertEquals(
            SettingRow(GameSettings.PLAYS_WITH, "Plays with", "ARMSX2", SettingSource.CONSOLE),
            GameSettings.playsWith("ps2", mapOf("ps2" to CoreCatalog.EXTERNAL), null, debug = false),
        )
        assertEquals(
            SettingRow(GameSettings.PLAYS_WITH, "Plays with", "LRPS2 (built in)", SettingSource.DEFAULT),
            GameSettings.playsWith("ps2", emptyMap(), null, debug = false),
        )
        // The Saturn has one way to play: no row.
        assertNull(GameSettings.playsWith("saturn", emptyMap(), null, debug = false))
    }
}
