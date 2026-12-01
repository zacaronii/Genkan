package app.genkan.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * How dark a title logo is, so one that would vanish into the dark home screen (an all-black
 * logo) gets a soft light halo. Pure, so the rule is tested without a screen.
 */
object LogoTone {
    /** Below this mean brightness (0 to 1) a logo counts as dark. */
    const val DARK = 0.2f

    /**
     * The mean brightness (0 to 1) of [pixels]' visible parts (ARGB), weighted by their opacity;
     * null when there is almost nothing visible to judge.
     */
    fun brightness(pixels: IntArray): Float? {
        var weight = 0.0
        var sum = 0.0
        for (p in pixels) {
            val a = (p ushr 24 and 0xFF) / 255.0
            if (a < 0.1) continue
            val luma = (0.299 * (p shr 16 and 0xFF) + 0.587 * (p shr 8 and 0xFF) + 0.114 * (p and 0xFF)) / 255.0
            weight += a
            sum += a * luma
        }
        return if (weight < 1.0) null else (sum / weight).toFloat()
    }

    /** Whether [pixels] read as a dark logo (an unreadable one counts as not dark: it is left alone). */
    fun isDark(pixels: IntArray): Boolean = (brightness(pixels) ?: 1f) < DARK
}

/** Each logo's tone, measured once (by its model) and kept while Genkan runs. */
private val logoTones = LruCache<String, Boolean>(256)

/** [bitmap]'s tone from a small software copy of it (a hardware bitmap can't be read directly). */
private fun measureTone(bitmap: Bitmap): Boolean {
    val soft = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
    val width = 48
    val height = (soft.height * width / soft.width.coerceAtLeast(1)).coerceIn(1, 48)
    val small = Bitmap.createScaledBitmap(soft, width, height, true)
    val pixels = IntArray(width * height)
    small.getPixels(pixels, 0, width, 0, 0, width, height)
    return LogoTone.isDark(pixels)
}

/**
 * A game's title logo, drawn as it is; a dark one ([LogoTone]) gets a soft light halo traced
 * from its own outline, so it reads on the dark home screen without a box around it. The tone
 * is measured once per logo, when it has loaded. [onError] runs when the logo can't be loaded.
 */
@Composable
fun TitleLogo(
    model: Any,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    onError: () -> Unit = {},
) {
    val painter = rememberAsyncImagePainter(model)
    val state by painter.state.collectAsState()
    val key = model.toString()
    var dark by remember(key) { mutableStateOf(logoTones.get(key)) }
    val loaded = (state as? AsyncImagePainter.State.Success)?.result?.image
    if (state is AsyncImagePainter.State.Error) LaunchedEffect(key) { onError() }
    val preview = LocalInspectionMode.current
    // Previews and screenshots: measured at once, so the picture is complete.
    val previewDark = if (preview && loaded != null && dark == null) {
        remember(key, loaded) { runCatching { measureTone(loaded.toBitmap()) }.getOrDefault(false) }
    } else {
        null
    }
    if (!preview && loaded != null && dark == null) {
        LaunchedEffect(key) {
            dark = withContext(Dispatchers.Default) { runCatching { measureTone(loaded.toBitmap()) }.getOrDefault(false) }
                .also { logoTones.put(key, it) }
        }
    }
    val halo = if ((dark ?: previewDark) == true && loaded != null) HALO else null
    Image(
        painter = painter,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        alignment = alignment,
        modifier = modifier.drawBehind {
            if (halo == null) return@drawBehind
            val src = painter.intrinsicSize
            if (src == Size.Unspecified || src.width <= 0f || src.height <= 0f) return@drawBehind
            // Where the Image puts the logo: fitted and aligned as below.
            val scale = minOf(size.width / src.width, size.height / src.height)
            val drawn = Size(src.width * scale, src.height * scale)
            val at = alignment.align(
                IntSize(drawn.width.roundToInt(), drawn.height.roundToInt()),
                IntSize(size.width.roundToInt(), size.height.roundToInt()),
                layoutDirection,
            )
            // The outline in white, copied round in two rings, faint each: a soft light edge.
            for ((radius, alpha) in halo) {
                val r = radius.toPx()
                for (i in 0 until HALO_STEPS) {
                    val angle = 2 * Math.PI * i / HALO_STEPS
                    translate(at.x + r * cos(angle).toFloat(), at.y + r * sin(angle).toFloat()) {
                        with(painter) { draw(drawn, alpha = alpha, colorFilter = ColorFilter.tint(Color.White)) }
                    }
                }
            }
        },
    )
}

/** The halo's rings: how far out, and how strong each copy of the outline is. */
private val HALO = listOf(1.5.dp to 0.16f, 3.dp to 0.08f, 5.dp to 0.035f)

/** Copies of the outline per ring. */
private const val HALO_STEPS = 12
