package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreCatalogTest {

    private val gameCube = CoreCatalog.forPlatform("ngc")!!
    private val wii = CoreCatalog.forPlatform("wii")!!

    @Test
    fun `Dolphin and Flycast get a controller in port 1, the other cores keep their own default`() {
        // Their ports start with no device: without one the game never sees a pad.
        val dreamcast = CoreCatalog.forPlatform("dc")!!
        assertEquals(listOf(CoreCatalog.RETRO_DEVICE_JOYPAD), gameCube.portDevices)
        assertEquals(listOf(CoreCatalog.RETRO_DEVICE_JOYPAD), wii.portDevices)
        assertEquals(listOf(CoreCatalog.RETRO_DEVICE_JOYPAD), dreamcast.portDevices)
        assertEquals(1, CoreCatalog.RETRO_DEVICE_JOYPAD)
        CoreCatalog.cores.filter { it.library != gameCube.library && it !== dreamcast }.forEach { assertEquals(it.id, emptyList<Int>(), it.portDevices) }
    }

    @Test
    fun `a Wii plays on the GameCube's Dolphin, sharing its ladder and its folder`() {
        assertEquals("dolphin_wii", wii.id)
        assertEquals(gameCube.library, wii.library)
        assertEquals(gameCube.assets, wii.assets)
        assertEquals(gameCube.savesFolder, wii.savesFolder)
        assertTrue(wii.bigEndian && wii.sticksOnly)
        assertEquals("dolphin", wii.tuning)
        assertEquals("dolphin", gameCube.tuning)
        assertSame(TuningLadders.of(gameCube.tuning), TuningLadders.of(wii.tuning))
        assertNotNull(TuningLadders.of(wii.tuning))
        // Every core's own id is its tuning, but for the one sharing another's.
        CoreCatalog.cores.filter { it !== wii }.forEach { assertEquals(it.id, it.tuning) }
    }

    @Test
    fun `a Wii's disc images play, its channels don't`() {
        listOf("game.wbfs", "game.rvz", "game.iso", "game.wia", "game.gcz", "game.ciso").forEach { assertTrue(it, wii.takes(it)) }
        assertFalse(wii.takes("channel.wad"))
    }

    @Test
    fun `a Wii starts with a Wiimote and Nunchuk, its pointer on the touch screen, a wide Japanese console`() {
        assertEquals("nunchuk", wii.variables["dolphin_wiimote_default_device"])
        assertEquals("2", wii.variables["dolphin_ir_mode"])
        // Sized on the Thor so the cursor travels as far as the finger.
        assertEquals("24", wii.variables["dolphin_ir_yaw"])
        assertEquals("13", wii.variables["dolphin_ir_pitch"])
        assertEquals("enabled", wii.variables["dolphin_widescreen"])
        assertEquals("0", wii.variables["dolphin_language"])
        assertEquals("0", wii.variables["dolphin_sensor_bar_position"])
        // The GameCube's variables are the Wii's too, so the ladder's defaults apply alike.
        gameCube.variables.forEach { (key, value) -> assertEquals(key, value, wii.variables[key]) }
    }

    @Test
    fun `only a Wii keeps its pointer where the finger left it`() {
        assertTrue(wii.keepPointer)
        CoreCatalog.cores.filter { it !== wii }.forEach { assertFalse(it.id, it.keepPointer) }
    }

    @Test
    fun `a Wii's pointers fold onto MEM1 and MEM2 as games see them cached`() {
        fun fold(address: Long) = address and wii.pointerMask
        assertEquals(0x80001234L, fold(0x80001234L))
        assertEquals(0x80001234L, fold(0xC0001234L))
        assertEquals(0x917F0000L, fold(0x917F0000L))
        assertEquals(0x93FFFFFCL, fold(0xD3FFFFFCL))
    }

    @Test
    fun `PC Engine HuCards and CD-ROM discs play on Beetle PCE Fast, CDs with RomM's System Card 3`() {
        val hucard = CoreCatalog.forPlatform("tg16")!!
        val cd = CoreCatalog.forPlatform("turbografx-cd")!!
        assertSame(hucard, cd)
        assertEquals("beetle_pce_fast", cd.id)
        assertEquals("libmednafen_pce_fast_libretro_android.so", cd.library)
        // RomM's file name to the one the core looks for in its system folder.
        assertEquals(mapOf("syscard3.pce" to "syscard3.pce"), cd.firmware)
        assertEquals("System Card 3", cd.variables["pce_fast_cdbios"])
        listOf("game.pce", "game.cue", "game.chd", "game.ccd", "game.toc", "games.m3u").forEach { assertTrue(it, cd.takes(it)) }
        assertFalse(cd.takes("game.zip"))
        // A light core: no ladder, its pad's own buttons, saves in Genkan's folder.
        assertNull(TuningLadders.of(cd.tuning))
        assertTrue(cd.portDevices.isEmpty() && !cd.sticksOnly && cd.savesFolder == null && !cd.keepPointer)
    }

    @Test
    fun `a Saturn plays on Beetle Saturn, in releases too, with RomM's Japanese BIOS, its discs and not zips`() {
        val saturn = CoreCatalog.forPlatform("saturn", debug = false)!!
        assertEquals("beetle_saturn", saturn.id)
        assertEquals(listOf(saturn), CoreCatalog.cores.filter { "saturn" in it.platforms })
        assertFalse(saturn.debugOnly)
        assertEquals(mapOf("sega_101.bin" to "sega_101.bin"), saturn.firmware)
        listOf("game.cue", "game.chd", "game.ccd", "games.m3u").forEach { assertTrue(it, saturn.takes(it)) }
        assertFalse(saturn.takes("game.zip"))
        assertNull(TuningLadders.of(saturn.tuning))
        assertSame(saturn, CoreCatalog.byId("beetle_saturn"))
    }

    @Test
    fun `a Saturn's work RAM reads at the console's addresses, in its order, past the cache too`() {
        val saturn = CoreCatalog.forPlatform("saturn", debug = false)!!
        // The core's system RAM: the low 1 MB, then the high, as words in the host's order.
        assertEquals(
            listOf(RamStretch(0x06000000L, 0x100000L, 0x100000L), RamStretch(0x00200000L, 0L, 0x100000L)),
            saturn.ramStretches,
        )
        assertEquals(2, saturn.ramWordSize)
        assertTrue(saturn.bigEndian)
        assertEquals(0x06001234L, 0x26001234L and saturn.pointerMask)
        assertEquals(0x00201234L, 0x20201234L and saturn.pointerMask)
        assertEquals(0L, saturn.ramBase)
        // No other core but the N64's, the Mega Drive's, the Super Famicom's (its work RAM at 0x7E0000)
        // and the 3DS's (its FCRAM whole) cuts its RAM up or keeps it in words; only the 3DS's is read
        // over its map.
        val n64 = CoreCatalog.forPlatform("n64")!!
        val md = CoreCatalog.forPlatform("genesis")!!
        val sfc = CoreCatalog.forPlatform("snes")!!
        assertEquals(listOf(RamStretch(0x7E0000L, 0L, 0x20000L)), sfc.ramStretches)
        assertEquals(0, sfc.ramWordSize)
        val azahar = CoreCatalog.cores.single { it.id == "azahar_libretro" }
        CoreCatalog.cores.filter { it !== saturn && it !== n64 && it !== md && it !== sfc && it !== azahar }.forEach { assertTrue(it.id, it.ramStretches.isEmpty() && it.ramWordSize == 0) }
        assertEquals(listOf(azahar), CoreCatalog.cores.filter { it.ramOverMap })
        assertTrue(n64.ramStretches.isEmpty())
    }

    @Test
    fun `a Mega Drive's work RAM reads at 0xFF0000 in its order, through 24-bit pointers`() {
        val md = CoreCatalog.forPlatform("genesis")!!
        assertEquals("genesis_plus_gx", md.id)
        assertEquals(md, CoreCatalog.forPlatform("megadrive"))
        assertEquals(md, CoreCatalog.forPlatform("genesis-slash-megadrive"))
        // The core's system RAM is the 64 KB, as 16-bit words in the host's order.
        assertEquals(listOf(RamStretch(0xFF0000L, 0L, 0x10000L)), md.ramStretches)
        assertEquals(2, md.ramWordSize)
        assertTrue(md.bigEndian)
        assertEquals(0xFF1234L, 0xFFFF1234L and md.pointerMask)
        listOf("game.md", "game.gen", "game.smd", "game.bin").forEach { assertTrue(it, md.takes(it)) }
    }

    @Test
    fun `an N64's RDRAM reads at 0x80000000 in its order, past the cache too`() {
        val n64 = CoreCatalog.forPlatform("n64")!!
        assertEquals("mupen64plus_next", n64.id)
        assertEquals("libmupen64plus_next_gles3_libretro_android.so", n64.library)
        // The core's map gives the 8 MB RDRAM at 0x80000000, as 32-bit words in the host's order.
        assertEquals(4, n64.ramWordSize)
        assertTrue(n64.bigEndian && n64.sticksOnly)
        assertEquals(0x80123456L, 0xA0123456L and n64.pointerMask)
        assertEquals(0x80123456L, 0x80123456L and n64.pointerMask)
        listOf("game.z64", "game.v64", "game.n64").forEach { assertTrue(it, n64.takes(it)) }
    }

    @Test
    fun `only a PC Engine's core reads its blocks whole, for a CD's card RAM`() {
        assertEquals(listOf("beetle_pce_fast"), CoreCatalog.cores.filter { it.readsWhole }.map { it.id })
        // No core is debug-only now.
        CoreCatalog.cores.forEach { assertFalse(it.id, it.debugOnly) }
    }

    @Test
    fun `Flycast, Azahar and Dolphin keep off the low-latency stream, whose short buffer they ran dry`() {
        // Flycast's sound comes two frames at a time, Azahar's in lumps; Dolphin's frames take long now and then.
        assertEquals(listOf("flycast", "azahar_libretro", "dolphin", "dolphin_wii"), CoreCatalog.cores.filter { !it.lowLatencySound }.map { it.id })
    }

    @Test
    fun `Dreamcast discs play on Flycast, with RomM's BIOS in its dc folder and its RAM at 0x0C000000`() {
        val dc = CoreCatalog.forPlatform("dc", debug = false)!!
        assertEquals("flycast", dc.id)
        assertEquals("libflycast_libretro_android.so", dc.library)
        assertEquals(mapOf("dc_boot.bin" to "dc/dc_boot.bin", "dc_flash.bin" to "dc/dc_flash.bin"), dc.firmware)
        assertEquals("Japan", dc.variables["reicast_region"])
        assertEquals("Japanese", dc.variables["reicast_language"])
        listOf("game.chd", "game.gdi", "game.cdi", "game.cue", "games.m3u").forEach { assertTrue(it, dc.takes(it)) }
        listOf("game.zip", "game.7z", "track01.bin").forEach { assertFalse(it, dc.takes(it)) }
        // Pointers through the cached and uncached mirrors fold onto the RAM's own addresses.
        assertEquals(0x0C000000L, dc.ramBase)
        assertEquals(0x0C123456L, 0x8C123456L and dc.pointerMask)
        assertEquals(0x0C123456L, 0xAC123456L and dc.pointerMask)
        assertNotNull(TuningLadders.of(dc.tuning))
    }

    @Test
    fun `the PS2 plays on LRPS2 unless its emulator app is chosen, in releases too`() {
        try {
            assertEquals("lrps2", CoreCatalog.forPlatform("ps2", debug = false)!!.id)
            assertEquals("lrps2", CoreCatalog.forPlatform("ps2", debug = true)!!.id)
            assertTrue("ps2" in CoreCatalog.platforms)
            // ARMSX2 chosen: no built-in core, so the launcher sends the game to it.
            CoreCatalog.choice = mapOf("ps2" to CoreCatalog.EXTERNAL)
            assertNull(CoreCatalog.forPlatform("ps2", debug = false))
            // Another console's choice changes nothing for the PS2's.
            CoreCatalog.choice = mapOf("psx" to CoreCatalog.EXTERNAL)
            assertEquals("lrps2", CoreCatalog.forPlatform("ps2", debug = false)!!.id)
            assertNull(CoreCatalog.forPlatform("psx", debug = false))
        } finally {
            CoreCatalog.choice = emptyMap()
        }
    }

    @Test
    fun `LRPS2 boots with RomM's BIOS in its own folder, draws as its renderer says and reads the EE's 32 MB`() {
        val ps2 = CoreCatalog.byId("lrps2")!!
        assertEquals("libpcsx2_libretro_android.so", ps2.library)
        assertFalse(ps2.debugOnly)
        assertEquals(mapOf("ps2-0230a-20080220.bin" to "pcsx2/bios/ps2-0230a-20080220.bin"), ps2.firmware)
        assertEquals("ps2-0230a-20080220.bin", ps2.variables["pcsx2_bios"])
        // The renderer is the game's (CoreDef.renderers): Vulkan by default, GL ("Auto" without Vulkan), or Software on 6 threads.
        assertNull(ps2.variables["pcsx2_renderer"])
        val axis = ps2.renderers!!
        assertEquals("vulkan", axis.defaultId)
        assertEquals(mapOf("pcsx2_renderer" to "Software (HW)", "pcsx2_sw_renderer_threads" to "6"), axis.assignment(axis.renderer("software")!!))
        assertEquals("Auto", axis.assignment(axis.renderer("gl")!!)["pcsx2_renderer"])
        // The cores offered Vulkan: LRPS2, Azahar, PPSSPP, Dolphin and Flycast.
        assertTrue(ps2.vulkan)
        assertEquals(setOf("lrps2", "azahar_libretro", "ppsspp", "dolphin", "dolphin_wii", "flycast"), CoreCatalog.cores.filter { it.vulkan }.map { it.id }.toSet())
        listOf("game.chd", "game.iso", "game.cso", "games.m3u").forEach { assertTrue(it, ps2.takes(it)) }
        assertFalse(ps2.takes("game.zip"))
        assertEquals(0L, ps2.ramBase)
        assertEquals(0x00123450L, 0x20123450L and ps2.pointerMask)
        assertEquals(0x00123450L, 0x30123450L and ps2.pointerMask)
        // The pad has stick clicks of its own.
        assertFalse(BottomCycle.takesStickClicks("ps2"))
    }

    @Test
    fun `Azahar's two screens are split across the displays, its lower one drawn first and cut to its own width`() {
        val azahar = CoreCatalog.cores.single { it.id == "azahar_libretro" }
        assertTrue(azahar.splitScreens)
        assertTrue(azahar.lowerOnTop)
        assertEquals("Bottom", azahar.variables["citra_swap_screen"])
        assertEquals("default", azahar.variables["citra_layout_option"])
        // The right stick is the C-stick, not a cursor: touches are the bottom display's.
        assertEquals("c_stick", azahar.variables["citra_analog_function"])
        assertEquals(0.1f, azahar.lowerCrop, 0.0001f)
        // Its FCRAM read whole at 0x14000000 over the map, whose addresses need no base.
        assertEquals(listOf(RamStretch(0x14000000L, 0L, 0x10000000L)), azahar.ramStretches)
        assertTrue(azahar.ramOverMap)
        assertEquals(0L, azahar.ramBase)
        // Its sound in lumps: no low-latency buffer.
        assertFalse(azahar.lowLatencySound)
        // The DS draws its upper screen first, its two the same width.
        val ds = CoreCatalog.cores.single { it.platforms.contains("nds") }
        assertEquals(false, ds.lowerOnTop)
        assertEquals(0f, ds.lowerCrop)
    }

    @Test
    fun `on one screen a DS or 3DS is drawn whole, upper screen over lower, and other cores are as they were`() {
        val azahar = CoreCatalog.cores.single { it.id == "azahar_libretro" }.onOneScreen()
        assertFalse(azahar.splitScreens)
        assertFalse(azahar.lowerOnTop)
        assertEquals(0f, azahar.lowerCrop)
        // Unswapped: the upper screen first, as the console has it; the rest of its options kept.
        assertEquals("Top", azahar.variables["citra_swap_screen"])
        assertEquals("default", azahar.variables["citra_layout_option"])
        assertEquals("c_stick", azahar.variables["citra_analog_function"])
        val ds = CoreCatalog.cores.single { it.platforms.contains("nds") }
        val dsAlone = ds.onOneScreen()
        assertFalse(dsAlone.splitScreens)
        // Its frame is upper over lower already.
        assertEquals(ds.variables, dsAlone.variables)
        assertEquals("top-bottom", dsAlone.variables["melonds_screen_layout1"])
        // A core with one screen doesn't change.
        CoreCatalog.cores.filter { !it.splitScreens }.forEach { assertSame(it, it.onOneScreen()) }
    }

    @Test
    fun `on a DS drawn whole a lookup tap counts only on its upper screen`() {
        // The picture from 10% to 90% of the view's height: its middle, 50%, is where the lower screen starts.
        val bounds = floatArrayOf(0.3f, 0.1f, 0.7f, 0.9f)
        assertTrue(OneScreen.onUpper(0.2f, bounds))
        assertTrue(OneScreen.onUpper(0.49f, bounds))
        assertFalse(OneScreen.onUpper(0.51f, bounds))
        assertFalse(OneScreen.onUpper(0.85f, bounds))
    }

    @Test
    fun `a touch on the 3DS's lower screen lands on it in the frame, bars left out`() {
        assertEquals(0.1f, LowerTouch.frameX(0f, 0.1f), 0.0001f)
        assertEquals(0.5f, LowerTouch.frameX(0.5f, 0.1f), 0.0001f)
        assertEquals(0.9f, LowerTouch.frameX(1f, 0.1f), 0.0001f)
        assertEquals(0.9f, LowerTouch.frameX(1.5f, 0.1f), 0.0001f)
        // No bars: the screen is the frame's width.
        assertEquals(0.25f, LowerTouch.frameX(0.25f, 0f), 0.0001f)
    }

    @Test
    fun `Azahar draws as its renderer says, offered Vulkan, never its Auto`() {
        val azahar = CoreCatalog.cores.single { it.id == "azahar_libretro" }
        // "Auto" asks for the frontend's preferred context: the renderer sets it, and the context given is the renderer's.
        assertEquals(null, azahar.variables["citra_graphics_api"])
        assertEquals(true, azahar.vulkan)
        assertEquals(setOf("Vulkan", "OpenGL"), azahar.renderers!!.renderers.map { it.options.getValue("citra_graphics_api") }.toSet())
    }
}
