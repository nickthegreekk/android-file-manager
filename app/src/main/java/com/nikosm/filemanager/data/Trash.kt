package com.nikosm.filemanager.data

import android.content.Context
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The app's Trash can. Deleting while [Prefs.useTrash] is on copies the item into
 * `filesDir/trash/<id>` (a file, or a folder tree) and only then removes the original; a row in
 * the `trash` table remembers the name and where it came from. Restore copies it back to that
 * place (a taken name becomes "name (2).ext") and drops the trash copy.
 *
 * It works for any storage (local, SMB, SFTP, volume) because both directions go through [Fs].
 */
object Trash {

    fun dir(context: Context): File = File(context.applicationContext.filesDir, "trash").apply { mkdirs() }

    fun itemFile(context: Context, id: String): File = File(dir(context), id)

    /**
     * Moves [paths] of [storageId] to the trash. Each item is copied fully and committed before
     * its original is deleted; a failure deletes the half-made trash copy and is reported while
     * the other items still go through. returns the number moved, or failure.
     */
    suspend fun move(
        context: Context,
        storageId: String,
        storageName: String,
        paths: List<FsPath>,
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val app = context.applicationContext
            val store = AppStore(app)
            val fs = FsFactory.resolve(app, store, storageId)
                ?: return@withContext Result.failure(IllegalStateException("Storage not available"))
            var moved = 0
            var lastError: Exception? = null
            for (path in paths) {
                try {
                    val stat = fs.stat(path)
                    val id = UUID.randomUUID().toString()
                    val dest = itemFile(app, id)
                    try {
                        copyToLocal(fs, path, dest, stat.isDirectory)
                        fs.delete(path, recursive = stat.isDirectory)
                    } catch (e: CancellationException) {
                        runCatching { dest.deleteRecursively() }
                        throw e
                    } catch (e: Exception) {
                        runCatching { dest.deleteRecursively() }
                        throw e
                    }
                    store.addTrashEntry(
                        TrashEntry(
                            id = id,
                            name = path.name,
                            storageId = storageId,
                            storageName = storageName,
                            originalPath = path.toString(),
                            isDirectory = stat.isDirectory,
                            size = if (stat.isDirectory) localSize(dest) else stat.size,
                            deletedAt = System.currentTimeMillis(),
                        ),
                    )
                    moved++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
            }
            if (lastError != null) {
                // A partial move reports the failure: the moved items are in the Trash, the rest
                // stayed; the caller shows the message instead of silently treating it as done.
                val e = lastError!!
                Result.failure(
                    IOException(
                        if (moved > 0) "Moved $moved item(s), then failed: ${e.message ?: e::class.simpleName}"
                        else (e.message ?: e::class.simpleName ?: "move failed"),
                        e,
                    ),
                )
            } else {
                Result.success(moved)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Copies a trashed item back to where it came from. */
    suspend fun restore(context: Context, entry: TrashEntry): Result<FsPath> = withContext(Dispatchers.IO) {
        try {
            val app = context.applicationContext
            val store = AppStore(app)
            val source = itemFile(app, entry.id)
            if (!source.exists()) {
                return@withContext Result.failure(IllegalStateException("The trashed copy is missing"))
            }
            val fs = FsFactory.resolve(app, store, entry.storageId)
                ?: return@withContext Result.failure(IllegalStateException("Storage \"${entry.storageName}\" is not available"))
            val original = FsPath.of(entry.originalPath)
            val parent = original.parent ?: FsPath.Root
            // If the folder cannot be listed, restore fails instead of guessing it is empty
            // (an existing file of the same name would otherwise be overwritten).
            val existing = fs.list(parent).map { it.path.name }.toMutableSet()
            var name = original.name
            if (name in existing) {
                val dot = name.lastIndexOf('.')
                val base = if (dot > 0) name.substring(0, dot) else name
                val ext = if (dot > 0) name.substring(dot) else ""
                var i = 2
                while (true) {
                    val candidate = "$base ($i)$ext"
                    if (candidate !in existing) {
                        name = candidate
                        break
                    }
                    i++
                }
            }
            val target = parent.child(name)
            copyToFs(fs, source, target)
            source.deleteRecursively()
            store.deleteTrashEntry(entry.id)
            Result.success(target)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteForever(context: Context, entry: TrashEntry) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        itemFile(app, entry.id).deleteRecursively()
        AppStore(app).deleteTrashEntry(entry.id)
        Unit
    }

    suspend fun empty(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val store = AppStore(app)
        for (entry in store.trashEntries()) itemFile(app, entry.id).deleteRecursively()
        dir(app).listFiles()?.forEach { it.deleteRecursively() }
        store.clearTrashEntries()
        Unit
    }

    private suspend fun copyToLocal(fs: Fs, src: FsPath, dest: File, isDir: Boolean) {
        if (isDir) {
            dest.mkdirs()
            for (child in fs.list(src)) {
                copyToLocal(fs, child.path, File(dest, child.path.name), child.isDirectory)
            }
        } else {
            dest.parentFile?.mkdirs()
            val part = File(dest.parentFile, dest.name + ".part")
            fs.openRead(src).use { input -> part.outputStream().use { input.copyTo(it) } }
            if (!part.renameTo(dest)) {
                part.delete()
                throw IOException("could not commit ${dest.name}")
            }
        }
    }

    private suspend fun copyToFs(fs: Fs, src: File, dst: FsPath) {
        if (src.isDirectory) {
            fs.createDirectory(dst)
            for (child in src.listFiles().orEmpty()) {
                copyToFs(fs, child, dst.child(child.name))
            }
        } else {
            val parent = dst.parent ?: FsPath.Root
            val part = parent.child(dst.name + ".part")
            try {
                src.inputStream().use { input -> fs.openWrite(part, WriteMode.Truncate).use { input.copyTo(it) } }
                fs.rename(part, dst, replace = false)
            } catch (e: Exception) {
                runCatching { fs.delete(part) }
                throw e
            }
        }
    }

    private fun localSize(file: File): Long =
        if (file.isDirectory) file.listFiles()?.sumOf { localSize(it) } ?: 0L else file.length()
}
