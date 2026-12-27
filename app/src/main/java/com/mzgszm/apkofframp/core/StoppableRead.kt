package com.mzgszm.apkofframp.core

import java.io.InputStream
import java.io.InterruptedIOException

/**
 * Reads the stream to the end in blocks, and gives up when the thread is interrupted.
 * WorkManager stops a job by interrupting it, and hashing or copying a large game takes minutes.
 */
fun InputStream.readStoppable(bufferSize: Int = 256 * 1024, onBlock: (ByteArray, Int) -> Unit) {
    val buf = ByteArray(bufferSize)
    while (true) {
        stopIfInterrupted()
        val n = read(buf)
        if (n < 0) return
        onBlock(buf, n)
    }
}

fun stopIfInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Stopped")
}
