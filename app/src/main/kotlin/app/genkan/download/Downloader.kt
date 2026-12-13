package app.genkan.download

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/** The storage filled up while a file was written; nothing of that file is left. */
class StorageFull(cause: IOException) : IOException("Not enough free space", cause)

/**
 * Streams one URL to a file, resuming from `<file>.part` with a Range request. The file only
 * gets its real name once the byte count matches, so a half-written game never looks installed.
 *
 * What a `.part` is the start of is kept beside it, in `<file>.from.part`: the server's own mark
 * for that version of the file. It goes back as If-Range, so the server only sends the rest while
 * it still has the same file, and the whole of it otherwise. A `.part` without one is started over.
 * A file put together from two tries is also held against its MD5, where that is known.
 */
class Downloader(
    private val client: OkHttpClient,
    private val open: (File, Boolean) -> OutputStream = { file, append -> FileOutputStream(file, append) },
) {

    /**
     * [onBytes] gets the bytes written so far for this file, including bytes resumed from an
     * earlier attempt. Throws on HTTP errors, short bodies and cancellation; the .part survives a
     * body that was cut off, not one that ended at the wrong size, nor a full storage
     * ([StorageFull]): what's left of that is needed by everything else. [md5] only decides whether a
     * resumed file is kept or fetched again whole; a file that came in one go is taken as it is,
     * so a server whose hash is out of date costs a second download and not the game.
     */
    suspend fun download(
        url: String,
        token: String?,
        target: File,
        expectedBytes: Long?,
        md5: String? = null,
        onBytes: suspend (Long) -> Unit,
    ) = try {
        fetch(url, token, target, expectedBytes, md5, onBytes)
    } catch (e: IOException) {
        if (!isStorageFull(e)) throw e
        discard(target)
        throw StorageFull(e)
    }

    private suspend fun fetch(
        url: String,
        token: String?,
        target: File,
        expectedBytes: Long?,
        md5: String?,
        onBytes: suspend (Long) -> Unit,
    ) {
        if (target.exists() && (expectedBytes == null || target.length() == expectedBytes)) {
            onBytes(target.length()); return
        }
        target.parentFile?.mkdirs()
        val part = partOf(target)
        val from = markOf(target)
        val mark = from.takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
        val have = part.length()
        val resumable = have > 0 && mark != null && (expectedBytes == null || have <= expectedBytes)
        if (resumable && resume(url, token, target, expectedBytes, md5, have, mark!!, onBytes)) return
        part.delete()
        from.delete()
        client.newCall(request(url, token).build()).execute().use { response ->
            requireSuccess(response, target)
            receive(response, target, 0, expectedBytes, onBytes)
            finish(target)
        }
    }

    /** Asks for the rest of the .part. False when it can't be continued and has to start over. */
    private suspend fun resume(
        url: String,
        token: String?,
        target: File,
        expectedBytes: Long?,
        md5: String?,
        have: Long,
        mark: String,
        onBytes: suspend (Long) -> Unit,
    ): Boolean {
        val request = request(url, token).header("Range", "bytes=$have-").header("If-Range", mark).build()
        client.newCall(request).execute().use { response ->
            if (response.code == 416) {
                // Nothing after what is here: either all of it is, or the file became smaller.
                if (have != expectedBytes || !matches(target, md5)) return false
                finish(target)
                onBytes(have)
                return true
            }
            requireSuccess(response, target)
            if (response.code == 206 && !continues(response, have, expectedBytes, mark)) return false
            // Anything but a 206 is the whole file again: another version, or a server without ranges.
            val rest = response.code == 206
            receive(response, target, if (rest) have else 0, expectedBytes, onBytes)
            if (rest && !matches(target, md5)) return false
            finish(target)
            return true
        }
    }

    /** Whether a 206 starts where the .part ends, in a file of the size expected and of no other version than [mark]'s (a server may not know If-Range). */
    private fun continues(response: Response, have: Long, expectedBytes: Long?, mark: String): Boolean {
        val version = if (mark.startsWith('"')) response.header("ETag")?.removePrefix("W/") else response.header("Last-Modified")
        if (version != null && version != mark) return false
        val range = CONTENT_RANGE.find(response.header("Content-Range").orEmpty()) ?: return false
        val (start, total) = range.destructured
        return start.toLongOrNull() == have && (expectedBytes == null || total == "*" || total.toLongOrNull() == expectedBytes)
    }

    private suspend fun receive(
        response: Response,
        target: File,
        startAt: Long,
        expectedBytes: Long?,
        onBytes: suspend (Long) -> Unit,
    ) {
        val part = partOf(target)
        if (startAt == 0L) {
            // Not the file (a login page): what is here of it stays to go on from.
            val length = response.body.contentLength()
            if (expectedBytes != null && length >= 0 && length != expectedBytes) throw IOException("${target.name}: the server has $length of $expectedBytes bytes")
            // The old bytes go before the new mark is written, so a mark never vouches for them.
            part.delete()
            markOf(target).delete()
            // A mark that can't be written (its name is longer than the .part's, at the limit) is none: such a file starts over.
            markIn(response)?.let { mark -> runCatching { markOf(target).writeText(mark) }.onFailure { markOf(target).delete() } }
        }
        var written = startAt
        onBytes(written)
        open(part, startAt > 0).use { out ->
            response.body.byteStream().use { input ->
                val buffer = ByteArray(BUFFER_BYTES)
                var sinceReport = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    written += read
                    sinceReport += read
                    if (sinceReport >= REPORT_EVERY_BYTES) {
                        onBytes(written); sinceReport = 0
                    }
                }
            }
        }
        if (expectedBytes != null && written != expectedBytes) {
            // A body cut off halfway throws in read(). This one was whole and isn't the file.
            discard(target)
            throw IOException("${target.name}: got $written of $expectedBytes bytes")
        }
        onBytes(written)
    }

    private suspend fun matches(target: File, md5: String?): Boolean {
        if (md5.isNullOrBlank()) return true
        val digest = MessageDigest.getInstance("MD5")
        partOf(target).inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.equals(md5, ignoreCase = true)
    }

    private fun request(url: String, token: String?) = Request.Builder().url(url)
        .header("Accept-Encoding", "identity")
        .apply { if (token != null) header("Authorization", "Bearer $token") }

    private fun requireSuccess(response: Response, target: File) {
        if (response.code == 401) throw app.genkan.romm.RomMUnauthorizedException()
        if (!response.isSuccessful) throw IOException("HTTP ${response.code} for ${target.name}")
    }

    /** What the server calls this version of the file. If-Range doesn't take a weak ETag. */
    private fun markIn(response: Response): String? =
        response.header("ETag")?.takeIf { it.startsWith('"') } ?: response.header("Last-Modified")

    private fun finish(target: File) {
        val part = partOf(target)
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("Could not move ${part.name} into place")
        markOf(target).delete()
    }

    companion object {
        private const val PART_SUFFIX = ".part"
        private const val MARK_SUFFIX = ".from.part"
        private const val BUFFER_BYTES = 256 * 1024
        private const val REPORT_EVERY_BYTES = 4L * 1024 * 1024
        private val CONTENT_RANGE = Regex("""^bytes (\d+)-\d+/(\d+|\*)$""")

        private fun partOf(target: File) = File(target.parentFile, target.name + PART_SUFFIX)
        private fun markOf(target: File) = File(target.parentFile, target.name + MARK_SUFFIX)

        /** Android says ENOSPC, and the same in words. */
        private fun isStorageFull(e: IOException) = e.message.orEmpty().let { "ENOSPC" in it || "No space left" in it }

        /** What is here already of [target], a file of [bytes], whole or in part. One of another size is an older copy, there until the new one is whole. */
        fun bytesHere(target: File, bytes: Long): Long = if (target.length() == bytes) bytes else partOf(target).length()

        /** Removes what an unfinished download of [target] left. */
        fun discard(target: File) {
            partOf(target).delete()
            markOf(target).delete()
        }
    }
}
