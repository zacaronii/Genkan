package app.genkan.cheevos

import android.util.Log
import com.swordfish.libretrodroid.Cheevos
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
    private val cache: java.io.File? = null,
    hardcore: Boolean = false,
) : Cheevos.Bridge {
    /** Whether hardcore is on for this game. */
    @Volatile var hardcore = hardcore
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
    fun setHardcore(on: Boolean) {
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
        val lifted = if (hardcore) ". Hardcore's rules are off for this game" else ""
        when {
            result != 0 -> {
                withoutGame = true
                say("RetroAchievements: couldn't load the game ($error)$lifted")
            }
            // A game RetroAchievements doesn't know: nothing to say, unless rules are lifted.
            gameId == 0 || achievements == 0 -> {
                withoutGame = true
                if (hardcore) say("RetroAchievements has no achievements for this game$lifted")
            }
            else -> {
                active = true
                say("RetroAchievements${if (hardcore) " (hardcore)" else ""}: $unlocked of $achievements earned")
            }
        }
    }

    override fun event(type: Int, achievementJson: String) {
        when (type) {
            Cheevos.EVENT_ACHIEVEMENT_TRIGGERED -> RetroAchievements.parse(achievementJson).firstOrNull()?.let {
                Log.i(TAG, "Unlocked ${it.id}: ${it.title}")
                say(unlockNotice(it))
            }
            Cheevos.EVENT_GAME_COMPLETED -> say("RetroAchievements: every achievement earned")
            Cheevos.EVENT_DISCONNECTED -> say("RetroAchievements unreachable: unlocks wait while the game is open")
            Cheevos.EVENT_RECONNECTED -> say("RetroAchievements: unlocks sent")
        }
    }

    companion object {
        private const val TAG = "Achievements"
        private const val FORM = "application/x-www-form-urlencoded"

        /** The notice of an unlock. */
        fun unlockNotice(achievement: RaAchievement): String =
            "Achievement unlocked: ${achievement.title} · ${achievement.points} point${if (achievement.points == 1) "" else "s"}"
    }
}
