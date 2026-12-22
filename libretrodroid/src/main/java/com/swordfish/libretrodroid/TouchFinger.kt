package com.swordfish.libretrodroid

import android.view.MotionEvent

/**
 * Genkan: the one finger that is a core's pointer. The first one down is it, wherever the others
 * are, until it lifts; the ones still down then do nothing, and the next to come down takes over.
 */
class TouchFinger {
    sealed interface Touch {
        data class At(val x: Float, val y: Float) : Touch
        data object Lifted : Touch
    }

    private var id = NONE

    /** What [event] does to the pointer, or null when it leaves it as it is. */
    fun next(event: MotionEvent): Touch? = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> down(event)
        MotionEvent.ACTION_POINTER_DOWN -> if (id == NONE) down(event) else null
        MotionEvent.ACTION_MOVE -> event.findPointerIndex(id).takeIf { id != NONE && it >= 0 }?.let { at(event, it) }
        MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == id) lifted() else null
        // Cancelled too: Android took the touch for itself (a gesture), and no lift will come.
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lifted()
        else -> null
    }

    private fun down(event: MotionEvent): Touch {
        id = event.getPointerId(event.actionIndex)
        return at(event, event.actionIndex)
    }

    private fun at(event: MotionEvent, index: Int) = Touch.At(event.getX(index), event.getY(index))

    private fun lifted(): Touch {
        id = NONE
        return Touch.Lifted
    }

    private companion object {
        const val NONE = -1
    }
}
