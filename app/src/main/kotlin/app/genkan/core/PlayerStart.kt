package app.genkan.core

import android.content.Intent
import java.io.File

/** What a start asks of the player, held against the game it has open. */
internal object PlayerStart {
    /** Whether [start] is for the game already open: the same file ([rom]), writing to the same saves ([test] play or not). */
    fun sameAs(rom: File?, test: Boolean, start: Intent): Boolean =
        rom != null && start.getStringExtra(CoreActivity.EXTRA_ROM) == rom.path && start.getBooleanExtra(CoreActivity.EXTRA_TEST, false) == test
}
