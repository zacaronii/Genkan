package app.genkan.core

import android.content.Context
import android.view.KeyEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which of the device's buttons presses each of a game's buttons, in the built-in player. A map
 * goes from a game button (as the core is sent it: libretrodroid's Android key codes, the RetroPad's
 * names) to the device button that presses it. With none set, each is the device's own after the
 * console's face-button layout ([FaceButtons]), as before. A change swaps two buttons, so each
 * device button still presses exactly one game button.
 */
object ButtonMap {
    /** Every button that can be moved, in the order the rows show them. */
    val BUTTONS = listOf(
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
    )

    /** A button's name: the RetroPad's for a game button, the device's label for a device one. */
    fun label(code: Int): String = when (code) {
        KeyEvent.KEYCODE_BUTTON_A -> "A"
        KeyEvent.KEYCODE_BUTTON_B -> "B"
        KeyEvent.KEYCODE_BUTTON_X -> "X"
        KeyEvent.KEYCODE_BUTTON_Y -> "Y"
        KeyEvent.KEYCODE_BUTTON_L1 -> "L"
        KeyEvent.KEYCODE_BUTTON_R1 -> "R"
        KeyEvent.KEYCODE_BUTTON_L2 -> "L2"
        KeyEvent.KEYCODE_BUTTON_R2 -> "R2"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "Select"
        KeyEvent.KEYCODE_BUTTON_START -> "Start"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3"
        else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
    }

    /** The game buttons a console's own pad has, for its rows (every button for one not listed). */
    fun buttonsOf(platform: String): List<Int> {
        val a = KeyEvent.KEYCODE_BUTTON_A
        val b = KeyEvent.KEYCODE_BUTTON_B
        val x = KeyEvent.KEYCODE_BUTTON_X
        val y = KeyEvent.KEYCODE_BUTTON_Y
        val l = KeyEvent.KEYCODE_BUTTON_L1
        val r = KeyEvent.KEYCODE_BUTTON_R1
        val select = KeyEvent.KEYCODE_BUTTON_SELECT
        val start = KeyEvent.KEYCODE_BUTTON_START
        return when (platform) {
            "nes", "fds", "gb", "gbc" -> listOf(a, b, select, start)
            "gba" -> listOf(a, b, l, r, select, start)
            "snes", "sfam" -> listOf(a, b, x, y, l, r, select, start)
            else -> BUTTONS
        }
    }

    /** The device button that presses [game] with nothing moved: the device's own after the console's layout. */
    fun defaultDevice(game: Int, aOnRight: Boolean): Int = BUTTONS.first { FaceButtons.map(it, aOnRight) == game }

    /** Each game button's device button: [own]'s where it has one, else the default. */
    fun effective(own: Map<Int, Int>, aOnRight: Boolean): Map<Int, Int> =
        BUTTONS.associateWith { own[it] ?: defaultDevice(it, aOnRight) }.takeIf { it.values.toSet().size == BUTTONS.size }
            // A map that isn't one device button per game button (a store edited by hand) counts as none.
            ?: BUTTONS.associateWith { defaultDevice(it, aOnRight) }

    /**
     * [map] (an [effective] one) with [game] moved to the next device button; the game button that
     * had it takes [game]'s old one.
     */
    fun next(map: Map<Int, Int>, game: Int): Map<Int, Int> {
        val current = map.getValue(game)
        val moved = BUTTONS[(BUTTONS.indexOf(current) + 1) % BUTTONS.size]
        val other = map.entries.first { it.value == moved }.key
        return map + (game to moved) + (other to current)
    }

    /** Whether [map] moves nothing: every game button on its default. */
    fun isDefault(map: Map<Int, Int>, aOnRight: Boolean): Boolean = BUTTONS.all { map[it] == defaultDevice(it, aOnRight) }

    /** The game button each device button presses, for the player's key map. */
    fun deviceToGame(map: Map<Int, Int>): Map<Int, Int> = map.entries.associate { (game, device) -> device to game }

    /** "game:device,…" of key codes, for a launch extra and the store. */
    fun encode(map: Map<Int, Int>): String = map.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }

    fun decode(text: String?): Map<Int, Int> = text.orEmpty().split(',').mapNotNull { pair ->
        val (game, device) = pair.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
        (game.toIntOrNull() ?: return@mapNotNull null) to (device.toIntOrNull() ?: return@mapNotNull null)
    }.filter { (game, device) -> game in BUTTONS && device in BUTTONS }.toMap()
}

/**
 * Each console's and each game's button map (files/tuning/buttons.json): a game's own, when it has
 * one, is played instead of its console's. Written whole, as Genkan's other small stores.
 */
@Singleton
class ButtonMaps internal constructor(private val dir: File) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "tuning"))

    /** Counts this process's changes, for screens showing a map to read it again. */
    val changes = MutableStateFlow(0)

    @Synchronized fun console(platform: String): Map<Int, Int>? = get("console:$platform")

    @Synchronized fun game(romId: Long): Map<Int, Int>? = get("game:$romId")

    @Synchronized fun setConsole(platform: String, map: Map<Int, Int>?) = set("console:$platform", map)

    @Synchronized fun setGame(romId: Long, map: Map<Int, Int>?) = set("game:$romId", map)

    /** The map a launch of [romId] plays with: its own, else its console's; null for none. */
    @Synchronized fun forLaunch(romId: Long, platform: String): Map<Int, Int>? = game(romId) ?: console(platform)

    private fun get(scope: String): Map<Int, Int>? = read().optString(scope).takeIf { it.isNotEmpty() }?.let(ButtonMap::decode)?.takeIf { it.isNotEmpty() }

    private fun set(scope: String, map: Map<Int, Int>?) {
        val all = read()
        if (map.isNullOrEmpty()) all.remove(scope) else all.put(scope, ButtonMap.encode(map))
        dir.mkdirs()
        val part = File(dir, "$FILE.part")
        part.writeText(all.toString())
        if (!part.renameTo(File(dir, FILE))) part.delete()
        changes.value++
    }

    private fun read(): JSONObject = runCatching { JSONObject(File(dir, FILE).readText()) }.getOrDefault(JSONObject())

    companion object {
        const val FILE = "buttons.json"
    }
}
