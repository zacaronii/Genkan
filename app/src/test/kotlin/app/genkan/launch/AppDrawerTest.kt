package app.genkan.launch

import android.content.pm.ApplicationInfo
import app.genkan.input.PadKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppDrawerTest {
    private val assistant = DrawerApp("Game assistant", "com.odin.gameassistant/com.ro.gameassistant.activity.MainActivity")
    private val azahar = DrawerApp("Azahar", "org.azahar_emu.azahar")
    private val listedEmulator = DrawerApp("Lemuroid", "com.swordfish.lemuroid")
    private val familyEmulator = DrawerApp("PPSSPP", "org.ppsspp.ppssppgold")
    private val shizuku = DrawerApp("Shizuku", "moe.shizuku.privileged.api")
    private val madeUpGame = DrawerApp("Made-up Game", "com.example.game", ApplicationInfo.CATEGORY_GAME)
    private val player = DrawerApp("Made-up Player", "com.example.player", ApplicationInfo.CATEGORY_VIDEO)
    private val reader = DrawerApp("Made-up Reader", "com.example.reader")
    private val apps = listOf(azahar, assistant, madeUpGame, player, reader, shizuku)
    private val emulators = setOf("org.azahar_emu.azahar")

    @Test
    fun `emulators, tools and games are shown by default, the rest hidden`() {
        assertEquals(DrawerRow.EMULATORS, AppDrawer.kindOf(azahar, emulators))
        assertEquals(DrawerRow.EMULATORS, AppDrawer.kindOf(listedEmulator, emulators))
        assertEquals(DrawerRow.EMULATORS, AppDrawer.kindOf(familyEmulator, emptySet()))
        // The Thor's own tools sit with the other tools, not in a row of their own.
        assertEquals(DrawerRow.TOOLS, AppDrawer.kindOf(assistant, emulators))
        assertEquals(DrawerRow.TOOLS, AppDrawer.kindOf(shizuku, emulators))
        assertEquals(DrawerRow.GAMES, AppDrawer.kindOf(madeUpGame, emulators))
        assertNull(AppDrawer.kindOf(player, emulators))
        assertNull(AppDrawer.kindOf(reader, emulators))
        val rows = AppDrawer.rows(apps, AppChoices(), emulators)
        assertEquals(listOf(DrawerRow.EMULATORS, DrawerRow.TOOLS, DrawerRow.GAMES), rows.map { it.first })
        assertEquals(listOf(assistant, shizuku), rows[1].second)
    }

    @Test
    fun `show hidden lists every hidden app in its own row, last`() {
        val rows = AppDrawer.rows(apps, AppChoices(), emulators, showHidden = true)
        assertEquals(listOf(DrawerRow.EMULATORS, DrawerRow.TOOLS, DrawerRow.GAMES, DrawerRow.HIDDEN), rows.map { it.first })
        assertEquals(listOf(player, reader), rows.last().second)
        // With nothing hidden, no Hidden row.
        assertEquals(listOf(DrawerRow.EMULATORS), AppDrawer.rows(listOf(azahar), AppChoices(), emulators, showHidden = true).map { it.first })
    }

    @Test
    fun `pinned apps come first in pin order, hidden or not, an uninstalled one left out`() {
        val choices = AppChoices(pinned = listOf(reader.target, "com.example.gone", azahar.target))
        val rows = AppDrawer.rows(apps, choices, emulators)
        assertEquals(listOf(DrawerRow.PINNED, DrawerRow.EMULATORS, DrawerRow.TOOLS, DrawerRow.GAMES, DrawerRow.OTHER), rows.map { it.first })
        assertEquals(listOf(reader, azahar), rows.first().second)
        // A pinned app stays in its own row too; one hidden by default is listed under Other.
        assertEquals(listOf(azahar), rows.single { it.first == DrawerRow.EMULATORS }.second)
        assertEquals(listOf(reader), rows.single { it.first == DrawerRow.OTHER }.second)
        assertEquals(emptyList<Any>(), AppDrawer.rows(emptyList(), choices, emulators))
    }

    @Test
    fun `Y hides an app shown by default and shows it again`() {
        val hidden = AppDrawer.toggleHidden(AppChoices(), azahar, emulators)
        assertEquals(AppChoices(hidden = setOf(azahar.target)), hidden)
        assertEquals(false, AppDrawer.visible(azahar, hidden, emulators))
        assertEquals(listOf(azahar), AppDrawer.rows(apps, hidden, emulators, showHidden = true).last().second.filter { it == azahar })
        val back = AppDrawer.toggleHidden(hidden, azahar, emulators)
        assertEquals(AppChoices(), back)
    }

    @Test
    fun `Y shows an app hidden by default, under Other, and hides it again`() {
        val shown = AppDrawer.toggleHidden(AppChoices(), reader, emulators)
        assertEquals(AppChoices(shown = setOf(reader.target)), shown)
        assertEquals(listOf(reader), AppDrawer.rows(apps, shown, emulators).single { it.first == DrawerRow.OTHER }.second)
        assertEquals(AppChoices(hidden = setOf(reader.target)), AppDrawer.toggleHidden(shown, reader, emulators))
    }

    @Test
    fun `hiding a pinned app unpins it, and pinning a hidden one shows it`() {
        val pinned = AppChoices(pinned = listOf(azahar.target))
        assertEquals(AppChoices(hidden = setOf(azahar.target)), AppDrawer.toggleHidden(pinned, azahar, emulators))
        val pinnedFromHidden = AppDrawer.togglePin(AppChoices(hidden = setOf(azahar.target)), azahar.target)
        assertEquals(AppChoices(pinned = listOf(azahar.target)), pinnedFromHidden)
        assertEquals(true, AppDrawer.visible(azahar, pinnedFromHidden, emulators))
        // Pinning an app hidden by default shows it while pinned; unpinned, it's hidden again.
        val pinnedReader = AppDrawer.togglePin(AppChoices(), reader.target)
        assertEquals(true, AppDrawer.visible(reader, pinnedReader, emulators))
        assertEquals(false, AppDrawer.visible(reader, AppDrawer.togglePin(pinnedReader, reader.target), emulators))
    }

    @Test
    fun `X pins an app at the end, and again takes it out`() {
        assertEquals(listOf("a", "b"), AppDrawer.togglePin(AppChoices(pinned = listOf("a")), "b").pinned)
        assertEquals(listOf("b"), AppDrawer.togglePin(AppChoices(pinned = listOf("a", "b")), "a").pinned)
    }

    @Test
    fun `the pad moves along a row and between rows, onto the nearest app`() {
        val sizes = listOf(2, 5, 1)
        assertEquals(AppDrawer.Focus(0, 1), AppDrawer.move(AppDrawer.Focus(0, 0), PadKey.RIGHT, sizes))
        assertEquals(AppDrawer.Focus(0, 1), AppDrawer.move(AppDrawer.Focus(0, 1), PadKey.RIGHT, sizes))
        assertEquals(AppDrawer.Focus(1, 1), AppDrawer.move(AppDrawer.Focus(0, 1), PadKey.DOWN, sizes))
        assertEquals(AppDrawer.Focus(2, 0), AppDrawer.move(AppDrawer.Focus(1, 4), PadKey.DOWN, sizes))
        assertEquals(AppDrawer.Focus(0, 0), AppDrawer.move(AppDrawer.Focus(0, 0), PadKey.UP, sizes))
        assertEquals(AppDrawer.Focus(2, 0), AppDrawer.move(AppDrawer.Focus(2, 0), PadKey.DOWN, sizes))
        assertNull(AppDrawer.move(AppDrawer.Focus(0, 0), PadKey.A, sizes))
        assertNull(AppDrawer.move(AppDrawer.Focus(0, 0), PadKey.LEFT, emptyList()))
        // Rows wrap round on a fresh press; a held one stops (above). Columns never wrap.
        assertEquals(AppDrawer.Focus(2, 0), AppDrawer.move(AppDrawer.Focus(0, 1), PadKey.UP, sizes, repeatCount = 0))
        assertEquals(AppDrawer.Focus(0, 0), AppDrawer.move(AppDrawer.Focus(2, 0), PadKey.DOWN, sizes, repeatCount = 0))
        assertEquals(AppDrawer.Focus(0, 1), AppDrawer.move(AppDrawer.Focus(0, 1), PadKey.RIGHT, sizes, repeatCount = 0))
    }

    @Test
    fun `B on the console strip opens the drawer, not on the games and not a held key`() {
        assertEquals(true, AppDrawer.opens(onStrip = true, PadKey.B, repeatCount = 0))
        // On the games B goes back to the strip.
        assertEquals(false, AppDrawer.opens(onStrip = false, PadKey.B, repeatCount = 0))
        assertEquals(false, AppDrawer.opens(onStrip = true, PadKey.B, repeatCount = 1))
        assertEquals(false, AppDrawer.opens(onStrip = true, PadKey.A, repeatCount = 0))
        // Android's Back arrives as B too, but leaves the strip as it is.
        assertEquals(false, AppDrawer.opens(onStrip = true, PadKey.B, repeatCount = 0, fromBack = true))
    }

    @Test
    fun `the pad stays on the same app as rows come and go`() {
        val plain = AppDrawer.rows(apps, AppChoices(), emulators)
        assertEquals(AppDrawer.Focus(0, 0), AppDrawer.focusOf(plain, azahar.target, DrawerRow.EMULATORS))
        // Pinned from its own row: Pinned comes above, it stays in its own row, now one lower.
        val pinned = AppDrawer.rows(apps, AppChoices(pinned = listOf(azahar.target)), emulators)
        assertEquals(AppDrawer.Focus(1, 0), AppDrawer.focusOf(pinned, azahar.target, DrawerRow.EMULATORS))
        // Shown from the Hidden row: found again under Other.
        val shown = AppDrawer.rows(apps, AppChoices(shown = setOf(reader.target)), emulators, showHidden = true)
        assertEquals(AppDrawer.Focus(3, 0), AppDrawer.focusOf(shown, reader.target, DrawerRow.HIDDEN))
        assertNull(AppDrawer.focusOf(plain, "com.example.gone", null))
    }
}
