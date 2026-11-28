package app.genkan.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeGuardTest {
    @Test
    fun `home is lost when another app holds the role, never where there's no role to hold`() {
        assertTrue(HomeGuard.lost(available = true, held = false))
        assertFalse(HomeGuard.lost(available = true, held = true))
        assertFalse(HomeGuard.lost(available = false, held = false))
    }
}
