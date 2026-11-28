package app.genkan.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppsShelfTest {
    private val own = "app.genkan"
    private val launchable = listOf(
        "Odin Launcher" to "com.odin.odinlauncher",
        "Launcher3" to "com.android.launcher3",
        "Made-up Reader" to "com.example.reader",
        "游戏助手" to "com.odin.gameassistant",
        "Genkan" to own,
        "Made-up Reader" to "com.example.reader",
    )
    private val homes = setOf("com.odin.odinlauncher", "com.android.launcher3", own)

    @Test
    fun `no home screen is offered, Genkan neither, each app once`() {
        val shelf = AppsShelf.entries(launchable, homes, own, installed = { false })
        assertEquals(listOf(AppEntry("Made-up Reader", "com.example.reader")), shelf)
    }

    @Test
    fun `the Thor's tools come by plain names and their components, where they're installed`() {
        val installed = setOf("com.odin.gameassistant", "com.odin.settings")
        val shelf = AppsShelf.entries(launchable, homes, own, installed = { it in installed })
        assertEquals(
            listOf(
                AppEntry("Game assistant", "com.odin.gameassistant/com.ro.gameassistant.activity.MainActivity"),
                AppEntry("Made-up Reader", "com.example.reader"),
                AppEntry("Thor settings", "com.odin.settings/com.ro.settings.activity.MainSettingsActivity"),
            ),
            shelf,
        )
    }

    @Test
    fun `a tool that's also a home screen isn't offered`() {
        val tools = listOf(AppsShelf.Tool("Made-up tool", "com.example.home", "com.example.home.Main"))
        assertEquals(emptyList<AppEntry>(), AppsShelf.entries(emptyList(), setOf("com.example.home"), own, { true }, tools))
    }

    @Test
    fun `an entry's target is a component, or a package opened by its own launcher entry`() {
        assertEquals("com.odin.settings" to "com.ro.settings.activity.MainSettingsActivity", AppsShelf.component("com.odin.settings/com.ro.settings.activity.MainSettingsActivity"))
        assertNull(AppsShelf.component("com.example.reader"))
        assertNull(AppsShelf.component("com.example/"))
    }

    @Test
    fun `a tool no other app can open is left out, as the Thor's game assistant and dual-screen app are`() {
        val installed = setOf("com.odin.gameassistant", "com.odin.settings", "com.odin.dualscreen.assistant")
        val shelf = AppsShelf.entries(emptyList(), emptySet(), own, installed = { it in installed }, opens = { it.packageName == "com.odin.settings" })
        assertEquals(listOf("Thor settings"), shelf.map { it.label })
    }
}
