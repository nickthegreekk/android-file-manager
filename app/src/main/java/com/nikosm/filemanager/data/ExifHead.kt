package com.nikosm.filemanager.data

import android.media.ExifInterface
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * EXIF lives at the start of a JPEG / PNG / WebP (the APP1 header). ExifInterface(InputStream)
 * pulls the whole stream, which over SMB/SFTP means downloading the entire photo just to read its
 * orientation or date — so only the first [LIMIT] bytes are read and parsed from memory.
 */
internal object ExifHead {
    const val LIMIT = 256 * 1024

    suspend fun read(fs: Fs, path: FsPath, size: Long = -1L): ExifInterface? {
        val want = if (size in 1 until LIMIT) size.toInt() else LIMIT
        val head = fs.openRead(path).use { readUpTo(it, want) } ?: return null
        return ExifInterface(ByteArrayInputStream(head))
    }

    private fun readUpTo(input: InputStream, max: Int): ByteArray? {
        val buf = ByteArray(max)
        var filled = 0
        while (filled < max) {
            val n = input.read(buf, filled, max - filled)
            if (n <= 0) break
            filled += n
        }
        return when {
            filled <= 0 -> null
            filled == max -> buf
            else -> buf.copyOf(filled)
        }
    }
}
