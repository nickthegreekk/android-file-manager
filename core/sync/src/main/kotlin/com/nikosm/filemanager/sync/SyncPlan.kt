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

/**
 * What the index remembers about one path **on one side**.
 *
 * Per side, not shared: the two filesystems round and truncate mtimes differently (measured on the
 * phone: FUSE reports `.377`, Samba `…000` for the same transfer), and a server may ignore the
 * mtime we set altogether. Change detection must compare each side against *its own* last-seen
 * state, never against the other side's.
 */
data class SyncSide(
    val size: Long,
    val mtimeMillis: Long,
    val fileId: String? = null,
)

/** What was true on both sides the last time this path synced successfully. */
data class SyncIndexEntry(
    val path: FsPath,
    val local: SyncSide,
    val remote: SyncSide,
)

sealed interface SyncAction {
    val path: FsPath

    data class Upload(override val path: FsPath) : SyncAction
    data class Download(override val path: FsPath) : SyncAction

    /** Changed on both sides since the last sync. Keep both; never resolve by deleting. */
    data class Conflict(override val path: FsPath) : SyncAction

    /**
     * Both sides already agree (same size, mtime within the slack) but the index has no matching
     * row — a first run over a folder that is already consistent, or a stale row. Record it; copy
     * nothing.
     */
    data class Adopt(override val path: FsPath) : SyncAction

    data class DeleteLocal(override val path: FsPath) : SyncAction
    data class DeleteRemote(override val path: FsPath) : SyncAction
}
