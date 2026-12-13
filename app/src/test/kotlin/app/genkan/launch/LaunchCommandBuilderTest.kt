package app.genkan.launch

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LaunchCommandBuilderTest {

    @get:Rule val tmp = TemporaryFolder()

    private val builder = LaunchCommandBuilder(
        externalRoot = "/storage/emulated/0",
        contentUri = { "content://app.genkan.fileprovider/storage/ROMs/${it.parentFile!!.name}/${it.name}" },
    )

    private fun emulator(id: String) = EmulatorCatalog.emulators.single { it.id == id }
    private fun extras(command: LaunchCommand) = command.extras.associate { it.key to it }

    @Test
    fun `RetroArch gets the ROM path, the platform's core and its own config`() {
        val rom = File("/storage/emulated/0/ROMs/gba/Golden Sun.gba")
        val command = builder.build(emulator("retroarch_64"), rom, "gba", null)!!
        assertEquals(Intent.ACTION_MAIN, command.action)
        assertEquals("com.retroarch.browser.retroactivity.RetroActivityFuture", command.activity)
        val extras = extras(command)
        assertEquals(ResolvedExtra.StringExtra("ROM", rom.absolutePath), extras["ROM"])
        assertEquals(
            ResolvedExtra.StringExtra("LIBRETRO", "/data/data/com.retroarch.aarch64/cores/mgba_libretro_android.so"),
            extras["LIBRETRO"],
        )
        assertEquals(
            ResolvedExtra.StringExtra("CONFIGFILE", "/storage/emulated/0/Android/data/com.retroarch.aarch64/files/retroarch.cfg"),
            extras["CONFIGFILE"],
        )
        assertTrue(command.flags and Intent.FLAG_ACTIVITY_NO_HISTORY != 0)
        assertEquals(LaunchMethod.INTENT, command.method)
    }

    @Test
    fun `RetroArch has a core for every platform it is offered for`() {
        for (platform in emulator("retroarch").platforms) {
            assertTrue(platform, builder.build(emulator("retroarch"), File("/x/$platform/a.bin"), platform, null) != null)
        }
        assertNull(builder.build(emulator("retroarch"), File("/x/a.iso"), "ps2", null))
    }

    @Test
    fun `DuckStation gets a plain path from build 10000, a content URI before`() {
        val rom = File("/storage/emulated/0/ROMs/psx/Crash Bandicoot (USA).chd")
        val modern = extras(builder.build(emulator("duckstation"), rom, "psx", "0.1-10232")!!)
        assertEquals(ResolvedExtra.StringExtra("bootPath", rom.absolutePath), modern["bootPath"])
        assertEquals(ResolvedExtra.BoolExtra("resumeState", false), modern["resumeState"])
        val old = builder.build(emulator("duckstation"), rom, "psx", "0.1-7000")!!
        assertTrue((extras(old)["bootPath"] as ResolvedExtra.StringExtra).value.startsWith("content://"))
        assertEquals(old.grantReadUris.single(), (extras(old)["bootPath"] as ResolvedExtra.StringExtra).value)
    }

    @Test
    fun `an m3u always goes to DuckStation as a path, whatever the build`() {
        val m3u = File("/storage/emulated/0/ROMs/psx/FF7/FF7.m3u")
        val extras = extras(builder.build(emulator("duckstation"), m3u, "psx", null)!!)
        assertEquals(ResolvedExtra.StringExtra("bootPath", m3u.absolutePath), extras["bootPath"])
    }

    @Test
    fun `Dolphin gets a granted content URI in AutoStartFile, launched from the shell`() {
        val command = builder.build(emulator("dolphin"), File("/storage/emulated/0/ROMs/ngc/Wind Waker.rvz"), "ngc", null)!!
        val uri = (extras(command)["AutoStartFile"] as ResolvedExtra.UriExtra).uri
        assertTrue(uri.startsWith("content://"))
        assertEquals(listOf(uri), command.grantReadUris)
        assertEquals(LaunchMethod.SHELL, command.method)
    }

    @Test
    fun `Azahar and ARMSX2 are VIEW launches with the ROM as granted data`() {
        val azahar = builder.build(emulator("azahar"), File("/storage/emulated/0/ROMs/3ds/Pokemon Y.3ds"), "3ds", null)!!
        assertEquals(Intent.ACTION_VIEW, azahar.action)
        assertEquals(azahar.dataUri, azahar.grantReadUris.single())
        assertEquals(ResolvedExtra.StringExtra("SelectedGame", "/storage/emulated/0/ROMs/3ds/Pokemon Y.3ds"), extras(azahar)["SelectedGame"])
        assertTrue(emulator("azahar").drawsBothScreens)
        val armsx2 = builder.build(emulator("armsx2_refresh"), File("/storage/emulated/0/ROMs/ps2/FFX.chd"), "ps2", null)!!
        assertEquals(Intent.ACTION_VIEW, armsx2.action)
        assertTrue(armsx2.dataUri!!.startsWith("content://"))
    }

    @Test
    fun `the shell command targets the top screen and quotes awkward names`() {
        val command = builder.build(emulator("azahar"), File("/storage/emulated/0/ROMs/3ds/Kirby's Dream (USA).3ds"), "3ds", null)!!
        val shell = command.toShellArgv().last()
        assertTrue(shell, shell.startsWith("/system/bin/am start --display 0 "))
        assertTrue(shell, shell.contains("""--es 'SelectedGame' '/storage/emulated/0/ROMs/3ds/Kirby'\''s Dream (USA).3ds'"""))
        assertTrue(shell, shell.contains("--grant-read-uri-permission"))
    }

    @Test
    fun `every catalog platform uses a RomM slug Genkan's library knows`() {
        val rommSlugs = setOf("nes", "snes", "gb", "gbc", "gba", "n64", "psx", "ps2", "psp", "ngc", "wii", "3ds")
        EmulatorCatalog.emulators.forEach { assertTrue(it.id, rommSlugs.containsAll(it.platforms)) }
    }

    @Test
    fun `a game's discs here are those its playlist lists that are there`() {
        val game = tmp.newFolder("Discs")
        val list = File(game, "Game.m3u").apply { writeText("# discs\n\n.Disc 1.chd\n .Disc 2.chd \n.Disc 3.chd\n") }
        assertEquals(0, LaunchCommandBuilder.discsOf(list))
        File(game, ".Disc 1.chd").writeBytes(ByteArray(10))
        File(game, ".Disc 3.chd").writeBytes(ByteArray(10))
        assertEquals(2, LaunchCommandBuilder.discsOf(list))
        assertEquals(1, LaunchCommandBuilder.discsOf(File(game, ".Disc 1.chd")))
        // A playlist Genkan makes itself is what both the player and the sync start from.
        val made = tmp.newFolder("Made")
        for (n in 1..3) File(made, "Made (Disc $n).chd").writeBytes(ByteArray(10))
        val boot = LaunchCommandBuilder.bootFileIn(made)!!
        assertEquals("m3u", boot.extension)
        assertEquals(3, LaunchCommandBuilder.discsOf(boot))
        // These can hold several, and a playlist that can't be read says nothing.
        for (name in listOf("Game.pbp", "Game.PBP", "Game.zip", "Game.7z", "gone.m3u")) assertNull(name, LaunchCommandBuilder.discsOf(File(game, name)))
    }

    @Test
    fun `a multi-file game boots its playlist, else its cue, else its biggest file`() {
        val game = tmp.newFolder("Xenosaga II")
        File(game, "Xenosaga II.m3u").writeText(".Disc 1.chd\n.Disc 2.chd\n")
        File(game, ".Disc 1.chd").writeBytes(ByteArray(10))
        File(game, ".Disc 2.chd").writeBytes(ByteArray(20))
        assertEquals("Xenosaga II.m3u", LaunchCommandBuilder.bootFileIn(game)!!.name)

        val single = tmp.newFolder("Persona")
        File(single, "Persona.cue").writeText("FILE \"Persona (Track 1).bin\" BINARY\n")
        File(single, "Persona (Track 1).bin").writeBytes(ByteArray(30))
        File(single, "Persona (Track 2).bin").writeBytes(ByteArray(40))
        assertEquals("Persona.cue", LaunchCommandBuilder.bootFileIn(single)!!.name)

        val extras = tmp.newFolder("Aconcagua")
        File(extras, "Aconcagua.chd").writeBytes(ByteArray(10))
        File(extras, "Aconcagua (Bonus).chd").writeBytes(ByteArray(20))
        assertEquals("Aconcagua (Bonus).chd", LaunchCommandBuilder.bootFileIn(extras)!!.name)
    }

    @Test
    fun `an emulator that can't open a playlist gets the first disc it lists that is there`() {
        val game = tmp.newFolder("Sample Game (Japan)")
        File(game, "Sample Game (Japan) (Disc 1).chd").writeBytes(ByteArray(10))
        File(game, "Sample Game (Japan) (Disc 2).chd").writeBytes(ByteArray(10))
        val playlist = File(game, "Sample Game (Japan).m3u")
        playlist.writeText("# discs\n\nMissing (Disc 0).chd\nSample Game (Japan) (Disc 1).chd\nSample Game (Japan) (Disc 2).chd\n")
        assertEquals("Sample Game (Japan) (Disc 1).chd", LaunchCommandBuilder.firstListed(playlist)!!.name)

        playlist.writeText("Missing (Disc 0).chd\n")
        assertNull(LaunchCommandBuilder.firstListed(playlist))
    }

    @Test
    fun `ARMSX2 is given discs, not playlists`() {
        assertFalse(emulator("armsx2_refresh").opensPlaylists)
        assertFalse(emulator("armsx2").opensPlaylists)
        assertTrue(emulator("duckstation").opensPlaylists)
    }

    @Test
    fun `numbered discs without a playlist get one, disc 1 first`() {
        val game = tmp.newFolder("Moonlight Syndrome (Japan)")
        File(game, "Moonlight Syndrome (Japan) (Disc 2).chd").writeBytes(ByteArray(20))
        File(game, "Moonlight Syndrome (Japan) (Disc 1).chd").writeBytes(ByteArray(10))
        val playlist = LaunchCommandBuilder.bootFileIn(game)!!
        assertEquals("Moonlight Syndrome (Japan).m3u", playlist.name)
        assertEquals(
            "Moonlight Syndrome (Japan) (Disc 1).chd\nMoonlight Syndrome (Japan) (Disc 2).chd\n",
            playlist.readText(),
        )
        // The next launch finds it.
        assertEquals(playlist, LaunchCommandBuilder.bootFileIn(game))

        val cues = tmp.newFolder("Xenogears (Japan)")
        listOf(2, 1).forEach { n ->
            File(cues, "Xenogears (Japan) (Disc $n).cue").writeText("")
            File(cues, "Xenogears (Japan) (Disc $n).bin").writeBytes(ByteArray(10))
        }
        assertEquals(
            "Xenogears (Japan) (Disc 1).cue\nXenogears (Japan) (Disc 2).cue\n",
            LaunchCommandBuilder.bootFileIn(cues)!!.readText(),
        )
    }
}
