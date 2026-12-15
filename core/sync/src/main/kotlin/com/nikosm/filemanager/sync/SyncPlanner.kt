package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.FsPath
import java.util.TreeSet
import kotlin.math.abs

/**
 * Decides what one sync run should do. No I/O, no coroutines, no Android: given both sides and what
 * the index remembered after the last successful run, it returns the actions, in a stable order.
 *
 * Deliberate choices:
 *
 * - **(size, mtime) is the change detector**, compared **per side** against the index's record for
 *   that side. The two filesystems round timestamps differently (measured: 377 ms apart for the
 *   same file), so a shared mtime would make every run re-transfer.
 * - **mtime comparison has a slack** ([mtimeSlackMillis], 2 s). FAT has 2 s granularity and SMB
 *   round-trips can lose sub-second precision; a sub-second difference is not an edit.
 * - **A path present on one side only is never a deletion by default.** Propagation of deletes has
 *   to be asked for ([propagateDeletes]).
 * - **Both sides changed → [SyncAction.Conflict].** Nothing is thrown away to resolve it.
 * - **Both sides already equal with no usable history → [SyncAction.Adopt].** Record it, copy
 *   nothing.
 * - In [SyncMode.UPLOAD] local wins and nothing is ever pulled; in [SyncMode.DOWNLOAD] the reverse.
 */
class SyncPlanner(
    private val mode: SyncMode,
    private val propagateDeletes: Boolean = false,
    private val mtimeSlackMillis: Long = DEFAULT_MTIME_SLACK_MILLIS,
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
            val localChanged = changed(localEntry, indexEntry?.local)
            val remoteChanged = changed(remoteEntry, indexEntry?.remote)

            val action = when {
                localEntry != null && remoteEntry != null -> when {
                    indexEntry == null || localChanged || remoteChanged -> {
                        val agree = localEntry.size == remoteEntry.size &&
                            sameTime(localEntry.mtimeMillis, remoteEntry.mtimeMillis)
                        when {
                            agree -> SyncAction.Adopt(path)
                            indexEntry == null -> when (mode) {
                                SyncMode.UPLOAD -> SyncAction.Upload(path)
                                SyncMode.DOWNLOAD -> SyncAction.Download(path)
                                SyncMode.TWO_WAY -> SyncAction.Conflict(path)
                            }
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
                    }
                    else -> null
                }

                // Present locally, missing remotely. In UPLOAD mode local is the source of truth:
                // a file that vanished remotely but still exists locally is uploaded again, never
                // deleted locally. In DOWNLOAD mode the thing that vanished (remote) is the source,
                // so the local copy is removed only with propagateDeletes and only when unchanged.
                localEntry != null -> when {
                    mode == SyncMode.DOWNLOAD ->
                        if (propagateDeletes && !localChanged) SyncAction.DeleteLocal(path) else null
                    mode == SyncMode.UPLOAD -> SyncAction.Upload(path)
                    indexEntry == null || localChanged -> SyncAction.Upload(path)
                    propagateDeletes -> SyncAction.DeleteLocal(path)
                    else -> null
                }

                // Present remotely, missing locally: the mirror image. In DOWNLOAD mode the remote
                // is authoritative, so it is downloaded again; in UPLOAD mode a locally deleted
                // file deletes the remote copy only with propagateDeletes and only when the remote
                // is unchanged since the last sync.
                remoteEntry != null -> when {
                    mode == SyncMode.UPLOAD ->
                        if (propagateDeletes && !remoteChanged) SyncAction.DeleteRemote(path) else null
                    mode == SyncMode.DOWNLOAD -> SyncAction.Download(path)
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

    private fun changed(current: SyncEntry?, index: SyncSide?): Boolean = when {
        current == null -> index != null
        index == null -> true
        else -> current.size != index.size || !sameTime(current.mtimeMillis, index.mtimeMillis)
    }

    private fun sameTime(a: Long, b: Long): Boolean = abs(a - b) <= mtimeSlackMillis

    companion object {
        /**
         * A sub-second difference is rounding; 2 s is the coarsest common filesystem granularity
         * (FAT). Larger than that is a real edit.
         */
        const val DEFAULT_MTIME_SLACK_MILLIS: Long = 2_000L
    }
}
