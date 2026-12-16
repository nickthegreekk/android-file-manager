package com.nikosm.filemanager.data

import android.content.Context
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.WriteMode
import com.nikosm.filemanager.fs.listRecursive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Creates zip archives in the same folder as the files they compress. */
object Compressor {
    data class Result(val archive: FsPath, val files: Int, val bytes: Long)

    /**
     * Zips [src] (a file, or a folder with everything inside it) into a new .zip next to it on
     * [storageId]. Never overwrites: an existing name gets " (2)", " (3)", … . The archive is
     * written as "<name>.zip.part" and renamed into place when complete (the copier's rule), and
     * the .part is removed if anything fails or is cancelled.
     */
    suspend fun zip(context: Context, storageId: String, src: FsPath): Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val store = AppStore(app)
        val fs = FsFactory.openPrivate(app, store, storageId)
            ?: error("storage not available")
        try {
            zipOn(fs, src)
        } finally {
            FsFactory.close(fs)
        }
    }

    /** Zips [src] on an already open [fs]; the caller owns (and closes) [fs]. */
    suspend fun zipOn(fs: Fs, src: FsPath): Result = withContext(Dispatchers.IO) {
        val top = fs.stat(src)
        val parent = src.parent ?: FsPath.Root
        val base = if (top.isDirectory) src.name
        else src.name.substringBeforeLast('.', src.name).ifEmpty { src.name }
        val archive = parent.child(uniqueZipName(fs, parent, base))
        val part = parent.child(".${archive.name}.part")
        var files = 0
        var bytes = 0L
        try {
            val raw = fs.openWrite(part, WriteMode.Truncate)
            var zipOut: ZipOutputStream? = null
            try {
                val zip = ZipOutputStream(BufferedOutputStream(raw, 64 * 1024))
                zipOut = zip
                if (top.isDirectory) {
                    val contained = fs.listRecursive(src).files
                    if (contained.isEmpty()) {
                        val dirEntry = ZipEntry(src.name + "/")
                        dirEntry.time = top.mtimeMillis
                        zip.putNextEntry(dirEntry)
                        zip.closeEntry()
                    }
                    for (st in contained) {
                        val rel = st.path.relativeTo(parent) ?: continue
                        val name = rel.segments.joinToString("/")
                        bytes += addFile(fs, zip, st, name)
                        files++
                    }
                } else {
                    bytes += addFile(fs, zip, top, top.path.name)
                    files = 1
                }
                zip.finish()
            } finally {
                runCatching { zipOut?.close() ?: raw.close() }
            }
            fs.rename(part, archive, replace = false)
            Result(archive, files, bytes)
        } finally {
            // Gone after a successful rename; on failure or cancellation the .part must not stay.
            withContext(NonCancellable) { runCatching { fs.delete(part) } }
        }
    }

    private suspend fun addFile(fs: Fs, zip: ZipOutputStream, stat: FsStat, name: String): Long {
        val entry = ZipEntry(name)
        entry.time = stat.mtimeMillis
        zip.putNextEntry(entry)
        var written = 0L
        fs.openRead(stat.path).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                zip.write(buf, 0, n)
                written += n
            }
        }
        zip.closeEntry()
        return written
    }

    private suspend fun uniqueZipName(fs: Fs, dir: FsPath, base: String): String {
        var candidate = "$base.zip"
        var i = 2
        while (true) {
            val exists = try {
                fs.stat(dir.child(candidate))
                true
            } catch (e: FsException.NotFound) {
                false
            }
            if (!exists) return candidate
            candidate = "$base ($i).zip"
            i++
        }
    }
}
