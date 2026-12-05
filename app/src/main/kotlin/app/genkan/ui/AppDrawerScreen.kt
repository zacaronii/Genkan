package app.genkan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.draw.alpha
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

/** The app drawer as drawn: its rows, where the pad is, the pinned and hidden apps, and what each tile does. */
data class DrawerState(
    val rows: List<Pair<DrawerRow, List<DrawerApp>>>,
    val focus: AppDrawer.Focus,
    val pinned: Set<String> = emptySet(),
    /** A short message (an app that couldn't open, a pin), shown in the drawer over the library's. */
    val notice: String? = null,
    /** "Show hidden apps" is on: the Hidden row is listed. */
    val showHidden: Boolean = false,
    /** The app whose menu a long press opened, or null. */
    val menu: DrawerApp? = null,
)

/**
 * The app drawer over the library's top screen: a row for each of the pinned, emulators, tools,
 * games and the apps shown by choice (only those with apps), and the hidden ones dimmed while
 * "Show hidden apps" is on. Each app is an icon and its name. The pad's app is outlined and kept
 * in view; a tap opens an app, a long press opens its menu (pin, hide).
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
    onToggleShowHidden: () -> Unit = {},
    onPin: (DrawerApp) -> Unit = {},
    onHide: (DrawerApp) -> Unit = {},
    onCloseMenu: () -> Unit = {},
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
            .backgroundToEdge(colors.background)
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Apps", style = MaterialTheme.typography.headlineMedium, color = colors.primary, modifier = Modifier.weight(1f))
            Chip(if (state.showHidden) "Hide hidden apps" else "Show hidden apps", onToggleShowHidden)
            Spacer(Modifier.width(12.dp))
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
                                pinned = app.target in state.pinned,
                                dimmed = row == DrawerRow.HIDDEN,
                                onTap = { onTap(rowIndex, columnIndex) },
                                onLongPress = { onLongPress(app) },
                            )
                        }
                    }
                }
            }
        }
        state.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        val focusedHidden = state.rows.getOrNull(state.focus.row)?.first == DrawerRow.HIDDEN
        HintRow(
            listOfNotNull(
                ButtonHint(PadButton.A, "Open").takeIf { focused != null },
                focused?.let { ButtonHint(PadButton.X, if (it.target in state.pinned) "Unpin" else "Pin") },
                focused?.let { ButtonHint(PadButton.Y, if (focusedHidden) "Show" else "Hide") },
                ButtonHint(PadButton.SELECT, if (state.showHidden) "Hide hidden apps" else "Show hidden apps"),
                ButtonHint(PadButton.B, "Close"),
            ),
        )
    }
    state.menu?.let { app ->
        val hidden = state.rows.any { (row, apps) -> row == DrawerRow.HIDDEN && apps.any { it.target == app.target } } ||
            state.rows.none { (_, apps) -> apps.any { it.target == app.target } }
        AppMenu(app, pinned = app.target in state.pinned, hidden = hidden, onPin = { onPin(app) }, onHide = { onHide(app) }, onDismiss = onCloseMenu)
    }
}

/** A long press's menu over the drawer: pin or unpin the app, hide or show it, or nothing. */
@Composable
private fun AppMenu(app: DrawerApp, pinned: Boolean, hidden: Boolean, onPin: () -> Unit, onHide: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(colors.surface)
                // A tap on the card itself isn't a tap outside it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(app.label, style = MaterialTheme.typography.titleLarge, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Chip(if (pinned) "Unpin" else "Pin", onPin)
                Chip(if (hidden) "Show" else "Hide", onHide)
                Chip("Cancel", onDismiss)
            }
        }
    }
}

/** An app's tile: its icon, its name under it, outlined while the pad is on it, a star when pinned, faded when hidden. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(app: DrawerApp, icon: Any?, focused: Boolean, pinned: Boolean, dimmed: Boolean, onTap: () -> Unit, onLongPress: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .width(TILE)
            .clip(shape)
            .background(if (focused) colors.primary.copy(alpha = 0.18f) else colors.surface, shape)
            .border(2.dp, if (focused) colors.primary else Color.Transparent, shape)
            .combinedClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onTap, onLongClick = onLongPress)
            .padding(10.dp)
            .alpha(if (dimmed) 0.45f else 1f),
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
            if (pinned) Text("★", style = MaterialTheme.typography.titleMedium, color = colors.primary, modifier = Modifier.align(Alignment.TopEnd))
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
