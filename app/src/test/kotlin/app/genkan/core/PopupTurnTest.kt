package app.genkan.core

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupTurnTest {
    @Test
    fun `the game is held and let go in the order asked, however long each takes`() {
        val done = Collections.synchronizedList(mutableListOf<Boolean>())
        val both = CountDownLatch(2)
        val scope = CoroutineScope(Job())
        val hold = GameHold(scope) { held ->
            if (held) Thread.sleep(200)
            done += held
            both.countDown()
        }
        hold.ask(true)
        hold.ask(false)
        assertTrue(both.await(10, TimeUnit.SECONDS))
        assertEquals(listOf(true, false), done.toList())
        scope.cancel()
    }

    @Test
    fun `a lookup's answer shows only for the last tap, with the game in front`() {
        val turns = PopupTurn(start = 0)
        val first = turns.next()
        assertEquals(PopupTurn.Answer.SHOW, turns.answer(first, inFront = true))
        assertEquals(PopupTurn.Answer.DROP, turns.answer(first, inFront = false))
        val second = turns.next()
        assertEquals(PopupTurn.Answer.LATER, turns.answer(first, inFront = true))
        assertEquals(PopupTurn.Answer.LATER, turns.answer(first, inFront = false))
        assertEquals(PopupTurn.Answer.SHOW, turns.answer(second, inFront = true))
    }

    @Test
    fun `an old popup's close, arriving late, leaves the new one's word`() {
        val shown = PopupShown<String>()
        assertTrue(shown.begin(1))
        shown.value = "first"
        assertTrue(shown.begin(2))
        assertNull(shown.value)
        shown.value = "second"
        shown.closed(1)
        assertEquals("second", shown.value)
        // An older lookup that arrives after it is not looked up at all.
        assertFalse(shown.begin(1))
        assertEquals("second", shown.value)
        shown.closed(2)
        assertNull(shown.value)
    }
}
