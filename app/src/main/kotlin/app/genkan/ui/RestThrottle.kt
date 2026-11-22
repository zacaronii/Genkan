package app.genkan.ui

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * How long the shelf's focus must rest before the bottom screen's details follow a quick move:
 * a single step updates at once; steps closer together than this wait until the focus stops.
 */
const val DETAILS_REST_MS = 150L

/**
 * This flow's values, the first after a rest at once and the ones that follow within [restMs]
 * of the last change held back until the changes have stopped for [restMs] (then only the
 * latest). [now] is the clock, in milliseconds. [onHeld] hears the value being held back, and
 * null once it has gone out (or a newer one replaced it at once).
 */
fun <T> Flow<T>.restThrottle(
    restMs: Long,
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    onHeld: (T?) -> Unit = {},
): Flow<T> = channelFlow {
    var lastChange: Long? = null
    var held: Job? = null
    collect { value ->
        val at = now()
        held?.cancel()
        val previous = lastChange
        lastChange = at
        if (previous == null || at - previous >= restMs) {
            onHeld(null)
            send(value)
        } else {
            onHeld(value)
            held = launch {
                delay(restMs)
                onHeld(null)
                send(value)
            }
        }
    }
}
