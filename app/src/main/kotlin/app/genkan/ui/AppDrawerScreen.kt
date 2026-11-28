package app.genkan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.genkan.launch.AppDrawer
import app.genkan.launch.DrawerApp
import app.genkan.launch.DrawerRow
import coil3.compose.AsyncImage

/** The app drawer as drawn: its rows, where the pad is, the favorites, and what each tile does. */
data class DrawerState(
    val rows: List<Pair<DrawerRow, List<DrawerApp>>>,
    val focus: AppDrawer.Focus,
    val favorites: Set<String> = emptySet(),
    /** A short message (an app that couldn't open, a pin), shown in the drawer over the library's. */
    val notice: String? = null,
)

/**
 * The app drawer over the library's top screen: a row for each of Favorites, the Thor's tools,
 * emulators, media and the rest (only those with apps), each app an icon and its name. The pad's
 * app is outlined and kept in view; a tap opens an app, a long press pins or unpins it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppDrawerScreen(
    state: DrawerState,
    iconOf: (DrawerApp) -> Any?,
    onTap: (row: Int, column: Int) -> Unit,
    onLongPress: (DrawerApp) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val rowsState = rememberLazyListState()
    LaunchedEffect(state.focus.row) { if (state.rows.isNotEmpty()) rowsState.animateScrollToItem(state.focus.row) }
    val focused = state.rows.getOrNull(state.focus.row)?.second?.getOrNull(state.focus.column)
    Column(
        modifier
            .fillMaxSize()
            // A touch on the drawer is its own: none reaches the library underneath.
            .pointerInput(Unit) {}
            .background(colors.background)
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Apps", style = MaterialTheme.typography.headlineMedium, color = colors.primary, modifier = Modifier.weight(1f))
            Chip("Close", onClose)
        }
        LazyColumn(Modifier.weight(1f), state = rowsState, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(state.rows, key = { _, row -> row.first.name }) { rowIndex, (row, apps) ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(row.title, style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
                    val appsState = rememberLazyListState()
                    val column = if (rowIndex == state.focus.row) state.focus.column else -1
                    LaunchedEffect(column) { if (column >= 0) appsState.animateScrollToItem((column - 2).coerceAtLeast(0)) }
                    LazyRow(state = appsState, horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(end = 32.dp)) {
                        itemsIndexed(apps, key = { _, app -> app.target }) { columnIndex, app ->
                            AppTile(
                                app,
                                icon = iconOf(app),
                                focused = rowIndex == state.focus.row && columnIndex == state.focus.column,
                                favorite = app.target in state.favorites,
                                onTap = { onTap(rowIndex, columnIndex) },
                                onLongPress = { onLongPress(app) },
                            )
                        }
                    }
                }
            }
        }
        state.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        HintRow(
            listOfNotNull(
                ButtonHint(PadButton.A, "Open").takeIf { focused != null },
                focused?.let { ButtonHint(PadButton.X, if (it.target in state.favorites) "Unpin" else "Pin to Favorites") },
                ButtonHint(PadButton.B, "Close"),
            ),
        )
    }
}

/** An app's tile: its icon, its name under it, outlined while the pad is on it, a star when pinned. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(app: DrawerApp, icon: Any?, focused: Boolean, favorite: Boolean, onTap: () -> Unit, onLongPress: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .width(TILE)
            .clip(shape)
            .background(if (focused) colors.primary.copy(alpha = 0.18f) else colors.surface, shape)
            .border(2.dp, if (focused) colors.primary else Color.Transparent, shape)
            .combinedClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap, onLongClick = onLongPress)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(ICON), contentAlignment = Alignment.Center) {
            if (icon != null) {
                AsyncImage(model = icon, contentDescription = app.label, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            } else {
                // No icon: the name's first letter, as a plain tile.
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(colors.surfaceVariant), contentAlignment = Alignment.Center) {
                    Text(app.label.take(1), style = MaterialTheme.typography.headlineMedium, color = colors.onSurfaceVariant)
                }
            }
            if (favorite) Text("★", style = MaterialTheme.typography.titleMedium, color = colors.primary, modifier = Modifier.align(Alignment.TopEnd))
        }
        Text(
            app.label,
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val TILE = 112.dp
private val ICON = 64.dp
