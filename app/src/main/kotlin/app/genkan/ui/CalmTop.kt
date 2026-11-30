package app.genkan.ui

import android.graphics.Color as AndroidColor
import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadState
import app.genkan.launch.LocalShelves
import app.genkan.library.ContinuePlaying
import app.genkan.library.Favourites
import app.genkan.library.GameEntity
import app.genkan.play.PlayTotals

/**
 * The library's top screen, kept calm: a steady background in the console's own colour, a soft
 * glow behind the focused box from its cover, the console and the time at the top, and a short
 * footer. The pure parts are here, so they can be tested without a screen.
 */
object CalmTop {

    /** The neutral tint, for a shelf of several consoles and any console not listed. */
    const val NEUTRAL = 0xFF2E3440

    /**
     * Each console's tint, by RomM slug (the Japanese releases' consoles, as [app.genkan.library.GameCase]
     * files them): a muted mid tone from the console's own look, dark enough that the covers and
     * text stand out over it.
     */
    private val BY_SLUG: Map<String, Long> = buildMap {
        fun put(color: Long, vararg slugs: String) = slugs.forEach { put(it, color) }
        put(0xFF34467E, "psx", "ps1")
        put(0xFF2B3F7A, "ps2")
        put(0xFF3D4458, "psp")
        put(0xFF3C4A63, "nds")
        put(0xFF6E2F3B, "3ds", "n3ds", "new-nintendo-3ds")
        put(0xFF4F5A3A, "gb")
        put(0xFF5A4A7A, "gbc")
        put(0xFF4A3F8C, "gba")
        put(0xFF5B4E8A, "snes", "sfc", "sfam")
        put(0xFF8A2E2E, "nes", "famicom", "fc")
        put(0xFF8A5A2B, "fds")
        put(0xFF2F5E3F, "n64")
        put(0xFF4B4F8C, "ngc", "gc")
        put(0xFF4E5A66, "wii", "wiiu")
        put(0xFF3E3E58, "saturn")
        put(0xFF7A4A2E, "dc", "dreamcast")
        put(0xFF3A3F4A, "genesis", "megadrive", "md")
        put(0xFF4C4C5E, "tg16", "pce", "turbografx-cd", "pcecd")
        put(0xFF8A3A3A, "switch")
        put(0xFF2E4A6E, "psvita")
    }

    /** The tint for the shelf [slug] (a console's, or one of Genkan's own shelves). */
    fun tint(slug: String?): Long = when (slug) {
        null -> NEUTRAL
        Favourites.SLUG -> 0xFF6A532E
        ContinuePlaying.SLUG, LocalShelves.PC_SLUG -> NEUTRAL
        else -> BY_SLUG[slug.lowercase()] ?: NEUTRAL
    }

    /**
     * The glow behind the focused box from its cover's average colour [argb]: the same hue, made
     * bright and coloured enough to read as light (a muddy average otherwise glows grey).
     */
    fun glow(argb: Int): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(argb, hsv)
        hsv[1] = (hsv[1] * 1.3f).coerceIn(0.25f, 0.8f)
        hsv[2] = hsv[2].coerceIn(0.65f, 0.95f)
        return AndroidColor.HSVToColor(hsv)
    }

    /** The footer's muted line: the developer and the year, or for a game with neither, its [console]. */
    fun subtitle(game: GameEntity, console: String): String =
        listOfNotNull(game.developer?.takeIf { it.isNotBlank() }, game.releaseYear?.toString())
            .joinToString("  ·  ")
            .ifEmpty { console }

    /**
     * The footer's one stats line, from what is known and nothing else: a download under way (or
     * failed), the time played here, the rating (the owner's own on RomM, else the metadata's
     * average, out of 10), and the achievements earned ([achievements], earned to total, from the
     * list kept the last time the game played with them). Null when there is nothing to say.
     */
    fun stats(game: GameEntity, totals: PlayTotals?, achievements: Pair<Int, Int>?, download: DownloadEntity?): String? {
        val parts = buildList {
            when (download?.state) {
                DownloadState.QUEUED -> add("Queued")
                DownloadState.RUNNING -> {
                    val percent = if (download.bytesTotal > 0) download.bytesDone * 100 / download.bytesTotal else 0
                    add("Downloading $percent%")
                }
                DownloadState.FAILED -> add("Download failed")
                else -> Unit
            }
            totals?.totalMs?.takeIf { it > 0 }?.let { add("Played ${GameDetailsFormat.duration(it)}") }
            rating(game)?.let { add("★ $it") }
            achievements?.takeIf { it.second > 0 }?.let { (earned, total) -> add("🏆 $earned/$total") }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("     ")
    }

    /** The rating out of 10: the owner's own when set, else the metadata's average (out of 100) to one decimal. */
    fun rating(game: GameEntity): String? = when {
        game.userRating > 0 -> "${game.userRating}/10"
        (game.averageRating ?: 0f) > 0f -> "%.1f/10".format(java.util.Locale.ROOT, game.averageRating!! / 10f)
        else -> null
    }
}
