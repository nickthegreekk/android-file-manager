package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import com.nikosm.filemanager.fs.listRecursive
import com.nikosm.filemanager.ui.formatBytes
import com.nikosm.filemanager.transfer.TransferService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A file or folder on some storage, as held on the clipboard. */
data class ClipEntry(val storageId: String, val path: FsPath)

/** What Paste does when a name already exists in the destination folder. */
enum class CopyConflict {
    /** Keep the existing file and give the new copy a " (2)" number. */
    KEEP_BOTH,
    /** Overwrite the existing file with the new copy. */
    REPLACE,
    /** Leave the existing file alone and do not copy that entry. */
    SKIP,
}

/** In-memory clipboard shared by every browser tab (gone when the process dies). */
object FileClipboard {
    val items = mutableStateListOf<ClipEntry>()
    /** True when the entries were cut: Paste moves them (copies, then removes the source). */
    var cut by mutableStateOf(false)

    /** Bumped on every put()/clear(): a late [remove] from a transfer only applies to the same generation. */
    @Volatile
    var generation: Int = 0
        private set

    fun put(entries: List<ClipEntry>, cut: Boolean = false) {
        generation++
        items.clear()
        items.addAll(entries)
        this.cut = cut
    }
    fun clear() {
        generation++
        items.clear()
        cut = false
    }

    /**
     * Drops one entry (after a moved item left its source behind): a partial move keeps only what
     * stayed. [expectedGeneration] is the clipboard generation when the move started — if the user
     * put something else on the clipboard since, this is a no-op.
     */
    fun remove(entry: ClipEntry, expectedGeneration: Int = generation) {
        if (generation != expectedGeneration) return
        items.remove(entry)
        if (items.isEmpty()) cut = false
    }
}

data class CopyProgress(
    val running: Boolean,
    val currentName: String = "",
    val doneBytes: Long = 0L,
    val totalBytes: Long = 0L,
    /** Smoothed transfer rate in bytes per second; 0 until the first sample. */
    val speedBytesPerSec: Long = 0L,
    val finished: String? = null,
    val failed: Boolean = false,
    /** The run was a move (cut, then Paste). */
    val moved: Boolean = false,
    /** A successful move of every entry: the clipboard should be emptied. */
    val clearClip: Boolean = false,
)

/**
 * Copies (or, with [start]'s move flag, moves) clipboard entries from any storage to any other
 * (local, SMB, SFTP, volumes). Runs in its own scope, so switching tabs or going back does not
 * cancel it. Files are written to "name.part" next to the target and renamed into place when
 * complete — the same commit rule the sync engine uses. A name already present in the target
 * folder gets " (2)", " (3)", … A move is a copy followed by deleting the source entry once every
 * file of the entry is in place: a failed copy never loses the source.
 */
object FileCopier {
    private val _state = MutableStateFlow<CopyProgress?>(null)
    val state: StateFlow<CopyProgress?> = _state
    private val _finished = MutableSharedFlow<CopyProgress>(extraBufferCapacity = 16)

    /**
     * One event per finished copy/move (success, failure or cancel). Unlike [state] this is not
     * conflated with later nulls — a listener anywhere in the app (e.g. the vault "remove the
     * originals?" question) gets every finish exactly once, whichever screen is showing.
     */
    val finished: SharedFlow<CopyProgress> = _finished

    private fun publishFinal(p: CopyProgress) {
        _state.value = p
        _finished.tryEmit(p)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    val busy: Boolean get() = job?.isActive == true

    private val _vaultTransfer = MutableStateFlow(false)

    /** True while the running copy/move reads from or writes to the vault (locking waits for it). */
    val vaultTransfer: StateFlow<Boolean> = _vaultTransfer
    private var appContext: Context? = null

    private val _hidden = MutableStateFlow(false)

    /** True while the user pressed "Hide" on the progress banner; the copy keeps running. */
    val hidden: StateFlow<Boolean> = _hidden

    fun hide() {
        _hidden.value = true
    }

    /** Cancels the running copy/move; unfinished ".part" files are removed, a cut's source stays. */
    fun cancel() {
        job?.cancel()
    }

    fun clear() {
        if (!busy) {
            _state.value = null
            _hidden.value = false
            appContext?.let { TransferService.cancelNotification(it) }
        }
    }

    fun start(
        context: Context,
        entries: List<ClipEntry>,
        destStorageId: String,
        destDir: FsPath,
        move: Boolean = false,
        onConflict: CopyConflict = CopyConflict.KEEP_BOTH,
    ) {
        if (entries.isEmpty() || busy) return
        val app = context.applicationContext
        appContext = app
        _vaultTransfer.value = destStorageId == FsFactory.STORAGE_VAULT ||
            entries.any { it.storageId == FsFactory.STORAGE_VAULT }
        _hidden.value = false
        _state.value = CopyProgress(running = true, moved = move)
        TransferService.start(app)
        job = scope.launch {
            val errors = ArrayList<String>()
            val c = CopyCounters()
            var current = ""
            var skipped = 0
            var conflictsSkipped = 0
            fun emit() {
                val now = System.currentTimeMillis()
                c.lastEmit = now
                c.sample(now)
                _state.value = CopyProgress(true, current, c.done, c.total, moved = move, speedBytesPerSec = c.speed)
            }
            // Private connections for this run: the shared FsSessions entry may be in use by a
            // listing or a thumbnail, and a backend session should not serve both at once.
            val opened = HashMap<String, Fs>()
            val store = AppStore(app)
            suspend fun fsFor(storageId: String): Fs {
                opened[storageId]?.let { return it }
                val fresh = FsFactory.openPrivate(app, store, storageId)
                    ?: error(Tr.t("storage not available"))
                opened[storageId] = fresh
                return fresh
            }
            try {
                val dstFs = fsFor(destStorageId)
                // If the folder cannot be listed, never assume it is empty: names are then probed
                // with stat() one by one so an existing file cannot be overwritten by accident.
                val existing: MutableSet<String>? = try {
                    dstFs.list(destDir).map { it.path.name }.toMutableSet()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                // The clipboard generation for the whole run: a late remove from a move must not
                // touch a clipboard the user replaced while the transfer was running.
                val clipGen = FileClipboard.generation
                for (entry in entries) {
                    try {
                        val srcFs = fsFor(entry.storageId)
                        val top = srcFs.stat(entry.path)
                        if (entry.storageId == destStorageId && entry.path.parent == destDir) {
                            // Same folder: a move has nothing to do, and REPLACE/SKIP would target the
                            // source itself (deleting it as the "old" destination). Only Keep both
                            // (a numbered copy next to the original) makes sense here.
                            if (move || onConflict != CopyConflict.KEEP_BOTH) {
                                skipped++
                                continue
                            }
                        }
                        if (top.isDirectory && entry.storageId == destStorageId &&
                            destDir.relativeTo(entry.path) != null
                        ) {
                            errors += "${entry.path.name}: cannot copy a folder into itself"
                            continue
                        }
                        val srcName = entry.path.name
                        // A clash is a name already present in the target folder. When the folder
                        // could not be listed, each name is probed with stat() instead of guessed.
                        val targetExists: Boolean = if (existing != null) {
                            srcName in existing
                        } else {
                            pathExists(dstFs, destDir.child(srcName))
                        }
                        if (targetExists && onConflict == CopyConflict.SKIP) {
                            conflictsSkipped++
                            continue
                        }
                        if (top.isDirectory) {
                            val walked = srcFs.listRecursive(entry.path)
                            if (walked.failures.isNotEmpty()) {
                                val bad = walked.failures.first()
                                errors += "${entry.path.name}: cannot list ${bad.path.name}: ${bad.error.message ?: bad.error::class.simpleName}"
                                continue
                            }
                            c.total += walked.files.sumOf { it.size }
                        } else {
                            c.total += top.size
                        }
                        val dstName = if (existing != null) {
                            if (targetExists && onConflict == CopyConflict.REPLACE) {
                                srcName
                            } else {
                                uniqueName(srcName, existing).also { existing.add(it) }
                            }
                        } else {
                            if (targetExists && onConflict == CopyConflict.REPLACE) {
                                srcName
                            } else {
                                var candidate = srcName
                                var i = 2
                                while (pathExists(dstFs, destDir.child(candidate))) {
                                    val dot = srcName.lastIndexOf('.')
                                    val base = if (dot > 0) srcName.substring(0, dot) else srcName
                                    val ext = if (dot > 0) srcName.substring(dot) else ""
                                    candidate = "$base ($i)$ext"
                                    i++
                                }
                                candidate
                            }
                        }
                        current = entry.path.name
                        emit()
                        val dstPath = destDir.child(dstName)
                        // REPLACE: a same-type file is replaced by copyTree's atomic .part→rename; a
                        // type swap (folder ↔ file) needs the old target moved aside first. The old
                        // target is never deleted up front: it is put back if the copy fails.
                        var aside: FsPath? = null
                        if (targetExists && onConflict == CopyConflict.REPLACE) {
                            val dstStat = try {
                                dstFs.stat(dstPath)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                            if (dstStat != null && dstStat.isDirectory != top.isDirectory) {
                                // With no listing (existing == null) probe each candidate name with stat.
                                var backupName = ".$dstName.afm-old"
                                if (existing != null) {
                                    backupName = uniqueName(backupName, existing)
                                } else if (pathExists(dstFs, destDir.child(backupName))) {
                                    var i = 2
                                    while (pathExists(dstFs, destDir.child(".$dstName.afm-old ($i)"))) i++
                                    backupName = ".$dstName.afm-old ($i)"
                                }
                                val backup = destDir.child(backupName)
                                try {
                                    dstFs.rename(dstPath, backup, replace = false)
                                    aside = backup
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    errors += "${entry.path.name}: ${e.message ?: e::class.simpleName}"
                                    continue
                                }
                            }
                        }
                        try {
                            copyTree(srcFs, entry.path, dstFs, dstPath, top.isDirectory, c) { name ->
                                current = name
                                emit()
                            }
                        } catch (e: Exception) {
                            if (aside != null) {
                                withContext(NonCancellable) {
                                    runCatching {
                                        dstFs.delete(dstPath, recursive = true)
                                        dstFs.rename(aside, dstPath, replace = true)
                                    }
                                }
                            }
                            throw e
                        }
                        if (aside != null) runCatching { dstFs.delete(aside, recursive = true) }
                        if (move) {
                            // The copy is committed (renamed into place); only now drop the source.
                            try {
                                srcFs.delete(entry.path, recursive = top.isDirectory)
                                // Only the entries still to move stay on the clipboard. FileClipboard is
                                // Compose snapshot state: update it on the main thread, not on IO.
                                android.os.Handler(android.os.Looper.getMainLooper()).post { FileClipboard.remove(entry, clipGen) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                errors += "${entry.path.name}: copied, but the original could not be removed " +
                                    "(${e.message ?: e::class.simpleName})"
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors += "${entry.path.name}: ${e.message ?: e::class.simpleName}"
                    }
                }
                val verb = if (move) Tr.t("Moved") else Tr.t("Copied")
                publishFinal(CopyProgress(
                    running = false,
                    moved = move,
                    doneBytes = c.done,
                    totalBytes = c.total,
                    finished = when {
                        errors.isEmpty() && skipped == entries.size ->
                            Tr.t("Nothing to move — already in this folder")
                        errors.isEmpty() && conflictsSkipped > 0 ->
                            "$verb ${c.files} file${if (c.files == 1) "" else "s"} (${formatBytes(c.done)}) · $conflictsSkipped already existed, skipped"
                        errors.isEmpty() ->
                            "$verb ${c.files} file${if (c.files == 1) "" else "s"} (${formatBytes(c.done)})"
                        else ->
                            "$verb ${c.files} file(s), ${errors.size} failed — ${errors.first()}"
                    },
                    failed = errors.isNotEmpty(),
                    clearClip = move && errors.isEmpty() && skipped == 0 && conflictsSkipped == 0,
                ))
            } catch (e: CancellationException) {
                publishFinal(CopyProgress(
                    running = false,
                    moved = move,
                    doneBytes = c.done,
                    totalBytes = c.total,
                    finished = if (move) Tr.t("Move cancelled") else Tr.t("Copy cancelled"),
                    failed = true,
                ))
                throw e
            } catch (e: Exception) {
                publishFinal(CopyProgress(
                    running = false,
                    moved = move,
                    finished = "${if (move) "Move" else "Copy"} failed: ${e.message ?: e::class.simpleName}",
                    failed = true,
                ))
            } finally {
                _vaultTransfer.value = false
                for (f in opened.values) FsFactory.close(f)
                // A lock asked for while this (vault) transfer was running happens now that it ended.
                com.nikosm.filemanager.vault.VaultManager.onVaultTransferFinished()
            }
        }
    }
}

private class CopyCounters {
    var total = 0L
    var done = 0L
    var files = 0
    var lastEmit = 0L
    var speed = 0L
    private var lastTime = 0L
    private var lastBytes = 0L

    /**
     * Recomputes the transfer rate from the bytes copied since the previous sample (at most every
     * 250 ms) and smooths it (2/3 old, 1/3 new) so the shown figure does not jump chunk to chunk.
     */
    fun sample(now: Long) {
        if (lastTime == 0L) {
            lastTime = now
            lastBytes = done
            return
        }
        val dt = now - lastTime
        if (dt < 250L) return
        val inst = ((done - lastBytes) * 1000L) / dt
        speed = if (speed == 0L) inst else (speed * 2 + inst) / 3
        lastTime = now
        lastBytes = done
    }
}

private suspend fun pathExists(fs: Fs, path: FsPath): Boolean = try {
    fs.stat(path)
    true
} catch (e: FsException.NotFound) {
    false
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
    currentCoroutineContext().ensureActive()
    if (isDir) {
        try {
            dstFs.createDirectory(dst)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Replacing an existing folder: createDirectory may refuse, but the folder is there
            // and the children are still copied into it.
            if (!pathExists(dstFs, dst)) throw e
        }
        for (child in srcFs.list(src)) {
            currentCoroutineContext().ensureActive()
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
                    currentCoroutineContext().ensureActive()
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
        // The part file must go even when we were cancelled (cancelled coroutines cannot suspend).
        withContext(NonCancellable) { runCatching { dstFs.delete(part) } }
        throw e
    }
    try {
        dstFs.setMtime(dst, srcFs.stat(src).mtimeMillis)
    } catch (e: Exception) {
        // mtime is a nicety, not part of the copy
    }
    c.files++
}
