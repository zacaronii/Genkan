package app.genkan.core

import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch

/** Bytes of any size between the app's processes: the call's answer is one end of a pipe, filled as it's read. */
object Piped {
    /** The end to read [bytes] from, written in [scope]. */
    fun send(bytes: ByteArray, scope: CoroutineScope): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        fill(ParcelFileDescriptor.AutoCloseOutputStream(write), bytes, scope)
        return read
    }

    /**
     * Writes [bytes] to [write] and closes it. Even when [scope] has ended (the service is going):
     * left open, the reader in the other process would wait for the end.
     */
    @OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
    internal fun fill(write: OutputStream, bytes: ByteArray, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO, CoroutineStart.ATOMIC) {
            try {
                write.use { it.write(bytes) }
            } catch (e: IOException) {
                // The reader went before the end.
            }
        }
    }

    fun stream(from: ParcelFileDescriptor): InputStream = ParcelFileDescriptor.AutoCloseInputStream(from)

    fun text(from: ParcelFileDescriptor): String = stream(from).use { it.readBytes().decodeToString() }
}
