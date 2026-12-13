package app.genkan.core

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The games the built-in player unpacked (see [GameFile]), kept in [root] until their game is
 * removed, and their save states ([SaveStates], in [states]), which go with it. A resume state that
 * isn't the game's own in RomM ([comesBack], by the game and the state's time) is kept.
 */
@Singleton
class UnpackedGames(private val root: File, private val states: File? = null, private val comesBack: (Long, Long) -> Boolean = { _, _ -> true }) {
    @Inject constructor(@ApplicationContext context: Context) :
        this(
            GameFile.cacheRoot(context.noBackupFilesDir), File(context.filesDir, SaveStates.FOLDER),
            comesBack = { romId, at -> app.genkan.saves.SyncLedger(File(context.filesDir, app.genkan.saves.SyncLedger.FILE)).isGamesState(romId, at) },
        )

    /** Removes what was unpacked for the game [romId], and its save states but for a resume state found nowhere else. */
    fun forget(romId: Long) {
        val key = GameFile.keyFor(romId, File(""))
        GameFile.forget(root, key)
        states?.let { SaveStates.forget(it, key) { at -> comesBack(romId, at) } }
    }
}
