package com.swordfish.libretrodroid

/**
 * Genkan: where a gamepad's motion goes. The hat is the D-pad, the X/Y axes the left stick and
 * Z/RZ the right stick, each to its own libretro input. A console with sticks of its own (a
 * GameCube) takes the motion whole: handled, Android doesn't also turn an unhandled stick into
 * D-pad key presses, which such a game reads as the D-pad (menus, in some). Other consoles
 * leave it unhandled, so the left stick still steers a D-pad-only game.
 */
object StickMotion {
    /** One motion source's x and y. */
    data class Move(val source: Int, val x: Float, val y: Float)

    /**
     * The moves of one motion event. [stickAsDpad]: the left stick also presses the D-pad (past
     * [DPAD_THRESHOLD]), for consoles whose own pad has none; the hat, when pressed, wins. The
     * triggers' depth ([triggerL], [triggerR], 0 to 1) goes to its own source.
     */
    fun moves(
        hatX: Float, hatY: Float, x: Float, y: Float, z: Float, rz: Float,
        stickAsDpad: Boolean = false, triggerL: Float = 0f, triggerR: Float = 0f,
    ): List<Move> = listOf(
        Move(LibretroDroid.MOTION_SOURCE_DPAD, dpad(hatX, x, stickAsDpad), dpad(hatY, y, stickAsDpad)),
        Move(LibretroDroid.MOTION_SOURCE_ANALOG_LEFT, x, y),
        Move(LibretroDroid.MOTION_SOURCE_ANALOG_RIGHT, z, rz),
        Move(LibretroDroid.MOTION_SOURCE_TRIGGERS, triggerL, triggerR),
    )

    /** The D-pad on one axis: the hat's, else (with [stickAsDpad]) the stick's past the threshold. */
    fun dpad(hat: Float, stick: Float, stickAsDpad: Boolean): Float = when {
        hat != 0f || !stickAsDpad -> hat
        stick >= DPAD_THRESHOLD -> 1f
        stick <= -DPAD_THRESHOLD -> -1f
        else -> 0f
    }

    /**
     * Whether a gamepad's motion is handled here, so Android makes no D-pad presses of it: a
     * console with sticks of its own, or one whose stick is its D-pad here (which also keeps a held
     * Select's shortcuts from seeing the stick as D-pad presses).
     */
    fun handled(sticksOnly: Boolean, stickAsDpad: Boolean = false): Boolean = sticksOnly || stickAsDpad

    /** How far the stick goes before it presses a D-pad direction. */
    const val DPAD_THRESHOLD = 0.5f
}
