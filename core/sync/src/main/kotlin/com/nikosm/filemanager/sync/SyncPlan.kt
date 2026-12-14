package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.FsPath

/** Which direction a pair may move data. */
enum class SyncMode {
    /** Local is the truth: new and changed local files go up; the share is otherwise untouched. */
    UPLOAD,

    /** The share is the truth. */
    DOWNLOAD,

    /** Both sides may change; a path changed on both since the last sync becomes a conflict. */
    TWO_WAY,
}

/** One side's current view of one path. */
data class SyncEntry(
    val path: FsPath,
    val size: Long,
    val mtimeMillis: Long,
    val fileId: String? = null,
)

/** What was true on both sides the last time this path synced successfully. */
data class SyncIndexEntry(
    val path: FsPath,
    val size: Long,
    val mtimeMillis: Long,
    val fileId: String? = null,
)

sealed interface SyncAction {
    val path: FsPath

    data class Upload(override val path: FsPath) : SyncAction
    data class Download(override val path: FsPath) : SyncAction

    /** Changed on both sides since the last sync. Keep both; never resolve by deleting. */
    data class Conflict(override val path: FsPath) : SyncAction

    data class DeleteLocal(override val path: FsPath) : SyncAction
    data class DeleteRemote(override val path: FsPath) : SyncAction
}
