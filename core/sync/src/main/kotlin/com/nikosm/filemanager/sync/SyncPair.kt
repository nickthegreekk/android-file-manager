package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath

/**
 * One folder on the device and one folder on a server, kept in agreement.
 *
 * [localRoot] and [remoteRoot] are directories *inside* their backend, and every path this engine
 * plans and executes is relative to them — so moving a pair's root moves the whole pair, and a pair
 * can point at a subfolder of a share rather than its root.
 */
data class SyncPair(
    val id: String,
    val local: Fs,
    val localRoot: FsPath,
    val remote: Fs,
    val remoteRoot: FsPath,
    val mode: SyncMode = SyncMode.TWO_WAY,
    val propagateDeletes: Boolean = false,
    /** How a path changed on both sides is settled (see [ConflictPolicy]). */
    val conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
)

/** How a run settles a path that changed on both sides since the last sync. */
enum class ConflictPolicy {
    /** The side with the newer mtime wins and is copied over the other; a near-tie keeps both. */
    NEWER,

    /** Keep both versions: the server's copy is renamed aside and both sides end up with both. */
    KEEP_BOTH,

    /** Change nothing; report the path so the user can decide (see [SyncExecutor.resolve]). */
    ASK,
}

/** A decision the user made for one pending conflict. */
enum class ConflictResolution { KEEP_LOCAL, KEEP_REMOTE, KEEP_BOTH }
