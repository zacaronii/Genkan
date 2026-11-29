package app.genkan.core

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What plays each game, when it isn't its console's choice (files/tuning/players.json, by RomM rom
 * id): one of its console's built-in cores, or [CoreCatalog.EXTERNAL] for its emulator app. Chosen
 * on the game's settings; none is Automatic, the console's "Plays with" (CoreCatalog.forGame).
 */
@Singleton
class GamePlayers internal constructor(private val dir: File) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "tuning"))

    /** Counts this process's changes, for screens showing a choice to read it again. */
    val changes = MutableStateFlow(0)

    /** What plays RomM rom [romId], or null for Automatic (its console's). */
    @Synchronized
    fun choice(romId: Long): String? = read().optString(romId.toString()).takeIf { it.isNotBlank() }

    /** Chooses [player] for [romId]; null goes back to Automatic. */
    @Synchronized
    fun set(romId: Long, player: String?) {
        val all = read()
        if (player == null) all.remove(romId.toString()) else all.put(romId.toString(), player)
        dir.mkdirs()
        // Whole or not at all, as TuningStore's.
        val part = File(dir, "$FILE.part")
        part.writeText(all.toString())
        part.renameTo(File(dir, FILE))
        changes.value++
    }

    private fun read(): JSONObject = runCatching { JSONObject(File(dir, FILE).readText()) }.getOrDefault(JSONObject())

    companion object {
        const val FILE = "players.json"
    }
}
