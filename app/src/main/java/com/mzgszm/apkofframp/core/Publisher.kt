package com.mzgszm.apkofframp.core

import com.mzgszm.apkofframp.core.copyparty.AuthFailedException
import com.mzgszm.apkofframp.core.copyparty.Chunk
import com.mzgszm.apkofframp.core.copyparty.CopypartyClient
import com.mzgszm.apkofframp.core.copyparty.CopypartyException
import com.mzgszm.apkofframp.core.copyparty.Listing
import com.mzgszm.apkofframp.core.copyparty.PermissionMissingException
import com.mzgszm.apkofframp.core.copyparty.Up2k
import com.mzgszm.apkofframp.core.copyparty.Up2kUploader
import com.mzgszm.apkofframp.core.copyparty.VerifyFailedException
import java.io.File
import java.io.IOException

/** How far an upload of one version got. Saved between attempts so a retry knows where to look. */
enum class Stage { NONE, UPLOADING, STAGED, PLACED }

interface StageStore {
    fun load(): Stage
    fun save(stage: Stage)
}

class MemoryStageStore(var stage: Stage = Stage.NONE) : StageStore {
    override fun load() = stage
    override fun save(stage: Stage) { this.stage = stage }
}

data class PreviousVersion(val versionName: String?, val versionCode: Long)

data class PublishRequest(
    val pkg: String,
    val versionCode: Long,
    val versionName: String?,
    val file: File,
    val ext: String,
    val folder: List<String>,
    val keep: Int,
    val previous: PreviousVersion?,
    val lmodSeconds: Long,
    val hashVerify: Boolean,
)

data class Archived(val fromName: String, val toPath: List<String>)

data class PublishResult(
    val currentPath: List<String>,
    val archived: List<Archived>,
    val pruned: List<List<String>>,
    val warnings: List<String>,
    /** The server already had this exact file as the current one, so nothing was sent. */
    val alreadyPresent: Boolean,
    val verifiedBy: String,
    /** Every path left in older/ afterwards, or null when it was not listed. */
    val kept: Set<String>? = null,
)

data class TestReport(
    val read: Boolean,
    val write: Boolean,
    val move: Boolean,
    val delete: Boolean,
    val dot: Boolean,
    val hashVerify: Boolean,
    val notes: List<String>,
) {
    /** Copyparty letters for every permission that failed. */
    fun missing(): List<String> = buildList {
        if (!read) add("r")
        if (!write) add("w")
        if (!move) add("m")
        if (!delete) add("d")
        if (!dot) add(".")
    }
}

/**
 * Uploads one version and rotates the folder:
 * stage under a hidden name, archive the current file into older/, move the new file
 * into place, prune old versions. Nothing visible changes until the staged file is complete.
 */
class Publisher(
    private val client: CopypartyClient,
    private val remote: RemoteConfig,
    private val pause: (Long) -> Unit = Thread::sleep,
) {

    /** Checks the permissions rotation needs and returns copyparty's permission words. */
    fun checkPermissions(folder: List<String>, keep: Int): Set<String> {
        val listing = try {
            nearestListing(folder)
        } catch (e: CopypartyException) {
            if (e.loginRefused) {
                throw AuthFailedException("Login refused (HTTP ${e.code}). Check the password and the account's permissions.")
            }
            throw e
        }
        val perms = listing.perms
        val required = buildList {
            add("read" to "r")
            add("write" to "w")
            add("move" to "m")
            if (keep != Naming.KEEP_ALL) add("delete" to "d")
        }
        val missing = required.filter { it.first !in perms }.map { it.second }
        if (missing.isNotEmpty()) throw PermissionMissingException(missing)
        return perms
    }

    private fun nearestListing(folder: List<String>): Listing {
        var segs = folder
        while (true) {
            client.ls(segs, dots = false)?.let { return it }
            if (segs.isEmpty()) throw CopypartyException(404, "List", "destination not found")
            segs = segs.dropLast(1)
        }
    }

    /** One cheap request that shows whether the server accepts the login. */
    fun checkLogin() {
        try {
            client.ls(remote.baseSegments, dots = false)
        } catch (e: CopypartyException) {
            if (e.loginRefused) throw AuthFailedException("Login refused (HTTP ${e.code}). Check the password.")
            throw e
        }
    }

    fun publish(req: PublishRequest, store: StageStore, onProgress: (Long, Long) -> Unit): PublishResult {
        val warnings = mutableListOf<String>()
        val perms = checkPermissions(req.folder, req.keep)
        val dots = "dot" in perms
        if (!dots) warnings += "No '.' permission: staged files are not size-checked, and leftovers of interrupted uploads stay on the server."

        val chunks = Up2k.hashFile(req.file)
        val size = req.file.length()
        val stable = Naming.stableName(req.pkg, req.ext)
        val stablePath = req.folder + stable

        val stage = store.load()
        val archived = mutableListOf<Archived>()
        var alreadyPresent = false
        var verifiedBy = isOurs(req, stable, chunks, size)
        if (verifiedBy != null) {
            // Either an earlier attempt placed it and stopped before that was recorded, or the server simply has it.
            alreadyPresent = stage != Stage.STAGED && stage != Stage.PLACED
        } else {
            // 1. Upload under the hidden staging name. A complete staged file costs one handshake.
            store.save(Stage.UPLOADING)
            val staged = uploadStaged(req, stable, chunks, size, dots, onProgress)
            store.save(Stage.STAGED)
            // 2-3. Archive whatever current file is there, with its own extension.
            archived += archiveCurrent(req)
            // 4. Move the staged file to its stable name.
            client.move(staged, stablePath)
            store.save(Stage.PLACED)
            // Confirm the file sits at the expected path.
            verifiedBy = verifyFinal(req, stable, chunks, size, warnings)
        }

        val justArchived = archived.map { it.toPath.last() }
        if (archived.isEmpty()) archived += findArchived(req)

        // 5. Prune, and clear out staging leftovers from older attempts.
        val (pruned, kept) = prune(req, justArchived)
        if (dots && "delete" in perms) cleanupStaging(req)

        return PublishResult(stablePath, archived, pruned, warnings, alreadyPresent, verifiedBy, kept)
    }

    /** Returns the path of the complete staged file. The final handshake means the server verified every chunk hash. */
    private fun uploadStaged(
        req: PublishRequest, stable: String, chunks: List<Chunk>, size: Long, dots: Boolean, onProgress: (Long, Long) -> Unit,
    ): List<String> {
        val uploader = Up2kUploader(client, remote.maxRequestBytes, { Naming.isStagingFor(it, req.pkg) }, pause)
        repeat(3) {
            val up = uploader.upload(req.folder, Naming.stagingName(req.versionCode, stable), req.file, chunks, req.lmodSeconds, onProgress)
            if (!dots) return up.path
            if (client.ls(up.dir, dots = true)?.files?.get(up.name)?.size == size) return up.path
            client.delete(up.path)
        }
        throw VerifyFailedException("Staged file did not match after 3 attempts")
    }

    /**
     * Whether the file with this name is the one being published, and how that is known: "hash", "time" or null.
     * Without an index (-e2d) there is nothing to search, so the size plus the modified time decides. copyparty
     * keeps the time sent with an upload, and that is the moment this version was installed on this phone.
     */
    private fun isOurs(req: PublishRequest, name: String, chunks: List<Chunk>, size: Long): String? {
        val f = client.ls(req.folder, dots = false)?.files?.get(name) ?: return null
        if (f.size != size) return null
        val found = req.hashVerify && try {
            searchFinds(req.folder, name, chunks, size)
        } catch (e: CopypartyException) {
            false
        }
        return if (found) "hash" else if (f.modified == req.lmodSeconds) "time" else null
    }

    private fun searchFinds(folder: List<String>, name: String, chunks: List<Chunk>, size: Long): Boolean {
        val want = (folder + name).joinToString("/")
        return client.search(folder, chunks.map { it.hash }, size).any { hit ->
            hit.rp.substringBefore('?').trim('/') == want ||
                runCatching { CopypartyClient.decodeHref(hit.rp).trim('/') }.getOrNull() == want
        }
    }

    private fun archiveCurrent(req: PublishRequest): List<Archived> {
        val listing = client.ls(req.folder, dots = false) ?: return emptyList()
        val present = Naming.stableCandidates(req.pkg).filter { it in listing.files }
        if (present.isEmpty()) return emptyList()

        val older = req.folder + OLDER
        val existing = client.ls(older, dots = false)?.files?.keys ?: emptySet()

        return present.map { name ->
            val ext = Naming.extensionOf(name)
            val prevName = req.previous?.versionName
            val prevCode = req.previous?.versionCode ?: 0L
            var dup = 0
            var target = Naming.archiveName(req.pkg, prevName, prevCode, ext)
            while (target in existing) {
                dup++
                target = Naming.archiveName(req.pkg, prevName, prevCode, ext, dup)
            }
            // copyparty creates older/ if it is missing.
            client.move(req.folder + name, older + target)
            Archived(name, older + target)
        }
    }

    /**
     * Where the previous version went, when an earlier attempt archived it and stopped before that was recorded.
     * Without this the app would keep the old link, which leads to the new version by now.
     */
    private fun findArchived(req: PublishRequest): List<Archived> {
        val prev = req.previous?.takeIf { it.versionCode != req.versionCode } ?: return emptyList()
        val older = req.folder + OLDER
        val files = client.ls(older, dots = false)?.files ?: return emptyList()
        return listOf("apk", "apks").mapNotNull { ext ->
            val stem = Naming.archiveName(req.pkg, prev.versionName, prev.versionCode, ext).removeSuffix(".$ext")
            files.values
                .filter { it.name == "$stem.$ext" || (it.name.startsWith("$stem~") && it.name.endsWith(".$ext")) }
                .maxByOrNull { it.modified }
                ?.let { Archived(Naming.stableName(req.pkg, ext), older + it.name) }
        }
    }

    private fun verifyFinal(req: PublishRequest, stable: String, chunks: List<Chunk>, size: Long, warnings: MutableList<String>): String {
        if (req.hashVerify) {
            val found = try {
                searchFinds(req.folder, stable, chunks, size)
            } catch (e: CopypartyException) {
                false
            }
            if (found) return "hash"
            warnings += "Hash search did not find the file; checked its size instead."
        }
        val f = client.ls(req.folder, dots = false)?.files?.get(stable)
            ?: throw VerifyFailedException("$stable is not in the folder after the move")
        if (f.size != size) throw VerifyFailedException("$stable is ${f.size} bytes on the server, expected $size")
        return "size"
    }

    private data class Archive(val name: String, val code: Long, val modified: Long)

    /** Deletes the oldest archived versions beyond the versions-kept count. Returns what went and what is left. */
    private fun prune(req: PublishRequest, justArchived: List<String>): Pair<List<List<String>>, Set<String>?> {
        val older = req.folder + OLDER
        val files = client.ls(older, dots = false)?.files ?: return emptyList<List<String>>() to emptySet()
        fun paths(names: Collection<String>) = names.map { Naming.vpath(older + it) }.toSet()
        if (req.keep == Naming.KEEP_ALL) return emptyList<List<String>>() to paths(files.keys)

        // Apps can share a folder. The current files next to older/ tell whose archives are whose.
        val neighbors = client.ls(req.folder, dots = false)?.files?.keys.orEmpty()
            .filter { Naming.extensionOf(it) in setOf("apk", "apks") }.map { it.substringBeforeLast('.') }
        val ours = files.values.mapNotNull { f ->
            Naming.versionCodeFromArchive(req.pkg, f.name, neighbors)?.let { Archive(f.name, it, f.modified) }
        }
        val doomed = newestFirst(ours, justArchived).drop(maxOf(0, req.keep)).map { it.name }
        doomed.forEach { client.delete(older + it) }
        return doomed.map { older + it } to paths(files.keys - doomed.toSet())
    }

    /**
     * Newest first by version code. A file archived without a known version, code 0, was the current one on a phone
     * that had no record of it, so it is placed by its modified time instead of counting as the oldest.
     */
    private fun newestFirst(archives: List<Archive>, justArchived: List<String>): List<Archive> {
        val (first, rest) = archives.partition { it.name in justArchived }
        val (known, unknown) = rest.partition { it.code > 0 }
        val out = known.sortedWith(compareByDescending<Archive> { it.code }.thenByDescending { it.modified }.thenByDescending { it.name }).toMutableList()
        for (u in unknown.sortedBy { it.modified }) {
            val i = out.indexOfFirst { it.modified <= u.modified }
            if (i < 0) out.add(u) else out.add(i, u)
        }
        return first + out
    }

    /** Removes every staging file of this app, finished or not. Only one upload per app runs at a time. */
    private fun cleanupStaging(req: PublishRequest) {
        val files = client.ls(req.folder, dots = true)?.files?.keys ?: return
        for (name in files) {
            if (!Naming.isStagingFor(name, req.pkg)) continue
            try {
                client.delete(req.folder + name)
            } catch (e: CopypartyException) {
                // A leftover is harmless. The next upload tries again.
            }
        }
    }

    /** Writes a marker, lists it, moves it, searches for it, deletes it. Reports what worked. */
    fun testConnection(): TestReport {
        val notes = mutableListOf<String>()
        val base = remote.baseSegments
        val listing = try {
            client.ls(base, dots = false)
        } catch (e: CopypartyException) {
            if (e.loginRefused) {
                throw AuthFailedException("Login refused (HTTP ${e.code}). Check the password.")
            }
            throw e
        } ?: throw IOException("The destination folder does not exist on the server")
        val perms = listing.perms
        // With write but no read, copyparty still answers the listing, just without any files.
        val read = "read" in perms
        notes += "Server reports: " + perms.joinToString(", ").ifEmpty { "no permissions" }

        val stamp = System.currentTimeMillis()
        val hidden = ".offramp-test-$stamp.txt"
        val visible = "offramp-test-$stamp.txt"
        val tmp = File.createTempFile("offramp-test", ".txt")
        tmp.writeText("APK Offramp connection test $stamp\n")
        val chunks = Up2k.hashFile(tmp)

        var write = false
        var dot = false
        var move = false
        var hashVerify = false
        var delete = false
        var current: String? = null
        try {
            try {
                Up2kUploader(client, remote.maxRequestBytes, pause = pause).upload(base, hidden, tmp, chunks, stamp / 1000) { _, _ -> }
                write = true
                current = hidden
            } catch (e: IOException) {
                notes += "Write: ${e.message}"
            }
            if (write) {
                dot = try {
                    client.ls(base, dots = true)?.files?.containsKey(hidden) == true
                } catch (e: IOException) {
                    false
                }
                if (!dot) notes += "Hidden files are not listed, so staged files are not size-checked and leftovers stay on the server."
                try {
                    client.move(base + hidden, base + visible)
                    move = true
                    current = visible
                } catch (e: IOException) {
                    notes += "Move: ${e.message}"
                }
                if (move) {
                    hashVerify = try {
                        searchFinds(base, visible, chunks, tmp.length())
                    } catch (e: IOException) {
                        false
                    }
                    if (!hashVerify) notes += "Hash search found nothing, so uploads are checked by size. Index the folder (-e2d) to enable hash checks."
                }
                try {
                    current?.let { client.delete(base + it) }
                    delete = true
                    current = null
                } catch (e: IOException) {
                    notes += "Delete: ${e.message}"
                }
            }
        } finally {
            tmp.delete()
        }
        if (current != null) notes += "Left a test file behind: $current"
        return TestReport(read = read, write = write, move = move, delete = delete, dot = dot, hashVerify = hashVerify, notes = notes)
    }

    /**
     * Uploads a throwaway file of the maximum request size in one request, then deletes it.
     * Returns a note if the upload passed but the file could not be deleted.
     */
    fun testRequestSize(): String? {
        val name = ".offramp-size-test-${System.currentTimeMillis()}.bin"
        client.putRaw(remote.baseSegments + name, remote.maxRequestBytes)
        return try {
            client.delete(remote.baseSegments + name)
            null
        } catch (e: CopypartyException) {
            "The test file could not be deleted, so $name is still on the server. ${e.message}"
        }
    }

    private companion object {
        const val OLDER = "older"
    }
}
