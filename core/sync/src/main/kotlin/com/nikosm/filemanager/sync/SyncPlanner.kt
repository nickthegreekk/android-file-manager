package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.FsPath
import java.util.TreeSet

/**
 * Decides what one sync run should do. No I/O, no coroutines, no Android: given both sides and what
 * the index remembered after the last successful run, it returns the actions, in a stable order.
 *
 * Deliberate choices:
 *
 * - **(size, mtime) is the change detector.** Hashing every file on every run means reading the
 *   whole share each time. A hash belongs in the index as a *tie-breaker* for the cases this cheap
 *   test cannot separate, which is why [SyncIndexEntry] has room for one later.
 * - **A path present on one side only is never a deletion by default.** Losing a file because the
 *   other side could not be read, or because it was moved, is the failure this default prevents:
 *   propagation of deletes has to be asked for ([propagateDeletes]).
 * - **Both sides changed → [SyncAction.Conflict].** Nothing is thrown away to resolve it.
 * - In [SyncMode.UPLOAD] local wins and nothing is ever pulled; in [SyncMode.DOWNLOAD] the reverse.
 */
class SyncPlanner(
    private val mode: SyncMode,
    private val propagateDeletes: Boolean = false,
) {

    fun plan(
        local: Collection<SyncEntry>,
        remote: Collection<SyncEntry>,
        index: Collection<SyncIndexEntry>,
    ): List<SyncAction> {
        val localByPath = local.associateBy { it.path }
        val remoteByPath = remote.associateBy { it.path }
        val indexByPath = index.associateBy { it.path }

        val paths = TreeSet<FsPath>(compareBy { path: FsPath -> path.toString() })
        paths.addAll(localByPath.keys)
        paths.addAll(remoteByPath.keys)
        paths.addAll(indexByPath.keys)

        val actions = ArrayList<SyncAction>()
        for (path in paths) {
            val localEntry = localByPath[path]
            val remoteEntry = remoteByPath[path]
            val indexEntry = indexByPath[path]
            val localChanged = changed(localEntry, indexEntry)
            val remoteChanged = changed(remoteEntry, indexEntry)

            val action = when {
                localEntry != null && remoteEntry != null -> when {
                    !localChanged && !remoteChanged -> null
                    localChanged && !remoteChanged ->
                        if (mode == SyncMode.DOWNLOAD) null else SyncAction.Upload(path)
                    !localChanged && remoteChanged ->
                        if (mode == SyncMode.UPLOAD) null else SyncAction.Download(path)
                    else -> when (mode) {
                        SyncMode.UPLOAD -> SyncAction.Upload(path)
                        SyncMode.DOWNLOAD -> SyncAction.Download(path)
                        SyncMode.TWO_WAY -> SyncAction.Conflict(path)
                    }
                }

                localEntry != null -> when {
                    mode == SyncMode.DOWNLOAD ->
                        if (propagateDeletes && !localChanged) SyncAction.DeleteLocal(path) else null
                    indexEntry == null || localChanged -> SyncAction.Upload(path)
                    propagateDeletes -> SyncAction.DeleteLocal(path)
                    else -> null
                }

                remoteEntry != null -> when {
                    mode == SyncMode.UPLOAD ->
                        if (propagateDeletes && !remoteChanged) SyncAction.DeleteRemote(path) else null
                    indexEntry == null || remoteChanged -> SyncAction.Download(path)
                    propagateDeletes -> SyncAction.DeleteRemote(path)
                    else -> null
                }

                // Present in the index, gone from both sides: nothing to do.
                else -> null
            }

            if (action != null) actions += action
        }
        return actions
    }

    private fun changed(current: SyncEntry?, index: SyncIndexEntry?): Boolean = when {
        current == null -> index != null
        index == null -> true
        else -> current.size != index.size || current.mtimeMillis != index.mtimeMillis
    }
}
