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
        val shown = PopupShown<String>(entries = 0)
        assertTrue(shown.begin(1))
        val first = shown.show("first")
        assertTrue(shown.begin(2))
        assertNull(shown.at(first))
        val second = shown.show("second")
        shown.closed(1)
        assertEquals("second", shown.at(second))
        // An older lookup that arrives after it is not looked up at all.
        assertFalse(shown.begin(1))
        assertEquals("second", shown.at(second))
        shown.closed(2)
        assertNull(shown.at(second))
    }

    @Test
    fun `a press on entries the popup no longer shows finds none`() {
        val shown = PopupShown<String>(entries = 0)
        shown.begin(1)
        val first = shown.show("first")
        // A word in its text looked up, in the same popup.
        val within = shown.show("within")
        assertNull(shown.at(first))
        assertEquals("within", shown.at(within))
        shown.begin(2)
        val next = shown.show("next")
        assertNull(shown.at(within))
        assertEquals("next", shown.at(next))
    }
}
