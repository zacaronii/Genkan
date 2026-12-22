package app.genkan.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The dictionary popup over the game, in the player's own window where the reader has no screen of
 * its own ([ReaderPlace]): the same page as the reader's popup (assets/popup), its entries and
 * actions asked of the launcher through [host]. Covers the player, but takes only touches on the
 * popup itself: one anywhere else closes it and goes on to what's under it (a tap on another word
 * looks that up at once). Never takes focus, so the pad stays with the game.
 *
 * [onTouched]: the popup was first touched (the player holds the game while it's read);
 * [onClosed]: it went, by any way.
 */
@SuppressLint("ViewConstructor")
class PlayerPopupView(
    context: Context,
    private val scope: CoroutineScope,
    private val host: () -> ICoreHost?,
    private val onTouched: () -> Unit,
    private val onClosed: () -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val card = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            setColor(Color.argb(235, 24, 24, 28))
            cornerRadius = 10 * density
        }
        clipToOutline = true
        val pad = (4 * density).toInt()
        setPadding(pad, pad, pad, pad)
    }
    private var page: WebView? = null
    private var loaded = false
    private var pending: String? = null
    private var touched = false
    /** Counts the words shown: an answer to a press on one is not for the next, on the same page. */
    @Volatile private var showings = 0

    /** The line the popup came from, while it shows. */
    var lineText: String? = null
        private set

    val open: Boolean get() = lineText != null

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        visibility = GONE
        addView(card, LayoutParams(0, 0))
    }

    /**
     * Shows [script] (the page's own call) for a word in [lineText], whose box on the game is
     * [top] to [bottom] and [left] to [right] (fractions of the player): below it when there's room, else above.
     */
    fun show(script: String, lineText: String, left: Float, top: Float, right: Float, bottom: Float) {
        this.lineText = lineText
        showings++
        place(left, top, right, bottom)
        visibility = VISIBLE
        val view = page ?: makePage().also { page = it }
        pending = script
        if (loaded) view.evaluateJavascript(script, null)
    }

    /** Closes the popup, if it shows. */
    fun close() {
        if (!open) return
        lineText = null
        touched = false
        pending = null
        visibility = GONE
        // The page stays loaded for the next word; only what it showed is dropped.
        page?.evaluateJavascript("document.body && (document.body.scrollTop = 0)", null)
        onClosed()
    }

    /** A Back: closes the popup and takes it, when it shows. */
    fun back(): Boolean = open.also { close() }

    /** Makes the page ahead of the first word, so that lookup doesn't wait for WebView to start. */
    fun warm() {
        if (page == null) page = makePage()
    }

    /** Lets the page go while memory is short, unless it shows; the next word makes it again. True when one went. */
    fun dropIfIdle(): Boolean {
        if (open || page == null) return false
        destroy()
        return true
    }

    /** Ends the page with the player. */
    fun destroy() {
        page?.let { card.removeView(it); it.destroy() }
        page = null
        loaded = false
    }

    /**
     * Android ended the page's own process (memory ran short), or it crashed: without an answer the
     * game would go with it. The page is let go and the popup closes; the next word makes a new one.
     */
    private fun pageGone(view: WebView, crashed: Boolean) {
        Log.w(TAG, "The popup's page is gone (${if (crashed) "crashed" else "ended by Android"})")
        if (view !== page) return
        destroy()
        close()
    }

    private fun place(left: Float, top: Float, right: Float, bottom: Float) {
        val w = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val placed = PopupPlace.of(left, top, right, bottom, w.toFloat(), h.toFloat(), margin = 8 * density)
        card.layoutParams = LayoutParams(placed.width.toInt(), placed.height.toInt()).apply {
            leftMargin = placed.left.toInt()
            topMargin = placed.top.toInt()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun makePage(): WebView {
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/popup/media/", MediaHandler(host))
            .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        return WebView(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isFocusable = false
            isFocusableInTouchMode = false
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            addJavascriptInterface(Bridge(this), "GenkanPopup")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                override fun onPageFinished(view: WebView, url: String) {
                    loaded = true
                    pending?.let { view.evaluateJavascript(it, null) }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    pageGone(view, detail.didCrash())
                    return true
                }
            }
            loadUrl("https://${WebViewAssetLoader.DEFAULT_DOMAIN}/popup/popup.html")
            card.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!open) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val inside = event.x >= card.left && event.x < card.right && event.y >= card.top && event.y < card.bottom
            if (!inside) {
                // Closed, and the touch goes on to the game or the word under it.
                close()
                return false
            }
            if (!touched) {
                touched = true
                onTouched()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /** What the page asks, in order; a card, which takes seconds, apart, so the rest doesn't wait for it. */
    private val asking = Dispatchers.IO.limitedParallelism(1)
    private val mining = Dispatchers.IO.limitedParallelism(1)

    /** The page's calls, on a WebView thread that must not wait: asked of the launcher apart, shown on the UI thread. */
    private inner class Bridge(private val view: WebView) {
        /** The entries the page shows (PopupShown), as it said itself: in order with its presses. */
        @Volatile private var entries = -1L

        /** The page shows [entries] from here (PopupShown.script). */
        @JavascriptInterface
        fun showing(entries: String) {
            this.entries = entries.toLong()
        }

        private fun ask(kind: String, index: Int, arg: String) {
            val asked = entries
            val showing = showings
            scope.launch(if (kind == "mine") mining else asking) {
                val script = runCatching { host()?.popupAction(kind, index, arg, asked)?.let(Piped::text) }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main) { if (open && view === page && showing == showings) view.evaluateJavascript(script, null) }
            }
        }

        @JavascriptInterface
        fun lookUpKanji(character: String) = ask("kanji", 0, character)

        @JavascriptInterface
        fun lookUp(text: String) = ask("word", 0, text)

        @JavascriptInterface
        fun mine(index: Int, furiganaPlain: String) = ask("mine", index, furiganaPlain)

        @JavascriptInterface
        fun setMark(index: Int, status: String) = ask("mark", index, status)
    }

    /** `/popup/media/<dictionary>/<path>`, from the launcher, on a WebView background thread. */
    private class MediaHandler(private val host: () -> ICoreHost?) : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            val picture = runCatching { host()?.popupMedia(path) }.getOrNull() ?: return null
            return WebResourceResponse(mimeOf(path), null, Piped.stream(picture))
        }

        private fun mimeOf(file: String) = when (file.substringAfterLast('.').lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "avif" -> "image/avif"
            else -> "application/octet-stream"
        }
    }

    private companion object {
        const val TAG = "PlayerPopup"
    }
}

/** Where the popup sits for a line whose box is [lineLeft]..[lineBottom] (fractions of the player): pure, for tests. */
data class PopupPlace(val left: Float, val top: Float, val width: Float, val height: Float) {
    companion object {
        /** The popup's share of the player's width and height. */
        const val WIDTH_SHARE = 0.6f
        const val HEIGHT_SHARE = 0.45f

        /**
         * Below the line when the popup fits there, else above it, else against the bottom edge;
         * across, centred on the line and kept inside the player, [margin] from its edges.
         */
        fun of(lineLeft: Float, lineTop: Float, lineRight: Float, lineBottom: Float, width: Float, height: Float, margin: Float): PopupPlace {
            val w = width * WIDTH_SHARE
            val h = height * HEIGHT_SHARE
            val top0 = lineTop * height
            val bottom0 = lineBottom * height
            val top = when {
                bottom0 + margin + h <= height - margin -> bottom0 + margin
                top0 - margin - h >= margin -> top0 - margin - h
                else -> height - margin - h
            }
            val centre = (lineLeft + lineRight) / 2 * width
            val left = (centre - w / 2).coerceIn(margin, width - margin - w)
            return PopupPlace(left, top, w, h)
        }
    }
}

/** The popup's page made ahead of the first word (PlayerPopupView.warm), and let go when memory is short. */
object PopupWarm {
    /** How long after the game's first frame: past its start's own work (a resume offer, achievements). */
    const val AFTER_FIRST_FRAME_MS = 3_000L

    /** Whether the page is worth making: there is a popup, and words go to it (the reader is over the game, or a split DS covers it). */
    fun wanted(hasPopup: Boolean, readerHere: Boolean, splitScreens: Boolean): Boolean = hasPopup && (readerHere || splitScreens)

    /** Whether [level] (onTrimMemory's) lets the idle page go: memory running low, or the game off the screen. */
    fun drops(level: Int): Boolean = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
}
