package app.genkan.launch

import android.content.pm.ApplicationInfo
import app.genkan.input.PadKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppDrawerTest {
    private val assistant = DrawerApp("Game assistant", "com.odin.gameassistant/com.ro.gameassistant.activity.MainActivity")
    private val azahar = DrawerApp("Azahar", "org.azahar_emu.azahar")
    private val madeUpGame = DrawerApp("Made-up Game", "com.example.game", ApplicationInfo.CATEGORY_GAME)
    private val player = DrawerApp("Made-up Player", "com.example.player", ApplicationInfo.CATEGORY_VIDEO)
    private val reader = DrawerApp("Made-up Reader", "com.example.reader")
    private val apps = listOf(azahar, assistant, madeUpGame, player, reader)
    private val emulators = setOf("org.azahar_emu.azahar")

    @Test
    fun `each app goes in its row, the Thor's tools, emulators and games, media, and the rest`() {
        assertEquals(DrawerRow.THOR, AppDrawer.rowOf(assistant, emulators))
        assertEquals(DrawerRow.EMULATORS, AppDrawer.rowOf(azahar, emulators))
        assertEquals(DrawerRow.EMULATORS, AppDrawer.rowOf(madeUpGame, emulators))
        assertEquals(DrawerRow.MEDIA, AppDrawer.rowOf(player, emulators))
        assertEquals(DrawerRow.OTHER, AppDrawer.rowOf(reader, emulators))
    }

    @Test
    fun `favorites come first in the order pinned, an uninstalled one left out, and empty rows aren't there`() {
        val rows = AppDrawer.rows(apps, listOf(reader.target, "com.example.gone", azahar.target), emulators)
        assertEquals(listOf(DrawerRow.FAVORITES, DrawerRow.THOR, DrawerRow.EMULATORS, DrawerRow.MEDIA, DrawerRow.OTHER), rows.map { it.first })
        assertEquals(listOf(reader, azahar), rows.first().second)
        // A favorite stays in its own row too.
        assertEquals(listOf(azahar, madeUpGame), rows.single { it.first == DrawerRow.EMULATORS }.second)
        assertEquals(listOf(DrawerRow.OTHER), AppDrawer.rows(listOf(reader), emptyList(), emulators).map { it.first })
        assertEquals(emptyList<Any>(), AppDrawer.rows(emptyList(), listOf(reader.target), emulators))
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
    }

    @Test
    fun `X pins an app at the end, and again takes it out`() {
        assertEquals(listOf("a", "b"), AppDrawer.togglePin(listOf("a"), "b"))
        assertEquals(listOf("b"), AppDrawer.togglePin(listOf("a", "b"), "a"))
    }
}

class AppFavoritesTest {
    @Test
    fun `favorites are kept in order, read back whole, and nothing stored is none`() {
        val pinned = listOf("com.example.reader", "com.odin.settings/com.ro.settings.activity.MainSettingsActivity")
        assertEquals(pinned, AppFavorites.decode(AppFavorites.encode(pinned)))
        assertEquals(emptyList<String>(), AppFavorites.decode(null))
        assertEquals(emptyList<String>(), AppFavorites.decode(""))
    }
}
