package app.genkan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.genkan.input.PadKey
import app.genkan.input.Wrap
import app.genkan.romm.RomMState

/** When to offer to make Genkan the Home screen: once, right after signing in, until it's answered. */
object HomeOffer {
    /**
     * Whether going from [before] to [now] is a sign-in to follow with the offer. An account
     * already there when Genkan starts (from Loading) isn't one, so an install in use is never asked.
     */
    fun due(before: RomMState, now: RomMState, answered: Boolean, isHome: Boolean): Boolean =
        now is RomMState.SignedIn && before !is RomMState.SignedIn && before !is RomMState.Loading && !answered && !isHome

    /**
     * Whether Genkan starting with an account ([before] Loading, [now] signed in) brings back an
     * offer made and left unanswered ([pending]): Genkan was closed or stopped while it was up.
     */
    fun resumes(before: RomMState, now: RomMState, pending: Boolean, answered: Boolean, isHome: Boolean): Boolean =
        now is RomMState.SignedIn && before is RomMState.Loading && pending && !answered && !isHome

    enum class Answer(val label: String) { YES("Yes"), NOT_NOW("Not now") }

    /** What a key does: the row the pad is on afterwards, and the answer if it gave one. */
    data class KeyResult(val row: Answer, val answer: Answer? = null)

    /**
     * [key] with the pad on [row]. Only a fresh press answers, so an A still held from "Sign in"
     * can't. B is "Not now"; other buttons do nothing.
     */
    fun onKey(row: Answer, key: PadKey, repeatCount: Int): KeyResult = when (key) {
        PadKey.UP, PadKey.DOWN ->
            KeyResult(Answer.entries[Wrap.step(row.ordinal, Answer.entries.size, if (key == PadKey.UP) -1 else 1, repeatCount)])
        PadKey.A -> KeyResult(row, row.takeIf { repeatCount == 0 })
        PadKey.B -> KeyResult(row, Answer.NOT_NOW.takeIf { repeatCount == 0 })
        else -> KeyResult(row)
    }
}

/**
 * The one-time offer after signing in, the pad on [row]. The activity gives it the pad's keys, as
 * the library gets them: Compose focus can't be taken after a touch, and the sign-in may be one.
 */
@Composable
fun HomeOfferScreen(secondScreen: Boolean, row: HomeOffer.Answer, onAnswer: (HomeOffer.Answer) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().background(colors.background).padding(48.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Use Genkan as your Home screen?", style = MaterialTheme.typography.displaySmall, color = colors.primary)
        Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (secondScreen) {
                Text("It also runs the second screen.", style = MaterialTheme.typography.titleMedium, color = colors.onBackground)
            }
            HomeOffer.Answer.entries.forEach { answer ->
                ActionRow(answer.label, focused = answer == row, onClick = { onAnswer(answer) })
            }
            Text(
                "You can change this in Settings, under Device.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
