package app.genkan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.genkan.romm.RomMState

/** When to offer to make Genkan the Home screen: once, right after signing in. */
object HomeOffer {
    /**
     * Whether going from [before] to [now] is a sign-in to follow with the offer. An account
     * already there when Genkan starts (from Loading) isn't one, so an install in use is never asked.
     */
    fun due(before: RomMState, now: RomMState, answered: Boolean, isHome: Boolean): Boolean =
        now is RomMState.SignedIn && before !is RomMState.SignedIn && before !is RomMState.Loading && !answered && !isHome
}

/** The one-time offer after signing in. A form, as the sign-in is: the D-pad moves Compose focus. */
@Composable
fun HomeOfferScreen(secondScreen: Boolean, onYes: () -> Unit, onNotNow: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val yes = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { yes.requestFocus() } }
    Column(
        Modifier.fillMaxSize().background(colors.background).padding(48.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Use Genkan as your Home screen?", style = MaterialTheme.typography.displaySmall, color = colors.primary)
        Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (secondScreen) {
                Text("It also runs the second screen.", style = MaterialTheme.typography.titleMedium, color = colors.onBackground)
            }
            ActionRow("Yes", focused = null, onClick = onYes, modifier = Modifier.focusRequester(yes))
            ActionRow("Not now", focused = null, onClick = onNotNow)
            Text(
                "You can change this in Settings, under Device.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
