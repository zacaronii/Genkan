package app.genkan.core

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Each game's own graphics (files/tuning/graphics.json, by RomM rom id): one of its core's
 * renderers ([CoreDef.renderers]), chosen on the game's details. It wins over the renderer a step
 * names (learned or the catalog's) and its core's default; none is Automatic. Vulkan chosen still
 * gives way to the core's fallback where Vulkan can't run (RendererAxis.fallbackId), and a real
 * failure is kept (files/tuning/vulkan-failures.json), so the game starts on the fallback next time
 * until its Graphics is chosen again.
 */
@Singleton
class GameGraphics internal constructor(private val dir: File) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "tuning"))

    /** Counts this process's changes, for screens showing a choice to read it again. */
    val changes = MutableStateFlow(0)

    /** The renderer chosen for RomM rom [romId], or null for Automatic. */
    @Synchronized
    fun choice(romId: Long): String? = read().optString(romId.toString()).takeIf { it.isNotBlank() }

    /** Chooses [renderer] for [romId]; null goes back to Automatic. Choosing again forgets a Vulkan failure. */
    @Synchronized
    fun set(romId: Long, renderer: String?) {
        val all = read()
        if (renderer == null) all.remove(romId.toString()) else all.put(romId.toString(), renderer)
        write(all)
        val failures = read(FAILURES)
        if (failures.remove(romId.toString()) != null) write(failures, FAILURES)
        changes.value++
    }

    /** When Vulkan last failed for RomM rom [romId] (milliseconds), or null. */
    @Synchronized
    fun vulkanFailedAt(romId: Long): Long? = read(FAILURES).optLong(romId.toString(), 0L).takeIf { it > 0 }

    /**
     * A Vulkan start for [romId] begins at [at] (files/tuning/vulkan-pending.json): a core that
     * crashes setting Vulkan up takes the player's process with it, before anything can say so,
     * and the mark left behind says it at the next launch ([settleVulkanStart]).
     */
    @Synchronized
    fun vulkanStarting(romId: Long, at: Long) {
        val pending = read(PENDING)
        pending.put(romId.toString(), at)
        write(pending, PENDING)
    }

    /** The Vulkan start for [romId] is over: it drew, failed and was kept, or the game closed. */
    @Synchronized
    fun vulkanStartEnded(romId: Long) {
        val pending = read(PENDING)
        if (pending.remove(romId.toString()) != null) write(pending, PENDING)
    }

    /**
     * Before [romId] starts: a Vulkan start that never ended (its process died) is kept as a Vulkan
     * failure at the time it began. True when one was.
     */
    @Synchronized
    fun settleVulkanStart(romId: Long): Boolean {
        val pending = read(PENDING)
        val began = pending.optLong(romId.toString(), 0L).takeIf { it > 0 } ?: return false
        pending.remove(romId.toString())
        write(pending, PENDING)
        vulkanFailed(romId, began)
        return true
    }

    /** Vulkan failed for [romId] at [at]: its next start draws with its core's fallback. */
    @Synchronized
    fun vulkanFailed(romId: Long, at: Long) {
        val failures = read(FAILURES)
        failures.put(romId.toString(), at)
        write(failures, FAILURES)
        changes.value++
    }

    /** Every game with graphics of its own, by RomM rom id. */
    @Synchronized
    fun all(): Map<Long, String> {
        val all = read()
        return all.keys().asSequence().mapNotNull { key ->
            val id = key.toLongOrNull() ?: return@mapNotNull null
            all.optString(key).takeIf { it.isNotBlank() }?.let { id to it }
        }.toMap()
    }

    private fun read(name: String = FILE): JSONObject = runCatching { JSONObject(File(dir, name).readText()) }.getOrDefault(JSONObject())

    private fun write(all: JSONObject, name: String = FILE) {
        dir.mkdirs()
        // Whole or not at all, as TuningStore's.
        val part = File(dir, "$name.part")
        part.writeText(all.toString())
        part.renameTo(File(dir, name))
    }

    companion object {
        const val FILE = "graphics.json"
        const val FAILURES = "vulkan-failures.json"
        const val PENDING = "vulkan-pending.json"

    }
}
