package app.genkan.core

import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Bytes of any size between the app's processes: the call's answer is one end of a pipe, filled as it's read. */
object Piped {
    /** The end to read [bytes] from, written in [scope]. */
    fun send(bytes: ByteArray, scope: CoroutineScope): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        scope.launch(Dispatchers.IO) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) }
            } catch (e: IOException) {
                // The reader went before the end.
            }
        }
        return read
    }

    fun stream(from: ParcelFileDescriptor): InputStream = ParcelFileDescriptor.AutoCloseInputStream(from)

    fun text(from: ParcelFileDescriptor): String = stream(from).use { it.readBytes().decodeToString() }
}
