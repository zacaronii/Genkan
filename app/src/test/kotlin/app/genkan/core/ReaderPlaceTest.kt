package app.genkan.core

import app.genkan.home.DualScreenStatus
import app.genkan.home.ScreenMode
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderPlaceTest {
    private val session = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ICoreSession::class.java)) { self, method, args ->
        when (method.name) {
            "equals" -> self === args[0]
            "hashCode" -> 1
            else -> null
        }
    } as ICoreSession
    private val single = DualScreenStatus()
    private val dual = DualScreenStatus(mode = ScreenMode.DUAL, lowerDisplayId = 4)

    @Test
    fun `the player asks again once the companion is placed after a launcher's restart`() = runTest {
        val game = MutableStateFlow<CoreGame?>(null)
        val status = MutableStateFlow(single)
        var told = 0
        backgroundScope.launch { ReaderPlace.changes(game, status).collect { told++ } }
        fun settle() { advanceTimeBy(ReaderPlace.SETTLED_MS + 1); runCurrent() }
        settle()
        assertEquals("no game, nobody to tell", 0, told)
        game.value = CoreGame(session, 1, CoreCatalog.cores.first())
        settle()
        assertEquals(1, told)
        status.value = dual
        settle()
        assertEquals(2, told)
        // Something else about the screens or the game: the reader is where it was.
        status.value = dual.copy(isDefaultHome = true)
        game.value = game.value?.copy(look = ScreenLook.entries.last())
        settle()
        assertEquals(2, told)
        // The companion made again, gone for a moment.
        status.value = single
        advanceTimeBy(ReaderPlace.SETTLED_MS / 2)
        status.value = dual
        settle()
        assertEquals(2, told)
        status.value = single
        settle()
        assertEquals(3, told)
    }

    @Test
    fun `a panel made again without the manual it was for closes, but not while that is fetched or open`() {
        assertEquals(true, ReaderPlace.manualLost(forManual = true, open = false, fetching = false))
        assertEquals(false, ReaderPlace.manualLost(forManual = true, open = true, fetching = false))
        assertEquals(false, ReaderPlace.manualLost(forManual = true, open = false, fetching = true))
        assertEquals(false, ReaderPlace.manualLost(forManual = false, open = false, fetching = false))
    }
}
