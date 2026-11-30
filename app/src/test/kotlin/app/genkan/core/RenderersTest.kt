package app.genkan.core

import app.genkan.core.ResolvedTuning.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderersTest {

    private val lrps2 = CoreCatalog.cores.single { it.id == "lrps2" }.renderers!!
    private val azahar = CoreCatalog.cores.single { it.id == "azahar_libretro" }.renderers!!

    @Test
    fun `the PS2 draws with Vulkan by default, GL and Software to choose, in the order its Graphics offers them`() {
        assertEquals(listOf("Vulkan", "GL", "Software"), lrps2.renderers.map { it.label })
        assertEquals("vulkan", lrps2.default.id)
        assertEquals(mapOf("pcsx2_renderer" to "Auto", "pcsx2_sw_renderer_threads" to "6"), lrps2.assignment(lrps2.renderer("vulkan")!!))
        assertEquals(mapOf("pcsx2_renderer" to "Software (HW)", "pcsx2_sw_renderer_threads" to "6"), lrps2.assignment(lrps2.renderer("software")!!))
        assertEquals(mapOf("pcsx2_renderer" to "Auto", "pcsx2_sw_renderer_threads" to "6"), lrps2.assignment(lrps2.renderer("gl")!!))
    }

    @Test
    fun `the 3DS draws with Vulkan by default and GL to choose, its renderer always set`() {
        assertEquals(listOf("vulkan", "gl"), azahar.renderers.map { it.id })
        assertEquals("vulkan", azahar.default.id)
        assertEquals(mapOf("citra_graphics_api" to "Vulkan"), azahar.assignment(azahar.renderer("vulkan")!!))
        assertEquals(mapOf("citra_graphics_api" to "OpenGL"), azahar.assignment(azahar.renderer("gl")!!))
    }

    @Test
    fun `only the Vulkan renderers ask for Vulkan, and only cores with them are offered it`() {
        assertEquals(listOf("vulkan"), lrps2.renderers.filter { it.vulkan }.map { it.id })
        assertEquals(listOf("vulkan"), azahar.renderers.filter { it.vulkan }.map { it.id })
        assertEquals(setOf("lrps2", "azahar_libretro", "ppsspp", "dolphin", "dolphin_wii", "flycast"), CoreCatalog.cores.filter { it.vulkan }.map { it.id }.toSet())
    }

    @Test
    fun `where Vulkan fails, a Vulkan renderer gives way to the fallback, whose options replace its own`() {
        assertEquals("gl", azahar.withoutVulkan(azahar.renderer("vulkan")!!).id)
        assertEquals(mapOf("citra_graphics_api" to "OpenGL"), azahar.assignment(azahar.withoutVulkan(azahar.renderer("vulkan")!!)))
        assertEquals("gl", lrps2.withoutVulkan(lrps2.renderer("vulkan")!!).id)
        // A renderer that isn't Vulkan stays as it is.
        assertEquals("software", lrps2.withoutVulkan(lrps2.renderer("software")!!).id)
    }

    @Test
    fun `a chosen renderer wins, then one the device's or the catalog's step names, then the default`() {
        val chosen = RendererAxes.resolve(lrps2, chosen = "gl", override = "software", bundled = "software")
        assertEquals("gl", chosen.renderer.id)
        assertEquals(Source.CHOSEN, chosen.source)
        assertEquals(Source.OVERRIDE, RendererAxes.resolve(lrps2, chosen = null, override = "software").source)
        assertEquals(Source.CATALOG, RendererAxes.resolve(lrps2, chosen = null, bundled = "software").source)
        assertEquals(Source.DEFAULT, RendererAxes.resolve(lrps2, chosen = null).source)
        // A step that names no renderer (a resolution, a choice gone) counts as none.
        assertEquals("vulkan", RendererAxes.resolve(lrps2, chosen = "nonsense", override = "efb-2x").renderer.id)
    }

    @Test
    fun `a renderer kept under Software's old step id is still Software`() {
        assertEquals("software", lrps2.renderer("default")!!.id)
        assertEquals("software", RendererAxes.resolve(lrps2, chosen = null, override = "default").renderer.id)
        assertEquals("software", RendererAxes.resolve(lrps2, chosen = null, bundled = "default").renderer.id)
    }

    @Test
    fun `a press moves Automatic through each renderer and back`() {
        var at: String? = null
        val seen = List(4) { RendererAxes.next(lrps2, at).also { at = it } }
        assertEquals(listOf("vulkan", "gl", "software", null), seen)
        // A choice the axis no longer has starts over.
        assertEquals("vulkan", RendererAxes.next(lrps2, "gone"))
    }

    @Test
    fun `an axis must have its default, a fallback that isn't Vulkan, and a default for every key`() {
        val vulkan = Renderer("vulkan", "Vulkan", mapOf("k" to "v"), vulkan = true)
        val gl = Renderer("gl", "GL")
        assertThrows(IllegalArgumentException::class.java) { RendererAxis(listOf(vulkan, gl), "x", "gl", mapOf("k" to "d")) }
        assertThrows(IllegalArgumentException::class.java) { RendererAxis(listOf(vulkan, gl), "vulkan", "vulkan", mapOf("k" to "d")) }
        assertThrows(IllegalArgumentException::class.java) { RendererAxis(listOf(vulkan, gl), "vulkan", "gl") }
        assertTrue(RendererAxis(listOf(vulkan, gl), "vulkan", "gl", mapOf("k" to "d")).renderers.isNotEmpty())
    }

    @Test
    fun `cores with one way to draw have no axis, and no ladder holds a renderer`() {
        assertNull(CoreCatalog.cores.single { it.id == "mgba" }.renderers)
        // LRPS2's ladder is its resolution only: its renderer is its axis.
        listOf("dolphin", "flycast", "ppsspp", "lrps2").forEach { name ->
            val ladder = TuningLadders.of(name)!!
            assertFalse(name, ladder.steps.any { "pcsx2_renderer" in it.options || "citra_graphics_api" in it.options })
        }
        assertNull(TuningLadders.of("azahar_libretro"))
    }

    @Test
    fun `a game Vulkan failed for starts on the fallback, whatever chose Vulkan, and says when`() {
        val at = 1_796_000_000_000L
        val failed = RendererAxes.resolve(azahar, chosen = null, vulkanFailedAt = at)
        assertEquals("gl", failed.renderer.id)
        assertEquals(Source.DEFAULT, failed.source)
        assertEquals(at, failed.vulkanFailedAt)
        // Vulkan chosen before the failure gives way too, until the game's Graphics is chosen again.
        assertEquals("gl", RendererAxes.resolve(azahar, chosen = "vulkan", vulkanFailedAt = at).renderer.id)
        // A renderer that isn't Vulkan isn't touched, nor is a game with no failure.
        assertEquals("software", RendererAxes.resolve(lrps2, chosen = "software", vulkanFailedAt = at).renderer.id)
        assertNull(RendererAxes.resolve(lrps2, chosen = "software", vulkanFailedAt = at).vulkanFailedAt)
        assertEquals("vulkan", RendererAxes.resolve(azahar, chosen = null).renderer.id)
    }

    @Test
    fun `the PSP draws with GL by default and Vulkan to choose, each naming its backend`() {
        val ppsspp = CoreCatalog.cores.single { it.id == "ppsspp" }.renderers!!
        assertEquals(listOf("GL", "Vulkan"), ppsspp.renderers.map { it.label })
        assertEquals("gl", ppsspp.default.id)
        assertEquals(mapOf("ppsspp_backend" to "opengl"), ppsspp.assignment(ppsspp.renderer("gl")!!))
        assertEquals(mapOf("ppsspp_backend" to "vulkan"), ppsspp.assignment(ppsspp.renderer("vulkan")!!))
        assertEquals("gl", ppsspp.withoutVulkan(ppsspp.renderer("vulkan")!!).id)
        // Its tuning ladder stays about resolution.
        assertFalse(TuningLadders.of("ppsspp")!!.steps.any { "ppsspp_backend" in it.options })
    }

    @Test
    fun `GameCube and Wii draw with GL by default and Vulkan to choose, by the context offered`() {
        for (id in listOf("dolphin", "dolphin_wii")) {
            val dolphin = CoreCatalog.cores.single { it.id == id }
            val axis = dolphin.renderers!!
            assertEquals(listOf("GL", "Vulkan"), axis.renderers.map { it.label })
            assertEquals("gl", axis.default.id)
            // No option: the context decides, and the renderer stays "Hardware".
            assertTrue(axis.renderers.all { it.options.isEmpty() })
            assertEquals("Hardware", dolphin.variables["dolphin_renderer"])
            assertEquals("gl", axis.withoutVulkan(axis.renderer("vulkan")!!).id)
        }
    }

    @Test
    fun `the Dreamcast draws with GL by default and Vulkan to choose, by the context offered`() {
        val axis = CoreCatalog.cores.single { it.id == "flycast" }.renderers!!
        assertEquals(listOf("GL", "Vulkan"), axis.renderers.map { it.label })
        assertEquals("gl", axis.default.id)
        assertTrue(axis.renderers.all { it.options.isEmpty() })
        assertEquals("gl", axis.withoutVulkan(axis.renderer("vulkan")!!).id)
    }
}
