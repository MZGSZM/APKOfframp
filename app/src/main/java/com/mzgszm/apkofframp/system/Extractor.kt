package com.mzgszm.apkofframp.system

import android.content.Context
import com.mzgszm.apkofframp.core.Bundler
import com.mzgszm.apkofframp.core.Naming
import com.mzgszm.apkofframp.core.readStoppable
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class UnreadableApkException(message: String) : IOException(message)
class NotEnoughSpaceException(val needed: Long, val free: Long) :
    IOException("Not enough free space: need ${needed / 1_048_576} MiB, have ${free / 1_048_576} MiB")
class VersionChangedException : IOException("The app updated again during the copy")

data class Extracted(
    val dir: File,
    /** The single file to upload: the APK itself, or the .apks bundle. */
    val upload: File,
    val ext: String,
    val sha256: String,
    val certDigest: String?,
)

/**
 * Makes the one file to upload in private cache with plain file reads: a copy of a single APK, or an
 * unmodified .apks bundle written straight from the installed splits. Either needs free space for one copy.
 * Nothing here runs in parallel for the same app; see UploadWorker.
 */
class Extractor(private val context: Context, private val apps: InstalledApps) {

    private fun packageDir(pkg: String) = File(context.cacheDir, "work/$pkg")

    fun workDir(pkg: String, versionCode: Long) = File(packageDir(pkg), versionCode.toString())

    fun cleanup(pkg: String, versionCode: Long) {
        workDir(pkg, versionCode).deleteRecursively()
    }

    fun cleanupAll(pkg: String) {
        packageDir(pkg).deleteRecursively()
    }

    /** Removes work directories for other versions of this package. */
    private fun cleanupOthers(pkg: String, keepVersionCode: Long) {
        packageDir(pkg).listFiles()?.forEach { dir ->
            if (dir.name != keepVersionCode.toString()) dir.deleteRecursively()
        }
    }

    fun extract(snap: InstalledSnapshot): Extracted {
        val sources = listOf(File(snap.sourceDir)) + snap.splitSourceDirs.map(::File)
        for (src in sources) {
            if (!src.canRead()) throw UnreadableApkException("Cannot read ${src.name}: permission denied")
        }
        val total = sources.sumOf { it.length() }
        val ext = Naming.extension(snap.isSplit)
        cleanupOthers(snap.packageName, snap.versionCode)
        val dir = workDir(snap.packageName, snap.versionCode)
        val upload = File(dir, Naming.stableName(snap.packageName, ext))
        val done = File(dir, "done")
        // A finished file from an earlier attempt is reused only if nothing about the install changed. Play can add
        // a split, such as another language, without a new version code.
        val stamp = "${snap.lastUpdateTime} ${sources.joinToString(" ") { "${it.name}:${it.length()}" }}"
        if (!(upload.exists() && done.exists() && done.readText() == stamp)) {
            dir.deleteRecursively()
            dir.mkdirs()
            val free = dir.usableSpace
            val needed = total + SPARE_BYTES
            if (free < needed) throw NotEnoughSpaceException(needed, free)
            try {
                if (snap.isSplit) Bundler.bundle(sources, upload, snap.lastUpdateTime) else copyFile(sources.first(), upload)
            } catch (e: SecurityException) {
                throw UnreadableApkException("Cannot read the install files: ${e.message}")
            }
            // A single APK is checked as copied. For splits the installed base stands in: the bundle holds the same
            // bytes, which the ZIP checksums confirm.
            val info = apps.archiveInfo(if (snap.isSplit) snap.sourceDir else upload.path)
            if (info == null || info.first != snap.packageName || info.second != snap.versionCode) {
                dir.deleteRecursively()
                throw if (changed(snap)) VersionChangedException() else IOException("The copied APK does not match the installed app")
            }
        }

        // If the install changed while copying, the copy is a mix of versions. Start over.
        if (changed(snap)) {
            dir.deleteRecursively()
            throw VersionChangedException()
        }
        val sha = sha256(upload)
        done.writeText(stamp)
        return Extracted(dir, upload, ext, sha, apps.signingDigest(snap.packageName))
    }

    private fun changed(snap: InstalledSnapshot): Boolean {
        val now = apps.snapshot(snap.packageName)
        return now == null || now.versionCode != snap.versionCode || now.lastUpdateTime != snap.lastUpdateTime
    }

    private fun copyFile(src: File, dst: File) {
        src.inputStream().use { input ->
            dst.outputStream().use { out -> input.readStoppable { buf, n -> out.write(buf, 0, n) } }
        }
        if (dst.length() != src.length()) throw IOException("Short copy of ${src.name}")
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> input.readStoppable { buf, n -> md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** ZIP headers, and enough left over that the phone does not run completely full. */
        const val SPARE_BYTES = 32L * 1024 * 1024
    }
}
