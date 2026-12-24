package app.genkan.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FdsDriveTest {

    @Test
    fun `a change takes the disk out, turns it and puts it in`() {
        val drive = FdsDrive(4)
        assertEquals(FdsDrive.Change(out = true, turns = 1), drive.change(1))
        assertEquals(FdsDrive.Change(out = true, turns = 2), drive.change(3))
        assertEquals(FdsDrive.Change(out = true, turns = 1), drive.change(0))
        assertNull(drive.change(4))
        assertNull(drive.change(-1))
        assertEquals(0, drive.side)
    }

    @Test
    fun `after a state, the side in is the state's, and so is the way to the next`() {
        val drive = FdsDrive(2)
        drive.loaded(state(picked = 1, inserted = 1))
        assertEquals(1, drive.side)
        assertEquals("back to side A", FdsDrive.Change(out = true, turns = 1), drive.change(0))
        // One from side A while side B is in.
        drive.change(1)
        drive.loaded(state(picked = 0, inserted = 0))
        assertEquals(0, drive.side)
    }

    @Test
    fun `a state kept while the drive was empty isn't emptied again`() {
        val drive = FdsDrive(2)
        drive.loaded(state(picked = 0, inserted = 0xFF))
        assertEquals(FdsDrive.Change(out = false, turns = 1), drive.change(1))
        assertEquals("the disk is in from here", FdsDrive.Change(out = true, turns = 1), drive.change(0))
    }

    @Test
    fun `the game's own memory can't pass for the drive`() {
        val drive = FdsDrive(2)
        drive.loaded(state(picked = 1, inserted = 1, memory = value("SELD", 0) + value("INDI", 0xFF)))
        assertEquals(1, drive.side)
        assertEquals(true, drive.change(0)!!.out)
    }

    @Test
    fun `a state that doesn't say, or says a side there isn't, changes nothing`() {
        val drive = FdsDrive(2).apply { change(1) }
        val whole = state(picked = 0, inserted = 0)
        val other = "other core's".toByteArray() + ByteArray(40)
        val long = whole.clone().also { int(Int.MAX_VALUE).copyInto(it, 17) }
        val negative = whole.clone().also { int(-5).copyInto(it, 17) }
        for (bad in listOf(ByteArray(0), other, long, negative, state(picked = 2, inserted = 2), state(picked = 0xFF, inserted = 0xFF))) {
            drive.loaded(bad)
            assertEquals(1, drive.side)
        }
        // Cut anywhere before both are there.
        for (size in 0 until whole.size - value("DSKW", 1).size) {
            drive.loaded(whole.copyOf(size))
            assertEquals("cut to $size", 1, drive.side)
        }
    }

    companion object {
        private fun int(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
        private fun value(name: String, vararg data: Int) = name.toByteArray() + int(data.size) + ByteArray(data.size) { data[it].toByte() }
        private fun section(kind: Int, vararg values: ByteArray) = values.fold(ByteArray(0)) { all, it -> all + it }.let { byteArrayOf(kind.toByte()) + int(it.size) + it }

        /** A state laid out as FCEUmm's: a header, then sections of named values; the game's memory holds [memory]. */
        fun state(picked: Int, inserted: Int, memory: ByteArray = ByteArray(64)) = ByteArrayOutputStream().apply {
            write("FCS".toByteArray() + byteArrayOf(-1) + ByteArray(12))
            write(section(1, value("PC", 0, 0).let { "PC\u0000\u0000".toByteArray() + int(2) + byteArrayOf(1, 2) }, "RAM\u0000".toByteArray() + int(memory.size) + memory))
            write(section(16, value("IRQA", 0), value("SELD", picked), value("INDI", inserted), value("DSKW", 1)))
        }.toByteArray()
    }
}
