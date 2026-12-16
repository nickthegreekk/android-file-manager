package com.nikosm.filemanager.data

import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.ConflictPolicy
import com.nikosm.filemanager.sync.SyncMode

enum class StorageKind { SMB, SFTP }

/** A configured remote server. The password never lives here — see [AppStore]. */
data class Storage(
    val id: String,
    val name: String,
    val kind: StorageKind,
    val host: String,
    val port: Int,
    val share: String,
    val username: String,
) {
    val url: String get() = when (kind) {
        StorageKind.SMB -> "smb://$host:$port/$share"
        StorageKind.SFTP -> "sftp://$host:$port"
    }
}

/** A folder pair: one local folder under the app's files dir ⇄ one folder on a storage. */
data class PairConfig(
    val id: String,
    val name: String,
    val storageId: String,
    val remotePath: String,
    val localFolder: String,
    val mode: SyncMode,
    val propagateDeletes: Boolean,
    val autoSync: Boolean = false,
    val intervalMinutes: Int = 720,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
)

/** A path whose versions changed on both sides and waits for the user's decision (policy ASK). */
data class PendingConflict(
    val path: String,
    val detectedAt: Long,
    /** What each side reported when the conflict was found (0 for rows stored before v6). */
    val localSize: Long = 0L,
    val localMtimeMillis: Long = 0L,
    val remoteSize: Long = 0L,
    val remoteMtimeMillis: Long = 0L,
)

/** A bookmarked folder (local or on a storage), shown on Home. */
data class Bookmark(
    val id: String,
    val name: String,
    val storageId: String,
    val path: FsPath,
)

/** One item in the app-managed trash (files live under filesDir/trash/<id>). */
data class TrashEntry(
    val id: String,
    val name: String,
    val storageId: String,
    val storageName: String,
    val originalPath: String,
    val isDirectory: Boolean,
    val size: Long,
    val deletedAt: Long,
)
