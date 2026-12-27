package com.mzgszm.apkofframp.system

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.mzgszm.apkofframp.core.SettingsFile
import com.mzgszm.apkofframp.core.SettingsFileException
import java.io.IOException

/** Reads and writes the file the user picked in Android's file picker, which needs no storage permission. */
object SettingsDocument {

    fun write(context: Context, uri: Uri, text: String) {
        // "wt" empties a file that is already there. With "w" the end of a longer one could stay behind.
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("The file could not be opened")
        try {
            out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        } catch (e: Exception) {
            // Half a file is useless, and there can be passwords in it.
            try { DocumentsContract.deleteDocument(context.contentResolver, uri) } catch (notDeleted: Exception) { e.addSuppressed(notDeleted) }
            throw e
        }
    }

    fun read(context: Context, uri: Uri): String {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("The file could not be opened")
        val bytes = ByteArray(SettingsFile.MAX_BYTES + 1)
        var n = 0
        input.use {
            while (n < bytes.size) {
                val read = it.read(bytes, n, bytes.size - n)
                if (read < 0) break
                n += read
            }
        }
        if (n > SettingsFile.MAX_BYTES) throw SettingsFileException("This file is too large to be an APK Offramp settings file.")
        return String(bytes, 0, n, Charsets.UTF_8)
    }
}
