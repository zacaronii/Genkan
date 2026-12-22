package app.genkan

/**
 * Which folder each of the app's processes keeps its WebView's data in. The launcher (the reader's
 * and the manual's popup) and the built-in player (the popup over the game) both make a WebView,
 * and Android ends the second process to start one in a folder another process has: so the player's
 * has a folder of its own. The launcher keeps the default one.
 */
object WebViewProcess {
    private const val PLAYER = ":core"

    /** Whether [process] is the built-in player's. */
    fun isPlayer(process: String): Boolean = process.endsWith(PLAYER)

    /** What sets [process]'s WebView folder apart, or null for the default folder. */
    fun suffixFor(process: String): String? = process.substringAfter(':', "").ifEmpty { null }
}
