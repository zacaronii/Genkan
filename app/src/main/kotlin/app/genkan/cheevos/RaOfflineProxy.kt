package app.genkan.cheevos

import android.content.Context
import android.net.Uri
import android.os.Bundle
import org.json.JSONObject
import java.io.File

/**
 * RAOfflineProxy (a separate app, GPL-3.0, github.com/misantronic/RAOfflineProxy): a local proxy
 * between emulators and RetroAchievements that caches game data and queues unlocks made offline,
 * sending them when the device is back online. Softcore only. Genkan only talks to it: it asks its
 * status (its documented content provider, no permission needed) and points rcheevos at its address.
 */
object RaOfflineProxy {
    /** Its documented status provider. */
    const val AUTHORITY = "com.raofflineproxy.config"

    /** Where to get it: its official releases. Genkan never installs it. */
    const val RELEASES = "https://github.com/misantronic/RAOfflineProxy/releases"

    /** What the proxy says of itself. */
    data class Status(val running: Boolean, val online: Boolean, val host: String?, val pending: Int)

    /**
     * Its status, or null when it isn't installed (or doesn't answer). The status comes back as
     * JSON in the call's result: read from whichever value of the bundle holds it.
     */
    fun status(context: Context): Status? = runCatching {
        val result = context.contentResolver.call(Uri.parse("content://$AUTHORITY"), "status", null, null) ?: return null
        parse(jsonOf(result) ?: return null)
    }.getOrNull()

    private fun jsonOf(bundle: Bundle): String? =
        bundle.keySet().asSequence().mapNotNull { key -> runCatching { bundle.getString(key) }.getOrNull() }
            .firstOrNull { it.trim().startsWith("{") }

    /** The proxy's status JSON ("running", "online", "host", "pendingAwards": {"count"}). */
    fun parse(json: String): Status? = runCatching {
        val o = JSONObject(json)
        Status(
            running = o.optBoolean("running"),
            online = o.optBoolean("online"),
            host = o.optString("host").takeIf { it.isNotBlank() },
            pending = o.optJSONObject("pendingAwards")?.optInt("count") ?: 0,
        )
    }.getOrNull()

    /** The address rcheevos is pointed at for [status]: its host over HTTP; null when it can't be used. */
    fun serverFor(status: Status?): String? =
        status?.takeIf { it.running }?.host?.let { if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it" }
}

/**
 * Genkan's RetroAchievements choices (files/retroachievements-settings.json): where it's reached,
 * directly or through RAOfflineProxy, and hardcore (off unless turned on). Written whole; a key it
 * doesn't know is kept.
 */
class RaSettings(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, FILE))

    fun viaProxy(): Boolean = read().optBoolean(VIA_PROXY)

    fun setViaProxy(on: Boolean) = write(read().put(VIA_PROXY, on))

    fun hardcore(): Boolean = read().optBoolean(HARDCORE)

    fun setHardcore(on: Boolean) = write(read().put(HARDCORE, on))

    @Synchronized private fun read(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    @Synchronized private fun write(json: JSONObject) {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(json.toString())
        if (!part.renameTo(file)) part.delete()
    }

    companion object {
        const val FILE = "retroachievements-settings.json"
        private const val VIA_PROXY = "viaProxy"
        private const val HARDCORE = "hardcore"
    }
}
