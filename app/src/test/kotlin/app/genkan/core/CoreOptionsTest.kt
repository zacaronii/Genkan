package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreOptionsTest {
    @get:Rule val folder = TemporaryFolder()

    private val dolphin = TuningLadders.of("dolphin")!!

    @Test
    fun `each core's options are its own, keyed once, each default one of its values`() {
        CoreOptions.all.groupBy { it.core }.forEach { (core, options) ->
            assertEquals(core, options.size, options.map { it.key }.toSet().size)
            assertTrue(core, CoreCatalog.cores.any { it.id == core })
        }
        assertTrue(CoreOptions.of("lrps2").isNotEmpty())
    }

    @Test
    fun `the PS2 offers what the Thor measured, and holds the speed hacks back`() {
        assertEquals(
            listOf("pcsx2_upscale_multiplier", "pcsx2_blending_accuracy", "pcsx2_texture_filtering", "pcsx2_widescreen_hint"),
            CoreOptions.offered("lrps2").map { it.key },
        )
        // 4× ran into the 85 °C stop: never offered.
        assertEquals(listOf("1x (Native)", "2x"), CoreOptions.option("lrps2", "pcsx2_upscale_multiplier")!!.values.map { it.value })
        listOf("pcsx2_ee_cycle_rate", "pcsx2_ee_cycle_skip", "pcsx2_mtvu", "pcsx2_instant_vu1", "pcsx2_hw_download_mode").forEach {
            assertEquals(it, false, CoreOptions.option("lrps2", it)!!.measured)
        }
    }

    @Test
    fun `a press moves an option through unset and each of its values`() {
        val option = CoreOptions.option("lrps2", "pcsx2_upscale_multiplier")!!
        var at: String? = null
        val seen = List(3) { option.next(at).also { at = it } }
        assertEquals(listOf("1x (Native)", "2x", null), seen)
        assertEquals("1x (Native)", option.next("4x"))
    }

    @Test
    fun `pins are kept for a console and a game, the game's over the console's, and a game's clear at once`() {
        val dir = File(folder.root, "tuning")
        OptionPins(dir).setConsole("ps2", "pcsx2_upscale_multiplier", "2x")
        OptionPins(dir).setGame(42, "pcsx2_upscale_multiplier", "1x (Native)")
        OptionPins(dir).setGame(42, "pcsx2_mtvu", "disabled")
        val pins = OptionPins(dir)
        assertEquals(
            mapOf("pcsx2_upscale_multiplier" to "1x (Native)", "pcsx2_mtvu" to "disabled"),
            OptionPins.applied(pins.console("ps2"), pins.game(42)),
        )
        assertEquals(mapOf("pcsx2_upscale_multiplier" to "2x"), OptionPins.applied(pins.console("ps2"), pins.game(7)))
        assertEquals(setOf(42L), pins.games().keys)
        pins.setGame(42, "pcsx2_mtvu", null)
        assertEquals(mapOf("pcsx2_upscale_multiplier" to "1x (Native)"), OptionPins(dir).game(42))
        pins.clearGame(42)
        assertTrue(OptionPins(dir).games().isEmpty())
        assertEquals(mapOf("pcsx2_upscale_multiplier" to "2x"), OptionPins(dir).console("ps2"))
    }

    @Test
    fun `pins travel to the player whole, and anything else is none`() {
        val pins = mapOf("pcsx2_upscale_multiplier" to "2x", "pcsx2_mtvu" to "disabled")
        assertEquals(pins, OptionPins.decode(OptionPins.encode(pins)))
        assertTrue(OptionPins.decode(null).isEmpty())
        assertTrue(OptionPins.decode("{not json").isEmpty())
        File(folder.root, "tuning").apply { mkdirs() }.resolve(OptionPins.FILE).writeText("{not json")
        assertTrue(OptionPins(File(folder.root, "tuning")).console("ps2").isEmpty())
    }

    @Test
    fun `a pinned key takes the steps that set it out of the learner's ladder, never the default`() {
        // Dolphin's default is its 2x step: it stays (the owner's pin still wins over what it sets).
        val pinned = dolphin.without(setOf("dolphin_efb_scale"))
        assertEquals(listOf("efb-2x", "default", "vi-skip", "vi-skip-cpu-80"), pinned.steps.map { it.id })
        // A step that sets the pinned key and isn't the default goes.
        val atOne = dolphin.copy(defaultId = "default").without(setOf("dolphin_efb_scale"))
        assertEquals(listOf("default", "vi-skip", "vi-skip-cpu-80"), atOne.steps.map { it.id })
        assertEquals(dolphin, dolphin.without(emptySet()))
        // A renderer's own key (LRPS2's Software sets pcsx2_renderer) is no option a game pins.
        val renderKeys = CoreCatalog.byId("lrps2")!!.renderers!!.defaults.keys
        assertTrue(CoreOptions.of("lrps2").none { it.key in renderKeys })
    }

    @Test
    fun `the learner never moves a game onto a step that changes a pinned option`() {
        // A ladder whose default is 1x: the 2x step sets the pinned key and isn't the default.
        val learner = TuningLearner(dolphin.copy(defaultId = "default").without(setOf("dolphin_efb_scale")), "default")
        val full = TuningLearner.Second(speed = 1.0, busiest = 0.2, gpuBusyPercent = 20, hottestC = 50, fastestMhz = 3000)
        val decisions = (1..(TuningLearner.SETTLE + TuningLearner.ROOM * 3)).mapNotNull { learner.second(full) }
        assertTrue(decisions.none { it.step == "efb-2x" })
        assertEquals("default", learner.step)
    }
}
