package com.nikosm.filemanager.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import com.nikosm.filemanager.fs.listRecursive
import com.nikosm.filemanager.ui.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** A file or folder on some storage, as held on the clipboard. */
data class ClipEntry(val storageId: String, val path: FsPath)

/** In-memory clipboard shared by every browser tab (gone when the process dies). */
object FileClipboard {
    val items = mutableStateListOf<ClipEntry>()
    fun put(entries: List<ClipEntry>) {
        items.clear()
        items.addAll(entries)
    }
    fun clear() = items.clear()
}

data class CopyProgress(
    val running: Boolean,
    val currentName: String = "",
    val doneBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val finished: String? = null,
    val failed: Boolean = false,
)

/**
 * Copies clipboard entries from any storage to any other (local, SMB, SFTP, volumes). Runs in its
 * own scope, so switching tabs or going back does not cancel it. Files are written to
 * "name.part" next to the target and renamed into place when complete — the same commit rule the
 * sync engine uses. A name already present in the target folder gets " (2)", " (3)", …
 */
object FileCopier {
    private val _state = MutableStateFlow<CopyProgress?>(null)
    val state: StateFlow<CopyProgress?> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    val busy: Boolean get() = job?.isActive == true

    fun clear() {
        if (!busy) _state.value = null
    }

    fun start(context: Context, entries: List<ClipEntry>, destStorageId: String, destDir: FsPath) {
        if (entries.isEmpty() || busy) return
        val app = context.applicationContext
        _state.value = CopyProgress(running = true)
        job = scope.launch {
            val errors = ArrayList<String>()
            val c = CopyCounters()
            var current = ""
            fun emit() {
                c.lastEmit = System.currentTimeMillis()
                _state.value = CopyProgress(true, current, c.done, c.total)
            }
            try {
                val store = AppStore(app)
                val dstFs = FsFactory.resolve(app, store, destStorageId)
                    ?: error("destination storage not available")
                val existing = try {
                    dstFs.list(destDir).map { it.path.name }.toMutableSet()
                } catch (e: Exception) {
                    mutableSetOf<String>()
                }
                for (entry in entries) {
                    try {
                        val srcFs = FsFactory.resolve(app, store, entry.storageId)
                            ?: error("source storage not available")
                        val top = srcFs.stat(entry.path)
                        if (top.isDirectory && entry.storageId == destStorageId &&
                            destDir.relativeTo(entry.path) != null
                        ) {
                            errors += "${entry.path.name}: cannot copy a folder into itself"
                            continue
                        }
                        if (top.isDirectory) {
                            c.total += srcFs.listRecursive(entry.path).files.sumOf { it.size }
                        } else {
                            c.total += top.size
                        }
                        val dstName = uniqueName(entry.path.name, existing)
                        existing.add(dstName)
                        current = entry.path.name
                        emit()
                        copyTree(srcFs, entry.path, dstFs, destDir.child(dstName), top.isDirectory, c) { name ->
                            current = name
                            emit()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors += "${entry.path.name}: ${e.message ?: e::class.simpleName}"
                    }
                }
                _state.value = CopyProgress(
                    running = false,
                    doneBytes = c.done,
                    totalBytes = c.total,
                    finished = if (errors.isEmpty()) {
                        "Copied ${c.files} file${if (c.files == 1) "" else "s"} (${formatBytes(c.done)})"
                    } else {
                        "Copied ${c.files} file(s), ${errors.size} failed — ${errors.first()}"
                    },
                    failed = errors.isNotEmpty(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = CopyProgress(
                    running = false,
                    finished = "Copy failed: ${e.message ?: e::class.simpleName}",
                    failed = true,
                )
            }
        }
    }
}

private class CopyCounters {
    var total = 0L
    var done = 0L
    var files = 0
    var lastEmit = 0L
}

private fun uniqueName(name: String, existing: Set<String>): String {
    if (name !in existing) return name
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var i = 2
    while (true) {
        val candidate = "$base ($i)$ext"
        if (candidate !in existing) return candidate
        i++
    }
}

private suspend fun copyTree(
    srcFs: Fs,
    src: FsPath,
    dstFs: Fs,
    dst: FsPath,
    isDir: Boolean,
    c: CopyCounters,
    onName: (String) -> Unit,
) {
    if (isDir) {
        dstFs.createDirectory(dst)
        for (child in srcFs.list(src)) {
            copyTree(srcFs, child.path, dstFs, dst.child(child.path.name), child.isDirectory, c, onName)
        }
        return
    }
    onName(src.name)
    val parent = dst.parent ?: return
    val part = parent.child(dst.name + ".part")
    try {
        srcFs.openRead(src).use { input ->
            dstFs.openWrite(part, WriteMode.Truncate).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    c.done += n
                    val now = System.currentTimeMillis()
                    if (now - c.lastEmit > 120) {
                        c.lastEmit = now
                        onName(src.name)
                    }
                }
            }
        }
        dstFs.rename(part, dst, replace = true)
    } catch (e: Exception) {
        runCatching { dstFs.delete(part) }
        throw e
    }
    try {
        dstFs.setMtime(dst, srcFs.stat(src).mtimeMillis)
    } catch (e: Exception) {
        // mtime is a nicety, not part of the copy
    }
    c.files++
}
