package app.genkan.cheevos

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Achievements' badges (small PNGs, rcheevos gives each one's address), kept the first time they're
 * seen (files/retroachievements/badges), for the pause menu and the game's details: fetched once,
 * read from the file after. Only from RetroAchievements' own hosts, or a local proxy's.
 */
class RaBadges(private val dir: File, private val http: OkHttpClient = DEFAULT_HTTP) {
    /** Where [url]'s badge is kept; null for an address it won't fetch. */
    fun file(url: String): File? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!allowedHost(parsed.host)) return null
        val name = parsed.pathSegments.lastOrNull()?.takeIf { NAME.matches(it) } ?: return null
        return File(dir, name)
    }

    /** The kept badge for [url], or null when it isn't kept yet. */
    fun cached(url: String): File? = file(url)?.takeIf { it.isFile && it.length() > 0 }

    /** [url]'s badge, fetched and kept when it isn't yet (written whole); null when it can't be had. */
    fun fetch(url: String): File? {
        cached(url)?.let { return it }
        val target = file(url) ?: return null
        return runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val body = response.body?.bytes()
                if (!response.isSuccessful || body == null || body.isEmpty() || body.size > MAX_BYTES || !isImage(body)) return null
                dir.mkdirs()
                val part = File(dir, target.name + ".part")
                part.writeBytes(body)
                if (!part.renameTo(target)) part.delete()
                target.takeIf { it.isFile }
            }
        }.onFailure { Log.w(TAG, "Badge not fetched: $it") }.getOrNull()
    }

    companion object {
        private const val TAG = "Achievements"
        private const val MAX_BYTES = 512 * 1024
        private val NAME = Regex("[A-Za-z0-9_-]{1,64}\\.png")
        private val DEFAULT_HTTP = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()

        fun dir(filesDir: File) = File(File(filesDir, "retroachievements"), "badges")

        /** RetroAchievements' hosts, or a local proxy (RAOfflineProxy) on this device. */
        fun allowedHost(host: String): Boolean =
            host == "retroachievements.org" || host.endsWith(".retroachievements.org") || host == "127.0.0.1" || host == "localhost"

        /** A PNG, JPEG or GIF by its first bytes: a proxy's error page isn't kept as a badge. */
        fun isImage(bytes: ByteArray): Boolean {
            fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.take(b.size).all { bytes[it] == b[it].toByte() }
            return starts(0x89, 0x50, 0x4E, 0x47) || starts(0xFF, 0xD8, 0xFF) || starts(0x47, 0x49, 0x46)
        }
    }
}
