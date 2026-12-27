package com.mzgszm.apkofframp.core.copyparty

import com.mzgszm.apkofframp.core.stopIfInterrupted
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

data class Chunk(val hash: String, val offset: Long, val length: Long)

/**
 * The hashing half of copyparty's up2k protocol, ported from u2c.py 2.25.
 * Chunk sizing and hashing must match the server exactly or every chunk is rejected.
 */
object Up2k {
    /** Same as up2k_chunksize in u2c.py: start at 1 MiB, grow until the file fits in few enough chunks. */
    fun chunkSize(fileSize: Long): Long {
        var chunk = 1L shl 20
        var step = 512L shl 10
        var doubleNext = false
        while (!fits(fileSize, chunk)) {
            chunk += step
            if (doubleNext) step *= 2
            doubleNext = !doubleNext
        }
        return chunk
    }

    private fun fits(fileSize: Long, chunk: Long): Boolean {
        val n = (fileSize + chunk - 1) / chunk
        return n <= 256 || (chunk >= 32L shl 20 && n <= 4096)
    }

    /** SHA-512 of each chunk, first 33 bytes, URL-safe Base64. */
    fun hashFile(file: File): List<Chunk> {
        val size = file.length()
        val chunkSize = chunkSize(size)
        val out = ArrayList<Chunk>()
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            var offset = 0L
            while (offset < size) {
                val len = minOf(chunkSize, size - offset)
                val md = MessageDigest.getInstance("SHA-512")
                var left = len
                while (left > 0) {
                    stopIfInterrupted()
                    val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) throw IOException("Unexpected end of file at ${offset + len - left}")
                    md.update(buf, 0, n)
                    left -= n
                }
                out += Chunk(encode(md.digest()), offset, len)
                offset += len
            }
        }
        return out
    }

    fun encode(digest: ByteArray): String = Base64.getUrlEncoder().encodeToString(digest.copyOf(33))
}

/** Where an upload ended up. Usually the folder and name asked for; see [Up2kUploader]. */
data class Uploaded(val dir: List<String>, val name: String) {
    val path: List<String> get() = dir + name
}

/**
 * The upload half: handshake, send the chunks the server still needs, handshake again.
 * An interrupted upload resumes by calling [upload] again; the server only asks for what is missing.
 *
 * Like u2c.py, a failed request is followed by a short wait and a new handshake, so a dropped connection does not
 * end the upload. The server keeps a chunk locked for about two minutes when its connection vanishes, which is why
 * this waits longer than that before giving up.
 *
 * [mayResume] says whether an unfinished upload the server points to is one of ours. [pause] is Thread.sleep in the app.
 */
class Up2kUploader(
    private val client: CopypartyClient,
    private val maxRequestBytes: Long,
    private val mayResume: (String) -> Boolean = { false },
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    fun upload(
        dir: List<String>,
        name: String,
        file: File,
        chunks: List<Chunk>,
        lmodSeconds: Long,
        onProgress: (sent: Long, total: Long) -> Unit,
    ): Uploaded {
        refuseUnsafeSplit(chunks)
        val total = file.length()
        val hashes = chunks.map { it.hash }
        var at = Uploaded(dir, name)
        var joined = true
        var rechecks = 0
        var moves = 0
        var unreachable = 0
        var stalls = 0
        var fewestMissing = Int.MAX_VALUE
        var lastError: IOException? = null

        while (true) {
            val hs = try {
                client.handshake(at.dir, at.name, hashes, total, lmodSeconds)
            } catch (e: RecheckException) {
                val other = e.partialAt?.let { ours(it, at) }
                if (other != null && other != at && ++moves <= 3) {
                    at = other
                    continue
                }
                if (++rechecks > 5) throw e
                pause(2000L * rechecks)
                continue
            } catch (e: IOException) {
                // Failing on the very first request means the server is down or unreachable. The caller waits longer.
                if (fewestMissing == Int.MAX_VALUE || !worthAnotherTry(e) || ++unreachable > MAX_UNREACHABLE) throw e
                pause(RETRY_MS)
                continue
            }
            unreachable = 0
            // The server renames an upload when other content has the name. Asking again under the old name would
            // start a second copy, or get refused.
            at = at.copy(name = hs.name)

            val needed = hs.hash.toSet()
            if (needed.isEmpty()) {
                onProgress(total, total)
                return at
            }
            if (needed.size < fewestMissing) {
                fewestMissing = needed.size
                stalls = 0
            } else if (++stalls > MAX_STALLS) {
                throw IOException("The server stopped accepting the upload" + (lastError?.message?.let { ": $it" } ?: ""), lastError)
            }

            // Identical chunks share a hash; the server wants each hash once and fills in the rest.
            val todo = chunks.filter { it.hash in needed }.distinctBy { it.hash }
            var sent = total - chunks.filter { it.hash in needed }.sumOf { it.length }
            onProgress(sent, total)
            try {
                for (run in runs(todo, if (joined) minOf(maxRequestBytes, JOIN_BYTES) else 0)) {
                    client.putChunks(hs.purl, hs.wark, run, file, maxRequestBytes) { n ->
                        sent += n
                        // OkHttp may resend a request on a fresh connection, so this can count past the end.
                        onProgress(minOf(sent, total), total)
                    }
                }
            } catch (e: RequestTooLargeException) {
                if (!joined) throw e
                joined = false
            } catch (e: IOException) {
                if (!worthAnotherTry(e)) throw e
                lastError = e
                joined = false
                pause(RETRY_MS)
            }
        }
    }

    /** The unfinished upload the server points to, if its name is one of ours. */
    private fun ours(path: List<String>, at: Uploaded): Uploaded? {
        if (!mayResume(path.last())) return null
        val dir = path.dropLast(1)
        // With --rp-loc the server leaves its own prefix out of the path.
        return Uploaded(if (at.dir.takeLast(dir.size) == dir) at.dir else dir, path.last())
    }

    private fun worthAnotherTry(e: IOException): Boolean = when {
        Thread.currentThread().isInterrupted -> false
        // 400 covers a chunk that is still locked, and a server that forgot the upload in a restart.
        e is CopypartyException -> e.temporary || e.code == 400
        e is RedirectException || e is FileExistsException -> false
        else -> true
    }

    /**
     * copyparty (1.20.29, also with u2c.py) fills in a repeated chunk only when the chunk arrives in one request.
     * Sent in pieces, the repeats stay empty, and its own hash check still passes.
     */
    private fun refuseUnsafeSplit(chunks: List<Chunk>) {
        val size = chunks.maxOfOrNull { it.length } ?: return
        if (size <= maxRequestBytes || chunks.distinctBy { it.hash }.size == chunks.size) return
        throw UnsafeSplitException(
            "Parts of this file repeat, and copyparty damages repeated parts that arrive in pieces. " +
                "Set Maximum request size to at least ${(size + (1 shl 20) - 1) / (1 shl 20)} MiB for this destination."
        )
    }

    companion object {
        /** The most that goes into one request by joining chunks. More gains nothing and makes a dropped request cost more. */
        const val JOIN_BYTES = 16L * 1024 * 1024
        const val RETRY_MS = 5_000L
        const val MAX_STALLS = 32
        const val MAX_UNREACHABLE = 6

        /** Groups chunks that follow each other in the file, up to [limit] bytes. A chunk over the limit goes alone. */
        fun runs(chunks: List<Chunk>, limit: Long): List<List<Chunk>> {
            val out = mutableListOf<MutableList<Chunk>>()
            var bytes = 0L
            for (c in chunks) {
                val last = out.lastOrNull()?.last()
                if (last != null && last.offset + last.length == c.offset && bytes + c.length <= limit) {
                    out.last().add(c)
                    bytes += c.length
                } else {
                    out.add(mutableListOf(c))
                    bytes = c.length
                }
            }
            return out
        }
    }
}
