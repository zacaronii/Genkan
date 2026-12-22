package app.genkan.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

/**
 * A sheet over a page the pad drives ([active]; on a bottom screen, where only touch does, this is
 * nothing): [first] takes the focus as the sheet opens, and again should the focused button go
 * away, and the D-pad stays in the sheet, never reaching the buttons underneath.
 */
@Composable
fun Modifier.padSheet(active: Boolean, first: FocusRequester): Modifier {
    if (!active) return this
    var inside by remember { mutableStateOf(false) }
    // A frame first: a lazy row's requester is attached once it's laid out.
    LaunchedEffect(inside) { if (!inside) { withFrameNanos {}; first.tryFocus() } }
    return onFocusChanged { inside = it.hasFocus }
        .focusProperties { onExit = { cancelFocusChange() } }
        .focusGroup()
}

/** The button that had the focus last on a page the pad drives, to go back to. */
class PadFocusMemory {
    var last: FocusRequester? = null
}

val LocalPadFocusMemory = compositionLocalOf<PadFocusMemory?> { null }

/** Remembers this button in the page's [LocalPadFocusMemory], when it has one, as it takes the focus. */
@Composable
fun Modifier.remembersPadFocus(): Modifier {
    val memory = LocalPadFocusMemory.current ?: return this
    val me = remember { FocusRequester() }
    return focusRequester(me).onFocusChanged { if (it.isFocused) memory.last = me }
}

/**
 * The page itself under its sheets, when the pad drives it ([active]). While something covers it
 * ([covered]) the pad can't get in; once nothing does, or its focused button went away, the focus
 * goes back to the button last on ([memory]), else to [first].
 */
@Composable
fun Modifier.padPage(active: Boolean, covered: Boolean, memory: PadFocusMemory, first: FocusRequester): Modifier {
    if (!active) return this
    var inside by remember { mutableStateOf(false) }
    // Where to go back to, taken as it's covered: when the sheet goes, Compose puts the focus on the
    // page's first button by itself, which must not count as the last one the pad was on.
    var back by remember(memory) { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(covered) {
        if (covered) back = memory.last
        else back?.let {
            back = null
            withFrameNanos {}
            if (!it.tryFocus()) first.tryFocus()
        }
    }
    LaunchedEffect(inside, covered) {
        if (inside || covered) return@LaunchedEffect
        withFrameNanos {}
        if (!inside && memory.last?.tryFocus() != true) first.tryFocus()
    }
    return onFocusChanged { inside = it.hasFocus }
        .focusProperties { onEnter = { if (covered) cancelFocusChange() } }
        .focusGroup()
}

/** Asks for the focus; false when it isn't on screen to take it. */
private fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus() }.getOrDefault(false)
