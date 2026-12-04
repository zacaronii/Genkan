package app.genkan.cheevos

import android.util.Log
import com.swordfish.libretrodroid.Cheevos
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * RetroAchievements for one game in the built-in player (its own process): signs in with the kept
 * token, loads the game from the file the core plays, answers the client's server calls, and says
 * what happens ([say]: unlocks, the game's count, a lost connection). Softcore, or hardcore when
 * asked: [rulesApply] says when the player must keep hardcore's rules. Not started for a test play
 * (a device round's), whose unlocks would count on the owner's account.
 */
class AchievementsSession(
    private val account: RaAccount,
    private val consoleId: Int,
    private val userAgent: String,
    private val say: (String) -> Unit,
    /** RetroAchievements' address, or a local proxy's (RAOfflineProxy); null for RetroAchievements itself. */
    private val host: String? = null,
    /** Where the game's list is kept as the session ends, for its details (null: not kept). */
    private val cache: File? = null,
    hardcore: Boolean = false,
    /** RomM's hash for a file that can't be hashed here (RetroAchievements.knownHash), for softcore; else null. */
    private val knownHash: String? = null,
    private val loadByHash: (String) -> Unit = Cheevos::loadGameByHash,
) : Cheevos.Bridge {
    /** Whether hardcore is on for this game. */
    @Volatile var hardcore = hardcore
        private set

    /** The game runs on RomM's hash, not one made from its file: hardcore can't be turned on. */
    @Volatile var softcoreOnly = false
        private set

    // Set once it's known no achievements will run (sign-in refused, game unknown or not loaded).
    @Volatile private var withoutGame = false

    /**
     * Whether hardcore's rules hold: no Continue, no state loads, no fast-forward. From the start
     * while hardcore is on, until it's known no achievements will run for the game.
     */
    val rulesApply: Boolean get() = hardcore && !withoutGame

    private val http = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
    // One request at a time, in order, as rc_client sends them.
    private val calls = Executors.newSingleThreadExecutor()
    private var gamePath: String? = null
    @Volatile var active = false
        private set

    /** Starts the client for the game at [path]; the load follows the sign-in. */
    fun start(path: String): Boolean {
        gamePath = path
        if (!Cheevos.start(this, host, hardcore)) return false
        Cheevos.login(account.user, account.token)
        return true
    }

    /** The game's achievements now, for the pause menu; empty before its load. */
    fun achievements(): List<RaAchievement> = if (active) RetroAchievements.parse(Cheevos.achievements()) else emptyList()

    /**
     * Hardcore on or off while the game plays. On, the caller resets the game (from its start, as
     * hardcore asks) and then calls [gameReset].
     */
    @Synchronized fun setHardcore(on: Boolean) {
        if (on && softcoreOnly) return
        hardcore = on
        Cheevos.setHardcore(on)
    }

    /** The game was reset (hardcore turned on): the client starts its checks again. */
    fun gameReset() = Cheevos.reset()

    fun stop() {
        // The list as it stands, for the game's details: RetroAchievements lists only while it plays.
        val keep = cache
        if (active && keep != null) {
            runCatching {
                keep.parentFile?.mkdirs()
                val part = java.io.File(keep.path + ".part")
                part.writeText(Cheevos.achievements())
                if (!part.renameTo(keep)) part.delete()
            }.onFailure { Log.w(TAG, "The game's list wasn't kept: $it") }
        }
        active = false
        Cheevos.stop()
        calls.shutdownNow()
    }

    override fun serverCall(handle: Long, url: String, postData: String?, contentType: String?) {
        calls.execute {
            val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            if (postData != null) builder.post(postData.toRequestBody((contentType ?: FORM).toMediaType())) else builder.get()
            try {
                http.newCall(builder.build()).execute().use { response ->
                    Cheevos.serverResponse(handle, response.body?.string().orEmpty(), response.code)
                }
            } catch (e: IOException) {
                Log.w(TAG, "RetroAchievements unreachable: $e")
                Cheevos.serverResponse(handle, e.message.orEmpty(), Cheevos.RESPONSE_RETRYABLE_CLIENT_ERROR)
            }
        }
    }

    override fun loggedIn(result: Int, error: String) {
        if (result != 0) {
            withoutGame = true
            Log.w(TAG, "Sign-in refused ($result): $error")
            say("RetroAchievements: sign-in refused ($error). Sign in again in Settings")
            return
        }
        gamePath?.let { Cheevos.loadGame(it, consoleId) }
    }

    override fun gameLoaded(result: Int, error: String, title: String, gameId: Int, achievements: Int, unlocked: Int) {
        Log.i(TAG, "Game load ($result): id $gameId, $unlocked of $achievements earned ${if (error.isNotEmpty()) "($error)" else ""}")
        if (result == Cheevos.RESULT_INVALID_STATE && useKnownHash()) return
        val runs = result == 0 && gameId != 0 && achievements != 0
        if (runs) active = true else withoutGame = true
        loadNotice(result, gameId, achievements, unlocked, hardcore, unreadable = gamePath?.let { RetroAchievements.unreadable(File(it)) } == true)?.let(say)
    }

    /** The file couldn't be hashed: loads the game by RomM's hash, once and in softcore only. False when there's none to use. */
    private fun useKnownHash(): Boolean {
        val hash = synchronized(this) {
            if (hardcore || softcoreOnly) return false
            knownHash?.also { softcoreOnly = true } ?: return false
        }
        Log.i(TAG, "The file can't be hashed here: loading by RomM's hash")
        // Never from here: the native client still holds its lock while it says the load failed.
        runCatching { calls.execute { loadByHash(hash) } }
        return true
    }

    override fun event(type: Int, achievementJson: String) {
        when (type) {
            Cheevos.EVENT_ACHIEVEMENT_TRIGGERED -> when (val unlocked = RetroAchievements.parse(achievementJson).firstOrNull()) {
                null -> Log.i(TAG, "Not an achievement: $achievementJson")
                else -> {
                    Log.i(TAG, "Unlocked ${unlocked.id}: ${unlocked.title}")
                    say(unlockNotice(unlocked))
                }
            }
            Cheevos.EVENT_GAME_COMPLETED -> say("RetroAchievements: every achievement earned")
            Cheevos.EVENT_DISCONNECTED -> say("RetroAchievements unreachable: unlocks wait while the game is open")
            Cheevos.EVENT_RECONNECTED -> say("RetroAchievements: unlocks sent")
        }
    }

    companion object {
        private const val TAG = "Achievements"
        private const val FORM = "application/x-www-form-urlencoded"

        /**
         * What to say of a game's load; null for nothing. Not a failure, so nothing to say unless
         * hardcore's rules lift: a game RetroAchievements doesn't know or has no achievements for,
         * and a file in a format it can't read ([unreadable]), the same at every start. A failure is said
         * plainly; rcheevos' own words for it go to the log.
         */
        fun loadNotice(result: Int, gameId: Int, achievements: Int, unlocked: Int, hardcore: Boolean, unreadable: Boolean): String? {
            val lifted = if (hardcore) ". Hardcore's rules are off for this game" else ""
            return when {
                // Known, but not in this version (untested, incompatible or to be patched).
                result == 0 && gameId >= UNACCEPTED_ID && achievements == 0 ->
                    if (hardcore) "RetroAchievements doesn't accept this version of the game$lifted" else null
                result == Cheevos.RESULT_UNKNOWN_GAME || (result == 0 && (gameId == 0 || achievements == 0)) ->
                    if (hardcore) "RetroAchievements has no achievements for this game$lifted" else null
                result == 0 -> "RetroAchievements${if (hardcore) " (hardcore)" else ""}: $unlocked of $achievements earned"
                result == Cheevos.RESULT_INVALID_STATE && !hardcore && unreadable -> null
                // With a game's file given, what rcheevos says when it can't make the file's hash.
                result == Cheevos.RESULT_INVALID_STATE -> "RetroAchievements can't identify this game's file$lifted"
                else -> "RetroAchievements couldn't load this game's achievements$lifted"
            }
        }

        /** RetroAchievements adds this much or more to the id of a game whose version it doesn't accept. */
        private const val UNACCEPTED_ID = 1_000_000_000

        /** The notice of an unlock. */
        fun unlockNotice(achievement: RaAchievement): String =
            "Achievement unlocked: ${achievement.title} · ${achievement.points} point${if (achievement.points == 1) "" else "s"}"
    }
}
