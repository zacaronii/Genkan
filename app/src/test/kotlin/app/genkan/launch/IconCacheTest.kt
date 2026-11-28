package app.genkan.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class IconCacheTest {
    @Test
    fun `an app's icon is the same picture each time it's asked for, as the shelf redraws`() {
        var reads = 0
        // As the package manager does: a new picture on each read.
        val cache = IconCache { target -> reads++; StringBuilder(target) }
        val first = cache.get("com.example.reader")
        assertSame(first, cache.get("com.example.reader"))
        assertEquals(1, reads)
    }

    @Test
    fun `an app without an icon isn't read again, and a cleared cache reads anew`() {
        var reads = 0
        val cache = IconCache<StringBuilder> { reads++; null }
        assertNull(cache.get("com.example.none"))
        assertNull(cache.get("com.example.none"))
        assertEquals(1, reads)
        val pictures = IconCache { target -> StringBuilder(target) }
        val before = pictures.get("com.example.reader")
        pictures.clear()
        assertNotSame(before, pictures.get("com.example.reader"))
    }
}
