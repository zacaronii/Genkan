package app.genkan.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RestThrottleTest {
    /** Sends [steps] (value, ms after the start) and returns what came out, with when. */
    private fun run(vararg steps: Pair<Int, Long>, tail: Long = 1_000): List<Pair<Int, Long>> {
        val out = mutableListOf<Pair<Int, Long>>()
        runTest {
            val focus = MutableSharedFlow<Int>(extraBufferCapacity = 64)
            val job = launch { focus.restThrottle(DETAILS_REST_MS, now = { testScheduler.currentTime }).collect { out += it to testScheduler.currentTime } }
            runCurrent()
            var now = 0L
            for ((value, at) in steps) {
                advanceTimeBy(at - now); runCurrent(); now = at
                focus.emit(value); runCurrent()
            }
            advanceTimeBy(tail); runCurrent()
            job.cancel()
        }
        return out
    }

    @Test
    fun `a single step after a rest shows at once`() {
        assertEquals(listOf(1 to 0L, 2 to 500L), run(1 to 0L, 2 to 500L))
    }

    @Test
    fun `quick steps wait until the focus rests, then only the latest shows`() {
        // A held D-pad: a step every 60 ms from 500 ms on; the last at 800 ms.
        val out = run(1 to 0L, 2 to 500L, 3 to 560L, 4 to 620L, 5 to 680L, 6 to 740L, 7 to 800L)
        assertEquals(listOf(1 to 0L, 2 to 500L, 7 to 800L + DETAILS_REST_MS), out)
    }

    @Test
    fun `a step a full rest after the last change shows at once`() {
        assertEquals(listOf(1 to 0L, 2 to 100L + DETAILS_REST_MS, 3 to 400L), run(1 to 0L, 2 to 100L, 3 to 400L))
    }

    @Test
    fun `what is held back is told, and cleared once it goes out`() {
        val held = mutableListOf<Pair<Int?, Long>>()
        runTest {
            val focus = MutableSharedFlow<Int>(extraBufferCapacity = 8)
            val job = launch { focus.restThrottle(DETAILS_REST_MS, now = { testScheduler.currentTime }, onHeld = { held += it to testScheduler.currentTime }).collect {} }
            runCurrent()
            focus.emit(1); runCurrent()
            advanceTimeBy(50); runCurrent(); focus.emit(2); runCurrent()
            advanceTimeBy(1_000); runCurrent()
            job.cancel()
        }
        // A single step holds nothing (null); a quick one is held, then cleared as it goes out.
        assertEquals(listOf<Pair<Int?, Long>>(null to 0L, 2 to 50L, null to 50L + DETAILS_REST_MS), held)
    }
}
