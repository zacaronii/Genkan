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
        val notes = mutableListOf<String>()
        val card = own?.card ?: free(game, listed, library, notes)
        val first = File(folder, card)
        val second = File(folder, secondOf(card))
        listOf(first, second).firstOrNull { it.exists() && !(it.isFile && it.canRead()) }?.let { throw IOException("${it.name} can't be read") }
        // Both are looked at before anything is changed: a damaged one stops the start here.
        val kept = open || listOf(first, second).filter { it.length() > 0 }.map(::keepLast).all { it }
        // Before anything is made: the copies of a card that's gone may be all there is of it.
        val gone = listOf(first, second).filter { it.length() == 0L }.associateWith(::putAside)
        if (!kept) notes += "no copy of its memory card could be kept"
        if (first.length() == 0L) {
            if (own != null || gone[first] != null) notes += "its memory card was gone: this is a new one" + lastCopy(gone[first])
            make(first, second, notes)
        }
        gone[second]?.let { notes += "its second memory card was gone" + lastCopy(it) }
        val entry = Listed(card, game)
        if (own != entry) write(listed.filter { it != own && it.card != card } + entry)
        Cards.Ready(first, second.takeIf { it.length() > 0 }, notes.joinToString("; ").ifEmpty { null }?.replaceFirstChar(Char::uppercase))
    } catch (e: Damaged) {
        Log.w(TAG, "Damaged: ${e.card}")
        val kept = keptOf(e.card)
        Cards.Failed(
            "Not started: its memory card ${e.card.name} in $FOLDER is damaged. " +
                if (kept.length() > 0) "Put back its last copy, ${kept.relativeTo(storage).path}, or delete the card to start with a new one"
                else "There's no copy of it; delete it to start with a new one",
        )
    } catch (e: IOException) {
        Log.w(TAG, "No memory card for ${game.file}", e)
        Cards.Failed("Not started: its memory card couldn't be got ready (${reason(e)})")
    }

    /** A game's own [card] that a game can't go on with. */
    private class Damaged(val card: File) : Exception()

    /**
     * Puts [first] in place, and [second] before it, as copies of the shared cards that hold saves.
     * One of those that's damaged isn't copied: no game could go on with it. Says either in [notes].
     */
    private fun make(first: File, second: File, notes: MutableList<String>) {
        // A shared card that's there and can't be read stops it here: its saves would seem gone.
        val held = listOf(SHARED_1, SHARED_2).map { name ->
            val card = File(shared, name)
            val bytes = if (card.exists()) card.readBytes().takeIf(Ps2Card::hasSaves) else null
            if (bytes != null) {
                val kept = File(backups, "shared/$name")
                if (kept.length() == 0L) WholeFile.write(kept, card.lastModified()) { it.write(bytes) }
                if (!Ps2Card.isWhole(bytes)) notes += "the memory card all PS2 games had is damaged and wasn't copied (it's in $BACKUPS/shared/$name)"
            }
            bytes?.takeIf(Ps2Card::isWhole)
        }
        // Slot 1's comes last: with it in place the game has its cards. A second one that's there stays:
        // it's this game's from before, or from a start that got no further.
        held[1]?.let { bytes -> if (second.length() == 0L) WholeFile.write(second) { it.write(bytes) } }
        WholeFile.write(first) { it.write(held[0] ?: Ps2Card.formatted(now())) }
        if (held.any { it != null }) notes += "its memory card starts as a copy of the one all PS2 games had"
    }

    private fun keptOf(card: File) = File(backups, "${card.nameWithoutExtension}/last-play.ps2")

    /** Renames the copy kept of [card], which is gone, so that later ones don't go over it; its new place, or null when there's none. */
    private fun putAside(card: File): File? {
        val kept = keptOf(card).takeIf { it.length() > 0 } ?: return null
        val aside = File(kept.parentFile, "gone-${now()}.ps2")
        if (!kept.renameTo(aside)) throw IOException("the copy kept of ${card.name} can't be put aside")
        return aside
    }

    private fun lastCopy(aside: File?) = aside?.let { " (the old one's last copy is ${it.relativeTo(storage).path})" }.orEmpty()

    /**
     * Copies [card] to save-backups as it is before this play, over the copy of the play before; false
     * when it couldn't. A damaged one never goes over its last good copy: it's [Damaged] instead.
     */
    private fun keepLast(card: File): Boolean {
        val kept = keptOf(card)
        val bytes = card.readBytes()
        // One that's blank with nothing kept of it was never more: the game offers to format it.
        if (!Ps2Card.isWhole(bytes) && !(Ps2Card.isBlank(bytes) && kept.length() == 0L)) throw Damaged(card)
        if (kept.length() == card.length() && kept.lastModified() == card.lastModified()) return true
        return try {
            // An empty one is nothing to keep, and the copy there may be all that's left.
            if (Ps2Card.hasSaves(bytes)) WholeFile.write(kept, card.lastModified()) { it.write(bytes) }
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

    /**
     * A name for [game]'s card that no other game's has. A card there that's nobody's is taken as its
     * own: the list was lost. Where another game in [library] has the same name it could be that one's:
     * it's only taken when each of those has a card with its id, and said in [notes] either way.
     */
    private fun free(game: Game, listed: List<Listed>, library: List<Game>, notes: MutableList<String>): String {
        val stem = stemOf(game.file)
        val withId = "$stem (${game.id})"
        fun taken(name: String) = listed.any { it.card.equals("$name.ps2", ignoreCase = true) || secondOf(it.card).equals("$name.ps2", ignoreCase = true) }
        fun there(name: String) = File(folder, "$name.ps2").length() > 0
        if (!taken(withId) && there(withId)) return "$withId.ps2"
        val ids = sequenceOf(withId) + generateSequence(2) { it + 1 }.map { "$stem (${game.id}-$it)" }
        if (taken(stem)) return ids.first { !taken(it) } + ".ps2"
        val others = library.filter { it.id != game.id && stemOf(it.file).equals(stem, ignoreCase = true) }
        val plain = File(folder, "$stem.ps2")
        // One with nothing on it is nobody's loss (a start that got no further made it).
        if (others.isNotEmpty() && plain.isFile && plain.length() > 0 && Ps2Card.hasSaves(plain.readBytes())) {
            if (!others.all { there("$stem (${it.id})") }) {
                notes += "the list of memory cards was lost, and two games have this name: ${plain.name} may be this one's, so it wasn't used"
                return ids.first { !taken(it) } + ".ps2"
            }
            notes += "the list of memory cards was lost, and two games have this name: ${plain.name} was taken as this one's"
        }
        return "$stem.ps2"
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
