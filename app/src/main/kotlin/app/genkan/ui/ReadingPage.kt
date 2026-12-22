package app.genkan.ui

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Reading beside a game in an emulator app, on a device with one screen: Home brings Genkan up
 * on the Reading page and the play goes on, until B ends it or A goes back to the game.
 */
object ReadingPlace {
    /**
     * Whether coming back to Genkan keeps the open play in [emulatorPackage] going, on the Reading
     * page, rather than ending it: on a device with [oneScreen] (its hardware, not whether the
     * companion is placed), in an emulator app (not the built-in player, [ownPackage], whose reader
     * opens over the game) that keeps running behind Genkan. A one-shot launch (RetroArch's, a
     * file in extras) is finished by Android as Genkan comes up, writing its saves: its play ends.
     */
    fun keepsPlay(oneScreen: Boolean, emulatorPackage: String?, ownPackage: String): Boolean =
        oneScreen && emulatorPackage != null && emulatorPackage != ownPackage &&
            app.genkan.launch.EmulatorCatalog.keepsRunning(emulatorPackage)

    /** Both ways off the page, always in sight: a game quit in the emulator still lands here. */
    val hints = listOf(ButtonHint(PadButton.A, "Back to game"), ButtonHint(PadButton.B, "End play"))

    /** Shown when the emulator can't be gone back to (uninstalled or turned off meanwhile). */
    const val GONE_NOTE = "The game was closed, so its play ended"

    sealed interface Back {
        /** Bring the emulator back with [intent]. */
        data class Resume(val intent: Intent) : Back
        /** The emulator is gone: the play ends. */
        data object Gone : Back
    }

    /**
     * Back to the game, from the emulator's own launch intent [launch] (null once it can't be
     * started): sent as the home screen sends it, so a running emulator comes back as it was.
     * Never the game's file again: an emulator Android closed meanwhile opens at its own start.
     */
    fun back(launch: Intent?): Back = launch
        ?.let { Back.Resume(Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)) }
        ?: Back.Gone
}

/** The play kept going while its reading is on the page: [romId] in [emulatorPackage]. */
data class Reading(val romId: Long, val emulatorPackage: String, val title: String, val emulator: String)

/** The Reading page: what's playing, the reader ([reader]) and the two ways off. */
@Composable
fun ReadingPage(reading: Reading, reader: @Composable () -> Unit) =
    ReaderPage("Playing ${reading.title} in ${reading.emulator}", ReadingPlace.hints, reader)

/** A game's lines from the library, on one screen, where the reader has no screen of its own. */
object LinesPlace {
    /** The page's one way off: back to where it was opened from (the library, or the game's details). */
    val hints = listOf(ButtonHint(PadButton.B, "Back"))

    fun header(title: String) = "Lines: $title"

    /**
     * Whether a game's lines are offered from the library: on one screen ([oneScreen]), and while
     * no play is open, kept in an emulator app ([keptPlay]) or held in the built-in player
     * ([builtInHeld]). Opening them makes the game what's playing, which mustn't move off a live play.
     */
    fun offered(oneScreen: Boolean, keptPlay: Boolean, builtInHeld: Boolean): Boolean = oneScreen && !keptPlay && !builtInHeld
}

/** The reader as a page of its own: [header] above it, [hints] below. */
@Composable
fun ReaderPage(header: String, hints: List<ButtonHint>, reader: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Text(
            header,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Box(Modifier.weight(1f).fillMaxWidth()) { reader() }
        HintRow(hints, Modifier.align(Alignment.End).padding(horizontal = 16.dp, vertical = 8.dp))
    }
}
