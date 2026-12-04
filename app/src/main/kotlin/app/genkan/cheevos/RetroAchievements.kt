package app.genkan.cheevos

import android.content.Context
import app.genkan.launch.LaunchCommandBuilder
import app.genkan.library.GameEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** A RetroAchievements account as Genkan keeps it: the name and the token a sign-in gave, never the password. */
data class RaAccount(val user: String, val token: String)

/** One achievement, as the native client lists it (Cheevos.achievements) and its unlock event says. */
data class RaAchievement(
    val id: Int,
    val title: String,
    val description: String,
    val points: Int,
    val unlocked: Boolean,
    val unlockTime: Long,
    val progress: String,
    val badge: String,
)

object RetroAchievements {
    /** Where a game's last seen list is kept (files/retroachievements/<rom id>.json), for its details. */
    fun cacheFile(filesDir: File, romId: Long): File = File(File(filesDir, "retroachievements"), "$romId.json")

    /** RetroAchievements' own server. */
    const val SERVER = "https://retroachievements.org"

    /** RetroAchievements' console id (rcheevos' rc_consoles.h) for a platform slug; null for one it has none for here. */
    fun consoleId(platform: String): Int? = when (platform) {
        "genesis", "megadrive" -> 1
        "n64" -> 2
        "snes", "sfam" -> 3
        "gb" -> 4
        "gba" -> 5
        "gbc" -> 6
        "nes", "famicom" -> 7
        "tg16", "pce" -> 8
        "psx" -> 12
        "ngc" -> 16
        "nds" -> 18
        "wii" -> 19
        "ps2" -> 21
        "saturn" -> 39
        "dc" -> 40
        "psp" -> 41
        "3ds" -> 62
        "turbografx-cd", "pcecd" -> 76
        "fds" -> 81
        else -> null
    }

    /**
     * Genkan's user agent for RetroAchievements: its name and numeric version, the system, and
     * rcheevos' (the server needs a numeric version, and treats a client it doesn't recognise as
     * softcore only).
     */
    fun userAgent(version: String, androidRelease: String): String = "Genkan/$version (Android $androidRelease) rcheevos/12.5"

    /**
     * Compressed disc images rcheevos can't read, so never hashes (tried with v12.5.0; CHD has its
     * own reader).
     */
    private val UNREADABLE = setOf("rvz", "wia", "gcz", "ciso", "wbfs", "cso", "zso")

    /** Whether [file] is a disc in a format rcheevos can't read; for a playlist, the first disc it lists. */
    fun unreadable(file: File): Boolean {
        val disc = if (file.extension.equals("m3u", ignoreCase = true)) runCatching { LaunchCommandBuilder.firstListed(file) }.getOrNull() else file
        return disc?.extension?.lowercase() in UNREADABLE
    }

    /**
     * RomM's hash for [rom], to load [game]'s achievements by when its file can't be hashed here;
     * null unless it is such a file, and the very size RomM hashed.
     */
    fun knownHash(game: GameEntity, rom: File): String? =
        game.raHash?.takeIf { HASH.matches(it) && unreadable(rom) && rom.length() > 0 && rom.length() == game.fsSizeBytes }

    private val HASH = Regex("[0-9a-f]{32}")

    /**
     * From this id on, an "achievement" is the server's warning (an emulator it doesn't know, a
     * version of a game it doesn't accept), which rcheevos unlocks like any other.
     */
    private const val WARNING_ID = 101_000_001

    /** The achievements in [json] (a JSON array, or one object), without the server's warnings; none for anything that doesn't read. */
    fun parse(json: String): List<RaAchievement> = runCatching {
        val text = json.trim()
        val items = if (text.startsWith("[")) JSONArray(text).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } else listOf(JSONObject(text))
        items.map {
            RaAchievement(
                id = it.optInt("id"),
                title = it.optString("title"),
                description = it.optString("description"),
                points = it.optInt("points"),
                unlocked = it.optBoolean("unlocked"),
                unlockTime = it.optLong("unlockTime"),
                progress = it.optString("progress"),
                badge = it.optString("badge"),
            )
        }.filter { it.id < WARNING_ID }
    }.getOrDefault(emptyList())

    /** What a sign-in answered: the account, or why not. */
    sealed interface SignIn {
        data class Done(val account: RaAccount) : SignIn
        data class Refused(val reason: String) : SignIn
    }

    /** RetroAchievements' answer to a login request ([body], the JSON dorequest.php gives). */
    fun signInAnswer(body: String): SignIn = runCatching {
        val json = JSONObject(body)
        val token = json.optString("Token")
        val user = json.optString("User")
        if (json.optBoolean("Success") && token.isNotEmpty() && user.isNotEmpty()) SignIn.Done(RaAccount(user, token))
        else SignIn.Refused(json.optString("Error").ifEmpty { "RetroAchievements refused the sign-in" })
    }.getOrElse { SignIn.Refused("RetroAchievements' answer didn't read") }
}

/**
 * The RetroAchievements account (files/retroachievements.json): its name and token only. Written by
 * Settings, read by the built-in player's process at each game's start.
 */
@Singleton
class RaAccounts internal constructor(private val file: File) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.filesDir, FILE))

    private val _account = MutableStateFlow(read())
    /** The signed-in account, or null. */
    val account: StateFlow<RaAccount?> = _account.asStateFlow()

    @Synchronized fun read(): RaAccount? = runCatching {
        val json = JSONObject(file.readText())
        RaAccount(json.getString("user"), json.getString("token")).takeIf { it.user.isNotEmpty() && it.token.isNotEmpty() }
    }.getOrNull()

    @Synchronized fun save(account: RaAccount?) {
        if (account == null) {
            file.delete()
        } else {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(JSONObject().put("user", account.user).put("token", account.token).toString())
            if (!part.renameTo(file)) part.delete()
        }
        _account.value = account
    }

    companion object {
        const val FILE = "retroachievements.json"
    }
}

/** Signs in to RetroAchievements with a name and password, sent once and never kept: the answer's token is. */
class RaSignIn @Inject constructor(private val accounts: RaAccounts) {
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

    suspend fun signIn(user: String, password: String, userAgent: String): RetroAchievements.SignIn = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${RetroAchievements.SERVER}/dorequest.php")
            .header("User-Agent", userAgent)
            .post(FormBody.Builder().add("r", "login2").add("u", user.trim()).add("p", password).build())
            .build()
        val answer = runCatching { http.newCall(request).execute().use { it.body?.string().orEmpty() } }
            .fold({ RetroAchievements.signInAnswer(it) }, { RetroAchievements.SignIn.Refused("RetroAchievements is unreachable: ${it.message}") })
        if (answer is RetroAchievements.SignIn.Done) accounts.save(answer.account)
        answer
    }

    fun signOut() = accounts.save(null)
}
