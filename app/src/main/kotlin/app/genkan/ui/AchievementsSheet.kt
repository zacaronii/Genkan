package app.genkan.ui

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.genkan.cheevos.RaAchievement

/**
 * A game's RetroAchievements as last seen while it played (RetroAchievements lists them only for a
 * running game): earned ones starred, each with its points and progress. Close or Back closes it.
 */
@Composable
fun AchievementsSheet(title: String, achievements: List<RaAchievement>, onClose: () -> Unit, modifier: Modifier = Modifier, padFocus: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    // With the pad, Close has the focus (nothing in the list can), and up and down scroll the list.
    val close = remember { FocusRequester() }
    val list = rememberLazyListState()
    val scrolls = rememberCoroutineScope()
    Column(
        modifier
            .fillMaxSize()
            .padSheet(padFocus, close)
            .onPreviewKeyEvent { event ->
                val by = when (event.key) {
                    Key.DirectionDown -> ManualKeys.SCROLL_SHARE
                    Key.DirectionUp -> -ManualKeys.SCROLL_SHARE
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) scrolls.launch { list.animateScrollBy(by * list.layoutInfo.viewportSize.height) }
                true
            }
            .pointerInput(Unit) {}
            .backgroundToEdge(colors.background)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = colors.primary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(Modifier.focusRequester(close)) { Chip("Close", onClose) }
        }
        Text(AchievementsText.summary(achievements), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(achievements, key = { it.id }) { a ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Its badge: the one kept by the player when there is one, else fetched (and kept by Coil).
                    badgeModel(a.badge)?.let { model ->
                        coil3.compose.AsyncImage(model = model, contentDescription = null, modifier = Modifier.size(48.dp))
                    }
                    Column {
                        Text((if (a.unlocked) "★ " else "") + a.title, style = MaterialTheme.typography.titleSmall, color = if (a.unlocked) colors.primary else colors.onSurface)
                        Text(AchievementsText.detail(a), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** A badge's image for [url]: the kept file, else the address itself; null for none, or a host it won't fetch from. */
@Composable
private fun badgeModel(url: String): Any? {
    if (url.isEmpty()) return null
    val context = androidx.compose.ui.platform.LocalContext.current
    val badges = androidx.compose.runtime.remember { app.genkan.cheevos.RaBadges(app.genkan.cheevos.RaBadges.dir(context.filesDir)) }
    if (badges.file(url) == null) return null
    return badges.cached(url) ?: url
}

object AchievementsText {
    /** "3 of 12 earned · 25 of 100 points", as last seen. */
    fun summary(list: List<RaAchievement>): String {
        val earned = list.filter { it.unlocked }
        return "${earned.size} of ${list.size} earned · ${earned.sumOf { it.points }} of ${list.sumOf { it.points }} points, as last seen while playing"
    }

    fun detail(a: RaAchievement): String =
        listOfNotNull(a.description.ifEmpty { null }, "${a.points} point${if (a.points == 1) "" else "s"}", a.progress.takeIf { it.isNotEmpty() && !a.unlocked })
            .joinToString(" · ")

    /** The details button's words. */
    fun button(list: List<RaAchievement>): String = "Achievements: ${list.count { it.unlocked }} of ${list.size} earned"
}
