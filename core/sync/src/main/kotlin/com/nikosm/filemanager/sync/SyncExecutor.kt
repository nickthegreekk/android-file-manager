package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.WriteMode
import com.nikosm.filemanager.fs.listRecursive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Told about each step, so a screen can show progress without the engine knowing about screens. */
interface SyncListener {
    fun onAction(action: SyncAction) {}
    fun onProgress(path: FsPath, done: Long, total: Long) {}
    fun onConflict(path: FsPath, keptAs: FsPath) {}
}

/**
 * What one run did. [aborted] is set only for a refusal to start; per-file problems land in
 * [failures] and the run carries on with the rest.
 */
data class SyncReport(
    val actions: List<SyncAction>,
    val transferredFiles: Int,
    val transferredBytes: Long,
    val conflicts: List<FsPath>,
    val failures: List<Failure>,
    val aborted: String? = null,
) {
    data class Failure(val path: FsPath, val error: Throwable)

    val isComplete: Boolean get() = aborted == null && failures.isEmpty()
}

/**
 * Turns a [SyncPlanner] plan into transfers.
 *
 * Three properties are worth stating, because they are what makes this safe to point at a real
 * folder rather than a test one:
 *
 * 1. **A listing gap aborts the run.** If either side could not be read completely, nothing is
 *    executed — an unreadable directory must never look like "these files were deleted".
 * 2. **The `.part` file is the journal.** A transfer writes `<name>.part` next to its target and
 *    renames it into place only when complete. If the process dies, the leftover `.part` *is* the
 *    resume offset: no separate journal to corrupt, and the target never exists half-written.
 * 3. **Conflicts keep both files, on both sides.** The server's version is renamed aside, the local
 *    version takes the canonical name, and the kept copy is brought down — so after the run each
 *    side holds both versions and the next run is a no-op.
 */
class SyncExecutor(
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun run(
        pair: SyncPair,
        index: SyncIndex,
        listener: SyncListener = object : SyncListener {},
    ): SyncReport {
        val localWalk = pair.local.listRecursive(pair.localRoot, ::isPartial)
        val remoteWalk = pair.remote.listRecursive(pair.remoteRoot, ::isPartial)

        val unreadable = localWalk.failures.firstOrNull() ?: remoteWalk.failures.firstOrNull()
        if (unreadable != null) {
            return SyncReport(
                actions = emptyList(),
                transferredFiles = 0,
                transferredBytes = 0,
                conflicts = emptyList(),
                failures = listOf(SyncReport.Failure(unreadable.path, unreadable.error)),
                aborted = "could not list ${unreadable.path}: ${unreadable.error.message}",
            )
        }

        val localStats = localWalk.files.relativeTo(pair.localRoot)
        val remoteStats = remoteWalk.files.relativeTo(pair.remoteRoot)

        val actions = SyncPlanner(pair.mode, pair.propagateDeletes).plan(
            local = localStats.map { (relative, stat) -> stat.toEntry(relative) },
            remote = remoteStats.map { (relative, stat) -> stat.toEntry(relative) },
            index = index.entries(),
        )

        var files = 0
        var bytes = 0L
        val conflicts = ArrayList<FsPath>()
        val failures = ArrayList<SyncReport.Failure>()

        for (action in actions) {
            listener.onAction(action)
            try {
                when (action) {
                    is SyncAction.Upload -> {
                        val source = localStats[action.path]
                            ?: throw IllegalStateException("planned an upload of ${action.path} with no local entry")
                        bytes += transfer(
                            from = pair.local,
                            fromPath = action.path.under(pair.localRoot),
                            to = pair.remote,
                            toPath = action.path.under(pair.remoteRoot),
                            size = source.size,
                            mtimeMillis = source.mtimeMillis,
                            relative = action.path,
                            listener = listener,
                        )
                        files++
                        index.upsert(snapshot(pair, action.path))
                    }

                    is SyncAction.Download -> {
                        val source = remoteStats[action.path]
                            ?: throw IllegalStateException("planned a download of ${action.path} with no remote entry")
                        bytes += transfer(
                            from = pair.remote,
                            fromPath = action.path.under(pair.remoteRoot),
                            to = pair.local,
                            toPath = action.path.under(pair.localRoot),
                            size = source.size,
                            mtimeMillis = source.mtimeMillis,
                            relative = action.path,
                            listener = listener,
                        )
                        files++
                        index.upsert(snapshot(pair, action.path))
                    }

                    is SyncAction.Conflict -> {
                        val kept = conflictCopyOf(action.path, clock())
                        val remoteOriginal = action.path.under(pair.remoteRoot)
                        val remoteKept = kept.under(pair.remoteRoot)
                        val keptStat: FsStat = pair.remote.stat(remoteOriginal)

                        // 1. the server's version steps aside, under a name nobody else will pick
                        pair.remote.rename(remoteOriginal, remoteKept, replace = false)
                        // 2. the local version takes the canonical name on both sides
                        val localVersion = localStats[action.path]
                            ?: throw IllegalStateException("conflict on ${action.path} with no local entry")
                        bytes += transfer(
                            from = pair.local,
                            fromPath = action.path.under(pair.localRoot),
                            to = pair.remote,
                            toPath = remoteOriginal,
                            size = localVersion.size,
                            mtimeMillis = localVersion.mtimeMillis,
                            relative = action.path,
                            listener = listener,
                        )
                        // 3. and the kept copy comes down, so both sides hold both files
                        bytes += transfer(
                            from = pair.remote,
                            fromPath = remoteKept,
                            to = pair.local,
                            toPath = kept.under(pair.localRoot),
                            size = keptStat.size,
                            mtimeMillis = keptStat.mtimeMillis,
                            relative = kept,
                            listener = listener,
                        )

                        index.upsert(snapshot(pair, action.path))
                        index.upsert(snapshot(pair, kept))
                        conflicts += action.path
                        listener.onConflict(action.path, kept)
                        files += 2
                    }

                    is SyncAction.Adopt -> {
                        // both sides already agree; record what they report so the next run is a no-op
                        index.upsert(snapshot(pair, action.path))
                    }

                    is SyncAction.DeleteLocal -> {
                        pair.local.delete(action.path.under(pair.localRoot))
                        index.remove(action.path)
                    }

                    is SyncAction.DeleteRemote -> {
                        pair.remote.delete(action.path.under(pair.remoteRoot))
                        index.remove(action.path)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One bad file must not stop the run; it is reported instead.
                failures += SyncReport.Failure(action.path, e)
            }
        }

        return SyncReport(actions, files, bytes, conflicts, failures)
    }

    /**
     * Copies one file, resuming a leftover `.part` when there is one, and commits it by renaming.
     * The copy loop runs on [Dispatchers.IO]: streams returned by [Fs] are the caller's to consume
     * off the main thread.
     */
    private suspend fun transfer(
        from: Fs,
        fromPath: FsPath,
        to: Fs,
        toPath: FsPath,
        size: Long,
        mtimeMillis: Long,
        relative: FsPath,
        listener: SyncListener,
    ): Long = withContext(Dispatchers.IO) {
        toPath.parent?.let { to.createDirectory(it) }
        val parent = toPath.parent ?: FsPath.Root
        val partPath = parent.child(toPath.name + PART_SUFFIX)
        // The journal's identity: a hidden sidecar recording which source version the .part is a
        // prefix of. Without a matching marker the leftover is ignored (and deleted): resuming a
        // .part after the source was edited would stitch the old head to the new tail.
        val metaPath = parent.child("." + toPath.name + PART_META_SUFFIX)
        val sourceKey = "$size:$mtimeMillis"

        var offset = 0L
        val leftover = try {
            to.stat(partPath)
        } catch (e: FsException.NotFound) {
            null
        }
        val recordedKey = try {
            if (to.stat(metaPath).size in 1..128) {
                to.openRead(metaPath).use { input ->
                    val bytes = ByteArray(128)
                    var n = 0
                    while (n < bytes.size) {
                        val r = input.read(bytes, n, bytes.size - n)
                        if (r <= 0) break
                        n += r
                    }
                    String(bytes, 0, n, Charsets.UTF_8).trim()
                }
            } else {
                null
            }
        } catch (e: FsException.NotFound) {
            null
        }
        if (leftover != null && leftover.size <= size && recordedKey == sourceKey) {
            offset = leftover.size
        } else {
            if (leftover != null) runCatching { to.delete(partPath) }
            runCatching { to.delete(metaPath) }
        }
        // Record the source identity before writing anything, so a crash mid-transfer leaves a
        // resumable .part with its marker.
        runCatching {
            to.openWrite(metaPath, WriteMode.Truncate).use { it.write(sourceKey.toByteArray(Charsets.UTF_8)) }
        }

        var copied = 0L
        from.openRead(fromPath, offset).use { input ->
            val mode = if (offset > 0L) WriteMode.Resume(offset) else WriteMode.Truncate
            to.openWrite(partPath, mode).use { output ->
                val buffer = ByteArray(chunkSize)
                var written = offset
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    written += read
                    copied += read
                    listener.onProgress(relative, written, size)
                }
            }
        }

        to.rename(partPath, toPath, replace = true)
        runCatching { to.delete(metaPath) }
        // The file is committed once renamed. A server that refuses setMtime (or a FUSE mount
        // without utimens) must not turn a successful transfer into a failure: snapshot() records
        // what the target really reports, so the next run still converges.
        runCatching { to.setMtime(toPath, mtimeMillis) }
        copied
    }

    /**
     * What the two sides *actually* report for a path, stored as the index row.
     *
     * Statting after the transfer rather than trusting what we asked setMtime to set is the point:
     * if the server ignored the mtime (measured on the phone: Samba did not keep it on a 200 MB
     * upload), or rounded it, the index records the truth and the next run is still a no-op.
     */
    private suspend fun snapshot(pair: SyncPair, relative: FsPath): SyncIndexEntry {
        val local = pair.local.stat(relative.under(pair.localRoot))
        val remote = pair.remote.stat(relative.under(pair.remoteRoot))
        return SyncIndexEntry(
            path = relative,
            local = SyncSide(local.size, local.mtimeMillis, local.fileId),
            remote = SyncSide(remote.size, remote.mtimeMillis, remote.fileId),
        )
    }

    private fun List<FsStat>.relativeTo(root: FsPath): Map<FsPath, FsStat> =
        mapNotNull { stat -> stat.path.relativeTo(root)?.let { it to stat } }.toMap()

    private fun FsStat.toEntry(relative: FsPath) = SyncEntry(relative, size, mtimeMillis, fileId)

    private fun isPartial(stat: FsStat): Boolean =
        stat.path.name.endsWith(PART_SUFFIX) || stat.path.name.endsWith(PART_META_SUFFIX)

    private fun conflictCopyOf(path: FsPath, stamp: Long): FsPath {
        val name = path.name
        val dot = name.lastIndexOf('.')
        val renamed = if (dot > 0) {
            name.substring(0, dot) + " (conflict $stamp)" + name.substring(dot)
        } else {
            "$name (conflict $stamp)"
        }
        return (path.parent ?: FsPath.Root).child(renamed)
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE: Int = 64 * 1024
        const val PART_SUFFIX: String = ".part"
        const val PART_META_SUFFIX: String = ".part.meta"
    }
}
