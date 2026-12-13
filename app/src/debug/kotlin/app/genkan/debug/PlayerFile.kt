package app.genkan.debug

import android.content.Context
import android.content.Intent
import app.genkan.core.CoreActivity
import app.genkan.core.NewerSave

/**
 * Plays a file that isn't in the library, from adb. Always a test play: such a file has no reason
 * to touch the owner's saves, so what it writes goes to scratch (TestSaves).
 */
internal object PlayerFile {
    const val ACTION = "app.genkan.debug.PLAYER_FILE"

    /**
     * What starts the player for [broadcast]; null when its `newer` option doesn't read. With it the
     * Continue question is the one over a newer save, as the launcher asks for it after looking at
     * the saves; nothing is looked at or copied here.
     */
    fun start(context: Context, broadcast: Intent): Intent? {
        val option = broadcast.getStringExtra("newer")
        val newer = option?.let { NEWER[it] ?: return null }
        return Intent(context, CoreActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(CoreActivity.EXTRA_ROM, broadcast.getStringExtra("path"))
            .putExtra(CoreActivity.EXTRA_PLATFORM, broadcast.getStringExtra("platform"))
            .putExtra(CoreActivity.EXTRA_LOW_LATENCY, broadcast.getBooleanExtra("low_latency", true))
            .putExtra(CoreActivity.EXTRA_TEST, true)
            .also { if (newer != null) it.putExtra(CoreActivity.EXTRA_NEWER_SAVE, newer.name) }
    }

    private val NEWER = mapOf("copied" to NewerSave.COPIED, "not-copied" to NewerSave.NOT_COPIED)
}
