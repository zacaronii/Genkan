package app.genkan.core

import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import com.swordfish.libretrodroid.TouchFinger
import com.swordfish.libretrodroid.TouchFinger.Touch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class TouchFingerTest {
    private val finger = TouchFinger()

    /** An event with [fingers] (id to its x; y is x + 1) down, about the one at [index]. */
    private fun event(action: Int, vararg fingers: Pair<Int, Float>, index: Int = 0): MotionEvent = MotionEvent.obtain(
        0, 0, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fingers.size,
        Array(fingers.size) { i -> PointerProperties().apply { id = fingers[i].first } },
        Array(fingers.size) { i -> PointerCoords().apply { x = fingers[i].second; y = fingers[i].second + 1 } },
        0, 0, 1f, 1f, 0, 0, 0, 0,
    )

    @Test
    fun `one finger down, moved and lifted`() {
        assertEquals(Touch.At(10f, 11f), finger.next(event(MotionEvent.ACTION_DOWN, 0 to 10f)))
        assertEquals(Touch.At(20f, 21f), finger.next(event(MotionEvent.ACTION_MOVE, 0 to 20f)))
        assertEquals(Touch.Lifted, finger.next(event(MotionEvent.ACTION_UP, 0 to 20f)))
    }

    @Test
    fun `a cancelled touch lifts`() {
        finger.next(event(MotionEvent.ACTION_DOWN, 0 to 10f))
        assertEquals(Touch.Lifted, finger.next(event(MotionEvent.ACTION_CANCEL, 0 to 10f)))
    }

    @Test
    fun `the first finger lifting lifts, and the second doesn't take its place`() {
        finger.next(event(MotionEvent.ACTION_DOWN, 0 to 10f))
        assertNull(finger.next(event(MotionEvent.ACTION_POINTER_DOWN, 0 to 10f, 1 to 90f, index = 1)))
        assertEquals(Touch.Lifted, finger.next(event(MotionEvent.ACTION_POINTER_UP, 0 to 10f, 1 to 90f, index = 0)))
        assertNull(finger.next(event(MotionEvent.ACTION_MOVE, 1 to 80f)))
        // The next one down does, whatever its place in the event.
        assertEquals(Touch.At(30f, 31f), finger.next(event(MotionEvent.ACTION_POINTER_DOWN, 0 to 30f, 1 to 80f, index = 0)))
        assertEquals(Touch.At(35f, 36f), finger.next(event(MotionEvent.ACTION_MOVE, 0 to 35f, 1 to 80f)))
    }

    @Test
    fun `the second finger lifting changes nothing`() {
        finger.next(event(MotionEvent.ACTION_DOWN, 3 to 10f))
        assertNull(finger.next(event(MotionEvent.ACTION_POINTER_UP, 1 to 90f, 3 to 10f, index = 0)))
        assertEquals(Touch.At(12f, 13f), finger.next(event(MotionEvent.ACTION_MOVE, 1 to 90f, 3 to 12f)))
    }
}
