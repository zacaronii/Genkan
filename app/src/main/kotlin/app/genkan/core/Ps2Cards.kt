package app.genkan.core

import android.util.Log
import app.genkan.download.DownloadPaths
import app.genkan.saves.WholeFile
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Each PS2 game's own memory card for the built-in player, in Genkan/saves/lrps2 on shared storage
 * ([storage]), named after the game's file in RomM. Before this every game wrote to the one card in the
 * core's own folder ([shared], slots 1 and 2), which is never written again: a game's first card is a
 * copy of it where it holds saves (its own, and those of an earlier part it reads), else an empty one.
 *
 * Which game a card is belongs to the list beside the cards ([LIST]): a game renamed in RomM keeps its
 * card, and two games of one name have a card each. A card is in its place whole before it's listed,
 * and only then is it the game's. One that can't be made stops the start: the game would otherwise
 * begin with an empty card, or write to another.
 */
class Ps2Cards(private val storage: File, private val shared: File, private val now: () -> Long = System::currentTimeMillis) {

    /** A game as RomM has it: [file] its file or folder there, [size] in bytes (0: not known). */
    data class Game(val id: Long, val file: String, val name: String, val size: Long)

    sealed class Cards {
        /** The card for slot 1, and slot 2's where the shared one there held saves; [note]: what the player should know. */
        data class Ready(val first: File, val second: File?, val note: String? = null) : Cards()
        data class Failed(val reason: String) : Cards()
    }

    private data class Listed(val card: String, val game: Game)

    private val folder = File(storage, FOLDER)
    private val backups = File(storage, BACKUPS)

    /**
     * [game]'s cards, made when it has none, and the ones it has copied to save-backups before this play.
     * [library]: the PS2 games there now, for a game RomM gave another id. [open]: it's being played,
     * and only comes back in front: its cards may be half written, so they aren't copied now.
     */
    @Synchronized
    fun forLaunch(game: Game, library: List<Game>, open: Boolean = false): Cards = try {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("the folder $FOLDER can't be made: is All files access on?")
        val listed = read()
        val own = listed.firstOrNull { it.game.id == game.id && same(it.game, game) } ?: formerly(game, listed, library)
        val card = own?.card ?: free(game, listed)
        val first = File(folder, card)
        val second = File(folder, secondOf(card))
        val notes = mutableListOf<String>()
        if (first.length() > 0) {
            listOf(first, second).firstOrNull { it.exists() && !(it.isFile && it.canRead()) }?.let { throw IOException("${it.name} can't be read") }
            if (!open && listOf(first, second).filter { it.length() > 0 }.map(::keepLast).any { !it }) notes += "no copy of its memory card could be kept"
        } else {
            val kept = keptOf(first).takeIf { it.length() > 0 }
            // What was kept of the card that's gone may be all there is: the new one's copies don't go over it.
            if (kept != null && !kept.renameTo(File(kept.parentFile, "gone-${now()}.ps2"))) throw IOException("the copy kept of its old memory card can't be put aside")
            val copied = make(first, second)
            if (own != null || kept != null) notes += "its memory card was gone: this is a new one" + if (kept != null) " (the old one's last copy is in $BACKUPS)" else ""
            if (copied) notes += "its memory card starts as a copy of the one all PS2 games had"
        }
        val entry = Listed(card, game)
        if (own != entry) write(listed.filter { it != own && it.card != card } + entry)
        Cards.Ready(first, second.takeIf { it.length() > 0 }, notes.joinToString("; ").ifEmpty { null }?.replaceFirstChar(Char::uppercase))
    } catch (e: IOException) {
        Log.w(TAG, "No memory card for ${game.file}", e)
        Cards.Failed("Not started: its memory card couldn't be got ready (${reason(e)})")
    }

    /** Puts [first] in place, and [second] before it where the shared card there held saves; true when they are copies. */
    private fun make(first: File, second: File): Boolean {
        val from = listOf(SHARED_1, SHARED_2).map { File(shared, it) }
        // A shared card that's there and can't be read stops it here: its saves would seem gone.
        val held = from.map { it.exists() && Ps2Card.hasSaves(it.readBytes()) }
        from.filterIndexed { i, _ -> held[i] }.forEach { card ->
            val kept = File(backups, "shared/${card.name}")
            if (kept.length() == 0L) WholeFile.copy(card, kept, keepTime = true)
        }
        // Slot 1's comes last: with it in place the game has its cards. A second one that's there stays:
        // it's this game's from before, or from a start that got no further.
        if (held[1] && second.length() == 0L) WholeFile.copy(from[1], second)
        if (held[0]) WholeFile.copy(from[0], first) else WholeFile.write(first) { it.write(Ps2Card.formatted(now())) }
        return held.any { it }
    }

    private fun keptOf(card: File) = File(backups, "${card.nameWithoutExtension}/last-play.ps2")

    /** Copies [card] to save-backups as it is before this play, over the copy of the play before; false when it couldn't. */
    private fun keepLast(card: File): Boolean {
        val kept = keptOf(card)
        if (kept.length() == card.length() && kept.lastModified() == card.lastModified()) return true
        return try {
            // An empty one is nothing to keep, and the copy there may be all that's left.
            if (Ps2Card.hasSaves(card.readBytes())) WholeFile.copy(card, kept, keepTime = true)
            true
        } catch (e: IOException) {
            Log.w(TAG, "No copy of ${card.name} kept", e)
            false
        }
    }

    /** The card of a game that isn't in [library] as it was listed and is [game] but for its id, when there's just one. */
    private fun formerly(game: Game, listed: List<Listed>, library: List<Game>): Listed? = listed.singleOrNull { entry ->
        entry.game.file.equals(game.file, ignoreCase = true) && (entry.game.size == game.size || entry.game.name == game.name) &&
            library.none { it.id == entry.game.id && same(it, entry.game) }
    }

    /**
     * Whether [a] and [b], of one id, are one game: renamed or given another disc it still is. An id
     * alone isn't enough, as another server's games have the same ones.
     */
    private fun same(a: Game, b: Game) = a.file == b.file || a.name == b.name || (a.size > 0 && a.size == b.size)

    /** A name for [game]'s card that no other game's has. A card there that's nobody's is taken as its own: the list was lost. */
    private fun free(game: Game, listed: List<Listed>): String {
        val stem = stemOf(game.file)
        val withId = "$stem (${game.id})"
        fun taken(name: String) = listed.any { it.card.equals("$name.ps2", ignoreCase = true) || secondOf(it.card).equals("$name.ps2", ignoreCase = true) }
        if (!taken(withId) && File(folder, "$withId.ps2").length() > 0) return "$withId.ps2"
        return (sequenceOf(stem, withId) + generateSequence(2) { it + 1 }.map { "$stem (${game.id}-$it)" }).first { !taken(it) } + ".ps2"
    }

    private fun read(): List<Listed> {
        val file = File(folder, LIST)
        if (!file.exists()) return emptyList()
        val text = file.readText()
        return try {
            val all = JSONObject(text).getJSONObject("cards")
            all.keys().asSequence().map { card ->
                val o = all.getJSONObject(card)
                Listed(card, Game(o.getLong("id"), o.getString("file"), o.getString("name"), o.getLong("size")))
            }.filter { '/' !in it.card }.toList()
        } catch (e: JSONException) {
            // The cards are still there under their names, and are taken by those (free).
            Log.w(TAG, "$LIST can't be read: made again", e)
            emptyList()
        }
    }

    private fun write(listed: List<Listed>) {
        val all = JSONObject()
        listed.forEach { (card, game) ->
            all.put(card, JSONObject().put("id", game.id).put("file", game.file).put("name", game.name).put("size", game.size))
        }
        WholeFile.write(File(folder, LIST)) { it.write(JSONObject().put("cards", all).toString(1).toByteArray()) }
    }

    private fun reason(e: IOException) = e.message.orEmpty().let {
        when {
            "ENOSPC" in it || "No space left" in it -> "the storage is full"
            "EACCES" in it || "EPERM" in it || "Permission denied" in it -> "Genkan isn't allowed to write there (All files access)"
            it.startsWith("/") || it.isEmpty() -> "a file couldn't be read or written"
            else -> it
        }
    }

    companion object {
        private const val TAG = "Ps2Cards"
        const val FOLDER = "Genkan/saves/lrps2"
        private const val BACKUPS = "Genkan/save-backups/lrps2"
        /** Beside the cards, so it stays with them when Genkan is installed again. */
        const val LIST = "cards.json"
        /** The core's shared cards, in its system folder (files/system). */
        const val SHARED = "pcsx2/memcards"
        private const val SHARED_1 = "Mcd001.ps2"
        private const val SHARED_2 = "Mcd002.ps2"

        /** The core's options for its two slots (patches/lrps2/0004), by the files' paths. */
        fun options(first: File, second: File?): Map<String, String> =
            mapOf("genkan_memory_card_1" to first.absolutePath) + (second?.let { mapOf("genkan_memory_card_2" to it.absolutePath) } ?: emptyMap())

        private fun secondOf(card: String) = card.removeSuffix(".ps2") + " (card 2).ps2"

        private val ENDINGS = setOf("iso", "chd", "cso", "zso", "ciso", "cue", "bin", "elf", "m3u", "zip", "7z")

        /** [file] without its type, short enough for what's put after it. A folder's name has no type. */
        private fun stemOf(file: String): String {
            val plain = DownloadPaths.safe(file)
            var stem = if (plain.substringAfterLast('.', "").lowercase() in ENDINGS) plain.substringBeforeLast('.').ifEmpty { plain } else plain
            while (stem.toByteArray().size > MAX_STEM_BYTES) stem = stem.dropLast(1)
            return stem
        }

        /** Of a file name's 255: room for the id, the second card's name and the part file's ending. */
        private const val MAX_STEM_BYTES = 190
    }
}
