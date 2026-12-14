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
)
