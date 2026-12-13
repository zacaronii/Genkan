package app.genkan

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The server addresses typed in Settings. */
object ServerAddress {
    /**
     * Whether a request can be made to [url] at all: OkHttp throws on one it can't read (a space,
     * a port past 65535, an IPv6 address without its brackets), which no retry loop should meet.
     */
    fun isUsable(url: String): Boolean = url.replaceFirst(WEB_SOCKET, "http$1:").toHttpUrlOrNull() != null

    /** Why [typed] wasn't saved, for the settings pages. */
    fun refusal(typed: String): String =
        "Not saved: \"${typed.trim()}\" isn't an address Genkan can use. Give a host or an IP address, with a port after a colon if it needs one."

    /** OkHttp takes a WebSocket address as its http one. */
    private val WEB_SOCKET = Regex("^ws(s?):", RegexOption.IGNORE_CASE)
}
