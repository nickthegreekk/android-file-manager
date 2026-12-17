package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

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
     * Zips [sources] (files and/or folders, all expected in one folder) into a new .zip next to
     * them on [storageId]. [archiveName] overrides the automatic name ([single]: the entry's name
     * or a folder's name; several: "archive"). Never overwrites: an existing name gets " (2)", …
     * The archive is written as "<name>.zip.part" and renamed into place when complete, and the
     * .part is removed if anything fails or is cancelled.
     */
    suspend fun zip(
        context: Context,
        storageId: String,
        sources: List<FsPath>,
        archiveName: String? = null,
    ): Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val store = AppStore(app)
        val fs = FsFactory.openPrivate(app, store, storageId)
            ?: error(Tr.t("storage not available"))
        try {
            zipManyOn(fs, sources, archiveName)
        } finally {
            FsFactory.close(fs)
        }
    }

    /** Zips the single entry [src] on an already open [fs]; the caller owns (and closes) [fs]. */
    suspend fun zipOn(fs: Fs, src: FsPath): Result = zipManyOn(fs, listOf(src), null)

    suspend fun zipManyOn(fs: Fs, sources: List<FsPath>, wantedName: String? = null): Result = withContext(Dispatchers.IO) {
        require(sources.isNotEmpty()) { "nothing to compress" }
        val stats = sources.map { fs.stat(it) }
        val parent = sources.first().parent ?: FsPath.Root
        val base = when {
            wantedName != null -> archiveBase(wantedName)
            stats.size > 1 -> "archive"
            else -> {
                val top = stats[0]
                val src = sources[0]
                if (top.isDirectory) src.name else src.name.substringBeforeLast('.', src.name).ifEmpty { src.name }
            }
        }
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
                for (st in stats) {
                    if (st.isDirectory) {
                        val contained = fs.listRecursive(st.path).files
                        if (contained.isEmpty()) {
                            val dirEntry = ZipEntry(st.path.name + "/")
                            dirEntry.time = st.mtimeMillis
                            zip.putNextEntry(dirEntry)
                            zip.closeEntry()
                        }
                        for (f in contained) {
                            val rel = f.path.relativeTo(parent) ?: continue
                            val name = rel.segments.joinToString("/")
                            bytes += addFile(fs, zip, f, name)
                            files++
                        }
                    } else {
                        val rel = st.path.relativeTo(parent) ?: st.path
                        val name = rel.segments.joinToString("/")
                        bytes += addFile(fs, zip, st, name)
                        files++
                    }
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

    /** The archive name without a trailing ".zip"; refuses anything that is not a plain file name. */
    private fun archiveBase(wanted: String): String {
        val n = wanted.trim().let { if (it.lowercase().endsWith(".zip")) it.dropLast(4) else it }.trim()
        if (n.isEmpty() || '/' in n || '\\' in n || n == "." || n == "..") error(Tr.t("Invalid archive name"))
        return n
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
