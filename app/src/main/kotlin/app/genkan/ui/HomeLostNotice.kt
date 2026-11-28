package app.genkan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/**
 * On the bottom screen when another app has become the home app (HomeGuard): what happened, and
 * either make Genkan home again or close this screen, giving the bottom display back.
 */
@Composable
fun HomeLostNotice(onMakeHome: () -> Unit, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            // A touch on the notice is its own: nothing underneath takes it.
            .pointerInput(Unit) {}
            .background(colors.background)
            .padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Another app is now the home screen", style = MaterialTheme.typography.headlineSmall, color = colors.primary, textAlign = TextAlign.Center)
        Text(
            "Home opens it on the top screen instead of Genkan. Make Genkan home again, or close this screen to leave the other app as home.",
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Chip("Make Genkan home again", onMakeHome)
            Chip("Close", onClose)
        }
    }
}
