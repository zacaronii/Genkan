package app.genkan.play

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import android.util.Log
import app.genkan.core.CoreActivity
import app.genkan.romm.RomMPlaySessionEntry
import app.genkan.romm.RomMPlaySessionIngestPayload
import app.genkan.romm.RomMSession
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks plays of RomM games and reports them to RomM. A session opens when Genkan launches a
 * game and closes the next time the launcher comes back to the front, which is how Genkan learns
 * the player left the game.
 */
@Singleton
class SessionTracker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: PlaySessionDao,
    private val session: RomMSession,
) : OpenPlays {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploadLock = Mutex()

    /**
     * A play of [romId] starts. A [test] play (a device round's, see TestMode) closes the one before
     * it but opens none: it's never timed, uploaded to RomM or followed by a save sync.
     */
    suspend fun begin(romId: Long, emulatorPackage: String, test: Boolean = false) {
        endOpenSession()
        if (test) {
            Log.i(TAG, "A test play of rom $romId: not recorded")
            return
        }
        val startedAt = System.currentTimeMillis()
        dao.insert(PlaySessionEntity(romId = romId, emulatorPackage = emulatorPackage, startedAt = startedAt))
        // The boot it started in: a reboot is then told by the count, which no clock change moves.
        bootCount()?.let { boots.edit().putLong(BOOT_STARTED_AT, startedAt).putInt(BOOT_COUNT, it).apply() }
    }

    private val boots get() = context.getSharedPreferences(BOOTS_FILE, Context.MODE_PRIVATE)

    private fun bootCount(): Int? =
        runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT) }.getOrNull()

    /** The play still open, if any: a test play opens none. */
    override suspend fun openPlay(): PlaySessionEntity? = dao.open()

    override suspend fun staleEnd(open: PlaySessionEntity): Long? {
        val now = System.currentTimeMillis()
        val rebootedAt = rebootedAt(open, now)
        // Without usage access there are no events, and nothing to say when the game was last in front.
        val lastSeen = PlayKeep.lastSeen(usageEvents(open.startedAt - LOOK_BACK_MS, now)
            ?.let { PlayTime.measure(open.startedAt, now, open.emulatorPackage, it) })
        return PlayKeep.staleEnd(open.startedAt, now, rebootedAt, lastSeen)
    }

    /** When the device rebooted since [open] started, or null (PlayKeep.rebootedAt). */
    private fun rebootedAt(open: PlaySessionEntity, now: Long): Long? = PlayKeep.rebootedAt(
        open.startedAt,
        startedBoot = boots.getInt(BOOT_COUNT, -1).takeIf { boots.getLong(BOOT_STARTED_AT, -1) == open.startedAt },
        bootNow = bootCount(),
        now = now,
        sinceBootMs = android.os.SystemClock.elapsedRealtime(),
    )

    override suspend fun endOpen(endBy: Long?): Boolean {
        val closed = endOpenSession(endBy ?: System.currentTimeMillis())
        if (closed) scope.launch { upload() }
        return closed
    }

    /** Closes the running session, if any, and starts its upload. True when one was closed. */
    suspend fun onLauncherResumed(): Boolean = endOpen(null)

    fun hasUsageAccess(): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        return appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    /** A play that just ended: which game, in which emulator. */
    data class Ended(val romId: Long, val emulatorPackage: String)

    private val _ended = MutableSharedFlow<Ended>(extraBufferCapacity = 8)
    /** Each play that just ended, also one a reboot left too little of to time, for the save sync and the bottom-screen check. */
    val ended: SharedFlow<Ended> = _ended.asSharedFlow()

    private val _dropped = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    /** The game of each session too short to be a play, with no reboot in it. */
    val dropped: SharedFlow<Long> = _dropped.asSharedFlow()

    /** Closes the open session as of [endBy], or as the device came back on when it rebooted before that: no game outlives a reboot. */
    private suspend fun endOpenSession(endBy: Long = System.currentTimeMillis()): Boolean {
        val open = dao.open() ?: return false
        val rebootedAt = rebootedAt(open, System.currentTimeMillis())
        val now = minOf(endBy, rebootedAt ?: endBy)
        // The game is often in front before the session opens: look back for its RESUMED. The
        // built-in player shares Genkan's package, so only its own activity is the game.
        val classes = if (open.emulatorPackage == context.packageName) setOf(CoreActivity::class.java.name) else null
        val events = usageEvents(open.startedAt - LOOK_BACK_MS, now)
        val measured = PlayTime.measure(open.startedAt, now, open.emulatorPackage, events, classes)
        if (measured.durationMs < MIN_SESSION_MS) {
            // The emulator closed straight away (a missing BIOS, a refused file): not a play.
            dao.delete(open.id)
            // Cut off by a reboot, it can have been any length: Android loses the last events. Too short
            // to time, but what it saved is still the game's.
            if (rebootedAt != null) _ended.tryEmit(Ended(open.romId, open.emulatorPackage)) else _dropped.tryEmit(open.romId)
            Log.i(TAG, "Dropped a ${measured.durationMs} ms session of rom ${open.romId}")
        } else {
            dao.close(open.id, measured.endedAt, measured.durationMs)
            _ended.tryEmit(Ended(open.romId, open.emulatorPackage))
            Log.i(TAG, "Session of rom ${open.romId} in ${open.emulatorPackage}: ${measured.durationMs / 1000} s")
        }
        return true
    }

    private fun usageEvents(from: Long, to: Long): List<UsageSample>? {
        if (!hasUsageAccess()) return null
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val events = usage.queryEvents(from, to)
        val event = UsageEvents.Event()
        val samples = ArrayList<UsageSample>()
        while (events.getNextEvent(event)) {
            val kind = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageKind.RESUMED
                UsageEvents.Event.ACTIVITY_PAUSED -> UsageKind.PAUSED
                UsageEvents.Event.ACTIVITY_STOPPED -> UsageKind.STOPPED
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageKind.SCREEN_OFF
                // Put in by Android as it starts again: whatever was open stopped by then, with no event of its own.
                UsageEvents.Event.DEVICE_SHUTDOWN -> UsageKind.SCREEN_OFF
                else -> null
            } ?: continue
            samples += UsageSample(event.timeStamp, kind, event.packageName, event.className)
        }
        return samples
    }

    /** Sends finished sessions to RomM in batches; the server de-duplicates resends. */
    suspend fun upload() = uploadLock.withLock {
        val api = session.api() ?: return@withLock
        val deviceId = session.deviceId() ?: return@withLock
        while (true) {
            val batch = dao.pending(BATCH)
            if (batch.isEmpty()) return@withLock
            val payload = RomMPlaySessionIngestPayload(
                deviceId = deviceId,
                sessions = batch.map {
                    RomMPlaySessionEntry(
                        romId = it.romId,
                        startTime = Instant.ofEpochMilli(it.startedAt).toString(),
                        endTime = Instant.ofEpochMilli(it.endedAt!!).toString(),
                        durationMs = it.durationMs!!,
                    )
                },
            )
            val response = try {
                api.ingestPlaySessions(payload)
            } catch (e: Exception) {
                Log.w(TAG, "Play-session upload failed: $e"); return@withLock
            }
            if (response.code() == 401) {
                session.onUnauthorized(); return@withLock
            }
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                Log.w(TAG, "Play-session upload refused (${response.code()})"); return@withLock
            }
            // "error" is the server rejecting that entry (an unknown rom, say); resending won't help.
            body.results.filter { it.status == "error" }.forEach { Log.w(TAG, "RomM rejected a session: ${it.detail}") }
            dao.markUploaded(batch.map { it.id })
            Log.i(TAG, "Uploaded ${body.createdCount} play sessions (${body.skippedCount} already known)")
        }
    }

    private companion object {
        const val TAG = "SessionTracker"
        const val MIN_SESSION_MS = 10_000L
        /** The boot the open play started in (Settings.Global.BOOT_COUNT) and that play's start, to match it. */
        const val BOOTS_FILE = "play_boot"
        const val BOOT_COUNT = "boot"
        const val BOOT_STARTED_AT = "startedAt"
        /** How far before a session's start to read what was already in front (the launch takes seconds). */
        const val LOOK_BACK_MS = 60_000L
        /** RomM's ingest limit per request. */
        const val BATCH = 100
    }
}
