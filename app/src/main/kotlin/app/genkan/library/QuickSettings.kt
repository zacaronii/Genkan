package app.genkan.library

/**
 * The quick settings (R3): the screen's brightness, the home screen's sounds and haptics, a way
 * to AYN's own quick settings (performance, fan) in the system's panel, and Android's settings. Pure, so the rows and
 * a brightness step are tested without a screen.
 */
object QuickSettings {

    enum class Row(val label: String) {
        BRIGHTNESS("Brightness"),
        UI_SOUNDS("UI sounds"),
        HAPTICS("Haptics"),
        AYN("AYN quick settings"),
        ANDROID("Android settings"),
    }

    /** Android's brightness scale (Settings.System.SCREEN_BRIGHTNESS). */
    const val BRIGHTNESS_MAX = 255

    /** The lowest a step takes it: never quite off. */
    const val BRIGHTNESS_MIN = 3

    /** One step: a tenth of the scale. */
    private const val STEP = BRIGHTNESS_MAX / 10

    /** [current] brightness after a step in [direction] (-1 or 1), held to the scale's ends. */
    fun step(current: Int, direction: Int): Int =
        (current + direction * STEP).coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)

    /** [brightness] as a percentage of the scale, for the row. */
    fun percent(brightness: Int): Int = (brightness.coerceIn(0, BRIGHTNESS_MAX) * 100 + BRIGHTNESS_MAX / 2) / BRIGHTNESS_MAX
}

/**
 * The quick settings as drawn: the [row] the pad is on, the system [brightness] (null when Genkan
 * may not change it: the row then offers Android's permission page), and the two switches.
 */
data class QuickSettingsState(
    val row: Int = 0,
    val brightness: Int? = null,
    val uiSounds: Boolean = false,
    val haptics: Boolean = true,
)
