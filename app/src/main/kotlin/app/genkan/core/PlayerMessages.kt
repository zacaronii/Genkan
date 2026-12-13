package app.genkan.core

import android.media.AudioDeviceInfo
import com.swordfish.libretrodroid.GLRetroView

/** What the built-in player says on screen when a game can't start, can't be heard, or runs hot. */
object PlayerMessages {

    /** Why the core stopped, for one of libretrodroid's error codes. */
    fun loadError(code: Int, core: String): String = when (code) {
        GLRetroView.ERROR_LOAD_LIBRARY -> "$core couldn't be started"
        GLRetroView.ERROR_LOAD_GAME -> "$core couldn't load the game file"
        GLRetroView.ERROR_GL_NOT_COMPATIBLE -> "$core needs graphics this device doesn't have"
        else -> "$core stopped with an error"
    }

    /** Shown when a game's Vulkan context failed: it starts again on GL. */
    const val VULKAN_RESTART = "Vulkan stopped: starting the game again on GL"

    /** Shown when the player is opened again after Android ended it in the background, with no start to go by. */
    const val START_AGAIN = "The game was closed in the background: start it again"

    /** Shown when another game is started over this one and can't be yet. */
    const val CLOSE_FIRST = "Close this game first, then start the other"

    /** A PS2 start without the game's memory card (gone since it was made ready): it would play with another. */
    const val NO_CARD = "Its memory card isn't there: start the game again"

    /** Shown when the game's save couldn't be written ([why]): [leaving] the game, nothing tries again after. */
    fun notSaved(why: String, leaving: Boolean): String = if (leaving) "The game couldn't be saved: $why" else "Couldn't save: $why. Genkan keeps trying"

    /** Where [notSaved] is said: on the game's own screen, over whatever is in front, or not at all. */
    enum class Place { GAME, OVER_ALL, NOWHERE }

    /**
     * Where a save that couldn't be written is said. The game's own notice goes with its screen, also
     * as the player is [pausing] (Home), when that screen still has the focus: what is said then stands
     * over what comes next. It is said once there, not again at each try while [paused], and once on
     * [leaving], which saves twice ([said]: the first time did). A screen without the [focus], as when
     * the bottom one was touched, can have something over it.
     */
    fun notSavedPlace(leaving: Boolean, said: Boolean, pausing: Boolean, paused: Boolean, focus: Boolean): Place = when {
        leaving -> if (said) Place.NOWHERE else Place.OVER_ALL
        pausing -> Place.OVER_ALL
        paused -> Place.NOWHERE
        else -> if (focus) Place.GAME else Place.OVER_ALL
    }

    /** Shown when the game can't be heard: its sound stream wouldn't open, or stopped. */
    fun noSound(problem: String): String = "No sound: $problem"

    /** Shown when the device has stayed at its heat limit ([limitC], HeatCeiling): the player should stop. */
    fun tooHot(limitC: Int): String = "Too hot: the device is at $limitC °C. Save, and let it cool before playing on"

    /**
     * Shown when the device ran hot and the game will start at a lighter ladder step next time
     * ([label], the step's own): cooler, but not always as fast, which it says.
     */
    fun runningWarm(label: String): String = "Running warm: next start uses $label, cooler but it may run slower"

    /** An output device as the log names it: its type, for telling speaker, Bluetooth and wired apart. */
    fun outputType(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth a2dp"
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> "bluetooth le"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bluetooth sco"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "usb"
        AudioDeviceInfo.TYPE_HDMI -> "hdmi"
        else -> "type $type"
    }
}
