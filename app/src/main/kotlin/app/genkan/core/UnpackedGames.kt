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

    /**
     * Removes what was unpacked for [game], and its save states but for a resume state found nowhere
     * else. Says whether such a one stayed.
     */
    fun forget(game: Game): Boolean {
        GameFile.forget(root, game.key)
        return states?.let { SaveStates.forget(it, game.key, game.aside) { at -> comesBack(game.romId, at) } } ?: false
    }

    /** [game] is here again: the resume state that stayed when it was removed is its own again. */
    fun bringBack(game: Game) {
        states?.let { SaveStates.bringBack(it, game.key, game.aside) }
    }

    /**
     * A game as a state that outlives its download is kept for it: its id alone is another game's in
     * another RomM, or in one set up anew. RomM's address isn't part of it: the same RomM has more
     * than one, and another with this id and file name has the same game.
     */
    data class Game(val romId: Long, val fileName: String) {
        val key: String get() = GameFile.keyFor(romId, File(""))
        val aside: String
            get() = "$key-" + java.security.MessageDigest.getInstance("SHA-256").digest(fileName.toByteArray())
                .take(8).joinToString("") { "%02x".format(it) }
    }
}
