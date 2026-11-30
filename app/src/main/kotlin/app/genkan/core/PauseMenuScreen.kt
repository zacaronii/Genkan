package app.genkan.core

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The pause menu's rows ([PauseMenu]), one highlighted; a touch picks a row as the pad does. */
class PauseMenuView(context: Context) : ScrollView(context) {
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(20), dp(24), dp(20))
    }

    init {
        setBackgroundColor(0xF0101010.toInt())
        isFillViewport = true
        addView(list, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** Shows [rows] under [title], [index] highlighted; [picture] is a slot's picture, [onPick] a touched row's index. */
    fun show(
        title: String,
        rows: List<PauseMenu.Row>,
        index: Int,
        picture: (Int) -> Bitmap?,
        badge: (String) -> Bitmap? = { null },
        onPick: (Int) -> Unit,
    ) {
        list.removeAllViews()
        list.addView(TextView(context).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        })
        rows.forEachIndexed { i, row ->
            val picked = i == index
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setBackgroundColor(if (picked) Color.WHITE else Color.TRANSPARENT)
                if (row.enabled) setOnClickListener { onPick(i) }
            }
            row.slot?.let(picture)?.let { bitmap ->
                line.addView(ImageView(context).apply {
                    setImageBitmap(bitmap)
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, LinearLayout.LayoutParams(dp(128), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(14) })
            }
            row.badge?.let(badge)?.let { bitmap ->
                line.addView(ImageView(context).apply {
                    setImageBitmap(bitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) })
            }
            val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val color = when {
                !row.enabled -> 0xFF777777.toInt()
                picked -> Color.BLACK
                else -> Color.WHITE
            }
            words.addView(TextView(context).apply {
                text = row.label
                textSize = 20f
                setTextColor(color)
            })
            row.detail?.let {
                words.addView(TextView(context).apply {
                    text = it
                    textSize = 14f
                    setTextColor(color)
                    alpha = 0.8f
                })
            }
            line.addView(words)
            list.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            if (picked) post { line.requestRectangleOnScreen(android.graphics.Rect(0, 0, line.width, line.height)) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/**
 * The pause menu on the bottom display, over the reader (and a DS's lower screen). It never takes
 * focus: the pad stays with the game's window, which hands its keys to the menu while it's up.
 */
class PauseMenuScreen(context: Context, display: Display) : Presentation(context, display) {
    val view = PauseMenuView(getContext())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(view)
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setCancelable(false)
    }

    companion object {
        /** A menu view's own size when it shows over the game, on a device with one screen. */
        fun overlayParams(): android.widget.FrameLayout.LayoutParams =
            android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
    }
}
