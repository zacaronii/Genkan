package app.genkan.saves

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Files put in place whole or not at all: written beside their place, flushed to storage, then
 * renamed over it. The process may be ended, the storage full or the battery gone at any point,
 * and what was there is either still there or fully replaced.
 */
object WholeFile {
    /** What a file being written is called meanwhile, after its own name: never a game's save. */
    const val PART = ".genkan-part"
    private const val NEW = ".genkan-new"
    private const val OLD = ".genkan-old"

    /** Writes [target] by [write]; on any failure [target] is as it was. [modified] is its time, when given. */
    fun write(target: File, modified: Long? = null, write: (OutputStream) -> Unit) {
        target.parentFile?.mkdirs()
        val part = File(target.path + PART)
        try {
            FileOutputStream(part).use { out ->
                write(out)
                out.flush()
                // Without it a battery gone flat can keep the rename and lose the contents.
                out.fd.sync()
            }
            if (modified != null) part.setLastModified(modified)
            if (!part.renameTo(target)) throw IOException("couldn't put ${target.name} in place")
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
    }

    /** Copies [from] to [to] whole, its time with it when [keepTime]. */
    fun copy(from: File, to: File, keepTime: Boolean = false) =
        write(to, from.lastModified().takeIf { keepTime }) { out -> from.inputStream().use { it.copyTo(out) } }

    /** Held for the whole of a folder's swap, and to put one right: [recover] would take a folder still being filled for one left behind. */
    private val swapping = Any()

    /** The empty folder a replacement is put in, before the swap. */
    class Filling internal constructor(val root: File) {
        /** Writes the file [path]. Fails when the folder has gone: made again, it would lack the files before this one. */
        fun write(path: String, write: (OutputStream) -> Unit) {
            if (!root.isDirectory) throw IOException("${root.name} went away while it was filled")
            WholeFile.write(File(root, path), write = write)
        }
    }

    /**
     * Replaces [folder]'s contents with what [fill] puts in the empty folder it's given: filled
     * beside it, then swapped. A swap cut short is undone or finished by [recover].
     */
    fun replaceFolder(folder: File, fill: (Filling) -> Unit) = synchronized(swapping) {
        recover(folder)
        val new = File(folder.path + NEW)
        val old = File(folder.path + OLD)
        try {
            if (!new.mkdirs()) throw IOException("couldn't make ${new.name}")
            fill(Filling(new))
            if (folder.exists() && !folder.renameTo(old)) throw IOException("couldn't move ${folder.name} aside")
            if (!new.renameTo(folder)) throw IOException("couldn't put ${folder.name} in place")
        } catch (e: Throwable) {
            recover(folder)
            throw e
        }
        old.deleteRecursively()
        Unit
    }

    /**
     * Puts [folder] right after a swap that was cut short: the one before goes back, unless the new
     * one is in place. Waits for a swap still going on.
     */
    fun recover(folder: File): Unit = synchronized(swapping) {
        val old = File(folder.path + OLD)
        if (!folder.exists() && old.exists()) old.renameTo(folder)
        // Only once the folder is there is the one kept aside let go.
        if (folder.exists()) old.deleteRecursively()
        File(folder.path + NEW).deleteRecursively()
        Unit
    }
}
