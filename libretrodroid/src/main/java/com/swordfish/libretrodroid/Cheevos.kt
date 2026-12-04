package com.swordfish.libretrodroid

/**
 * Genkan: RetroAchievements in the built-in player, through rcheevos' rc_client (cheevos.cpp).
 * The frontend answers its server calls ([Bridge.serverCall], then [serverResponse]) and hears
 * of the login, the game's load and each event. Softcore, or hardcore when asked: its rules (no
 * state loads, no fast-forward) are the frontend's to keep.
 */
object Cheevos {
    /** What the native client asks of the frontend. Calls may come on any thread. */
    interface Bridge {
        /** An HTTP request to make: POST [postData] (of [contentType]) when set, else GET; answer with [serverResponse]. */
        fun serverCall(handle: Long, url: String, postData: String?, contentType: String?)
        fun loggedIn(result: Int, error: String)
        /** The game's load: [result] 0, or why not ([RESULT_UNKNOWN_GAME] for one RetroAchievements doesn't know). */
        fun gameLoaded(result: Int, error: String, title: String, gameId: Int, achievements: Int, unlocked: Int)
        /** An rc_client event ([type], RC_CLIENT_EVENT_*), with its achievement as JSON when it has one. */
        fun event(type: Int, achievementJson: String)
    }

    /** rc_client's events Genkan acts on. */
    const val EVENT_ACHIEVEMENT_TRIGGERED = 1
    /** Hardcore was turned on with a game loaded: the game must be reset, then [reset] called. */
    const val EVENT_RESET = 14
    const val EVENT_GAME_COMPLETED = 15
    const val EVENT_SERVER_ERROR = 16
    const val EVENT_DISCONNECTED = 17
    const val EVENT_RECONNECTED = 18

    /** A load's result for a game RetroAchievements doesn't know (RC_NO_GAME_LOADED). */
    const val RESULT_UNKNOWN_GAME = -29
    /** A load's result when the game's file couldn't be hashed (RC_INVALID_STATE). */
    const val RESULT_INVALID_STATE = -25

    /** A server call that failed without an HTTP answer; retryable or not. */
    const val RESPONSE_CLIENT_ERROR = -1
    const val RESPONSE_RETRYABLE_CLIENT_ERROR = -2

    /** Starts the client; [host] null for RetroAchievements itself, else e.g. a local proxy's "http://127.0.0.1:8080". */
    fun start(bridge: Bridge, host: String?, hardcore: Boolean = false): Boolean = nativeStart(bridge, host, hardcore)
    /** Hardcore on or off; on, with a game loaded, the client waits for the game's reset ([reset]). */
    fun setHardcore(on: Boolean) = nativeSetHardcore(on)
    /** After the game was reset. */
    fun reset() = nativeReset()
    fun login(user: String, token: String) = nativeLogin(user, token)
    fun loadGame(path: String, consoleId: Int) = nativeLoadGame(path, consoleId)
    /** Loads the game [hash] names, after [loadGame] couldn't hash its file. Never from a [Bridge] call. */
    fun loadGameByHash(hash: String) = nativeLoadGameByHash(hash)
    fun serverResponse(handle: Long, body: String, status: Int) = nativeServerResponse(handle, body, status)
    /** The game's achievements as a JSON array, for the pause menu. */
    fun achievements(): String = nativeAchievements()
    fun stop() = nativeStop()
    /** The hash RetroAchievements knows the game at [path] by, for [consoleId]; empty when it can't be made. */
    fun hash(path: String, consoleId: Int): String = nativeHash(path, consoleId)

    @JvmStatic private external fun nativeStart(bridge: Bridge, host: String?, hardcore: Boolean): Boolean
    @JvmStatic private external fun nativeSetHardcore(on: Boolean)
    @JvmStatic private external fun nativeReset()
    @JvmStatic private external fun nativeLogin(user: String, token: String)
    @JvmStatic private external fun nativeLoadGame(path: String, consoleId: Int)
    @JvmStatic private external fun nativeLoadGameByHash(hash: String)
    @JvmStatic private external fun nativeServerResponse(handle: Long, body: String, status: Int)
    @JvmStatic private external fun nativeAchievements(): String
    @JvmStatic private external fun nativeStop()
    @JvmStatic private external fun nativeHash(path: String, consoleId: Int): String
}
