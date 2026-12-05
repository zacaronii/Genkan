package app.genkan.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme

/** How far a screen goes on below its content: the gesture handle's strip. None outside [EdgeFrame]. */
private val LocalBelow = compositionLocalOf { 0.dp }

/**
 * A screen drawn to its edges: everything to read or press stays clear of the system's bars
 * and any camera cutout ([insets]), and only backgrounds ([backgroundToEdge], [toEdge]) go on behind the gesture handle.
 * The status bar, where there is one, keeps a black strip of its own, as before.
 */
@Composable
fun EdgeFrame(insets: WindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout), content: @Composable () -> Unit) {
    val padding = insets.asPaddingValues()
    val below: Dp = padding.calculateBottomPadding()
    val above: Dp = padding.calculateTopPadding()
    Box(
        Modifier
            .fillMaxSize()
            .drawBackground(MaterialTheme.colorScheme.background, 0.dp)
            .drawBehind { if (above > 0.dp) drawRect(Color.Black, size = size.copy(height = above.toPx())) }
            .windowInsetsPadding(insets),
    ) {
        CompositionLocalProvider(LocalBelow provides below, content)
    }
}

/** A full-screen background: in an [EdgeFrame] it goes on behind the gesture handle. */
@Composable
fun Modifier.backgroundToEdge(color: Color): Modifier = drawBackground(color, LocalBelow.current)

private fun Modifier.drawBackground(color: Color, below: Dp) =
    drawBehind { drawRect(color, size = size.copy(height = size.height + below.toPx())) }

/** Full-screen art, as tall as the screen with the gesture handle's strip, taking only its content's space. */
@Composable
fun Modifier.toEdge(): Modifier {
    val below = LocalBelow.current
    return layout { measurable, constraints ->
        val height = constraints.maxHeight + below.roundToPx()
        val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
    }
}
