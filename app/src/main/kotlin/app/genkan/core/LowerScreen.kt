package app.genkan.core

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Choreographer
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.swordfish.libretrodroid.GenkanTap
import com.swordfish.libretrodroid.TouchFinger
import java.nio.ByteBuffer

/**
 * A DS's lower (touch) screen on the bottom display, over the reader. Hidden, it shows the reader
 * (or the manual) beneath; shown again, it takes touches for the game. The stick click steps it
 * ([BottomCycle]). The frames come from the core's stacked
 * frame, whose bottom half this draws at each vsync.
 */
class LowerScreen(
    context: Context,
    display: Display,
    /** The lower screen is the frame's upper half (a 3DS's, swapped: CoreDef.lowerOnTop). */
    onTop: Boolean = false,
    /** The share of its width on each side that is bars, left out (CoreDef.lowerCrop). */
    crop: Float = 0f,
) : Presentation(context, display) {

    private val screen = ScreenView(context, onTop, crop)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(screen)
        // The game keeps the keys: the top display's window must stay focused.
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setCancelable(false)
    }

    override fun onStart() {
        super.onStart()
        screen.running = true
    }

    override fun onStop() {
        screen.running = false
        GenkanTap.touchLowerScreen(-1f, -1f)
        super.onStop()
    }

    private class ScreenView(context: Context, private val onTop: Boolean, private val crop: Float) : View(context), Choreographer.FrameCallback {
        private var bitmap: Bitmap? = null
        private var pixels: ByteBuffer? = null
        private val finger = TouchFinger()
        private val target = Rect()
        private val source = Rect()
        private val paint = Paint().apply { isFilterBitmap = false }

        var running = false
            set(value) {
                field = value
                Choreographer.getInstance().removeFrameCallback(this)
                if (value) Choreographer.getInstance().postFrameCallback(this)
            }

        init {
            setBackgroundColor(Color.BLACK)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            Choreographer.getInstance().postFrameCallback(this)
            val (width, height) = GenkanTap.frameSize() ?: return
            val half = height / 2
            val bmp = bitmap?.takeIf { it.width == width && it.height == half }
                ?: Bitmap.createBitmap(width, half, Bitmap.Config.ARGB_8888).also {
                    bitmap = it
                    pixels = ByteBuffer.allocateDirect(width * half * 4)
                }
            val buffer = pixels ?: return
            buffer.rewind()
            if (!GenkanTap.copyFrame(buffer, if (onTop) 0 else half, half)) return
            buffer.rewind()
            bmp.copyPixelsFromBuffer(buffer)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val bmp = bitmap ?: return
            // The screen without its bars, as large as fits, its shape kept, centred.
            val bars = (bmp.width * crop).toInt()
            source.set(bars, 0, bmp.width - bars, bmp.height)
            val scale = minOf(width.toFloat() / source.width(), height.toFloat() / source.height())
            val w = (source.width() * scale).toInt()
            val h = (source.height() * scale).toInt()
            target.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
            canvas.drawBitmap(bmp, source, target, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            // One finger is the stylus until it lifts, as on the player's own view.
            when (val touch = finger.next(event)) {
                is TouchFinger.Touch.At -> {
                    if (target.isEmpty) return true
                    // Across the frame's width, the bars included: the core's pointer spans it all.
                    val x = LowerTouch.frameX((touch.x - target.left) / target.width(), crop)
                    val y = ((touch.y - target.top) / target.height()).coerceIn(0f, 1f)
                    GenkanTap.touchLowerScreen(x, y)
                }
                TouchFinger.Touch.Lifted -> GenkanTap.touchLowerScreen(-1f, -1f)
                null -> Unit
            }
            return true
        }
    }

    companion object {
        /** The other screen, when the device has one Presentations may use. */
        fun displayFor(context: Context): Display? =
            context.getSystemService(DisplayManager::class.java)
                .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                .firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
    }
}

/** Where a touch on the lower screen falls in the core's frame. */
object LowerTouch {
    /** A touch [x] across the shown screen (0 to 1) as a share of the frame's width, with [crop] left out each side. */
    fun frameX(x: Float, crop: Float): Float = crop + x.coerceIn(0f, 1f) * (1f - 2f * crop)
}

/** A DS's two screens drawn whole on one display, upper over lower (CoreDef.onOneScreen). */
object OneScreen {
    /** Whether [y] (a fraction of the view's height) is on the upper screen of the picture in [bounds] (left, top, right, bottom). */
    fun onUpper(y: Float, bounds: FloatArray): Boolean = y < (bounds[1] + bounds[3]) / 2f
}

/** A DS's stacked frame split over two displays: the upper screen here, the lower on the other one. */
object SplitPicture {
    /**
     * The bounds (left, top, right, bottom, fractions of the view) the whole stacked frame would
     * have, from [shown], those of the upper screen drawn here: the lower one below it, or above it
     * where the core draws it first ([lowerOnTop]).
     */
    fun whole(shown: FloatArray, lowerOnTop: Boolean): FloatArray {
        val height = shown[3] - shown[1]
        return if (lowerOnTop) floatArrayOf(shown[0], shown[1] - height, shown[2], shown[3])
        else floatArrayOf(shown[0], shown[1], shown[2], shown[3] + height)
    }

    /** The upper screen's part of the [whole] stacked frame's bounds: its first half, or its second where the lower one is drawn first ([lowerOnTop]). */
    fun upper(whole: FloatArray, lowerOnTop: Boolean): FloatArray {
        val middle = (whole[1] + whole[3]) / 2f
        return if (lowerOnTop) floatArrayOf(whole[0], middle, whole[2], whole[3])
        else floatArrayOf(whole[0], whole[1], whole[2], middle)
    }
}
