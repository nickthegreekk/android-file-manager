package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.FsPath

/**
 * The memory of one pair: what both sides looked like after the last successful transfer.
 *
 * Deliberately an interface with no storage opinion. The tests use [InMemorySyncIndex]; the app will
 * put SQLite behind it. Nothing here may touch the network or the filesystem, which is what keeps
 * the executor testable without either.
 */
interface SyncIndex {
    fun entries(): Collection<SyncIndexEntry>
    fun upsert(entry: SyncIndexEntry)
    fun remove(path: FsPath)
    fun removeAll(paths: Collection<FsPath>)
}

/** For tests, and for a pair's first run, which has no history to be consistent with. */
class InMemorySyncIndex(seed: Collection<SyncIndexEntry> = emptyList()) : SyncIndex {

    private val byPath = LinkedHashMap<FsPath, SyncIndexEntry>(seed.associateBy { it.path })

    override fun entries(): Collection<SyncIndexEntry> = byPath.values.toList()

    override fun upsert(entry: SyncIndexEntry) {
        byPath[entry.path] = entry
    }

    override fun remove(path: FsPath) {
        byPath.remove(path)
    }

    override fun removeAll(paths: Collection<FsPath>) {
        for (path in paths) byPath.remove(path)
    }
}
