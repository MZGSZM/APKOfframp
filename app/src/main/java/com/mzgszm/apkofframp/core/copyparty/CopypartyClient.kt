package com.mzgszm.apkofframp.core.copyparty

import com.mzgszm.apkofframp.core.Naming
import com.mzgszm.apkofframp.core.RemoteConfig
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLDecoder

@Serializable
data class LsFile(val href: String = "", val sz: Long = 0, val ts: Long = 0)

@Serializable
data class LsDir(val href: String = "")

@Serializable
data class LsReply(
    val dirs: List<LsDir> = emptyList(),
    val files: List<LsFile> = emptyList(),
    val perms: List<String> = emptyList(),
)

@Serializable
data class HandshakeReply(
    val name: String = "",
    val purl: String = "",
    val wark: String = "",
    val hash: List<String> = emptyList(),
)

@Serializable
data class SearchHit(val rp: String = "", val sz: Long = 0)

@Serializable
data class SearchReply(val hits: List<SearchHit> = emptyList())

data class RemoteFile(val name: String, val size: Long, val modified: Long)

/** A folder listing with decoded names. `perms` uses copyparty's words: read, write, move, delete, dot. */
data class Listing(val perms: Set<String>, val files: Map<String, RemoteFile>, val dirs: Set<String>)

/**
 * The parts of copyparty's HTTP API that Offramp uses. All calls block, so run them on an IO thread.
 * Paths are lists of decoded segments; this class does the encoding.
 */
class CopypartyClient(private val remote: RemoteConfig, http: OkHttpClient) {

    // OkHttp drops only the Authorization header when a redirect leads to another host, so PW would go along.
    // It also turns a redirected POST into a GET, and a login page's 200 would then pass for a finished move.
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * addUnsafeNonAscii and not header(): that one rejects a password like "grün" with an error that quotes
     * the whole password. copyparty reads the header as UTF-8, which is how OkHttp sends it.
     */
    private val auth: Headers = Headers.Builder()
        .apply { remote.password?.takeIf { it.isNotEmpty() }?.let { addUnsafeNonAscii("PW", it) } }
        .build()

    private fun request(url: String): Request.Builder = Request.Builder().url(url).headers(auth)

    private fun call(req: Request): Pair<Int, String> =
        http.newCall(req).execute().use { resp ->
            if (resp.code in 300..399) {
                val target = resp.header("Location")?.let { req.url.resolve(it)?.host } ?: "another address"
                throw RedirectException(resp.code, target)
            }
            val source = resp.body.source()
            if (source.request(MAX_REPLY_BYTES + 1)) throw IOException("The server sent an unreasonably large reply")
            resp.code to source.buffer.readUtf8()
        }

    private fun fail(code: Int, op: String, body: String): Nothing = throw CopypartyException(code, op, body)

    private fun <T> parse(serializer: KSerializer<T>, op: String, body: String): T = try {
        json.decodeFromString(serializer, body)
    } catch (e: SerializationException) {
        throw UnexpectedReplyException(op)
    }

    /** GET ?ls. Returns null when the folder does not exist. */
    fun ls(dir: List<String>, dots: Boolean): Listing? {
        val url = remote.url(dir, dir = true) + if (dots) "?ls&dots" else "?ls"
        val (code, body) = call(request(url).get().build())
        if (code == 404) return null
        if (code >= 400) fail(code, "List", body)
        val reply = parse(LsReply.serializer(), "List", body)
        val files = reply.files.associate { f ->
            val name = decodeHref(f.href)
            name to RemoteFile(name, f.sz, f.ts)
        }
        return Listing(reply.perms.toSet(), files, reply.dirs.map { decodeHref(it.href) }.toSet())
    }

    /** POST ?move. copyparty refuses to overwrite an existing target, which is what we want. */
    fun move(src: List<String>, dst: List<String>) {
        val url = remote.url(src) + "?move=" + Naming.encodeSegment(Naming.vpath(dst))
        val (code, body) = call(request(url).post(EMPTY).build())
        if (code >= 400) fail(code, "Move", body)
    }

    /** POST ?delete. Returns false when the file was already gone. */
    fun delete(path: List<String>): Boolean {
        val (code, body) = call(request(remote.url(path) + "?delete").post(EMPTY).build())
        if (code == 404) return false
        if (code >= 400) fail(code, "Delete", body)
        return true
    }

    /** Plain PUT upload of a throwaway file, used only by the request-size test. */
    fun putRaw(path: List<String>, size: Long) {
        val body = object : RequestBody() {
            override fun contentType() = OCTET
            override fun contentLength() = size
            override fun writeTo(sink: BufferedSink) {
                val buf = ByteArray(64 * 1024)
                var left = size
                while (left > 0) {
                    val n = minOf(left, buf.size.toLong()).toInt()
                    sink.write(buf, 0, n)
                    left -= n
                }
            }
        }
        val (code, text) = call(request(remote.url(path)).put(body).build())
        if (code == 413) throw RequestTooLargeException(size, text)
        if (code >= 400) fail(code, "Upload test file", text)
    }

    /** Creates the folder too, if it is missing. The reply's name can differ from the one asked for. */
    fun handshake(dir: List<String>, name: String, hashes: List<String>, size: Long, lmod: Long): HandshakeReply {
        val text = postHandshake(dir, name, hashes, size, lmod, search = false)
        val reply = parse(HandshakeReply.serializer(), "Handshake", text)
        // The name goes into the move and delete requests that follow. An empty one would mean the whole folder.
        if (reply.name.isEmpty() || '/' in reply.name || reply.name == "." || reply.name == ".." || reply.purl.isEmpty()) {
            throw UnexpectedReplyException("Handshake")
        }
        return reply
    }

    /** Search-mode handshake: finds files on the server with these chunk hashes. Needs the folder indexed. */
    fun search(dir: List<String>, hashes: List<String>, size: Long): List<SearchHit> {
        val text = postHandshake(dir, "search", hashes, size, 0, search = true)
        return parse(SearchReply.serializer(), "Search", text).hits
    }

    private fun postHandshake(
        dir: List<String>, name: String, hashes: List<String>, size: Long, lmod: Long, search: Boolean,
    ): String {
        val payload = buildJsonObject {
            putJsonArray("hash") { hashes.forEach { add(it) } }
            put("name", name)
            put("lmod", lmod)
            put("size", size)
            if (search) put("srch", 1)
        }.toString()
        val req = request(remote.url(dir, dir = true)).post(payload.toRequestBody(JSON_TYPE)).build()
        val (code, body) = call(req)
        when {
            code < 400 -> return body
            code == 422 || "partial upload exists at a different" in body || "source file busy" in body ->
                throw RecheckException("The server is still busy with an upload of this file", partialAt(body))
            code == 409 || "upload rejected, file already exists" in body ->
                throw FileExistsException("The server already has this file somewhere else and refuses a second copy (nodupe)")
            else -> fail(code, if (search) "Search" else "Handshake", body)
        }
    }

    /**
     * Sends [run], which is one chunk or several that follow each other in the file, in one request.
     * A single chunk larger than [maxRequestBytes] goes in pieces, each tagged with X-Up2k-Subc
     * (its offset inside the chunk), so a proxy's request-size cap is respected.
     */
    fun putChunks(
        purl: String, wark: String, run: List<Chunk>, file: File, maxRequestBytes: Long, onBytes: (Long) -> Unit,
    ) {
        val segs = purl.split('/').filter { it.isNotEmpty() }
        val url = remote.origin + Naming.encodePath(segs, dir = purl.endsWith("/"))
        val offset = run.first().offset
        val length = run.sumOf { it.length }
        val inPieces = run.size == 1 && length > maxRequestBytes
        var sub = 0L
        while (sub < length) {
            val n = if (inPieces) minOf(maxRequestBytes, length - sub) else length
            val b = request(url)
                .header("X-Up2k-Hash", hashHeader(run))
                .header("X-Up2k-Wark", wark)
            if (inPieces) b.header("X-Up2k-Subc", sub.toString())
            val (code, body) = call(b.post(FileRangeBody(file, offset + sub, n, onBytes)).build())
            if (code == 413) throw RequestTooLargeException(n, body)
            // "already got that" means another attempt delivered this chunk first.
            if (code >= 400 && !(code == 400 && run.size == 1 && "already got that" in body)) fail(code, "Upload chunk", body)
            sub += n
        }
    }

    private class FileRangeBody(
        private val file: File,
        private val offset: Long,
        private val length: Long,
        private val onBytes: (Long) -> Unit,
    ) : RequestBody() {
        override fun contentType() = OCTET
        override fun contentLength() = length
        override fun writeTo(sink: BufferedSink) {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) throw EOFException("The copied file changed during the upload")
                    sink.write(buf, 0, n)
                    left -= n
                    onBytes(n.toLong())
                }
            }
        }
    }

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()
        private val OCTET = "application/octet-stream".toMediaType()
        private val EMPTY = ByteArray(0).toRequestBody(null)

        private const val MAX_REPLY_BYTES = 16L * 1024 * 1024

        /** Drops the ?k= filekey that copyparty adds on volumes with the fk setting. A real "?" arrives as %3F. */
        fun decodeHref(href: String): String =
            URLDecoder.decode(href.substringBefore('?').replace("+", "%2B"), "UTF-8").trimEnd('/')

        /** "partial upload exists at a different location; please resume uploading here instead: /apks/x/name" */
        fun partialAt(body: String): List<String>? =
            Regex("""instead:\s*(/\S+)""").find(body)
                ?.let { m -> runCatching { decodeHref(m.groupValues[1]) }.getOrNull() }
                ?.split('/')?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }

        /**
         * u2c.py's short form for joined chunks: the first hash in full, then how many characters of each
         * following hash are sent, then those characters. Full hashes would overflow some proxies' header limit.
         */
        fun hashHeader(run: List<Chunk>): String {
            val first = run.first().hash
            if (run.size == 1) return first
            val n = (192 / run.size).coerceIn(2, 9)
            return "$first,$n," + run.drop(1).joinToString("") { it.hash.take(n) }
        }
    }
}
